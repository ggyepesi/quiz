package domain.workbench.execution.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.GenerateDomainPipeline;
import domain.build.GenerationPipeline;
import domain.build.GenerationRun;
import domain.build.PipelineRequest;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.build.RunSteps;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.graph.GraphDiscoveryState;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import process.ProcessWorkflowPipeline;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.WikidataApiClient;
import work.CancellationToken;

import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JButton;
import javax.swing.JList;
import domain.workbench.ui.OrderedChoiceList;
import java.awt.Component;
import java.awt.Container;
import javax.swing.SwingUtilities;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnrichScopeTest {
    @TempDir File directory;

    private static GenerationWorkflows.ResultSave resultSave(DomainStorage storage, String name) {
        return new GenerationWorkflows.ResultSave(domain.persistence.ProjectSaveGuard.newProject(storage, name),
                GraphDiscoveryState.EMPTY, List.of(), List.of(), () -> { }, (run, result) -> { });
    }

    @Test void addingPopulationShowsARemovableFieldInTheEnrichPlan() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        var hungary = new WikidataDynamicObject("Q28", "Hungary");
        hungary.type("Country");
        var previous = new GenerationRun(model, 1, null, List.of(hungary), null, List.of());
        var population = new SourceExecutionPlan.Field("Country", "population");

        SwingUtilities.invokeAndWait(() -> {
            var action = new GenerationWorkflows(run -> { }, () -> { })
                    .enrich(model, previous, resultSave(storage, model.name()));
            var scope = (EnrichScopePanel) action.plan().tabs().getFirst().content().get();
            scope.setSize(520, 300);
            var editor = find(scope, OrderedChoiceList.class);
            assertFalse(editor.isVisible());

            var selectedFields = Arrays.stream(allComponents(scope))
                    .filter(JRadioButton.class::isInstance).map(JRadioButton.class::cast)
                    .filter(button -> "Selected fields".equals(button.getText()))
                    .findFirst().orElseThrow();
            selectedFields.doClick();
            assertTrue(editor.isVisible());
            assertFalse(action.plan().executable());

            var available = availableFields(editor);
            var initialOrder = java.util.stream.IntStream.range(0, available.getModel().getSize())
                    .mapToObj(available.getModel()::getElementAt).toList();
            layout(scope);
            assertEquals(available.getModel().getElementAt(0), available.getSelectedValue());
            assertTrue(available.getLastVisibleIndex() >= 5, "Show at least six choices before scrolling");
            assertTrue(button(editor, "Add").isEnabled());
            available.setSelectedValue(population, true);
            button(editor, "Add").doClick();
            layout(scope);

            var fields = Arrays.stream(allComponents(editor))
                    .filter(JList.class::isInstance).map(JList.class::cast)
                    .filter(list -> list != available).findFirst().orElseThrow();
            assertEquals(population, fields.getModel().getElementAt(0));
            assertEquals(0, fields.getFirstVisibleIndex(), "The added field must be visible");
            assertTrue(fields.getVisibleRect().width > 100, "The added field must have room for its name");
            assertTrue(available.getVisibleRect().height > fields.getVisibleRect().height,
                    "Give the available fields more room than the added fields");
            assertEquals(available.getModel().getElementAt(0), available.getSelectedValue());
            assertTrue(action.plan().executable());

            fields.setSelectedIndex(0);
            button(editor, "Remove").doClick();
            assertEquals(0, fields.getModel().getSize());
            assertFalse(action.plan().executable());
            assertEquals(initialOrder, java.util.stream.IntStream.range(0, available.getModel().getSize())
                    .mapToObj(available.getModel()::getElementAt).toList(),
                    "Removing a field returns it to its original place in the available list");
        });
    }

    @Test void choosingBothTreesSynonymNamesRunsAndSavesOnlyThoseFields() throws Exception {
        var source = DomainStorage.in(new File("../data/wikidata"));
        var storage = DomainStorage.in(directory);
        var model = new GeneratedProjectModelStore().load(source.modelFile("Trees"));
        var tree = new WikidataDynamicObject("Q782275", "Araucaria bidwillii");
        tree.type("Tree");
        tree.put("scientificName", "Araucaria bidwillii");
        tree.enwikiTitle("Araucaria bidwillii");
        tree.put("description", "Saved description");
        var synonym = new WikidataDynamicObject("Q312160", "Sansevieria");
        synonym.type("TaxonSynonym");
        synonym.put("scientificName", "Sansevieria");
        tree.put("synonyms", List.of(synonym));
        var previous = new GenerationRun(model, 1, null, List.of(tree, synonym), null, List.of());
        var compiled = CompiledPipelineRun.compile(PipelineRequest.enrich(model,
                previous.checkpoint(GraphDiscoveryState.EMPTY)));
        assertFalse(compiled.blocked(), compiled.explain());
        var chosen = new AtomicReference<SourceExecutionPlan>();
        var save = resultSave(DomainStorage.in(directory), model.name());
        SwingUtilities.invokeAndWait(() -> {
            var workflows = new GenerationWorkflows(run -> { }, () -> { });
            var action = workflows.enrich(model, previous, save);
            var picker = (EnrichScopePanel) action.plan().tabs().getFirst().content().get();
            assertNull(picker.selection());
            assertTrue(action.plan().executable());
            assertEquals("Whole domain", action.process().plan().parameters().get("Scope"));
            var wholeExplanation = externalPhase(action).explanation();
            assertTrue(wholeExplanation.examples().stream().anyMatch(example -> example.title().contains("Tree.description")),
                    "The whole-domain plan includes Wikipedia descriptions");
            var radios = (JPanel) picker.getComponent(0);
            var selectedFields = Arrays.stream(radios.getComponents()).filter(JRadioButton.class::isInstance)
                    .map(JRadioButton.class::cast).filter(button -> "Selected fields".equals(button.getText()))
                    .findFirst().orElseThrow();
            selectedFields.doClick();
            assertFalse(action.plan().executable());
            assertTrue(externalPhase(action).explanation().examples().isEmpty());
            var list = (OrderedChoiceList<?>) picker.getComponent(1);
            var available = availableFields(list);
            var add = Arrays.stream(allComponents(list)).filter(JButton.class::isInstance).map(JButton.class::cast)
                    .filter(button -> "Add".equals(button.getText())).findFirst().orElseThrow();
            var wanted = new ArrayList<Integer>();
            for (int i = 0; i < available.getModel().getSize(); i++) {
                var item = available.getModel().getElementAt(i);
                if (item instanceof SourceExecutionPlan.Field field
                        && (picker.describe(field).startsWith("Scientific synonym · englishName")
                        || picker.describe(field).startsWith("Scientific synonym · hungarianName"))) {
                    wanted.add(i);
                }
            }
            assertEquals(2, wanted.size());
            available.setSelectedIndices(wanted.stream().mapToInt(Integer::intValue).toArray());
            assertEquals(2, available.getSelectedValuesList().size());
            assertFalse(action.plan().executable(), "Highlighting fields does not add them");
            add.doClick();
            assertEquals(2, externalPhase(action).explanation().examples().size());
            assertTrue(action.plan().executable());
            assertEquals(Set.of("TaxonSynonym.englishName", "TaxonSynonym.hungarianName"),
                    Set.of(action.process().plan().parameters().get("Scope").split(", ")));
            var selectedExplanation = externalPhase(action).explanation();
            assertEquals(Set.of("TaxonSynonym.englishName", "TaxonSynonym.hungarianName"),
                    selectedExplanation.examples().stream()
                            .map(example -> example.title().split(" ", 2)[0])
                            .collect(Collectors.toSet()));
            chosen.set(picker.selection());
            var wholeDomain = (JRadioButton) radios.getComponent(0);
            wholeDomain.doClick();
            assertEquals(wholeExplanation, externalPhase(action).explanation());
            selectedFields.doClick();
            assertEquals(selectedExplanation, externalPhase(action).explanation());
        });
        assertEquals(Set.of("englishName", "hungarianName"), chosen.get().steps().stream()
                .map(step -> step.target().fieldPath()).collect(Collectors.toSet()));

        var requests = new ArrayList<List<String>>();
        var api = new WikidataApiClient("Scoped Enrich regression test") {
            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims)
                    throws Exception {
                assertFalse(withClaims, "The selected sources only read labels");
                requests.add(qids);
                return new ObjectMapper().readTree("""
                        {"entities":{"Q312160":{"id":"Q312160","labels":{
                          "en":{"value":"Sansevieria"},"hu":{"value":"fácánlevél"}}}}}
                        """);
            }
        };
        try (var sparql = new WikidataSparqlClient("test", 1) {
            @Override public List<WikidataBinding> query(String query) {
                throw new AssertionError("Unexpected SPARQL request: " + query);
            }
        }) {
            var result = new GenerationPipeline().enrich(previous, compiled, api,
                    GenerationLog.NOOP, new CancellationToken(), RunSteps.SILENT,
                    chosen.get(), sparql, sparql, true);
            try {
                assertEquals(List.of(List.of("Q312160")), requests);
                assertTrue(result.quality().complete(), result.quality().toString());
                assertNull(synonym.get("hungarianName"));
                ProjectSave.plan(new ProjectSave.Input(model,
                        new ProjectSave.Run(result.dynamicObjects(), result.loadedDeclarations(), null, model),
                        null, List.of()), storage).write();
                var saved = ProjectLoad.read(storage.snapshotFile("Trees")).memberRoots();
                var savedTree = saved.stream().filter(value -> "Q782275".equals(value.qid())).findFirst().orElseThrow();
                var savedSynonym = saved.stream().filter(value -> "Q312160".equals(value.qid())).findFirst().orElseThrow();
                assertEquals("Saved description", savedTree.get("description"));
                assertNull(savedTree.get("englishName"));
                assertEquals("Sansevieria", savedSynonym.get("englishName"));
                assertEquals("fácánlevél", savedSynonym.get("hungarianName"));
            } finally {
                result.runtime().close();
            }
        }
    }

    @Test void selectingStatementMapsListsTheirSourcesAndBacklinksBeforeExecution() throws Exception {
        var storage = DomainStorage.in(new File("../data/wikidata"));
        var model = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        var country = new WikidataDynamicObject("Q28", "Hungary");
        country.type("Country");
        var previous = new GenerationRun(model, 1, null, List.of(country), null, List.of());
        SwingUtilities.invokeAndWait(() -> {
            var action = new GenerationWorkflows(run -> { }, () -> { })
                    .enrich(model, previous, resultSave(storage, model.name()));
            var picker = (EnrichScopePanel) action.plan().tabs().getFirst().content().get();
            assertTrue(picker.relationshipPlan().isEmpty(), "Whole domain retains ordinary Enrich behavior");
            Arrays.stream(allComponents(picker)).filter(JRadioButton.class::isInstance)
                    .map(JRadioButton.class::cast).filter(button -> "Selected fields".equals(button.getText()))
                    .findFirst().orElseThrow().doClick();
            var available = availableFields(picker);
            var wanted = new ArrayList<Integer>();
            var names = new ArrayList<String>();
            for (int i = 0; i < available.getModel().getSize(); i++) {
                var field = (SourceExecutionPlan.Field) available.getModel().getElementAt(i);
                names.add(model.findClass(field.className()).displayClassName() + "\u0000" + field.path());
                if ("Country".equals(field.className())
                        && Set.of("currencies", "languages").contains(field.path())) wanted.add(i);
            }
            assertEquals(names.stream().sorted().toList(), names,
                    "All available fields share one class and field ordering, including statement maps");
            assertEquals(2, wanted.size());
            available.setSelectedIndices(wanted.stream().mapToInt(Integer::intValue).toArray());
            button(picker, "Add").doClick();
            assertTrue(action.plan().executable());
            var construct = action.pipeline().snapshot().stream().map(ProcessWorkflowPipeline.PhaseState::phase)
                    .filter(phase -> GenerateDomainPipeline.CONSTRUCT.equals(phase.id())).findFirst().orElseThrow();
            var plan = construct.explanation();
            assertEquals(2, plan.examples().size());
            var descriptions = plan.examples().toString();
            assertTrue(descriptions.contains("All loaded Country instances"), descriptions);
            assertTrue(descriptions.contains("Wikidata statements P38"), descriptions);
            assertTrue(descriptions.contains("Wikidata instance of (P31)"), descriptions);
            assertTrue(descriptions.contains("Exclude values with Wikidata type Q28783456"), descriptions);
            assertTrue(descriptions.contains("Rendered.Currency"), descriptions);
            assertTrue(descriptions.contains("Wikidata statements P37, P2936"), descriptions);
            assertTrue(descriptions.contains("Currency.currencyOfCountries"), descriptions);
            assertTrue(descriptions.contains("Languages.Language.languageOfCountries"), descriptions);
        });
    }

    private static ProcessWorkflowPipeline.Phase externalPhase(GenerationWorkflows.Action action) {
        return action.pipeline().snapshot().stream().map(ProcessWorkflowPipeline.PhaseState::phase)
                .filter(phase -> GenerateDomainPipeline.EXTERNAL_EVIDENCE.equals(phase.id()))
                .findFirst().orElseThrow();
    }

    private static Component[] allComponents(Container root) {
        var out = new ArrayList<Component>();
        for (var child : root.getComponents()) {
            out.add(child);
            if (child instanceof Container container) out.addAll(List.of(allComponents(container)));
        }
        return out.toArray(Component[]::new);
    }

    private static <T> T find(Container root, Class<T> type) {
        return Arrays.stream(allComponents(root)).filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private static JButton button(Container root, String text) {
        return Arrays.stream(allComponents(root)).filter(JButton.class::isInstance).map(JButton.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }

    private static JList<?> availableFields(Container editor) {
        return Arrays.stream(allComponents(editor)).filter(JList.class::isInstance)
                .map(JList.class::cast).filter(list -> "available.choices".equals(list.getName()))
                .findFirst().orElseThrow();
    }

    private static void layout(Container container) {
        container.doLayout();
        for (var child : container.getComponents()) {
            if (child instanceof Container nested) layout(nested);
        }
    }
}
