package domain.datasource.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Immutable, resolved datasource work declared by one domain model.
 *
 * <p>A recipe is durable configuration; an operation is an installed capability. This
 * is the boundary between them. Compilation resolves every recipe once, rejects two
 * recipes occupying a singular target, and records whether the capability performs a
 * standalone acquisition or declares data retained by the surrounding pipeline.
 *
 * <p>The plan deliberately does not execute anything. Population, field and evidence
 * consumers have different inputs and result types; they consume the relevant steps at
 * their existing batching/cache/checkpoint boundary rather than growing a second runner.
 */
public final class SourceExecutionPlan {

    public enum Mode {
        /** The operation supplies a Query and can perform its own acquisition. */
        ACQUISITION,
        /** The operation configures values retained by an existing acquisition pass. */
        DECLARATION
    }

    public record Step(
            SourceBinding binding,
            DatasourceOperation operation,
            Mode mode,
            PreparedSourceOperation prepared,
            SourceEffect effect) {
        public Step(SourceBinding binding, DatasourceOperation operation, Mode mode) {
            this(binding, operation, mode, operation.prepare(binding), operation.effect(binding));
        }
        public Step {
            if (binding == null) throw new IllegalArgumentException("binding is required");
            if (operation == null) throw new IllegalArgumentException("operation is required");
            if (mode == null) throw new IllegalArgumentException("mode is required");
            if (prepared == null) throw new IllegalArgumentException("prepared operation is required");
            if (effect == null) throw new IllegalArgumentException("source effect is required");
        }

        public SourceBindingTarget target() { return binding.target(); }
        public SourceRecipe recipe() { return binding.recipe(); }

        public boolean contributesEnrichedValues() {
            return target().slot().suppliesFieldValues() || mode == Mode.ACQUISITION
                    && effect.at(SourceEffect.Stage.ENRICH).stream()
                            .flatMap(enrich -> enrich.activities().stream())
                            .flatMap(activity -> activity.changes().stream())
                            .anyMatch(change -> change.kind() == SourceEffect.Kind.ADD
                                    || change.kind() == SourceEffect.Kind.LINK
                                    || change.kind() == SourceEffect.Kind.FILL);
        }
    }

    private final List<Step> steps;
    private final Map<SourceBindingTarget, Step> byTarget;

    private SourceExecutionPlan(List<Step> steps) {
        this.steps = List.copyOf(steps);
        LinkedHashMap<SourceBindingTarget, Step> index = new LinkedHashMap<>();
        for (Step step : steps) index.putIfAbsent(step.target(), step);
        this.byTarget = Map.copyOf(index);
    }

    public static SourceExecutionPlan compile(
            Collection<SourceBinding> bindings, DatasourceRegistry registry) {
        return compile(bindings, registry, ignored -> null);
    }

    /** Resolves any displayed model inputs as the plan is compiled, not while rendering it. */
    public static SourceExecutionPlan compile(
            Collection<SourceBinding> bindings, DatasourceRegistry registry,
            Function<ModelConfigurationReference, String> describeReference) {
        if (registry == null) throw new IllegalArgumentException("Datasource registry is required");
        return compileResolved(bindings, binding -> binding.resolve(registry), describeReference);
    }

    /** Uses the owning model's binding resolver when preparing the plan. */
    public static SourceExecutionPlan compileResolved(Collection<SourceBinding> bindings,
            Function<SourceBinding, DatasourceOperation> resolve,
            Function<ModelConfigurationReference, String> describeReference) {
        List<Step> steps = new ArrayList<>();
        LinkedHashMap<SourceBindingTarget, SourceBinding> occupied = new LinkedHashMap<>();
        if (bindings != null) for (SourceBinding binding : bindings) {
            if (binding == null) continue;
            SourceBinding previous = occupied.putIfAbsent(binding.target(), binding);
            if (previous != null && !binding.target().slot().additive()) {
                throw new IllegalArgumentException("Two datasource recipes occupy "
                        + binding.target().className()
                        + (binding.target().fieldPath().isBlank() ? ""
                                : "." + binding.target().fieldPath())
                        + (binding.target().contextual()
                                ? " at " + binding.target().contextClassName() + "."
                                + binding.target().contextFieldPath() : "")
                        + " [" + binding.target().slot().id() + "]: "
                        + previous.recipe().providerId() + "."
                        + previous.recipe().operationId() + " and "
                        + binding.recipe().providerId() + "."
                        + binding.recipe().operationId());
            }
            steps.add(prepareStep(binding, resolve.apply(binding), describeReference));
        }
        return new SourceExecutionPlan(steps);
    }

    /** Prepares one binding for inspection even if another binding in its model is incomplete. */
    public static Step prepareStep(SourceBinding binding, DatasourceOperation operation,
            Function<ModelConfigurationReference, String> describeReference) {
        if (binding.target().scope() == BindingScope.FIELD_VALUE
                && !operation.outputSchema().kind().bindableToField()) {
            throw new IllegalArgumentException("Datasource operation "
                    + binding.recipe().providerId() + "." + binding.recipe().operationId()
                    + " does not produce a field value");
        }
        SourceEffect effect = operation.effect(binding);
        String problem = binding.fieldValueSlotProblem(effect);
        if (!problem.isEmpty()) throw new IllegalArgumentException(problem);
        PreparedSourceOperation prepared = operation.prepare(binding);
        Mode mode = prepared.execution() == PreparedSourceOperation.Execution.ACQUIRE
                ? Mode.ACQUISITION : Mode.DECLARATION;
        List<String> inputs = operation.configurationReferences(binding).stream()
                .map(describeReference).filter(Objects::nonNull).filter(input -> !input.isBlank()).toList();
        if (!inputs.isEmpty()) {
            effect = new SourceEffect(effect.reads() + ": " + String.join("; ", inputs), effect.activities());
        }
        return new Step(binding, operation, mode, prepared, effect);
    }

    public List<Step> steps() { return steps; }

    public record Field(String className, String path) { }

    /** The already prepared value steps for one field, including its production-site
     * overrides. Review-only evidence is a separate explicit action. */
    public SourceExecutionPlan fieldValues(String className, String fieldPath) {
        return fieldValues(List.of(new Field(className, fieldPath)));
    }

    public SourceExecutionPlan fieldValues(Collection<Field> fields) {
        var selected = java.util.Set.copyOf(fields);
        return new SourceExecutionPlan(steps(BindingScope.FIELD_VALUE).stream()
                .filter(step -> selected.contains(new Field(step.target().className(), step.target().fieldPath()))
                        && step.contributesEnrichedValues())
                .toList());
    }

    public List<Step> steps(BindingScope scope) {
        if (scope == null) return List.of();
        return steps.stream().filter(step -> step.target().scope() == scope).toList();
    }

    public Step step(SourceBindingTarget target) {
        return target == null ? null : byTarget.get(target);
    }

    /** Every prepared recipe at a target, in declaration order. */
    public List<Step> steps(SourceBindingTarget target) {
        if (target == null) return List.of();
        return steps.stream().filter(step -> target.equals(step.target())).toList();
    }

    /** How many steps COULD acquire on their own — a capability of the operation, not
     *  work performed. Nothing here runs anything. */
    public long selfAcquiring() {
        return steps.stream().filter(step -> step.mode() == Mode.ACQUISITION).count();
    }

    public long declarations() { return steps.size() - selfAcquiring(); }

    public String summary() {
        Map<String, Long> families = steps.stream().collect(java.util.stream.Collectors
                .groupingBy(step -> step.prepared().familyName(), LinkedHashMap::new,
                        java.util.stream.Collectors.counting()));
        String inventory = families.entrySet().stream()
                .map(e -> e.getValue() + " " + e.getKey())
                .collect(java.util.stream.Collectors.joining(", "));
        return steps.size() + " binding(s)" + (inventory.isBlank() ? "" : ": " + inventory);
    }

    /**
     * Whether this plan has work for a family — a step it prepared as ACQUIRE.
     *
     * <p>One question with one answer. Each family used to bring its own: hasBindings,
     * configured, and a local scan, all computing "is there anything of mine to do"
     * from the same steps by different routes. A family that prepares an incomplete
     * recipe as RETAIN is already excluded, so this needs no per-family grammar.
     */
    public boolean acquires(String familyId) {
        return steps.stream()
                .filter(step -> step.prepared().familyId().equals(familyId))
                .anyMatch(step -> step.prepared().execution()
                        == PreparedSourceOperation.Execution.ACQUIRE);
    }

    public long familyCount(String familyId) {
        return steps.stream().filter(step -> step.prepared().familyId().equals(familyId)).count();
    }
}
