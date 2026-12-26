package domain.config;

import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationRequest;

import java.util.Optional;

/**
 * How a child-object edge (e.g. Constellation -> stars) treats the referenced
 * class's instance membership (the class's P31 = Qxxx "instance of").
 *
 * <p>Membership is normally a property of the CLASS (Star = instance of Q523),
 * so it applies wherever the class is produced. But a relationship sometimes
 * wants to relax it: a constellation's "stars" are reached via P59, and we want
 * the bright NAMED ones (incl. variable/double stars typed as a subclass, not
 * Q523 exactly), so the edge drops the Q523 constraint and leans on
 * P59 + magnitude + label instead — while the root Star class keeps Q523.
 */
public enum EdgeMembershipMode {

    /** Use the referenced class's own membership (P31 = its instance QID). */
    INHERIT,

    /** Drop the class membership for this edge (no P31 constraint on values). */
    NONE,

    /** Link only values listed in the target class's exact population. */
    SELECTED_POPULATION;

    public static EntityBound exactPopulation(GeneratedProjectModel project, String type) {
        var target = project == null ? null : project.findClass(type);
        if (target == null) return EntityBound.unbounded();
        var bound = target.effectiveMembership(project);
        return populationFromSource(project, target).orElseGet(() ->
                bound.resolved(project.findSelection(bound.selectionName())));
    }

    /** A local catalogue can expose its exact identities without executing an acquisition. */
    public static Optional<EntityBound> populationFromSource(GeneratedProjectModel project,
            GeneratedClassModel target) {
        var recipe = ClassSourceBindings.alternativePopulationSource(target);
        if (recipe == null) return Optional.empty();
        var binding = new SourceBinding(SourceBindingTarget.classPopulation(target.className()), recipe);
        try {
            if (!(ModelSourceExecutionPlan.resolve(project, binding, Datasources.standard())
                    instanceof ClassPopulationOperation operation)) return Optional.empty();
            var selection = operation.selection(recipe);
            if (selection.kind() == PopulationRequest.Kind.EXPLICIT
                    && EntityRef.WIKIDATA.equals(selection.namespace())) {
                return Optional.of(EntityBound.explicit(selection.values().stream().map(EntityRef::id).toList()));
            }
        } catch (IllegalArgumentException incomplete) {
            // The population's own validator reports the incomplete recipe.
        }
        return Optional.empty();
    }

    @Override public String toString() {
        return switch (this) {
            case INHERIT -> "Use class membership";
            case NONE -> "All related items";
            case SELECTED_POPULATION -> "Only items in the class's selected population";
        };
    }
}
