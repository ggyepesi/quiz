package domain.config;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.build.ProjectBuild;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The configured Countries project replaces the hand-built States domain and its bundled
 * flags and shapes (#605). Its population is the current Wikidata item for each ISO code
 * in the application's list; where Wikidata has two items for a code, the choice agreed for
 * the domain is pinned here. A code with deprecated rank is not current: NL is on the kingdom.
 */
class CountriesModelTest {
    private static final File MODEL = new File("../data/wikidata/countries/countries.model.json");

    @Test void theShippedModelIsValidAndBuildsWithGenerateThenSave(@TempDir File directory) throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var validation = GeneratedProjectModelValidator.validate(model);
        assertTrue(validation.valid(), validation.format());
        assertFalse(CompiledPipelineRun.compile(PipelineRequest.generateDomain(model)).blocked());
        assertEquals(List.of("Generate project", "Save project"), ProjectBuild.plan(model, DomainStorage.in(directory))
                .stream().map(ProjectBuild.Step::description).toList());
        assertEquals(Set.of("Country", "USState", "Capital", "Currency", "Language"),
                Set.copyOf(model.classes().stream().map(GeneratedClassModel::className).toList()));
    }

    @Test void countriesAreTheAgreedItemsForTheIsoCodes() throws Exception {
        var country = new GeneratedProjectModelStore().load(MODEL).rootClass();
        var seeds = Set.copyOf(country.seedQids());
        assertEquals(250, seeds.size());
        assertTrue(seeds.containsAll(Set.of("Q229", "Q35", "Q29999", "Q6250", "Q1246")), seeds.toString());
        assertFalse(seeds.contains("Q756617"), "Denmark proper, not the Kingdom of Denmark");
        // Wikidata deprecates NL on the Netherlands (Q55); ISO 3166 names the kingdom.
        assertFalse(seeds.contains("Q55"), "NL is the Kingdom of the Netherlands, which carries the code");
        assertFalse(seeds.contains("Q40362"), "Western Sahara the territory, not the Sahrawi Republic");
    }

    @Test void theOutlineIsReadFromNaturalEarthByTheIsoCodeField() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var outline = model.rootClass().fields().stream().filter(field -> "outline".equals(field.name()))
                .findFirst().orElseThrow();
        var recipe = outline.sourceBindings().getFirst().recipe();
        assertEquals(NaturalEarthDatasourceProvider.ID, recipe.providerId());
        assertEquals("isoCode", recipe.parameter(NaturalEarthDatasourceProvider.CODE_FIELD));
        assertEquals("P297", model.rootClass().fields().stream().filter(field -> "isoCode".equals(field.name()))
                .findFirst().orElseThrow().mapping().propertyPid());
        assertEquals(EntityBound.instancesOf("Q35657"), model.findClass("USState").membership());
    }

    /** Saved legacy figures are curation that fills an empty value; the field itself reads
     *  Wikidata, so nothing in the model is a hand-entered source. */
    @Test void populationReadsWikidataAndTheSavedFiguresOnlyFillGaps() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        for (String className : List.of("Country", "USState")) {
            var population = model.findClass(className).fields().stream()
                    .filter(field -> "population".equals(field.name())).findFirst().orElseThrow();
            var recipe = population.sourceBindings().getFirst().recipe();
            assertEquals(WikidataDatasourceProvider.LATEST_DATED_QUANTITY, recipe.operationId(), className);
            assertEquals("P1082", recipe.parameter("property"), className);
            assertEquals("P585", recipe.parameter(WikidataDatasourceProvider.DATE_QUALIFIER), className);
            assertEquals(FieldSourceType.DATASOURCE, population.mapping().sourceType(), className);
        }
        String curation = java.nio.file.Files.readString(
                new File("../data/wikidata/countries/countries.curation.json").toPath());
        assertFalse(curation.contains("\"OVERRIDE\""), "saved figures never replace a Wikidata value");
        assertTrue(curation.contains("\"FILL_IF_EMPTY\""));
    }

    @Test void currentFlagsUseTheDirectWikidataImageField() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        for (String type : List.of("Country", "USState")) {
            var flag = model.findClass(type).fields().stream()
                    .filter(field -> "currentFlag".equals(field.name())).findFirst().orElseThrow();
            assertEquals(FieldType.IMAGE, flag.type());
            assertEquals("P41", flag.mapping().propertyPid());
            assertFalse(model.findClass(type).fields().stream().anyMatch(field -> "flag".equals(field.name())));
        }
    }

    @Test void handPickedFlagSelectionsAndPopulationCorrectionsWorkOnAReopenedSnapshot(
            @TempDir File directory) throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(MODEL);
        var sources = ManualCuration.forSnapshot(new File(MODEL.getParentFile(), "countries.snapshot.json"));
        var corrections = sources.corrections();
        assertEquals(233, corrections.stream().filter(correction -> "Country".equals(correction.type())).count());
        assertEquals(50, corrections.stream().filter(correction -> "USState".equals(correction.type())).count());
        assertTrue(corrections.stream().allMatch(correction -> correction.policy() == CorrectionPolicy.FILL_IF_EMPTY
                && correction.qid().equals(correction.source().entityId())
                && "P1082".equals(correction.source().propertyId())));
        assertTrue(corrections.stream().filter(correction -> "Country".equals(correction.type()))
                .allMatch(correction -> model.rootClass().seedQids().contains(correction.qid())));

        String birds = "Flag objects / Birds";
        String crescents = "Flag objects / Crescents";
        String stateDesign = "Flag objects / Design (US states)";
        assertEquals(304, model.selections().size());
        assertTrue(model.selections().stream().allMatch(PopulationSelection.class::isInstance));
        assertTrue(((PopulationSelection) model.findSelection(birds)).instanceQids().contains("Q79"));
        assertTrue(((PopulationSelection) model.findSelection(crescents)).instanceQids().contains("Q43"));
        assertTrue(((PopulationSelection) model.findSelection(stateDesign)).instanceQids().contains("Q173"));

        var snapshot = new File(directory, "countries.snapshot.json");
        var modelFile = new File(directory, MODEL.getName());
        Files.copy(ManualCuration.fileForSnapshot(new File(MODEL.getParentFile(), snapshot.getName())).toPath(),
                ManualCuration.fileForSnapshot(snapshot).toPath());
        var afghanistan = new WikidataDynamicObject("Q889", "Afghanistan");
        afghanistan.type("Country");
        var egypt = new WikidataDynamicObject("Q79", "Egypt");
        egypt.type("Country");
        var alabama = new WikidataDynamicObject("Q173", "Alabama");
        alabama.type("USState");
        alabama.put("population", 10L);
        store.save(model, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(List.of(afghanistan, egypt, alabama), snapshot, model);

        var reopened = DomainCatalog.openProject(snapshot, modelFile, DomainStorage.in(directory));
        var country = reopened.instances().stream().filter(view -> "Q889".equals(view.getIdentifier()))
                .findFirst().orElseThrow();
        var state = reopened.instances().stream().filter(view -> "Q173".equals(view.getIdentifier()))
                .findFirst().orElseThrow();
        assertEquals(41_454_761L, ((Number) FieldSet.of(country, reopened.fieldSchema("Country"))
                .read("population")).longValue());
        assertEquals(10L, ((Number) FieldSet.of(state, reopened.fieldSchema("USState"))
                .read("population")).longValue());
        assertEquals(List.of("Q79"), reopened.selectionMembers(birds).stream().map(Viewable::getIdentifier).toList());
        assertEquals(List.of("Q173"), reopened.selectionMembers(stateDesign).stream().map(Viewable::getIdentifier).toList());
    }
}
