package quiz;

import com.fasterxml.jackson.databind.JsonNode;
import dataset.DomainStorage;
import domain.DelegatingDomainModel;
import domain.DomainModel;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;
import objectview.group.ViewableGroup;
import objectview.viewconfig.DomainGroupRoot;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;
import org.junit.jupiter.api.Test;
import quiz.data.ViewableKeyExtractor;
import domain.transform.ui.ReflectionDomain;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableJson;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;

import javax.swing.JButton;
import javax.swing.JRadioButton;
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
        RelatedPerson spouse;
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
                        new QuizFactory.QuizClass("Person", 1),
                        new QuizFactory.QuizClass("Office", 1)),
                QuizFactory.quizClasses(domain));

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
        assertEquals(List.of(new QuizFactory.QuizClass("Person", 1),
                new QuizFactory.QuizClass("Office", 1), new QuizFactory.QuizClass("Record", 2)),
                QuizFactory.quizClasses(domain));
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
        assertEquals(List.of(new QuizFactory.QuizClass("PublicAdmission", 1)),
                QuizFactory.quizClasses(loaded), "eligibility follows role and configuration, not names");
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
