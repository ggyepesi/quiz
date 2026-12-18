package domain.workbench.execution.ui;

import org.junit.jupiter.api.Test;
import wikidata.explore.query.result.ObjectQueryResult;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QueryObjectResultPanelIdentityTest {
    @Test void multiTypeViewKeepsDatasourceIdentityOutOfTheTitle() throws Exception {
        var project = new domain.config.GeneratedProjectModel();
        project.rootClass().className("Person");
        project.addClass(new domain.config.GeneratedClassModel("Work"));
        var personSource = entity("Q1", "One", "Person");
        var workSource = entity("Q2", "Two", "Work");
        workSource.wikidataStatementSources(List.of(new domain.provenance.WikidataStatementSource(
                "Q2$a", "Q2", "P166", "Q3", "Three")));
        try (var runtime = new domain.compile.codegen.GeneratedViewableRuntimeBuilder()
                .build(project)) {
            List<objectview.Viewable> instances =
                    new domain.compile.codegen.GeneratedViewableMapper(runtime)
                            .mapRoots(List.of(personSource, workSource));
            objectview.Viewable person = instances.getFirst();
            QueryObjectResultPanel panel = new QueryObjectResultPanel();
            ObjectQueryResult result = new ObjectQueryResult(instances, null, null);

            panel.accept(result);
            SwingUtilities.invokeAndWait(() -> { });

            assertNotNull(panel.activeRenderContext());
            assertNull(panel.activeRenderContext().cardDecoration(person));
            assertEquals(List.of("Person", "Work"),
                    new java.util.ArrayList<>(result.byType().keySet()),
                    "provenance is inspectable without becoming a result type");
            assertEquals(List.of("Person", "Work"),
                    new java.util.ArrayList<>(panel.displayedObjectsByType().keySet()),
                    "actions beside the instances view see its displayed class sections");
            assertSame(person, panel.displayedObjectsByType().get("Person").getFirst());
            Object value = domain.provenance.InstanceSources.backing(person)
                    .read("wikidataSource");
            assertEquals("Q1", ((domain.provenance.WikidataSource)
                    assertInstanceOf(List.class, value).getFirst()).qid());

            List<objectview.view.SearchableView> sections = new ArrayList<>();
            collect(panel, objectview.view.SearchableView.class, sections);
            assertEquals(2, sections.size());
            assertTrue(sections.stream().allMatch(view ->
                            view.search().getViewConfig().hasField(domain.provenance.InstanceSources.FIELD)),
                    "the multi-type instances view configures Sources for every generated class");
            assertTrue(sections.stream().noneMatch(view ->
                    view.search().getViewConfig().hasField("wikidataSource")));
        }
    }

    private static domain.runtime.WikidataDynamicObject entity(
            String qid, String label, String type) {
        var entity = new domain.runtime.WikidataDynamicObject(qid, label);
        entity.type(type);
        return entity;
    }

    private static <T extends Component> void collect(
            Container root, Class<T> type, List<T> result) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child)) result.add(type.cast(child));
            if (child instanceof Container nested) collect(nested, type, result);
        }
    }
}
