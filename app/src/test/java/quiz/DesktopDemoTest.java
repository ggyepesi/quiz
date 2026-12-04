package quiz;

import dataset.DomainStorage;
import domain.provenance.InstanceSources;
import domain.provenance.Source;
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
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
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
import java.util.Collection;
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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The demo data goes through the workbench and the desktop quiz controls. */
class DesktopDemoTest {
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

    @Test void aFreshWorkspaceBrowsesPeriodicTableAndPlaysAQuiz(@TempDir Path directory)
            throws Exception {
        var prepare = new ProcessBuilder("bash", "../scripts/demo.sh", "prepare")
                .redirectErrorStream(true);
        prepare.environment().put("QUIZ_DEMO_DIR", directory.toString());
        var setup = prepare.start();
        assertTrue(setup.waitFor(10, TimeUnit.SECONDS), "Preparing the local demo should finish quickly");
        assertEquals(0, setup.exitValue(), new String(setup.getInputStream().readAllBytes()));

        var storage = DomainStorage.in(directory.resolve("data/wikidata").toFile());
        var manifest = storage.constructManifest("Periodic Table");
        assertEquals(List.of("Element", "ElementFamily"),
                manifest.constructs.stream().map(construct -> construct.name).toList());
        assertTrue(storage.savedSnapshotSignature("Periodic Table").isBlank(),
                "the demo is an export without a live build signature");
        var project = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals("Periodic Table")).findFirst().orElseThrow().opener().open();
        var shown = new AtomicReference<UnifiedWorkbenchPanel.InstancesShown>();
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        var quizFrame = new AtomicReference<JFrame>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                var panel = new UnifiedWorkbenchPanel(project);
                workbench.set(panel);
                panel.onInstancesShown(shown::set);
                selectBuildAction(panel, "Load instances");
                var show = component(panel, JButton.class, button -> "load.instances.show".equals(button.getName()));
                assertTrue(show.isEnabled());
                show.doClick(0);

                assertEquals(new UnifiedWorkbenchPanel.InstancesShown(
                        "Saved instances (129) — periodictable.snapshot.json", true), shown.get());
            });
            SwingUtilities.invokeAndWait(() -> {
                var displayed = workbench.get().instancesView().displayedObjectsByType();
                assertEquals(118, displayed.get("Element").size());
                assertEquals(11, displayed.get("ElementFamily").size());
                var mercury = displayed.get("Element").stream()
                        .filter(value -> value.getIdentifier().equals("Q925")).findFirst().orElseThrow();
                var fields = FieldSet.of(mercury);
                assertEquals("Hg", fields.read("symbol"));
                assertEquals("80", fields.read("atomicNumber").toString());
                assertTrue(fields.read("partOf") instanceof Collection<?> families && !families.isEmpty());
                assertTrue(fields.read("nameOrigin") instanceof String origin && !origin.isBlank());
                for (var element : displayed.get("Element")) {
                    var values = FieldSet.of(element);
                    List<?> sources = assertInstanceOf(List.class, values.read(InstanceSources.FIELD));
                    var sourceKinds = sources.stream()
                            .map(Source.class::cast).map(Source::provenance).toList();
                    assertEquals(List.of("wikidata", "wikipedia"), sourceKinds, element.getDisplayName());
                    Object image = values.read("image");
                    assertTrue(image == null || image instanceof Collection<?> images && images.isEmpty(),
                            "the offline package has no remote images");
                }
                List<?> mercurySources = assertInstanceOf(List.class, fields.read(InstanceSources.FIELD));
                assertTrue(mercurySources.stream().map(Source.class::cast)
                        .anyMatch(source -> source.id().equals("enwiki:Mercury (element)")));
            });

            var saved = DomainCatalog.configured(storage);
            assertEquals(List.of("Periodic Table"), saved.stream().map(entry -> entry.name()).toList());
            var domain = saved.getFirst().opener().open();
            var elementNames = domain.instancesOf("Element").stream().collect(Collectors.toMap(
                    value -> FieldSet.of(value).read("symbol").toString(), value -> value.getDisplayName()));
            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(QuizFactory.domainSetupPanel(domain), 118));
            awaitQuizFrame(quizFrame);
            SwingUtilities.invokeAndWait(() -> playRound(quizFrame.get(), 1, 118, elementNames));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (quizFrame.get() != null) quizFrame.get().dispose();
                if (workbench.get() != null) workbench.get().close();
            });
        }
    }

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
                selectBuildAction(panel, "Build project");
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

            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(QuizFactory.domainSetupPanel(domain), 8));
            awaitQuizFrame(quizFrame);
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

    private static void createAbcdQuiz(JPanel setup, int size) {
        assertEquals(new QuizFactory.QuizClass("Element", size),
                component(setup, JComboBox.class, box -> "quiz.inputClass".equals(box.getName()))
                        .getSelectedItem());
        component(setup, JRadioButton.class, choice -> "ABCD".equals(choice.getText())).doClick(0);
        var fields = descendants(setup).filter(ViewConfigEditor.class::isInstance)
                .map(ViewConfigEditor.class::cast).toList();
        assertEquals(2, fields.size());
        selectOnly(fields.getFirst(), SYMBOL);
        selectOnly(fields.getLast(), DISPLAY);
        button(setup, "Create quiz").doClick(0);
    }

    private static void awaitQuizFrame(AtomicReference<JFrame> quizFrame) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (quizFrame.get() == null && System.nanoTime() < deadline) {
            SwingUtilities.invokeAndWait(() -> quizFrame.set(Arrays.stream(Window.getWindows())
                    .filter(JFrame.class::isInstance).map(JFrame.class::cast)
                    .filter(frame -> frame.isShowing() && "QuizListABCD".equals(frame.getTitle()))
                    .findFirst().orElse(null)));
            if (quizFrame.get() == null) Thread.sleep(25);
        }
        assertNotNull(quizFrame.get(), "Create quiz should open a playable round");
    }

    private static void selectBuildAction(UnifiedWorkbenchPanel panel, String caption) {
        var tabs = component(panel, JTabbedPane.class,
                candidate -> "unified.action-tabs".equals(candidate.getName()));
        tabs.setSelectedIndex(tabs.indexOfTab("Build"));
        var navigator = (WorkbenchActionResultNavigator) tabs.getSelectedComponent();
        var root = (DefaultMutableTreeNode) navigator.tree().getModel().getRoot();
        var build = Collections.list(root.depthFirstEnumeration()).stream()
                .map(DefaultMutableTreeNode.class::cast)
                .filter(node -> caption.equals(node.toString())).findFirst().orElseThrow();
        navigator.tree().setSelectionPath(new TreePath(build.getPath()));
    }

    private static void selectOnly(ViewConfigEditor editor, FieldPath desired) {
        editor.selectedFieldPaths().stream().filter(path -> !path.equals(desired))
                .forEach(editor::uncheckFieldPath);
        editor.checkFieldPath(desired);
        assertEquals(List.of(desired), editor.selectedFieldPaths());
    }

    private static void playAllRounds(JFrame frame) {
        var expectedNames = ELEMENTS.stream().collect(Collectors.toMap(Element::symbol, Element::label));
        for (int round = 1; round <= ELEMENTS.size(); round++) {
            playRound(frame, round, ELEMENTS.size(), expectedNames);
        }
        assertTrue(expectedNames.isEmpty());
        component(frame, JLabel.class, label -> label.getText().contains("Quiz completed!"));
    }

    private static void playRound(JFrame frame, int round, int total, Map<String, String> expectedNames) {
        var shell = component(frame, RoundShell.class, unused -> true);
        String progress = "Round " + round + " of " + total;
        component(shell, JLabel.class, label -> progress.equals(label.getText()));
        var prompt = component(shell, Card.class, card -> card.renderedInstance() != null
                && FieldSet.of(card.renderedInstance()).read("symbol") != null);
        String symbol = FieldSet.of(prompt.renderedInstance()).read("symbol").toString();
        String expected = expectedNames.remove(symbol);
        assertNotNull(expected, "each symbol should be asked once");
        var choices = component(shell, ChoiceBoard.class, unused -> true).choices();
        assertEquals(4, choices.size());
        var advance = button(shell, round == total ? "Finish" : "Next");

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
