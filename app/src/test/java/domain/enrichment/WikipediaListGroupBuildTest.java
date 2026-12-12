package domain.enrichment;

import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.build.BuildProcess;
import domain.build.BuildSources;
import domain.build.ProjectBuild;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupTemplate;
import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceRecipe;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaGroupListOperation;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaSectionImageGroupOperation;
import domain.curation.ManualCuration;
import domain.membership.CorroboratedMembership.Identity;
import domain.provenance.SourceIdentities;
import domain.runtime.WikidataDynamicObject;
import domain.transform.GroupSource;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.TransformController;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import process.ProcessRunner;
import process.ProcessStatus;
import process.ProcessWorkflowPipeline;
import wikipedia.WikipediaArticleClient;
import wikidata.explore.CommonsMedia;
import work.CancellationToken;
import work.QueryContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaListGroupBuildTest {
    private static final String ARTICLE = "List of pairs";
    private static final String PAIR = "Philemon and Baucis";
    private static final String STABLE_PAIR = "Alfa and Beta";
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path directory;

    @Test void buildPublishesResolvedGroupsAndKeepsChangedMembershipAndReviewAcrossReopen() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Pairs");
        var member = model.getOrCreateClass("Character");
        model.rootClass(member);
        var template = GroupTemplate.fromDatasource("pairs", "Mythological pairs", member,
                new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaGroupListOperation.ID,
                        Map.of("article", ARTICLE, "contextLinks", "Greek mythology", "memberProperty", "P527", "membersPerEntry", "2")));
        model.putGroupTemplate(template);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var storage = DomainStorage.in(directory.toFile());
        var file = storage.snapshotFile(model.name());
        var pool = List.of(character("Q23034982", "Philemon"), character("Q23034980", "Baucis"),
                character("Q1", "Alfa"), character("Q2", "Beta"), character("Q3", "Gamma"));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();

        String original = entry("<a href='/wiki/Philemon_and_Baucis'>Philemon and Baucis</a>")
                + entry("<a href='/wiki/Alfa'>Alfa</a> and <a href='/wiki/Beta'>Beta</a>")
                + entry("<a href='/wiki/Unknown'>Unknown</a> and <a href='/wiki/Alfa'>Alfa</a>")
                + entry("<a href='/wiki/Beta'>Beta</a> and <a href='/wiki/Alfa'>Alfa</a>");
        var process = new BuildProcess(model, storage);
        var planned = ProjectBuild.plan(model, storage);
        assertEquals(List.of(BuildOperation.Kind.FILL_GENERATED_GROUPS, BuildOperation.Kind.SAVE_PROJECT_RESULT),
                planned.stream().map(step -> step.operation().kind()).toList());
        assertEquals(planned.stream().map(step -> step.operation().declarationId()).toList(),
                process.pipeline().snapshot().stream().map(state -> state.phase().id()).toList());
        assertEquals(planned.stream().map(ProjectBuild.Step::description).toList(),
                process.pipeline().snapshot().stream().map(state -> state.phase().title()).toList());
        var executed = new ProcessRunner(context(original, 41), null, null).run(process, new CancellationToken());
        assertEquals(ProcessStatus.SUCCEEDED, executed.status(), executed.summary());
        assertTrue(process.pipeline().snapshot().stream()
                .allMatch(state -> state.status() == ProcessWorkflowPipeline.Status.COMPLETED));
        var first = executed.result();
        assertEquals(ProjectBuild.State.CURRENT, first.outcome());
        assertTrue(first.steps().stream().anyMatch(step -> step.detail().contains("1 entry waiting")));
        var saved = ProjectLoad.read(file).templateGroups().getFirst();
        assertEquals(3, saved.nodes().size());
        assertEquals(3, saved.nodes().stream().map(node -> node.id()).distinct().count(),
                "A distinct caption has its own identity even when the members match another entry");
        assertEquals(1, saved.reviewEntries().size());
        var known = saved.nodes().stream().filter(node -> PAIR.equals(node.label())).findFirst().orElseThrow();
        assertEquals("Q637209", known.id());
        assertEquals(Set.of("Q23034982", "Q23034980"), known.members().stream().map(ref -> ref.id()).collect(Collectors.toSet()));
        var textNode = saved.nodes().stream().filter(node -> STABLE_PAIR.equals(node.label())).findFirst().orElseThrow();
        assertTrue(textNode.id().startsWith("text:"));

        var curation = ManualCuration.forSnapshot(file);
        var originalPending = saved.reviewEntries().getFirst();
        assertEquals(List.of("Alfa"), originalPending.matchedMembers());
        var originalReview = ProjectBuild.membershipReview(model, storage, curation, new QueryContext());
        var available = originalReview.members(template.id());
        var alfa = new Identity(member.declarationId(), "Q1");
        var gamma = new Identity(member.declarationId(), "Q3");
        assertEquals("Gamma", available.get(gamma).getDisplayName());
        assertThrows(IllegalArgumentException.class, () -> originalPending.choose(template.id(),
                List.of(alfa, new Identity(member.declarationId(), "Q4")), available.keySet()));
        assertThrows(IllegalArgumentException.class, () -> originalPending.choose(template.id(),
                List.of(alfa), available.keySet()));
        var modelFile = storage.modelFile(model.name());
        var live = DomainCatalog.open(file, modelFile, storage);
        var transform = new TransformController(live, null);
        var workingRoot = transform.domain().groupRoot("Character");
        assertTrue(ConfiguredGroups.bindingForGroupClass(transform.domain().groupRootBindings(), template.name())
                .root().getChildren().stream().noneMatch(group -> group.getDisplayName().equals(originalPending.caption())));
        byte[] beforeReview = Files.readAllBytes(file.toPath());
        curation.saveMembershipReviewChoice(originalPending.choose(template.id(), List.of(alfa, gamma), available.keySet()));
        assertTrue(DomainCatalog.refreshListMembership(live));
        transform.refreshConfiguredGroups();
        assertEquals(workingRoot, transform.domain().groupRoot("Character"));
        assertPickedPair(transform.domain(), template, originalPending.caption());
        assertPickedPair(DomainCatalog.open(file, modelFile, storage), template, originalPending.caption());
        assertArrayEquals(beforeReview, Files.readAllBytes(file.toPath()));

        assertEquals(ProjectBuild.State.CURRENT, ProjectBuild.run(model, storage, context(original, 41), null).outcome());
        var applied = ProjectLoad.read(file).templateGroups().getFirst();
        assertTrue(applied.reviewEntries().isEmpty());
        assertEquals(Set.of("Q1", "Q3"), applied.nodes().stream()
                .filter(node -> node.id().equals(originalPending.groupId())).findFirst().orElseThrow().members().stream()
                .map(ref -> ref.id()).collect(Collectors.toSet()));

        // The extra link leaves the caption unchanged. Two loaded matches still need review
        // because one link remains unresolved. The previous members and evidence survive.
        String changed = entry("<a href='/wiki/Philemon_and_Baucis'>Philemon and Baucis</a>")
                + entry("<a href='/wiki/Alfa'>Alfa</a> and <a href='/wiki/Beta'>Be</a><a href='/wiki/Unknown'>ta</a>");
        var second = ProjectBuild.run(model, storage, context(changed, 42), null);
        assertEquals(ProjectBuild.State.CURRENT, second.outcome());
        var group = ProjectLoad.read(file).templateGroups().getFirst();
        assertEquals(textNode, group.nodes().stream().filter(node -> STABLE_PAIR.equals(node.label())).findFirst().orElseThrow());
        var pending = group.reviewEntries().getFirst();
        assertEquals(textNode.id(), pending.groupId());
        assertTrue(pending.source().recordUrl().endsWith("/42"));
        assertEquals(List.of("Alfa", "Beta"), pending.matchedMembers());

        var review = ProjectBuild.membershipReview(model, storage, curation, new QueryContext());
        assertEquals(group.reviewEntries(), review.groupLists().getFirst().reviewEntries());
        curation.saveMembershipReviewChoice(pending.choose(template.id(), pending.candidates().stream()
                .map(candidate -> candidate.identity()).toList(), review.members(template.id()).keySet()));
        var third = ProjectBuild.run(model, storage, context(changed, 43), null);
        assertEquals(ProjectBuild.State.CURRENT, third.outcome());
        var accepted = ProjectLoad.read(file).templateGroups().getFirst();
        assertTrue(accepted.reviewEntries().isEmpty());
        assertTrue(accepted.nodes().stream().filter(node -> node.id().equals(textNode.id()))
                .findFirst().orElseThrow().groupSource().recordUrl().endsWith("/43"));

        String differentEvidence = changed.replace("href='/wiki/Unknown'>ta", "href='/wiki/Other_unknown'>ta");
        var fourth = ProjectBuild.run(model, storage, context(differentEvidence, 44), null);
        assertEquals(ProjectBuild.State.CURRENT, fourth.outcome());
        var changedGroup = ProjectLoad.read(file).templateGroups().getFirst();
        var freshReview = changedGroup.reviewEntries().getFirst();
        assertTrue(!pending.evidenceKey().equals(freshReview.evidenceKey()));
        curation.saveMembershipReviewChoice(freshReview.choose(template.id(), List.of(), review.members(template.id()).keySet()));
        assertEquals(ProjectBuild.State.CURRENT, ProjectBuild.run(model, storage, context(differentEvidence, 45), null).outcome());
        var rejected = ProjectLoad.read(file).templateGroups().getFirst();
        assertTrue(rejected.reviewEntries().isEmpty());
        assertEquals(2, rejected.nodes().size(), "Rejecting changed evidence keeps the accepted group");

        var reopened = DomainCatalog.open(file, storage.modelFile(model.name()), storage);
        var outline = ConfiguredGroups.bindingForGroupClass(reopened.groupRootBindings(), "Mythological pairs");
        assertNotNull(outline);
        var philemonAndBaucis = outline.root().getChildren().stream()
                .filter(node -> PAIR.equals(node.getDisplayName())).toList();
        assertEquals(1, philemonAndBaucis.size());
        assertEquals(Set.of("Q23034982", "Q23034980"), philemonAndBaucis.getFirst().getMembers().stream()
                .map(SourceIdentities::wikidataQid).collect(Collectors.toSet()));
        var pair = outline.root().getChildren().stream().filter(node -> STABLE_PAIR.equals(node.getDisplayName()))
                .findFirst().orElseThrow();
        assertEquals(Set.of("Q1", "Q2"), pair.getMembers().stream().map(SourceIdentities::wikidataQid).collect(Collectors.toSet()));
        assertTrue(FieldSet.of(pair).read(GroupSource.FIELD.name()) instanceof LinkedTextSequence);
    }

    @Test void mythologyBuildsItsPairsFromTheRegisteredListAndKeepsNoHandMadeCopy() throws Exception {
        var dir = Path.of("../data/wikidata/mythology");
        var model = new GeneratedProjectModelStore().load(dir.resolve("mythology.model.json").toFile());
        var template = model.groupTemplates().stream().filter(value -> value.groupSource() != null).findFirst().orElseThrow();
        assertEquals(List.of("DeityGroup groups", "Mythological pairs"), model.groupTemplates().stream().map(GroupTemplate::name).toList());
        assertEquals("Character", template.memberClass(model).className());
        assertEquals("P527", template.groupSource().parameter("memberProperty"));
        assertEquals("2", template.groupSource().parameter("membersPerEntry"));
        var operation = template.groupSourceBinding().resolve(Datasources.standard());
        assertEquals(BindingScope.GROUP_POPULATION, operation.scope());
        var build = ProjectBuild.plan(model, DomainStorage.in(directory.toFile()));
        var described = BuildSources.rows(BuildSources.of(model, build)).stream()
                .filter(row -> row.className().equals("Mythological pairs")).findFirst().orElseThrow();
        assertEquals("Wikipedia", described.source());
        assertEquals("Finds groups", described.role());
        assertTrue(described.items().getFirst().mapping().buildPlacement().contains("Fill generated groups"));

        // The list now produces Philemon and Baucis; a hand-made copy of the same group would show it twice.
        var curation = new ManualCuration(dir.resolve("mythology.curation.json").toFile());
        assertTrue(curation.instances().stream().noneMatch(instance -> instance.id().equals("Q637209")));
        assertTrue(curation.corrections().stream().noneMatch(correction -> correction.qid().endsWith("/Q637209")));
    }

    @Test void articleSectionsBuildGroupsFromTheExactDisplayedFilesAndKeepSharedImagesForReview() throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Media groups");
        var member = model.getOrCreateClass("Place");
        model.rootClass(member);
        member.addField("image", FieldType.IMAGE, FieldCardinality.COLLECTION);
        var recipe = new SourceRecipe(WikipediaDatasourceProvider.ID, WikipediaSectionImageGroupOperation.ID, Map.of(
                "article", ARTICLE, "sections", "Colors / White, red | Colors / White, blue",
                "memberImageField", "image"));
        var template = GroupTemplate.fromDatasource("color-sections", "Color combinations", member, recipe);
        assertTrue(template.problems(model).isEmpty());
        // Image matching is its own operation: the list operation has no image setting, and this
        // one requires an image field on the member class.
        assertTrue(new WikipediaGroupListOperation().parameters().stream()
                .noneMatch(parameter -> parameter.key().equals(WikipediaSectionImageGroupOperation.MEMBER_IMAGE_FIELD)));
        var noField = GroupTemplate.fromDatasource("no-field", "No field", member, new SourceRecipe(
                WikipediaDatasourceProvider.ID, WikipediaSectionImageGroupOperation.ID, Map.of("article", ARTICLE)));
        assertTrue(noField.problems(model).toString().contains("memberImageField"), noField.problems(model).toString());
        var notImage = GroupTemplate.fromDatasource("not-image", "Not an image", member, new SourceRecipe(
                WikipediaDatasourceProvider.ID, WikipediaSectionImageGroupOperation.ID,
                Map.of("article", ARTICLE, "memberImageField", "missing")));
        assertEquals(List.of("Choose an image field on Place."), notImage.problems(model));
        model.putGroupTemplate(template);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var storage = DomainStorage.in(directory.toFile());
        var snapshot = storage.snapshotFile(model.name());
        var pool = List.of(place("Q1", "Place A", "Old_A.svg"), place("Q2", "Place B", "Shared.svg"),
                place("Q3", "Place C", "Shared.svg"));
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
        Files.writeString(ManualCuration.fileForSnapshot(snapshot).toPath(), """
                {"corrections":[{"type":"Place","qid":"Q1","field":"image","origin":"manual",
                  "valueKind":"media[]","value":["https://commons.wikimedia.org/wiki/Special:FilePath/Current_A.svg"]}]}
                """);
        String html = """
                <div class='mw-parser-output'>
                <h2 id='Colors'>Colors</h2>
                <h3><span class='mw-headline' id='White,_red_2'>White, red</span></h3>
                <ul>
                  <li><img src='//thumb.wikimedia.org/wikipedia/commons/thumb/a/ab/Current_A.svg/40px-Current_A.svg.png'>Place A</li>
                  <li><img src='//upload.wikimedia.org/wikipedia/commons/a/ab/Old_B.svg'>Place B</li>
                </ul>
                <h3 id='White,_blue'>White, blue</h3>
                <ul><li><img src='//upload.wikimedia.org/wikipedia/commons/a/ab/Shared.svg'>
                    <img src='//upload.wikimedia.org/wikipedia/commons/a/ab/Another.svg'>An ambiguous image</li></ul>
                <h3 id='Other'>Other</h3>
                <ul><li><img src='//upload.wikimedia.org/wikipedia/commons/a/ab/Shared.svg'>Outside the selection</li></ul>
                </div>
                """;
        String response = JSON.writeValueAsString(Map.of("parse",
                Map.of("title", ARTICLE, "pageid", 1, "revid", 71, "text", html)));
        var context = new QueryContext().with(WikipediaArticleClient.class, new WikipediaArticleClient(uri -> response))
                .with(WikimediaEntityLookup.class, new WikimediaEntityLookup(uri -> {
                    throw new AssertionError("File matching must not look up the linked title: " + uri);
                }));
        var outcome = ProjectBuild.run(model, storage, context, null);
        assertEquals(ProjectBuild.State.CURRENT, outcome.outcome(), outcome.toString());
        var groups = ProjectLoad.read(snapshot).templateGroups().getFirst();
        var savedCard = ProjectLoad.read(snapshot).objects().stream().filter(card -> card.getIdentifier().equals("Q1"))
                .findFirst().orElseThrow();
        assertTrue(savedCard.get("image") instanceof List<?> images
                && images.getFirst() instanceof objectview.media.MediaValue media && media.mediaUrl().endsWith("Old_A.svg"));
        assertEquals(1, groups.nodes().size());
        var red = groups.nodes().getFirst();
        assertEquals("White, red", red.label());
        assertEquals(List.of("Q1"), red.members().stream().map(ref -> ref.id()).toList());
        assertTrue(red.groupSource().recordUrl().endsWith("/71#White%2C_red_2"));
        var review = groups.reviewEntries().getFirst();
        assertEquals("White, blue", review.caption());
        assertEquals(Set.of("Place B", "Place C"), Set.copyOf(review.matchedMembers()));
        assertEquals(List.of("File:Shared.svg"), review.linkedArticles());
        assertTrue(review.reason().contains("several images"));

        var reopened = DomainCatalog.open(snapshot, storage.modelFile(model.name()), storage);
        var outline = ConfiguredGroups.bindingForGroupClass(reopened.groupRootBindings(), template.name());
        var redGroup = outline.root().getChildren().iterator().next();
        assertEquals("White, red", redGroup.getDisplayName());
        assertEquals(List.of("Q1"), redGroup.getMembers().stream().map(SourceIdentities::wikidataQid).toList());
    }

    private static WikidataDynamicObject place(String qid, String label, String image) {
        var card = new WikidataDynamicObject(qid, label);
        card.type("Place");
        card.put("image", List.of(new WikipediaFragment.Media(image, CommonsMedia.filePathUrl(image), true)));
        return card;
    }

    private static void assertPickedPair(domain.DomainModel domain, GroupTemplate template, String caption) {
        var group = ConfiguredGroups.bindingForGroupClass(domain.groupRootBindings(), template.name()).root()
                .getChildren().stream().filter(child -> child.getDisplayName().equals(caption)).findFirst().orElseThrow();
        assertEquals(Set.of("Q1", "Q3"), group.getMembers().stream()
                .map(SourceIdentities::wikidataQid).collect(Collectors.toSet()));
        assertTrue(FieldSet.of(group).read(GroupSource.FIELD.name()) instanceof LinkedTextSequence);
    }

    private static String entry(String value) {
        return "<li>" + value + " (<a href='/wiki/Greek_mythology'>Greek</a>)</li>";
    }

    private static WikidataDynamicObject character(String qid, String label) {
        var record = new WikidataDynamicObject(qid, label);
        record.type("Character");
        return record;
    }

    private static QueryContext context(String entries, int revision) throws Exception {
        String html = "<div class='mw-parser-output'><ul>" + entries + "</ul></div>";
        String article = JSON.writeValueAsString(Map.of("parse",
                Map.of("title", ARTICLE, "pageid", 1, "revid", revision, "text", html)));
        var lookup = new WikimediaEntityLookup(uri -> {
            if (uri.getHost().equals("en.wikipedia.org")) return """
                    {"query":{"pages":[
                       {"title":"Philemon and Baucis","pageprops":{"wikibase_item":"Q637209"}},
                       {"title":"Alfa","pageprops":{"wikibase_item":"Q1"}},
                       {"title":"Beta","pageprops":{"wikibase_item":"Q2"}},
                       {"title":"Unknown","pageprops":{"wikibase_item":"Q4"}}
                    ]}}
                    """;
            return """
                    {"entities":{"Q637209":{"id":"Q637209","claims":{"P527":[
                      {"rank":"normal","mainsnak":{"snaktype":"value","property":"P527","datavalue":{"type":"wikibase-entityid","value":{"id":"Q23034982"}}}},
                      {"rank":"normal","mainsnak":{"snaktype":"value","property":"P527","datavalue":{"type":"wikibase-entityid","value":{"id":"Q23034980"}}}}
                    ]}}}}
                    """;
        });
        return new QueryContext().with(WikipediaArticleClient.class, new WikipediaArticleClient(uri -> article))
                .with(WikimediaEntityLookup.class, lookup);
    }
}
