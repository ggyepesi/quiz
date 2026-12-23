package domain.build;

import domain.config.ConfigurationReferenceInventory;
import domain.config.FieldCardinality;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelValidator;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.schema.FieldType;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.media.MediaValue;
import objectview.utils.UrlOpener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Country outlines used to be SVG files bundled with the application and read by the
 * legacy States domain only. A configured class now reads its outline from Natural Earth
 * by the ISO code in another of its fields, and the drawing travels inside the value.
 */
class NaturalEarthOutlineAcquisitionTest {
    @TempDir Path cache;

    private static final String GEOJSON = """
            {"type":"FeatureCollection","features":[
             {"type":"Feature","properties":{"SUBUNIT":"Hungary","ISO_A2_EH":"HU","ISO_A2":"HU"},
              "geometry":{"type":"Polygon","coordinates":[[[16,46],[22,46],[22,48.5],[16,48.5],[16,46]]]}}]}
            """;

    @Test void anOutlineIsStoredInTheValueAndChosenByTheCodeField() throws Exception {
        var model = model();
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var hungary = country("Q28", "Hungary", "HU");
        var unknown = country("Q1", "Nowhere", "ZZ");
        var uncoded = country("Q2", "No code", null);
        var downloads = new ArrayList<String>();
        var data = new NaturalEarthData(cache) {
            @Override protected InputStream open() {
                downloads.add(NaturalEarthData.URL);
                return new java.io.ByteArrayInputStream(GEOJSON.getBytes(StandardCharsets.UTF_8));
            }
        };
        var messages = new StringBuilder();
        var log = new GenerationLog() {
            @Override public void message(String text) { messages.append(text); }
            @Override public void subquery(String title, String request, String response) { }
        };

        var result = NaturalEarthOutlineAcquisition.apply(model, List.of(hungary, unknown, uncoded), log, data, plan);

        assertEquals(1, result.values());
        var outline = (MediaValue) hungary.get("outline");
        assertTrue(outline.mediaSvg());
        assertTrue(outline.mediaUrl().startsWith("data:image/svg+xml;base64,"), outline.mediaUrl());
        try (var in = UrlOpener.open(outline.mediaUrl())) {
            String svg = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(svg.contains("<svg") && svg.contains("Natural Earth"), svg);
        }
        assertNull(unknown.get("outline"));
        assertNull(uncoded.get("outline"));
        assertTrue(messages.toString().contains("no outline for code(s) ZZ"), messages.toString());
        assertTrue(messages.toString().contains("downloading " + NaturalEarthData.URL), messages.toString());
        assertTrue(Files.isRegularFile(data.cacheFile()), "the release is cached for later runs");

        var again = country("Q28", "Hungary", "HU");
        NaturalEarthOutlineAcquisition.apply(model, List.of(again), GenerationLog.NOOP,
                new NaturalEarthData(cache), plan);
        assertEquals(List.of(NaturalEarthData.URL), downloads, "a cached release is not downloaded again");
        assertFalse(((MediaValue) again.get("outline")).mediaUrl().isBlank());
    }

    @Test void theIsoFieldIsARequiredModelDependency() {
        var model = model();
        var iso = model.rootClass().fields().getFirst();
        var uses = ConfigurationReferenceInventory.of(model).referencesToField(iso);
        assertEquals(1, uses.size());
        assertEquals("ISO code field", uses.getFirst().role());
        assertTrue(uses.getFirst().required());
        ModelSourceExecutionPlan.compileStored(model, Datasources.standard());

        // The editor can use this dependency to guard a rename. A stale saved recipe
        // must also fail the model and execution checks when it is loaded directly.
        iso.name("countryCode");
        var warnings = GeneratedProjectModelValidator.validate(model).problems();
        assertTrue(warnings.stream().anyMatch(problem ->
                problem.message().contains("ISO code field 'Country.isoCode' does not exist")),
                warnings.toString());
        var error = assertThrows(IllegalArgumentException.class,
                () -> ModelSourceExecutionPlan.compileStored(model, Datasources.standard()));
        assertTrue(error.getMessage().contains("Country.isoCode"));
    }

    @Test void refreshingClearsAnOutlineWhenTheCurrentCodeCannotChooseIt() throws Exception {
        var model = model();
        var plan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var data = new NaturalEarthData(cache) {
            @Override protected InputStream open() {
                return new java.io.ByteArrayInputStream(GEOJSON.getBytes(StandardCharsets.UTF_8));
            }
        };
        var instance = country("Q28", "Hungary", "HU");
        instance.captureFieldSource("outline");
        for (String code : Arrays.asList("ZZ", null)) {
            instance.put("isoCode", "HU");
            assertEquals(1, NaturalEarthOutlineAcquisition.apply(
                    model, List.of(instance), GenerationLog.NOOP, data, plan).values());
            assertEquals("Natural Earth", instance.capturedFieldSource().kind());
            if (code == null) instance.remove("isoCode");
            else instance.put("isoCode", code);
            instance.captureFieldSource("outline");
            assertEquals(0, NaturalEarthOutlineAcquisition.apply(
                    model, List.of(instance), GenerationLog.NOOP, data, plan).values());
            assertNull(instance.get("outline"));
            assertNull(instance.capturedFieldSource());
            assertTrue(instance.capturedFieldAnswered());
        }
    }

    @Test void theOperationNeedsTheCodeField() {
        var recipe = new SourceRecipe(NaturalEarthDatasourceProvider.ID,
                NaturalEarthDatasourceProvider.COUNTRY_OUTLINE, Map.of());
        var binding = new SourceBinding(SourceBindingTarget.fieldValue("Country", "outline",
                SourceBindingSlot.PRIMARY_FIELD_VALUE), recipe);
        var operation = new NaturalEarthDatasourceProvider().operations().getFirst();
        var problem = assertThrows(IllegalArgumentException.class, () -> operation.prepare(binding));
        assertEquals("Choose the field that holds the ISO country code.", problem.getMessage());
    }

    @Test void onlyATwoLetterCodeChoosesAnOutline() {
        assertEquals("hu", NaturalEarthDatasourceProvider.countryCode("HU"));
        assertEquals("hu", NaturalEarthDatasourceProvider.countryCode(List.of(" hu ")));
        assertNull(NaturalEarthDatasourceProvider.countryCode("HUN"));
        assertNull(NaturalEarthDatasourceProvider.countryCode(null));
    }

    private static GeneratedProjectModel model() {
        var model = new GeneratedProjectModel();
        model.name("Countries");
        var country = new GeneratedClassModel("Country");
        country.addField("isoCode", FieldType.STRING, FieldCardinality.SINGLE);
        var outline = country.addField("outline", FieldType.IMAGE, FieldCardinality.SINGLE);
        FieldSourceBindings.put(outline, new SourceBinding(
                SourceBindingTarget.fieldValue("Country", "outline", SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe(NaturalEarthDatasourceProvider.ID, NaturalEarthDatasourceProvider.COUNTRY_OUTLINE,
                        Map.of(NaturalEarthDatasourceProvider.CODE_FIELD, "isoCode"))));
        model.rootClass(country);
        return model;
    }

    private static WikidataDynamicObject country(String qid, String name, String code) {
        var object = new WikidataDynamicObject(qid, name);
        object.type("Country");
        if (code != null) object.put("isoCode", code);
        return object;
    }
}
