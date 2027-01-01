package quiz;

import aux.FlexibleDate;
import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.DelegatingDomainModel;
import domain.DomainModel;
import domain.compile.transform.ProductCompiler;
import domain.config.GeneratedProjectModelStore;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import objectview.field.TypedMapEntries;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.Inline;
import objectview.annotations.Label;
import objectview.annotations.Role;
import objectview.field.FieldPath;
import objectview.field.FieldRole;
import objectview.field.FieldSet;
import objectview.field.ViewableContractFieldSet;
import objectview.group.ViewableGroup;
import objectview.media.MediaValueData;
import objectview.render.GroupView;
import objectview.render.TextRow;
import objectview.search.SortConfigEditor;
import objectview.search.MultiSearchBar;
import objectview.viewconfig.DomainGroupRoot;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.data.ViewableKeyExtractor;
import quiz.data.QuizTopN;
import quiz.graph.SixDegreesPaths.MoveMode;
import quiz.model.QuizMode;
import quiz.ordering.OrderingSettings;
import quiz.ordering.QuizSort;
import quiz.ordering.SortDirection;
import domain.transform.ui.ReflectionDomain;
import quiz.ui.QuizCardFactory;
import quiz.ui.QuizCardRole;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableJson;
import quiz.web.ViewableStore;
import quiz.web.SavedQuizzes;
import quiz.web.sources.DomainModelSource;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The selected domain class, not a Java constant in QuizFactory, owns the quiz's
 * instances, fields and saved grouping. */
class QuizFactoryConfiguredDomainTest {

    @Test void quizAppReopensAWebDefinitionAndSavesItsEditedCollectionLimit(@TempDir Path directory) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/painting/painting.model.json").toFile());
        var works = java.util.stream.IntStream.rangeClosed(1, 2).mapToObj(index -> {
            var work = new WikidataDynamicObject("Q" + (index + 10), "Painting " + index);
            work.type("Painting");
            work.put("image", new MediaValueData("Painting " + index, "https://example.test/" + index + ".jpg", false));
            return work;
        }).toList();
        var painter = new WikidataDynamicObject("Q1", "Painter with works");
        painter.type("Painter");
        painter.put("works", works);
        painter.put("nativeName", "Has works");
        painter.put("sitelinkCount", 12);
        var empty = new WikidataDynamicObject("Q2", "Painter without works");
        empty.type("Painter");
        empty.put("nativeName", "Has another clue but no works");
        var domain = ProductCompiler.compile(model, List.of(painter, empty, works.getFirst(), works.getLast()));
        var quizzes = SavedQuizzes.forDomain(storage, "Painting", domain);
        var ranked = List.of(new QuizSort.Field("sitelinkCount", SortDirection.DESCENDING));
        var original = new SavedQuizzes.Definition("Paintings", "Web description", "Painter", QuizMode.LIST, "",
                List.of("works.image", "nativeName"), List.of("@view:display"), 10, List.of(), List.of(), null,
                false, false, null, null, Map.of("works.image", 2), new QuizTopN(ranked, 8), null);
        assertEquals(1, quizzes.save(new SavedQuizzes.SaveRequest("Painting", original, null)).count());

        var completed = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.savedQuizEditor(storage, "Painting", domain);
            var picker = labelledControl(panel, "Saved quiz", JComboBox.class);
            picker.setSelectedIndex(1);
            var limit = labelledControl(panel, "Max items for works.image", JTextField.class);
            assertEquals("2", limit.getText());
            var topN = labelledControl(panel, "Top N", JTextField.class);
            assertEquals("8", topN.getText());
            assertEquals(SortDirection.DESCENDING, labelledControl(panel, "Direction for sitelinkCount",
                    JComboBox.class).getSelectedItem());
            var description = descendants(panel, JTextArea.class).findFirst().orElseThrow();
            assertEquals("Web description", description.getText());
            limit.setText("1");
            topN.setText("9");
            description.setText("Desktop description");
            var save = descendants(panel, JButton.class).filter(button -> "Save quiz".equals(button.getText()))
                    .findFirst().orElseThrow();
            save.addPropertyChangeListener("enabled", event -> {
                if (Boolean.TRUE.equals(event.getNewValue())) completed.countDown();
            });
            save.doClick();
        });
        assertTrue(completed.await(10, TimeUnit.SECONDS));

        var reopened = quizzes.definitions("Painting").getFirst();
        assertEquals("Desktop description", reopened.description());
        assertEquals(Map.of("works.image", 1), reopened.promptLimits());
        assertEquals(new QuizTopN(ranked, 9), reopened.topN());
        assertEquals(original.size(), reopened.size());
        assertEquals(original.queryFields(), reopened.queryFields());
        assertEquals(original.answerFields(), reopened.answerFields());
    }

    @Test void quizAppReopensAndEditsAnAbcdQuizWithMoreThanFiftyQuestions(@TempDir Path directory)
            throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var domain = new ReflectionDomain(List.of(
                new Person("Ari", "Architect"), new Person("Bela", "Baker"),
                new Person("Casey", "Carpenter"), new Person("Dee", "Designer")));
        var quizzes = SavedQuizzes.forDomain(storage, "People", domain);
        var original = new SavedQuizzes.Definition("Occupations", "", "Person", QuizMode.ABCD, "",
                List.of("occupation"), List.of("@view:display"), 60, List.of(), List.of(), null,
                false, false, null, null, Map.of(), null, null);
        assertEquals(4, quizzes.save(new SavedQuizzes.SaveRequest("People", original, null)).count());

        var completed = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.savedQuizEditor(storage, "People", domain);
            var format = labelledControl(panel, "Quiz type", JComboBox.class);
            var list = SavedQuizzes.formats().stream().filter(item -> item.mode() == QuizMode.LIST)
                    .findFirst().orElseThrow();
            format.setSelectedItem(list);
            assertEquals(list.max(), ((SpinnerNumberModel) labelledControl(panel, "Questions", JSpinner.class)
                    .getModel()).getMaximum());

            var picker = labelledControl(panel, "Saved quiz", JComboBox.class);
            picker.setSelectedIndex(1);
            var questions = labelledControl(panel, "Questions", JSpinner.class);
            assertEquals(60, questions.getValue());
            assertNull(((SpinnerNumberModel) questions.getModel()).getMaximum());
            ((JSpinner.DefaultEditor) questions.getEditor()).getTextField().setText("75");
            var save = descendants(panel, JButton.class).filter(button -> "Save quiz".equals(button.getText()))
                    .findFirst().orElseThrow();
            save.addPropertyChangeListener("enabled", event -> {
                if (Boolean.TRUE.equals(event.getNewValue())) completed.countDown();
            });
            save.doClick();
        });
        assertTrue(completed.await(10, TimeUnit.SECONDS));
        assertEquals(75, quizzes.definitions("People").getFirst().size());
    }

    @Test void quizAppEditsAndSavesTheSortOfAnOrderingQuiz(@TempDir Path directory) throws Exception {
        var storage = DomainStorage.in(directory.toFile());
        var model = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/painting/painting.model.json").toFile());
        var painters = java.util.stream.IntStream.rangeClosed(1, 6).mapToObj(index -> {
            var painter = new WikidataDynamicObject("Q" + index, "Painter " + index);
            painter.type("Painter");
            painter.put("dateOfBirth", new FlexibleDate(1600 + index / 2));
            painter.put("sitelinkCount", index);
            return painter;
        }).toList();
        var domain = ProductCompiler.compile(model, painters);
        var quizzes = SavedQuizzes.forDomain(storage, "Painting", domain);
        var original = ViewableJson.mapper().readValue("""
                {"name":"Birth dates","className":"Painter","mode":"ORDERING",
                 "queryFields":["@view:display"],"size":1,
                 "ordering":{"sort":[{"field":"dateOfBirth","direction":"ASCENDING"},
                                     {"field":"sitelinkCount","direction":"DESCENDING"}],"cardsPerRound":6}}
                """, SavedQuizzes.Definition.class);
        quizzes.save(new SavedQuizzes.SaveRequest("Painting", original, null));

        var completed = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.savedQuizEditor(storage, "Painting", domain);
            labelledControl(panel, "Saved quiz", JComboBox.class).setSelectedIndex(1);
            assertEquals(6, labelledControl(panel, "Cards per round", JSpinner.class).getValue());
            assertEquals(1, labelledControl(panel, "Rounds", JSpinner.class).getValue());
            assertTrue(descendants(panel, SortConfigEditor.class)
                    .anyMatch(picker -> picker.selectedFieldPaths().contains(FieldPath.parse("dateOfBirth"))));
            var direction = labelledControl(panel, "Direction for dateOfBirth", JComboBox.class);
            assertEquals(SortDirection.ASCENDING, direction.getSelectedItem());
            direction.setSelectedItem(SortDirection.DESCENDING);
            java.util.function.Function<String, JButton> move = name -> descendants(panel, JButton.class)
                    .filter(button -> name.equals(button.getAccessibleContext().getAccessibleName()))
                    .findFirst().orElseThrow();
            assertFalse(move.apply("Move dateOfBirth up").isEnabled());
            assertFalse(move.apply("Move sitelinkCount down").isEnabled());
            move.apply("Move sitelinkCount up").doClick();
            assertTrue(move.apply("Move sitelinkCount down").isEnabled());
            move.apply("Move sitelinkCount down").doClick();
            move.apply("Move dateOfBirth down").doClick();
            assertTrue(descendants(panel, JButton.class)
                    .anyMatch(button -> button.isVisible() && "Play saved quiz".equals(button.getText())));
            var save = descendants(panel, JButton.class)
                    .filter(button -> "Save quiz".equals(button.getText())).findFirst().orElseThrow();
            save.addPropertyChangeListener("enabled", event -> {
                if (Boolean.TRUE.equals(event.getNewValue())) completed.countDown();
            });
            save.doClick();
        });
        assertTrue(completed.await(10, TimeUnit.SECONDS));
        var saved = quizzes.definitions("Painting").getFirst();
        assertEquals(new OrderingSettings(List.of(new QuizSort.Field("sitelinkCount", SortDirection.DESCENDING),
                new QuizSort.Field("dateOfBirth", SortDirection.DESCENDING)), 6), saved.ordering());
        assertNull(saved.topN());
        assertEquals(6, quizzes.playOrdering("Painting", saved).rounds().getFirst().size());
    }

    private static <T> T labelledControl(Container panel, String label, Class<T> control) {
        return descendants(panel, JLabel.class).filter(candidate -> label.equals(candidate.getText()))
                .map(JLabel::getLabelFor).filter(control::isInstance).map(control::cast).findFirst().orElseThrow();
    }

    @Test void quizPickerSelectsCurrencyKeysAndKeepsDetailsWithTheirOwnKey() throws Exception {
        var model = new GeneratedProjectModelStore().load(Path.of("../data/wikidata/countries/countries.model.json").toFile());
        var country = new WikidataDynamicObject("Q142", "Test country");
        country.type("Country");
        var euro = new WikidataDynamicObject("Q4916", "Euro");
        euro.type("Currency");
        var rand = new WikidataDynamicObject("Q181907", "Rand");
        rand.type("Currency");
        var first = new WikidataDynamicObject("euro-details", "Euro details");
        first.type("CurrencyDetails");
        first.put("status", List.of("de jure"));
        var second = new WikidataDynamicObject("rand-details", "Rand details");
        second.type("CurrencyDetails");
        second.put("status", List.of("de facto"));
        var map = new LinkedHashMap<Viewable, Viewable>();
        map.put(euro, first);
        map.put(rand, second);
        country.put("currencies", map);
        var domain = ProductCompiler.compile(model, List.of(country, euro, rand, first, second));
        var card = domain.instancesOf("Country").iterator().next();
        var extractor = new ViewableKeyExtractor();
        extractor.setSchemas(value -> domain.fieldSchema(value.typeName()), domain::fieldSchema);
        var keyPath = FieldPath.of("currencies", TypedMapEntries.KEY);
        var status = FieldPath.of("currencies", "status");
        assertEquals(List.of(euro, rand), extractor.value(card, keyPath));

        SwingUtilities.invokeAndWait(() -> {
            for (Viewable sample : Arrays.asList(card, null)) {
                var controls = new objectview.search.SearchPanel(card.getClass(), sample,
                        null, List.of(), domain.fieldTypes("Country"));
                for (var settings : List.of(controls.viewEditor(), controls.searchEditor(), controls.sortEditor())) {
                    settings.uncheckFieldPath(keyPath);
                    assertTrue(settings.checkFieldPath(keyPath), "View, Search and Sort offer Currency");
                    var config = settings.getConfig();
                    assertTrue(config.getFieldConfig("currencies").hasField(TypedMapEntries.KEY));
                    assertTrue(extractor.paths(card, config).contains(keyPath),
                            () -> "Selected value paths: " + extractor.paths(card, config));
                }
            }
            var editor = QuizFactory.fieldEditor(domain, "Country", true);
            editor.uncheckFieldPath(FieldPath.of(ViewableContractFieldSet.DISPLAY_KEY));
            assertTrue(editor.checkFieldPath(keyPath.parent()));
            assertTrue(editor.checkFieldPath(keyPath));
            var selected = editor.getConfig();
            assertEquals(List.of(keyPath), extractor.paths(card, selected));
            assertEquals(List.of(List.of("Euro"), List.of("Rand")), extractor.combinations(card, selected));
            var content = extractor.contentObject(card, selected, List.of(keyPath), List.of("Euro"));
            var projection = (List<?>) FieldSet.of(content.object()).read("currencies");
            assertEquals(List.of(euro, rand), projection.stream().map(Viewable.class::cast)
                    .map(entry -> FieldSet.of(entry).read(TypedMapEntries.KEY)).toList());
            assertTrue(projection.stream().map(Viewable.class::cast)
                    .allMatch(entry -> FieldSet.of(entry).read("status") == null));
            var answer = new QuizCardFactory(List.of()).create(content.object(), content.viewConfig(),
                    QuizCardRole.PAIR_ANSWER, List.of(), content.paths());
            for (String currency : List.of("Euro", "Rand")) {
                assertTrue(descendants(answer, JLabel.class).anyMatch(label -> currency.equals(label.getText()))
                        || descendants(answer, TextRow.class).anyMatch(row ->
                            row.matchesRenderedText(List.of(currency), true)), currency);
            }

            assertTrue(editor.checkFieldPath(status));
            assertEquals(List.of(List.of("Euro", "de jure"), List.of("Rand", "de facto")),
                    extractor.combinations(card, List.of(keyPath, status)));
        });
    }

    @Test void savedGroupTemplatesSupplyTheSameScopesToQuizAppAndTheWebServer() throws Exception {
        var storage = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        var expected = new LinkedHashMap<String, Map<String, Integer>>();
        for (var entry : Map.of("Countries", "Country", "Languages", "Language").entrySet()) {
            var name = entry.getKey();
            var type = entry.getValue();
            assumeTrue(storage.snapshotFile(name).isFile(), "The local saved project is not checked in");
            var domain = DomainCatalog.open(storage.snapshotFile(name), storage.modelFile(name), storage);
            var quiz = QuizFactory.sourceFor(domain, type);
            assertTrue(quiz.configuredGrouping());
            var groups = new LinkedHashMap<String, Integer>();
            collectGroups(quiz.root(), groups);
            if (name.equals("Countries")) assertEquals(193, groups.get("UN members"));
            else assertTrue(groups.get("Indo-European") > 2, "members roll up from the child families");
            expected.put(name + ":" + type, groups);
            domains.put(name, DomainModelSource.register(store, name, domain));
        }
        var server = new ViewableHttpServer(store).domains(domains);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.port();
            for (var entry : expected.entrySet()) {
                var type = URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8);
                var uri = URI.create(base + "/api/groups?type=" + type);
                var reply = http.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, reply.statusCode(), reply.body());
                var tree = ViewableJson.mapper().readTree(reply.body());
                var groups = new LinkedHashMap<String, Integer>();
                collectGroups(tree, groups);
                assertEquals(entry.getValue(), groups);
                if (entry.getKey().equals("Languages:Language")) {
                    var description = tree.findValues("ref").stream()
                            .filter(ref -> "Indo-European".equals(ref.path("name").asText()))
                            .findFirst().orElseThrow();
                    assertEquals("Languages:LanguageFamily", description.path("type").asText());
                    var card = URI.create(base + "/api/viewable/Languages:LanguageFamily/" + description.path("id").asText());
                    var detail = http.send(HttpRequest.newBuilder(card).GET().build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(200, detail.statusCode(), detail.body());
                    assertEquals("Indo-European", ViewableJson.mapper().readTree(detail.body()).path("name").asText());
                }
            }
        } finally {
            server.stop();
        }
    }

    private static void collectGroups(ViewableGroup<?> group, Map<String, Integer> result) {
        result.put(group.getFullName(), (int) group.getMembers().stream().map(Viewable::getIdentifier).distinct().count());
        group.getChildren().forEach(child -> collectGroups(child, result));
    }

    private static void collectGroups(JsonNode group, Map<String, Integer> result) {
        result.put(group.path("fullName").asText(), group.path("count").asInt());
        group.path("children").forEach(child -> collectGroups(child, result));
    }

    static final class Person extends ViewableAdapter {
        final String label;
        final String occupation;
        Person(String label, String occupation) {
            this.label = label;
            this.occupation = occupation;
        }
        @Override public String getIdentifier() { return label; }
        @Override public String getDisplayName() { return label; }
    }

    static final class Office extends ViewableAdapter {
        final String label;
        final int holderCount;
        Office(String label, int holderCount) {
            this.label = label;
            this.holderCount = holderCount;
        }
        @Override public String getIdentifier() { return label; }
        @Override public String getDisplayName() { return label; }
    }

    static final class RelatedPerson extends ViewableAdapter {
        final String label;
        final String biography;
        @Role(FieldRole.PROVENANCE) @Label("Accepted source")
        final String evidence = "Saved archive record";
        @Inline RelatedPerson spouse;
        RelatedPerson(String label, String biography) {
            this.label = label;
            this.biography = biography;
        }
        @Override public String getIdentifier() { return label; }
        @Override public String getDisplayName() { return label; }
    }

    @Test void selectedClassDrivesInstancesGroupAndDynamicFieldRows() {
        Person person = new Person("Charles", "king");
        Office office = new Office("Apostolic King of Hungary", 53);
        domain.group.ViewableGroup offices = new domain.group.ViewableGroup("Offices");
        offices.addMember(office, false);
        DomainModel domain = domain(List.of(person, office), offices);

        assertEquals(List.of(
                        new QuizInputs.QuizClass("Person", 1),
                        new QuizInputs.QuizClass("Office", 1)),
                QuizInputs.classes(domain));

        QuizFactory.QuizSource people = QuizFactory.sourceFor(domain, "Person");
        assertEquals(List.of(person), people.instances());
        assertEquals(List.of(person), people.viewables().values().stream().toList());
        assertFalse(people.configuredGrouping());
        assertEquals("All Person", people.root().getDisplayName());
        assertEquals("Categorize is unavailable: class \"Person\" has no saved group root.",
                QuizFactory.quizTypeUnavailableReason(
                        QuizAnswerType.CATEGORIZE, "Person", false));
        assertNull(QuizFactory.quizTypeUnavailableReason(
                QuizAnswerType.ABCD, "Person", false));

        QuizFactory.QuizSource officeSource = QuizFactory.sourceFor(domain, "Office");
        assertEquals(List.of(office), officeSource.instances());
        assertTrue(officeSource.configuredGrouping());
        assertSame(offices, officeSource.root());

        var editor = QuizFactory.fieldEditor(domain, "Office", false);
        assertEquals(List.of(FieldPath.of("@view:display"),
                        FieldPath.of("label"), FieldPath.of("holderCount")),
                editor.selectedFieldPaths());
        var queryConfig = editor.getConfig();
        assertFalse(queryConfig.isThumb());
        assertNull(queryConfig.getCls(),
                "saved-domain field configs do not depend on a generated Java class");
        assertEquals(List.of(List.of(
                        "Apostolic King of Hungary",
                        "Apostolic King of Hungary",
                        53)),
                new ViewableKeyExtractor().combinations(office, queryConfig));
        assertTrue(QuizFactory.fieldEditor(domain, "Office", true)
                .getConfig().isThumb());
    }

    @Test void anUndeclaredClassCannotBeOpenedAsAQuizSource() {
        DomainModel domain = domain(
                List.of(new Person("Charles", "king"), new Office("Office", 1)),
                null);

        assertThrows(IllegalArgumentException.class,
                () -> QuizFactory.sourceFor(domain, "Name"));
    }

    @Test void theClassListOffersUnpublishedAndInheritedClassesWithoutPublishingThem() throws Exception {
        Person person = new Person("Charles", "king");
        Office office = new Office("Office", 1);
        DomainModel domain = new DelegatingDomainModel(new ReflectionDomain(List.of(person, office))) {
            @Override public List<String> quizInputTypes() {
                return List.of("Person", "Office", "Record", "Empty");
            }
            @Override public List<String> servedTypes() { return List.of("Person"); }
            @Override public String baseType(String type) {
                return "Person".equals(type) || "Office".equals(type) ? "Record" : null;
            }
        };
        assertEquals(List.of(new QuizInputs.QuizClass("Person", 1),
                new QuizInputs.QuizClass("Office", 1), new QuizInputs.QuizClass("Record", 2)),
                QuizInputs.classes(domain));
        assertEquals(List.of(person, office), QuizFactory.sourceFor(domain, "Record").instances());
        assertEquals(List.of("Person"), domain.servedTypes());

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.domainSetupPanel(domain);
            assertTrue(panel.getComponent(0) instanceof javax.swing.JPanel);
            var header = (javax.swing.JPanel) panel.getComponent(0);
            var list = (javax.swing.JComboBox<?>) header.getComponent(1);
            assertEquals("quiz.inputClass", list.getName());
            assertEquals(3, list.getItemCount(), "empty classes are omitted from the picker");
            assertEquals("All Person", quizGroupRoot(panel).getDisplayName());
            list.setSelectedIndex(1);
            assertEquals("All Office", quizGroupRoot(panel).getDisplayName());
            list.setSelectedIndex(2);
            assertEquals(java.util.Set.of(person, office),
                    java.util.Set.copyOf(quizGroupRoot(panel).getMembers()));
        });
    }

    @Test void populatedHelpersAndGraphAnnotationsDoNotBecomeQuizInputs() {
        var project = new domain.config.GeneratedProjectModel();
        project.rootClass().className("PublicAdmission");
        var helper = new domain.config.GeneratedClassModel("Details");
        helper.excludeFromQuiz(true);
        project.addClass(helper);
        var graph = new domain.config.GeneratedClassModel("Scan");
        graph.classKind(domain.config.ClassKind.GRAPH);
        project.addClass(graph);
        var base = new domain.config.GeneratedClassModel("MembershipRole");
        base.excludeFromQuiz(true);
        project.addClass(base);
        project.rootClass().baseClassName(base.className());

        var member = typed("Q1", "PublicAdmission");
        var detail = typed("detail:1", "Details");
        var annotation = typed("scan:1", "Scan");
        var pool = new java.util.ArrayList<>(List.of(member, detail, annotation));
        var copy = project.copy();
        var loaded = domain.compile.transform.ProductCompiler.compile(copy, pool);
        assertEquals(List.of(new QuizInputs.QuizClass("PublicAdmission", 1)),
                QuizInputs.classes(loaded), "eligibility follows role and configuration, not names");
        assertEquals(List.of(detail), loaded.instancesOf("Details"));
        assertEquals(List.of(member), loaded.instancesOf("MembershipRole"));
        assertThrows(IllegalArgumentException.class, () -> QuizFactory.sourceFor(loaded, "Details"));
        assertThrows(IllegalArgumentException.class, () -> QuizFactory.sourceFor(loaded, "Scan"));
    }

    private static domain.runtime.WikidataDynamicObject typed(String id, String type) {
        var value = new domain.runtime.WikidataDynamicObject(id, id);
        value.type(type);
        value.directClasses(java.util.Set.of(type));
        return value;
    }

    @Test void theSelectedClassUsesCompatibleBaseGroupsWithoutTakingOtherSubclassesMembers() {
        Person person = new Person("Charles", "king");
        Office office = new Office("Office", 1);
        var root = new domain.transform.EditableGroup("All Record");
        var categories = new domain.transform.EditableGroup("Categories");
        var mixed = new domain.transform.EditableGroup("Mixed");
        mixed.replaceMembers(List.of(person, office));
        var officeOnly = new domain.transform.EditableGroup("Offices only");
        officeOnly.replaceMembers(List.of(office));
        categories.addGroup(mixed);
        categories.addGroup(officeOnly);
        categories.replaceMembers(List.of(person, office));
        root.addGroup(categories);
        root.replaceMembers(List.of(person, office));
        var ownRoot = new domain.transform.EditableGroup("People");
        ownRoot.replaceMembers(List.of(person));

        DomainModel domain = new DelegatingDomainModel(new ReflectionDomain(List.of(person, office))) {
            @Override public String baseType(String type) {
                return "Person".equals(type) || "Office".equals(type) ? "Record" : null;
            }
            @Override public List<DomainGroupRoot> groupRootBindings() {
                return List.of(new DomainGroupRoot("Record", root),
                        new DomainGroupRoot("Person", ownRoot));
            }
        };

        var source = QuizFactory.sourceFor(domain, "Person");
        assertTrue(source.configuredGrouping());
        assertSame(ownRoot, source.root().getChild("People"));
        var projected = source.root().getChild("Categories");
        assertEquals(List.of(person), projected.getMembers());
        assertEquals(List.of(person), projected.getChild("Mixed").getMembers());
        assertNull(projected.getChild("Offices only"));
        assertEquals(List.of(person, office), mixed.getMembers(),
                "a projection must not edit the saved group");
    }

    private static objectview.group.ViewableGroup<?> quizGroupRoot(java.awt.Container panel) {
        for (var component : panel.getComponents()) {
            if (component instanceof objectview.render.GroupView group) return group.getRootGroup();
            if (component instanceof java.awt.Container child) {
                var found = quizGroupRoot(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test void onlyQuizKindsWithIndependentSidesRequireDisjointFields() {
        assertTrue(QuizAnswerType.LIST.requiresDisjointQuestionAndAnswerFields());
        assertTrue(QuizAnswerType.ABCD.requiresDisjointQuestionAndAnswerFields());
        assertTrue(QuizAnswerType.PAIRING.requiresDisjointQuestionAndAnswerFields());
        assertFalse(QuizAnswerType.CATEGORIZE.requiresDisjointQuestionAndAnswerFields());
        assertFalse(QuizAnswerType.SIXDEGREES.requiresDisjointQuestionAndAnswerFields());

        List<FieldPath> name = List.of(FieldPath.of("name"));
        assertEquals(
                "Question and answer fields must be disjoint. Used on both sides: name.",
                QuizFactory.fieldSelectionProblem(QuizAnswerType.ABCD, name, name));
        assertNull(QuizFactory.fieldSelectionProblem(
                QuizAnswerType.CATEGORIZE, name, name));
        assertNull(QuizFactory.fieldSelectionProblem(
                QuizAnswerType.SIXDEGREES, name, name));
    }

    @Test void aSelectedReferenceDoesNotSelectAnyChildField() {
        RelatedPerson spouse = new RelatedPerson("Bob", "A long nested value");
        RelatedPerson person = new RelatedPerson("Alice", "Another biography");
        person.spouse = spouse;
        ReflectionDomain domain = new ReflectionDomain(List.of(person, spouse));

        var editor = QuizFactory.fieldEditor(domain, "RelatedPerson", false);
        List<FieldPath> selected = new ViewableKeyExtractor()
                .paths(person, editor.getConfig());

        assertFalse(selected.contains(FieldPath.parse("spouse.@view:display")), selected::toString);
        assertFalse(selected.contains(FieldPath.parse("spouse.biography")), selected::toString);
    }

    @Test void bothQuizFieldPickersHideProvenanceAtEveryLevel() throws Exception {
        var person = marriedPerson();
        var domain = new ReflectionDomain(List.of(person, person.spouse));
        SwingUtilities.invokeAndWait(() -> {
            for (boolean answer : List.of(false, true)) {
                var editor = QuizFactory.fieldEditor(domain, "RelatedPerson", answer);
                assertFalse(editor.getConfig().getFields().containsKey("evidence"));
                for (String prefix : List.of("", "spouse.")) {
                    editor.setSelectedPath(FieldPath.parse(prefix + "evidence"));
                    assertNull(editor.selectedPath());
                    var biography = FieldPath.parse(prefix + "biography");
                    editor.setSelectedPath(biography);
                    assertEquals(biography, editor.selectedPath());
                }
            }
        });

        var store = new ViewableStore();
        DomainModelSource.register(store, "Fixture", domain);
        var server = new ViewableHttpServer(store);
        server.start(0);
        try (var http = HttpClient.newHttpClient()) {
            for (String nested : List.of("", "&path=spouse")) {
                var url = URI.create("http://127.0.0.1:" + server.port()
                        + "/api/fields?type=Fixture:RelatedPerson" + nested);
                var response = http.send(HttpRequest.newBuilder(url).build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode(), response::body);
                var names = ViewableJson.mapper().readTree(response.body()).findValuesAsText("name");
                assertTrue(names.contains("biography"), names::toString);
                assertFalse(names.contains("evidence"), names::toString);
            }
        } finally {
            server.stop();
        }
        assertTrue(ViewableJson.of(person).fields().stream().anyMatch(field -> field.name().equals("evidence")),
                "provenance is still available on the ordinary card");
    }

    /** An answer starts as the instance's display name alone; the question side
     *  starts with every field. */
    @Test void anAnswerStartsWithOnlyTheDisplayName() {
        RelatedPerson person = new RelatedPerson("Alice", "A biography");
        ReflectionDomain domain = new ReflectionDomain(List.of(person));

        List<FieldPath> answer = QuizFactory.fieldEditor(
                domain, "RelatedPerson", true).selectedFieldPaths();
        List<FieldPath> question = QuizFactory.fieldEditor(
                domain, "RelatedPerson", false).selectedFieldPaths();

        assertEquals(List.of(FieldPath.parse("@view:display")), answer);
        assertTrue(question.contains(FieldPath.parse("biography")), question::toString);
        assertTrue(question.contains(FieldPath.parse("@view:display")), question::toString);
    }

    /** Ticking a field on one side unticks it on the other, visibly, and only there. */
    @Test void aFieldTickedOnOneSideIsUntickedOnTheOther() {
        RelatedPerson person = new RelatedPerson("Alice", "A biography");
        ReflectionDomain domain = new ReflectionDomain(List.of(person));
        var question = QuizFactory.fieldEditor(domain, "RelatedPerson", false);
        var answer = QuizFactory.fieldEditor(domain, "RelatedPerson", true);
        int[] questionChanges = {0};
        question.setChangeListener(() -> questionChanges[0]++);

        List<FieldPath> unticked = QuizFactory.keepDisjoint(answer, question);

        assertEquals(List.of(FieldPath.parse("@view:display")), unticked);
        assertFalse(question.selectedFieldPaths().contains(FieldPath.parse("@view:display")));
        assertTrue(question.selectedFieldPaths().contains(FieldPath.parse("biography")),
                "a field ticked only on the question side stays");
        assertEquals(List.of(FieldPath.parse("@view:display")), answer.selectedFieldPaths(),
                "the side just ticked is not changed");
        assertTrue(questionChanges[0] > 0, "the untick is announced like a click");
        assertEquals(List.of(), QuizFactory.keepDisjoint(answer, question),
                "nothing left to resolve");
    }

    @Test void bulkSelectionMovesEveryOverlapToTheSideEditedInQuizSetup() throws Exception {
        var domain = new ReflectionDomain(List.of(new Person("Charles", "king")));
        SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.domainSetupPanel(domain);
            var editors = descendants(panel, ViewConfigEditor.class).toList();
            assertEquals(2, editors.size());
            var query = editors.get(0);
            var answer = editors.get(1);
            var all = query.selectedFieldPaths();
            descendants(panel, JRadioButton.class).filter(radio -> "ABCD".equals(radio.getText()))
                    .findFirst().orElseThrow().doClick(0);

            clickFieldButton(answer, "Select all shown");
            assertEquals(all, answer.selectedFieldPaths());
            assertTrue(query.selectedFieldPaths().isEmpty());

            clickFieldButton(query, "Select all shown");
            assertEquals(all, query.selectedFieldPaths());
            assertTrue(answer.selectedFieldPaths().isEmpty());

            clickFieldButton(query, "Deselect all shown");
            assertTrue(query.selectedFieldPaths().isEmpty());
        });
    }

    @Test void instanceBrowserShowsSharedDisplayChoicesAndGivesTheGroupTreeRoom() throws Exception {
        var domain = new ReflectionDomain(List.of(new Person("Charles", "king")));
        SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.domainSetupPanel(domain);
            panel.setSize(1400, 900);
            layout(panel);

            var browser = descendants(panel, GroupView.class).findFirst().orElseThrow();
            int outlineWidth = browser.getTreeScrollPane().getWidth();
            assertTrue(outlineWidth >= 200, "Group tree width: " + outlineWidth);
            var search = descendants(panel, MultiSearchBar.class).findFirst().orElseThrow();
            var choices = descendants(search, JCheckBox.class).toList();
            assertTrue(choices.stream().map(JCheckBox::getText).toList().containsAll(List.of(
                    "Show empty fields", "Show image thumbnails", "Top-level captions only", "Show source fields")));
            var empty = choices.stream().filter(choice -> "Show empty fields".equals(choice.getText()))
                    .findFirst().orElseThrow();
            assertFalse(empty.isSelected());
            empty.doClick(0);
            assertEquals(Boolean.TRUE, search.selectedNavigator().viewEditor().emptyFieldsVisibleChoice());
        });
    }

    @Test void theSixDegreesSetupOffersMoveSelectionWithItsConnectionFields() throws Exception {
        var domain = new ReflectionDomain(List.of(new Person("Charles", "king")));
        SwingUtilities.invokeAndWait(() -> {
            var panel = QuizFactory.domainSetupPanel(domain);
            descendants(panel, JRadioButton.class).filter(radio -> "Six Degrees".equals(radio.getText()))
                    .findFirst().orElseThrow().doClick(0);
            var picker = descendants(panel, JLabel.class).filter(label -> "Move selection".equals(label.getText()))
                    .map(JLabel::getLabelFor).map(JComboBox.class::cast).findFirst().orElseThrow();
            assertEquals(List.of(MoveMode.FREE, MoveMode.ABCD, MoveMode.LIST),
                    java.util.stream.IntStream.range(0, picker.getItemCount()).mapToObj(picker::getItemAt).toList());
        });
    }

    private static void layout(Container panel) {
        panel.doLayout();
        for (Component component : panel.getComponents()) {
            if (component instanceof Container child) layout(child);
        }
    }

    private static void clickFieldButton(ViewConfigEditor editor, String label) {
        descendants(editor, JButton.class).filter(button -> label.equals(button.getText()))
                .findFirst().orElseThrow().doClick(0);
    }

    private static <T> Stream<T> descendants(Container root, Class<T> type) {
        return Arrays.stream(root.getComponents()).flatMap(component -> {
            Stream<T> current = type.isInstance(component) ? Stream.of(type.cast(component)) : Stream.empty();
            return component instanceof Container child ? Stream.concat(current, descendants(child, type)) : current;
        });
    }

    /** Removing the last overlapping child does not remove its independently selected
     * object-field caption. It still contributes no quiz value path. */
    @Test void aReferenceLeftWithNothingTickedRemainsCaptionOnly() {
        RelatedPerson person = marriedPerson();
        ReflectionDomain domain = new ReflectionDomain(List.of(person, person.spouse));
        var question = QuizFactory.fieldEditor(domain, "RelatedPerson", false);
        var answer = QuizFactory.fieldEditor(domain, "RelatedPerson", false);

        QuizFactory.keepDisjoint(answer, question);

        List<FieldPath> left = new ViewableKeyExtractor().paths(person, question.getConfig());
        assertTrue(left.stream().noneMatch(path -> path.first().equals("spouse")),
                left::toString);
        assertTrue(question.selectedFieldPaths().contains(FieldPath.parse("spouse")));
    }

    /** A caption-only object selection on the answer side conflicts with none of the
     * explicitly selected nested values on the question side. */
    @Test void captionOnlyReferenceDoesNotConflictWithNestedFields() {
        RelatedPerson person = marriedPerson();
        ReflectionDomain domain = new ReflectionDomain(List.of(person, person.spouse));
        ViewConfig spouse = new ViewConfig();
        spouse.setAllFields(false);
        spouse.addField("@view:display", ViewConfig.leaf());
        spouse.addField("biography", ViewConfig.leaf());
        ViewConfig config = new ViewConfig();
        config.setAllFields(false);
        config.addField("label", ViewConfig.leaf());
        config.addField("spouse", spouse);
        var question = new objectview.viewconfig.ViewConfigEditor(config, true, person);
        question.setConfigRows(config, person, domain.fieldTypes("RelatedPerson"),
                domain.structuralFields("RelatedPerson"));
        var answer = QuizFactory.fieldEditor(domain, "RelatedPerson", false);

        QuizFactory.keepDisjoint(answer, question);

        List<FieldPath> left = new ViewableKeyExtractor().paths(person, question.getConfig());
        assertTrue(left.contains(FieldPath.parse("spouse.biography")), left::toString);
        assertTrue(left.contains(FieldPath.parse("spouse.@view:display")), left::toString);
    }

    private static RelatedPerson marriedPerson() {
        RelatedPerson spouse = new RelatedPerson("Bob", "A long nested value");
        RelatedPerson person = new RelatedPerson("Alice", "Another biography");
        person.spouse = spouse;
        return person;
    }

    private static DomainModel domain(
            List<? extends Viewable> values,
            domain.group.ViewableGroup offices) {
        ReflectionDomain reflected = new ReflectionDomain(values);
        return new DelegatingDomainModel(reflected) {
            @Override public List<String> servedTypes() {
                return List.of("Person", "Office");
            }

            @Override public List<DomainGroupRoot> groupRootBindings() {
                return offices == null ? List.of()
                        : List.of(new DomainGroupRoot("Office", offices));
            }
        };
    }
}
