package domain.datasource.api;

/** A recipe attached to one typed model site. Most slots are replaceable;
 * candidate evidence is an ordered additive list. */
public record SourceBinding(SourceBindingTarget target, SourceRecipe recipe) {

    public SourceBinding {
        if (target == null) throw new IllegalArgumentException("Binding target is required");
        if (recipe == null) throw new IllegalArgumentException("Source recipe is required");
    }

    /** Resolve the recipe and prove that the offering can be attached here. */
    public DatasourceOperation resolve(DatasourceRegistry registry) {
        return recipe.resolve(registry, target.scope());
    }

    /** A value slot needs actual field acquisition, not just retained or reviewable evidence. */
    public String fieldValueSlotProblem(SourceEffect effect) {
        if (!target.slot().suppliesFieldValues()) return "";
        boolean suppliesValues = effect.activities().stream()
                .filter(activity -> activity.stage() == SourceEffect.Stage.GENERATE
                        || activity.stage() == SourceEffect.Stage.ENRICH)
                .flatMap(activity -> activity.changes().stream())
                .anyMatch(change -> change.kind() == SourceEffect.Kind.FILL
                        || change.kind() == SourceEffect.Kind.LINK);
        return suppliesValues ? ""
                : "Datasource operation " + recipe.providerId() + "." + recipe.operationId()
                        + " does not supply field values during Generate or Enrich and cannot be used at "
                        + target.description();
    }

    /** Whether another binding names the same semantic slot. Additive callers use this
     * only to group the children, never to collapse them. */
    public boolean sameTarget(SourceBinding other) {
        return other != null && target.equals(other.target);
    }
}
