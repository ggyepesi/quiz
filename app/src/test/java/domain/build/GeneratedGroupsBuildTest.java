package domain.build;

import dataset.DomainStorage;
import domain.config.BuildOperation;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupClassSpec;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.query.core.WikidataAccess;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedGroupsBuildTest {
    @TempDir Path root;

    @Test void buildUpdatesTheExistingGroupAndSavesItsMembershipWithTheInstances() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var ymir = instance("Q1", "Ymir", "Character");
        var thrym = instance("Q2", "Thrym", "Character");
        var group = instance("Q3", "Jötnar", "People");
        group.put("members", List.of(ymir));
        var untouched = instance("Q4", "Other group", "People");
        untouched.put("members", List.of(ymir));
        var initial = new ProjectSave.Run(List.of(ymir, thrym, group, untouched), List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, initial, null, List.of()), storage).write();
        model = new GeneratedProjectModelStore().load(storage.modelFile(model.name()));

        var query = new AtomicReference<String>();
        var source = new FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String sparql) {
                query.set(sparql);
                return List.of(new wikidata.WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/Q2")));
            }
        };
        var result = ProjectBuild.run(model, storage, WikidataAccess.of(source, null).bind(), null);

        assertEquals(ProjectBuild.State.CURRENT, result.outcome(), result.toString());
        assertTrue(query.get().contains("VALUES ?value { wd:Q1 wd:Q2 }"), query::get);
        assertTrue(query.get().contains("wd:Q24267081"), query::get);
        var saved = ProjectLoad.read(storage.snapshotFile(model.name())).memberRoots();
        assertEquals(List.of("Q2"), memberIds(saved, "Q3"));
        assertEquals(List.of("Q1", "Q2"), memberIds(saved, generatedId(model)));
        assertEquals(List.of("Q1"), memberIds(saved, "Q4"));
        var savedModel = new GeneratedProjectModelStore().load(storage.modelFile(model.name()));
        assertEquals(model.findClass("People").groupSpec(), savedModel.findClass("People").groupSpec());
        assertTrue(savedModel.findClass("People").fields().stream().anyMatch(field -> field.name().equals("members")));
        assertEquals(model.findClass("People").fields().stream().map(field -> field.name()).toList(),
                savedModel.findClass("People").fields().stream().map(field -> field.name()).toList());

        String before = Files.readString(storage.snapshotFile(model.name()).toPath());
        var failed = ProjectBuild.run(model, storage, new work.QueryContext(), null);
        assertEquals(ProjectBuild.State.INCOMPLETE, failed.outcome());
        assertEquals(before, Files.readString(storage.snapshotFile(model.name()).toPath()));
    }

    @Test void renamingTheMemberClassKeepsBothGroupPopulationsPointingAtIt() {
        var model = project();
        assertTrue(model.renameClass("Character", "Figure"));
        var rules = model.findClass("People").groupSpec().generatedGroups();
        assertEquals(List.of("Figure", "Figure"),
                rules.stream().map(rule -> rule.population().className()).toList());
    }

    @Test void aGroupWithoutAWikidataItemIsIdentifiedByItsStoredIdentityNotItsName() {
        var rule = project().findClass("People").groupSpec().generatedGroups().get(1);
        var renamed = new GeneratedGroupRule(rule.id(), "Every character", "", rule.population());
        assertEquals(rule.groupIdentifier(), renamed.groupIdentifier());
        assertTrue(!rule.groupIdentifier().contains("All characters"), rule::groupIdentifier);
    }

    @Test void aGroupRuleSavedWithoutAnIdentityIsReportedRatherThanGivenOneOnLoad() {
        var model = project();
        var people = model.findClass("People");
        var rule = people.groupSpec().generatedGroups().get(1);
        people.groupSpec(people.groupSpec().withGeneratedGroups(List.of(
                new GeneratedGroupRule("", rule.name(), "", rule.population()))));
        var messages = domain.config.GeneratedProjectModelValidator.validate(model).problems().stream()
                .map(Object::toString).toList();
        assertTrue(messages.stream().anyMatch(message -> message.contains("its own stored identity")),
                messages::toString);
    }

    private static String generatedId(GeneratedProjectModel model) {
        return model.findClass("People").groupSpec().generatedGroups().get(1).groupIdentifier();
    }

    private static List<String> memberIds(List<WikidataDynamicObject> pool, String groupId) {
        var group = pool.stream().filter(value -> groupId.equals(value.getIdentifier())).findFirst().orElseThrow();
        return ((List<?>) group.get("members")).stream().map(WikidataDynamicObject.class::cast)
                .peek(member -> assertSame(pool.stream().filter(value -> value.getIdentifier()
                        .equals(member.getIdentifier())).findFirst().orElseThrow(), member))
                .map(WikidataDynamicObject::getIdentifier).toList();
    }

    private static GeneratedProjectModel project() {
        var model = new GeneratedProjectModel();
        model.name("Mythology");
        model.rootClass().className("Character");
        model.rootClass().seedQids().addAll(List.of("Q1", "Q2"));
        var groups = new GeneratedClassModel("People");
        groups.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Character");
        groups.groupSpec(new GroupClassSpec("members").withGeneratedGroups(List.of(
                new GeneratedGroupRule("Jötnar", "Q3", new GeneratedGroupRule.MemberPopulation(
                        "Character", EntityBound.relation("P31", List.of("Q24267081"), true))),
                new GeneratedGroupRule("All characters", "", new GeneratedGroupRule.MemberPopulation("Character", null)))));
        model.addClass(groups);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static WikidataDynamicObject instance(String id, String label, String clazz) {
        var value = new WikidataDynamicObject(id, label);
        value.type(clazz);
        return value;
    }
}
