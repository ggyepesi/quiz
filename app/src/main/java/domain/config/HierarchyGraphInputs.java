package domain.config;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration.Edge;
import domain.datasource.graph.GraphDiscoveryConfiguration.HierarchyScope;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.schema.FieldType;
import wikidata.WikidataIds;

import java.util.List;

/** A domain's scope on an inherited hierarchy. The properties come from the configured fields. */
public record HierarchyGraphInputs(String parentClassId, String parentField,
        String limitField, List<EntityRef> limits, int depth) {

    public HierarchyGraphInputs {
        parentClassId = DeclarationIds.clean(parentClassId);
        parentField = clean(parentField);
        limitField = clean(limitField);
        limits = qids(limits);
    }

    Edge parentEdge(GeneratedProjectModel project) {
        return edge(project, project.findClassById(parentClassId), parentField);
    }

    HierarchyScope resolve(GeneratedProjectModel project, String candidateClass) {
        var candidate = project.findClass(candidateClass);
        if (candidate == null || candidate.populationAncestorQids().isEmpty()
                || !candidate.populationAncestorQids().stream().allMatch(WikidataIds::isQid)) {
            throw new IllegalArgumentException("Set at least one valid ancestor QID in "
                    + candidateClass + "'s population.");
        }
        var roots = candidate.populationAncestorQids().stream().map(EntityRef::wikidata).toList();
        Edge valueField = limitField.isEmpty() ? null : edge(project, candidate, limitField);
        return new HierarchyScope(roots, valueField, limits, depth);
    }

    public static boolean isRelationshipField(GeneratedFieldModel field) {
        var mapping = field.mapping();
        return mapping.sourceType() == FieldSourceType.SPARQL
                && WikidataIds.isPid(mapping.propertyPid())
                && mapping.qualifierPid().isBlank()
                && mapping.qualifierCondition() == null
                && mapping.inverseField().isBlank()
                && (field.type() == FieldType.ENTITY || field.type() == FieldType.STRING);
    }

    private static Edge edge(GeneratedProjectModel project, GeneratedClassModel owner, String name) {
        var field = owner == null ? null : owner.effectiveFields(project).stream()
                .filter(value -> name.equals(value.name()) && isRelationshipField(value)).findFirst().orElse(null);
        if (field == null) {
            throw new IllegalArgumentException("Choose a field sourced from a Wikidata relationship: " + name);
        }
        var direction = field.mapping().direction() == RuleDirection.ROOT_TO_ITEM
                ? GraphTraversalDirection.OUTGOING : GraphTraversalDirection.INCOMING;
        return new Edge(new GraphRelation("wikidata", field.mapping().propertyPid()), direction);
    }

    private static List<EntityRef> qids(List<EntityRef> values) {
        if (values == null) return List.of();
        if (values.stream().anyMatch(value -> value == null || !"wikidata".equals(value.namespace())
                || !WikidataIds.isQid(value.id()))) {
            throw new IllegalArgumentException("Limits must be Wikidata item QIDs.");
        }
        return values.stream().distinct().toList();
    }

    private static String clean(String value) { return value == null ? "" : value.trim(); }
}
