package domain.config;

import dataset.DomainStorage;
import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.pageviews.PageviewsDatasourceProvider;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelSourceExecutionPlanTest {

    @Test void aMissingDatasourceMethodCannotFallbackToARegistryOperation() {
        var project = new GeneratedProjectModel();
        var owner = project.rootClass();
        owner.addField("area", FieldType.NUMBER, FieldCardinality.SINGLE).mapping().propertyPid("P2046");
        var registry = Datasources.standard();
        assertTrue(project.findDatasourceClass("Wikidata").isSystem());
        assertNotNull(ModelSourceExecutionPlan.synchronizeAndCompile(project, registry).steps(BindingScope.FIELD_VALUE)
                .getFirst().operation());
        project.systemDatasourceClasses(List.of());
        var error = assertThrows(IllegalArgumentException.class,
                () -> ModelSourceExecutionPlan.compileStored(project, registry));
        assertTrue(error.getMessage().contains("wikidata.property-value"), error.getMessage());
        assertTrue(error.getMessage().contains(owner.className() + ".area"), error.getMessage());
    }

    @Test void savingChecksAnUnbankedFieldAgainstTheProjectsDatasourceDeclaration(@TempDir Path temp) {
        var project = new GeneratedProjectModel();
        var owner = project.rootClass();
        owner.addField("area", FieldType.NUMBER, FieldCardinality.SINGLE).mapping().propertyPid("P2046");
        project.replaceDatasourceClass(null, new DatasourceClass("Local Wikidata", "wikidata", List.of()));
        var file = temp.resolve("test.model.json").toFile();
        var store = new GeneratedProjectModelStore();
        var error = assertThrows(IOException.class, () -> store.save(project, file));
        assertTrue(error.getMessage().contains(owner.className() + ".area"), error.getMessage());
        assertTrue(error.getMessage().contains("Local Wikidata"), error.getMessage());
        assertFalse(file.exists());
    }

    @Test void anEmptyDatasourceDeclarationCanBeSavedAndReopened(@TempDir Path temp) throws Exception {
        var project = new GeneratedProjectModel();
        project.replaceDatasourceClass(null, new DatasourceClass("Local Wikidata", "wikidata", List.of()));
        var file = temp.resolve("empty-datasource.model.json").toFile();
        var store = new GeneratedProjectModelStore();

        store.save(project, file);

        var reopened = store.load(file);
        assertTrue(reopened.findDatasourceClass("Local Wikidata").methods().isEmpty());
    }

    @Test void namedLookupsAreRegisteredForTheirProjectOnly() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var store = new GeneratedProjectModelStore();
        var countries = store.load(storage.modelFile("Countries"));
        var geography = store.load(storage.modelFile("Geography"));
        var regions = countries.findClass("Country").fields().stream()
                .filter(field -> field.name().equals("regions")).findFirst().orElseThrow();
        var binding = FieldSourceBindings.binding(regions, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        var installed = Datasources.standard();
        var registry = ModelSourceExecutionPlan.registryFor(countries, installed);

        var operation = binding.resolve(registry);
        assertEquals("Regions of a country", operation.displayName());
        assertSame(operation, ModelSourceExecutionPlan.resolve(countries, binding, installed));
        assertThrows(IllegalArgumentException.class,
                () -> ModelSourceExecutionPlan.resolve(geography, binding, installed));
        assertTrue(installed.operation(binding.recipe().providerId(), operation.id(), DatasourceOperation.class)
                .isEmpty());
    }

    @Test void theProjectSeesTheSharedDeclarationsButNeitherSavesNorHashesThem(@TempDir Path temp)
            throws Exception {
        var model = new GeneratedProjectModel();
        var store = new GeneratedProjectModelStore();
        assertTrue(model.findDatasourceClass("Wikidata").isSystem());
        String hashed = store.toJson(model);
        assertFalse(hashed.contains("\"datasourceClasses\""), hashed);
        var file = temp.resolve("example.model.json").toFile();
        store.save(model, file);
        assertFalse(java.nio.file.Files.readString(file.toPath()).contains("\"datasourceClasses\""));
        assertTrue(store.load(file).findDatasourceClass("Wikidata").isSystem());
    }

    @Test void geographyFieldPlansResolveTheSameMethodsAsTheConfigurationEditor() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var project = new GeneratedProjectModelStore().load(storage.modelFile("Geography"));
        var registry = Datasources.standard();
        var plan = ModelSourceExecutionPlan.compileStored(project, registry);
        for (String field : List.of("length", "headwaterLocation")) {
            var step = plan.steps(BindingScope.FIELD_VALUE).stream()
                    .filter(candidate -> candidate.target().className().equals("River"))
                    .filter(candidate -> candidate.target().fieldPath().equals(field))
                    .filter(candidate -> candidate.target().slot() == SourceBindingSlot.PRIMARY_FIELD_VALUE)
                    .findFirst().orElseThrow();
            var method = ModelSourceExecutionPlan.declaration(project, step.recipe());
            assertNotNull(method);
            assertEquals(field.equals("length") ? "Wikidata" : "Wikipedia", method.owner().name());
            assertSame(method.resolve(registry, DatasourceOperation.class), step.operation());
            assertEquals(field.equals("length") ? "P2043" : "Infobox river.source1_location",
                    step.recipe().parameter(FieldSourceBindings.PROPERTY));

            var incomplete = project.copy();
            var original = incomplete.findDatasourceClass(method.owner().name());
            incomplete.replaceDatasourceClass(original, new DatasourceClass(
                    original.name(), original.providerId(), List.of(), original.importedFrom(), List.of()));
            var error = assertThrows(IllegalArgumentException.class,
                    () -> ModelSourceExecutionPlan.resolve(incomplete, step.binding(), registry));
            assertTrue(error.getMessage().contains(method.reference()), error.getMessage());
            assertTrue(error.getMessage().contains("River." + field), error.getMessage());
            assertThrows(IllegalArgumentException.class,
                    () -> ModelSourceExecutionPlan.compileStored(incomplete, registry));
            assertTrue(GeneratedProjectModelValidator.validate(incomplete).format().contains(method.reference()));
        }
    }

    @Test void onePlanContainsPopulationIdentityNamesAndFieldValues() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel movie = new GeneratedClassModel("Movie");
        movie.membership(EntityBound.relation("P31", List.of("Q11424"), false));
        GeneratedFieldModel country = movie.addField(
                "country", FieldType.ENTITY, FieldCardinality.SINGLE);
        country.mapping().propertyPid("P495");
        model.rootClass(movie);

        var plan = ModelSourceExecutionPlan.compile(model, Datasources.standard());

        assertEquals(1, plan.steps(BindingScope.CLASS_POPULATION).size());
        assertEquals(2, plan.steps(BindingScope.CLASS_NAMES).size());
        assertEquals(1, plan.steps(BindingScope.CLASS_IDENTITY).size());
        assertEquals(1, plan.steps(BindingScope.FIELD_VALUE).size());
        assertNotNull(plan.step(domain.datasource.api.SourceBindingTarget.fieldValue(
                "Movie", "country", SourceBindingSlot.PRIMARY_FIELD_VALUE)));
    }

    @Test void compilingStoredBindingsDoesNotProjectLegacyConfiguration() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel movie = new GeneratedClassModel("Movie");
        movie.membership(EntityBound.relation("P31", List.of("Q11424"), false));
        model.rootClass(movie);

        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());

        assertTrue(plan.steps().isEmpty());
        assertTrue(movie.sourceBindings().isEmpty());
    }

    @Test void aConcreteDatasourceOutputMustMatchTheFieldTypeAndCardinality() {
        GeneratedProjectModel model = modelWithViews(FieldType.STRING,
                FieldCardinality.SINGLE, true);

        IllegalArgumentException wrongType = assertThrows(IllegalArgumentException.class,
                () -> ModelSourceExecutionPlan.compile(model, Datasources.standard()));
        assertTrue(wrongType.getMessage().contains("produces Number, but the field is String"),
                wrongType.getMessage());

        GeneratedProjectModel list = modelWithViews(FieldType.NUMBER,
                FieldCardinality.COLLECTION, true);
        IllegalArgumentException wrongCardinality = assertThrows(
                IllegalArgumentException.class,
                () -> ModelSourceExecutionPlan.compile(list, Datasources.standard()));
        assertTrue(wrongCardinality.getMessage().contains(
                "produces one value, but the field is a list"),
                wrongCardinality.getMessage());
    }

    /** The mismatch Generate refuses is named in the problem list first, as a warning so
     *  the model can still be saved while it is being corrected. */
    @Test void aDatasourceOutputTheFieldCannotHoldIsAValidationWarning() {
        GeneratedProjectModel model = modelWithViews(FieldType.STRING,
                FieldCardinality.SINGLE, true);

        GeneratedProjectModelValidator.ValidationResult validation =
                GeneratedProjectModelValidator.validate(model);

        assertTrue(validation.valid(), validation.format());
        assertTrue(validation.format().contains("produces Number, but the field is String"),
                validation.format());
        String matching = GeneratedProjectModelValidator.validate(modelWithViews(
                FieldType.NUMBER, FieldCardinality.SINGLE, true)).format();
        assertTrue(!matching.contains("cannot fill"), matching);
    }

    @Test void datasourceLoadMethodNeedsExactlyOneChosenOperation() {
        GeneratedProjectModel model = modelWithViews(
                FieldType.NUMBER, FieldCardinality.SINGLE, false);

        GeneratedProjectModelValidator.ValidationResult validation =
                GeneratedProjectModelValidator.validate(model);
        assertTrue(validation.format().contains("no operation is chosen"),
                validation.format());
        assertThrows(IllegalArgumentException.class,
                () -> ModelSourceExecutionPlan.compile(model, Datasources.standard()));
    }

    private static GeneratedProjectModel modelWithViews(FieldType type,
            FieldCardinality cardinality, boolean bind) {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel article = new GeneratedClassModel("Article");
        GeneratedFieldModel views = article.addField("views", type, cardinality);
        views.mapping().sourceType(FieldSourceType.DATASOURCE);
        model.rootClass(article);
        if (bind) {
            FieldSourceBindings.put(views, new SourceBinding(
                    SourceBindingTarget.fieldValue("Article", "views",
                            SourceBindingSlot.PRIMARY_FIELD_VALUE),
                    new SourceRecipe(PageviewsDatasourceProvider.ID,
                            PageviewsDatasourceProvider.ARTICLE_VIEWS,
                            java.util.Map.of(PageviewsDatasourceProvider.MONTHS, "12"))));
        }
        return model;
    }
}
