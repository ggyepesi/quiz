package domain.build;

import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import objectview.media.MediaValue;
import org.junit.jupiter.api.Test;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.FieldCardinality;
import domain.config.FieldSourceType;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A value read at domain scale must carry the version of the page it was read from.
 *
 * <p>The single-article path built a full {@code SourceDocument}, and category acquisition
 * kept revision and digest for a whole run — but the infobox run asked for {@code rvprop=ids}
 * and then dropped the revid on the floor, writing bare values nothing could revalidate.
 */
class WikipediaInfoboxAcquisitionTest {

    @Test void sportsTeamsUsesTheWikipediaFileWithEitherConfiguredInfoboxParameter() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/sportsteams/sportsteams.model.json"));
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard());
        var atlanta = team("Q272059", "Atlanta Falcons");
        var devils = team("Q194268", "New Jersey Devils");
        var missing = team("Q1", "Without logo");
        var pages = """
                {"query":{"pages":[
                  {"title":"Atlanta Falcons","revisions":[{"revid":1386509420,"slots":{"main":{
                    "content":"{{Infobox NFL team | logo = Atlanta Falcons logo.svg | logo_image = Other.svg }}"}}}]},
                  {"title":"New Jersey Devils","revisions":[{"revid":8,"slots":{"main":{
                    "content":"{{Infobox NHL team | logo_image = [[File:New Jersey Devils logo.svg|250px]] }}"}}}]},
                  {"title":"Without logo","revisions":[{"revid":9,"slots":{"main":{
                    "content":"{{Infobox NHL team | uniform_image = A different image.svg }}"}}}]}]}}
                """;

        var result = WikipediaInfoboxAcquisition.apply(model, List.of(atlanta, devils, missing),
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(), uri -> pages, plan);

        assertEquals(2, result.values());
        assertEquals(1, result.count(WikipediaInfoboxAcquisition.OutcomeState.ANSWERED_EMPTY));
        assertEquals(1, result.batches());
        var logo = (MediaValue) atlanta.get("logo");
        assertTrue(logo.mediaSvg());
        assertEquals("https://en.wikipedia.org/wiki/Special%3AFilePath/Atlanta_Falcons_logo.svg", logo.mediaUrl());
        assertEquals("https://en.wikipedia.org/wiki/File%3AAtlanta_Falcons_logo.svg",
                atlanta.capturedFieldSource().recordUrl());
        assertEquals("1386509420", atlanta.capturedFieldDocument().revision());
        assertEquals("New Jersey Devils logo.svg", ((MediaValue) devils.get("logo")).mediaLabel());
        assertEquals("Infobox NHL team.logo_image", devils.capturedFieldSource().propertyId());
        assertNull(missing.get("logo"));
    }

    private static WikidataDynamicObject team(String qid, String title) {
        var team = new WikidataDynamicObject(qid, title);
        team.type("SportTeam");
        team.enwikiTitle(title);
        team.captureFieldSource("logo");
        return team;
    }

    @Test void resolvedBindingDrivesAcquisitionWithoutReadingTheLegacyMapping()
            throws Exception {
        GeneratedProjectModel model = model();
        var field = model.rootClass().fields().getFirst();
        field.mapping().sourceType(FieldSourceType.SPARQL);
        field.mapping().propertyPid("");
        var binding = new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue("Movie", "country",
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new domain.datasource.api.SourceRecipe("wikipedia", "infobox-parameter",
                        java.util.Map.of("property", "Infobox film.country")));
        var sourcePlan = domain.datasource.api.SourceExecutionPlan.compile(
                List.of(binding), domain.datasource.Datasources.standard());
        List<WikidataDynamicObject> objects = films(1);

        var result = WikipediaInfoboxAcquisition.apply(model, objects,
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7,
                        "{{Infobox film\n| country = Sierra Leone\n}}"), sourcePlan);

        assertEquals(1, result.values());
        assertEquals("Sierra Leone", objects.getFirst().get("country"));
    }

    @Test void contextualBindingFillsOnlyItsOwnedProductionSite() throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel discovery = new GeneratedClassModel("Discovery");
        discovery.ownedClass(true);
        discovery.addField("wording", FieldType.STRING, FieldCardinality.SINGLE);
        model.rootClass(discovery);
        var binding = new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.ownedFieldValue(
                        "Discovery", "wording", "Movie", "discovery",
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new domain.datasource.api.SourceRecipe("wikipedia", "infobox-parameter",
                        java.util.Map.of("property", "Infobox film.country")));
        var plan = domain.datasource.api.SourceExecutionPlan.compile(
                List.of(binding), domain.datasource.Datasources.standard());
        WikidataDynamicObject moviePart = part("Discovery@Movie.discovery");
        WikidataDynamicObject otherPart = part("Discovery@Book.discovery");

        WikipediaInfoboxAcquisition.apply(model, List.of(moviePart, otherPart),
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7,
                        "{{Infobox film\n| country = Sierra Leone\n}}"), plan);

        assertEquals("Sierra Leone", moviePart.get("wording"));
        assertNull(otherPart.get("wording"));
    }

    private static WikidataDynamicObject part(String typeKey) {
        WikidataDynamicObject value = new WikidataDynamicObject("Q1", "Part");
        value.type("Discovery");
        value.part(true);
        value.typeKey(typeKey);
        return value;
    }

    @Test void theAcquiredValueKeepsTheRevisionAndDigestOfItsArticle() throws Exception {
        GeneratedProjectModel model = model();
        List<WikidataDynamicObject> objects = films(1);

        var result = WikipediaInfoboxAcquisition.apply(model, objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(), uri -> response(
                        "Film 1", 7, "{{Infobox film\n| country = [[Sierra Leone]]\n}}"));

        assertEquals(1, result.values());
        assertEquals("Sierra Leone", objects.getFirst().get("country"));
        var acquired = objects.getFirst().infoboxParameters();
        assertNotNull(acquired, "the evidence for the value must outlive the request");
        assertEquals("Infobox film", acquired.template());
        assertEquals("7", acquired.document().revision());
        assertEquals("sha256", acquired.document().contentDigest().algorithm());
        assertFalse(acquired.document().contentDigest().value().isBlank());
        assertEquals("https://en.wikipedia.org/wiki/Film_1", acquired.document().url());
    }

    @Test void theDigestFollowsTheParametersAndNotTheProse() throws Exception {
        String first = digestOf("lead paragraph\n{{Infobox film\n| country = Ghana\n}}");
        String rewritten = digestOf("a different lead\n{{Infobox film\n| country = Ghana\n}}");
        String edited = digestOf("lead paragraph\n{{Infobox film\n| country = Togo\n}}");

        assertEquals(first, rewritten, "prose is not the evidence for the value");
        assertNotEquals(first, edited);
    }

    @Test void anArticleWithoutAnInfoboxIsAnsweredSoItIsNotAskedTwice() throws Exception {
        GeneratedProjectModel model = model();
        List<WikidataDynamicObject> objects = films(1);

        WikipediaInfoboxAcquisition.apply(model, objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7, "a stub with no infobox at all"));

        WikidataDynamicObject film = objects.getFirst();
        assertNull(film.infoboxParameters());
        assertTrue(film.infoboxAnswered(), "'read, and had none' is an answer");
        assertNull(film.get("country"));
    }

    @Test void aSecondRunDoesNotReReadAnArticleAlreadyAnswered() throws Exception {
        GeneratedProjectModel model = model();
        List<WikidataDynamicObject> objects = films(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();

        for (int run = 0; run < 2; run++) {
            WikipediaInfoboxAcquisition.apply(model, objects, GenerationLog.NOOP,
                    new work.CancellationToken(), new SitelinkClient(), uri -> {
                        calls.incrementAndGet();
                        return response("Film 1", 7, "a stub with no infobox at all");
                    });
        }
        assertEquals(1, calls.get(), "an answered article is not paid for again");
    }

    @Test void everyEligibleInMemoryCopyOfAQidKeepsTheEvidenceAndValue() throws Exception {
        GeneratedProjectModel model = model();
        WikidataDynamicObject first = films(1).getFirst();
        WikidataDynamicObject second = new WikidataDynamicObject("Q1", "Film 1 reference");
        second.type("Movie");

        var result = WikipediaInfoboxAcquisition.apply(model, List.of(first, second),
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7, "{{Infobox film|country=Ghana}}"));

        assertEquals("Ghana", first.get("country"));
        assertEquals("Ghana", second.get("country"));
        assertNotNull(first.infoboxParameters());
        assertNotNull(second.infoboxParameters());
        assertEquals(first.infoboxParameters().document(),
                second.infoboxParameters().document());
        assertEquals(1, result.pages());
        assertEquals(1, result.values(),
                "one page supplied one field; how many carriers received it is not a count "
                        + "of what was acquired");
    }

    @Test void aDottedParameterNameIsReadTheWayThePickerShowedIt() throws Exception {
        GeneratedProjectModel model = model("Infobox film.module.runtime");
        List<WikidataDynamicObject> objects = films(1);

        WikipediaInfoboxAcquisition.apply(model, objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(), uri -> response(
                        "Film 1", 7, "{{Infobox film\n| module.runtime = 143 minutes\n}}"));

        assertEquals("143 minutes", objects.getFirst().get("country"),
                "the template is the part before the FIRST dot, everywhere");
    }

    /**
     * The two paths that can read one infobox must agree on WHICH fact they read.
     *
     * <p>Comparing the bulk digest against a hand-built expectation only proved the
     * construction rule was deterministic; it re-spelled the title and URL the test was
     * supposed to be checking, so a path passing different ones still passed. Both paths
     * are run here over the same article instead, and compared by the identity the
     * evidence layer actually uses.
     */
    @Test void bothAcquisitionPathsIdentifyTheSameInfoboxFact() throws Exception {
        String wikitext = "lead prose the two paths need not agree about\n"
                + "{{Infobox film\n| country = [[Sierra Leone]]\n| runtime = 143 minutes\n}}";
        List<WikidataDynamicObject> objects = films(1);

        WikipediaInfoboxAcquisition.apply(model(), objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7, wikitext));
        var bulk = objects.getFirst().infoboxParameters();

        var single = new wikipedia.WikipediaInfoboxClient(uri -> parseResponse("Film 1", 7,
                wikitext)).byTitle("Film 1").execute(
                        new work.QueryContext());

        assertNotNull(bulk);
        assertNotNull(single);
        assertTrue(bulk.document().sameVersion(single.document()),
                "one infobox read two ways is one version of one document");
        assertEquals(single.document().url(), bulk.document().url());
        assertEquals(single.document().contentDigest(), bulk.document().contentDigest());
        assertEquals(single.parameters(), bulk.parameters());
    }

    @Test void proseTheTwoPathsSeeDifferentlyDoesNotSplitTheIdentity() throws Exception {
        String infobox = "{{Infobox film\n| country = Ghana\n}}";
        List<WikidataDynamicObject> objects = films(1);

        WikipediaInfoboxAcquisition.apply(model(), objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7, "one lead\n" + infobox));

        var single = new wikipedia.WikipediaInfoboxClient(uri -> parseResponse("Film 1", 7,
                "a rewritten lead\n" + infobox + "\nand a new section")).byTitle("Film 1")
                .execute(new work.QueryContext());

        assertEquals(single.document().contentDigest(),
                objects.getFirst().infoboxParameters().document().contentDigest(),
                "the digest follows the parameters, so prose cannot fork the identity");
    }

    /** The single-page shape: action=parse, which answers with the whole wikitext. */
    private static String parseResponse(String title, int revid, String wikitext) {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        return "{\"parse\":{\"title\":" + json.valueToTree(title) + ",\"revid\":" + revid
                + ",\"wikitext\":" + json.valueToTree(wikitext) + "}}";
    }

    /** #106: the parameter is selectable as a field's OWN source, not only as a fallback
     *  for one Wikidata could not fill. The acquisition already read the primary mapping;
     *  nothing proved it, and the editor around it was wired for the fallback alone. */
    @Test void aFieldWhosePrimarySourceIsAnInfoboxParameterIsFilledFromIt() throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel movie = new GeneratedClassModel("Movie");
        var country = movie.addField("country", FieldType.TEXT, FieldCardinality.SINGLE);
        country.mapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        country.mapping().propertyPid("Infobox film.country");
        model.rootClass(movie);
        List<WikidataDynamicObject> objects = films(1);

        var result = WikipediaInfoboxAcquisition.apply(model, objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7, "{{Infobox film|country=Sierra Leone}}"));

        assertEquals(1, result.values());
        assertEquals("Sierra Leone", objects.getFirst().get("country"));
        assertEquals("7", objects.getFirst().infoboxParameters().document().revision());
    }

    @Test void renderedInfoboxRowFillsAFieldThroughTheSameConfiguredSource()
            throws Exception {
        GeneratedProjectModel model = model("Rendered.Group");
        List<WikidataDynamicObject> objects = films(1);

        var result = WikipediaInfoboxAcquisition.apply(model, objects,
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> renderedResponse("Film 1", 7, "{{Infobox iron}}", """
                        <table class="infobox"><tbody><tr>
                          <th class="infobox-label">Group</th>
                          <td class="infobox-data">group 8</td>
                        </tr></tbody></table>
                        """));

        assertEquals(1, result.values());
        assertEquals("group 8", objects.getFirst().get("country"));
        assertTrue(objects.getFirst().renderedInfoboxAnswered());
        assertEquals("group 8", objects.getFirst().infoboxParameters()
                .renderedFields().get("Group"));
    }

    @Test void geographyReadsSurfaceAreaAndBothDepthsFromTheSameInfobox() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/geography/geography.model.json"));
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard());
        var blackSea = new WikidataDynamicObject("Q166", "Black Sea");
        blackSea.type("BodyOfWater");
        blackSea.enwikiTitle("Black Sea");

        var result = WikipediaInfoboxAcquisition.apply(model, List.of(blackSea),
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> renderedResponse("Black Sea", 1390259564, "{{Infobox body of water}}", """
                        <table class="infobox"><tbody>
                          <tr><th class="infobox-label">Surface area</th>
                            <td class="infobox-data">436,400 km²</td></tr>
                          <tr><th class="infobox-label">Average depth</th>
                            <td class="infobox-data">1,253 m (4,111 ft)</td></tr>
                          <tr><th class="infobox-label">Max.&#160;depth</th>
                            <td class="infobox-data">2,212 m (7,257 ft)</td></tr>
                        </tbody></table>
                        """), plan);

        assertEquals(1, result.batches());
        assertEquals(3, result.values());
        assertEquals("436,400 km²", blackSea.get("surfaceArea"));
        assertEquals("1,253 m (4,111 ft)", blackSea.get("averageDepth"));
        assertEquals("2,212 m (7,257 ft)", blackSea.get("maximumDepth"));
    }

    @Test void candidateEvidenceRetainsRenderedLinksWithoutFillingTheEntityField()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel deity = new GeneratedClassModel("EgyptianDeity");
        var parents = deity.addField("parents", FieldType.ENTITY,
                FieldCardinality.COLLECTION);
        parents.entityClassName("EgyptianDeity");
        model.rootClass(deity);
        var binding = new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue(
                        "EgyptianDeity", "parents",
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE),
                new domain.datasource.api.SourceRecipe("wikipedia", "infobox-row-links",
                        java.util.Map.of("property", "Rendered.Parents")));
        var sourcePlan = domain.datasource.api.SourceExecutionPlan.compile(
                List.of(binding), domain.datasource.Datasources.standard());
        WikidataDynamicObject maat = new WikidataDynamicObject("Q1", "Maat");
        maat.type("EgyptianDeity");

        var result = WikipediaInfoboxAcquisition.apply(model, List.of(maat),
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> renderedResponse("Film 1", 7, "{{Infobox deity}}", """
                        <table class="infobox"><tbody><tr>
                          <th class="infobox-label">Parents</th>
                          <td class="infobox-data"><a href="/wiki/Ra">Ra</a> and
                            <a href="/wiki/Hathor">Hathor</a></td>
                        </tr></tbody></table>
                        """), sourcePlan);

        assertEquals(1, result.pages());
        assertEquals(0, result.values(), "candidate evidence must not fill a model field");
        assertNull(maat.get("parents"));
        var retained = maat.infoboxParameters().renderedValues().get("Parents");
        assertNotNull(retained);
        assertEquals(List.of("Ra", "Hathor"), retained.links().stream()
                .map(domain.datasource.evidence.WikipediaArticle.ArticleLink::targetTitle).toList());
    }

    @Test void retainedOnlyEvidenceReportsTransportAndApiErrorsAsRetryableFailures()
            throws Exception {
        var model = new GeneratedProjectModel();
        var group = model.getOrCreateClass("DeityGroup");
        model.rootClass(group);
        group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(group.className());
        var plan = domain.datasource.api.SourceExecutionPlan.compile(List.of(
                new domain.datasource.api.SourceBinding(
                        domain.datasource.api.SourceBindingTarget.fieldValue(group.className(), "members",
                                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE),
                        new domain.datasource.api.SourceRecipe("wikipedia", "infobox-row-links",
                                java.util.Map.of("property", "Rendered.Members")))),
                domain.datasource.Datasources.standard());
        for (boolean transport : List.of(true, false)) {
            var ennead = new WikidataDynamicObject("Q233458", "Ennead");
            ennead.type(group.className());
            ennead.enwikiTitle("Ennead");
            var result = WikipediaInfoboxAcquisition.apply(model, List.of(ennead),
                    GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(), uri -> {
                        if (transport) throw new objectview.utils.UrlOpener.HttpStatusException(503, uri.toURL());
                        return """
                                {"error":{"code":"maxlag","info":"Server lagged"}}
                                """;
                    }, plan);
            assertFalse(result.complete());
            assertEquals(1, result.count(WikipediaInfoboxAcquisition.OutcomeState.FAILED));
            assertEquals("Q233458", result.outcomes().getFirst().qid());
            assertFalse(ennead.renderedInfoboxAnswered(), "an API error isn't an examined page");
            assertNull(ennead.get("members"), "retention does not write a value or override the field");
        }
    }

    /** A provider failure is not an empty answer. The completed articles keep their
     * values/answers, while the failed one remains eligible for a later Enrich. */
    @Test void valueExaminedEmptyAndProviderFailureStayThreeDifferentOutcomes()
            throws Exception {
        GeneratedProjectModel model = model("Rendered.Symbol");
        List<WikidataDynamicObject> objects = films(3);

        var result = WikipediaInfoboxAcquisition.apply(model, objects,
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(), uri -> {
                    String page = java.net.URLDecoder.decode(uri.getRawQuery(),
                            java.nio.charset.StandardCharsets.UTF_8);
                    if (page.contains("Film 1")) {
                        return renderedResponse("Film 1", 11, "{{Infobox deity}}", """
                                <table class="infobox"><tbody><tr>
                                  <th class="infobox-label">Symbol</th>
                                  <td class="infobox-data">was sceptre</td>
                                </tr></tbody></table>
                                """);
                    }
                    if (page.contains("Film 2")) {
                        return renderedResponse("Film 2", 12, "{{Infobox deity}}", """
                                <table class="infobox"><tbody><tr>
                                  <th class="infobox-label">Parents</th>
                                  <td class="infobox-data">Ra</td>
                                </tr></tbody></table>
                                """);
                    }
                    throw new objectview.utils.UrlOpener.HttpStatusException(
                            503, uri.toURL());
                });

        assertEquals("was sceptre", objects.get(0).get("country"));
        assertTrue(objects.get(0).renderedInfoboxAnswered());
        assertNull(objects.get(1).get("country"));
        assertTrue(objects.get(1).renderedInfoboxAnswered(),
                "the requested row was examined and absent");
        assertNull(objects.get(2).get("country"));
        assertFalse(objects.get(2).renderedInfoboxAnswered(),
                "a provider failure must remain retryable, not become an empty answer");
        assertEquals(1, result.count(WikipediaInfoboxAcquisition.OutcomeState.VALUE));
        assertEquals(1, result.count(
                WikipediaInfoboxAcquisition.OutcomeState.ANSWERED_EMPTY));
        assertEquals(1, result.count(WikipediaInfoboxAcquisition.OutcomeState.FAILED));
        assertFalse(result.complete());
    }

    @Test void aPrefilledFieldIsNotReportedAsSuppliedWhenAnotherFieldTriggersTheRead()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel movie = new GeneratedClassModel("Movie");
        var country = movie.addField("country", FieldType.TEXT, FieldCardinality.SINGLE);
        country.ensureFallbackMapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        country.fallbackMapping().propertyPid("Infobox film.country");
        var runtime = movie.addField("runtime", FieldType.TEXT, FieldCardinality.SINGLE);
        runtime.ensureFallbackMapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        runtime.fallbackMapping().propertyPid("Infobox film.runtime");
        model.rootClass(movie);
        WikidataDynamicObject object = films(1).getFirst();
        object.put("country", "Existing value");

        var result = WikipediaInfoboxAcquisition.apply(model, List.of(object),
                GenerationLog.NOOP, new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7,
                        "{{Infobox film|runtime=143 minutes}}"));

        assertEquals("Existing value", object.get("country"));
        assertEquals("143 minutes", object.get("runtime"));
        assertEquals(1, result.values());
        assertEquals(List.of("runtime"), result.outcomes().stream()
                .map(WikipediaInfoboxAcquisition.FieldOutcome::field).toList(),
                "only the field pending before this article read has an outcome");
        assertEquals(1, result.count(WikipediaInfoboxAcquisition.OutcomeState.VALUE));
        assertEquals(0, result.count(
                WikipediaInfoboxAcquisition.OutcomeState.ANSWERED_EMPTY));
    }

    private static String digestOf(String wikitext) throws Exception {
        List<WikidataDynamicObject> objects = films(1);
        WikipediaInfoboxAcquisition.apply(model(), objects, GenerationLog.NOOP,
                new work.CancellationToken(), new SitelinkClient(),
                uri -> response("Film 1", 7, wikitext));
        return objects.getFirst().infoboxParameters().document().contentDigest().value();
    }

    private static void assertNotEquals(String unexpected, String actual) {
        org.junit.jupiter.api.Assertions.assertNotEquals(unexpected, actual);
    }

    private static GeneratedProjectModel model() {
        return model("Infobox film.country");
    }

    private static GeneratedProjectModel model(String key) {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel movie = new GeneratedClassModel("Movie");
        var country = movie.addField("country", FieldType.TEXT, FieldCardinality.SINGLE);
        var fallback = country.ensureFallbackMapping();
        fallback.sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
        fallback.propertyPid(key);
        model.rootClass(movie);
        return model;
    }

    private static List<WikidataDynamicObject> films(int count) {
        List<WikidataDynamicObject> objects = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            WikidataDynamicObject object = new WikidataDynamicObject("Q" + i, "Film " + i);
            object.type("Movie");
            objects.add(object);
        }
        return objects;
    }

    private static String response(String title, int revid, String wikitext) {
        return "{\"query\":{\"pages\":[{\"title\":\"" + title + "\",\"revisions\":[{\"revid\":"
                + revid + ",\"slots\":{\"main\":{\"content\":"
                + new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(wikitext)
                + "}}}]}]}}";
    }

    private static String renderedResponse(String title, int revid, String wikitext,
            String html) {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        return "{\"parse\":{\"title\":" + json.valueToTree(title) + ",\"revid\":"
                + revid + ",\"wikitext\":" + json.valueToTree(wikitext)
                + ",\"text\":" + json.valueToTree(html) + "}}";
    }

    /** The article title comes from the entity documents the run already fetches. */
    private static final class SitelinkClient extends wikidata.api.WikidataApiClient {
        SitelinkClient() { super(DEFAULT_USER_AGENT); }
        @Override protected com.fasterxml.jackson.databind.JsonNode getEntitiesBatch(
                List<String> qids, boolean withClaims) throws Exception {
            StringBuilder entities = new StringBuilder();
            for (String id : qids) {
                if (!entities.isEmpty()) entities.append(',');
                entities.append('"').append(id).append("\":{\"id\":\"").append(id)
                        .append("\",\"sitelinks\":{\"enwiki\":{\"title\":\"Film ")
                        .append(id.substring(1)).append("\"}}}");
            }
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree("{\"entities\":{" + entities + "}}");
        }
    }
}
