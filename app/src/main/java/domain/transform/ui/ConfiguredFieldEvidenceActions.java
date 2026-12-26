package domain.transform.ui;

import domain.datasource.Datasources;
import domain.config.ModelSourceExecutionPlan;
import domain.config.TextSource;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.ConfigurationElement;
import process.swing.Dialogs;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.EvidenceRecipes;
import domain.workbench.ui.WorkbenchActionResultNavigator;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** The configured recipes for one field, each opening the existing evidence review action. */
public final class ConfiguredFieldEvidenceActions {
    private final WorkbenchActionResultNavigator navigator;
    private final WorkbenchActionResultNavigator.ActionGroup group;
    private final JLabel overview = new JLabel();
    private final Function<SourceBinding, JComponent> detailFor;
    private Target shown;
    /** Each recipe's detail, kept while the same field is shown, so rebuilding the list
     *  after an Apply leaves a recipe's opened panel (and any run it started) in place. */
    private final java.util.Map<SourceBinding, JPanel> details = new java.util.HashMap<>();
    private final java.util.Map<SourceBinding, WorkbenchActionResultNavigator.Action> actions =
            new java.util.HashMap<>();

    private record Target(Object scope, String field, List<SourceBinding> recipes,
                          List<List<String>> textDescriptions, String unavailable) { }

    public ConfiguredFieldEvidenceActions(WorkbenchActionResultNavigator navigator,
            WorkbenchActionResultNavigator.Source source, String id,
            Function<SourceBinding, JComponent> detailFor) {
        this.navigator = navigator;
        this.detailFor = detailFor;
        var detail = new JPanel(new BorderLayout());
        detail.add(overview, BorderLayout.NORTH);
        group = navigator.addActionGroup(source, id, "Configured field evidence", detail, null);
    }

    public void show(Object scope, String field, List<SourceBinding> recipes, String unavailable) {
        show(scope, field, recipes, unavailable, List.of());
    }

    public void show(Object scope, String field, List<SourceBinding> recipes, String unavailable,
            List<TextSource> textSources) {
        show(scope, field, recipes, unavailable, textSources, binding -> binding.resolve(Datasources.standard()));
    }

    public void show(Object scope, String field, List<SourceBinding> recipes, String unavailable,
            List<TextSource> textSources, Function<SourceBinding, DatasourceOperation> resolve) {
        // Compare descriptions, not mutable declaration objects.
        var descriptions = recipes.stream().map(recipe -> description(recipe, textSources, resolve)).toList();
        var target = new Target(scope, field, List.copyOf(recipes), descriptions, unavailable);
        if (target.equals(shown)) return;
        if (shown == null || !shown.field().equals(field) || !Objects.equals(shown.scope(), scope)) {
            details.clear();
        }
        if (shown != null) {
            for (int i = 0; i < recipes.size(); i++) {
                int previous = shown.recipes().indexOf(recipes.get(i));
                if (previous >= 0 && !descriptions.get(i).equals(shown.textDescriptions().get(previous))) {
                    details.remove(recipes.get(i));
                }
            }
        }
        details.keySet().retainAll(recipes);
        shown = target;
        actions.clear();
        navigator.clearActions(group);
        if (recipes.isEmpty()) {
            overview.setText(unavailable);
            return;
        }
        overview.setText("Choose a configured evidence recipe for " + field + ".");
        for (int index = 0; index < recipes.size(); index++) {
            SourceBinding recipe = recipes.get(index);
            String label = EvidenceRecipes.describe(recipe, resolve);
            var detail = details.computeIfAbsent(recipe, ignored -> new JPanel(new BorderLayout()));
            List<String> descriptionLines = descriptions.get(index);
            actions.put(recipe, navigator.addAction(group, "recipe-" + index, label, detail, () -> {
                if (detail.getComponentCount() > 0) return;
                var description = Dialogs.wrapped(String.join("\n", descriptionLines));
                description.setName("field.evidence.description");
                detail.add(description, BorderLayout.NORTH);
                if (WikipediaDatasourceProvider.articleSentenceLinks(recipe) == null) {
                    var panel = detailFor.apply(recipe);
                    detail.add(panel == null
                            ? new JLabel("Select one or more instances for this recipe.")
                            : panel, BorderLayout.CENTER);
                }
                detail.revalidate();
                detail.repaint();
            }));
        }
    }

    private static List<String> description(SourceBinding recipe, List<TextSource> textSources,
            Function<SourceBinding, DatasourceOperation> resolve) {
        try {
            return ModelSourceExecutionPlan.prepareStep(recipe, resolve.apply(recipe),
                    id -> textSources.stream().filter(text -> text.declarationId().equals(id))
                            .findFirst().orElse(null))
                    .effect().descriptionElements().stream().map(ConfigurationElement::caption).toList();
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return List.of("Could not describe this evidence recipe: " + invalid.getMessage());
        }
    }

    /** Shows the recipe's action again after the list was rebuilt; false when it is gone. */
    public boolean reveal(SourceBinding recipe) {
        var action = actions.get(recipe);
        if (action == null) return false;
        navigator.selectAction(action);
        return true;
    }
}
