package domain.build;

import dataset.DomainStorage;
import domain.curation.CurationStaging;
import domain.curation.Curatable;
import domain.curation.ManualCuration;
import domain.datasource.SourceRef;
import domain.enrichment.EnrichmentDecision;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.enrichment.EnrichmentProposal;
import domain.transform.DynamicViewable;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldSet;
import domain.config.BuildOperation;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupTemplate;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.RelationRoute;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikidata.WikidataRouteRelation;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.membership.CorroboratedMembership;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.TemplateGroupSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedGroupsBuildTest {
    @TempDir Path root;

    @Test void buildUpdatesTheExistingGroupAndSavesItsMembershipWithTheInstances() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var template = model.groupTemplates().getFirst();
        var rules = template.generatedGroups();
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
        assertEquals(List.of(BuildOperation.Kind.FILL_GENERATED_GROUPS, BuildOperation.Kind.SAVE_PROJECT_RESULT),
                result.steps().stream().map(step -> step.planned().operation().kind()).toList());
        assertTrue(query.get().contains("VALUES ?value { wd:Q1 wd:Q2 }"), query::get);
        assertTrue(query.get().contains("wd:Q24267081"), query::get);
        var saved = ProjectLoad.read(storage.snapshotFile(model.name()));
        assertEquals(List.of("Q2"), groupMemberIds(saved.templateGroups(), "Q3"));
        assertEquals(List.of("Q1", "Q2"), groupMemberIds(saved.templateGroups(), rules.get(1).groupIdentifier()));
        assertEquals(List.of("Q1"), groupMemberIds(saved.templateGroups(), "Q4"));
        assertEquals(List.of("Q1"), memberIds(saved.memberRoots(), "Q3"), "the rule leaves source values intact");
        var savedModel = new GeneratedProjectModelStore().load(storage.modelFile(model.name()));
        assertEquals(template, savedModel.groupTemplates().getFirst());
        assertTrue(savedModel.findClass("People").fields().stream().anyMatch(field -> field.name().equals("members")));
        assertEquals(model.findClass("People").fields().stream().map(field -> field.name()).toList(),
                savedModel.findClass("People").fields().stream().map(field -> field.name()).toList());

        String before = Files.readString(storage.snapshotFile(model.name()).toPath());
        var failed = ProjectBuild.run(model, storage, new work.QueryContext(), null);
        assertEquals(ProjectBuild.State.INCOMPLETE, failed.outcome());
        assertEquals(before, Files.readString(storage.snapshotFile(model.name()).toPath()));
    }

    @Test void acceptedMembersAndManualEditsSurviveSaveReopenAndBuild() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var ymir = instance("Q1", "Ymir", "Character");
        var thrym = instance("Q2", "Thrym", "Character");
        var record = instance("Q3", "Jötnar", "People");
        record.put("members", List.of(thrym));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(ymir, thrym, record), List.of(), null, model), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var domain = DomainCatalog.openProject(snapshot, modelFile, storage);
        var target = ConfiguredGroups.membershipTarget(domain, "People", "Q3", "members");
        var curation = domain.capability(Curatable.class).curation();

        var source = new SourceRef("Wikipedia (English)", "Jötnar",
                "https://en.wikipedia.org/wiki/Special:PermanentLink/123", "table");
        var newMember = DynamicViewable.reference("reviewed:row", "Reviewed member", "Character");
        var candidate = new EnrichmentProposal.FieldCandidate("new member", "", "members",
                target.directMembers(), newMember, source, EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION,
                null, true);
        var acceptedRecord = new EnrichmentProposal.InstanceCandidate("new member", "Character",
                newMember.getIdentifier(), newMember.getDisplayName(), List.of(), source, List.of(), true);
        var decision = new EnrichmentDecision(new EnrichmentProposal.Subject("People", "Q3", "Q3", "Jötnar"),
                List.of(), List.of(new EnrichmentDecision.FieldDecision(candidate, candidate.suggestedAction())),
                null, List.of(acceptedRecord));
        var accepted = EnrichmentDecisionApplier.acceptAndSave(domain, CurationStaging.forCuration(curation),
                List.of(decision));
        assertEquals(2, accepted.stagedRecords());
        assertEquals(1, accepted.appliedValues());
        assertSame(domain.instancesOf("Character").stream()
                        .filter(member -> member.getIdentifier().equals(newMember.getIdentifier())).findFirst().orElseThrow(),
                target.group().getMembers().stream().filter(member -> member.getIdentifier()
                        .equals(newMember.getIdentifier())).findFirst().orElseThrow());
        assertEquals(1, ((List<?>) FieldSet.of(target.group().getKeyRef()).read("members")).size());
        var evidenceField = target.group().membershipEvidenceFields().stream()
                .filter(name -> name.equals("@membership-evidence")).findFirst().orElseThrow();
        assertEquals(1, ((List<?>) FieldSet.of(target.group()).read(evidenceField)).size());

        ConfiguredGroups.editMembership(domain, target.group(), target.directMembers().getFirst(), false);
        var loadedYmir = domain.instancesOf("Character").stream()
                .filter(member -> member.getIdentifier().equals("Q1")).findFirst().orElseThrow();
        ConfiguredGroups.editMembership(domain, target.group(), loadedYmir, true);
        var expected = List.of("reviewed:row", "Q1");
        assertEquals(expected, target.group().getMembers().stream().map(Viewable::getIdentifier).toList());
        // Saving configuration preserves the group and keeps its edits in curation.
        ProjectSave.plan(new ProjectSave.Input(model, null, null, List.of()), storage).write();
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(expected, ConfiguredGroups.membershipTarget(reopened, "People", "Q3", "members")
                .directMembers().stream().map(Viewable::getIdentifier).toList());

        var sourceClient = new FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String sparql) {
                return List.of(new wikidata.WikidataBinding(Map.of("value", "http://www.wikidata.org/entity/Q2")));
            }
        };
        var result = ProjectBuild.run(model, storage, WikidataAccess.of(sourceClient, null).bind(), null);
        assertEquals(ProjectBuild.State.CURRENT, result.outcome(), result.toString());
        var built = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(expected, ConfiguredGroups.membershipTarget(built, "People", "Q3", "members")
                .directMembers().stream().map(Viewable::getIdentifier).toList());
        assertEquals(List.of("Q2"), memberIds(ProjectLoad.read(snapshot).memberRoots(), "Q3"),
                "the configured source still supplies its own list");
        var savedGroup = ProjectLoad.read(snapshot).templateGroups().getFirst().nodes().stream()
                .filter(node -> "Q3".equals(node.source().id())).findFirst().orElseThrow();
        assertEquals(List.of("Q2"), savedGroup.members().stream().map(TemplateGroupSnapshot.InstanceRef::id).toList());

        var savedCuration = ManualCuration.forSnapshot(snapshot);
        savedCuration.remove(target.group().identityTypeName(), target.group().getIdentifier(), "members");
        savedCuration.save();
        byte[] beforeReopen = Files.readAllBytes(snapshot.toPath());
        var withoutEdits = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(List.of("Q2"), ConfiguredGroups.membershipTarget(withoutEdits, "People", "Q3", "members")
                .directMembers().stream().map(Viewable::getIdentifier).toList());
        assertArrayEquals(beforeReopen, Files.readAllBytes(snapshot.toPath()));
    }

    @Test void buildReportsSourceRecordsThatHaveNoUsableGroupDescription() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var source = model.findClass("People");
        source.addField("description", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Character");
        var template = model.groupTemplates().getFirst();
        var rule = new GeneratedGroupRule("Valid record", "Q3",
                new GeneratedGroupRule.MemberPopulation("Character", null));
        model.putGroupTemplate(new GroupTemplate(template.id(), template.name(), source.declarationId(),
                "description", "members", "").withGeneratedGroups(List.of(rule)));
        var character = instance("Q1", "Ymir", "Character");
        var valid = instance("Q3", "Valid record", "People");
        valid.put("description", character);
        var missing = instance("Q4", "Missing description", "People");
        var wrongClass = instance("Q5", "Wrong description class", "People");
        wrongClass.put("description", valid);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(character, valid, missing, wrongClass), List.of(), null, model),
                null, List.of()), storage).write();

        var log = new ArrayList<String>();
        var report = ProjectBuild.run(model, storage, new QueryContext(), log::add);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report.toString());
        assertTrue(log.contains("People groups: skipped 2 source record(s) without a usable group description."),
                log::toString);
        var saved = ProjectLoad.read(storage.snapshotFile(model.name()));
        assertEquals(List.of("Q3"), saved.templateGroups().getFirst().nodes().stream()
                .map(node -> node.source().id()).toList());
        assertEquals(List.of("Q3", "Q4", "Q5"), saved.memberRoots().stream()
                .filter(row -> row.directClassNames().contains("People")).map(WikidataDynamicObject::qid).toList());
    }

    @Test void renamingTheMemberClassKeepsBothGroupPopulationsPointingAtIt() {
        var model = project();
        assertTrue(model.renameClass("Character", "Figure"));
        var rules = rules(model);
        assertEquals(List.of("Figure", "Figure"),
                rules.stream().map(rule -> rule.population().className()).toList());
    }

    @Test void aGroupWithoutAWikidataItemIsIdentifiedByItsStoredIdentityNotItsName() {
        var rule = rules(project()).get(1);
        var renamed = new GeneratedGroupRule(rule.id(), "Every character", "", rule.population());
        assertEquals(rule.groupIdentifier(), renamed.groupIdentifier());
        assertTrue(!rule.groupIdentifier().contains("All characters"), rule::groupIdentifier);
    }

    @Test void aGroupRuleSavedWithoutAnIdentityIsReportedRatherThanGivenOneOnLoad() {
        var model = project();
        var rule = rules(model).get(1);
        withRules(model, List.of(new GeneratedGroupRule("", rule.name(), "", rule.population())));
        var messages = domain.config.GeneratedProjectModelValidator.validate(model).problems().stream()
                .map(Object::toString).toList();
        assertTrue(messages.stream().anyMatch(message -> message.contains("its own stored identity")),
                messages::toString);
    }

    @Test void buildPlacesFillAfterGenerateAndImmediatelyBeforeSave() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var fill = BuildOperation.Kind.FILL_GENERATED_GROUPS;
        var generate = BuildOperation.Kind.GENERATE_PROJECT;
        var save = BuildOperation.Kind.SAVE_PROJECT_RESULT;
        model.buildOperations(List.of(fill, generate, save, fill).stream()
                .map(kind -> new BuildOperation(kind, "")).toList());

        assertEquals(List.of(generate, save), model.buildOperations().stream().map(BuildOperation::kind).toList());
        var plan = ProjectBuild.plan(model, storage);
        assertEquals(List.of(generate, fill, save), plan.stream().map(step -> step.operation().kind()).toList());
        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs), plan::toString);
        assertEquals(plan.get(1).operation().declarationId(),
                ProjectBuild.plan(model, storage).get(1).operation().declarationId());
    }

    @Test void corroboratedMembershipStillHandlesOtherGroupsAndKeepsGeneratedMembers() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var groupClass = model.findClass("People");
        var members = groupClass.fields().stream().filter(field -> field.name().equals("members"))
                .findFirst().orElseThrow();
        members.corroboratedMembership(true);
        var route = new RelationRoute("listed", "Listed members", List.of(new RelationRoute.Step(
                new WikidataRouteRelation(WikidataRouteRelation.Kind.PROPERTY, "P527").relation(),
                GraphTraversalDirection.OUTGOING)), CorroboratedMembership.Kind.GROUP_LIST);
        FieldSourceBindings.put(members, new SourceBinding(SourceBindingTarget.fieldValue(
                "People", "members", SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                        Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER,
                                new WikidataRelationRouteSpec(List.of(route)).toJson()))));
        var ymir = instance("Q1", "Ymir", "Character");
        var group = instance("Q3", "Jötnar", "People");
        var other = instance("Q4", "Other group", "People");
        other.put("members", List.of(ymir));
        var result = buildWithPopulationRule(model, storage, List.of(ymir, group, other));

        assertEquals(ProjectBuild.State.CURRENT, result.outcome(), result.toString());
        var saved = ProjectLoad.read(storage.snapshotFile(model.name())).templateGroups();
        assertEquals(List.of("Q1"), groupMemberIds(saved, "Q3"));
        assertEquals(List.of(), groupMemberIds(saved, "Q4"));
    }

    @Test void buildDoesNotReadWikipediaForTheMembersOfAGeneratedGroup() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = project();
        var members = model.findClass("People").fields().stream()
                .filter(field -> field.name().equals("members")).findFirst().orElseThrow();
        FieldSourceBindings.put(members, new SourceBinding(SourceBindingTarget.fieldValue(
                "People", "members", SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                        Map.of("property", "Rendered.Members",
                                WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD, "true"))));
        var result = buildWithPopulationRule(model, storage, List.of(
                instance("Q1", "Ymir", "Character"), instance("Q3", "Jötnar", "People")));

        assertEquals(ProjectBuild.State.CURRENT, result.outcome(), result.toString());
        assertEquals(List.of("Q1"), groupMemberIds(ProjectLoad.read(storage.snapshotFile(model.name())).templateGroups(), "Q3"));
    }

    private static ProjectBuild.Report buildWithPopulationRule(GeneratedProjectModel model, DomainStorage storage,
            List<WikidataDynamicObject> pool) throws Exception {
        var group = rules(model).getFirst().withPopulation(
                new GeneratedGroupRule.MemberPopulation("Character", null));
        withRules(model, List.of(group));
        var initial = new ProjectSave.Run(pool, List.of(), null, model);
        ProjectSave.plan(new ProjectSave.Input(model, initial, null, List.of()), storage).write();
        return ProjectBuild.run(model, storage, new QueryContext(), null);
    }

    private static String generatedId(GeneratedProjectModel model) {
        return rules(model).get(1).groupIdentifier();
    }

    private static List<String> groupMemberIds(List<TemplateGroupSnapshot> templates, String sourceId) {
        return templates.stream().flatMap(template -> template.nodes().stream())
                .filter(node -> sourceId.equals(node.source().id())).findFirst().orElseThrow()
                .members().stream().map(TemplateGroupSnapshot.InstanceRef::id).toList();
    }

    private static List<String> memberIds(List<WikidataDynamicObject> pool, String groupId) {
        var group = pool.stream().filter(value -> groupId.equals(value.getIdentifier())).findFirst().orElseThrow();
        return ((List<?>) group.get("members")).stream().map(WikidataDynamicObject.class::cast)
                .peek(member -> assertSame(pool.stream().filter(value -> value.getIdentifier()
                        .equals(member.getIdentifier())).findFirst().orElseThrow(), member))
                .map(WikidataDynamicObject::getIdentifier).toList();
    }

    private static List<GeneratedGroupRule> rules(GeneratedProjectModel model) {
        return model.groupTemplates().getFirst().generatedGroups();
    }

    private static void withRules(GeneratedProjectModel model, List<GeneratedGroupRule> rules) {
        model.putGroupTemplate(model.groupTemplates().getFirst().withGeneratedGroups(rules));
    }

    private static GeneratedProjectModel project() {
        var model = new GeneratedProjectModel();
        model.name("Mythology");
        model.rootClass().className("Character");
        model.rootClass().seedQids().addAll(List.of("Q1", "Q2"));
        var groups = new GeneratedClassModel("People");
        groups.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Character");
        model.addClass(groups);
        model.putGroupTemplate(new domain.config.GroupTemplate("People groups", groups, "", "members", "")
                .withGeneratedGroups(List.of(
                new GeneratedGroupRule("Jötnar", "Q3", new GeneratedGroupRule.MemberPopulation(
                        "Character", EntityBound.relation("P31", List.of("Q24267081"), true))),
                new GeneratedGroupRule("All characters", "", new GeneratedGroupRule.MemberPopulation("Character", null)))));
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static WikidataDynamicObject instance(String id, String label, String clazz) {
        var value = new WikidataDynamicObject(id, label);
        value.type(clazz);
        return value;
    }
}
