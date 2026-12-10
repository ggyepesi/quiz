package domain.workbench.execution.ui;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.ProjectBuild;
import domain.config.BuildOperation;
import domain.config.ClassSourceBindings;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.transform.app.DomainCatalog;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.TextRow;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableJson;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.WikidataApiClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;

import javax.swing.JButton;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Builds both reciprocal domains offline and follows the saved links from their actual cards. */
class CrossDomainReferenceContractTest {
    @TempDir Path root;

    @Test void theCountriesAndLanguagesModelsDeclareReciprocalSavedReferences() throws Exception {
        var storage = savedProjectStorage();
        var store = new GeneratedProjectModelStore();
        var countries = store.load(storage.modelFile("Countries"));
        var languages = store.load(storage.modelFile("Languages"));

        var officialLanguage = countries.findClass("Country").fields().stream()
                .filter(field -> field.name().equals("officialLanguage")).findFirst().orElseThrow();
        assertEquals("Languages:Language", officialLanguage.entityClassName());
        assertEquals("P37", officialLanguage.mapping().propertyPid());
        assertTrue(countries.findClass(officialLanguage.entityClassName()).isReferenced());
        assertNull(countries.findClass("Language"), "Countries no longer declares a second Language class");

        var country = languages.findClass("Language").fields().stream()
                .filter(field -> field.name().equals("countries")).findFirst().orElseThrow();
        assertEquals("Countries:Country", country.entityClassName());
        assertEquals("P17", country.mapping().propertyPid());
        assertTrue(languages.findClass(country.entityClassName()).isReferenced());
    }

    @Test
    @EnabledIfSystemProperty(named = "cross.domain.saved", matches = "true")
    void realSavedProjectsOpenJapanAndJapaneseInUnifiedWorkbench() throws Exception {
        var projects = DomainCatalog.runBacked(savedProjectStorage());
        var countries = projects.stream().filter(entry -> entry.name().equals("Countries"))
                .findFirst().orElseThrow().opener().open();
        var languages = projects.stream().filter(entry -> entry.name().equals("Languages"))
                .findFirst().orElseThrow().opener().open();
        var japan = countries.instancesOf("Country").stream()
                .filter(value -> value.getIdentifier().equals("Q17")).findFirst().orElseThrow();
        var japanese = languages.instancesOf("Language").stream()
                .filter(value -> value.getIdentifier().equals("Q5287")).findFirst().orElseThrow();

        assertLink(japan, "officialLanguage", "Languages:Language", "Q5287");
        assertLink(japanese, "countries", "Countries:Country", "Q17");
        assertWorkbenchClick(countries, japan, "officialLanguage", "Languages", "Japanese", "iso6391", List.of("ja"));
        assertWorkbenchClick(languages, japanese, "countries", "Countries", "Japan", "isoCode", "JP");
    }

    private static DomainStorage savedProjectStorage() {
        return DomainStorage.in(Path.of("../data/wikidata").toFile());
    }

    @Test void linksSurviveIndependentBuildsAndOpenTheSavedCardInBothClients() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        buildProjects(storage);
        var projects = DomainCatalog.runBacked(storage);
        var countries = projects.stream().filter(entry -> entry.name().equals("Countries"))
                .findFirst().orElseThrow().opener().open();
        var languages = projects.stream().filter(entry -> entry.name().equals("Languages"))
                .findFirst().orElseThrow().opener().open();
        assertEquals(List.of("Country"), countries.memberRoots().stream().map(Viewable::typeName).toList());
        assertEquals(List.of("Language"), languages.memberRoots().stream().map(Viewable::typeName).toList());

        var country = countries.instancesOf("Country").getFirst();
        var language = languages.instancesOf("Language").getFirst();
        assertLink(country, "officialLanguage", "Languages:Language", "Q1860");
        assertLink(language, "countries", "Countries:Country", "Q30");

        Path languageSnapshot = storage.snapshotFile("Languages").toPath();
        Path backup = root.resolve("languages-before-restoring.json");
        Files.move(languageSnapshot, backup);
        try {
            assertWorkbenchMissing(countries, country);
        } finally {
            Files.move(backup, languageSnapshot);
        }
        // Reopening the view follows the same stored relationship after the target returns.
        assertWorkbenchClick(countries, country, "officialLanguage", "Languages", "English", "isoCode", "en");
        assertWorkbenchClick(languages, language, "countries", "Countries", "United States", "isoCode", "US");
        assertWebLinks(countries, languages);
        assertQuizClick(countries, country, "officialLanguage", "Languages", "English", "isoCode", "en");
    }

    private static void buildProjects(DomainStorage storage) throws Exception {
        var store = new GeneratedProjectModelStore();
        var countries = project("Countries", "Country", "Q30", "officialLanguage", "Languages:Language", "P37", "P297");
        var languages = project("Languages", "Language", "Q1860", "countries", "Countries:Country", "P17", "P218");
        store.save(countries, storage.modelFile("Countries"));
        store.save(languages, storage.modelFile("Languages"));

        Map<String, String> labels = Map.of("Q30", "United States", "Q1860", "English");
        Map<String, Map<String, String>> facts = Map.of(
                "Q30", Map.of("P37", "Q1860", "P297", "US"),
                "Q1860", Map.of("P17", "Q30", "P218", "en"));
        List<String> queries = new ArrayList<>();
        class OfflineApi extends WikidataApiClient {
            OfflineApi() { super("cross-domain-test"); }

            @Override public WikidataApiClient newRunClient() { return new OfflineApi(); }

            @Override protected JsonNode getEntitiesBatch(List<String> qids, boolean withClaims) {
                var response = ViewableJson.mapper().createObjectNode();
                var entities = response.putObject("entities");
                for (String id : qids) {
                    var entity = entities.putObject(id).put("id", id);
                    entity.putObject("labels").putObject("en").put("value", labels.get(id));
                    entity.putObject("aliases").putArray("en");
                    if (!withClaims) continue;
                    var claims = entity.putObject("claims");
                    facts.getOrDefault(id, Map.of()).forEach((pid, value) -> {
                        var statement = claims.putArray(pid).addObject().put("rank", "normal");
                        var snak = statement.putObject("mainsnak").put("snaktype", "value");
                        var data = snak.putObject("datavalue");
                        if (labels.containsKey(value)) {
                            data.put("type", "wikibase-entityid").putObject("value").put("id", value);
                        } else {
                            data.put("type", "string").put("value", value);
                        }
                    });
                }
                return response;
            }
        }
        try (var source = new WikidataSparqlClient("cross-domain-test") {
            @Override public List<WikidataBinding> query(String sparql) {
                queries.add(sparql);
                String id = sparql.contains("wd:Q30") ? "Q30" : "Q1860";
                var row = new LinkedHashMap<String, String>();
                row.put("value", entityUri(id));
                row.put("valueLabel", labels.get(id));
                facts.get(id).forEach((pid, value) -> {
                    if (!sparql.contains(":" + pid)) return;
                    String field = pid.equals("P37") ? "officialLanguage"
                            : pid.equals("P17") ? "countries" : "isoCode";
                    row.put(field, labels.containsKey(value) ? entityUri(value) : value);
                    if (labels.containsKey(value)) row.put(field + "Label", labels.get(value));
                });
                return List.of(new WikidataBinding(row));
            }
        }) {
            for (var authored : List.of(countries, languages)) {
                queries.clear();
                var model = store.load(storage.modelFile(authored.name()));
                var result = ProjectBuild.run(model, storage, WikidataAccess.of(source, new OfflineApi()).with(Datasource.DBPEDIA, source).bind(), null);
                assertEquals(ProjectBuild.State.CURRENT, result.outcome(),
                        () -> result + "\n" + String.join("\n", queries));
                String otherProperty = authored == countries ? "P218" : "P297";
                assertTrue(queries.stream().noneMatch(sql -> sql.contains(":" + otherProperty)));
            }
        }
    }

    private static String entityUri(String qid) {
        return "http://www.wikidata.org/entity/" + qid;
    }

    private static GeneratedProjectModel project(String name, String type, String qid,
            String field, String target, String relation, String codeProperty) {
        var model = new GeneratedProjectModel();
        model.name(name);
        model.projectKind(GeneratedProjectModel.ProjectKind.DOMAIN);
        model.rootClass().className(type);
        model.rootClass().seedQids().add(qid);
        ClassSourceBindings.declareRequiredNameSources(model.rootClass());
        var link = model.rootClass().addField(field, FieldType.ENTITY, FieldCardinality.COLLECTION);
        link.entityClassName(target);
        link.mapping().propertyPid(relation);
        link.mapping().productionKind(FieldProductionKind.INLINE_VALUE);
        model.rootClass().addField("isoCode", FieldType.STRING, FieldCardinality.SINGLE)
                .mapping().propertyPid(codeProperty);
        model.buildOperations(List.of(
                new BuildOperation(BuildOperation.Kind.GENERATE_PROJECT, ""),
                new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        return model;
    }

    private static void assertLink(Viewable owner, String field, String qualifiedType, String qid) {
        var values = (List<?>) FieldSet.of(owner).read(field);
        assertNotNull(values, field);
        assertEquals(1, values.size());
        var link = (Viewable) values.getFirst();
        assertEquals(DomainReference.of(qualifiedType), DomainReference.targetOf(link));
        assertEquals(qid, link.getIdentifier());
        assertFalse(link.directClassNames().contains(qualifiedType));
        assertNull(FieldSet.of(link).read("isoCode"));
    }

    /** With the target domain's snapshot gone, the link says so before anyone clicks it. */
    private static void assertWorkbenchMissing(DomainModel domain, Viewable owner) throws Exception {
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                workbench.set(new UnifiedWorkbenchPanel(domain));
                workbench.get().onInstancesShown(event -> { });
                find(workbench.get(), JButton.class, "load.instances.show").doClick();
            });
            awaitLoaded(workbench.get());
            SwingUtilities.invokeAndWait(() -> {
                var viewer = workbench.get().instancesView();
                assertNull(SwingUtilities.getAncestorOfClass(JTabbedPane.class, viewer),
                        "no saved domain to show beside it");
                var card = new Card(owner, ViewConfig.allWithMinorFields(owner.getClass()),
                        viewer.activeRenderContext(), true);
                assertNull(find(card, ReferenceRow.class, "officialLanguage"));
                var text = find(card, TextRow.class, "officialLanguage");
                assertNotNull(text);
                assertTrue(text.matchesRenderedText(List.of("English (not available)"), true));
                assertTrue(text.linkedUrls().isEmpty());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> workbench.get().close());
        }
    }

    private static void click(ReferenceRow row) {
        assertNotNull(row, "The relation renders as a clickable card reference");
        row.setSize(row.getPreferredSize());
        var point = new Point(Math.max(1, row.getWidth() - 3), row.getHeight() / 2);
        row.beginSelection(point);
        row.endSelection(point);
    }

    /** The linked domain opens in its own tab; following the link selects it and focuses
     *  the target card, and Back returns to the tab the link was followed from. */
    private static void assertWorkbenchClick(DomainModel domain, Viewable owner, String relation,
            String targetDomain, String expectedName, String field, Object expectedValue) throws Exception {
        var workbench = new AtomicReference<UnifiedWorkbenchPanel>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                workbench.set(new UnifiedWorkbenchPanel(domain));
                workbench.get().onInstancesShown(event -> { });
                find(workbench.get(), JButton.class, "load.instances.show").doClick();
            });
            awaitLoaded(workbench.get());
            SwingUtilities.invokeAndWait(() -> {
                var viewer = workbench.get().instancesView();
                var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, viewer);
                assertNotNull(tabs, () -> "the linked domain is shown beside the project; status: "
                        + status(top(viewer)));
                assertEquals(2, tabs.getTabCount());
                assertEquals(targetDomain, tabs.getTitleAt(1));
                assertTrue(viewer.activeRenderContext().focusTopLevel(owner), "the origin has an instance card");
                var card = findCard(viewer, owner);
                assertNotNull(card, owner::getDisplayName);
                click(find(card, ReferenceRow.class, relation));

                var target = (QueryObjectResultPanel) tabs.getSelectedComponent();
                assertEquals(targetDomain, tabs.getTitleAt(tabs.getSelectedIndex()));
                var shown = target.displayedObjectsByType().values().stream().flatMap(List::stream)
                        .filter(value -> value.getDisplayName().equals(expectedName)).findFirst().orElseThrow();
                assertEquals(expectedValue, FieldSet.of(shown).read(field));
                assertTrue(target.activeRenderContext().back(), "Back has the link's origin");
                assertSame(viewer, tabs.getSelectedComponent());
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> workbench.get().close());
        }
    }

    /** A quiz has no domain tabs: its card's link opens one inspection window holding the
     *  same tabs, selects the target domain and focuses the card. The first click starts
     *  loading, so it is followed once loading finishes rather than dropped. */
    private static void assertQuizClick(DomainModel domain, Viewable owner, String relation,
            String targetDomain, String expectedName, String field, Object expectedValue) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        var links = LinkedInstancesWindow.forDomain("Countries", domain);
        assertNotNull(links, "a domain with links to another domain gets a link handler");
        var factory = new quiz.ui.QuizCardFactory(List.of(owner));
        factory.setReferenceOpener(links);
        try {
            SwingUtilities.invokeAndWait(() -> {
                var card = factory.create(owner, ViewConfig.allWithMinorFields(owner.getClass()),
                        quiz.ui.QuizCardRole.PROMPT);
                click(find(card, ReferenceRow.class, relation));
                assertNotNull(links.window(), "the link opens the inspection window");
                assertTrue(links.window().isVisible());
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            var shown = new AtomicReference<Viewable>();
            while (System.nanoTime() < deadline && shown.get() == null) {
                SwingUtilities.invokeAndWait(() -> {
                    var tabs = any(links.window().getContentPane(), JTabbedPane.class);
                    if (tabs == null || !targetDomain.equals(tabs.getTitleAt(tabs.getSelectedIndex()))) return;
                    var target = (QueryObjectResultPanel) tabs.getSelectedComponent();
                    target.displayedObjectsByType().values().stream().flatMap(List::stream)
                            .filter(value -> value.getDisplayName().equals(expectedName))
                            .findFirst().ifPresent(shown::set);
                });
                if (shown.get() == null) Thread.sleep(50);
            }
            assertNotNull(shown.get(), "the click made while loading selects " + targetDomain);
            assertEquals(expectedValue, FieldSet.of(shown.get()).read(field));
        } finally {
            SwingUtilities.invokeAndWait(() -> { if (links.window() != null) links.window().dispose(); });
        }
    }

    private static Card findCard(Component root, Viewable owner) {
        if (root instanceof Card card && card.renderedInstance() == owner) return card;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var found = findCard(child, owner);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Linked domains load off the Swing thread; wait until the view's status has cleared. */
    private static void awaitLoaded(UnifiedWorkbenchPanel workbench) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            var loading = new java.util.concurrent.atomic.AtomicBoolean(true);
            SwingUtilities.invokeAndWait(() -> loading.set(
                    isLoading(top(workbench.instancesView()))));
            if (!loading.get()) return;
            Thread.sleep(50);
        }
        throw new AssertionError("The linked domains did not finish loading");
    }

    private static Component top(Component component) {
        while (component.getParent() != null) component = component.getParent();
        return component;
    }

    private static String status(Component root) {
        if (root instanceof javax.swing.JLabel label && "linked.domains.status".equals(label.getName())) {
            return label.getText();
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                String found = status(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isLoading(Component root) {
        if (root instanceof javax.swing.JLabel label && "linked.domains.status".equals(label.getName())
                && label.getText() != null && label.getText().startsWith("Loading")) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) if (isLoading(child)) return true;
        }
        return false;
    }

    private static <T extends Component> T any(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var value = any(child, type);
                if (value != null) return value;
            }
        }
        return null;
    }

    private static <T extends Component> T find(Component root, Class<T> type, String name) {
        if (type.isInstance(root) && (name.equals(root.getName())
                || root instanceof TextRow row && row.represents(FieldPath.parse(name)))) {
            return type.cast(root);
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                var value = find(child, type, name);
                if (value != null) return value;
            }
        }
        return null;
    }

    private static void assertWebLinks(DomainModel countries, DomainModel languages) throws Exception {
        ViewableStore store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        domains.put("Countries", DomainModelSource.register(store, "Countries", countries));
        domains.put("Languages", DomainModelSource.register(store, "Languages", languages));
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (HttpClient http = HttpClient.newHttpClient()) {
            JsonNode country = response(http, server, "/api/viewable/Countries:Country/Q30");
            var languageLink = cardRef(country, "officialLanguage");
            assertEquals("Languages:Language", languageLink.path("type").asText());
            assertEquals("Q1860", languageLink.path("id").asText());
            JsonNode language = follow(http, server, languageLink);
            assertTrue(language.toString().contains("\"en\""), language::toPrettyString);
            var countryLink = cardRef(language, "countries");
            assertEquals("Countries:Country", countryLink.path("type").asText());
            assertEquals("Q30", countryLink.path("id").asText());
            assertEquals(country, follow(http, server, countryLink));

            var fixture = ViewableJson.mapper().createObjectNode();
            fixture.set("domains", response(http, server, "/api/domains"));
            fixture.set("list", response(http, server, "/api/viewables?type=Countries%3ACountry"));
            fixture.putObject("details").setAll(Map.of("Countries:Country/Q30", country,
                    "Languages:Language/Q1860", language));
            Path browserFixture = Path.of("../web/tests/fixtures/cross-domain-contract.json");
            if (Boolean.getBoolean("cross.domain.fixture.write")) {
                Files.writeString(browserFixture, fixture.toPrettyString() + "\n");
            }
            assertEquals(ViewableJson.mapper().readTree(browserFixture.toFile()), fixture);
        } finally {
            server.stop();
        }
    }

    private static JsonNode cardRef(JsonNode card, String name) {
        for (JsonNode field : card.path("fields")) {
            if (field.path("name").asText().equals(name)) return field.path("ref");
        }
        throw new AssertionError(card.toPrettyString());
    }

    private static JsonNode follow(HttpClient client, ViewableHttpServer server, JsonNode link) throws Exception {
        return response(client, server, "/api/viewable/"
                + URLEncoder.encode(link.path("type").asText(), StandardCharsets.UTF_8)
                + "/" + link.path("id").asText());
    }

    private static JsonNode response(HttpClient client, ViewableHttpServer server, String path) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + server.port() + path);
        var reply = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reply.statusCode(), reply.body());
        return ViewableJson.mapper().readTree(reply.body());
    }
}
