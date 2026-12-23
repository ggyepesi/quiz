package domain.datasource.regionmap;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import domain.config.GeneratedProjectModelValidator;
import domain.provenance.InstanceSources;
import domain.transform.app.DomainCatalog;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaticRegionMapDomainTest {
    @TempDir Path directory;

    @Test void theSavedBoundaryDomainCanBeBrowsedAndUsedWithoutABuildOrRegistry() throws Exception {
        String name = RegionMapCatalogue.IAU_WHOLE_SKY;
        var source = DomainStorage.in(new File("../data/wikidata"));
        var target = DomainStorage.in(directory.toFile());
        Files.createDirectories(target.directory(name).toPath());
        Files.copy(source.modelFile(name).toPath(), target.modelFile(name).toPath());
        Files.copy(source.snapshotFile(name).toPath(), target.snapshotFile(name).toPath());

        var model = new GeneratedProjectModelStore().load(target.modelFile(name));
        assertTrue(model.isStaticDatasource());
        assertFalse(model.supportsExecution());
        assertFalse(GeneratedProjectModelValidator.validateForAcquisition(model).valid());

        var entry = DomainCatalog.configured(target).stream().filter(domain -> name.equals(domain.name()))
                .findFirst().orElseThrow();
        var domain = entry.opener().open();
        var catalogue = new RegionMapCatalogue.Loader(target).load(name);
        assertEquals("ConstellationBoundary", catalogue.regionClass());
        assertEquals(88, domain.instancesOf(catalogue.regionClass()).size());
        assertEquals(1, domain.instancesOf("MapBackground").size());
        var orion = domain.instancesOf(catalogue.regionClass()).stream()
                .filter(object -> "ORI".equals(object.getIdentifier())).findFirst().orElseThrow();
        var fields = FieldSet.of(orion, domain.fieldSchema(catalogue.regionClass()));
        assertEquals("ORI", fields.read("abbreviation"));
        var boundary = catalogue.region("Ori");
        assertEquals(fields.read("fillPath"), boundary.fillPath());
        assertEquals(fields.read("boundaryPath"), boundary.boundaryPath());
        assertEquals("https://cdsarc.cds.unistra.fr/viz-bin/cat/VI/49", boundary.sourceUrl());
        assertTrue(fields.has(InstanceSources.FIELD));
        var sources = (List<?>) fields.read(InstanceSources.FIELD);
        assertEquals(1, sources.size());
        var sourceEntry = (InstanceSources.Entry) sources.getFirst();
        assertEquals("ORI", sourceEntry.id());
        assertEquals("IAU constellation boundaries (CDS VI/49)", sourceEntry.getDisplayName());
        assertFalse(target.registryFile().exists());
    }
}
