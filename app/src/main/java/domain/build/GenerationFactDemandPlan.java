package domain.build;

import wikidata.api.FactDemand;
import wikidata.api.FactDemandPlan;
import domain.config.GeneratedProjectModel;
import domain.compile.transform.DisambiguationPrune;
import domain.compile.transform.ModelStatementReifications;
import domain.compile.transform.ReferentFieldLoad;
import domain.datasource.api.BindingScope;
import domain.datasource.wikidata.WikidataDatasourceProvider.ComputedFieldSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compiles the prospective fact needs that can be known before discovery.
 *
 * <p>Only the compiling lives here, because only the compiling needs to know the transform
 * steps. What it produces is a {@link FactDemandPlan}, which those same steps are handed —
 * and which names nothing in this package, so the two stages no longer depend on each other.
 */
public final class GenerationFactDemandPlan {

    private GenerationFactDemandPlan() { }

    public static FactDemandPlan compile(GeneratedProjectModel model) {
        return compile(model, null);
    }

    public static FactDemandPlan compile(
            GeneratedProjectModel model,
            domain.datasource.api.SourceExecutionPlan sourcePlan) {
        return compile(model, model == null ? null
                : domain.compile.ProjectModelCompiler.compile(model), sourcePlan);
    }

    static FactDemandPlan compile(
            GeneratedProjectModel model,
            domain.compile.CompiledProjectModel compiled,
            domain.datasource.api.SourceExecutionPlan sourcePlan) {
        if (model == null) return FactDemandPlan.empty();
        List<FactDemand> planned = new ArrayList<>();
        planned.addAll(DisambiguationPrune.factDemands(model));
        planned.addAll(ReferentFieldLoad.factDemands(model));
        for (var recipe : ModelStatementReifications.derive(compiled)) {
            var load = recipe.load();
            var source = compiled.findClass(load.statementType()).orElseThrow().statementSource();
            var properties = source.propertyRoles().isEmpty() ? List.of(load.propertyPid())
                    : source.propertyRoles().stream().map(role -> role.propertyPid()).toList();
            planned.add(FactDemand.of(
                    "statement acquisition", load.entityType(),
                    properties,
                    "load " + load.statementType() + " statements and qualifiers"));
        }
        java.util.Set<String> labelClasses =
                sourcePlan == null ? model.classes().stream()
                        .filter(java.util.Objects::nonNull)
                        .map(c -> c.className()).collect(java.util.stream.Collectors.toSet())
                        : domain.config.ClassNameSourcePlan.labels(sourcePlan);
        java.util.Set<String> aliasClasses =
                sourcePlan == null ? labelClasses
                        : domain.config.ClassNameSourcePlan.aliases(sourcePlan);
        java.util.Set<String> articleClasses =
                sourcePlan == null ? java.util.Set.of()
                        : domain.config.ArticleCorrespondencePlan.classes(
                                model, sourcePlan);
        for (var clazz : model.classes()) {
            if (clazz == null) continue;
            if (sourcePlan != null) {
                Set<String> languages = new TreeSet<>();
                Set<String> datedProperties = new TreeSet<>();
                Set<String> dateFallbackProperties = new TreeSet<>();
                for (var step : sourcePlan.steps(BindingScope.FIELD_VALUE)) {
                    var spec = step.prepared().configuration(ComputedFieldSpec.class);
                    if (spec == null || step.target().fieldPath().contains(".")
                            || !model.isSameOrSubclass(clazz.className(), step.target().className())) continue;
                    if (spec.kind() == ComputedFieldSpec.Kind.ENTITY_LABEL) languages.add(spec.language());
                    if (spec.kind() == ComputedFieldSpec.Kind.LATEST_QUANTITY) datedProperties.add(spec.propertyPid());
                    if (spec.kind() == ComputedFieldSpec.Kind.DATE_WITH_FALLBACK) {
                        dateFallbackProperties.add(spec.propertyPid());
                        dateFallbackProperties.add(spec.fallbackPropertyPid());
                    }
                }
                if (!languages.isEmpty()) planned.add(FactDemand.labels(clazz.className(), languages));
                if (!datedProperties.isEmpty()) planned.add(FactDemand.of("dated numeric fields", clazz.className(),
                        datedProperties, "read numeric statements together with their date qualifiers"));
                if (!dateFallbackProperties.isEmpty()) {
                    planned.add(FactDemand.of("dates with fallback", clazz.className(),
                            dateFallbackProperties, "retain the primary and fallback date properties"));
                }
            }
            if (articleClasses.contains(clazz.className())) {
                planned.add(FactDemand.metadata(
                        "wikipedia article evidence", clazz.className(),
                        List.of(FactDemand.EntityMetadata.SITELINKS),
                        "name the article a category or infobox source is read from"));
            }
            if (labelClasses.contains(clazz.className())) {
                planned.add(FactDemand.metadata(
                        "final label hydration", clazz.className(),
                        List.of(FactDemand.EntityMetadata.LABEL),
                        "resolve placeholder QIDs after the graph closes"));
            }
            if (aliasClasses.contains(clazz.className())) {
                planned.add(FactDemand.metadata(
                        "alias coverage", clazz.className(),
                        List.of(FactDemand.EntityMetadata.ALIASES),
                        "carry configured alternate names on entity responses"));
            }
        }
        return new FactDemandPlan(planned);
    }

}
