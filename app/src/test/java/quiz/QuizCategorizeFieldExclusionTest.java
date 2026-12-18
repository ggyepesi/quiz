package quiz;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.build.ProjectBuild;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.TransformEngine;
import domain.config.GeneratedProjectModelStore;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;
import objectview.plan.TypeShape;
import objectview.render.TextBlock;
import objectview.viewconfig.DomainGroupRoot;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.group.ViewableGroup;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.EditableGroup;
import domain.transform.FacetGroup;
import domain.transform.app.DomainCatalog;
import domain.transform.app.ViewableToWdo;
import domain.transform.ui.ReflectionDomain;
import quiz.ui.QuizCardFactory;
import quiz.ui.QuizCardRole;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class QuizCategorizeFieldExclusionTest {

    private static final class Team extends ViewableAdapter {
        String league = "NHL";
        String city = "Budapest";
        @Override public String getIdentifier() { return city; }
        @Override public String getDisplayName() { return city; }
    }

    @Test void categorizeOffersEveryQuestionFieldExceptItsFacetField() {
        FacetGroup leagues = new FacetGroup("Leagues", "Team", "league");

        assertEquals(Set.of(FieldPath.of("league")),
                QuizFactory.categorizeExcludedFields(
                        QuizAnswerType.CATEGORIZE, leagues));
        assertTrue(QuizFactory.categorizeExcludedFields(
                QuizAnswerType.ABCD, leagues).isEmpty());
        assertTrue(QuizFactory.categorizeExcludedFields(
                QuizAnswerType.CATEGORIZE, new ViewableGroup("Manual")).isEmpty());
    }

    @Test void directCategorizeConstructionCannotPutTheAnswerOnTheQuestionCard() {
        ViewConfig all = ViewConfig.of(Team.class);
        FacetGroup leagues = new FacetGroup("Leagues", "Team", "league");

        ViewConfig questions = QuizCategorize.withoutCategoryField(all, leagues);

        assertFalse(questions.isAllFields());
        assertFalse(questions.hasField("league"));
        assertTrue(questions.hasField("city"));
    }

    @Test void categorizeShowsEveryAssignmentWithoutCountingCorrectTrials() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless());
        var hockey = new Team();
        var football = new Team();
        football.city = "Boston";
        var categories = new ViewableGroup("Leagues");
        categories.getOrCreateChild("Hockey").addMember(hockey, false);
        categories.getOrCreateChild("Football").addMember(football, false);
        var ref = new java.util.concurrent.atomic.AtomicReference<QuizCategorize>();
        SwingUtilities.invokeAndWait(() -> ref.set(new QuizCategorize(ViewConfig.of(Team.class), categories,
                Map.of(hockey.city, hockey, football.city, football), true)));
        var quiz = ref.get();
        try {
            assertNull(quiz.prepareQuiz());
            quiz.run();
            SwingUtilities.invokeAndWait(() -> {
                var buttons = descendants(quiz.frame).filter(JButton.class::isInstance)
                        .map(JButton.class::cast).toList();
                var finish = buttons.stream().filter(button -> "Finish".equals(button.getText())).findFirst().orElseThrow();
                assertFalse(finish.isEnabled());
                buttons.stream().filter(button -> "Show answer".equals(button.getText())).findFirst().orElseThrow().doClick(0);
                assertTrue(finish.isEnabled());
                assertEquals(0, quiz.getTotalTrials());
                var labels = descendants(quiz.frame).filter(JLabel.class::isInstance).map(JLabel.class::cast)
                        .map(JLabel::getText).toList();
                assertTrue(labels.containsAll(List.of("✓ Hockey", "✓ Football")));
            });
        } finally {
            SwingUtilities.invokeAndWait(quiz.frame::dispose);
        }
    }

    @Test void aSavedLeagueFacetHidesTheLeagueInTheEditorAndOnTheQuestionCard(@TempDir Path dir)
            throws Exception {
        Team hockey = new Team();
        Team football = new Team();
        football.city = "Boston";
        football.league = "NFL";
        var original = new ReflectionDomain(List.of(hockey, football));
        var root = new EditableGroup("All Team");
        root.replaceMembers(original.instances());
        var facet = new FacetGroup("League", "Team", "league");
        root.addGroup(facet);
        root.reproduceDescendants();
        var converted = ViewableToWdo.convertDomain(original.memberRoots(),
                List.of(new DomainGroupRoot("Team", root)), original);
        var snapshot = dir.resolve("teams.snapshot.json").toFile();
        var group = converted.groupRootBindings().getFirst();
        new WikidataDynamicObjectJsonStore().saveWithGroupRootBindings(
                converted.memberRoots(), List.of(new WikidataDynamicObjectJsonStore.GroupRootBinding(
                        group.memberType(), group.root())), snapshot, original);
        var loaded = DomainCatalog.open(snapshot, new File(""), DomainStorage.in(dir.toFile()));
        assertEquals(List.of(new QuizInputs.QuizClass("Team", 2)), QuizInputs.classes(loaded),
                "snapshot group-storage classes are not quiz input classes");
        var source = QuizFactory.sourceFor(loaded, "Team");
        var savedFacet = source.root().getChildren().iterator().next();
        assertEquals(Set.of("NFL", "NHL"),
                savedFacet.getChildren().stream().map(bucket -> bucket.getDisplayName())
                        .collect(java.util.stream.Collectors.toSet()));

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var editor = QuizFactory.fieldEditor(loaded, "Team", false);
            var league = FieldPath.of("league");
            assertTrue(editor.selectedFieldPaths().contains(league));
            var selected = QuizFactory.categorizeExcludedFields(QuizAnswerType.CATEGORIZE, savedFacet);
            assertEquals(Set.of(league), selected);
            var question = source.instances().stream().filter(item -> "Budapest".equals(item.getIdentifier()))
                    .findFirst().orElseThrow();
            var factory = new QuizCardFactory(source.instances());
            factory.setSchemas(item -> loaded.fieldSchema("Team"), loaded::fieldSchema);
            assertTrue(containsLeague(factory.create(question, editor.getConfig(), QuizCardRole.PROMPT)));
            var config = QuizCategorize.withoutCategoryField(editor.getConfig(), savedFacet,
                    TypeShape.of(question, null, null));
            assertFalse(containsLeague(factory.create(question, config, QuizCardRole.PROMPT)));
            editor.setExcludedFieldPaths(selected);
            assertFalse(editor.selectedFieldPaths().contains(league));
        });
    }

    @Test void configuredSportsTeamsBuildsFromItsRosterAndCategoriesUseTheDeclaredLeagueField(
            @TempDir Path dir) throws Exception {
        var storage = DomainStorage.in(dir.toFile());
        var store = new GeneratedProjectModelStore();
        var model = store.load(Path.of("../data/wikidata/sportsteams/sportsteams.model.json").toFile());
        assertTrue(model.rootClass().seedQids().isEmpty());
        var roster = model.rootClass().populationSource();
        assertEquals("wikipedia", roster.providerId());
        assertEquals("table-column-population", roster.operationId());
        assertEquals("Team", roster.parameter("column"));
        assertEquals("League", roster.parameter("filterColumn"));
        assertEquals("NFL | NBA | MLB | NHL", roster.parameter("filterValues"));
        assertEquals(Set.of("Q1215884", "Q155223", "Q1163715", "Q1215892"),
                Set.copyOf(model.findClass("League").seedQids()));
        assertEquals(List.of("Generate project", "Save project"), ProjectBuild.plan(model, storage)
                .stream().map(ProjectBuild.Step::description).toList());
        assertFalse(CompiledPipelineRun.compile(PipelineRequest.generateDomain(model)).blocked());

        var nhl = entity("Q1215892", "National Hockey League", "League");
        var mlb = entity("Q1163715", "Major League Baseball", "League");
        var mammoth = entity("Q125520712", "Utah Mammoth", "SportTeam");
        var athletics = entity("Q504339", "Athletics", "SportTeam");
        mammoth.put("league", nhl);
        athletics.put("league", mlb);
        var pool = List.of(nhl, mlb, mammoth, athletics);
        var engine = new TransformEngine();
        ModelInverts.derive(model).forEach(invert -> engine.applyInvert(pool, invert));

        var modelFile = dir.resolve("sportsteams.model.json").toFile();
        var snapshot = dir.resolve("sportsteams.snapshot.json").toFile();
        store.save(model, modelFile);
        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(pool, snapshot, model);
        var loaded = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(List.of(new QuizInputs.QuizClass("SportTeam", 2)), QuizInputs.classes(loaded));

        var categories = QuizFactory.sourceFor(loaded, "SportTeam").root().getChildren().iterator().next();
        assertEquals(Map.of("Major League Baseball", List.of("Q504339"),
                        "National Hockey League", List.of("Q125520712")),
                categories.getChildren().stream().collect(Collectors.toMap(
                        group -> group.getDisplayName(), group -> group.getMembers().stream()
                                .map(member -> member.getIdentifier()).toList())));
        assertEquals(Set.of(FieldPath.of("league")),
                QuizFactory.categorizeExcludedFields(QuizAnswerType.CATEGORIZE, categories));
    }

    private static WikidataDynamicObject entity(String qid, String label, String type) {
        var entity = new WikidataDynamicObject(qid, label);
        entity.type(type);
        return entity;
    }

    private static boolean containsLeague(Component component) {
        if (component instanceof TextBlock text
                && text.hasMatchingRow(FieldPath.of("league"), List.of("nhl"), true)) return true;
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                if (containsLeague(child)) return true;
            }
        }
        return false;
    }

    private static Stream<Component> descendants(Container root) {
        return Arrays.stream(root.getComponents()).flatMap(child -> child instanceof Container nested
                ? Stream.concat(Stream.of(child), descendants(nested)) : Stream.of(child));
    }
}
