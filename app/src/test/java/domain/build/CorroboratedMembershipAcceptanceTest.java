package domain.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.BuildOperation;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupClassSpec;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.curation.TableMembershipReview;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.RelationRoute;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikidata.WikidataRouteRelation;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.membership.CorroboratedMembership;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataSource;
import domain.provenance.WikidataStatementSource;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableStore;
import quiz.web.sources.GeneratedSource;
import work.QueryContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The Review/Build/Remap/HTTP acceptance slice uses fixed, already-resolved source membership. */
class CorroboratedMembershipAcceptanceTest {
    private static final String OWNER = "Q727053";
    private static final List<String> FOUR = List.of("Q1128502", "Q1141220", "Q1164867", "Q1344074");
    private static final List<String> NAMES = List.of("Imsety", "Hapy", "Duamutef", "Qebehsenuef");
    private static final String ARTICLE = "https://en.wikipedia.org/wiki/Four_sons_of_Horus";
    @TempDir Path root;

    @Test void reviewBuildRemapAndTheWebKeepTheSameTypedMembershipAndProof() throws Exception {
        var fixture = fixture(false, FOUR);
        var preview = fixture.preview();
        var model = fixture.reload();
        var sources = BuildSources.of(model, ProjectBuild.plan(model, fixture.storage()));
        for (String provider : List.of("Wikidata", "Wikipedia")) {
            var source = sources.stream().filter(value -> value.name().equals(provider)).findFirst().orElseThrow();
            assertTrue(source.contributions().stream().filter(value -> value.target().equals("DeityGroup.members"))
                    .anyMatch(value -> value.provides().contains("group-side list")), provider);
        }
        assertEquals(CorroboratedMembership.Rule.AGREED_LISTS, preview.decision().rule());
        assertEquals(FOUR, ids(preview.decision()));
        assertEquals(2, preview.evidence().size());
        assertTrue(preview.evidence().stream().flatMap(value -> value.sources().stream())
                .anyMatch(url -> url.endsWith("1387857680")));
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        var saved = fixture.savedOwner();
        assertEquals(preview.decision(), saved.membershipDecisions().get("members"));
        assertEquals(FOUR, members(saved));

        // Remap has no datasource context; it consumes the exact saved membership.
        var reloaded = fixture.reload();
        var loaded = ProjectLoad.load(reloaded, fixture.storage(), fixture.snapshot(), null).run();
        try {
            var remapped = new GenerationPipeline().remap(loaded, reloaded);
            try {
                var raw = remapped.dynamicObjects().stream().filter(value -> OWNER.equals(value.qid()))
                        .findFirst().orElseThrow();
                assertEquals(preview.decision(), raw.membershipDecisions().get("members"));
                var owner = remapped.instances().stream().filter(value -> OWNER.equals(value.getIdentifier()))
                        .findFirst().orElseThrow();
                assertEquals(FOUR, members(owner));
                assertEquals(Set.of("EgyptianDeity"), memberTypes(owner));
            } finally {
                remapped.runtime().close();
            }
        } finally {
            loaded.runtime().close();
        }
        JsonNode web = fixture.webCard();
        var memberField = web.path("fields").iterator();
        JsonNode field = null;
        while (memberField.hasNext()) {
            JsonNode next = memberField.next();
            if ("members".equals(next.path("name").asText())) field = next;
        }
        assertNotNull(field, web::toPrettyString);
        var refs = new ArrayList<String>();
        for (var ref : field.path("refs")) {
            assertEquals("EgyptianDeity", ref.path("type").asText(), ref::toPrettyString);
            refs.add(ref.path("name").asText());
        }
        assertEquals(NAMES, refs);
        fixture.checkWebMembers();
    }

    @Test void savedMembershipCanStillBeReviewedWhenBuildHasNothingToDo() throws Exception {
        var fixture = fixture(false, FOUR);
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        var next = fixture.build();
        assertEquals(ProjectBuild.State.CURRENT, next.outcome());
        assertTrue(next.steps().stream().allMatch(step -> step.action() == ProjectBuild.Action.REUSED));
        var review = fixture.preview();
        assertEquals(FOUR, ids(review.decision()));
        assertEquals(2, review.evidence().size());
    }

    @Test void confirmingAnExistingIdentityKeepsBuildCurrent() throws Exception {
        var fixture = fixture(false, FOUR);
        var curation = ManualCuration.forSnapshot(fixture.snapshot());
        curation.save();
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        var model = fixture.reload();
        var decision = new TableMembershipReview.Decision(
                new CorroboratedMembership.Site(new CorroboratedMembership.Identity(
                        model.findClass("DeityGroup").declarationId(), OWNER), "members"),
                new CorroboratedMembership.Identity(
                        model.findClass("EgyptianDeity").declarationId(), FOUR.getFirst()),
                List.of("retained-table-claim"));
        curation.confirmMembershipIdentity(decision);

        var plan = ProjectBuild.plan(model, fixture.storage());
        assertTrue(plan.stream().allMatch(step -> step.state() == ProjectBuild.State.CURRENT), plan::toString);
        var repeated = fixture.build();
        assertEquals(ProjectBuild.State.CURRENT, repeated.outcome());
        assertTrue(repeated.steps().stream().allMatch(step -> step.action() == ProjectBuild.Action.REUSED));
        assertEquals(FOUR, members(fixture.savedOwner()));

        curation.put("DeityGroup", OWNER, "members", "Q49012", Correction.MANUAL,
                Correction.REFERENCE_COLLECTION, CorrectionPolicy.ADD_TO_COLLECTION, null, "EgyptianDeity");
        curation.save();
        var edited = ProjectBuild.plan(model, fixture.storage());
        assertTrue(edited.stream().anyMatch(step -> step.operation().kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT
                && step.state() == ProjectBuild.State.STALE), edited::toString);
    }

    @Test void recordedSharedOriginCountsOnceEvenWhenTheFourMembersDoNotChange() throws Exception {
        var fixture = fixture(true, FOUR);
        var preview = fixture.preview();
        assertEquals(CorroboratedMembership.Rule.SINGLE_LIST, preview.decision().rule());
        assertEquals(2, preview.evidence().size(), "both records remain inspectable");
        assertEquals(1, preview.evidence().stream().map(CorroboratedMembership.Evidence::origin).distinct().count());
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        assertEquals(FOUR, members(fixture.savedOwner()));
        assertEquals(preview.decision(), fixture.savedOwner().membershipDecisions().get("members"));
    }

    @Test void wikipediaAndRouteLinksWithoutLoadedMembersAreReportedButDoNotBlockBuild() throws Exception {
        var fixture = fixture(false, FOUR);
        fixture.retainRow(FOUR, "Duat");
        fixture.pool().getFirst().addWikidataRelationRouteMatch(new WikidataRelationRouteMatch(
                "DeityGroup", "members", "listed-members", "Listed members",
                new WikidataSource("Q9999", "Unloaded candidate"),
                WikidataRelationRouteMatch.Status.MATCHED, List.of()));
        fixture.checkpoint();
        var assessment = fixture.preview();
        assertEquals(FOUR, ids(assessment.decision()));
        assertEquals(List.of("Unloaded candidate (Q9999)", "Duat"), assessment.evidence().stream()
                .flatMap(evidence -> evidence.setAside().stream()).map(CorroboratedMembership.SetAside::label).toList());
        var messages = new ArrayList<String>();
        assertEquals(ProjectBuild.State.CURRENT,
                ProjectBuild.run(fixture.reload(), fixture.storage(), offline(), messages::add).outcome());
        assertEquals(assessment.decision(), fixture.savedOwner().membershipDecisions().get("members"));
        assertTrue(messages.stream().anyMatch(message -> message.contains("set aside 1") && message.contains("Duat")));
        assertTrue(messages.stream().anyMatch(message -> message.contains("set aside 1")
                && message.contains("Unloaded candidate")));
    }

    @Test void aReviewedConflictSurvivesReopeningButChangedEvidenceStopsWithoutReplacingTheOutput() throws Exception {
        var fixture = fixture(false, FOUR.subList(0, 3));
        var preview = fixture.preview();
        assertTrue(preview.awaitingDecision());
        byte[] before = Files.readAllBytes(fixture.snapshot().toPath());
        assertEquals(ProjectBuild.State.AWAITING_DECISION, fixture.build().outcome());
        assertArrayEquals(before, Files.readAllBytes(fixture.snapshot().toPath()));

        int choice = preview.choices().getFirst().members().size() == 4 ? 0 : 1;
        MembershipBuild.saveChoice(ManualCuration.forSnapshot(fixture.snapshot()), preview, choice);
        assertEquals(List.of(preview.choose(choice)),
                ManualCuration.forSnapshot(fixture.snapshot()).membershipReviewChoices());
        var reopened = fixture.preview();
        assertEquals(preview.evidenceKey(), reopened.evidenceKey());
        assertEquals(CorroboratedMembership.Rule.REVIEWED, reopened.decision().rule());
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        assertEquals(reopened.decision(), fixture.savedOwner().membershipDecisions().get("members"));
        assertEquals(FOUR, members(fixture.savedOwner()));

        // Change the retained upstream evidence, not the last published snapshot.
        fixture.retainRow(FOUR.subList(0, 2));
        fixture.checkpoint();
        byte[] published = Files.readAllBytes(fixture.snapshot().toPath());
        assertEquals(ProjectBuild.State.AWAITING_DECISION, fixture.build().outcome());
        assertArrayEquals(published, Files.readAllBytes(fixture.snapshot().toPath()));
        assertEquals(FOUR, members(fixture.savedOwner()));
    }

    @Test void authoritativeCuratedMembershipSurvivesBuildWithoutBlockingOtherGroups() throws Exception {
        var fixture = fixture(false, FOUR);
        var curated = fixture.pool().getFirst();
        var second = entity("Q2", "Second group", "DeityGroup");
        second.infoboxEvidence(curated.infoboxParameters(), true, true);
        fixture.pool().add(second);
        var curation = ManualCuration.forSnapshot(fixture.snapshot());
        curation.restore(new Correction("DeityGroup", OWNER, "members", FOUR.get(2),
                "Reviewed article", Correction.REFERENCE, CorrectionPolicy.ADD_TO_COLLECTION,
                null, "EgyptianDeity"));
        curation.save();
        fixture.checkpoint();

        assertEquals(CorroboratedMembership.Rule.CURATED, fixture.preview().decision().rule());
        byte[] before = Files.readAllBytes(curation.file().toPath());
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        assertArrayEquals(before, Files.readAllBytes(curation.file().toPath()));
        assertEquals(List.of(FOUR.getFirst()), members(fixture.savedOwner()),
                "the policy did not replace the authored group's underlying field");
        var opened = domain.transform.app.DomainCatalog.openProject(fixture.snapshot(), fixture.modelFile(), fixture.storage());
        assertEquals(List.of(FOUR.getFirst(), FOUR.get(2)), members(opened.instancesOf("DeityGroup").stream()
                .filter(value -> OWNER.equals(value.getIdentifier())).findFirst().orElseThrow()));
        assertEquals(FOUR, members(opened.instancesOf("DeityGroup").stream()
                .filter(value -> "Q2".equals(value.getIdentifier())).findFirst().orElseThrow()));
    }

    @Test void anExplicitRetainedSentenceSuppliesAGroupListAndChangingItLeavesTheSavedOutputAlone() throws Exception {
        var fixture = fixture(false, FOUR);
        var owner = entity(OWNER, "Four sons of Horus", "DeityGroup");
        owner.infoboxEvidence(null, true, true);
        fixture.pool().set(0, owner);
        var article = sentenceArticle(3, "1387857680");
        owner.wikipediaArticleEvidence(article, true);
        fixture.checkpoint();
        assertEquals(CorroboratedMembership.Rule.NO_CLAIMS, fixture.preview().decision().rule(),
                "an unselected sentence is never treated as membership");

        var curation = ManualCuration.forSnapshot(fixture.snapshot());
        var sentence = WikipediaSentenceLinks.sentences(article.sections().getFirst().blocks().getFirst()).getFirst();
        var choice = new CorroboratedMembership.WikipediaSentenceList(
                MembershipBuild.site(fixture.reload(), owner, "members"),
                article.document().documentId(), sentence.contentKey());
        curation.saveMembershipSentenceList(choice);
        curation.save();
        assertEquals(List.of(choice), ManualCuration.forSnapshot(fixture.snapshot()).membershipSentenceLists());

        var reviewed = fixture.preview().decision();
        assertEquals(CorroboratedMembership.Rule.SINGLE_LIST, reviewed.rule());
        assertEquals(FOUR.subList(0, 3), ids(reviewed));
        assertEquals(List.of("https://en.wikipedia.org/wiki/Special:PermanentLink/1387857680"),
                reviewed.evidence().getFirst().sources());
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        assertEquals(reviewed, fixture.savedOwner().membershipDecisions().get("members"));

        var next = entity(OWNER, "Four sons of Horus", "DeityGroup");
        next.infoboxEvidence(null, true, true);
        fixture.pool().set(0, next);
        fixture.checkpoint();
        assertEquals(ids(reviewed), ids(fixture.preview().decision()), "an unread checkpoint reuses the saved article");
        assertEquals(ProjectBuild.State.CURRENT, fixture.build().outcome());
        assertNotNull(fixture.savedOwner().wikipediaArticle());

        next.wikipediaArticleEvidence(sentenceArticle(2, "1387857681"), true);
        fixture.checkpoint();
        byte[] before = Files.readAllBytes(fixture.snapshot().toPath());
        var stopped = fixture.build();
        assertEquals(ProjectBuild.State.INCOMPLETE, stopped.outcome());
        assertTrue(stopped.steps().stream().anyMatch(step -> step.detail().contains("sentence is missing or changed")));
        assertArrayEquals(before, Files.readAllBytes(fixture.snapshot().toPath()));
    }

    @Test void buildFetchesOnlyTheSelectedArticleWhenNeitherCheckpointNorSnapshotHasIt() throws Exception {
        var fixture = fixture(false, FOUR);
        var owner = entity(OWNER, "Four sons of Horus", "DeityGroup");
        owner.infoboxEvidence(null, true, true);
        fixture.pool().set(0, owner);
        var other = entity("Q2", "No article selected for this group", "DeityGroup");
        other.infoboxEvidence(null, true, true);
        fixture.pool().add(other);
        fixture.checkpoint();
        String response = """
                {"parse":{"title":"Four sons of Horus","revid":1387857680,"text":
                "<h2>Members</h2><p>The group consisted of <a href='/wiki/Imsety'>Imsety</a>, <a href='/wiki/Hapy'>Hapy</a>, and <a href='/wiki/Duamutef'>Duamutef</a>.</p>"}}
                """;
        var article = new wikipedia.WikipediaArticleClient(uri -> response)
                .structuredByTitle(owner.enwikiTitle()).execute(new QueryContext()).article().structuredArticle();
        var sentence = article.sections().stream().flatMap(section -> section.blocks().stream())
                .flatMap(block -> WikipediaSentenceLinks.sentences(block).stream()).findFirst().orElseThrow();
        var curation = ManualCuration.forSnapshot(fixture.snapshot());
        curation.saveMembershipSentenceList(new CorroboratedMembership.WikipediaSentenceList(
                MembershipBuild.site(fixture.reload(), owner, "members"),
                article.document().documentId(), sentence.contentKey()));
        var unread = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, fixture::preview);
        assertTrue(unread.getMessage().contains("article has not been retained"), unread::getMessage);

        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var context = new QueryContext().with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
            assertTrue(uri.getQuery().contains("page=Four sons of Horus"), uri::toString);
            requests.incrementAndGet();
            return response;
        });
        var result = ProjectBuild.run(fixture.reload(), fixture.storage(), context, null);
        assertEquals(ProjectBuild.State.CURRENT, result.outcome(), result.steps()::toString);
        assertEquals(1, requests.get());
        assertEquals(FOUR.subList(0, 3), members(fixture.savedOwner()));
        assertEquals(1387857680, Integer.parseInt(fixture.savedOwner().wikipediaArticle().document().revision()));
    }

    private static WikipediaArticle sentenceArticle(int memberCount, String revision) {
        var text = new StringBuilder("The group consisted of ");
        var links = new ArrayList<WikipediaArticle.ArticleLink>();
        for (String name : NAMES.subList(0, memberCount)) {
            if (!links.isEmpty()) text.append(", ");
            int start = text.length();
            text.append(name);
            links.add(new WikipediaArticle.ArticleLink(name, name, start, text.length()));
        }
        text.append('.');
        var block = new WikipediaArticle.Block("Paragraph", WikipediaArticle.Block.Kind.PARAGRAPH,
                text.toString(), links, 0, text.length());
        var document = new domain.datasource.evidence.SourceDocument("Wikipedia (English)", "Four_sons_of_Horus",
                "Four sons of Horus", ARTICLE, revision, null, "2026-11-29T00:00:00Z");
        return new WikipediaArticle(document, text.toString(), List.of(),
                List.of(new WikipediaArticle.Section("Members", 2, List.of(block), List.of(), 0, text.length())));
    }

    private Fixture fixture(boolean sharedOrigin, List<String> wiki) throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var model = new GeneratedProjectModel();
        model.name("Four Sons of Horus acceptance");
        var group = model.getOrCreateClass("DeityGroup");
        model.rootClass(group);
        group.seedQids().add(OWNER);
        var deity = model.getOrCreateClass("EgyptianDeity");
        var field = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(deity.className());
        field.corroboratedMembership(true);
        group.groupSpec(new GroupClassSpec("members"));
        var listed = new RelationRoute("listed-members", "Listed members", List.of(new RelationRoute.Step(
                new WikidataRouteRelation(WikidataRouteRelation.Kind.PROPERTY, "P527").relation(), GraphTraversalDirection.OUTGOING)),
                CorroboratedMembership.Kind.GROUP_LIST);
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                group.className(), field.name(), SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe(WikidataDatasourceProvider.ID, WikidataDatasourceProvider.RELATION_ROUTES,
                        Map.of(WikidataDatasourceProvider.ROUTES_PARAMETER, new WikidataRelationRouteSpec(List.of(listed)).toJson()))));
        FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(
                group.className(), field.name(), SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.INFOBOX_ROW_LINKS,
                        Map.of("property", "Rendered.Members", WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND, "GROUP_LIST"))));
        var generate = new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, "");
        model.buildOperations(List.of(generate, new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var owner = entity(OWNER, "Four sons of Horus", "DeityGroup");
        var pool = new ArrayList<>(List.of(owner));
        for (int i = 0; i < FOUR.size(); i++) {
            var member = entity(FOUR.get(i), NAMES.get(i), "EgyptianDeity");
            pool.add(member);
            String statementId = OWNER + "$" + (i + 1);
            var references = sharedOrigin
                    ? List.of(new WikidataStatementSource.Reference("r", Map.of("P854", List.of(ARTICLE)))) : List.<WikidataStatementSource.Reference>of();
            owner.addWikidataStatementSource(new WikidataStatementSource(statementId, OWNER, "P527",
                    member.qid(), member.getDisplayName(), "normal", Map.of(), references));
            owner.addWikidataRelationRouteMatch(new WikidataRelationRouteMatch(group.className(), field.name(),
                    listed.id(), listed.label(), new WikidataSource(member.qid(), member.getDisplayName()),
                    WikidataRelationRouteMatch.Status.MATCHED, List.of(statementId)));
        }
        pool.add(entity("Q49012", "Not a member of this group", "EgyptianDeity"));
        owner.put("members", List.of(pool.get(1)));
        var fixture = new Fixture(model, storage, generate, pool);
        fixture.retainRow(wiki);
        ProjectSave.plan(new ProjectSave.Input(model, new ProjectSave.Run(pool, List.of(), null, model.copy()),
                null, List.of()), storage).write();
        fixture.checkpoint();
        return fixture;
    }

    private record Fixture(GeneratedProjectModel model, DomainStorage storage, BuildOperation generate,
                           List<WikidataDynamicObject> pool) {
        java.io.File snapshot() { return storage.snapshotFile(model.name()); }
        java.io.File modelFile() { return storage.modelFileOf(model.name()); }

        GeneratedProjectModel reload() throws Exception {
            return new GeneratedProjectModelStore().load(modelFile());
        }

        void retainRow(List<String> ids, String... additionalLinks) {
            var links = new ArrayList<WikipediaArticle.ArticleLink>();
            var text = new StringBuilder();
            var names = new ArrayList<>(ids.stream().map(id -> NAMES.get(FOUR.indexOf(id))).toList());
            names.addAll(List.of(additionalLinks));
            for (String name : names) {
                if (!text.isEmpty()) text.append(", ");
                int start = text.length();
                text.append(name);
                links.add(new WikipediaArticle.ArticleLink(name, name, start, text.length()));
            }
            // The offline fixture supplies the resolved names from the pinned lead,
            // projected as a retained membership row, not a claim that the live infobox has this key.
            pool.getFirst().infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured("", Map.of(),
                    Map.of("Members", new WikipediaFragment(text.toString(), links, List.of())),
                    "Four sons of Horus", "1387857680"), true, true);
        }

        void checkpoint() throws Exception {
            GenerationStepOutputStore.of(storage, model.name(), generate.declarationId()).save(model,
                    pool, List.of(), SelfReferenceLedger.EMPTY, GraphDiscoveryState.EMPTY, Map.of());
        }

        CorroboratedMembership.Assessment preview() throws Exception {
            var current = reload();
            return ProjectBuild.inspectMembership(current, storage, ManualCuration.forSnapshot(snapshot()),
                    offline()).getFirst().assessment();
        }

        ProjectBuild.Report build() throws Exception {
            return ProjectBuild.run(reload(), storage, offline(), null);
        }

        WikidataDynamicObject savedOwner() throws Exception {
            return ProjectLoad.read(snapshot()).memberRoots().stream()
                    .filter(value -> OWNER.equals(value.qid())).findFirst().orElseThrow();
        }

        JsonNode webCard() throws Exception {
            return web(server -> get(server, "/api/viewable/DeityGroup/" + OWNER));
        }

        void checkWebMembers() throws Exception {
            web(server -> {
                var group = groupWithId(get(server, "/api/groups?type=EgyptianDeity"), OWNER);
                assertNotNull(group);
                assertEquals(4, group.path("count").asInt());
                String key = java.net.URLEncoder.encode(group.path("fullName").asText(),
                        java.nio.charset.StandardCharsets.UTF_8);
                List<String> ids = new ArrayList<>();
                for (var ref : get(server, "/api/viewables?type=EgyptianDeity&group=" + key)) {
                    assertEquals("EgyptianDeity", ref.path("type").asText(), ref::toPrettyString);
                    ids.add(ref.path("id").asText());
                }
                assertEquals(FOUR, ids);
                return null;
            });
        }

        private static JsonNode groupWithId(JsonNode group, String id) {
            if (id.equals(group.path("ref").path("id").asText())) return group;
            for (var child : group.path("children")) {
                var match = groupWithId(child, id);
                if (match != null) return match;
            }
            return null;
        }

        private static JsonNode get(ViewableHttpServer server, String path) throws Exception {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path)).build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            return new ObjectMapper().readTree(response.body());
        }

        @FunctionalInterface
        private interface Request { JsonNode run(ViewableHttpServer server) throws Exception; }

        private JsonNode web(Request request) throws Exception {
            var store = new ViewableStore();
            for (String type : List.of("DeityGroup", "EgyptianDeity")) {
                store.register(new GeneratedSource(type, snapshot(), modelFile()));
            }
            var server = new ViewableHttpServer(store);
            server.start(0);
            try {
                return request.run(server);
            } finally {
                server.stop();
            }
        }
    }

    private static QueryContext offline() {
        return new QueryContext().with(wikipedia.WikipediaArticleClient.Fetcher.class, uri -> {
            throw new AssertionError("No Wikipedia request is allowed: " + uri);
        });
    }

    private static WikidataDynamicObject entity(String qid, String name, String type) {
        var value = new WikidataDynamicObject(qid, name);
        value.type(type);
        value.enwikiTitle(name);
        return value;
    }

    private static List<String> ids(CorroboratedMembership.Decision decision) {
        return decision.members().stream().map(CorroboratedMembership.Identity::id).toList();
    }

    private static List<String> members(Viewable group) {
        return memberViewables(group).stream().map(Viewable::getIdentifier).toList();
    }

    private static Set<String> memberTypes(Viewable group) {
        return memberViewables(group).stream().map(Viewable::identityTypeName).collect(java.util.stream.Collectors.toSet());
    }

    private static List<Viewable> memberViewables(Viewable group) {
        var field = FieldSet.of(group).read("members");
        return field instanceof java.util.Collection<?> items
                ? items.stream().map(Viewable.class::cast).toList() : List.of();
    }
}
