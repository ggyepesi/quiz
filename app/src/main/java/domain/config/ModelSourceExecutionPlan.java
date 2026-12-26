package domain.config;

import domain.datasource.Datasources;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ModelConfigurationReference;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Compiles every class and field source binding in a model into one resolved plan. */
public final class ModelSourceExecutionPlan {
    private ModelSourceExecutionPlan() { }

    /**
     * Banks edits still made through legacy controls, verifies where every binding is
     * stored, then resolves the complete model through the supplied datasource registry.
     */
    public static SourceExecutionPlan synchronizeAndCompile(
            GeneratedProjectModel project, DatasourceRegistry registry) {
        // Banked in this order because the field collector flushes pending editor
        // state first, and a binding edited a moment ago must be in the plan. Listed
        // in the other order, because a class's own sources precede its fields'.
        List<SourceBinding> fields = FieldSourceBindings.synchronizeAndCollect(project);
        List<SourceBinding> bindings =
                new ArrayList<>(ClassSourceBindings.synchronizeAndCollect(project));
        bindings.addAll(fields);
        return compileValidated(project, registry, bindings);
    }

    /** Resolves bindings that have already been banked, without changing the model. */
    public static SourceExecutionPlan compileStored(
            GeneratedProjectModel project, DatasourceRegistry registry) {
        List<SourceBinding> bindings = new ArrayList<>(ClassSourceBindings.collect(project));
        bindings.addAll(FieldSourceBindings.collect(project));
        return compileValidated(project, registry, bindings);
    }

    private static SourceExecutionPlan compileValidated(GeneratedProjectModel project,
            DatasourceRegistry registry, List<SourceBinding> bindings) {
        project.groupTemplates().stream().map(GroupTemplate::groupSourceBinding)
                .filter(java.util.Objects::nonNull).forEach(bindings::add);
        SourceExecutionPlan plan = SourceExecutionPlan.compileResolved(
                bindings, resolver(project, registry),
                describeReferences(project::findTextSourceById));
        FieldSourceCompatibility.requireCompatible(project, plan);
        FieldSourceBindings.requireCompleteDatasourceMappings(project);
        return plan;
    }

    /** The installed providers plus the lookup declarations visible in this project. */
    public static DatasourceRegistry registryFor(GeneratedProjectModel project, DatasourceRegistry installed) {
        if (project == null) return installed;
        var declarations = project.datasourceClasses().stream()
                .filter(datasource -> !datasource.configuredLookups().isEmpty())
                .collect(Collectors.groupingBy(DatasourceClass::providerId,
                        Collectors.flatMapping(datasource -> datasource.configuredLookups().stream(),
                                Collectors.toList())));
        DatasourceRegistry registry = installed;
        for (var entry : declarations.entrySet()) {
            registry = registry.withOperations(entry.getKey(), entry.getValue());
        }
        return registry;
    }

    /** Resolves a project’s bindings against its declarations and the installed providers. */
    public static Function<SourceBinding, DatasourceOperation> resolver(
            GeneratedProjectModel project, DatasourceRegistry installed) {
        if (project == null) return binding -> binding.resolve(installed);
        var registry = registryFor(project, installed);
        return binding -> resolveRegistered(project, binding, registry);
    }

    public static DatasourceOperation resolve(GeneratedProjectModel project, SourceBinding binding) {
        return resolve(project, binding, Datasources.standard());
    }

    /** Resolves the same method reference used in the configuration editor. */
    public static DatasourceOperation resolve(
            GeneratedProjectModel project, SourceBinding binding, DatasourceRegistry installed) {
        return resolver(project, installed).apply(binding);
    }

    private static DatasourceOperation resolveRegistered(
            GeneratedProjectModel project, SourceBinding binding, DatasourceRegistry registry) {
        var recipe = binding.recipe();
        var scope = binding.target().scope();
        var method = declaration(project, recipe);
        if (method != null) {
            return recipe.validate(method.resolve(registry, recipe), scope);
        }
        if (ConfiguredLookup.namesLookup(recipe)) {
            throw new IllegalArgumentException(missingDeclaration(project, binding));
        }
        var operation = registry.require(recipe.providerId(), recipe.operationId(), DatasourceOperation.class);
        String problem = declarationProblem(project, binding, operation);
        if (!problem.isEmpty()) throw new IllegalArgumentException(problem);
        return recipe.validate(operation, scope);
    }

    static String declarationProblem(GeneratedProjectModel project, SourceBinding binding,
            DatasourceOperation operation) {
        var recipe = binding.recipe();
        var scope = binding.target().scope();
        boolean required = operation instanceof MapGeometryLayers.FromMethod
                || scope == BindingScope.ON_DEMAND_FIELD
                || scope == BindingScope.FIELD_VALUE && operation.methodDeclaration().isPresent();
        if (!required || declaration(project, recipe) != null) return "";
        return missingDeclaration(project, binding);
    }

    static String missingDeclaration(GeneratedProjectModel project, SourceBinding binding) {
        var recipe = binding.recipe();
        String method = recipe.providerId() + "." + recipe.operationId();
        var owner = project == null ? null : project.datasourceClasses().stream()
                .filter(datasource -> datasource.providerId().equals(recipe.providerId())).findFirst().orElse(null);
        String location = " for " + binding.target().description() + ".";
        return owner == null
                ? "No datasource class declares " + method + location
                : "Datasource class '" + owner.name() + "' does not declare " + method + location;
    }

    public static DatasourceClass.Method declaration(GeneratedProjectModel project,
            SourceRecipe recipe) {
        return project == null ? null : project.datasourceMethod(recipe.providerId(), recipe.operationId());
    }

    /** Prepares a selected or draft binding using the same model references as the full plan. */
    public static SourceExecutionPlan.Step prepareStep(SourceBinding binding, DatasourceOperation operation,
            Function<String, TextSource> textSource) {
        return SourceExecutionPlan.prepareStep(binding, operation, describeReferences(textSource));
    }

    private static Function<ModelConfigurationReference, String> describeReferences(
            Function<String, TextSource> textSource) {
        return reference -> {
            if (reference.kind() != ModelConfigurationReference.Kind.TEXT_SOURCE) return null;
            var text = textSource.apply(reference.declarationId());
            return text == null ? "Undeclared text source: " + reference.declarationId()
                    : text.documentDescription();
        };
    }

    /** Compatibility boundary for callers not yet explicit about banking edits. */
    @Deprecated(forRemoval = false)
    public static SourceExecutionPlan compile(
            GeneratedProjectModel project, DatasourceRegistry registry) {
        return synchronizeAndCompile(project, registry);
    }

    /**
     * What to say about the plan at the head of a run.
     *
     * <p>Says plainly that nothing runs from it. The counts describe what the bindings
     * ARE — how many could acquire on their own — and on a domain whose bindings all
     * declare retained data that reads as "0 able to acquire" directly above a few
     * hundred entity requests. Without the last clause the only available conclusions
     * are that the plan is broken or that the run ignores it; the second is true, and
     * it should not be left to be inferred.
     */
    public static String message(SourceExecutionPlan plan) {
        return "Datasource plan: " + plan.summary()
                + ". Compiled and checked; execution remains at each prepared family’s"
                + " batching and cache boundary.";
    }

    /** Generate consumes population steps; later source families still ride their
     * established acquisition passes until their own migration milestone. */
    public static String generationMessage(SourceExecutionPlan plan) {
        long populations = plan.steps(domain.datasource.api.BindingScope.CLASS_POPULATION).size();
        return "Datasource plan: " + plan.summary() + ". " + populations
                + " class population binding(s) drive discovery; " + acquiringFields(plan)
                + " drive field acquisition across all configured"
                + " classes; " + wikidataNameClasses(plan)
                + " Wikidata class-name declaration(s) drive label/alias retention;"
                + " remaining field sources still use the established acquisition passes.";
    }

    /** Enrich re-reads a saved graph, so no population is discovered; external
     *  field/evidence bindings are the part of the plan it executes. */
    public static String enrichMessage(SourceExecutionPlan plan) {
        return "Datasource plan: " + plan.summary() + ". " + acquiringFields(plan)
                + " drive field acquisition;"
                + " populations are not re-discovered; " + wikidataNameClasses(plan)
                + " Wikidata class-name declaration(s) drive label/alias retention;"
                + " remaining field sources still use the established acquisition passes.";
    }

    /** Remap performs no source acquisition; it only validates that the persisted
     * recipes still resolve before transforming the saved graph. */
    public static String remapMessage(SourceExecutionPlan plan) {
        return "Datasource plan: " + plan.summary()
                + ". Compiled and checked, not executed — Remap transforms the saved"
                + " graph without acquiring class populations, names or field values.";
    }

    private static String acquiringFields(SourceExecutionPlan plan) {
        java.util.Map<String, Long> families = plan.steps(domain.datasource.api.BindingScope.FIELD_VALUE)
                .stream().filter(step -> step.prepared().execution()
                        == domain.datasource.api.PreparedSourceOperation.Execution.ACQUIRE)
                .collect(java.util.stream.Collectors.groupingBy(
                        step -> step.prepared().familyName(), java.util.LinkedHashMap::new,
                        java.util.stream.Collectors.counting()));
        if (families.isEmpty()) return "0 field acquisition binding(s)";
        return families.entrySet().stream().map(entry -> entry.getValue() + " "
                        + entry.getKey() + " binding(s)")
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static long wikidataNameClasses(SourceExecutionPlan plan) {
        java.util.LinkedHashSet<String> classes = new java.util.LinkedHashSet<>(
                ClassNameSourcePlan.labels(plan));
        classes.addAll(ClassNameSourcePlan.aliases(plan));
        return classes.size();
    }
}
