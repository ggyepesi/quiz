package domain.datasource.discovery.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.config.GeneratedProjectModel;
import domain.config.PageMap;
import domain.datasource.discovery.FindGaps;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.text.LinkedListGroupDiscovery;
import domain.datasource.text.PageLinkMap;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Settings;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion;
import domain.datasource.wikipedia.discovery.WikipediaMembershipSuggestion.Suggestion;
import domain.transform.DynamicViewable;
import domain.transform.app.DomainCatalog;
import domain.transform.app.DomainSaver;
import domain.transform.discovery.WikidataStatementDiscoveryQuery;
import domain.transform.ui.TransformController;
import domain.transform.ui.ProjectBacking;
import domain.workbench.execution.ui.SwingQuerySession;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.render.GroupTreeView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.WikidataDynamicObject;
import wikidata.WikidataSparqlClient;
import wikidata.query.core.WikidataAccess;
import wikidata.ui.WikidataLabels;
import work.LogNode;
import work.LogStatus;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Wikipedia and Commons discovery were separate applications, each selecting its own
 * instances: moving between sources meant choosing the same instances again. One
 * workbench now holds the selection and every source action reads it, counting the selected
 * instances it cannot read rather than refusing them for everyone.
 */
class DiscoveryWorkbenchTest {

    @Test void standaloneDiscoveryInstallsLabelLookupButConstructingAPanelDoesNot()
            throws Exception {
        Field resolver = WikidataLabels.class.getDeclaredField("resolver");
        resolver.setAccessible(true);
        var before = new AtomicReference<WikidataLabels.Resolver>();
        SwingUtilities.invokeAndWait(() -> {
            try {
                before.set((WikidataLabels.Resolver) resolver.get(null));
                WikidataLabels.resolveWith(null);
                DomainModel model = domain(deity("Q170471", "Maat", "Maat"));
                try (var panel = workbench(model, null)) {
                    assertNull(resolver.get(null), "constructing a panel must not change the resolver");
                }
                try (var windowContent = DiscoveryWorkbench.forStandaloneWindow(model, null)) {
                    assertNotNull(resolver.get(null), "standalone Discovery needs its own resolver");
                }
            } catch (IllegalAccessException failure) {
                throw new AssertionError(failure);
            } finally {
                WikidataLabels.resolveWith(before.get());
            }
        });
    }

    @Test void statementsShareTheHostLogAndCancelTheirInFlightSparqlRequest()
            throws Exception {
        try (var server = new HeldSparqlRequest();
                var client = new WikidataSparqlClient("QuizTest", 1, server.endpoint());
                var host = new SwingQuerySession(WikidataAccess.of(client, null).bind())) {
            var workbench = mountStatements(host);
            try {
                var panel = workbench.wikidata();
                var companion = field(panel, "queries", SwingQuerySession.class);
                assertSame(host.logs(), companion.logs());
                assertNotSame(host.runner(), companion.runner());
                SwingUtilities.invokeAndWait(() -> {
                    JButton fetch = field(panel, "fetch", JButton.class);
                    assertTrue(fetch.isEnabled());
                    fetch.doClick(0);
                });
                server.accept();
                LogNode running = awaitLog(host, batch ->
                        batch.status() == LogStatus.RUNNING && batch.request().contains("Q170471"));
                assertTrue(client.isQueryRunning());
                assertFalse(host.runner().isRunning(), "the statements panel owns this run");
                SwingUtilities.invokeAndWait(() -> {
                    assertTrue(field(panel, "cancel", JButton.class).isEnabled());
                    // This is the button's callback after confirmation; do not open
                    // the modal confirmation in the headless test.
                    companion.runner().cancel();
                });
                server.assertDisconnected();
                LogNode cancelled = awaitLog(host, batch -> batch.status() == LogStatus.CANCELLED);
                assertSame(running, cancelled, "cancel finishes the batch already in Query logs");
                assertFalse(client.isQueryRunning());
            } finally {
                SwingUtilities.invokeAndWait(workbench::close);
            }
        }
    }

    @Test void closingAnIdleStatementsCompanionLeavesTheHostSparqlRequestAlone()
            throws Exception {
        try (var server = new HeldSparqlRequest();
                var client = new WikidataSparqlClient("QuizTest", 1, server.endpoint());
                var host = new SwingQuerySession(WikidataAccess.of(client, null).bind())) {
            var workbench = mountStatements(host);
            var completed = new CountDownLatch(1);
            var failure = new AtomicReference<Exception>();
            SwingUtilities.invokeAndWait(() -> host.runner().runOnCompletion(
                    new WikidataStatementDiscoveryQuery(List.of("Q170471")),
                    ignored -> completed.countDown(), error -> {
                        failure.set(error);
                        completed.countDown();
                    }, completed::countDown));
            try {
                server.accept();
                awaitLog(host, batch -> batch.status() == LogStatus.RUNNING);
                SwingUtilities.invokeAndWait(workbench::close);
                assertTrue(client.isQueryRunning(), "closing an idle companion must not cancel HTTP");
                server.respond();
                assertTrue(completed.await(5, TimeUnit.SECONDS));
                assertNull(failure.get());
                awaitLog(host, batch -> batch.status() == LogStatus.OK);
            } finally {
                SwingUtilities.invokeAndWait(workbench::close);
            }
        }
    }

    private static DiscoveryWorkbench mountStatements(SwingQuerySession host) throws Exception {
        var mounted = new AtomicReference<DiscoveryWorkbench>();
        SwingUtilities.invokeAndWait(() -> {
            var maat = deity("Q170471", "Maat", "Maat");
            var controller = new TransformController(domain(maat), new DomainSaver());
            var workbench = new DiscoveryWorkbench(controller,
                    new domain.workbench.ui.WorkbenchActionResultNavigator(), host);
            assertTrue(workbench.selection().populate("EgyptianDeity"));
            assertEquals(0, workbench.selection().seed(List.of(maat), "Test selection"));
            mounted.set(workbench);
        });
        return mounted.get();
    }

    private static LogNode awaitLog(SwingQuerySession host, Predicate<LogNode> batchCondition)
            throws Exception {
        var batch = new AtomicReference<LogNode>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            SwingUtilities.invokeAndWait(() -> {
                for (Object value : field(host.logs(), "workflows", List.class)) {
                    LogNode run = (LogNode) value;
                    if (!run.title().equals("Fetch every Wikidata statement and qualifier")) continue;
                    for (LogNode step : run.steps()) {
                        if (!step.title().equals("Fetch statements and qualifiers in QID batches")) continue;
                        for (LogNode child : step.steps()) {
                            if (batchCondition.test(child)) batch.set(child);
                        }
                    }
                }
            });
            if (batch.get() != null) return batch.get();
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        return fail("The host's Query logs never showed the expected statement batch outcome");
    }

    /** A loopback HTTP peer that sends nothing until the test releases the request.
     * Checking EOF proves the transport stopped, not just the Swing worker. */
    private static final class HeldSparqlRequest implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(
                0, 1, InetAddress.getByName("127.0.0.1"));
        private Socket socket;
        private BufferedReader input;

        HeldSparqlRequest() throws Exception {
            server.setSoTimeout(5000);
        }
        String endpoint() { return "http://127.0.0.1:" + server.getLocalPort() + "/sparql"; }
        void accept() throws Exception {
            socket = server.accept();
            socket.setSoTimeout(5000);
            input = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII));
            String request = input.readLine();
            assertNotNull(request);
            assertTrue(request.startsWith("GET /sparql?") && request.contains("Q170471"), request);
            String line;
            while ((line = input.readLine()) != null && !line.isEmpty()) { }
            assertNotNull(line, "request headers must finish");
        }
        void assertDisconnected() throws Exception {
            assertEquals(-1, input.read(), "the client must close without a server response");
        }
        void respond() throws Exception {
            var body = "{\"head\":{\"vars\":[]},\"results\":{\"bindings\":[]}}";
            var response = "HTTP/1.1 200 OK\r\nContent-Type: application/sparql-results+json\r\n"
                    + "Content-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body;
            socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
        }
        @Override public void close() throws Exception {
            try {
                if (socket != null) socket.close();
            } finally {
                server.close();
            }
        }
    }

    @Test void aSelectionMadeOnceIsWhatEverySourceReads() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            WikidataDynamicObject maat = deity("Q170471", "Maat", "Maat");
            WikidataDynamicObject withoutArticle = deity("Q2831", "Ra", "");
            DiscoveryWorkbench workbench = workbench(domain(maat,
                    withoutArticle), new DiscoveryWorkbench.InitialSelection(
                    "EgyptianDeity", List.of(maat, withoutArticle), "a test"));
            try {
                assertEquals(2, workbench.selection().size());
                assertEquals("Fetch 1 article from 2 selected instances",
                        field(workbench.wikipedia(), "fetch", JButton.class).getText(),
                        "the Wikipedia action names both the shared selection and the "
                                + "subset with an article correspondence");
                assertEquals("Fetch 2 selected entities",
                        field(workbench.commons(), "fetch", JButton.class).getText(),
                        "Commons reads every selected QID");
                assertEquals("Read views of 1 selected article",
                        field(workbench.pageviews(), "fetch", JButton.class).getText());
                assertEquals("Fetch statements and qualifiers for 2 selected instances",
                        field(workbench.wikidata(), "fetch", JButton.class).getText(),
                        "Wikidata inspection reads the same shared selection");
                assertEquals(1, workbench.relatedRecords().size());
                JButton met = field(workbench.relatedRecords().getFirst(),
                        "fetch", JButton.class);
                assertEquals("Fetch MuseumArtifact records for 2 selected instances",
                        met.getText());
                assertTrue(met.getToolTipText().contains("at most 20 search result(s)"));
                assertTrue(met.getToolTipText().contains("project is not changed"));
            } finally {
                workbench.close();
            }
        });
    }

    @Test void sourcesActionsAndLatestResultsUseOneVisibleNavigationTree()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            DiscoveryWorkbench workbench = workbench(
                    domain(deity("Q170471", "Maat", "Maat")), null);
            try {
                JTree tree = workbench.navigator().tree();
                assertEquals("workbench.action-result.tree", tree.getName());
                assertEquals(List.of("Wikipedia", "Commons", "Wikipedia pageviews",
                                "Wikidata", "MANTO", "Publications", "Metropolitan Museum of Art Collection"),
                        children(tree, root(tree)));
                DefaultMutableTreeNode wikipedia = child(root(tree), "Wikipedia");
                assertEquals(List.of("Analyze retained articles",
                                "Fetch selected articles", "Preview category matches", "Discover groups from Wikipedia",
                                "Preview groups from a linked list"),
                        children(tree, wikipedia));
                assertEquals(0, child(wikipedia, "Fetch selected articles").getChildCount(),
                        "result views appear only after the explicit action completes");
                assertEquals(0, child(wikipedia, "Preview category matches").getChildCount());
                var discoverGroups = child(wikipedia, "Discover groups from Wikipedia");
                select(tree, discoverGroups);
                assertEquals(0, discoverGroups.getChildCount(), "revealing the workflow does not scan or show results");
                var publications = child(root(tree), "Publications");
                assertEquals(List.of("Search publications"), children(tree, publications));
                assertEquals(0, child(publications, "Search publications").getChildCount());
            } finally {
                workbench.close();
            }
        });
    }

    @Test void membershipDiscoveryReviewRowsExposeTheArticleAndSavedIdentity() {
        var problem = new domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Problem(
                "Saved painter", "Different biography", "Q123", "The article resolves to Q456.");
        var card = WikipediaMembershipDiscoveryPanel.reviewCard(problem, 0);
        assertEquals("Saved painter", card.getDisplayName());
        assertEquals("The article resolves to Q456.", card.get("Finding"));
        var article = (objectview.field.LinkedTextSequence) card.get("Wikipedia");
        var identity = (objectview.field.LinkedTextSequence) card.get("Wikidata");
        assertEquals(List.of("https://en.wikipedia.org/wiki/Different_biography"), article.urls());
        assertEquals(List.of("https://www.wikidata.org/wiki/Q123"), identity.urls());
    }

    @Test void aSuggestedConfigurationAppearsInTheResultTreeAndOnlyManualApplyEditsTheForm() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var sample = deity("Q170471", "Maat", "Maat");
            try (var workbench = workbench(domain(sample), null)) {
                assertTrue(workbench.selection().populate("EgyptianDeity"));
                var panel = field(workbench, "wikipediaMembership", WikipediaMembershipDiscoveryPanel.class);
                var phrases = field(panel, "phrases", JTextField.class);
                var type = field(panel, "type", JTextField.class);
                phrases.setText("member of");
                type.setText("Q10");

                var document = new SourceDocument("Wikipedia (English)", "Maat", "Maat",
                        "https://en.wikipedia.org/wiki/Maat", "23", null, "2026-12-29T00:00:00Z");
                var evidence = EvidenceFragment.excerpt(document, "Introduction", "Maat was one of the deities.");
                var suggestion = new Suggestion(WikipediaMembershipSuggestion.Provider.CLAUDE, "test-model", new Settings(List.of("one of"), "Q11"),
                        "Example group type", List.of(evidence),
                        List.of("Citation 1 points to a different type, human (Q5)."));
                invoke(panel, "showSuggestion", new Class<?>[] {Suggestion.class, String.class, List.class},
                        suggestion, "EgyptianDeity", List.of(sample));

                var tree = workbench.navigator().tree();
                var action = child(child(root(tree), "Wikipedia"), "Discover groups from Wikipedia");
                assertEquals(List.of("(1) Suggested configuration"), children(tree, action));
                select(tree, child(action, "(1) Suggested configuration"));
                var outline = field(workbench.navigator(), "outline", GroupTreeView.class);
                var resultCard = (DynamicViewable) outline.selectedGroup().getMembers().iterator().next();
                var dropped = (List<?>) resultCard.get("Dropped during validation");
                assertEquals(List.of("https://www.wikidata.org/wiki/Q5"),
                        ((LinkedTextSequence) dropped.getFirst()).urls());
                assertEquals("member of", phrases.getText());
                assertEquals("Q10", type.getText());
                assertTrue(field(panel, "previewSuggestion", JButton.class).isEnabled());
                var apply = field(panel, "applySuggestion", JButton.class);
                assertTrue(apply.isEnabled());
                apply.doClick(0);
                assertEquals("one of", phrases.getText());
                assertEquals("Q11", type.getText());
                assertNull(sample.wikipediaArticle());
            }
        });
    }

    @Test void linkedListPreviewPublishesClickableEvidenceAndASeparateReviewView() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = workbench(domain(deity("Q170471", "Maat", "Maat")), null)) {
                var panel = field(workbench, "linkedListGroups", LinkedListGroupDiscoveryPanel.class);
                var source = new SourceDocument("Wikipedia (English)", "Group", "Group",
                        "https://en.wikipedia.org/wiki/Group", "23", null, "2026-12-29T00:00:00Z");
                var group = new LinkedListGroupDiscovery.Candidate("Group", "Q10",
                        List.of(EvidenceFragment.excerpt(source, "Introduction", "The members are named here.")), List.of(), List.of());
                var review = new LinkedListGroupDiscovery.Review("Unclear entry", "https://example.test/entry",
                        "", null, "The entry has several Wikipedia article links.");
                panel.showResults(new LinkedListGroupDiscovery.Result("https://example.test/list", List.of(group), List.of(review), 1));

                var tree = workbench.navigator().tree();
                var action = child(child(root(tree), "Wikipedia"), "Preview groups from a linked list");
                assertEquals(List.of("(1) Group candidates", "(1) Needs review"), children(tree, action));
                select(tree, child(action, "(1) Group candidates"));
                var outline = field(workbench.navigator(), "outline", GroupTreeView.class);
                var card = (DynamicViewable) outline.selectedGroup().getMembers().iterator().next();
                var evidence = (List<?>) card.get("Membership evidence");
                assertEquals(List.of("https://en.wikipedia.org/w/index.php?oldid=23"),
                        ((LinkedTextSequence) evidence.getFirst()).urls());
                assertEquals(List.of("https://example.test/list"), ((LinkedTextSequence) card.get("Source list")).urls());
            }
        });
    }

    @Test void findGapsPublishesClickableEvidenceAndReasonsInDiscovery() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var owner = deity("Q170471", "Maat", "Maat");
            try (var workbench = workbench(domain(owner), null)) {
                var panel = field(workbench, "findGaps", FindGapsPanel.class);
                var evidence = LinkedTextSequence.of(LinkedTextSequence.link("Wikidata statement",
                        "https://www.wikidata.org/wiki/Q170471#P40"));
                panel.show(new FindGaps.Report(1, 1, 0, List.of(new FindGaps.Gap(FindGaps.Finding.MISSING_CARD,
                        owner, "Q1", "Target", "EgyptianDeity", "child", "", evidence,
                        "There is no saved EgyptianDeity card for this item."))));

                var tree = workbench.navigator().tree();
                var action = child(child(root(tree), "Wikidata"), "Find gaps");
                var findings = child(action, "(1) Findings");
                assertSame(findings, tree.getLastSelectedPathComponent());
                var outline = field(workbench.navigator(), "outline", GroupTreeView.class);
                var result = (DynamicViewable) outline.selectedGroup().getMembers().iterator().next();
                assertEquals("Missing card", result.get("Finding"));
                assertEquals(evidence.urls(), ((LinkedTextSequence) result.get("Evidence")).urls());
                assertEquals("There is no saved EgyptianDeity card for this item.", result.get("Reason").toString());
            }
        });
    }

    @Test void removingTheSelectedMapClearsItsRulesWhileDiscoveryIsOpen(@TempDir Path temp) throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Page map review");
        var saved = new PageMap("Artists", new PageLinkMap.Rules(".entry a[href]", ".profile a[href]"));
        model.addPageMap(saved);
        var opened = DomainCatalog.newWorkingProject(model, DomainStorage.in(temp.toFile()));
        var working = opened.capability(ProjectBacking.class).projectModel();
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = workbench(opened, null)) {
                workbench.declarationsChanged();
                var panel = field(workbench, "linkedListGroups", LinkedListGroupDiscoveryPanel.class);
                var maps = field(panel, "savedMaps", JComboBox.class);
                var url = field(panel, "listUrl", JTextField.class);
                var entry = field(panel, "entrySelector", JTextField.class);
                var profile = field(panel, "articleSelector", JTextField.class);
                var preview = field(panel, "preview", JButton.class);
                var status = field(panel, "status", JEditorPane.class);
                url.setText("https://example.test/entries");
                maps.setSelectedItem(saved);
                assertEquals(saved.rules().entryLinks(), entry.getText());
                assertEquals(saved.rules().profileLinks(), profile.getText());
                preview.doClick(0);
                assertTrue(status.getText().contains("review the matched entries"));

                assertTrue(working.removePageMap(saved));
                workbench.declarationsChanged();

                assertNull(maps.getSelectedItem());
                assertEquals("", entry.getText());
                assertEquals("", profile.getText());
                assertEquals("https://example.test/entries", url.getText());
                preview.doClick(0);
                assertTrue(status.getText().contains("Use Map page links"));
                assertFalse(field(panel, "queries", SwingQuerySession.class).runner().isRunning());
            }
        });
    }

    @Test void aRenameKeepsTheReviewedMapSelectedAndOnlyNewRulesCanBeAdded(@TempDir Path temp) throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Page map reuse");
        var saved = new PageMap("Artists", new PageLinkMap.Rules(".entry a[href]", ".profile a[href]"));
        model.addPageMap(saved);
        var opened = DomainCatalog.newWorkingProject(model, DomainStorage.in(temp.toFile()));
        var working = opened.capability(ProjectBacking.class).projectModel();
        String url = "https://example.test/entries";
        SwingUtilities.invokeAndWait(() -> {
            try (var workbench = workbench(opened, null)) {
                workbench.publicationProjectEdits(() -> true, ignored -> {}, () -> {}, () -> {}, (type, admissions) -> {});
                var panel = field(workbench, "linkedListGroups", LinkedListGroupDiscoveryPanel.class);
                var maps = field(panel, "savedMaps", JComboBox.class);
                var entry = field(panel, "entrySelector", JTextField.class);
                var add = field(panel, "saveMap", JButton.class);
                var status = field(panel, "status", JEditorPane.class);
                field(panel, "listUrl", JTextField.class).setText(url);
                maps.setSelectedItem(saved);
                var reviewed = new PageLinkMap(url, saved.rules());
                invoke(panel, "usePageMap", new Class<?>[]{PageLinkMap.class}, reviewed);
                assertFalse(add.isEnabled());

                var renamed = saved.withName("Artist lists");
                working.replacePageMap(saved, renamed);
                workbench.declarationsChanged();
                assertSame(renamed, maps.getSelectedItem());
                assertEquals(renamed.rules().entryLinks(), entry.getText());
                assertSame(reviewed, field(panel, "reviewedMap", PageLinkMap.class));

                maps.setSelectedItem(null);
                assertEquals("", entry.getText());
                invoke(panel, "usePageMap", new Class<?>[]{PageLinkMap.class}, new PageLinkMap(url, saved.rules()));
                assertFalse(add.isEnabled(), "Reviewing identical rules as a new map must not enable Add.");
                assertTrue(status.getText().contains("These link rules are already page map"));
                assertTrue(status.getText().contains("Artist lists"));

                var differentRules = new PageLinkMap(url, ".other-entry a[href]", saved.rules().profileLinks());
                invoke(panel, "usePageMap", new Class<?>[]{PageLinkMap.class}, differentRules);
                assertTrue(add.isEnabled());
                assertFalse(status.getText().contains("already saved"));
                workbench.declarationsChanged();
                assertEquals(differentRules.entryLinks(), entry.getText());
                assertTrue(add.isEnabled(), "Refreshing the outline must preserve a reviewed new map.");
            }
        });
    }

    @Test void groupDiscoveryStartsWithAPageAndShowsMarksInItsExistingResults() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var existing = deity("Q683135", "Dezső Czigány", "Dezső Czigány");
            try (var workbench = workbench(domain(existing), null)) {
                var panel = field(workbench, "wikipediaMembership", WikipediaMembershipDiscoveryPanel.class);
                var entry = field(panel, "entry", javax.swing.JTabbedPane.class);
                assertEquals("From a page", entry.getTitleAt(entry.getSelectedIndex()));
                assertTrue(field(panel, "openPage", JButton.class).isEnabled());
                assertTrue(workbench.selection().populate("EgyptianDeity"));

                var source = new SourceDocument("Wikipedia (English)", "The Eight (painters)", "The Eight (painters)",
                        "https://en.wikipedia.org/wiki/The_Eight_(painters)", "1362193601", null, "2026-12-29T00:00:00Z");
                var group = new domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Group(
                        null, "The Eight", "The Eight (painters)", List.of());
                var member = new domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Member(
                        "Q683135", existing.getDisplayName(), "Dezső Czigány", 0);
                var evidence = EvidenceFragment.excerpt(source, "Introduction", "Dezső Czigány was a member of The Eight.");
                var passage = new domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Passage(
                        evidence, "", List.of(member));
                var match = new domain.datasource.text.PageMembershipDiscovery.NameMatch("The Eight", true, evidence,
                        null, List.of(new wikidata.api.WikidataApiClient.SearchResult("Q652003", "The Eight", "Hungarian group", ""),
                                new wikidata.api.WikidataApiClient.SearchResult("Q999999991", "The Eight", "American group in this fixture", "")), "");
                panel.showPagePreview(new domain.datasource.text.PageMembershipDiscovery.Preview(
                        group, evidence, "Names marked in the source passages", List.of(passage), List.of(match)));

                var tree = workbench.navigator().tree();
                var action = child(child(root(tree), "Wikipedia"), "Discover groups from Wikipedia");
                assertEquals(List.of("(1) Groups", "(1) Members of The Eight", "(1) Wikidata candidates"), children(tree, action));
                assertSame(child(action, "(1) Members of The Eight"), tree.getLastSelectedPathComponent());
                select(tree, child(action, "(1) Groups"));
                var outline = field(workbench.navigator(), "outline", GroupTreeView.class);
                var card = (DynamicViewable) outline.selectedGroup().getMembers().iterator().next();
                assertEquals("Names marked in the source passages", card.get("Pattern"));
                assertEquals(List.of("https://en.wikipedia.org/w/index.php?oldid=1362193601"),
                        ((LinkedTextSequence) card.get("Page evidence")).urls());
                select(tree, child(action, "(1) Members of The Eight"));
                var reviewed = (DynamicViewable) outline.selectedGroup().getMembers().iterator().next();
                assertSame(existing, reviewed.get("Matching card"));
                select(tree, child(action, "(1) Wikidata candidates"));
                var candidate = (DynamicViewable) outline.selectedGroup().getMembers().iterator().next();
                assertEquals(List.of("https://www.wikidata.org/wiki/Q652003", "https://www.wikidata.org/wiki/Q999999991"),
                        ((LinkedTextSequence) candidate.get("Candidates")).urls());
                assertEquals(List.of("https://en.wikipedia.org/w/index.php?oldid=1362193601"),
                        ((LinkedTextSequence) candidate.get("Evidence")).urls());
                assertNull(existing.wikipediaArticle(), "preview does not modify the saved card");
            }
        });
    }

    @Test void configurationSuggestionsAreOfferedOnlyForOneToFiveSelectedCards() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var cards = java.util.stream.IntStream.rangeClosed(1, 6)
                    .mapToObj(index -> deity("Q" + index, "Example " + index, "Example " + index)).toList();
            try (var workbench = workbench(domain(cards.toArray(WikidataDynamicObject[]::new)), null)) {
                var panel = field(workbench, "wikipediaMembership", WikipediaMembershipDiscoveryPanel.class);
                try {
                    var snapshot = panel.getClass().getDeclaredField("snapshot");
                    snapshot.setAccessible(true);
                    snapshot.set(panel, new java.io.File("example.snapshot.json"));
                } catch (ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
                var selection = workbench.selection();
                var suggest = field(panel, "suggest", JButton.class);
                assertTrue(selection.populate("EgyptianDeity"));
                assertFalse(suggest.isEnabled());
                var resultArea = field(panel, "resultArea", javax.swing.JPanel.class);
                var empty = (javax.swing.JPanel) resultArea.getComponent(0);
                assertTrue(empty.isVisible());
                assertEquals("Discovery results", ((javax.swing.border.TitledBorder) empty.getBorder()).getTitle());
                assertTrue(suggest.getToolTipText().contains("1–5"));
                assertEquals(0, selection.seed(cards.subList(0, 1), "Selected one card"));
                assertTrue(suggest.isEnabled());
                assertTrue(field(panel, "selectedCardsNotice", javax.swing.JTextArea.class).getText().contains("Example 1"));
                var openChoice = new java.util.concurrent.atomic.AtomicBoolean();
                panel.offerSelection(() -> openChoice.set(true));
                var choose = field(panel, "selectInstances", JButton.class);
                assertEquals("Select instances", choose.getText());
                choose.doClick(0);
                assertTrue(openChoice.get());
                assertEquals(0, selection.seed(cards.subList(0, 5), "Selected five cards"));
                assertTrue(suggest.isEnabled());
                assertEquals(0, selection.seed(cards, "Selected six cards"));
                assertFalse(suggest.isEnabled());
                assertEquals(0, selection.seed(List.of(), "Cleared selected cards"));
                assertFalse(suggest.isEnabled());
            }
        });
    }

    @Test void reviewingSelectedTextKeepsItsExactCitationAndOffsets() {
        var source = new domain.datasource.evidence.SourceDocument("publication", "test-study",
                "Test study", "https://example.org/study.pdf#page=5", "test-edition", null,
                "2026-01-01T00:00:00Z");
        var page = domain.datasource.evidence.EvidenceFragment.positioned(source, "PDF page 5",
                40, "Budapest and Vienna");
        var excerpt = PublicationDiscoveryPanel.selectedEvidence(page, 13, 19);
        assertSame(source, excerpt.document());
        assertEquals("PDF page 5", excerpt.section());
        assertEquals("Vienna", excerpt.excerpt());
        assertEquals(53, excerpt.startOffset());
        assertEquals(59, excerpt.endOffset());
        assertSame(page, PublicationDiscoveryPanel.selectedEvidence(page, 0, 0));
    }

    @Test void theCitationLedMantoActionNeedsNoInstancesAndRunsOnlyOnRequest() throws Exception {
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var read = new CountDownLatch(5);
        var client = new domain.datasource.configured.ConfiguredRestClient(uri -> {
            requests.incrementAndGet();
            read.countDown();
            return uri.getPath().endsWith("/model/type/6582")
                    ? """
                      {"data":{"types":{"6582":{"object_descriptions":{"32855":{},"17807":{}}}}}}
                      """
                    : """
                      {"data":{"objects":[],"total_filtered":0}}
                      """;
        });
        try (var host = new SwingQuerySession(new work.QueryContext()
                .with(domain.datasource.configured.ConfiguredRestClient.class, client))) {
            var workbench = new AtomicReference<DiscoveryWorkbench>();
            SwingUtilities.invokeAndWait(() -> {
                var controller = new TransformController(domain(), new DomainSaver());
                workbench.set(new DiscoveryWorkbench(controller,
                        new domain.workbench.ui.WorkbenchActionResultNavigator(), host));
                workbench.get().showSource(DiscoveryWorkbench.Source.MANTO);
                assertEquals(0, requests.get(), "navigating to the action must not fetch");
                var panel = field(workbench.get(), "manto", MantoDiscoveryPanel.class);
                assertSame(host.logs(), field(panel, "queries", SwingQuerySession.class).logs());
                var button = field(panel, "fetch", JButton.class);
                assertEquals(0, workbench.get().selection().size());
                assertTrue(button.isEnabled());
                button.doClick(0);
            });
            try {
                assertTrue(read.await(5, TimeUnit.SECONDS));
                var published = new java.util.concurrent.atomic.AtomicBoolean();
                for (int tries = 0; tries < 100 && !published.get(); tries++) {
                    SwingUtilities.invokeAndWait(() -> {
                        var tree = workbench.get().navigator().tree();
                        var action = child(child(root(tree), "MANTO"), "Read Argonauts assertions");
                        published.set(children(tree, action).equals(List.of("(0) Assertions")));
                    });
                    if (!published.get()) Thread.sleep(20);
                }
                assertTrue(published.get(), "the shared navigator should display MANTO's result");
                assertEquals(5, requests.get());
            } finally {
                SwingUtilities.invokeAndWait(workbench.get()::close);
            }
        }
    }

    @Test void aCompletedActionPublishesItsExistingResultTabsBelowThatAction()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            DiscoveryWorkbench workbench = workbench(
                    domain(deity("Q170471", "Maat", "Maat")), null);
            try {
                var result = new domain.datasource.wikipedia.discovery
                        .WikipediaStructureAnalysis.Result(
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), false, List.of(), 1, 1);
                invoke(workbench.wikipedia(), "showAnalysis",
                        new Class<?>[]{result.getClass(), String.class}, result, "test");

                JTree tree = workbench.navigator().tree();
                DefaultMutableTreeNode fetch = child(
                        child(root(tree), "Wikipedia"), "Fetch selected articles");
                assertEquals("(0) Articles",
                        tree.getLastSelectedPathComponent().toString());
                assertTrue(children(tree, fetch).contains("(0) Sections"));
                javax.swing.JTabbedPane tabs = field(workbench.wikipedia(),
                        "resultTabs", javax.swing.JTabbedPane.class);
                assertEquals("Articles", tabs.getTitleAt(tabs.getSelectedIndex()));
            } finally {
                workbench.close();
            }
        });
    }

    @Test void aContextualWorkbenchUsesTheExactVisibleScopeAndStillOffersAddSelection()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            WikidataDynamicObject maat = deity("Q170471", "Maat", "Maat");
            WikidataDynamicObject ra = deity("Q2831", "Ra", "Ra");
            WikidataDynamicObject anubis = deity("Q47534", "Anubis", "Anubis");
            DiscoveryWorkbench workbench = workbench(domain(maat, ra, anubis),
                    new DiscoveryWorkbench.InitialSelection(
                            "EgyptianDeity", List.of(maat, ra), List.of(),
                            "DataSourceApp — symbol missing"));
            try {
                assertEquals(0, workbench.selection().size());
                assertEquals(2, ((List<?>) field(workbench.selection(), "classMembers",
                        List.class)).size(),
                        "the available cards are exactly the calling workbench's scope");
                assertEquals("Selected entities — 0",
                        workbench.selection().tabs().getTitleAt(1),
                        "the shared selection reports its exact count before sampling");
                assertEquals("Add selection",
                        field(workbench.selection(), "addSelection", JButton.class).getText(),
                        "manual Add selection is present without starting a sample");
            } finally {
                workbench.close();
            }
        });
    }

    @Test void oneSourceFinishingDoesNotReleaseTheSelectionUnderAnotherThatRuns()
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            WikidataDynamicObject maat = deity("Q170471", "Maat", "Maat");
            DiscoveryWorkbench workbench = workbench(domain(maat), null);
            try {
                JComboBox<?> type = field(workbench.selection(), "type", JComboBox.class);
                Object wikipedia = new Object();
                Object commons = new Object();
                workbench.selection().setRunning(wikipedia, true);
                workbench.selection().setRunning(commons, true);
                workbench.selection().setRunning(wikipedia, false);
                assertFalse(type.isEnabled(), "Commons is still reading the selection");
                workbench.selection().setRunning(commons, false);
                assertTrue(type.isEnabled());
            } finally {
                workbench.close();
            }
        });
    }

    @Test void anOverLimitMetSelectionSaysExactlyWhyFetchIsDisabled() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            WikidataDynamicObject[] values = java.util.stream.IntStream.rangeClosed(1, 12)
                    .mapToObj(index -> deity("Q" + index, "Deity " + index, ""))
                    .toArray(WikidataDynamicObject[]::new);
            DiscoveryWorkbench workbench = workbench(domain(values),
                    new DiscoveryWorkbench.InitialSelection(
                            "EgyptianDeity", List.of(values), "a test"));
            try {
                RelatedRecordDiscoveryPanel met = workbench.relatedRecords().getFirst();
                JButton fetch = field(met, "fetch", JButton.class);
                JLabel availability = field(met, "availability", JLabel.class);

                assertFalse(fetch.isEnabled());
                assertEquals("Cannot fetch MuseumArtifact records from Metropolitan Museum "
                                + "of Art Collection: 12 instances are selected, but one run "
                                + "accepts at most 10. Remove 2 selected instance(s); no request "
                                + "has started.",
                        availability.getText());
            } finally {
                workbench.close();
            }
        });
    }

    /** A configured provider that is not installed leaves the other sources working and
     *  says, where its source node would be, which file and why. */
    @Test void aDatasourceThatIsNotInstalledIsNamedWhereItsTabWouldBe() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            WikidataDynamicObject maat = deity("Q170471", "Maat", "Maat");
            String problem = "Configured datasource /x/broken.datasource.json was not "
                    + "installed: declares no operations";
            DiscoveryWorkbench workbench = new DiscoveryWorkbench(domain(maat), null,
                    domain.datasource.Datasources.standard(), List.of(problem));
            try {
                JTree tree = workbench.navigator().tree();
                select(tree, child(root(tree), DiscoveryWorkbench.NOT_AVAILABLE));
                String text = textArea(workbench.navigator()).getText();
                assertTrue(text.startsWith("Not installed:\n\n" + problem), text);
                assertTrue(text.contains("Correct the listed installation problem and "
                        + "restart the application"), text);
                assertTrue(text.contains("other sources are unaffected"), text);
                assertTrue(children(tree, root(tree)).contains(
                        DiscoveryWorkbench.Source.PAGEVIEWS.title()));
            } finally {
                workbench.close();
            }
        });
    }

    /** The selection supplies Wikidata entities only. An operation that needs another
     *  namespace used to get a tab that failed at Fetch; it is now named as not offered. */
    @Test void anOperationNeedingAnotherNamespaceIsNotOffered() throws Exception {
        java.nio.file.Path met = java.nio.file.Path.of("..", "data", "datasources",
                "met-collection.datasource.json");
        domain.datasource.configured.ConfiguredDatasourceDefinition definition =
                new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                        java.nio.file.Files.readString(met).replace(
                                "\"inputNamespace\": \"wikidata\"",
                                "\"inputNamespace\": \"viaf\""),
                        domain.datasource.configured.ConfiguredDatasourceDefinition.class);
        java.util.List<domain.datasource.api.DatasourceProvider> providers = new java.util.ArrayList<>(
                domain.datasource.Datasources.standard().providers());
        providers.add(new domain.datasource.configured.ConfiguredRestDatasourceProvider(definition));
        SwingUtilities.invokeAndWait(() -> {
            DiscoveryWorkbench workbench = new DiscoveryWorkbench(
                    domain(deity("Q170471", "Maat", "Maat")), null,
                    new domain.datasource.api.DatasourceRegistry(providers), List.of());
            try {
                assertEquals(List.of(), workbench.relatedRecords());
                JTree tree = workbench.navigator().tree();
                select(tree, child(root(tree), DiscoveryWorkbench.NOT_AVAILABLE));
                String text = textArea(workbench.navigator()).getText();
                assertTrue(text.startsWith("Installed, but not offered by this workbench:\n\n"
                        + "Metropolitan Museum of Art Collection — "
                        + "Artifacts tagged with selected entities is not offered: it needs "
                        + "viaf entities"), text);
                assertTrue(text.contains("No file correction or restart is required."), text);
            } finally {
                workbench.close();
            }
        });
    }

    /** The checked-in configured providers; surefire runs in the app module. */
    private static DiscoveryWorkbench workbench(DomainModel model,
            DiscoveryWorkbench.InitialSelection initial) {
        var installed = domain.datasource.configured.ConfiguredDatasourceCatalog.read(
                java.nio.file.Path.of("..", "data", "datasources"));
        assertEquals(List.of(), installed.problems());
        java.util.List<domain.datasource.api.DatasourceProvider> providers =
                new java.util.ArrayList<>(installed.providers());
        domain.datasource.Datasources.standard().providers().stream()
                .filter(provider -> providers.stream()
                        .noneMatch(added -> added.id().equals(provider.id())))
                .forEach(providers::add);
        return new DiscoveryWorkbench(model, initial,
                new domain.datasource.api.DatasourceRegistry(providers), List.of());
    }

    private static WikidataDynamicObject deity(String qid, String name, String article) {
        WikidataDynamicObject value = new WikidataDynamicObject(qid, name);
        value.type("EgyptianDeity");
        value.enwikiTitle(article);
        return value;
    }

    private static DomainModel domain(WikidataDynamicObject... instances) {
        return new DomainModel() {
            @Override public List<String> types() { return List.of("EgyptianDeity"); }
            @Override public objectview.field.FieldSchema fieldSchema(String type) {
                return () -> objectview.field.FieldSet.of(instances[0]).fields();
            }
            @Override public Collection<? extends Viewable> instances() {
                return List.of(instances);
            }
            @Override public Class<? extends Viewable> universe() {
                return WikidataDynamicObject.class;
            }
        };
    }

    private static <T> T field(Object owner, String name, Class<T> type) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return type.cast(field.get(owner));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static Object invoke(Object owner, String name, Class<?>[] types,
            Object... arguments) {
        try {
            Method method = owner.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method.invoke(owner, arguments);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static DefaultMutableTreeNode root(JTree tree) {
        return (DefaultMutableTreeNode) tree.getModel().getRoot();
    }

    private static List<String> children(
            JTree tree, DefaultMutableTreeNode parent) {
        return java.util.stream.IntStream.range(0, parent.getChildCount())
                .mapToObj(parent::getChildAt)
                .map(Object::toString).toList();
    }

    private static DefaultMutableTreeNode child(
            DefaultMutableTreeNode parent, String label) {
        return java.util.stream.IntStream.range(0, parent.getChildCount())
                .mapToObj(index -> (DefaultMutableTreeNode) parent.getChildAt(index))
                .filter(node -> label.equals(node.toString())).findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing '" + label + "' under " + parent));
    }

    private static void select(JTree tree, DefaultMutableTreeNode node) {
        tree.setSelectionPath(new TreePath(node.getPath()));
    }

    private static javax.swing.JTextArea textArea(java.awt.Container root) {
        for (java.awt.Component component : root.getComponents()) {
            if (!component.isVisible()) continue;
            if (component instanceof javax.swing.JTextArea text) return text;
            if (component instanceof java.awt.Container child) {
                try {
                    return textArea(child);
                } catch (AssertionError ignored) { }
            }
        }
        throw new AssertionError("No text area in " + root.getClass().getName());
    }
}
