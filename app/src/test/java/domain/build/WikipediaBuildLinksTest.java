package domain.build;

import dataset.DomainStorage;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.config.BuildOperation;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.curation.InfoboxLinkDecision;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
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

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Build uses the final typed pool and saves nothing on an unresolved source conflict. */
class WikipediaBuildLinksTest {
    @TempDir Path root;

    @Test void buildAddsOnlyLoadedCompatibleNewMembersAndKeepsExistingValues() throws Exception {
        var fixture = fixture(false);
        var logs = new ArrayList<String>();
        var context = new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            throw new AssertionError("No review is needed: " + conflict);
        });
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), context, logs::add);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome());
        assertEquals(List.of("Q169040", "Q29409", "Q170569"), savedMembers(fixture));
        assertTrue(logs.stream().anyMatch(line -> line.contains("added 1")
                && line.contains("1 links with no loaded compatible target")), logs.toString());
        assertEquals(ProjectBuild.Action.RAN,
                ProjectBuild.run(fixture.model(), fixture.storage(), context, null)
                        .steps().getLast().action(), "the save step runs on every build");
    }

    @Test void buildConflictStopsWithoutChangingSnapshotAndAnExplicitChoiceResumesTheBuild()
            throws Exception {
        var fixture = fixture(true);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var before = Files.readString(snapshot);
        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome());
        assertTrue(stopped.steps().getLast().detail().contains("Q170569"));
        assertEquals(before, Files.readString(snapshot));
        var asked = new AtomicInteger();
        var context = new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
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
        var decisions = curation(fixture).infoboxLinkDecisions();
        assertEquals(1, decisions.size());
        var decision = decisions.getFirst();
        assertEquals(InfoboxLinkDecision.Action.USE_TARGET, decision.action());
        assertEquals(new InfoboxLinkDecision.Instance(
                fixture.model().findClass("DeityRole").declarationId(), "Q170569"), decision.target());
        assertTrue(completed.files().contains(curation(fixture).file().getPath()));
        assertTrue(curation(fixture).corrections().isEmpty(), "a choice is not a field correction");
        assertEquals(ProjectBuild.Action.RAN,
                ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null)
                        .steps().getLast().action());
        assertEquals(List.of("DeityRole:Q170569", "EgyptianDeity:Q169040", "EgyptianDeity:Q29409"),
                members(fixture).stream().map(member -> member.typeName() + ":" + member.getIdentifier())
                        .sorted().toList());

        // Start again from the original members to prove Build applies the saved decision.
        Files.writeString(snapshot, before);
        changeUnrelatedCuration(fixture);
        var replay = ProjectBuild.run(fixture.model(), fixture.storage(), noReview(), null);
        assertEquals(ProjectBuild.State.CURRENT, replay.outcome(), replay::toString);
        assertEquals(ProjectBuild.Action.RAN, replay.steps().getFirst().action());
        assertEquals(ProjectBuild.Action.RAN, replay.steps().getLast().action());
        assertEquals("DeityRole", members(fixture).getLast().typeName(),
                "the saved choice keeps the selected representation");
        assertEquals(decisions, curation(fixture).infoboxLinkDecisions());
    }

    @Test void skippingAnAmbiguousInfoboxLinkIsRememberedAndNotAFieldEdit() throws Exception {
        var fixture = fixture(true);
        // Open a curation editor before Build; its later unrelated save must keep Build's choice.
        var alreadyOpen = curation(fixture);
        var reviewed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> WikipediaBuildLinks.Review.SKIP), null);
        assertEquals(ProjectBuild.State.CURRENT, reviewed.outcome(), reviewed::toString);
        assertEquals(List.of("Q169040", "Q29409"), savedMembers(fixture));
        var decision = curation(fixture).infoboxLinkDecisions().getFirst();
        assertEquals(InfoboxLinkDecision.Action.SKIP_LINK, decision.action());
        assertFalse(curation(fixture).corrections().stream().anyMatch(c -> c.field().equals("members")));

        alreadyOpen.put("Q111", "comment", "unrelated correction");
        alreadyOpen.save();
        var replay = ProjectBuild.run(fixture.model(), fixture.storage(), noReview(), null);
        assertEquals(ProjectBuild.State.CURRENT, replay.outcome(), replay::toString);
        assertEquals(ProjectBuild.Action.RAN, replay.steps().getLast().action());
        assertEquals(List.of("Q169040", "Q29409"), savedMembers(fixture));
        assertEquals(List.of(decision), curation(fixture).infoboxLinkDecisions());
    }

    @Test void changingTheRetainedRowStopsAnUnattendedBuildWithoutReplacingTheLastGoodSnapshot()
            throws Exception {
        var fixture = fixture(true);
        var reviewed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> WikipediaBuildLinks.Review.SKIP), null);
        assertEquals(ProjectBuild.State.CURRENT, reviewed.outcome());
        var path = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var pool = new domain.runtime.WikidataDynamicObjectJsonStore().loadAll(path.toFile());
        var owner = pool.stream().filter(value -> value.qid().equals("Q233458")).findFirst().orElseThrow();
        var row = owner.infoboxParameters().renderedFragment(InfoboxParameters.Key.parse("Rendered.Members"));
        // Same owner, row key, link target, set of choices and revision; it is the changed
        // retained row that must invalidate the decision.
        retainRow(owner, new WikipediaFragment(row.text() + " (revised)", row.links(), row.media()));
        saveInput(fixture, pool);
        var before = Files.readAllBytes(path);
        var decisions = curation(fixture).infoboxLinkDecisions();

        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome(), stopped::toString);
        assertEquals(ProjectBuild.Action.STOPPED, stopped.steps().getLast().action());
        assertTrue(stopped.steps().getLast().detail().contains("Atum"));
        assertArrayEquals(before, Files.readAllBytes(path));
        assertEquals(decisions, curation(fixture).infoboxLinkDecisions());
        assertFalse(stopped.files().contains(curation(fixture).file().getPath()));

        var renewed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> 0), null);
        assertEquals(ProjectBuild.State.CURRENT, renewed.outcome(), renewed::toString);
        var replacement = curation(fixture).infoboxLinkDecisions().getFirst();
        assertEquals(1, curation(fixture).infoboxLinkDecisions().size());
        assertEquals(InfoboxLinkDecision.Action.USE_TARGET, replacement.action());
        assertFalse(decisions.getFirst().evidence().equals(replacement.evidence()));
    }

    @Test void stoppingAtTheNextConflictKeepsTheEarlierExplicitSkip() throws Exception {
        var fixture = fixture(true);
        var pool = new ArrayList<>(new domain.runtime.WikidataDynamicObjectJsonStore().loadAll(
                fixture.storage().snapshotFile(fixture.model().name())));
        var ogdoad = entity("Q265177", "Ogdoad", "DeityGroup");
        retainRow(ogdoad, new WikipediaFragment("Atum",
                List.of(new WikipediaArticle.ArticleLink("Atum", "Atum", 0, 4)), List.of()));
        pool.add(ogdoad);
        saveInput(fixture, pool);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var before = Files.readAllBytes(snapshot);

        var first = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(WikipediaBuildLinks.Review.class, conflict -> conflict.owner().startsWith("Ennead")
                        ? WikipediaBuildLinks.Review.SKIP : WikipediaBuildLinks.Review.STOP), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, first.outcome(), first::toString);
        assertArrayEquals(before, Files.readAllBytes(snapshot));
        var decisions = curation(fixture).infoboxLinkDecisions();
        assertEquals(1, decisions.size());
        assertEquals("Q233458", decisions.getFirst().site().owner().id());
        assertTrue(first.files().contains(curation(fixture).file().getPath()));

        var next = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext(), null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, next.outcome(), next::toString);
        assertTrue(next.steps().getLast().detail().contains("Ogdoad"),
                "the unattended build must get past the already reviewed Ennead link");
        assertEquals(decisions, curation(fixture).infoboxLinkDecisions());
        assertArrayEquals(before, Files.readAllBytes(snapshot));
    }

    @Test void aReviewDoesNotOverwriteCurationSavedWhileTheQuestionWasOpen() throws Exception {
        var fixture = fixture(true);
        var path = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        var before = Files.readAllBytes(path);
        var context = new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            changeUnrelatedCuration(fixture);
            return WikipediaBuildLinks.Review.SKIP;
        });
        assertThrows(domain.persistence.ProjectSaveGuard.Conflict.class,
                () -> ProjectBuild.run(fixture.model(), fixture.storage(), context, null));
        assertArrayEquals(before, Files.readAllBytes(path));
        assertTrue(curation(fixture).infoboxLinkDecisions().isEmpty());
        assertEquals("unrelated correction", curation(fixture).corrections().getFirst().value());
    }

    private static QueryContext noReview() {
        return new QueryContext().with(WikipediaBuildLinks.Review.class, conflict -> {
            throw new AssertionError("The saved choice should be reused: " + conflict);
        });
    }

    private static ManualCuration curation(Fixture fixture) {
        return ManualCuration.forSnapshot(fixture.storage().snapshotFile(fixture.model().name()));
    }

    private static void changeUnrelatedCuration(Fixture fixture) throws Exception {
        var curation = curation(fixture);
        curation.put("Q111", "comment", "unrelated correction");
        curation.save();
    }

    private static void saveInput(Fixture fixture, List<WikidataDynamicObject> pool) throws Exception {
        var model = fixture.model();
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model.copy()), null, List.of()),
                fixture.storage()).write();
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

    @Test void buildUsesOnlyTheConfiguredSentencesLinksAndRetainsTheArticle() throws Exception {
        var fixture = sentenceFixture(false);
        var reads = new AtomicInteger();
        var context = articleContext(reads, TRIAD_HTML).with(WikipediaBuildLinks.Review.class,
                conflict -> { throw new AssertionError("No review is needed: " + conflict); });
        var report = ProjectBuild.run(fixture.model(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report::toString);
        assertEquals(List.of("Q58373", "Q29409", "Q190521"),
                members(fixture, "Q2984900").stream().map(Viewable::getIdentifier).toList());
        assertNull(savedOwner(fixture, "Q2984900").get("members"), "Build leaves the class field alone");
        assertEquals("1353673520", savedOwner(fixture, "Q2984900").wikipediaArticle().document().revision());
        assertTrue(members(fixture, "Q1518117").isEmpty(), "keep an untargeted group with no members");
        assertEquals(1, reads.get());
        assertEquals(ProjectBuild.Action.RAN,
                ProjectBuild.run(fixture.model(), fixture.storage(), context, null)
                        .steps().getLast().action());
        assertEquals(1, reads.get(), "the recipe reads the retained article on the next build");
    }

    @Test void aBuildOnSavedInstancesUsesTheirRetainedArticle() throws Exception {
        var fixture = sentenceFixture(false);
        var pool = new domain.runtime.WikidataDynamicObjectJsonStore().loadAll(
                fixture.storage().snapshotFile(fixture.model().name()));
        var thebanTriad = pool.stream().filter(value -> value.qid().equals("Q2984900"))
                .findFirst().orElseThrow();
        WikipediaArticleAcquisition.retain(List.of(thebanTriad), articleContext(new AtomicInteger(), TRIAD_HTML));
        ProjectSave.plan(new ProjectSave.Input(fixture.model(),
                new ProjectSave.Run(pool, List.of(), null, fixture.model().copy()),
                null, List.of()), fixture.storage()).write();

        var report = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
                    throw new AssertionError("Use the saved revision, not a new parse: " + uri);
                }), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report::toString);
        assertEquals(ProjectBuild.Action.RAN, report.steps().getFirst().action());
        assertEquals(List.of("Q58373", "Q29409", "Q190521"),
                members(fixture, "Q2984900").stream().map(Viewable::getIdentifier).toList());
    }

    @Test void aMissingSentenceKeepsTheEmptyGroupAndAReadFailureIsNotAnEmptyAnswer() throws Exception {
        var fixture = sentenceFixture(false);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        String before = Files.readString(snapshot);
        var failed = ProjectBuild.run(fixture.model(), fixture.storage(), new QueryContext()
                .with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
                    throw new java.io.IOException("provider failed");
                }), null);
        assertEquals(ProjectBuild.State.INCOMPLETE, failed.outcome());
        assertEquals(before, Files.readString(snapshot));

        List<String> log = new ArrayList<>();
        var empty = ProjectBuild.run(fixture.model(), fixture.storage(),
                articleContext(new AtomicInteger(), "<h2>The triad</h2><p>No explicit list here.</p>"), log::add);
        assertEquals(ProjectBuild.State.CURRENT, empty.outcome());
        assertTrue(members(fixture, "Q2984900").isEmpty());
        assertTrue(log.stream().anyMatch(line -> line.contains("kept the existing group and members")));
        assertTrue(savedOwner(fixture, "Q2984900").wikipediaArticleAnswered());
    }

    @Test void ambiguousSentenceMembersStopBeforeSavingUntilAnExplicitDecision() throws Exception {
        var fixture = sentenceFixture(true);
        var snapshot = fixture.storage().snapshotFile(fixture.model().name()).toPath();
        String before = Files.readString(snapshot);
        var context = articleContext(new AtomicInteger(), TRIAD_HTML);
        var stopped = ProjectBuild.run(fixture.model(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.AWAITING_DECISION, stopped.outcome());
        assertEquals(before, Files.readString(snapshot));
        assertTrue(stopped.steps().getLast().detail().contains("Amun"));
        var reviewed = ProjectBuild.run(fixture.model(), fixture.storage(),
                context.with(WikipediaBuildLinks.Review.class, conflict -> {
                    assertEquals(2, conflict.choices().size());
                    assertTrue(conflict.article().endsWith("/1353673520"), conflict.article());
                    return WikipediaBuildLinks.Review.SKIP;
                }), null);
        assertEquals(ProjectBuild.State.CURRENT, reviewed.outcome());
        assertEquals(List.of("Q29409", "Q190521"),
                members(fixture, "Q2984900").stream().map(Viewable::getIdentifier).toList());
    }

    // A second sentence in the same paragraph and another section can link to other loaded records.
    private static final String TRIAD_HTML = """
            <h2>Unrelated</h2><p>The group consisted of <a href="/wiki/Atum">Atum</a>.</p>
            <h2>The triad</h2><p>The group consisted of <a href="/wiki/Amun">Amun</a>,
            his consort <a href="/wiki/Mut">Mut</a> and their son <a href="/wiki/Khonsu">Khonsu</a>.
            They also appear next to <a href="/wiki/Atum">Atum</a>.</p>
            """;

    private static QueryContext articleContext(AtomicInteger reads, String html) {
        return new QueryContext().with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
            assertTrue(uri.toString().contains("Theban"), "only the configured owner is fetched: " + uri);
            reads.incrementAndGet();
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                    "parse", Map.of("title", "Theban Triad", "revid", 1353673520, "text", html)));
        });
    }

    private Fixture sentenceFixture(boolean ambiguous) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Theban Triad test");
        var group = model.getOrCreateClass("DeityGroup");
        group.seedQids().addAll(List.of("Q2984900", "Q1518117"));
        model.rootClass(group);
        var member = model.getOrCreateClass("DeityGroupMember");
        for (String type : List.of("EgyptianDeity", "DeityRole")) {
            model.getOrCreateClass(type).baseClassName(member.className());
        }
        var field = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(member.className());
        model.putGroupTemplate(new domain.config.GroupTemplate(group.className() + " groups", group, "", field.name(), ""));
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                group.className(), field.name(), SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.ARTICLE_SENTENCE_LINKS,
                        Map.of(WikipediaDatasourceProvider.SENTENCE_OWNER_QID, "Q2984900",
                                WikipediaDatasourceProvider.TABLE_SECTION, "The triad",
                                WikipediaDatasourceProvider.SENTENCE_PREFIX, "The group consisted of"))));
        var pool = new ArrayList<>(List.of(entity("Q2984900", "Theban Triad", "DeityGroup"),
                entity("Q1518117", "Hemsut", "DeityGroup"), entity("Q58373", "Amun", "EgyptianDeity"),
                entity("Q29409", "Mut", "EgyptianDeity"), entity("Q190521", "Khonsu", "EgyptianDeity"),
                entity("Q170569", "Atum", "EgyptianDeity")));
        if (ambiguous) pool.add(entity("Q58373", "Amun", "DeityRole"));
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model.copy()), null, List.of()), storage).write();
        return new Fixture(model, storage);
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
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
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
        if (!fixture.model().groupTemplates().isEmpty()) {
            var storage = fixture.storage();
            String project = fixture.model().name();
            var domain = DomainCatalog.openProject(storage.snapshotFile(project), storage.modelFile(project), storage);
            return ConfiguredGroups.membershipTarget(domain, "DeityGroup", qid, "members").directMembers();
        }
        var value = savedOwner(fixture, qid).get("members");
        return value == null ? List.of()
                : ((Collection<?>) value).stream().map(Viewable.class::cast).toList();
    }

    private static WikidataDynamicObject savedOwner(Fixture fixture, String qid) throws Exception {
        var saved = ProjectLoad.read(fixture.storage().snapshotFile(fixture.model().name()));
        return saved.memberRoots().stream().filter(v -> v.qid().equals(qid)).findFirst().orElseThrow();
    }

    private static WikidataDynamicObject entity(String qid, String name, String type) {
        var value = new WikidataDynamicObject(qid, name);
        value.type(type);
        value.enwikiTitle(name);
        return value;
    }
}
