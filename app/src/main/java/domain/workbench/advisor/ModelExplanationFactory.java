package domain.workbench.advisor;

import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.FieldSemantics;
import domain.config.FieldSourceBindings;
import domain.config.FieldSourceMapping;
import domain.config.FieldSourceType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.RuleDirection;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Derives Guide/graph explanations from the model constructs used by generation. */
public final class ModelExplanationFactory {

    private ModelExplanationFactory() { }

    public static ModelElementExplanation explain(DecisionContext context) {
        if (context == null || context.project() == null) {
            return emptyModel();
        }
        if (context.field() != null && context.clazz() != null) {
            return explainField(context.project(), context.clazz(), context.field());
        }
        if (context.clazz() != null) {
            return explainClass(context.project(), context.clazz());
        }
        return explainModel(context.project());
    }

    public static ModelElementExplanation explainModel(GeneratedProjectModel project) {
        if (project == null) {
            return emptyModel();
        }
        int classes = project.declaredClasses().size();
        int fields = project.declaredClasses().stream()
                            .filter(java.util.Objects::nonNull)
                            .mapToInt(c -> c.fields().size())
                            .sum();
        List<String> advice = new ArrayList<>();
        long unmapped = project.declaredClasses().stream()
                               .filter(java.util.Objects::nonNull)
                               .flatMap(c -> c.fields().stream())
                               .filter(java.util.Objects::nonNull)
                               .filter(f -> f.mapping().propertyPid().isBlank())
                               .count();
        if (unmapped > 0) {
            advice.add(unmapped + " field" + plural(unmapped)
                               + " do not yet have a source property.");
        }
        if (advice.isEmpty()) {
            advice.add("Select a class or field for construction-specific guidance.");
        }
        return new ModelElementExplanation(
                ModelElementExplanation.Scope.MODEL,
                project.name(),
                project.name(),
                "Build the domain model and its extraction routes.",
                classes + " class" + plural(classes) + ", "
                        + fields + " field" + plural(fields),
                List.of(),
                "Select a field to see the concrete RDF triple used to populate it.",
                advice);
    }

    public static ModelElementExplanation explainClass(
            GeneratedProjectModel project,
            GeneratedClassModel clazz) {

        FieldSourceMapping source = clazz.effectiveInstanceMapping(project);
        // A class's membership is its bound; the mapping supplies only the labels and
        // the direction beside it. Reading the triple off the mapping showed a blank
        // property and "?membershipTarget" for every class, because those fields are
        // where a membership USED to live.
        EntityBound membership = clazz.effectiveMembership(project);
        List<SourceRouteExplanation> routes = membership.relationPid().isBlank()
                ? List.of()
                : List.of(new SourceRouteExplanation(1, source.sourceType(),
                        membership.relationPid(), source.propertyLabel(),
                        source.direction(), classExample(clazz, membership,
                                source.direction()), false));
        List<String> advice = new ArrayList<>();
        if (membership.relationPid().isBlank() && clazz.seedQids().isEmpty()) {
            advice.add("Configure a membership property and target, or add seed QIDs.");
        }
        if (clazz.generationDepth() > 1) {
            advice.add("Depth " + clazz.generationDepth()
                               + " enables recursive construction; verify each relationship is bounded.");
        }
        if (advice.isEmpty()) {
            advice.add("Select a field to inspect its value source, direction and cardinality.");
        }
        String shape = clazz.fields().size() + " declared field"
                + plural(clazz.fields().size()) + ", depth " + clazz.generationDepth();
        return new ModelElementExplanation(
                ModelElementExplanation.Scope.CLASS,
                project.name() + " › " + clazz.className(),
                clazz.className(),
                "Gather and construct " + clazz.className() + " entities.",
                shape,
                routes,
                routes.isEmpty() ? "" : routes.getFirst().example(),
                advice);
    }

    public static ModelElementExplanation explainField(
            GeneratedProjectModel project,
            GeneratedClassModel clazz,
            GeneratedFieldModel field) {

        FieldSourceMapping source = field.mapping();
        RuleDirection effectiveDirection = FieldSemantics.effectiveDirection(field);
        String example = fieldExample(clazz, field, source, effectiveDirection);
        List<SourceRouteExplanation> routes = source.propertyPid().isBlank()
                ? List.of()
                : List.of(route(1, source, example, false, effectiveDirection));
        List<String> advice = new ArrayList<>();

        if (source.propertyPid().isBlank()) {
            advice.add("Choose the property that supplies this field.");
        }
        if (effectiveDirection != source.direction()) {
            advice.add("Scalar literal fields are queried as outgoing triples; the configured "
                               + source.direction() + " direction is not used by generation.");
        }
        FieldSourceBindings.LegacySourceCoverage coverage =
                FieldSourceBindings.coverage(source.sourceType());
        if (coverage.kind() == FieldSourceBindings.LegacySourceKind.NO_BINDING) {
            advice.add("This field has no automatic source; fill it through curation.");
        } else if (source.sourceType().filledAfterExtraction()) {
            advice.add(source.sourceType() + " supplies this field after Wikidata extraction; "
                               + "preserve its source in review results.");
        }
        if (field.expectation() == domain.config.FieldExpectation.EXPECTED) {
            advice.add("Missing values are reported but retained.");
        } else if (field.expectation() == domain.config.FieldExpectation.REQUIRED) {
            advice.add("Rows missing this field are removed after transformation.");
        }
        if (advice.isEmpty()) {
            advice.add("Run a sample and verify that the example direction and result shape match the intended field.");
        }

        return new ModelElementExplanation(
                ModelElementExplanation.Scope.FIELD,
                project.name() + " › " + clazz.className() + " › " + field.name(),
                clazz.className() + "." + field.name(),
                "Populate " + clazz.className() + "." + field.name()
                        + " from " + source.sourceType() + ".",
                field.displayType() + (field.required() ? ", required during extraction" : ", optional during extraction"),
                routes,
                example,
                advice);
    }

    private static SourceRouteExplanation route(
            int priority,
            FieldSourceMapping source,
            String example,
            boolean fallback,
            RuleDirection direction) {
        return new SourceRouteExplanation(
                priority,
                source.sourceType(),
                source.propertyPid(),
                source.propertyLabel(),
                direction,
                example,
                fallback);
    }

    private static String classExample(
            GeneratedClassModel clazz,
            EntityBound membership,
            RuleDirection direction) {
        String entity = "?" + variable(clazz.className());
        if (membership.qualifierCondition() != null) {
            wikidata.QualifierCondition condition = membership.qualifierCondition();
            return entity + " p:" + membership.relationPid() + " [ pq:"
                    + condition.qualifierPid() + " "
                    + condition.allowedQids().stream().map(qid -> "wd:" + qid)
                            .collect(java.util.stream.Collectors.joining(", "))
                    + " ]";
        }
        // Every target it may point into, which is what a bound naming several means.
        String target = membership.qids().isEmpty()
                ? "?membershipTarget"
                : membership.qids().stream().map(qid -> "wd:" + qid)
                        .collect(java.util.stream.Collectors.joining(", "));
        return direction.triplePattern(target, entity, membership.relationPid());
    }

    private static String fieldExample(
            GeneratedClassModel clazz,
            GeneratedFieldModel field,
            FieldSourceMapping source,
            RuleDirection direction) {
        String entity = "?" + variable(clazz.className());
        String value = "?" + variable(field.name());
        if (source.sourceType() == FieldSourceType.DATASOURCE) {
            domain.datasource.api.SourceBinding binding = domain.config.FieldSourceBindings
                    .binding(field, domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE);
            return binding == null
                    ? entity + " → " + value + " (datasource operation not chosen)"
                    : entity + " → " + value + " (" + binding.recipe().providerId() + " "
                            + binding.recipe().operationId() + ")";
        }
        if (source.sourceType().wikipediaArticleText()) {
            return entity + " enwiki " + switch (source.sourceType()) {
                case WIKIPEDIA_ARTICLE_LEAD_PARAGRAPH -> "lead paragraph";
                case WIKIPEDIA_ARTICLE_LEAD_SENTENCE -> "lead sentence";
                default -> "article introduction";
            } + " = " + value;
        }
        if (source.propertyPid().isBlank()) {
            return entity + " → " + value + " (property not configured)";
        }
        if (source.sourceType() == FieldSourceType.DBPEDIA) {
            return entity + " dbo:" + source.propertyPid() + " " + value + " .";
        }
        if (source.sourceType() == FieldSourceType.WIKIPEDIA_INFOBOX) {
            // Not a triple at all: showing one claimed a Wikidata statement would be
            // queried for a value no SPARQL query will ever ask about.
            var key = domain.datasource.evidence.InfoboxParameters.Key.parse(source.propertyPid());
            return key == null
                    ? entity + " → " + value + " (infobox value not configured)"
                    : key.rendered()
                            ? entity + " enwiki infobox row \"" + key.parameter()
                                    + "\" = " + value
                            : entity + " enwiki {{" + key.template() + "}} | "
                                    + key.parameter() + " = " + value;
        }
        return direction.triplePattern(entity, value, source.propertyPid());
    }

    private static String variable(String value) {
        String cleaned = value == null ? "value"
                : value.replaceAll("[^A-Za-z0-9_]", "");
        if (cleaned.isBlank()) {
            return "value";
        }
        return cleaned.substring(0, 1).toLowerCase(Locale.ROOT) + cleaned.substring(1);
    }

    private static String plural(long count) {
        return count == 1 ? "" : "s";
    }

    private static ModelElementExplanation emptyModel() {
        return new ModelElementExplanation(
                ModelElementExplanation.Scope.MODEL,
                "Model",
                "Model",
                "Select or load a model.",
                "",
                List.of(),
                "",
                List.of());
    }
}
