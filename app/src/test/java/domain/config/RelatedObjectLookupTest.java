package domain.config;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.DomainSave;
import domain.build.PipelineRequest;
import domain.build.PopulationSourceExecution;
import domain.compile.rule.RuleNode;
import domain.compile.rule.RuleTreeCompiler;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.runtime.RuleTreeExtractor;
import domain.runtime.WikidataObjectRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.api.FakeWikidataApiClient;
import wikidata.FakeWikidataSparqlClient;
import wikidata.QualifierCondition;
import wikidata.WikidataBinding;
import wikidata.explore.query.logical.PreviewRelatedPopulationTypesQuery;
import wikidata.query.core.WikidataAccess;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RelatedObjectLookupTest {
    private static final String METHOD = "lookup:subdivisions-test";

    @Test void twoImportingFieldsFollowOneEditedMethodInPreviewAndGeneration(@TempDir Path temp) throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        var store = new GeneratedProjectModelStore();
        var definitions = new GeneratedProjectModel();
        definitions.name("AdministrativeLookups");
        definitions.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        definitions.replaceDatasourceClass(null, declarations("Regions of a country", "P150"));
        store.save(definitions, storage.modelFile(definitions.name()));

        var authored = new GeneratedProjectModel();
        authored.name("RegionalAtlas");
        authored.rootClass(new GeneratedClassModel("Country"));
        authored.addClass(new GeneratedClassModel("Territory"));
        authored.addClass(new GeneratedClassModel("Region"));
        authored.addImport(new ModelImport(definitions.name(), List.of("RegionDiscovery")));
        var japan = new Call("Country", "Q17", "Q50337", "Q1490");
        var canada = new Call("Territory", "Q16", "Q11828004", "Q1904");
        for (var call : List.of(japan, canada)) addCall(authored, call);
        var importerFile = storage.modelFile(authored.name());
        var resolved = ModelImportResolver.resolve(authored, ignored -> definitions);
        store.save(resolved, importerFile);
        var first = store.load(importerFile);
        assertTrue(first.findDatasourceClass("RegionDiscovery").isImported());
        assertNotNull(first.findDatasourceClass("Wikidata"));
        var initialSignature = DomainSave.signature(first);
        assertFalse(initialSignature.isBlank());
        for (var call : List.of(japan, canada)) verifyCall(first, call, "P150");

        definitions.replaceDatasourceClass(definitions.findDatasourceClass("RegionDiscovery"),
                declarations("Administrative regions", "P150"));
        store.save(definitions, storage.modelFile(definitions.name()));
        var renamed = store.load(importerFile);
        assertEquals("Administrative regions", renamed.datasourceMethod("wikidata", METHOD).toString());
        assertEquals(initialSignature, DomainSave.signature(renamed));

        definitions.replaceDatasourceClass(definitions.findDatasourceClass("RegionDiscovery"),
                declarations("Administrative regions", "P527"));
        store.save(definitions, storage.modelFile(definitions.name()));
        var changed = store.load(importerFile);
        assertNotEquals(initialSignature, DomainSave.signature(changed));
        for (var call : List.of(japan, canada)) verifyCall(changed, call, "P527");
    }

    private record Call(String owner, String subject, String type, String result) { }

    private static DatasourceClass declarations(String name, String property) {
        var lookup = new RelatedObjectLookup(METHOD, name, property, RuleDirection.ROOT_TO_ITEM,
                QualifierCondition.absent("P582"), new AdditionalRelation("P131", RuleDirection.ITEM_TO_ROOT, "P576"),
                200, false, List.of());
        return new DatasourceClass("RegionDiscovery", "wikidata", List.of(), "", List.of(),
                false, Map.of(), List.of(lookup));
    }

    private static void addCall(GeneratedProjectModel model, Call call) {
        var owner = model.findClass(call.owner());
        owner.seedQids().add(call.subject());
        var regions = owner.addField("regions", FieldType.ENTITY, FieldCardinality.COLLECTION);
        regions.entityClassName("Region");
        regions.mapping().productionKind(FieldProductionKind.CHILD_OBJECTS);
        regions.mapping().startingSubjects(Map.of(call.subject(),
                new FieldSourceMapping.StartingSubject("", List.of(call.type()))));
        FieldSourceBindings.put(regions, new SourceBinding(
                SourceBindingTarget.fieldValue(call.owner(), "regions", SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", METHOD, Map.of())));
    }

    private static void verifyCall(GeneratedProjectModel model, Call call, String property) throws Exception {
        var field = model.findClass(call.owner()).fields().getFirst();
        var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        assertEquals(METHOD, binding.recipe().operationId());
        assertTrue(field.mapping().propertyPid().isEmpty());
        assertNull(field.mapping().additionalRelation());
        var generation = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(generation.blocked(), generation.toString());
        var compiled = generation.model();
        var root = RuleTreeCompiler.compileClass(compiled.findClass(call.owner()).orElseThrow(), compiled);
        root.includedFields().clear();
        PopulationSourceExecution.applyExact(root, List.of(call.subject()));
        RuleNode lookup = root.edges().getFirst().childNode();

        var previewQueries = new ArrayList<String>();
        try (var source = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String sparql) {
                previewQueries.add(sparql);
                return sparql.contains("wdt:P31 ?type")
                        ? List.of(new WikidataBinding(Map.of("value", url(call.result()), "type", url(call.type()))))
                        : List.of(new WikidataBinding(Map.of("value", url(call.result()))));
            }
        }) {
            var result = new PreviewRelatedPopulationTypesQuery(lookup, call.subject(), call.owner())
                    .execute(WikidataAccess.of(source, null).bind());
            assertEquals(1, result.candidateCount());
            assertEquals(call.type(), result.types().getFirst().qid());
            assertTrue(previewQueries.getFirst().contains("wd:" + call.subject() + " p:" + property));
        }

        var generatedQueries = new ArrayList<String>();
        var objects = new WikidataObjectRegistry();
        var api = new FakeWikidataApiClient().entity(call.subject(), call.owner()).entity(call.result(), "A region");
        try (var source = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String sparql) {
                generatedQueries.add(sparql);
                String item = sparql.contains("?value_qs ps:" + property) ? call.result() : call.subject();
                return List.of(new WikidataBinding(Map.of("value", url(item))));
            }
        }) {
            new RuleTreeExtractor(source, objects).api(api).load(root, 1);
        }
        var childQuery = generatedQueries.stream().filter(query -> query.contains("?value_qs ps:" + property))
                .findFirst().orElseThrow();
        assertTrue(childQuery.contains("wd:" + call.subject() + " p:" + property));
        assertTrue(childQuery.contains("VALUES ?allowedType { wd:" + call.type() + " }"));
        assertTrue(childQuery.contains("pq:P582"));
        assertTrue(childQuery.contains("wdt:P576"));
        assertNotNull(objects.get(call.result()));
    }

    private static String url(String qid) { return "http://www.wikidata.org/entity/" + qid; }
}
