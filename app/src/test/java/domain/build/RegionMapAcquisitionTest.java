package domain.build;

import aux.BatikSvgRasterizer;
import dataset.DomainStorage;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.Datasources;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.regionmap.RegionMapCatalogue;
import domain.datasource.regionmap.RegionMapDatasourceProvider;
import domain.datasource.schema.FieldType;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.media.MediaValue;
import objectview.media.MediaValueData;
import objectview.utils.UrlOpener;
import org.junit.jupiter.api.Test;
import wikidata.MonolingualTextCodec;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RegionMapAcquisitionTest {
    @Test void theSelectedFieldUsesOneBackgroundAndHighlightsEachOfThe88Regions() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/constellations/constellations.model.json"));
        var owner = model.findClass("Constellation");
        var field = owner.fields().stream().filter(value -> value.name().equals("skyLocation"))
                .findFirst().orElseThrow();
        assertEquals(FieldType.IMAGE, field.type());
        assertEquals(FieldCardinality.SINGLE, field.cardinality());
        var selected = ModelSourceExecutionPlan.compile(model, Datasources.standard())
                .fieldValues(List.of(new SourceExecutionPlan.Field(owner.className(), field.name())));
        assertEquals(1, selected.steps().size());
        assertTrue(StandardExternalSourceFamilies.describe(selected).contains("Region maps"));

        var loader = new RegionMapCatalogue.Loader(DomainStorage.in(new File("../data/wikidata")));
        var catalogue = loader.load(RegionMapCatalogue.IAU_WHOLE_SKY);
        var services = SourceRuntimeServices.builder()
                .put(RegionMapDatasourceProvider.ID, RegionMapCatalogue.Loader.class, loader).build();
        assertEquals(88, catalogue.regions().size());
        var media = new MediaValueData("Original locator map", "https://example.test/locator.svg", true);
        var pool = new ArrayList<WikidataDynamicObject>();
        for (String code : catalogue.regions().keySet()) {
            var object = new WikidataDynamicObject("region-" + code, code);
            object.type(owner.className());
            object.put("abbreviation", MonolingualTextCodec.encode(code, "la"));
            object.put("locatorMap", media);
            object.captureFieldSource(field.name());
            pool.add(object);
        }
        var missing = new WikidataDynamicObject("missing", "Missing region code");
        missing.type(owner.className());
        missing.put(field.name(), media);
        pool.add(missing);
        var result = ExternalSourceAcquisition.apply(model, pool, selected, services, GenerationLog.NOOP,
                null, ExternalSourceAcquisition.FailurePolicy.STRICT);
        assertTrue(result.complete());
        assertEquals(88, result.values());
        assertNull(missing.get(field.name()));

        var special = Map.of("ORI", 1L, "AND", 2L, "SER", 2L, "UMI", 1L);
        for (var object : pool.subList(0, 88)) {
            var image = assertInstanceOf(MediaValue.class, object.get(field.name()));
            String code = object.getDisplayName();
            assertTrue(image.mediaSvg());
            assertSame(media, object.get("locatorMap"));
            var boundary = catalogue.regions().get(code);
            assertEquals(boundary.id(), object.capturedFieldSource().sourceId());
            assertEquals(boundary.sourceUrl(), object.capturedFieldSource().recordUrl());
            byte[] svg;
            try (var input = UrlOpener.open(image.mediaUrl())) {
                svg = input.readAllBytes();
            }
            String xml = new String(svg, StandardCharsets.UTF_8);
            assertTrue(xml.contains(catalogue.background()));
            assertTrue(xml.contains("d=\"" + boundary.fillPath() + "\" fill=\"#78bdf5\""));
            if (special.containsKey(code)) {
                assertEquals(special.get(code).longValue(), boundary.fillPath().chars().filter(c -> c == 'M').count());
                var rendered = ImageIO.read(new ByteArrayInputStream(new BatikSvgRasterizer().rasterizeOffline(svg)));
                assertEquals(400, rendered.getWidth());
                assertEquals(220, rendered.getHeight());
            }
        }
    }
}
