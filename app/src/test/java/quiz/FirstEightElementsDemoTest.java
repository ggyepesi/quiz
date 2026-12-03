package quiz;

import dataset.DomainStorage;
import domain.transform.app.DomainCatalog;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchActionResultNavigator;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.field.ViewableContractFieldSet;
import objectview.render.Card;
import objectview.viewconfig.ViewConfigEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.ui.ChoiceBoard;
import quiz.ui.RoundShell;
import wikidata.FakeWikidataSparqlClient;
import wikidata.WikidataBinding;
import wikidata.api.FakeWikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A fresh demo goes through the actual Build controls and the desktop quiz setup.
 * The recorded facts replace only the Wikidata transport in this test. */
class FirstEightElementsDemoTest {
    private static final String DEMO = "First Eight Elements";
    private static final FieldPath SYMBOL = FieldPath.of("symbol");
    private static final FieldPath DISPLAY = FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY);

    private record Element(String id, String label, String symbol, String number) {}

    private static final List<Element> ELEMENTS = List.of(
            new Element("Q556", "hydrogen", "H", "1"),
            new Element("Q560", "helium", "He", "2"),
            new Element("Q568", "lithium", "Li", "3"),
            new Element("Q569", "beryllium", "Be", "4"),
            new Element("Q618", "boron", "B", "5"),
            new Element("Q623", "carbon", "C", "6"),
            new Element("Q627", "nitrogen", "N", "7"),
            new Element("Q629", "oxygen", "O", "8"));

    @Test void buildsTheCheckedInModelAndPlaysAllEightRounds(@TempDir Path directory) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        Files.createDirectories(storage.directory(DEMO).toPath());
        Files.copy(Path.of("../demo/firsteightelements.model.json"), storage.modelFile(DEMO).toPath());
        assertTrue(DomainCatalog.configured(storage).isEmpty(), "only a built domain should be offered");

        var projects = DomainCatalog.runBacked(storage);
        assertEquals(List.of(DEMO), projects.stream().map(entry -> entry.name()).toList());
        var opened = projects.getFirst().opener().open();
        assertTrue(opened.instances().isEmpty());

        var buildFinished = new CountDownLatch(1);
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        var quizFrame = new AtomicReference<JFrame>();
        try (var sparql = sparqlFixture();
             var dbpedia = unexpectedDbpedia();
             var queries = new SwingQuerySession(WikidataAccess.of(sparql, apiFixture())
                     .with(Datasource.DBPEDIA, dbpedia).bind())) {
            SwingUtilities.invokeAndWait(() -> {
                var panel = new UnifiedWorkbenchPanel(opened, queries);
                workbench.set(panel);
                panel.onInstancesShown(result -> buildFinished.countDown());
                selectBuildAction(panel);
                button(panel, "Plan build").doClick(0);
                button(panel, "Execute").doClick(0);
            });
            if (!buildFinished.await(20, TimeUnit.SECONDS)) {
                var state = new AtomicReference<String>();
                SwingUtilities.invokeAndWait(() -> state.set(descendants(workbench.get())
                        .filter(JLabel.class::isInstance).map(JLabel.class::cast).map(JLabel::getText)
                        .filter(text -> text != null
                                && (text.contains("Stopped at") || text.contains("Status:")))
                        .distinct().collect(Collectors.joining("\n"))));
                throw new AssertionError("Build should save the demo and refresh the open project.\n" + state.get());
            }
            assertTrue(storage.snapshotFile(DEMO).isFile());
            var saved = DomainCatalog.configured(storage);
            assertEquals(List.of(DEMO), saved.stream().map(entry -> entry.name()).toList());
            var domain = saved.getFirst().opener().open();
            assertEquals(8, domain.memberRoots().size());
            var byId = domain.instancesOf("Element").stream()
                    .collect(Collectors.toMap(value -> value.getIdentifier(), value -> value));
            assertEquals(ELEMENTS.stream().map(Element::id).collect(Collectors.toSet()), byId.keySet());
            for (Element expected : ELEMENTS) {
                var actual = byId.get(expected.id());
                assertEquals(expected.label(), actual.getDisplayName());
                assertEquals(expected.symbol(), FieldSet.of(actual).read("symbol"));
                assertEquals(expected.number(), FieldSet.of(actual).read("atomicNumber").toString());
            }

            SwingUtilities.invokeAndWait(() -> {
                var setup = QuizFactory.domainSetupPanel(domain);
                assertEquals(new QuizFactory.QuizClass("Element", 8),
                        component(setup, JComboBox.class, box -> "quiz.inputClass".equals(box.getName()))
                                .getSelectedItem());
                component(setup, JRadioButton.class, choice -> "ABCD".equals(choice.getText())).doClick(0);
                var fields = descendants(setup).filter(ViewConfigEditor.class::isInstance)
                        .map(ViewConfigEditor.class::cast).toList();
                assertEquals(2, fields.size());
                selectOnly(fields.getFirst(), SYMBOL);
                selectOnly(fields.getLast(), DISPLAY);
                button(setup, "Create quiz").doClick(0);
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (quizFrame.get() == null && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> quizFrame.set(Arrays.stream(Window.getWindows())
                        .filter(JFrame.class::isInstance).map(JFrame.class::cast)
                        .filter(frame -> frame.isShowing() && "QuizListABCD".equals(frame.getTitle()))
                        .findFirst().orElse(null)));
                if (quizFrame.get() == null) Thread.sleep(25);
            }
            assertNotNull(quizFrame.get(), "Create quiz should open a playable round");
            SwingUtilities.invokeAndWait(() -> playAllRounds(quizFrame.get()));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (quizFrame.get() != null) quizFrame.get().dispose();
                if (workbench.get() != null) workbench.get().close();
            });
        }
    }

    private static FakeWikidataSparqlClient sparqlFixture() {
        var sparql = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String text) {
                assertTrue(text.contains("VALUES ?value"), "the root is bounded by the demo's explicit list");
                ELEMENTS.forEach(element -> assertTrue(text.contains("wd:" + element.id())));
                return super.query(text);
            }
        };
        for (Element element : ELEMENTS) {
            sparql.row(Map.of("value", element.id(), "valueLabel", element.label(),
                    "symbol_0", element.symbol(), "atomicNumber_1", element.number()));
        }
        return sparql;
    }

    private static FakeWikidataSparqlClient unexpectedDbpedia() {
        return new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String text) {
                throw new AssertionError("The demo has no DBpedia sources");
            }
        };
    }

    private static FakeWikidataApiClient apiFixture() {
        var api = new FakeWikidataApiClient();
        ELEMENTS.forEach(element -> api.entity(element.id(), element.label()));
        return api;
    }

    private static void selectBuildAction(UnifiedWorkbenchPanel panel) {
        var tabs = component(panel, javax.swing.JTabbedPane.class,
                candidate -> "unified.action-tabs".equals(candidate.getName()));
        tabs.setSelectedIndex(tabs.indexOfTab("Build"));
        var navigator = (WorkbenchActionResultNavigator) tabs.getSelectedComponent();
        var root = (DefaultMutableTreeNode) navigator.tree().getModel().getRoot();
        var build = Collections.list(root.depthFirstEnumeration()).stream()
                .map(DefaultMutableTreeNode.class::cast)
                .filter(node -> "Build project".equals(node.toString())).findFirst().orElseThrow();
        navigator.tree().setSelectionPath(new TreePath(build.getPath()));
    }

    private static void selectOnly(ViewConfigEditor editor, FieldPath desired) {
        editor.selectedFieldPaths().stream().filter(path -> !path.equals(desired))
                .forEach(editor::uncheckFieldPath);
        editor.checkFieldPath(desired);
        assertEquals(List.of(desired), editor.selectedFieldPaths());
    }

    private static void playAllRounds(JFrame frame) {
        var shell = component(frame, RoundShell.class, unused -> true);
        var expectedNames = ELEMENTS.stream().collect(Collectors.toMap(Element::symbol, Element::label));
        for (int round = 1; round <= ELEMENTS.size(); round++) {
            String progress = "Round " + round + " of " + ELEMENTS.size();
            component(shell, JLabel.class, label -> progress.equals(label.getText()));
            var prompt = component(shell, Card.class, card -> card.renderedInstance() != null
                    && FieldSet.of(card.renderedInstance()).read("symbol") != null);
            String symbol = FieldSet.of(prompt.renderedInstance()).read("symbol").toString();
            String expected = expectedNames.remove(symbol);
            assertNotNull(expected, "each symbol should be asked once");
            var choices = component(shell, ChoiceBoard.class, unused -> true).choices();
            assertEquals(4, choices.size());
            var advance = button(shell, round == ELEMENTS.size() ? "Finish" : "Next");

            var wrong = choices.stream().filter(choice -> !expected.equals(choice.item().getDisplayName()))
                    .findFirst().orElseThrow().card();
            wrong.dispatchEvent(new MouseEvent(wrong, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false));
            assertFalse(advance.isEnabled(), "a distractor must not unlock the next round");

            var correct = choices.stream().filter(choice -> expected.equals(choice.item().getDisplayName()))
                    .findFirst().orElseThrow().card();
            assertEquals(expected, correct.card().getTitle());
            correct.dispatchEvent(new MouseEvent(correct, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false));
            assertTrue(advance.isEnabled());
            advance.doClick(0);
        }
        assertTrue(expectedNames.isEmpty());
        component(shell, JLabel.class, label -> label.getText().contains("Quiz completed!"));
    }

    private static JButton button(Container parent, String text) {
        return component(parent, JButton.class, button -> text.equals(button.getText()));
    }

    private static <T extends Component> T component(Container parent, Class<T> type, Predicate<T> filter) {
        return descendants(parent).filter(type::isInstance).map(type::cast).filter(filter)
                .findFirst().orElseThrow(() -> new AssertionError("Missing " + type.getSimpleName()));
    }

    private static Stream<Component> descendants(Container parent) {
        return Arrays.stream(parent.getComponents()).flatMap(child -> child instanceof Container nested
                ? Stream.concat(Stream.of(child), descendants(nested)) : Stream.of(child));
    }
}
