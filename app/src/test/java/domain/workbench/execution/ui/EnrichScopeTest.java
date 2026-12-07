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
import javax.swing.JComboBox;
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
        SwingUtilities.invokeAndWait(() -> {
            var workflows = new GenerationWorkflows(run -> { }, () -> { });
            var action = workflows.enrich(model, previous, GraphDiscoveryState.EMPTY);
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
            var available = find(list, JComboBox.class);
            var add = Arrays.stream(allComponents(list)).filter(JButton.class::isInstance).map(JButton.class::cast)
                    .filter(button -> "Add".equals(button.getText())).findFirst().orElseThrow();
            var wanted = new ArrayList<Object>();
            for (int i = 0; i < available.getItemCount(); i++) {
                var item = available.getItemAt(i);
                if (item instanceof SourceExecutionPlan.Field field
                        && (picker.describe(field).startsWith("Scientific synonym · English Name")
                        || picker.describe(field).startsWith("Scientific synonym · Hungarian Name"))) {
                    wanted.add(item);
                }
            }
            assertEquals(2, wanted.size());
            for (int i = 0; i < wanted.size(); i++) {
                available.setSelectedItem(wanted.get(i));
                add.doClick();
                assertEquals(i + 1, externalPhase(action).explanation().examples().size());
            }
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
}
