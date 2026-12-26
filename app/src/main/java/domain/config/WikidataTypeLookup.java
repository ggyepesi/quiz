package domain.config;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationRequest;
import wikidata.WikidataIds;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Finds members of the Wikidata types supplied by the calling class. */
public record WikidataTypeLookup(String id, String displayName, boolean includeSubclasses)
        implements ConfiguredLookup, ClassPopulationOperation {
    public static final String TYPES = "types";
    private static final ParameterDescriptor TYPE_ARGUMENT = ParameterDescriptor.reference(TYPES,
            "Wikidata types", true, "", "Keep items of these types.",
            new SourceReferenceSchema(EntityRef.WIKIDATA, SourceReferenceSchema.Kind.ENTITY, true));

    public WikidataTypeLookup {
        displayName = displayName == null ? "" : displayName.strip();
        ConfiguredLookup.validateIdentity(id, displayName);
    }

    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() { return List.of(TYPE_ARGUMENT); }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    @Override public Optional<MethodDeclaration> methodDeclaration() {
        return Optional.of(new MethodDeclaration(displayName, SourceBindingSlot.CLASS_POPULATION,
                List.of(MethodArgument.parameter("List<Item>", TYPES, TYPE_ARGUMENT))));
    }

    public static List<String> types(SourceRecipe recipe) {
        if (recipe == null) return List.of();
        return Arrays.stream(recipe.parameter(TYPES).split("[,\\s]+"))
                .filter(token -> !token.isEmpty()).map(token -> token.toUpperCase(Locale.ROOT)).distinct().toList();
    }

    public Map<String, String> arguments(List<String> types) {
        return Map.of(TYPES, String.join(",", types));
    }

    @Override public PopulationRequest selection(SourceRecipe recipe) {
        List<String> types = types(recipe);
        if (types.isEmpty() || types.stream().anyMatch(type -> !WikidataIds.isQid(type))) {
            throw new IllegalArgumentException("Choose at least one valid Wikidata type.");
        }
        return PopulationRequest.relation(EntityRef.WIKIDATA, MembershipPattern.INSTANCE_OF,
                types.stream().map(EntityRef::wikidata).toList(), includeSubclasses);
    }

    public EntityBound membership(SourceRecipe recipe) {
        var selection = selection(recipe);
        return EntityBound.relation(selection.relationId(),
                selection.values().stream().map(EntityRef::id).toList(), selection.includeDescendants());
    }

    public static WikidataTypeLookup of(GeneratedProjectModel project, SourceRecipe recipe) {
        if (!ConfiguredLookup.namesLookup(recipe)) return null;
        var method = ModelSourceExecutionPlan.declaration(project, recipe);
        return method != null && method.configuredLookup() instanceof WikidataTypeLookup lookup ? lookup : null;
    }
}
