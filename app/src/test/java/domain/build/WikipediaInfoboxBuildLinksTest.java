package domain.build;

import dataset.DomainStorage;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.BuildOperation;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import work.QueryContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Build uses the final typed pool and saves nothing on an unresolved source conflict. */
class WikipediaInfoboxBuildLinksTest {
    @TempDir Path root;

    @Test void buildAddsOnlyLoadedCompatibleNewMembersAndKeepsExistingValues() throws Exception {
        var fixture = fixture(false);
        var logs = new ArrayList<String>();
        var context = new QueryContext().with(WikipediaInfoboxBuildLinks.Review.class, conflict -> {
            throw new AssertionError("No review is needed: " + conflict);
        });
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), context, logs::add);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of("Q169040", "Q29409", "Q170569"), savedMembers(fixture));
        assertTrue(logs.stream().anyMatch(line -> line.contains("added 1")
                && line.contains("1 links with no loaded compatible target")), logs.toString());
        assertEquals(ProjectBuild.Action.REUSED,
                ProjectBuild.run(fixture.model(), fixture.storage(), context, null)
                        .steps().getLast().action(), "a current build does not rerun the recipe");
    }

    @Test void buildConflictStopsWithoutChangingSnapshotAndAnExplicitChoiceResumesTheBuild()
            throws Exception {
        var fixture = fixture(true);
        var before = Files.readString(fixture.storage().snapshotFile(fixture.model().name()).toPath());
        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome());
        assertTrue(stopped.steps().getLast().detail().contains("Q170569"));
        assertEquals(before, Files.readString(fixture.storage().snapshotFile(fixture.model().name()).toPath()));
        var asked = new AtomicInteger();
        var context = new QueryContext().with(WikipediaInfoboxBuildLinks.Review.class, conflict -> {
            asked.incrementAndGet();
            assertEquals("Atum", conflict.link());
            assertEquals(2, conflict.choices().size());
            return conflict.choices().getFirst().typeName().equals("DeityRole") ? 0 : 1;
        });
        var completed = ProjectBuild.run(fixture.model(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.CURRENT, completed.outcome());
        assertEquals(1, asked.get());
        assertEquals(List.of("Q169040", "Q29409", "Q170569"), savedMembers(fixture));
        assertEquals("DeityRole", members(fixture).getLast().typeName());
        assertEquals(ProjectBuild.Action.REUSED,
                ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null)
                        .steps().getLast().action());
    }

    @Test void aSavedReplacementThatExcludesTheLinkRequiresReviewRatherThanReplacingMembers()
            throws Exception {
        var fixture = fixture(false);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name());
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.put("DeityGroup", "Q233458", "members", List.of(
                        Map.of("type", "EgyptianDeity", "id", "Q169040")),
                Correction.MANUAL, Correction.REFERENCE_COLLECTION, CorrectionPolicy.REPLACE, null);
        curation.save();
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, report.outcome());
        assertTrue(report.steps().getLast().detail().contains("saved replacement"));
        assertEquals(List.of("Q169040", "Q29409"), savedMembers(fixture));
    }

    @Test void onlyTheNamedOwnersListIsReplacedFromTheCurrentRow() throws Exception {
        var fixture = fixture(false, true, false);
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of("Q170569", "Q169040"), savedMembers(fixture));
        assertEquals(List.of("Q29409", "Q170569", "Q169040"),
                members(fixture, "Q265177").stream().map(Viewable::getIdentifier).toList(),
                "the other owner still keeps its existing links and adds from the row");
    }

    @Test void anIncompleteAuthoritativeRowDoesNotReplaceTheSavedSnapshot() throws Exception {
        var fixture = fixture(false, true, true);
        var path = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        String before = Files.readString(path);
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.INCOMPLETE, report.outcome());
        String detail = report.steps().getLast().detail();
        assertTrue(detail.contains("Ennead") && detail.contains("Mars"), detail);
        assertEquals(before, Files.readString(path));
    }

    private record Fixture(GeneratedProjectModel model, DomainStorage storage) { }

    private Fixture fixture(boolean ambiguous) throws Exception {
        return fixture(ambiguous, false, true);
    }

    private Fixture fixture(boolean ambiguous, boolean authoritative, boolean unresolved)
            throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Egyptian Gods test");
        var group = model.getOrCreateClass("DeityGroup");
        group.seedQids().add("Q233458");
        model.rootClass(group);
        var member = model.getOrCreateClass("DeityGroupMember");
        var deity = model.getOrCreateClass("EgyptianDeity");
        deity.baseClassName(member.className());
        model.getOrCreateClass("DeityRole").baseClassName(member.className());
        model.getOrCreateClass("Planet");
        var field = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(member.className());
        var parameters = new java.util.LinkedHashMap<String, String>();
        parameters.put("property", "Rendered.Members");
        parameters.put(WikipediaDatasourceProvider.APPLY_INFOBOX_LINKS_DURING_BUILD, "true");
        if (authoritative) {
            parameters.put(WikipediaDatasourceProvider.AUTHORITATIVE_INFOBOX_OWNER_QID, "Q233458");
        }
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                group.className(), field.name(), SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                        parameters)));
        var generate = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        model.buildOperations(List.of(generate, new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var ennead = entity("Q233458", "Ennead", "DeityGroup");
        var nephthys = entity("Q169040", "Nephthys", "EgyptianDeity");
        var mut = entity("Q29409", "Mut", "EgyptianDeity");
        var atum = entity("Q170569", "Atum", "EgyptianDeity");
        var mars = entity("Q111", "Mars", "Planet");
        ennead.put("members", List.of(nephthys, mut));
        var links = new ArrayList<>(List.of(
                new WikipediaArticle.ArticleLink("Atum", "Atum", 0, 4),
                new WikipediaArticle.ArticleLink("Nephthys", "Nephthys", 6, 14)));
        if (unresolved) links.add(new WikipediaArticle.ArticleLink("Mars", "Mars", 16, 20));
        var row = new WikipediaFragment(unresolved ? "Atum, Nephthys, Mars" : "Atum, Nephthys",
                links, List.of());
        retainRow(ennead, row);
        var pool = new ArrayList<>(List.of(ennead, nephthys, mut, atum, mars));
        if (authoritative) {
            var other = entity("Q265177", "Ogdoad", "DeityGroup");
            other.put("members", List.of(mut));
            retainRow(other, row);
            pool.add(other);
        }
        if (ambiguous) pool.add(entity("Q170569", "Atum", "DeityRole"));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model.copy()), null, List.of()), storage).write();
        GenerationStepOutputStore.of(storage, model.name(), generate.declarationId()).save(model,
                pool, List.of(), SelfReferenceLedger.EMPTY, GraphDiscoveryState.EMPTY, Map.of());
        return new Fixture(model, storage);
    }

    private static void retainRow(WikidataDynamicObject owner, WikipediaFragment row) {
        owner.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured("", Map.of(),
                Map.of("Members", row), owner.getDisplayName(), "42"), true, true);
    }

    private static List<String> savedMembers(Fixture fixture) throws Exception {
        return members(fixture).stream().map(Viewable::getIdentifier).toList();
    }

    private static List<Viewable> members(Fixture fixture) throws Exception {
        return members(fixture, "Q233458");
    }

    private static List<Viewable> members(Fixture fixture, String qid) throws Exception {
        var saved = ProjectLoad.read(fixture.storage().snapshotFile(fixture.model().name()));
        var group = saved.memberRoots().stream().filter(v -> v.qid().equals(qid))
                .findFirst().orElseThrow();
        return ((Collection<?>) group.get("members")).stream().map(Viewable.class::cast).toList();
    }

    private static WikidataDynamicObject entity(String qid, String name, String type) {
        var value = new WikidataDynamicObject(qid, name);
        value.type(type);
        value.enwikiTitle(name);
        return value;
    }
}
