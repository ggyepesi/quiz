package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;

import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.Edge;
import domain.datasource.graph.GraphDiscoveryConfiguration.HierarchyScope;
import domain.datasource.graph.GraphDiscoveryConfiguration.NextNode;
import domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;
import domain.datasource.graph.GraphDiscoveryConfiguration.StartNode;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.schema.FieldType;
import wikidata.WikidataIds;

import java.util.List;
import java.util.stream.Stream;

/** A population's restriction to a hierarchy. Its relationships come from declared fields. */
public record HierarchyGraphInputs(String parentClassId, String parentField,
        String limitField, List<EntityRef> limits, int depth,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> additionalParentFields,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> entryFields,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean populateAncestors) {

    public HierarchyGraphInputs(String parentClassId, String parentField,
            String limitField, List<EntityRef> limits, int depth) {
        this(parentClassId, parentField, limitField, limits, depth, List.of(), List.of(), false);
    }

    public HierarchyGraphInputs(String parentClassId, String parentField, String limitField,
            List<EntityRef> limits, int depth, List<String> additionalParentFields, List<String> entryFields) {
        this(parentClassId, parentField, limitField, limits, depth, additionalParentFields, entryFields, false);
    }

    public HierarchyGraphInputs {
        parentClassId = DeclarationIds.clean(parentClassId);
        parentField = clean(parentField);
        limitField = clean(limitField);
        limits = qids(limits);
        String primaryParent = parentField;
        additionalParentFields = fields(additionalParentFields).stream()
                .filter(name -> !name.equals(primaryParent)).toList();
        entryFields = fields(entryFields);
    }

    Edge parentEdge(GeneratedProjectModel project) {
        return edge(project, project.findClassById(parentClassId), parentField);
    }

    private List<Edge> additionalParentEdges(GeneratedProjectModel project) {
        var parent = project.findClassById(parentClassId);
        return additionalParentFields.stream().map(field -> edge(project, parent, field)).distinct().toList();
    }

    public List<String> parentFields() {
        return Stream.concat(Stream.of(parentField), additionalParentFields.stream()).toList();
    }

    /** Compile to the same parent traversal used by graph discovery without declaring a graph class. */
    public GraphDiscoveryConfiguration configurationFor(GeneratedProjectModel project, GeneratedClassModel candidate) {
        var parent = project.findClassById(parentClassId);
        if (populateAncestors && (parent == null || parent.classKind() != ClassKind.SOURCE
                || parent.materializedByTransformation() || parent == candidate)) {
            throw new IllegalArgumentException("Choose a source class for the ancestor instances.");
        }
        return new GraphDiscoveryConfiguration("Hierarchy scope for " + candidate.className(),
                new StartNode(candidate.className(), NodeUse.INTERMEDIATE_ONLY),
                List.of(parentNode(project, candidate.className(), PopulationOperation.NARROW)),
                resolve(project, candidate.className()));
    }

    NextNode parentNode(GeneratedProjectModel project, String outputClass, PopulationOperation operation) {
        var parent = parentEdge(project);
        return new NextNode(parent.property(), parent.direction(), NodeUse.CLASS_POPULATION,
                outputClass, null, additionalParentEdges(project), operation, true);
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
        var entryEdges = entryFields.stream().map(field -> edge(project, candidate, field)).toList();
        return new HierarchyScope(roots, valueField, valueField == null && limits.isEmpty() ? roots : limits,
                depth, entryEdges);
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

    private static List<String> fields(List<String> values) {
        return values == null ? List.of() : values.stream().map(HierarchyGraphInputs::clean)
                .filter(value -> !value.isEmpty()).distinct().toList();
    }
}
