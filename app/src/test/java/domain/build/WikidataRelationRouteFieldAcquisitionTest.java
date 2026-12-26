package domain.build;

import domain.datasource.Datasources;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikimediaEntityLookup;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.api.FakeWikidataApiClient;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.config.FieldCardinality;
import domain.config.DomainReference;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.LinkPopulationBound;
import domain.config.ModelSourceExecutionPlan;
import domain.config.PopulationSelection;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikidataRelationRouteFieldAcquisitionTest {

    @Test void desertFieldsReadTheLocatorMapDescriptionAndCurrentCountries() throws Exception {
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/geography/geography.model.json").toFile());
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard());
        var locatorMap = plan.fieldValues("Desert", "locatorMap").steps().getFirst().binding();
        assertEquals("P242", locatorMap.recipe().parameter("property"));
        assertEquals(FieldType.IMAGE, model.findClass("Desert").fields().stream()
                .filter(field -> field.name().equals("locatorMap")).findFirst().orElseThrow().type());

        String id = "Q20155858";
        var desert = new WikidataDynamicObject(id, "Hamada du Draa");
        desert.type("Desert");
        var pool = List.of(desert);

        var api = new FakeWikidataApiClient() {
            @Override public PartialStatements getStatementsByPropertyPartial(List<String> owners,
                    List<String> properties, BatchLog log, StatementBatchCommitter committer,
                    StatementDetail detail) throws Exception {
                assertEquals(StatementDetail.FULL, detail);
                assertEquals(List.of("P17"), properties);
                return super.getStatementsByPropertyPartial(owners, properties, log, committer, detail);
            }
        };
        api.statement(id, "P17", new wikidata.api.WikidataApiClient.ApiStatement(
                        id + "$algeria", "Q262", "wikibase-entityid", Map.of(), "preferred", List.of()))
                .statement(id, "P17", id + "$morocco", "Q1028", Map.of())
                .statement(id, "P17", id + "$france", "Q142", Map.of("P582", List.of("1962")))
                .statement(id, "P17", new wikidata.api.WikidataApiClient.ApiStatement(
                        id + "$deprecated", "Q30", "wikibase-entityid", Map.of(), "deprecated", List.of()));
        var links = WikidataRelationRouteFieldAcquisition.apply(model, pool,
                plan.fieldValues("Desert", "countries"), api, null, GenerationLog.NOOP, new work.CancellationToken());
        assertEquals(2, links.values());
        assertEquals(List.of("preferred", "normal"), desert.wikidataStatementSources().stream()
                .map(domain.provenance.WikidataStatementSource::rank).toList());
        domain.compile.transform.EntityFieldTypeConstraints.applyLinkPopulationBounds(model, pool);
        var countries = (List<?>) desert.get("countries");
        assertEquals(List.of("Q262", "Q1028"), countries.stream().map(WikidataDynamicObject.class::cast)
                .map(WikidataDynamicObject::qid).toList());
        assertTrue(countries.stream().map(WikidataDynamicObject.class::cast).allMatch(link ->
                new DomainReference("Countries", "Country").equals(link.domainReference())));

        var sparql = new wikidata.FakeWikidataSparqlClient().row(Map.of(
                "entity", "http://www.wikidata.org/entity/" + id, "description", "plateau in Morocco"));
        WikidataComputedFieldAcquisition.apply(model, pool, plan.fieldValues("Desert", "description"),
                sparql, GenerationLog.NOOP);
        assertEquals("plateau in Morocco", desert.get("description"));
    }

    @Test void geographyAddsMissingInfoboxLinksOnlyToPublishedSettlements(@TempDir Path temp) throws Exception {
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/geography/geography.model.json").toFile());
        var field = "nearbySettlements";
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard())
                .fieldValues("BodyOfWater", field);
        assertTrue(plan.steps().stream().map(SourceExecutionPlan.Step::binding)
                .anyMatch(WikipediaDatasourceProvider::addsPublishedInfoboxLinks));
        var address = new DomainReference("Countries", "Settlement");
        var sea = new WikidataDynamicObject("Q545", "Baltic Sea");
        sea.type("BodyOfWater");
        var existing = WikidataDynamicObject.domainReference("Q167668", "Liepāja", address);
        sea.put(field, List.of(existing));
        var row = new WikipediaFragment("Liepāja, Helsinki, Gdynia", List.of(
                new WikipediaArticle.ArticleLink("Liepāja", "Liepāja", 0, 7),
                new WikipediaArticle.ArticleLink("Helsinki", "Helsinki", 9, 17),
                new WikipediaArticle.ArticleLink("Gdynia", "Gdynia", 19, 25)), List.of());
        var evidence = InfoboxParameters.fromEnglishWikipediaStructured("", Map.of(),
                Map.of("Settlements", row), "Baltic Sea", "1390592353");
        sea.infoboxEvidence(evidence, true, true);
        var river = new WikidataDynamicObject("Q1653", "Danube");
        river.type("River");
        river.infoboxEvidence(evidence, true, true);
        var unread = new WikidataDynamicObject("Q166", "Black Sea");
        unread.type("BodyOfWater");
        var lookup = new WikimediaEntityLookup(uri -> """
                {"query":{"pages":[
                    {"title":"Liepāja","pageprops":{"wikibase_item":"Q167668"}},
                    {"title":"Helsinki","pageprops":{"wikibase_item":"Q1757"}},
                    {"title":"Gdynia","pageprops":{"wikibase_item":"Q385"}}
                ]}}
                """);
        var queries = new work.QueryContext().with(WikimediaEntityLookup.class, lookup);
        var services = SourceRuntimeServices.builder()
                .put("wikidata", wikidata.api.WikidataApiClient.class, new FakeWikidataApiClient())
                .put(WikipediaDatasourceProvider.ID, work.QueryContext.class, queries)
                .put(WikipediaDatasourceProvider.ID, WikipediaInfoboxAcquisition.Fetcher.class,
                        title -> { throw new AssertionError("This recipe reads only retained rows"); })
                .build();
        var log = new ArrayList<String>();
        var pool = new ArrayList<>(List.of(sea, river, unread));
        var family = StandardExternalSourceFamilies.create().require(WikipediaDatasourceProvider.FAMILY_INFOBOX_FIELD);
        var context = new ExternalSourceFamily.Context(model, pool, plan, services,
                GenerationLog.of(log::add), new work.CancellationToken(), List.of());
        var result = family.acquire(context);

        assertEquals(1, result.values(), () -> String.join("\n", log));
        assertTrue(result.warnings().isEmpty());
        var values = (List<?>) sea.get(field);
        assertSame(existing, values.getFirst());
        var helsinki = (WikidataDynamicObject) values.get(1);
        assertEquals("Q1757", helsinki.qid());
        assertEquals(address, helsinki.domainReference());
        assertSame(evidence, sea.infoboxParameters());
        assertEquals(3, pool.size(), "links do not add Settlement instances to Geography");
        assertNull(river.get(field));
        assertNull(unread.get(field));
        assertTrue(log.stream().anyMatch(line -> line.contains("Gdynia") && line.contains("needs review")
                && line.contains("/Special:PermanentLink/1390592353")));
        assertEquals(0, family.acquire(context).values());

        var store = new WikidataDynamicObjectJsonStore();
        var snapshot = temp.resolve("geography.snapshot.json").toFile();
        store.save(pool, snapshot);
        var reopened = store.load(snapshot).getFirst();
        var savedLinks = ((List<?>) reopened.get(field)).stream().map(WikidataDynamicObject.class::cast).toList();
        assertEquals(List.of("Q167668", "Q1757"), savedLinks.stream().map(WikidataDynamicObject::qid).toList());
        assertTrue(savedLinks.stream().allMatch(link -> address.equals(link.domainReference())));
        assertEquals(evidence.document(), reopened.infoboxParameters().document());
    }

    @Test void geographyReadsPublishedSettlementsAndKeepsStatementsForSavedWaters() throws Exception {
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/geography/geography.model.json").toFile());
        var field = model.findClass("BodyOfWater").fields().stream()
                .filter(f -> f.name().equals("nearbySettlements")).findFirst().orElseThrow();
        var publication = field.linkPopulationBound().resolve(model.findClass("Countries:Settlement"));
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(model, Datasources.standard())
                .fieldValues(List.of(new SourceExecutionPlan.Field("BodyOfWater", field.name())));
        List<List<String>> requests = new ArrayList<>();
        var api = new FakeWikidataApiClient() {
            @Override
            public PartialStatements getStatementsByPropertyPartial(List<String> qids, List<String> properties,
                    BatchLog log, StatementBatchCommitter committer) throws Exception {
                assertEquals(List.of("P206"), properties);
                requests.add(List.copyOf(qids));
                return super.getStatementsByPropertyPartial(qids, properties, log, committer);
            }
        };
        api.statement("Q1781", "P206", "Q1781$danube", "Q1653", Map.of())
                .statement("Q72", "P206", "Q72$lake", "Q14407", Map.of())
                .statement("Q6506", "P206", "Q6506$sea", "Q166", Map.of())
                .statement("Q6506", "P206", "Q6506$other-water", "Q1070423", Map.of())
                .statement("Q99999999", "P206", "Q99999999$unpublished", "Q1653", Map.of());
        var danube = new WikidataDynamicObject("Q1653", "Danube");
        danube.type("River");
        var lake = new WikidataDynamicObject("Q14407", "Lake Zurich");
        lake.type("BodyOfWater");
        var sea = new WikidataDynamicObject("Q166", "Black Sea");
        sea.type("BodyOfWater");

        var acquired = WikidataRelationRouteFieldAcquisition.apply(model, List.of(danube, lake, sea),
                plan, api, null, GenerationLog.NOOP, new work.CancellationToken());

        assertEquals(1, requests.size());
        assertEquals(publication.qids(), Set.copyOf(requests.getFirst()));
        assertTrue(acquired.complete());
        assertEquals(3, acquired.values());
        assertEquals("Q1781", one(danube.get(field.name())).qid());
        assertEquals("Q72", one(lake.get(field.name())).qid());
        assertEquals("Q6506", one(sea.get(field.name())).qid());
        assertEquals(List.of("Q1781$danube"), danube.wikidataStatementSources()
                .stream().map(statement -> statement.statement()).toList());
        assertEquals(List.of("Q72$lake"), lake.wikidataStatementSources()
                .stream().map(statement -> statement.statement()).toList());
        assertEquals(List.of("Q6506$sea"), sea.wikidataStatementSources()
                .stream().map(statement -> statement.statement()).toList());
    }

    @Test void aRouteFillsLinksOnlyToThePublishedForeignPopulation() throws Exception {
        var model = new GeneratedProjectModel();
        var owner = new GeneratedClassModel("Character");
        var field = owner.addField("companions", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName("People:Person");
        model.rootClass(owner);

        var people = new GeneratedProjectModel();
        people.name("People");
        people.rootClass(new GeneratedClassModel("Person"));
        var population = new PopulationSelection("Saved people");
        population.className("Person");
        population.instanceQids(List.of("Q201"));
        population.publishInstances(true);
        people.addSelection(population);
        field.linkPopulationBound(new LinkPopulationBound(population.declarationId(), population.name()));
        DomainReference.resolve(model, name -> people);

        var plan = SourceExecutionPlan.compile(
                List.of(route("Character", "companions", "P40")), Datasources.standard());
        var first = character("Q101", "Character");
        var api = new FakeWikidataApiClient()
                .statement("Q101", "P40", "Q101$published", "Q201", Map.of())
                .statement("Q101", "P40", "Q101$unpublished", "Q202", Map.of());
        var result = WikidataRelationRouteFieldAcquisition.apply(model, List.of(first),
                plan, api, null, GenerationLog.NOOP, new work.CancellationToken());

        assertEquals(1, result.values());
        assertEquals("Q201", one(first.get("companions")).qid());
        assertEquals(List.of("Q101$published"),
                first.wikidataStatementSources().stream().map(source -> source.statement()).toList());
    }

    @Test void fillsOneEntityCollectionFromTheUnionOfConfiguredRoutes()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel character = new GeneratedClassModel("Character");
        GeneratedFieldModel children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Character");
        model.rootClass(character);
        String routes = """
                [{"id":"direct","label":"Direct child","steps":[
                   {"relation":"P40","direction":"OUTGOING"}]},
                 {"id":"qualified","label":"Named child group","steps":[
                   {"relation":"statement:P40","direction":"OUTGOING"},
                   {"relation":"qualifier:P3831","direction":"OUTGOING"},
                   {"relation":"P527","direction":"OUTGOING"}]}]
                """;
        SourceBinding binding = new SourceBinding(
                SourceBindingTarget.fieldValue("Character", "children",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes",
                        Map.of("routes", routes)));
        SourceExecutionPlan plan = SourceExecutionPlan.compile(
                List.of(binding), Datasources.standard());
        WikidataDynamicObject laocoon = character("Q101", "Laocoon");
        FakeWikidataApiClient api = new FakeWikidataApiClient()
                .statement("Q101", "P40", "Q101$P40-direct", "Q201", Map.of())
                .statement("Q101", "P40", "Q101$P40-group", "",
                        Map.of("P3831", List.of("Q301")))
                .statement("Q301", "P527", "Q301$P527-1", "Q202", Map.of())
                .statement("Q301", "P527", "Q301$P527-2", "Q203", Map.of());

        java.util.List<String> log = new java.util.ArrayList<>();
        WikidataRelationRouteFieldAcquisition.Result result =
                WikidataRelationRouteFieldAcquisition.apply(model, List.of(laocoon),
                        plan, api, null, GenerationLog.of(log::add),
                        new work.CancellationToken());

        assertEquals(1, result.fields(), String.join("", log));
        assertEquals(3, result.values(), String.join("", log));
        @SuppressWarnings("unchecked")
        List<WikidataDynamicObject> values =
                (List<WikidataDynamicObject>) laocoon.get("children");
        assertEquals(List.of("Q201", "Q202", "Q203"), values.stream()
                .map(WikidataDynamicObject::qid).toList());
        // A route links; it does not admit. The terminals stay bare so the ordinary
        // referent stamping decides membership, as for a property-loaded value.
        values.forEach(value -> assertTrue(!value.hasTypeStamp(), value.qid()));
        // The statements that made each path true are the owner's provenance; the
        // statement and its P3831 qualifier are one statement.
        assertEquals(List.of(
                        "Q101$P40-direct Q101 P40 Q201 {}",
                        "Q101$P40-group Q101 P40  {P3831=[Q301]}",
                        "Q301$P527-1 Q301 P527 Q202 {}",
                        "Q301$P527-2 Q301 P527 Q203 {}"),
                laocoon.wikidataStatementSources().stream()
                        .map(source -> source.statement() + " " + source.subject() + " "
                                + source.property() + " " + source.object() + " "
                                + source.qualifiers()).toList());
        assertEquals(List.of(
                        "direct Q201 Matched; final field not settled",
                        "qualified Q202 Matched; final field not settled",
                        "qualified Q203 Matched; final field not settled"),
                laocoon.wikidataRelationRouteMatches().stream()
                        .map(match -> match.routeId() + " " + match.terminal().qid()
                                + " " + match.status()).toList(),
                "coverage retains the exact configured route, not only its PIDs");
    }

    @Test void acquiredReferencesReenterTheExistingSemanticFieldPipeline()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel character = new GeneratedClassModel("Character");
        // Figure is not on a reference cycle with Character, so the ordinary referent
        // stamping admits a route terminal and the semantic pass loads its fields.
        GeneratedClassModel figure = new GeneratedClassModel("Figure");
        GeneratedClassModel artifact = new GeneratedClassModel("Artifact");
        GeneratedFieldModel children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Figure");
        GeneratedFieldModel father = figure.addField(
                "father", FieldType.ENTITY, FieldCardinality.COLLECTION);
        GeneratedFieldModel relics = figure.addField(
                "relics", FieldType.ENTITY, FieldCardinality.COLLECTION);
        relics.entityClassName("Artifact");
        model.rootClass(character);
        model.addClass(figure);
        model.addClass(artifact);
        SourceBinding route = new SourceBinding(
                SourceBindingTarget.fieldValue("Character", "children",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes", Map.of("routes", """
                        [{"id":"direct","label":"Direct child","steps":[
                          {"relation":"P40","direction":"OUTGOING"}]}]
                        """)));
        SourceBinding parent = new SourceBinding(
                SourceBindingTarget.fieldValue("Figure", "father",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "property-value", Map.of(
                        "property", "P22", "label", "father",
                        "sourceType", "SPARQL", "valueLanguage", "")));
        SourceBinding relicRoute = new SourceBinding(
                SourceBindingTarget.fieldValue("Figure", "relics",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes", Map.of("routes", """
                        [{"id":"relic","label":"Related relic","steps":[
                          {"relation":"P527","direction":"OUTGOING"}]}]
                        """)));
        domain.config.FieldSourceBindings.put(children, route);
        domain.config.FieldSourceBindings.put(father, parent);
        domain.config.FieldSourceBindings.put(relics, relicRoute);
        SourceExecutionPlan plan = SourceExecutionPlan.compile(
                List.of(route, parent, relicRoute), Datasources.standard());
        WikidataDynamicObject laocoon = character("Q101", "Laocoon");
        FakeWikidataApiClient api = new FakeWikidataApiClient()
                .entity("Q201", "child", Map.of("P22", List.of("Q301")))
                .entity("Q301", "parent")
                .entity("Q202", "relic")
                .statement("Q101", "P40", "Q101$P40-child", "Q201", Map.of())
                .statement("Q201", "P22", "Q201$P22-parent", "Q301", Map.of())
                .statement("Q201", "P527", "Q201$P527-relic", "Q202", Map.of());
        SourceRuntimeServices services = SourceRuntimeServices.builder()
                .put("wikidata", wikidata.api.WikidataApiClient.class, api)
                .build();

        ExternalSourceAcquisition.Applied result =
                ExternalSourceAcquisition.applyWithSemanticReplay(
                        model, List.of(laocoon), plan, services, GenerationLog.NOOP,
                        new work.CancellationToken(),
                        ExternalSourceAcquisition.FailurePolicy.STRICT,
                        List.of(), new GenerationQualityTracker(),
                        java.util.Set.of(
                                domain.datasource.wikidata.WikidataDatasourceProvider
                                        .FAMILY_RELATION_ROUTE_FIELD));

        assertEquals(2, result.sources().values(),
                "the Figure admitted by pass one must become a route owner in pass two");
        assertNotNull(result.semantic(),
                "entity-valued route results must trigger the shared semantic pass");
        WikidataDynamicObject child = one(laocoon.get("children"));
        assertEquals(java.util.Set.of("Figure"), child.directClassNames());
        assertEquals("Q301", one(child.get("father")).qid());
        WikidataDynamicObject relic = one(child.get("relics"));
        assertEquals("Q202", relic.qid());
        assertEquals(java.util.Set.of("Artifact"), relic.directClassNames());
    }

    @Test void aCyclicRouteReusesTheCompatibleMemberAlreadyInThePool()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel character = new GeneratedClassModel("Character");
        GeneratedFieldModel children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Character");
        model.rootClass(character);
        SourceBinding binding = route("Character", "children", "P40");
        SourceExecutionPlan plan = SourceExecutionPlan.compile(
                List.of(binding), Datasources.standard());
        WikidataDynamicObject owner = character("Q101", "Laocoon");
        WikidataDynamicObject existingChild = character("Q201", "Antiphantes");
        FakeWikidataApiClient api = new FakeWikidataApiClient()
                .statement("Q101", "P40", "Q101$P40-child", "Q201", Map.of());

        WikidataRelationRouteFieldAcquisition.apply(model,
                List.of(owner, existingChild), plan, api, null, GenerationLog.NOOP,
                new work.CancellationToken());

        assertSame(existingChild, one(owner.get("children")),
                "source identity is resolved inside the field's configured type");
    }

    @Test void pathsThroughSeveralQualifierValuesMergeOneStatementEvidence()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel character = new GeneratedClassModel("Character");
        GeneratedFieldModel children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Character");
        model.rootClass(character);
        String routes = """
                [{"id":"qualified","label":"Named child groups","steps":[
                  {"relation":"statement:P40","direction":"OUTGOING"},
                  {"relation":"qualifier:P3831","direction":"OUTGOING"},
                  {"relation":"P527","direction":"OUTGOING"}]}]
                """;
        SourceBinding binding = new SourceBinding(
                SourceBindingTarget.fieldValue("Character", "children",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes", Map.of("routes", routes)));
        SourceExecutionPlan plan = SourceExecutionPlan.compile(
                List.of(binding), Datasources.standard());
        WikidataDynamicObject owner = character("Q101", "Laocoon");
        FakeWikidataApiClient api = new FakeWikidataApiClient()
                .statement("Q101", "P40", "Q101$P40-groups", "",
                        Map.of("P3831", List.of("Q301", "Q302")))
                .statement("Q301", "P527", "Q301$P527-child", "Q201", Map.of())
                .statement("Q302", "P527", "Q302$P527-child", "Q202", Map.of());

        WikidataRelationRouteFieldAcquisition.apply(model, List.of(owner), plan,
                api, null, GenerationLog.NOOP, new work.CancellationToken());

        domain.provenance.WikidataStatementSource statement = owner.wikidataStatementSources()
                .stream().filter(source -> source.statement().equals("Q101$P40-groups"))
                .findFirst().orElseThrow();
        assertEquals(List.of("Q301", "Q302"), statement.qualifiers().get("P3831"));
    }

    private static SourceBinding route(String owner, String field, String pid) {
        return new SourceBinding(
                SourceBindingTarget.fieldValue(owner, field,
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes", Map.of("routes", """
                        [{"id":"direct","label":"Direct","steps":[
                          {"relation":"%s","direction":"OUTGOING"}]}]
                        """.formatted(pid))));
    }

    private static WikidataDynamicObject character(String qid, String label) {
        WikidataDynamicObject object = new WikidataDynamicObject(qid, label);
        object.type("Character");
        return object;
    }

    private static WikidataDynamicObject one(Object value) {
        if (value instanceof WikidataDynamicObject object) return object;
        if (value instanceof List<?> values && values.size() == 1
                && values.getFirst() instanceof WikidataDynamicObject object) return object;
        throw new AssertionError("Expected one entity value, got " + value);
    }
}
