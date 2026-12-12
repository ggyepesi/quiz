package domain.config;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.build.ProjectBuild;
import domain.curation.CorrectionPolicy;
import domain.curation.CuratedInstance;
import domain.curation.ManualCuration;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.Datasources;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.wikipedia.WikipediaTablePopulationOperation;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.group.ViewableGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The configured Countries project replaces the hand-built States domain and its bundled
 * flags and shapes (#605). The Country population comes from Wikipedia's ISO tables
 * and selected entries in its continent tables.
 */
class CountriesModelTest {
    private static final File MODEL = new File("../data/wikidata/countries/countries.model.json");

    @Test void theShippedModelGeneratesInstancesAndBuildsFlagColorGroupsBeforeSaving(@TempDir File directory) throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var validation = GeneratedProjectModelValidator.validate(model);
        assertTrue(validation.valid(), validation.format());
        assertFalse(CompiledPipelineRun.compile(PipelineRequest.generateDomain(model)).blocked());
        assertEquals(List.of("Generate project", "Fill generated groups — Flag color combinations from Wikipedia", "Save project"),
                ProjectBuild.plan(model, DomainStorage.in(directory))
                .stream().map(ProjectBuild.Step::description).toList());
        var flags = model.groupTemplates().stream().filter(template -> template.name().equals("Flag color combinations"))
                .findFirst().orElseThrow();
        assertEquals(domain.datasource.wikipedia.WikipediaSectionImageGroupOperation.ID, flags.groupSource().operationId());
        assertTrue(flags.problems(model).isEmpty(), flags.problems(model).toString());
        assertEquals(Set.of("Country", "USState", "Capital", "Currency", "CountryGroup"),
                Set.copyOf(model.classes().stream().filter(clazz -> !clazz.isReferenced())
                        .map(GeneratedClassModel::className).toList()));
        assertEquals(Set.of("Languages:Language", "Languages:LanguageFamily"),
                Set.copyOf(model.classes().stream().filter(GeneratedClassModel::isReferenced)
                        .map(GeneratedClassModel::className).toList()),
                "Languages owns the language cards; Countries links to them");
    }

    @Test void thePopulationPlanCompilesAllFourTableSources() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        assertTrue(model.rootClass().seedQids().isEmpty());
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var baseline = plan.step(SourceBindingTarget.classPopulation("Country"));
        var additional = plan.steps(SourceBindingTarget.additionalClassPopulation("Country"));
        assertEquals(WikipediaTablePopulationOperation.ID, baseline.recipe().operationId());
        assertEquals("ISO 3166-1", baseline.recipe().parameter("article"));
        assertEquals("Exclude cell text", baseline.recipe().parameter("filterComparison"));
        assertEquals("TW", baseline.recipe().parameter("filterValues"));
        assertEquals(List.of("List of sovereign states and dependent territories by continent",
                "ISO 3166-2:BQ", "ISO 3166-2:SH"), additional.stream()
                .map(step -> step.recipe().parameter("article")).toList());
        assertEquals("Linked article title", additional.getFirst().recipe().parameter("filterComparison"));
        assertEquals(List.of("Taiwan", "Kosovo", "Akrotiri and Dhekelia", "Ashmore and Cartier Islands",
                "Coral Sea Islands", "Clipperton Island"),
                List.of(additional.getFirst().recipe().parameter("filterValues").split(" \\| ")));
        assertEquals(List.of("BQ-BO | BQ-SA | BQ-SE", "SH-AC | SH-HL | SH-TA"),
                additional.subList(1, 3).stream().map(step -> step.recipe().parameter("filterValues")).toList());
        assertTrue(additional.stream().allMatch(step ->
                step.recipe().operationId().equals(WikipediaTablePopulationOperation.ID)));
    }

    @Test void configuredGroupRecordsAndTerritoryLinksResolveToTheSavedCountryCards(@TempDir File directory)
            throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(MODEL);
        var groupClass = model.findClass("CountryGroup");
        var template = model.groupTemplates().stream()
                .filter(value -> value.source(model) == groupClass).findFirst().orElseThrow();
        assertEquals("members", template.membersField());
        var memberField = groupClass.fields().stream().filter(field -> "members".equals(field.name()))
                .findFirst().orElseThrow();
        assertEquals("Country", memberField.entityClassName());
        assertEquals(FieldCardinality.COLLECTION, memberField.cardinality());

        var curationFile = new File(MODEL.getParentFile(), "countries.curation.json");
        var curation = new ManualCuration(curationFile).load();
        var roster = curation.instances().stream()
                .flatMap(group -> group.fields().stream())
                .flatMap(field -> field.references().stream()).map(CuratedInstance.Reference::id).toList();
        assertEquals(260, roster.size());
        assertEquals(260, Set.copyOf(roster).size(), "groups partition the roster");
        var pool = roster.stream().map(id -> {
            var country = new WikidataDynamicObject(id, id);
            country.type("Country");
            return country;
        }).toList();

        var field = model.rootClass().fields().stream().filter(value -> "territories".equals(value.name()))
                .findFirst().orElseThrow();
        assertEquals("Country", field.entityClassName());
        assertEquals(FieldRenderMode.REFERENCE, field.renderMode());

        var storage = DomainStorage.in(directory);
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        store.save(model, modelFile);
        Files.copy(curationFile.toPath(), ManualCuration.fileForSnapshot(snapshot).toPath());
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(pool, snapshot, model);
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(260, reopened.instancesOf("Country").size());
        assertTrue(reopened.instancesOf("Country").stream().allMatch(card ->
                card.directClassNames().equals(Set.of("Country"))));
        assertEquals(3, reopened.instancesOf("CountryGroup").size());
        var outline = reopened.groupRoot("Country").getChildren().iterator().next();
        assertEquals(Map.of("UN members", 193, "Other countries", 6, "Territories and special areas", 61),
                outline.getChildren().stream().collect(Collectors.toMap(ViewableGroup::getDisplayName,
                        group -> group.getMembers().size())));
        for (var group : outline.getChildren()) {
            assertTrue(reopened.instancesOf("CountryGroup").contains(group.description()));
            assertNotSame(group.description(), group.groupCardTarget());
        }

        var byId = reopened.instancesOf("Country").stream().collect(Collectors.toMap(Viewable::getIdentifier,
                value -> value));
        var allTerritories = reopened.instancesOf("Country").stream()
                .flatMap(country -> {
                    var value = FieldSet.of(country, reopened.fieldSchema("Country")).read("territories");
                    return value instanceof List<?> values ? values.stream() : Stream.empty();
                })
                .map(Viewable.class::cast).map(Viewable::getIdentifier).toList();
        assertEquals(59, allTerritories.size());
        assertEquals(59, Set.copyOf(allTerritories).size());
        for (var pair : Map.of("Q408", Set.of("Q133888", "Q31063", "Q36004", "Q172216", "Q131198", "Q31057"),
                "Q27561", Set.of("Q25396", "Q25528", "Q26180"),
                "Q192184", Set.of("Q34497", "Q46197", "Q220982"),
                "Q35", Set.of("Q223", "Q4628")).entrySet()) {
            var fields = FieldSet.of(byId.get(pair.getKey()), reopened.fieldSchema("Country"));
            List<?> links = assertInstanceOf(List.class, fields.read("territories"));
            assertEquals(pair.getValue(), Set.copyOf(links.stream().map(Viewable.class::cast)
                    .map(Viewable::getIdentifier).toList()));
            for (Object link : links) {
                var member = assertInstanceOf(Viewable.class, link);
                assertSame(byId.get(member.getIdentifier()), member);
            }
        }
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

    @Test void sharedFlagsAreKeptAsSourceData() {
        var curation = ManualCuration.forSnapshot(new File(MODEL.getParentFile(), "countries.snapshot.json"));
        var territories = Set.of("Q37362", "Q133888", "Q172216", "Q161258");
        assertFalse(curation.corrections().stream().anyMatch(correction ->
                "currentFlag".equals(correction.field()) && territories.contains(correction.qid())
                        && correction.authoritative()
                        && (correction.value() == null || List.of().equals(correction.value()))));
    }

    @Test void handPickedFlagSelectionsAndPopulationCorrectionsWorkOnAReopenedSnapshot(
            @TempDir File directory) throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(MODEL);
        var sources = ManualCuration.forSnapshot(new File(MODEL.getParentFile(), "countries.snapshot.json"));
        var corrections = sources.corrections().stream()
                .filter(correction -> correction.field().equals("population")).toList();
        assertEquals(233, corrections.stream().filter(correction -> "Country".equals(correction.type())).count());
        assertEquals(50, corrections.stream().filter(correction -> "USState".equals(correction.type())).count());
        assertTrue(corrections.stream().allMatch(correction -> correction.policy() == CorrectionPolicy.FILL_IF_EMPTY
                && correction.qid().equals(correction.source().entityId())
                && "P1082".equals(correction.source().propertyId())));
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
