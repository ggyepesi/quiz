package domain.datasource.naturalearth;

import domain.build.PopulationSourceExecution;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.compile.ProjectModelCompiler;
import domain.compile.rule.RuleTreeCompiler;
import domain.config.DatasourceClass;
import domain.config.EdgeMembershipMode;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GeneratedProjectModelValidator;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.workbench.execution.ui.GenerationWorkflows;
import org.junit.jupiter.api.Test;
import work.QueryContext;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaturalEarthLandformPopulationTest {
    private record Expectation(String className, String method, String example, int count, int conflicts) { }

    @Test void geographyGeneratesFromTheSameDeclaredLayersItsMapsUse() throws Exception {
        var geography = geography();
        var validation = GeneratedProjectModelValidator.validateForAcquisition(geography);
        assertTrue(validation.valid(), validation::format);
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(geography, Datasources.standard());
        var compiled = ProjectModelCompiler.compile(geography);
        for (var expected : List.of(new Expectation("Desert", "desert", "Q6583", 52, 0),
                new Expectation("Peak", "peak", "Q513", 522, 4))) {
            var clazz = geography.findClass(expected.className());
            assertNull(GenerationWorkflows.membershipProblem(geography, clazz));
            var rooted = geography.copyWithRoot(clazz);
            var run = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(rooted, clazz.className(), 1));
            assertFalse(run.blocked(), run::explain);
            var resolution = PopulationSourceExecution.resolve(geography, clazz, plan);
            assertTrue(resolution.pendingAcquisition(), expected.className());
            var acquisition = resolution.step().prepared().configuration(PopulationAcquisition.class);
            var population = acquisition.query().execute(new QueryContext());
            assertEquals(expected.count(), population.members().size(), expected.className());
            assertEquals(expected.conflicts(), population.unresolvedSourceRecords().size(), expected.className());
            var example = EntityRef.wikidata(expected.example());
            assertTrue(population.members().contains(example));
            var layers = geography.datasourceMethod(NaturalEarthDatasourceProvider.ID, expected.method()).geometryLayers();
            assertEquals(layers.getFirst().sourceUrl(), population.sources().get(example).getFirst().url());
            assertEquals(expected.count(), population.sources().size());
            var ids = population.members().stream().map(EntityRef::id).toList();
            assertEquals(ids, EdgeMembershipMode.exactPopulation(geography, expected.className()).qids());
            assertEquals(ids, compiled.findClass(expected.className()).orElseThrow().membership().qids());
            if (expected.method().equals("peak")) {
                assertFalse(population.members().contains(EntityRef.wikidata("Q26544")),
                        "a conflicting geometry is left for review");
            }
        }
    }

    @Test void mountainRangesUseWikidataFirstAndAddRangesFromTheirMapLayer() throws Exception {
        var geography = geography();
        var ranges = geography.findClass("MountainRange");
        assertNull(GenerationWorkflows.membershipProblem(geography, ranges));
        var rooted = geography.copyWithRoot(ranges);
        var run = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(rooted, ranges.className(), 1));
        assertFalse(run.blocked(), run::explain);

        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(geography, Datasources.standard());
        var primary = PopulationSourceExecution.resolve(geography, ranges, plan);
        assertEquals(PopulationSourceExecution.Resolution.Kind.LOCAL_SOURCE, primary.kind());
        assertEquals(WikidataDatasourceProvider.ID, primary.step().recipe().providerId());
        var rule = primary.apply(RuleTreeCompiler.compileClass(ranges, geography));
        assertEquals("P31", rule.propertyPid());
        assertEquals(List.of("Q46831"), rule.allSourceQids());
        assertFalse(rule.membershipIncludesDescendants());

        var supplement = plan.steps(SourceBindingTarget.additionalClassPopulation(ranges.className()));
        assertEquals(1, supplement.size());
        assertEquals(NaturalEarthDatasourceProvider.ID, supplement.getFirst().recipe().providerId());
        var acquisition = supplement.getFirst().prepared().configuration(PopulationAcquisition.class);
        var population = acquisition.query().execute(new QueryContext());
        assertEquals(187, population.members().size());
        assertEquals(4, population.unresolvedSourceRecords().size());
        assertEquals(187, population.sources().size());
        var layers = geography.datasourceMethod(NaturalEarthDatasourceProvider.ID, "mountainRange").geometryLayers();
        assertEquals(layers.getFirst().sourceUrl(),
                population.sources().get(EntityRef.wikidata("Q5451")).getFirst().url());
    }

    @Test void anIncompatibleLayerIsRefusedForBothMapsAndClassGeneration() throws Exception {
        var geography = geography();
        var naturalEarth = geography.findDatasourceClass("NaturalEarth");
        var layers = new LinkedHashMap<>(naturalEarth.geometryLayers());
        layers.put("peak", layers.get("desert"));
        geography.replaceDatasourceClass(naturalEarth, new DatasourceClass(naturalEarth.name(),
                naturalEarth.providerId(), naturalEarth.methodIds(), "", naturalEarth.instanceFieldIds(), false, layers));

        var map = geography.datasourceMethod(NaturalEarthDatasourceProvider.ID, "peak");
        var error = assertThrows(IllegalArgumentException.class,
                () -> map.resolve(Datasources.standard(), MapViewOperation.class));
        assertTrue(error.getMessage().contains("Physical region polygons"), error::getMessage);
        assertTrue(error.getMessage().contains("NaturalEarth.peak"), error::getMessage);

        var rooted = geography.copyWithRoot(geography.findClass("Peak"));
        var run = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(rooted, "Peak", 1));
        assertTrue(run.blocked(), run::explain);
        assertTrue(run.explain().contains(error.getMessage()), run::explain);
    }

    @Test void theDesertPopulationUsesItsEnglishNameWhenWikidataHasNoLabel() throws Exception {
        var geography = geography();
        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(geography, Datasources.standard());
        var population = PopulationSourceExecution.resolve(geography, geography.findClass("Desert"), plan)
                .acquire(new QueryContext(), GenerationLog.NOOP);
        var missingLabel = new WikidataDynamicObject("Q20155858", "Q20155858");
        var wikidataLabel = new WikidataDynamicObject("Q20155858", "Plateau du Draâ");
        PopulationSourceExecution.retainSources(List.of(missingLabel, wikidataLabel), population.sources());
        assertEquals("Hamada du Draa", missingLabel.getDisplayName());
        assertEquals("Plateau du Draâ", wikidataLabel.getDisplayName());
    }

    private static GeneratedProjectModel geography() throws Exception {
        return new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/geography/geography.model.json").toFile());
    }
}
