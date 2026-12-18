package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.config.CollectionChart;
import domain.config.FieldCardinality;
import domain.config.FieldRenderMode;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import objectview.field.FieldProperties;
import objectview.plan.ViewDefaults;
import objectview.render.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollectionChartPresentationTest {
    @Test void aSavedCollectionOnAnotherClassUsesItsConfiguredFieldsAndUnit(@TempDir Path temp)
            throws Exception {
        var project = new GeneratedProjectModel();
        project.name("Measurements");
        var report = project.getOrCreateClass("Report");
        project.rootClass(report);
        var weather = project.getOrCreateClass("WeatherReport");
        weather.baseClassName("Report");
        var reading = project.getOrCreateClass("Reading");
        reading.addField("station", FieldType.STRING, FieldCardinality.SINGLE);
        reading.addField("baseline", FieldType.NUMBER, FieldCardinality.SINGLE);
        reading.addField("observed", FieldType.NUMBER, FieldCardinality.SINGLE);
        var readings = report.addField("observations", FieldType.ENTITY, FieldCardinality.COLLECTION);
        readings.entityClassName("Reading");
        readings.renderMode(FieldRenderMode.INLINE);
        readings.collectionChart(new CollectionChart("station", "baseline", "observed", "°C"));
        var row = new WikidataDynamicObject("Q1", "Reading record");
        row.type("Reading");
        row.put("station", "Rooftop");
        row.put("baseline", -2);
        row.put("observed", 5);
        var owner = new WikidataDynamicObject("Q2", "Yesterday");
        owner.type("WeatherReport");
        owner.put("observations", List.of(row));

        var storage = DomainStorage.in(temp.toFile());
        var model = storage.modelFile(project.name());
        var snapshot = storage.snapshotFile(project.name());
        Files.createDirectories(model.toPath().getParent());
        new GeneratedProjectModelStore().save(project, model);
        new WikidataDynamicObjectJsonStore().save(List.of(owner), snapshot);
        var saved = DomainCatalog.openProject(snapshot, model, storage);
        var stationReport = saved.memberRoots().stream().filter(item -> item.getIdentifier().equals("Q2"))
                .findFirst().orElseThrow();

        SwingUtilities.invokeAndWait(() -> {
            var viewer = new QueryObjectResultPanel();
            ProjectInstancesPresentation.showSaved(viewer, project, saved, List.of());
            var renderContext = viewer.activeRenderContext();
            renderContext.setRootsStartFolded(false);
            var card = new Card(stationReport, ViewDefaults.newView(renderContext.shape(stationReport)),
                    renderContext, false);
            var field = (Container) Arrays.stream(card.getComponents())
                    .filter(component -> component instanceof JComponent value && "observations"
                            .equals(value.getClientProperty(FieldProperties.FIELD_NAME_PROPERTY)))
                    .findFirst().orElseThrow();
            var chart = Arrays.stream(field.getComponents()).filter(PairedCollectionChart.class::isInstance)
                    .map(PairedCollectionChart.class::cast).findFirst().orElse(null);
            assertNotNull(chart);
            var description = chart.getAccessibleContext().getAccessibleDescription();
            assertTrue(description.contains("Both axes run from -2 to 5 °C"), description);
            assertTrue(description.contains("Rooftop, left -2 °C, right 5 °C"), description);
        });
    }
}
