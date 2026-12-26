package domain.config;

import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.schema.FieldType;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import wikidata.QualifierCondition;
import wikidata.WikidataIds;

import java.util.List;
import java.util.Optional;

/** A named Wikidata related-object operation. The caller supplies its starting
 * items and the types to keep for each item. */
public record RelatedObjectLookup(String id, String displayName, String property,
        RuleDirection direction, QualifierCondition condition, AdditionalRelation additionalRelation,
        int limit, boolean includeSubclasses, List<String> excludedTypes) implements ConfiguredLookup {

    public RelatedObjectLookup {
        displayName = displayName == null ? "" : displayName.strip();
        ConfiguredLookup.validateIdentity(id, displayName);
        if (!WikidataIds.isPid(property) || direction == null) {
            throw new IllegalArgumentException("Choose a Wikidata property and direction for the lookup.");
        }
        if (condition != null && !condition.complete()) {
            throw new IllegalArgumentException("Complete the statement qualifier filter.");
        }
        if (additionalRelation != null && (!WikidataIds.isPid(additionalRelation.propertyPid())
                || !additionalRelation.absentPropertyPid().isEmpty()
                && !WikidataIds.isPid(additionalRelation.absentPropertyPid()))) {
            throw new IllegalArgumentException("The additional relationship and its filter need Wikidata properties.");
        }
        if (limit < 0) throw new IllegalArgumentException("The limit must be zero or a positive whole number.");
        excludedTypes = excludedTypes == null ? List.of() : List.copyOf(excludedTypes);
        if (excludedTypes.stream().anyMatch(type -> !WikidataIds.isQid(type))) {
            throw new IllegalArgumentException("Excluded types must be Wikidata items.");
        }
    }

    @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }

    @Override public List<ParameterDescriptor> parameters() { return List.of(); }

    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, WikidataDatasourceProvider.ID);
    }

    @Override public Optional<MethodDeclaration> methodDeclaration() {
        return Optional.of(new MethodDeclaration(displayName, SourceBindingSlot.PRIMARY_FIELD_VALUE, List.of(
                new MethodArgument("Item", "startingInstance", "Selected starting instance", "", false),
                new MethodArgument("List<Item>", "typesToKeep", "Wikidata types for this starting instance", "", false))));
    }

    @Override public String contributionInput(SourceBinding binding) {
        return additionalRelation == null ? property : property + " and " + additionalRelation.propertyPid();
    }

    @Override public SourceEffect effect(SourceBinding binding) {
        return SourceEffect.of(displayName, List.of(SourceEffect.Stage.GENERATE), SourceEffect.change(SourceEffect.Kind.FILL));
    }

    public static boolean namesLookup(SourceBinding binding) {
        return binding != null && binding.target().scope() == BindingScope.FIELD_VALUE
                && ConfiguredLookup.namesLookup(binding.recipe());
    }

    public static RelatedObjectLookup of(GeneratedProjectModel project, SourceBinding binding) {
        if (!namesLookup(binding) || project == null) return null;
        var method = ModelSourceExecutionPlan.declaration(project, binding.recipe());
        return method != null && method.configuredLookup() instanceof RelatedObjectLookup lookup ? lookup : null;
    }

    public static RelatedObjectLookup of(GeneratedProjectModel project, GeneratedFieldModel field) {
        return of(project, FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE));
    }

    public String bindingProblem(GeneratedFieldModel field, SourceBinding binding) {
        if (binding.target().contextual() || !binding.recipe().parameters().isEmpty()
                || field.type() != FieldType.ENTITY || field.cardinality() != FieldCardinality.COLLECTION
                || field.mapping().productionKind() != FieldProductionKind.CHILD_OBJECTS) {
            return "A Wikidata related-object lookup needs a list of related objects and starting instances.";
        }
        if (field.mapping().startingSubjects() == null) {
            return "Choose the starting instances and the types to keep.";
        }
        return "";
    }

    /** Reduce the call to the existing related-object acquisition rule. This copy
     * belongs to compilation only, so no caller stores the method's settings. */
    public GeneratedFieldModel acquisitionField(GeneratedFieldModel field) {
        var copy = field.copy();
        copy.sourceBindings().removeIf(RelatedObjectLookup::namesLookup);
        var mapping = copy.mapping();
        mapping.sourceType(FieldSourceType.SPARQL);
        mapping.propertyPid(property);
        mapping.direction(direction);
        mapping.qualifierCondition(condition);
        mapping.additionalRelation(additionalRelation);
        mapping.limit(limit);
        mapping.includeRelatedSubclasses(includeSubclasses);
        mapping.excludedTypeQids().clear();
        mapping.excludedTypeQids().addAll(excludedTypes);
        return copy;
    }
}
