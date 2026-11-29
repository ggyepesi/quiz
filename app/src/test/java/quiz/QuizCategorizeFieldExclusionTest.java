package quiz;

import dataset.DomainStorage;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;
import objectview.plan.TypeShape;
import objectview.render.TextBlock;
import objectview.viewconfig.DomainGroupRoot;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.group.ViewableGroup;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.EditableGroup;
import domain.transform.FacetGroup;
import domain.transform.app.DomainCatalog;
import domain.transform.app.ViewableToWdo;
import domain.transform.ui.ReflectionDomain;
import quiz.ui.QuizCardFactory;
import quiz.ui.QuizCardRole;

import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertEquals(List.of(new QuizFactory.QuizClass("Team", 2)), QuizFactory.quizClasses(loaded),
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
}
