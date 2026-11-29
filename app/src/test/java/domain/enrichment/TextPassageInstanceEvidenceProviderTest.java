package domain.enrichment;

import domain.datasource.text.TextDatasourceProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.config.TextSource;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.perseus.PerseusTextClient;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import process.ProcessInputHandler;
import process.ProcessRunner;
import process.ProcessStatus;
import wikipedia.WikipediaArticleClient;
import work.CancellationToken;
import work.QueryContext;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stories from a work's text source, an authored Wikisource page: one proposed instance per numbered chapter, its
 * text and source work, and the loaded characters it names uniquely. A name two loaded
 * characters share (Vili) is a review warning, never a reference; no passage is bulk-safe.
 */
class TextPassageInstanceEvidenceProviderTest {

    private static final String GYLFAGINNING =
            "The Prose Edda (1916 translation by Arthur Gilchrist Brodeur)/Gylfaginning";
    private static final String HTML = """
            <p>Gylfi was a king in Sweden.</p>
            <p><b>VI.</b> Burr had three sons: the first was Odin, the second Vili, the third Vé.</p>
            <p><b>XV.</b> Thither came Allfather and craved one drink of the well; he laid his eye in pledge.</p>
            <p><b>L.</b> Now Loki was taken truceless.</p>
            """;

    private static WikidataDynamicObject character(String qid, String label, String... aliases) {
        var character = new WikidataDynamicObject(qid, label);
        character.type("NorseCharacter");
        character.aliases(List.of(aliases));
        return character;
    }

    private final WikidataDynamicObject odin = character("Q43610", "Odin", "Allfather");
    private final WikidataDynamicObject loki = character("Q133147", "Loki");
    private final WikidataDynamicObject brother = character("Q1153419", "Vili");
    private final WikidataDynamicObject son = character("Q3554720", "Váli", "Vili");

    private static TextSource proseEdda() {
        var text = new TextSource("Prose Edda (Brodeur, 1916)");
        text.workQid("Q205882");
        text.pages(List.of(GYLFAGINNING));
        return text;
    }

    private final TextSource proseEdda = proseEdda();

    private static TextDatasourceProvider.TextPassageInstanceSpec spec(String... sourceIds) {
        return TextDatasourceProvider.textPassageInstances(new SourceBinding(
                SourceBindingTarget.fieldValue("NorseLiteraryWork", "stories",
                        SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(TextDatasourceProvider.ID,
                        TextDatasourceProvider.TEXT_PASSAGE_INSTANCES, Map.of(
                                TextDatasourceProvider.TEXT_SOURCES, String.join(" | ", sourceIds),
                                TextDatasourceProvider.PASSAGE_TEXT_FIELD, "text",
                                TextDatasourceProvider.PASSAGE_SOURCE_FIELD, "work",
                                TextDatasourceProvider.PASSAGE_TITLE_FIELD, "title",
                                TextDatasourceProvider.PASSAGE_PART_FIELD, "part",
                                TextDatasourceProvider.PASSAGE_REFERENCES_FIELD, "characters"))));
    }

    private static EnrichmentRequest request() {
        FieldRef schema = FieldRef.described("stories", FieldKind.COLLECTION, FieldKind.REFERENCE,
                "List<NorseStory>", true, true, "NorseStory", false, false, false, false, "", false);
        return new EnrichmentRequest(new EnrichmentProposal.Subject("NorseLiteraryWork", "Q205882",
                "Q205882", "Prose Edda"), "stories", true, List.of(), schema, List.of(), List.of(),
                null, null, null);
    }

    @Test void eachChapterOfTheAuthoredPageIsOneProposedStoryWithTheCharactersItNames() throws Exception {
        List<URI> requests = new ArrayList<>();
        String response = new ObjectMapper().writeValueAsString(Map.of("parse", Map.of(
                "title", GYLFAGINNING, "revid", 7, "text", HTML, "categories", List.of())));
        var provider = new TextPassageInstanceEvidenceProvider(spec(proseEdda.declarationId()), List.of(proseEdda),
                List.of(odin, loki, brother, son),
                "NorseCharacter", domain());
        var context = mediaWiki(uri -> {
            requests.add(uri);
            return response;
        });

        var proposal = provider.forWork(request().subject().id()).discover(request()).execute(context);

        assertEquals("en.wikisource.org", requests.getFirst().getHost());
        var stories = proposal.instances();
        assertEquals(List.of("Gylfaginning VI — Burr had three sons: the first was Odin, the second Vili, the third Vé.",
                        "Gylfaginning XV — Thither came Allfather and craved one drink of the well; he laid his eye in pledge.",
                        "Gylfaginning L — Now Loki was taken truceless."),
                stories.stream().map(EnrichmentProposal.InstanceCandidate::displayName).toList());
        assertTrue(stories.stream().noneMatch(EnrichmentProposal.InstanceCandidate::bulkSafe),
                "each story is its own review decision");

        assertEquals(List.of("Q43610"), named(stories.get(1)), "Allfather is Odin");
        assertEquals(List.of("Q133147"), named(stories.get(2)));
        assertEquals(List.of("Q43610"), named(stories.getFirst()), "the shared name Vili is not guessed");
        assertTrue(stories.getFirst().evidence().getFirst().warnings().stream()
                .anyMatch(warning -> warning.startsWith("\"Vili\" names 2 loaded instances")));
        assertEquals(3, proposal.fields().size(), "each story is offered for the work's stories field");
        assertFalse(stories.getFirst().source().recordUrl().isBlank());
        // The part of the work a chapter is in is stored as an ordinary field, so a view can
        // group the chapters under Gylfaginning; it is not read back from provenance or title.
        assertEquals(List.of("Gylfaginning", "Gylfaginning", "Gylfaginning"), stories.stream()
                .map(story -> story.fields().stream()
                        .filter(field -> "part".equals(field.field())).findFirst().orElseThrow()
                        .value()).toList());
    }

    @Test void aTextSourceTheRecipeDoesNotNameIsNotRead() throws Exception {
        var unnamed = new TextSource("Another translation");
        unnamed.workQid("Q205882");
        unnamed.pages(List.of("Some other page"));
        proseEdda.workQid("Q205874");
        var provider = new TextPassageInstanceEvidenceProvider(spec(proseEdda.declarationId()),
                List.of(proseEdda, unnamed), List.of(),
                "NorseCharacter", domain());

        var context = mediaWiki(uri -> { throw new AssertionError("the recipe does not name this text source"); });
        assertTrue(provider.forWork(request().subject().id()).discover(request()).execute(context).instances().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void discoveryReportsEveryUnresolvedSourceBeforeReadingAnyPage(boolean includesDeclaredSource) {
        String missing = "decl:missing-edition";
        String anotherMissing = "decl:missing-translation";
        var spec = includesDeclaredSource
                ? spec(proseEdda.declarationId(), missing, anotherMissing)
                : spec(missing, anotherMissing);
        var provider = new TextPassageInstanceEvidenceProvider(spec, List.of(proseEdda),
                List.of(), "", domain());
        var context = mediaWiki(uri -> { throw new AssertionError("Unresolved sources must not fetch pages"); });
        var job = new FindDataProcess(request(), List.of(provider.forWork(request().subject().id())), false);
        var outcome = new ProcessRunner(context, null, ProcessInputHandler.unsupported())
                .run(new FindDataBatchProcess(List.of(job), 0, "stories"), new CancellationToken());

        assertEquals(ProcessStatus.FAILED, outcome.status());
        String message = outcome.error().getMessage();
        assertTrue(message.contains("NorseLiteraryWork.stories"), message);
        assertTrue(message.contains(missing), message);
        assertTrue(message.contains(anotherMissing), message);
    }

    @Test void equalPageAndChapterTitlesOnDifferentSitesProduceSeparateStories() throws Exception {
        var wikipediaText = proseEdda();
        wikipediaText.site(TextSource.Site.WIKIPEDIA);
        var provider = new TextPassageInstanceEvidenceProvider(
                spec(proseEdda.declarationId(), wikipediaText.declarationId()),
                List.of(proseEdda, wikipediaText), List.of(), "", domain());
        var context = mediaWiki(uri -> new ObjectMapper().writeValueAsString(
                Map.of("parse", Map.of("title", GYLFAGINNING, "revid", 7,
                        "text", "<p>VI. Text on " + uri.getHost() + ".</p>",
                        "categories", List.of()))));

        var candidates = provider.forWork(request().subject().id()).discover(request()).execute(context).instances();
        assertEquals(2, candidates.size());
        var wikisource = candidates.getFirst();
        var wikipedia = candidates.getLast();
        assertNotEquals(wikisource.id(), wikipedia.id());
        assertNotEquals(wikisource.candidateId(), wikipedia.candidateId());

        var accepted = new WikidataDynamicObject(wikisource.id(), wikisource.displayName());
        accepted.type("NorseStory");
        var nextRequest = new EnrichmentRequest(request().subject(), "stories", true, List.of(),
                request().targetSchema(), List.of(accepted));
        var remaining = provider.forWork(nextRequest.subject().id()).discover(nextRequest).execute(context).instances();
        assertEquals(List.of(wikipedia.id()),
                remaining.stream().map(EnrichmentProposal.InstanceCandidate::id).toList());
    }

    private static final String CTS = "urn:cts:greekLit:tlg0548.tlg001.perseus-eng2";
    private static final String TEI = """
            <TEI xmlns="http://www.tei-c.org/ns/1.0">
              <text><body xml:base="%s"><div subtype="edition">
                <div subtype="book" n="2">
                  <div subtype="chapter" n="4"><div subtype="section" n="1"><p>Achilles.</p></div></div>
                  <div subtype="chapter" n="5">
                    <div subtype="section" n="1">
                      <p><name>Hercules</name> went to Eurystheus.<note>Achilles.</note></p>
                    </div>
                    <div subtype="section" n="5">
                      <p>Hercules went to Augeas.</p><p>The cattle followed.</p>
                    </div>
                  </div>
                  <div subtype="chapter" n="6"><div subtype="section" n="1"><p>Achilles.</p></div></div>
                </div>
              </div></body></text>
            </TEI>
            """.formatted(CTS);

    @Test void perseusUsesTheSameReviewWithExactCtsCitationsAndOnlyLoadedNames() throws Exception {
        var source = new TextSource("Apollodorus (Frazer, 1921)");
        source.workQid("Q817383");
        source.site(TextSource.Site.PERSEUS);
        source.pages(List.of(CTS + ":2.5"));
        var heracles = character("Q122248", "Heracles", "Hercules");
        var eurystheus = character("Q214248", "Eurystheus");
        var achilles = character("Q41746", "Achilles");
        for (var loaded : List.of(heracles, eurystheus, achilles)) loaded.type("Character");
        var provider = new TextPassageInstanceEvidenceProvider(spec(source.declarationId()), List.of(source),
                List.of(heracles, eurystheus, achilles), "Character", domain());
        var request = new EnrichmentRequest(new EnrichmentProposal.Subject("ClassicalWork",
                "Q817383", "Q817383", "Bibliotheca"), "passages", true, List.of(),
                FieldRef.described("passages", FieldKind.COLLECTION, FieldKind.REFERENCE,
                        "List<ClassicalPassage>", true, true, "ClassicalPassage",
                        false, false, false, false, "", false),
                List.of());
        List<URI> requests = new ArrayList<>();
        var context = mediaWiki(uri -> { throw new AssertionError("Perseus must not ask MediaWiki"); })
                .with(PerseusTextClient.Fetcher.class, uri -> {
                    requests.add(uri);
                    return TEI;
                });

        var result = provider.forWork(request.subject().id()).discover(request).execute(context);
        assertEquals(List.of("https://raw.githubusercontent.com/PerseusDL/canonical-greekLit/master/data/"
                + "tlg0548/tlg001/tlg0548.tlg001.perseus-eng2.xml"),
                requests.stream().map(URI::toString).toList());
        var passages = result.instances();
        assertEquals(List.of(CTS + ":2.5.1", CTS + ":2.5.5"),
                passages.stream().map(value -> value.source().sourceId()).toList());
        assertTrue(passages.stream().noneMatch(EnrichmentProposal.InstanceCandidate::bulkSafe));
        assertEquals(2, result.fields().size(), "the work links only to the accepted passages");
        assertEquals(List.of(heracles.getIdentifier(), eurystheus.getIdentifier()), named(passages.getFirst()));
        assertEquals(List.of(heracles.getIdentifier()), named(passages.getLast()),
                "a name with no loaded instance is not promoted into the domain");
        var evidence = passages.getLast().evidence().getFirst().evidence().getFirst();
        assertEquals(CTS + ":2.5.5", evidence.section());
        assertEquals("https://scaife.perseus.org/reader/" + evidence.section() + "/",
                passages.getLast().source().recordUrl());
        assertEquals("Hercules went to Augeas.\n\nThe cattle followed.", evidence.excerpt());
        assertTrue(evidence.document().title().contains("Frazer, 1921"));
        assertEquals(-1, evidence.startOffset(), "CTS, not a fabricated XML byte offset, locates the quotation");

        var edited = provider.forWork(request.subject().id()).discover(request).execute(new QueryContext().with(
                PerseusTextClient.Fetcher.class, uri -> TEI.replace("went", "travelled")));
        assertEquals(passages.getLast().id(), edited.instances().getLast().id());
        assertNotEquals(evidence.document().contentDigest(),
                edited.instances().getLast().evidence().getFirst().evidence().getFirst()
                        .document().contentDigest());
    }

    @Test void unsupportedOrMissingPerseusLocationsDoNotSilentlyReturnEmptyProposals() {
        var client = new PerseusTextClient();
        var context = new QueryContext().with(PerseusTextClient.Fetcher.class, uri -> TEI);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> client.chapter(CTS + ":2.5.1", "", context)).getMessage().contains("book.chapter"));
        assertTrue(assertThrows(java.io.IOException.class,
                () -> client.chapter(CTS + ":2.7", "", context)).getMessage().contains(CTS + ":2.7"));
        assertThrows(org.xml.sax.SAXException.class, () -> client.chapter(CTS + ":2.5", "",
                new QueryContext().with(PerseusTextClient.Fetcher.class, uri ->
                        "<!DOCTYPE TEI SYSTEM \"file:///does-not-exist\">" + TEI)));
    }

    @Test void aWorkWithoutATextSourceOfItsOwnReadsNothing() throws Exception {
        var provider = new TextPassageInstanceEvidenceProvider(spec(proseEdda.declarationId()),
                List.of(proseEdda), List.of(),
                "NorseCharacter", domain());
        var other = new EnrichmentRequest(new EnrichmentProposal.Subject("NorseLiteraryWork", "Q205874",
                "Q205874", "Poetic Edda"), "stories", true, List.of(), request().targetSchema(), List.of(),
                List.of(), null, null, null);

        var context = mediaWiki(uri -> { throw new AssertionError("no text source names this work"); });
        assertTrue(provider.forWork(other.subject().id()).discover(other).execute(context).instances().isEmpty());
    }

    private static QueryContext mediaWiki(WikipediaArticleClient.Fetcher fetcher) {
        return new QueryContext().with(WikipediaArticleClient.class, new WikipediaArticleClient(fetcher));
    }

    private static List<String> named(EnrichmentProposal.InstanceCandidate story) {
        return story.fields().stream().filter(field -> field.field().equals("characters"))
                .flatMap(field -> field.references().stream())
                .map(EnrichmentProposal.TypedReference::id).toList();
    }

    private static domain.DomainModel domain() {
        return new domain.DomainModel() {
            @Override public List<String> types() { return List.of("NorseStory", "NorseCharacter", "NorseLiteraryWork"); }
            @Override public objectview.field.FieldSchema fieldSchema(String type) { return null; }
            @Override public java.util.Collection<? extends objectview.Viewable> instances() { return List.of(); }
            @Override public Class<? extends objectview.Viewable> universe() { return WikidataDynamicObject.class; }
        };
    }
}
