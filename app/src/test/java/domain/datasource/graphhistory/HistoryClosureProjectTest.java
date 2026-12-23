package domain.datasource.graphhistory;

import domain.config.GeneratedProjectModelStore;
import domain.datasource.EntityRef;
import domain.datasource.graph.execution.QualifiedGraphClosure.Candidate;
import domain.datasource.graph.execution.QualifiedGraphClosure.Decision;
import domain.datasource.graph.execution.QualifiedGraphClosure.Pair;
import domain.datasource.graphhistory.ui.HistoryClosurePanel;
import objectview.view.SearchableView;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.*;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class HistoryClosureProjectTest {
    private static final Path DEMO = Path.of("..", "demo", "history-closure");
    private static final Pair ACHAEA = pair("Q332005", "Q42724549");
    private static final Pair TRANSYLVANIA = pair("Q655621", "Q7244362");
    private static final String ACHAEA_HEAD = "Q332005$05b4be6d-45c9-7962-773e-a62342fbbeb5";
    private static final String PRINCE_TYPE = "Q42724549$7321427f-4137-43ba-3a8a-c8544ea5a63d";
    private static HistoryClosureProject project;

    @BeforeAll static void load() throws Exception {
        project = HistoryClosureProject.load(DEMO.resolve("history-closure.model.json"), DEMO.resolve("evidence.json.gz"));
    }

    @Test void savedGraphReproducesTheSameClosureWithPrinceSelected() throws Exception {
        var result = project.run();
        assertEquals(Map.of(Decision.ELIGIBLE, 9L, Decision.REVIEW, 13L, Decision.DEFERRED, 32L, Decision.SET_ASIDE, 28L),
                result.candidates().values().stream().collect(Collectors.groupingBy(Candidate::decision, Collectors.counting())));
        assertEquals(98, result.rulers().size());
        String identities = result.rulers().stream().map(EntityRef::id).sorted().collect(Collectors.joining("\n"));
        assertEquals("f0b657f87583e4234dd23f8b62a50af93727ae724605af2f9f48c1055361f73c",
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identities.getBytes(StandardCharsets.UTF_8))));
        assertEquals(
                List.of(pair("Q12548", "Q181765"), pair("Q131964", "Q166877"), pair("Q153080", "Q125664067"),
                        pair("Q171150", "Q6412254"), pair("Q173065", "Q21096118"), pair("Q179293", "Q58005513"),
                        pair("Q217196", "Q58005590"), pair("Q28513", "Q166877"), pair("Q28513", "Q6412254")),
                result.expanded().stream().sorted(java.util.Comparator.comparing(value -> value.realm().id()
                        + "/" + value.office().id())).toList());
        Candidate achaea = result.candidates().get(ACHAEA);
        assertEquals(Decision.SET_ASIDE, achaea.decision());
        assertTrue(achaea.evidence().stream().anyMatch(edge -> edge.provenanceId().equals(ACHAEA_HEAD)));
        assertTrue(achaea.evidence().stream().anyMatch(edge -> edge.provenanceId().equals(PRINCE_TYPE)));
        assertFalse(result.expanded().contains(ACHAEA));
        assertEquals(Decision.DEFERRED, result.candidates().get(TRANSYLVANIA).decision());
        assertEquals("Head of a dynasty", result.candidates().get(new Pair(null, EntityRef.wikidata("Q116149375"))).reason());
        assertEquals("Heir to the throne", result.candidates().get(pair("Q3934", "Q835706")).reason());
    }

    @Test void removingTheConfiguredTypeOnlyChangesAchaea() {
        var configured = project.run();
        var unfiltered = project.run(List.of());
        assertEquals(configured.rulers(), unfiltered.rulers());
        assertEquals(configured.expanded(), unfiltered.expanded());
        assertEquals(Decision.REVIEW, unfiltered.candidates().get(ACHAEA).decision());
        assertEquals(List.of(ACHAEA), configured.candidates().entrySet().stream()
                .filter(row -> row.getValue().decision() != unfiltered.candidates().get(row.getKey()).decision())
                .map(Map.Entry::getKey).toList());
    }

    @Test void ordinaryModelSaveAndReloadPreserveTheScope(@TempDir Path temp) throws Exception {
        var store = new GeneratedProjectModelStore();
        var authored = store.load(project.modelFile().toFile());
        var copy = temp.resolve("copy.model.json");
        store.save(authored, copy.toFile());
        var reopened = HistoryClosureProject.load(copy, project.evidenceFile());
        assertEquals(project.graph(), reopened.graph());
        assertEquals(project.seedOffices(), reopened.seedOffices());
        assertEquals(project.run(), reopened.run());
    }

    @Test void desktopRunShowsTheConfiguredDecisionAndStatementLinks() throws Exception {
        var panel = new AtomicReference<HistoryClosurePanel>();
        var ready = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            panel.set(new HistoryClosurePanel(project));
            var tabs = children(panel.get(), JTabbedPane.class).getFirst();
            tabs.addChangeListener(event -> { if ("Results".equals(tabs.getTitleAt(tabs.getSelectedIndex()))) ready.countDown(); });
            children(panel.get(), JButton.class).stream().filter(button -> "Run closure".equals(button.getText()))
                    .findFirst().orElseThrow().doClick();
        });
        assertTrue(ready.await(10, TimeUnit.SECONDS), "The Java results did not render");
        SwingUtilities.invokeAndWait(() -> {
            var results = children(panel.get(), SearchableView.class).getFirst();
            var achaea = results.table().items().stream().filter(row -> row.getIdentifier().equals(ACHAEA.toString()))
                    .findFirst().orElseThrow();
            results.renderContext().select(achaea);
            assertTrue(children(panel.get(), JLabel.class).stream().anyMatch(label -> label.getText().contains("98 rulers")));
            var evidence = children(panel.get(), JEditorPane.class).stream()
                    .filter(pane -> pane.getText().contains(PRINCE_TYPE)).findFirst().orElseThrow();
            var links = ((HTMLDocument) evidence.getDocument()).getIterator(HTML.Tag.A);
            var anchors = new ArrayList<String>();
            while (links.isValid()) {
                anchors.add((String) links.getAttributes().getAttribute(HTML.Attribute.HREF));
                links.next();
            }
            assertTrue(anchors.stream().anyMatch(url -> url.endsWith(ACHAEA_HEAD)));
            assertTrue(anchors.stream().anyMatch(url -> url.endsWith(PRINCE_TYPE)));
        });
    }

    private static Pair pair(String realm, String office) {
        return new Pair(EntityRef.wikidata(realm), EntityRef.wikidata(office));
    }

    private static <T> List<T> children(Component root, Class<T> type) {
        var found = new ArrayList<T>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) found.addAll(children(child, type));
        }
        return found;
    }
}
