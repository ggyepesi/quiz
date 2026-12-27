package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.build.ProjectBuild;
import domain.compile.ProjectModelCompiler;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.transform.ReferentClassStamp;
import domain.compile.transform.ReferentFieldLoad;
import domain.runtime.WikidataDynamicObject;
import wikidata.api.WikidataApiClient;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        assertEquals(5000, painter.instanceMapping().limit());
        assertTrue(painter.seedQids().isEmpty());
    }

    @Test void aCleanPaintingBuildPlansToGenerateAndSaveTheProject(@TempDir File directory) throws Exception {
        var plan = ProjectBuild.plan(load(), DomainStorage.in(directory));
        assertEquals(List.of(BuildOperation.Kind.GENERATE_PROJECT, BuildOperation.Kind.SAVE_PROJECT_RESULT),
                plan.stream().map(step -> step.operation().kind()).toList());
        assertTrue(plan.stream().allMatch(ProjectBuild.Step::runs), plan.toString());
    }

    @Test void paintingsComeOnlyFromThePaintersOwnWorksWithAnEnglishArticle() throws Exception {
        var model = load();
        var works = field(model, "Painter", "works");
        assertEquals("Painting", works.entityClassName());
        assertEquals("P170", works.mapping().propertyPid());
        assertEquals(RuleDirection.ITEM_TO_ROOT, works.mapping().direction());
        assertEquals(FieldProductionKind.CHILD_OBJECTS, works.mapping().productionKind());
        assertEquals(Set.of("Q3305213"), works.mapping().allowedTypeQids());
        assertTrue(works.mapping().requireSitelink());
        var bands = List.of(new ParentRankLimit(100, 30), new ParentRankLimit(500, 25),
                new ParentRankLimit(5000, 20));
        assertEquals(bands, works.mapping().parentRankLimits());
        assertEquals(30, ParentRankLimit.limitAt(bands, 100));
        assertEquals(25, ParentRankLimit.limitAt(bands, 101));
        assertEquals(25, ParentRankLimit.limitAt(bands, 500));
        assertEquals(20, ParentRankLimit.limitAt(bands, 501));
        assertEquals(20, ParentRankLimit.limitAt(bands, 5000));

        for (var root : List.of(RuleTreeCompiler.compileProject(model),
                RuleTreeCompiler.compileProject(ProjectModelCompiler.compile(model)))) {
            var child = root.edges().stream().filter(edge -> edge.fieldName().equals("works"))
                    .findFirst().orElseThrow().childNode();
            assertTrue(child.requireSitelink());
            assertTrue(root.rankBySitelinks());
            assertEquals(5000, root.limit());
            assertEquals(bands, child.parentRankLimits());
            assertEquals(30, child.limit());
            String query = RuleNodeQueryBuilder.rankedRelatedCandidatesBatch(
                    child.backboneCopy(child.limit()), List.of("Q762", "Q5593"), List.of(), child.allowedTypeQids());
            assertTrue(query.contains("VALUES ?parent { wd:Q762 wd:Q5593 }"), query);
            assertTrue(query.contains("?value wdt:P170 ?parent"), query);
            assertTrue(query.contains("schema:isPartOf <https://en.wikipedia.org/>"), query);
            assertTrue(query.contains("wikibase:sitelinks"), query);
            assertTrue(query.contains("FILTER EXISTS { ?value rdfs:label"), query);
            assertFalse(query.contains("LIMIT"), query);
        }

        for (var name : List.of("Painting", "Movement", "Collection")) {
            var clazz = model.findClass(name);
            assertNull(clazz.populationSource(), name + " has no population of its own");
            assertEquals(EntityBound.Kind.UNBOUNDED, clazz.membership().kind(), name);
        }
    }

    @Test void eachClassReadsTheAgreedProperties() throws Exception {
        var model = load();
        assertEquals(Map.of("movements", "P135", "teachers", "P1066", "students", "P802", "works", "P170"),
                properties(model, "Painter"));
        assertEquals(Map.of("creators", "P170", "inception", "P571", "image", "P18", "collections", "P195",
                        "movements", "P135", "genres", "P136", "depicts", "P180", "materials", "P186",
                        "height", "", "width", ""),
                properties(model, "Painting"));
        assertEquals(Map.of("start", "", "end", "P582", "partOf", "P361"), properties(model, "Movement"));
        assertEquals(Map.of("countries", "P17", "locations", "P131", "image", "P18"), properties(model, "Collection"));

        assertEquals("Painter", field(model, "Painter", "teachers").entityClassName());
        assertEquals("Painter", field(model, "Painter", "students").entityClassName());
        assertEquals("Collection", field(model, "Painting", "collections").entityClassName());
        assertNull(model.findClass("Museum"));
        assertTrue(model.entityKindRules().stream().noneMatch(rule -> "Museum".equals(rule.className())));
        assertEquals("Movement", field(model, "Painting", "movements").entityClassName());
        assertEquals("Movement", field(model, "Movement", "partOf").entityClassName());
        for (var name : List.of("genres", "depicts", "materials")) {
            assertTrue(field(model, "Painting", name).unclassedEntity(), name);
        }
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
