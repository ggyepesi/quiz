package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.DomainSave;
import domain.build.PipelineRequest;
import domain.build.ProjectBuild;
import domain.compile.ProjectModelCompiler;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.ProductCompiler;
import domain.compile.transform.ReferentClassStamp;
import domain.compile.transform.ReferentFieldLoad;
import domain.compile.transform.ReferentKindClassifier;
import domain.curation.Correction;
import domain.curation.ManualCuration;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import objectview.field.FieldSet;
import objectview.group.ViewableGroup;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Paintings, movements and collections are acquired through the ranked Painter population. */
class PaintingModelTest {
    private static final DomainStorage STORAGE = DomainStorage.in(new File("../data/wikidata"));

    @Test void theDomainCompilesWithPainterAsAnImportedPerson() throws Exception {
        var model = load();
        var compiled = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(compiled.blocked(), compiled.explain());

        var painter = model.findClass("Painter");
        assertEquals("Person", painter.baseClassName());
        assertEquals("Person", model.findClass("Person").importedFrom());
        assertEquals("statement-membership", painter.populationSource().operationId());
        assertEquals("P106", painter.membership().relationPid());
        assertEquals(List.of("Q1028181"), painter.membership().qids());
        assertEquals(Set.of("Q5"), painter.instanceMapping().allowedTypeQids());
        var excluded = Set.of("Q207", "Q5879", "Q392", "Q8016");
        assertEquals(excluded, painter.instanceMapping().excludedQids());
        for (var root : List.of(RuleTreeCompiler.compileProject(model),
                RuleTreeCompiler.compileProject(ProjectModelCompiler.compile(model)))) {
            assertEquals(excluded, root.excludedQids());
            String query = RuleNodeQueryBuilder.valuesQuery(root);
            assertTrue(query.contains("NOT IN"), query);
            for (String id : excluded) assertTrue(query.contains("wd:" + id), query);
        }
        assertEquals(FieldSourceMapping.RANK_BY_SITELINKS, painter.instanceMapping().rankBy());
        assertEquals(8000, painter.instanceMapping().limit());
        var rank = field(model, "Painter", "sitelinkCount");
        assertEquals(domain.datasource.schema.FieldType.NUMBER, rank.type());
        assertEquals(FieldCardinality.SINGLE, rank.cardinality());
        assertEquals(FieldSourceType.WIKIDATA_SITELINK_COUNT, rank.mapping().sourceType());
        var ordinal = field(model, "Painter", "sitelinkRank");
        assertEquals(FieldProductionKind.POPULATION_RANK, ordinal.mapping().productionKind());
        assertEquals("sitelinkCount", ordinal.mapping().rankBy());
        assertTrue(ordinal.sourceBindings().isEmpty());
        var earlierModel = model.copy();
        earlierModel.findClass("Painter").fields().removeIf(PopulationRankField::isRank);
        assertEquals(DomainSave.signature(earlierModel), DomainSave.signature(model));
        assertTrue(painter.seedQids().isEmpty());
    }

    @Test void paintingHasNoFixedPainterRosterAndCanSaveCollectionAdmission(@TempDir File directory) throws Exception {
        var model = load();
        var painter = model.findClass("Painter");
        assertTrue(ClassSourceBindings.additionalPopulationSources(painter).isEmpty());

        var admission = new domain.datasource.api.SourceRecipe("wikidata", "collection-holdings", Map.of(
                "collections", "Q252071 Q1338832", "minimumCollections", "1"));
        ClassSourceBindings.populationAdmission(painter, admission);
        var tempStorage = DomainStorage.in(directory);
        for (String dependency : List.of("Person", "Countries")) {
            var target = tempStorage.modelFile(dependency).toPath();
            Files.createDirectories(target.getParent());
            Files.copy(STORAGE.modelFile(dependency).toPath(), target);
        }
        var file = tempStorage.modelFile("Painting");
        Files.createDirectories(file.toPath().getParent());
        var store = new GeneratedProjectModelStore();
        store.save(model, file);
        var reopened = store.load(file);
        assertEquals(admission, ClassSourceBindings.populationAdmission(reopened.findClass("Painter")));
        var plan = ModelSourceExecutionPlan.compileStored(reopened, domain.datasource.Datasources.standard());
        var target = domain.datasource.api.SourceBindingTarget.populationAdmission("Painter");
        assertEquals(admission, plan.step(target).recipe());
    }

    @Test void aCleanPaintingBuildPlansToGenerateAndSaveTheProject(@TempDir File directory) throws Exception {
        var plan = ProjectBuild.plan(load(), DomainStorage.in(directory));
        assertEquals(List.of(BuildOperation.Kind.GENERATE_PROJECT, BuildOperation.Kind.SAVE_PROJECT_RESULT),
                plan.stream().map(step -> step.operation().kind()).toList());
        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs), plan.toString());
    }

    @Test void worksUseSeparateQueriesForEnglishArticlesAndCatalogueRecords() throws Exception {
        var model = load();
        var works = field(model, "Painter", "works");
        assertEquals("Painting", works.entityClassName());
        assertEquals("P170", works.mapping().propertyPid());
        assertEquals(RuleDirection.ITEM_TO_ROOT, works.mapping().direction());
        assertEquals(FieldProductionKind.CHILD_OBJECTS, works.mapping().productionKind());
        assertEquals(Set.of("Q3305213"), works.mapping().allowedTypeQids());
        assertTrue(works.mapping().requireSitelink());
        var bands = List.of(new ParentRankLimit(100, 30), new ParentRankLimit(500, 25),
                new ParentRankLimit(8000, 20));
        assertEquals(bands, works.mapping().parentRankLimits());
        assertEquals(30, ParentRankLimit.limitAt(bands, 100));
        assertEquals(25, ParentRankLimit.limitAt(bands, 101));
        assertEquals(25, ParentRankLimit.limitAt(bands, 500));
        assertEquals(20, ParentRankLimit.limitAt(bands, 501));
        assertEquals(20, ParentRankLimit.limitAt(bands, 8000));

        for (var root : List.of(RuleTreeCompiler.compileProject(model),
                RuleTreeCompiler.compileProject(ProjectModelCompiler.compile(model)))) {
            var child = root.edges().stream().filter(edge -> edge.fieldName().equals("works"))
                    .findFirst().orElseThrow().childNode();
            assertTrue(child.requireSitelink());
            assertTrue(root.rankBySitelinks());
            assertEquals(8000, root.limit());
            assertEquals(bands, child.parentRankLimits());
            assertEquals(30, child.limit());
            String query = RuleNodeQueryBuilder.rankedRelatedCandidatesBatch(
                    child.backboneCopy(child.limit()), List.of("Q762", "Q5593"), List.of(), child.allowedTypeQids());
            assertTrue(query.contains("VALUES ?parent { wd:Q762 wd:Q5593 }"), query);
            assertTrue(query.contains("?value wdt:P170 ?parent"), query);
            assertTrue(query.contains("schema:isPartOf <https://en.wikipedia.org/>"), query);
            assertTrue(query.contains("wikibase:sitelinks"), query);
            assertTrue(query.contains("FILTER EXISTS { ?value rdfs:label"), query);
            assertFalse(query.contains("catalogueRecord"), query);
            assertFalse(query.contains("LIMIT"), query);

            var catalogue = RuleNodeQueryBuilder.rankedCatalogueCandidatesBatch(
                    child.backboneCopy(child.limit()), List.of("Q762", "Q5593"),
                    List.of(), child.allowedTypeQids());
            assertTrue(catalogue.contains("VALUES ?parent { wd:Q762 wd:Q5593 }"), catalogue);
            assertTrue(catalogue.contains("?value wdt:P170 ?parent"), catalogue);
            assertTrue(catalogue.contains("?value p:P31 ?catalogueStatement"), catalogue);
            assertTrue(catalogue.contains("prov:wasDerivedFrom/pr:P854 ?catalogueRecord"), catalogue);
            assertTrue(catalogue.contains("museumsofindia.gov.in/repository/record/"), catalogue);
            assertTrue(catalogue.contains("en.mng.hu/artworks/"), catalogue);
            assertTrue(catalogue.contains("FILTER NOT EXISTS { ?value_article schema:about ?value"), catalogue);
            assertTrue(catalogue.contains("wikibase:sitelinks"), catalogue);
            assertFalse(catalogue.contains("LIMIT"), catalogue);
        }

        for (var name : List.of("Painting", "Movement", "Collection", "Museum")) {
            var clazz = model.findClass(name);
            assertNull(clazz.populationSource(), name + " has no population of its own");
            assertEquals(EntityBound.Kind.UNBOUNDED, clazz.membership().kind(), name);
        }
    }

    @Test void eachClassReadsTheAgreedProperties() throws Exception {
        var model = load();
        assertEquals(Map.of("movements", "", "movementGroups", "", "sitelinkCount", "", "sitelinkRank", "", "teachers", "P1066",
                        "students", "P802", "works", "P170"),
                properties(model, "Painter"));
        assertEquals(Map.of("creators", "P170", "inception", "P571", "image", "P18", "collections", "P195",
                        "movements", "P135", "genres", "P136", "depicts", "P180", "materials", "P186",
                        "height", "", "width", ""),
                properties(model, "Painting"));
        assertEquals(Map.of("start", "", "end", "P582", "partOf", "P361", "painters", ""),
                properties(model, "Movement"));
        assertEquals(Map.of("countries", "P17", "locations", "P131", "image", "P18", "holdingMuseum", ""),
                properties(model, "Collection"));

        assertEquals("Painter", field(model, "Painter", "teachers").entityClassName());
        assertEquals("Painter", field(model, "Painter", "students").entityClassName());
        assertEquals("Collection", field(model, "Painting", "collections").entityClassName());
        assertEquals("Collection", model.findClass("Museum").baseClassName());
        var holder = field(model, "Collection", "holdingMuseum");
        assertEquals("Museum", holder.entityClassName());
        assertEquals(FieldCardinality.SINGLE, holder.cardinality());
        assertEquals(FieldSourceType.MANUAL, holder.mapping().sourceType());
        assertEquals("Movement", field(model, "Painting", "movements").entityClassName());
        assertEquals("Movement", field(model, "Movement", "partOf").entityClassName());
        for (var name : List.of("genres", "depicts", "materials")) {
            assertTrue(field(model, "Painting", name).unclassedEntity(), name);
        }
    }

    @Test void movementPaintersAreDecidedByCorroboratedMembershipFromOnePainterSideRoute() throws Exception {
        var model = load();
        var movement = model.findClass("Movement");
        var painters = field(model, "Movement", "painters");
        assertTrue(painters.corroboratedMembership());
        var inputs = CorroboratedMembershipInputs.resolve(model, movement, painters);
        assertEquals(1, inputs.routes().size());
        var route = inputs.routes().getFirst();
        assertEquals(domain.membership.CorroboratedMembership.Kind.MEMBER_CLAIM, route.membershipClaimKind());
        assertEquals("P135", route.steps().getFirst().relation().relationId());
        assertEquals(domain.datasource.graph.GraphTraversalDirection.INCOMING, route.steps().getFirst().direction());
        assertEquals("painters", field(model, "Painter", "movements").mapping().inverseField(),
                "P135 is read once, from the movement side");
    }

    @Test void movementLinksAndGroupBacklinksOpenTheSameCardAfterReopening(@TempDir File directory) throws Exception {
        var model = load();
        var cubism = new WikidataDynamicObject("Q42934", "Cubism");
        cubism.type("Movement");
        var surrealism = new WikidataDynamicObject("Q39427", "Surrealism");
        surrealism.type("Movement");
        var painter = new WikidataDynamicObject("Q1", "Painter in two movements");
        painter.type("Painter");
        var otherPainter = new WikidataDynamicObject("Q2", "Painter in one movement");
        otherPainter.type("Painter");
        cubism.put("painters", List.of(painter, otherPainter));
        surrealism.put("painters", List.of(painter));
        var painting = new WikidataDynamicObject("Q3", "Painting in two movements");
        painting.type("Painting");
        painting.put("movements", List.of(cubism, surrealism));
        var pool = List.of(painter, otherPainter, painting, cubism, surrealism);
        ModelInverts.apply(model, pool, null);
        assertEquals(List.of(cubism, surrealism), painter.get("movements"),
                "a painter's movements are the inverse of the movements' reviewed painters");
        var single = otherPainter.get("movements");
        assertEquals(List.of(cubism), single instanceof List<?> list ? list : List.of(single));

        var storage = DomainStorage.in(directory);
        var file = storage.snapshotFile("Painting");
        assertTrue(storage.directory("Painting").mkdirs());
        var groups = ConfiguredGroups.snapshotTemplates(model, ProductCompiler.compile(model, pool));
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(pool, file, model, List.of(), null, null,
                List.of(), groups);
        var reopened = DomainCatalog.open(file, STORAGE.modelFile("Painting"), storage);
        var root = reopened.groupRoot("Painter");
        var movements = root.getChildren().stream().filter(group -> "Movements".equals(group.getName()))
                .findFirst().orElseThrow();
        var byName = movements.getChildren().stream().collect(Collectors.toMap(ViewableGroup::getName, group -> group));
        assertEquals(Set.of("Cubism", "Surrealism"), byName.keySet());
        var card = reopened.instancesOf("Painter").stream()
                .filter(p -> p.getIdentifier().equals(painter.qid())).findFirst().orElseThrow();
        var cardsByName = reopened.instancesOf("Movement").stream()
                .collect(Collectors.toMap(objectview.Viewable::getDisplayName, movement -> movement));
        var links = (List<?>) FieldSet.of(card).read("movementGroups");
        var painterMovements = (List<?>) FieldSet.of(card).read("movements");
        var paintingMovements = (List<?>) FieldSet.of(reopened.instancesOf("Painting").getFirst()).read("movements");
        assertEquals(Set.copyOf(cardsByName.values()), Set.copyOf(links));
        for (String name : byName.keySet()) {
            var group = byName.get(name);
            var movement = cardsByName.get(name);
            assertSame(movement, group.groupCardTarget());
            assertEquals(movement.getIdentifier(), group.getIdentifier());
            assertEquals("Movement", group.typeName());
            assertTrue(painterMovements.stream().anyMatch(value -> value == movement));
            assertTrue(paintingMovements.stream().anyMatch(value -> value == movement));
            assertTrue(links.stream().anyMatch(value -> value == movement));
            var fields = FieldSet.of(movement, reopened.fieldSchema("Movement"));
            assertEquals("Members", fields.field("painters").label());
            assertEquals(group.getMembers(), fields.read("painters"));
        }
        assertEquals(List.of(card), List.copyOf(byName.get("Surrealism").getMembers()));
    }

    @Test void savingRankBandsOmitsTheFormerPerParentLimit(@TempDir File directory) throws Exception {
        var model = load();
        var file = new File(directory, "painting.model.json");
        var store = new GeneratedProjectModelStore();
        store.save(model, file);
        var json = new ObjectMapper().readTree(file);
        var mappings = json.findValues("mapping").stream()
                .filter(mapping -> mapping.has("parentRankLimits")).toList();
        assertFalse(mappings.isEmpty());
        assertTrue(mappings.stream().noneMatch(mapping -> mapping.has("limit")));
        assertEquals(field(model, "Painter", "works").mapping().parentRankLimits(),
                field(store.loadRaw(file), "Painter", "works").mapping().parentRankLimits());
    }

    @Test void thePaintingLinksToACollectionWithItsOwnLocationAndImage() throws Exception {
        var model = load();
        var painting = new WikidataDynamicObject("Q725967", "Sunflowers");
        painting.type("Painting");
        var collection = new WikidataDynamicObject("Q180788", "National Gallery");
        painting.put("collections", List.of(collection));
        var instances = List.of(painting, collection);

        ReferentClassStamp.apply(model, instances);
        assertEquals("Collection", collection.typeName());

        var api = new WikidataApiClient("test") {
            @Override public Map<String, List<String>> getAliases(List<String> qids, BatchLog batchLog) {
                return Map.of();
            }

            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims)
                    throws java.io.IOException {
                return new ObjectMapper().readTree("""
                        {"entities":{
                          "Q180788":{"id":"Q180788","claims":{
                            "P17":[{"mainsnak":{"datavalue":{"type":"wikibase-entityid","value":{"id":"Q145"}}}}],
                            "P131":[{"mainsnak":{"datavalue":{"type":"wikibase-entityid","value":{"id":"Q84"}}}}],
                            "P18":[{"mainsnak":{"datavalue":{"type":"string","value":"National Gallery London.jpg"}}}]
                          }},
                          "Q145":{"id":"Q145","labels":{"en":{"value":"United Kingdom"}}},
                          "Q84":{"id":"Q84","labels":{"en":{"value":"London"}}},
                          "Q725967":{"id":"Q725967"}
                        }}
                        """);
            }
        };
        ReferentFieldLoad.load(model, instances, api, null, List.of());
        assertEquals(List.of(collection), painting.get("collections"));
        assertEquals("Q145", ((WikidataDynamicObject) ((List<?>) collection.get("countries")).getFirst()).qid());
        assertEquals("Q84", ((WikidataDynamicObject) ((List<?>) collection.get("locations")).getFirst()).qid());
        assertNotNull(collection.get("image"));
    }

    @Test void museumClassificationPreservesPaintingLinksAndOnlyVerifiedCollectionsGetHolders(
            @TempDir File directory) throws Exception {
        var model = load();
        var museumTypes = Map.of("Q160112", "Q207694", "Q180788", "Q33506",
                "Q19675", "Q207694", "Q214867", "Q3844310", "Q239303", "Q3196771", "Q190804", "Q17431399");
        var verifiedHolders = Map.of("Q3044768", "Q19675", "Q3044753", "Q19675",
                "Q46596638", "Q214867", "Q62274663", "Q214867", "Q22317527", "Q239303", "Q19750488", "Q190804");
        var api = new FakeWikidataApiClient();
        var collections = new ArrayList<WikidataDynamicObject>();
        museumTypes.forEach((qid, type) -> {
            collections.add(new WikidataDynamicObject(qid, qid));
            api.entity(qid, qid, Map.of("P31", List.of(type)));
        });
        for (String qid : verifiedHolders.keySet()) {
            collections.add(new WikidataDynamicObject(qid, qid));
            api.entity(qid, qid, Map.of("P31", List.of("Q201310")));
        }
        String forReview = "Q5637846"; // Carmen Thyssen Collection, a private collection with a loan
        collections.add(new WikidataDynamicObject(forReview, forReview));
        api.entity(forReview, forReview, Map.of("P31", List.of("Q201310"), "P195", List.of("Q176251")));
        var painting = new WikidataDynamicObject("Q208758", "Las Meninas");
        painting.type("Painting");
        painting.put("collections", List.copyOf(collections));
        var pool = new ArrayList<>(collections);
        pool.add(painting);

        ReferentClassStamp.apply(model, pool);
        assertEquals(museumTypes.size(), ReferentKindClassifier.apply(model, pool, api, null).classified());

        var storage = DomainStorage.in(directory);
        var snapshot = storage.snapshotFile("Painting");
        assertTrue(storage.directory("Painting").mkdirs());
        var curation = ManualCuration.forSnapshot(snapshot);
        Files.copy(ManualCuration.forSnapshot(STORAGE.snapshotFile("Painting")).file().toPath(),
                curation.file().toPath());
        assertEquals(verifiedHolders, ManualCuration.forSnapshot(snapshot).corrections().stream()
                .filter(entry -> "holdingMuseum".equals(entry.field()))
                .peek(entry -> assertTrue(entry.source().recordUrl().startsWith("https://")))
                .collect(Collectors.toMap(Correction::qid, Correction::referenceIdentifier)));
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(pool, snapshot, model,
                List.of(), null, null, List.of(), null);
        var reopened = DomainCatalog.open(snapshot, STORAGE.modelFile("Painting"), storage);
        var museums = reopened.instancesOf("Museum").stream().collect(Collectors.toMap(
                museum -> museum.getIdentifier(), museum -> museum));
        assertEquals(museumTypes.keySet(), museums.keySet());
        var reopenedPainting = reopened.instancesOf("Painting").getFirst();
        var links = ((List<?>) FieldSet.of(reopenedPainting).read("collections")).stream()
                .map(objectview.Viewable.class::cast)
                .collect(Collectors.toMap(card -> card.getIdentifier(), card -> card));
        assertEquals(collections.size(), links.size());
        museums.forEach((qid, museum) -> assertSame(museum, links.get(qid)));
        verifiedHolders.forEach((qid, holder) -> assertSame(museums.get(holder),
                FieldSet.of(links.get(qid)).read("holdingMuseum")));
        assertNull(FieldSet.of(links.get(forReview)).read("holdingMuseum"));
    }

    private static Map<String, String> properties(GeneratedProjectModel model, String className) {
        return model.findClass(className).fields().stream().collect(Collectors.toMap(
                GeneratedFieldModel::name, field -> field.mapping().propertyPid()));
    }

    private static GeneratedFieldModel field(GeneratedProjectModel model, String className, String name) {
        var field = model.findClass(className).fields().stream()
                .filter(candidate -> candidate.name().equals(name)).findFirst().orElse(null);
        assertNotNull(field, className + "." + name);
        return field;
    }

    private static GeneratedProjectModel load() throws Exception {
        return new GeneratedProjectModelStore().load(STORAGE.modelFile("Painting"));
    }
}
