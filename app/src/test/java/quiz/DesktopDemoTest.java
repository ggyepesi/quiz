package quiz;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.provenance.InstanceSources;
import domain.provenance.Source;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataRelationRouteMatch;
import domain.runtime.WikidataDynamicObject;
import domain.testing.DemoWorkspace;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.workbench.execution.ui.QueryObjectResultPanel;
import domain.workbench.execution.ui.SwingQuerySession;
import domain.workbench.ui.WorkbenchActionResultNavigator;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.field.ViewableContractFieldSet;
import objectview.group.ViewableGroup;
import objectview.render.Card;
import objectview.render.GroupMembersView;
import objectview.render.GroupView;
import objectview.render.TextBlock;
import objectview.render.TextRow;
import objectview.virtual.VirtualizedCardList;
import objectview.viewconfig.ViewConfigEditor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import quiz.ui.ChoiceBoard;
import quiz.ui.RoundShell;
import quiz.web.QuizGenerator;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;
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
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The demo data goes through the workbench and the desktop quiz controls. */
// A blocked event thread fails the test and names the blocked thread, instead of hanging the run (#150).
@Timeout(value = 2, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(DesktopDemoTest.ThreadDumpOnTimeout.class)
class DesktopDemoTest {
    /**
     * MouseEvent's class initializer takes the AWT lock, and the X11 thread creates MouseEvents
     * while holding it. If a test thread initializes the class while a window receives a pointer
     * crossing event, each waits for the other (#150). Initialize it before any window opens.
     */
    @BeforeAll
    static void initializeMouseEventsBeforeAnyWindowOpens() throws Exception {
        SwingUtilities.invokeAndWait(() -> MouseEvent.getMouseModifiersText(0));
    }

    static final class ThreadDumpOnTimeout implements TestExecutionExceptionHandler {
        @Override
        public void handleTestExecutionException(ExtensionContext context, Throwable failure)
                throws Throwable {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof TimeoutException) {
                    System.err.println("Thread dump after " + context.getDisplayName() + " timed out:");
                    System.err.println(threadDump());
                    break;
                }
            }
            throw failure;
        }

        private static String threadDump() {
            var dump = new StringBuilder();
            for (ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
                dump.append('"').append(thread.getThreadName()).append("\" ").append(thread.getThreadState());
                if (thread.getLockName() != null) dump.append(" on ").append(thread.getLockName());
                if (thread.getLockOwnerName() != null) dump.append(" owned by \"")
                        .append(thread.getLockOwnerName()).append('"');
                dump.append('\n');
                for (StackTraceElement frame : thread.getStackTrace()) {
                    dump.append("    at ").append(frame).append('\n');
                }
            }
            return dump.toString();
        }
    }

    private static final String DEMO = "First Eight Elements";
    private static final FieldPath SYMBOL = FieldPath.of("symbol");
    private static final String EGYPTIAN_GODS = "Egyptian Gods";
    private static final String COUNTRIES = "Countries";
    private static final FieldPath SCIENTIFIC_NAME = FieldPath.of("scientificName");
    private static final FieldPath DISPLAY = FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY);

    static boolean countriesSnapshotPresent() {
        return countriesStorage().snapshotFile(COUNTRIES).isFile();
    }

    private static DomainStorage countriesStorage() {
        return DomainStorage.in(Path.of("../data/wikidata").toFile());
    }

    private static DomainModel savedCountries() throws Exception {
        var storage = countriesStorage();
        return DomainCatalog.configured(storage).stream()
                .filter(entry -> entry.name().equals(COUNTRIES))
                .findFirst().orElseThrow().opener().open();
    }

    @EnabledIf("countriesSnapshotPresent")
    @ParameterizedTest
    @CsvSource({"Country, isoCode", "USState, population"})
    void savedCountriesPlaysAnAbcdRoundForEitherClass(String type, String queryField)
            throws Exception {
        var domain = savedCountries();
        var answers = quizAnswers(domain, type, queryField);
        assertTrue(answers.size() >= 4);
        var quizFrame = new AtomicReference<JFrame>();
        try {
            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(
                    QuizFactory.domainSetupPanel(domain), type, domain.instancesOf(type).size(),
                    FieldPath.of(queryField)));
            awaitQuizFrame(quizFrame);
            SwingUtilities.invokeAndWait(() ->
                    playRound(quizFrame.get(), 1, answers.size(), queryField, answers));
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (quizFrame.get() != null) quizFrame.get().dispose();
            });
        }
    }

    @EnabledIf("countriesSnapshotPresent")
    @Test void savedCountriesImageQuizzesUseTheirOwnMedia() throws Exception {
        var store = new ViewableStore();
        DomainModelSource.register(store, COUNTRIES, savedCountries());
        for (String type : List.of("Country", "USState")) {
            var address = new ViewableStore.Address(COUNTRIES, type);
            var quiz = QuizGenerator.generate(store, address, "", List.of("currentFlag"),
                    List.of(DISPLAY.dotted()), 4);
            assertEquals(4, quiz.questions().size(), type);
            for (var question : quiz.questions()) {
                assertEquals(4, question.options().size(), type);
                assertTrue(question.options().contains(question.answer()), type);
                var flag = question.prompts().getFirst();
                var urls = flag.values() == null ? List.of(flag.url()) : flag.values();
                assertFalse(urls.isEmpty(), type);
                assertTrue(urls.stream().allMatch(url -> url.startsWith("https://")), type);
            }
        }

        var outlines = QuizGenerator.generate(store, new ViewableStore.Address(COUNTRIES, "Country"),
                "", List.of("outline"), List.of(DISPLAY.dotted()), 4);
        assertEquals(4, outlines.questions().size());
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var client = HttpClient.newHttpClient()) {
            for (var question : outlines.questions()) {
                String path = question.prompts().getFirst().url();
                assertTrue(path.startsWith("/api/image/"), path);
                var request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + server.port() + path)).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, response.statusCode(), path);
                assertEquals("image/png", response.headers().firstValue("Content-Type").orElseThrow(), path);
                assertTrue(response.body().length > 8 && response.body()[0] == (byte) 0x89, path);
            }
        } finally {
            server.stop();
        }
    }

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

    @Test void aFreshWorkspaceOmitsLocalSportsArtwork(@TempDir Path directory) throws Exception {
        var local = Files.createDirectories(directory.resolve("dist/data/wikidata/sportsteams"));
        Files.writeString(local.resolve("sportsteams.autofix.json"), "{}");
        Files.writeString(local.resolve("local-only.svg"), "<svg/>");
        var storage = prepareDemo(directory);
        try (var files = Files.walk(storage.registryFile().toPath().getParent())) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".autofix.json")
                    || path.endsWith("local-only.svg")));
        }
    }

    @Test void aFreshWorkspaceBrowsesPeriodicTableAndPlaysAQuiz(@TempDir Path directory)
            throws Exception {
        var storage = prepareDemo(directory);
        var manifest = storage.constructManifest("Periodic Table");
        assertEquals(List.of("Element", "ElementFamily"),
                manifest.constructs.stream().map(construct -> construct.name).toList());
        assertTrue(storage.savedSnapshotSignature("Periodic Table").isBlank(),
                "the demo is an export without a live build signature");
        var project = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals("Periodic Table")).findFirst().orElseThrow().opener().open();
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        var quizFrame = new AtomicReference<JFrame>();
        try {
            showSavedInstances(project, workbench, "Saved instances (129) — periodictable.snapshot.json");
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
            assertEquals(List.of("Periodic Table", "Cats", EGYPTIAN_GODS),
                    saved.stream().map(entry -> entry.name()).toList());
            var domain = saved.getFirst().opener().open();
            var elementNames = quizAnswers(domain, "Element", "symbol");
            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(QuizFactory.domainSetupPanel(domain), "Element", 118, SYMBOL));
            awaitQuizFrame(quizFrame);
            SwingUtilities.invokeAndWait(() -> playRound(quizFrame.get(), 1, 118, "symbol", elementNames));
        } finally {
            closeDemo(workbench, quizFrame);
        }
    }

    @Test void aFreshWorkspaceBrowsesCatsAndPlaysAQuiz(@TempDir Path directory) throws Exception {
        var storage = prepareDemo(directory);
        var project = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals("Cats")).findFirst().orElseThrow().opener().open();
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        var quizFrame = new AtomicReference<JFrame>();
        try {
            showSavedInstances(project, workbench, "Saved instances (146) — cats.snapshot.json");
            SwingUtilities.invokeAndWait(() -> {
                var view = workbench.get().instancesView();
                var displayed = view.displayedObjectsByType();
                assertEquals(46, displayed.get("MammalSpecies").size());
                assertEquals(100, displayed.get("Taxon").size());
                assertTrue(displayed.get("Taxon").stream().noneMatch(value -> value.getIdentifier().equals("Q25324")));

                var taxon = component(view, GroupView.class,
                        group -> group.getRootGroup().getDisplayName().equals("Taxon groups"));
                var root = (DefaultMutableTreeNode) taxon.getTree().getModel().getRoot();
                var felidae = Collections.list(root.depthFirstEnumeration()).stream()
                        .map(DefaultMutableTreeNode.class::cast)
                        .filter(node -> "Felidae".equals(taxon.getViewableGroup(node).getDisplayName()))
                        .findFirst().orElseThrow();
                taxon.getTree().setSelectionPath(new TreePath(felidae.getPath()));
                button(taxon, "Focus on group").doClick(0);
                assertEquals("Felidae", taxon.selectedGroup().getDisplayName());
                assertTrue(taxon.getTree().getRowCount() > 1);

                var lion = displayed.get("MammalSpecies").stream()
                        .filter(value -> value.getIdentifier().equals("Q140")).findFirst().orElseThrow();
                var fields = FieldSet.of(lion);
                assertEquals("Panthera leo", fields.read("scientificName"));
                assertNotNull(fields.read("discovery"));
                assertNotNull(fields.read("conservationStatus"));
                List<?> sources = assertInstanceOf(List.class, fields.read(InstanceSources.FIELD));
                assertTrue(sources.stream().map(Source.class::cast)
                        .anyMatch(source -> source.provenance().equals("wikidata") && source.id().equals("Q140")));
                for (var species : displayed.get("MammalSpecies")) {
                    var speciesFields = FieldSet.of(species);
                    for (String field : List.of("image", "rangeMaps")) {
                        Object value = speciesFields.read(field);
                        assertTrue(value == null || value instanceof Collection<?> images && images.isEmpty(),
                                "the offline package has no remote images");
                    }
                }
            });

            var domain = DomainCatalog.configured(storage).stream()
                    .filter(entry -> entry.name().equals("Cats")).findFirst().orElseThrow().opener().open();
            var names = quizAnswers(domain, "MammalSpecies", "scientificName");
            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(
                    QuizFactory.domainSetupPanel(domain), "MammalSpecies", 46, SCIENTIFIC_NAME));
            awaitQuizFrame(quizFrame);
            SwingUtilities.invokeAndWait(() -> playRound(quizFrame.get(), 1, 46, "scientificName", names));
        } finally {
            closeDemo(workbench, quizFrame);
        }
    }

    @Test void aFreshWorkspaceBrowsesEgyptianGodsAndPlaysAQuiz(@TempDir Path directory) throws Exception {
        var storage = prepareDemo(directory);
        var project = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals(EGYPTIAN_GODS)).findFirst().orElseThrow().opener().open();
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        var quizFrame = new AtomicReference<JFrame>();
        try {
            showSavedInstances(project, workbench, "Saved instances (209) — egyptiangods.snapshot.json");
            SwingUtilities.invokeAndWait(() -> {
                var view = workbench.get().instancesView();
                var deities = view.displayedObjectsByType().get("EgyptianDeity");
                var anubis = deities.stream().filter(value -> value.getIdentifier().equals("Q47534"))
                        .findFirst().orElseThrow();
                assertEquals(70, deities.stream().filter(value -> FieldSet.of(value).read("symbol") != null).count());
                var list = component(view, VirtualizedCardList.class, cards -> cards.items().contains(anubis));
                var card = assertInstanceOf(Card.class, list.buildIfNeeded(anubis));
                component(card, TextBlock.class, block -> block.hasMatchingRow(SYMBOL,
                        List.of("Mummy gauze, fetish, jackal, flail"), true));
                var sources = FieldSet.of(anubis).read(InstanceSources.FIELD);
                view.activeRenderContext().setCollectionExpanded(sources, true);
                card.refresh();
                component(card, TextRow.class, row -> row.linkedUrls().contains(
                        "https://en.wikipedia.org/wiki/Anubis"));

                var groups = component(view, GroupView.class, group -> group.getRootGroup().getChildren().stream()
                        .anyMatch(child -> hasSourceIdentity(child, "Q233458")));
                showMembershipEvidence(view, groups, "Q233458", 9,
                        "https://en.wikipedia.org/wiki/Special:PermanentLink/1386983355");
                assertTrue(groups.selectedGroup().getMembers().stream()
                        .anyMatch(member -> member.getDisplayName().equals("Nephthys")));
                assertFalse(groups.selectedGroup().getMembers().stream()
                        .anyMatch(member -> member.getDisplayName().equals("Mut")));

                var ogdoad = showMembershipEvidence(view, groups, "Q265177", 8,
                        "https://www.wikidata.org/wiki/Q265177#P527");
                var savedOgdoad = (WikidataDynamicObject) groups.selectedGroup().getKeyRef();
                var statement = savedOgdoad.wikidataRelationRouteMatches().stream()
                        .filter(match -> "listed-members".equals(match.routeId())
                                && match.status() == WikidataRelationRouteMatch.Status.RETAINED)
                        .flatMap(match -> match.statements().stream())
                        .map(SourceIdentities::wikidataStatementPermalink)
                        .filter(url -> !url.isEmpty()).findFirst().orElseThrow();
                component(ogdoad, TextRow.class, row -> row.linkedUrls().contains(statement));

                var assessors = groups.getRootGroup().getChildren().stream()
                        .filter(group -> hasSourceIdentity(group, "Q9133532")).findFirst().orElseThrow();
                assertEquals(42, assessors.getMembers().size(), "the saved table curation is installed");
            });

            var domain = DomainCatalog.configured(storage).stream()
                    .filter(entry -> entry.name().equals(EGYPTIAN_GODS)).findFirst().orElseThrow().opener().open();
            var answers = quizAnswers(domain, "EgyptianDeity", "symbol");
            assertEquals(63, answers.size());
            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(
                    QuizFactory.domainSetupPanel(domain), "EgyptianDeity", 162, SYMBOL));
            awaitQuizFrame(quizFrame);
            SwingUtilities.invokeAndWait(() -> playRound(quizFrame.get(), 1, 63, "symbol", answers));
        } finally {
            closeDemo(workbench, quizFrame);
        }
    }

    private static Card showMembershipEvidence(QueryObjectResultPanel view, GroupView groups,
            String qid, int count, String sourceUrl) {
        var group = groups.getRootGroup().getChildren().stream()
                .filter(value -> hasSourceIdentity(value, qid)).findFirst().orElseThrow();
        assertNotEquals(qid, group.getIdentifier(), "The group has an identity separate from its source record");
        var host = component(groups, GroupMembersView.class, unused -> true);
        assertTrue(host.selectGroup(group, true));
        assertEquals(count, group.getMembers().size());
        var fields = FieldSet.of(group);
        var field = fields.fields().stream().filter(value -> value.label().equals("Membership evidence"))
                .findFirst().orElseThrow();
        var evidence = (List<?>) fields.read(field.name());
        var source = evidence.stream().map(Viewable.class::cast).filter(value -> {
            var sourceFields = FieldSet.of(value);
            Object caption = sourceFields.read(sourceFields.displayField().name());
            return caption instanceof LinkedTextSequence links && links.urls().contains(sourceUrl);
        }).findFirst().orElseThrow();
        var memberDetails = (List<?>) FieldSet.of(source).read("members");
        assertEquals(count, memberDetails.size());
        var context = view.activeRenderContext();
        context.setCollectionExpanded(evidence, true);
        context.setExpanded(source, true);
        context.setCollectionExpanded(memberDetails, true);
        var card = component(host, Card.class, value -> value.renderedInstance() == group);
        card.refresh();
        component(card, TextRow.class, row -> row.linkedUrls().contains(sourceUrl));
        return card;
    }

    private static boolean hasSourceIdentity(ViewableGroup<?> group, String qid) {
        var source = ConfiguredGroups.sourceRecord(group);
        return source != null && qid.equals(source.getIdentifier());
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

            SwingUtilities.invokeAndWait(() -> createAbcdQuiz(QuizFactory.domainSetupPanel(domain), "Element", 8, SYMBOL));
            awaitQuizFrame(quizFrame);
            SwingUtilities.invokeAndWait(() -> playAllRounds(quizFrame.get()));
        } finally {
            closeDemo(workbench, quizFrame);
        }
    }

    private static DomainStorage prepareDemo(Path directory) throws Exception {
        // A bundled snapshot must open without reading any editable project models.
        Path distribution = directory.resolve("dist");
        Path launcher = Files.createDirectories(distribution.resolve("scripts")).resolve("demo.sh");
        Files.copy(Path.of("../scripts/demo.sh"), launcher);
        Path bundledData = Files.createDirectories(distribution.resolve("demo"));
        try (var files = Files.list(Path.of("../demo"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.copy(file, bundledData.resolve(file.getFileName()));
            }
        }
        Path propertyLabels = Path.of("data/wikidata/properties.tsv");
        Files.createDirectories(distribution.resolve(propertyLabels.getParent()));
        Files.copy(Path.of("..").resolve(propertyLabels), distribution.resolve(propertyLabels));

        return DemoWorkspace.prepare(launcher, directory.resolve("workspace"));
    }

    private static void showSavedInstances(DomainModel project, AtomicReference<UnifiedWorkbenchPanel> workbench,
                                           String title) throws Exception {
        var shown = new AtomicReference<UnifiedWorkbenchPanel.InstancesShown>();
        SwingUtilities.invokeAndWait(() -> {
            var panel = new UnifiedWorkbenchPanel(project);
            workbench.set(panel);
            panel.onInstancesShown(shown::set);
            selectBuildAction(panel, "Saved instances");
            var show = component(panel, JButton.class, button -> "load.instances.show".equals(button.getName()));
            assertTrue(show.isEnabled());
            show.doClick(0);
            assertEquals(new UnifiedWorkbenchPanel.InstancesShown(title, true), shown.get());
        });
    }

    private static void closeDemo(AtomicReference<UnifiedWorkbenchPanel> workbench,
                                  AtomicReference<JFrame> quizFrame) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (quizFrame.get() != null) quizFrame.get().dispose();
            if (workbench.get() != null) workbench.get().close();
        });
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

    private static void createAbcdQuiz(JPanel setup, String type, int size, FieldPath queryField) {
        var picker = component(setup, JComboBox.class, box -> "quiz.inputClass".equals(box.getName()));
        var selectedClass = new QuizInputs.QuizClass(type, size);
        picker.setSelectedItem(selectedClass);
        assertEquals(selectedClass, picker.getSelectedItem());
        component(setup, JRadioButton.class, choice -> "ABCD".equals(choice.getText())).doClick(0);
        var fields = descendants(setup).filter(ViewConfigEditor.class::isInstance)
                .map(ViewConfigEditor.class::cast).toList();
        assertEquals(2, fields.size());
        selectOnly(fields.getFirst(), queryField);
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

    private static Map<String, Set<String>> quizAnswers(DomainModel domain, String type, String field) {
        return domain.instancesOf(type).stream()
                .filter(value -> FieldSet.of(value).read(field) != null)
                .collect(Collectors.groupingBy(value -> FieldSet.of(value).read(field).toString(),
                        Collectors.mapping(Viewable::getDisplayName, Collectors.toSet())));
    }

    private static void playAllRounds(JFrame frame) {
        var expectedNames = ELEMENTS.stream().collect(Collectors.toMap(
                Element::symbol, element -> Set.of(element.label())));
        for (int round = 1; round <= ELEMENTS.size(); round++) {
            playRound(frame, round, ELEMENTS.size(), "symbol", expectedNames);
        }
        assertTrue(expectedNames.isEmpty());
        component(frame, JLabel.class, label -> label.getText().contains("Quiz completed!"));
    }

    private static void playRound(JFrame frame, int round, int total, String queryField,
                                  Map<String, Set<String>> expectedNames) {
        var shell = component(frame, RoundShell.class, unused -> true);
        String progress = "Round " + round + " of " + total;
        component(shell, JLabel.class, label -> progress.equals(label.getText()));
        var prompt = component(shell, Card.class, card -> card.renderedInstance() != null
                && FieldSet.of(card.renderedInstance()).read(queryField) != null);
        String question = FieldSet.of(prompt.renderedInstance()).read(queryField).toString();
        Set<String> expected = expectedNames.remove(question);
        assertNotNull(expected, "each question should be asked once");
        var choices = component(shell, ChoiceBoard.class, unused -> true).choices();
        assertEquals(4, choices.size());
        var advance = button(shell, round == total ? "Finish" : "Next");

        var wrong = choices.stream().filter(choice -> !expected.contains(choice.item().getDisplayName()))
                .findFirst().orElseThrow().card();
        wrong.dispatchEvent(new MouseEvent(wrong, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false));
        assertFalse(advance.isEnabled(), "a distractor must not unlock the next round");

        var correct = choices.stream().filter(choice -> expected.contains(choice.item().getDisplayName()))
                .findFirst().orElseThrow();
        assertEquals(correct.item().getDisplayName(), correct.card().card().getTitle());
        var correctCard = correct.card();
        correctCard.dispatchEvent(new MouseEvent(correctCard, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false));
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
