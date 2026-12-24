package domain.datasource.api;

import java.util.List;
import java.util.Optional;

/** A separately configurable capability of a datasource provider. */
public interface DatasourceOperation {
    String id();
    String displayName();
    BindingScope scope();
    List<ParameterDescriptor> parameters();
    SourceValueSchema outputSchema();

    /** A public signature that may be exposed by a datasource class. */
    default Optional<MethodDeclaration> methodDeclaration() { return Optional.empty(); }

    record MethodDeclaration(String name, SourceBindingSlot defaultSlot, List<MethodArgument> arguments) {
        public MethodDeclaration {
            arguments = List.copyOf(arguments);
        }
    }

    /** One method input, including inputs supplied by the owning record instead of recipe parameters. */
    record MethodArgument(String type, String name, String description, String help, boolean optional) {
        public static MethodArgument parameter(String type, String name, ParameterDescriptor parameter) {
            return new MethodArgument(type, name, parameter.label(), parameter.help(), !parameter.required());
        }

        public String declaration() { return type + " " + name; }
    }

    /** How this capability contributes, independent of the particular fields it maps.
     *  Operations with the same method may share a contribution in a configuration view. */
    record ContributionMethod(String name, String how) { }

    default ContributionMethod contributionMethod() {
        return new ContributionMethod(displayName(), displayName());
    }

    /** Short source side of a mapping; blank uses the compiled read description. */
    default String contributionInput(SourceBinding binding) { return ""; }

    /** The short label of one configured recipe of this operation, as a list child or
     *  tree node names it. Operations whose parameters identify the recipe (a table, an
     *  infobox row) override this; every other recipe is named by the operation. */
    default String summary(SourceBinding binding) { return displayName(); }

    /** Source records an execution consumes, distinct from recipe parameters. */
    default List<SourceReferenceSchema> inputReferences() { return List.of(); }

    /**
     * Model classes and fields named by one configured recipe.
     *
     * <p>A recipe is provider-owned grammar.  Model navigation, validation and rename
     * therefore ask the operation for these typed references instead of decoding its
     * parameter map.  Source-native inputs remain {@link #inputReferences()}; the
     * model-layer inventory separately resolves prepared input requirements such as an
     * article correspondence.</p>
     */
    default List<ModelConfigurationReference> configurationReferences(SourceBinding binding) {
        return modelFieldInputs(binding);
    }

    /** Fields of the binding's owning class named by its model-field parameters. */
    default List<ModelConfigurationReference> modelFieldInputs(SourceBinding binding) {
        return parameters().stream()
                .filter(parameter -> parameter.kind() == ParameterDescriptor.Kind.MODEL_FIELD)
                .flatMap(parameter -> {
                    String path = parameter.effectiveValue(binding.recipe().parameter(parameter.key())).strip();
                    if (path.isEmpty()) return java.util.stream.Stream.empty();
                    return java.util.stream.Stream.of(ModelConfigurationReference.fieldParameterReference(
                            binding.target().className(), path, parameter.label(), "", parameter.key(),
                            parameter.required()));
                })
                .toList();
    }

    /**
     * Provider-owned visible structure of one stored recipe.
     *
     * <p>The default covers ordinary declarative parameters. Structural grammars such
     * as relation routes override this so the configuration tree never parses their
     * persisted representation.</p>
     */
    default List<ConfigurationElement> configurationElements(SourceBinding binding) {
        if (binding == null) return List.of();
        return parameters().stream().map(parameter -> {
            String stored = binding.recipe().parameter(parameter.key());
            String value = parameter.displayValue(stored);
            if (value.isBlank() && !parameter.required() && !parameter.advanced()) return null;
            String caption = parameter.label() + ": " + (value.isBlank() ? "not configured" : value);
            String summary = !parameter.advanced() ? ""
                    : parameter.usesDefault(stored) ? parameter.label() : caption;
            return new ConfigurationElement(parameter.key(), caption, List.of(), summary);
        }).filter(java.util.Objects::nonNull).toList();
    }

    default boolean hasAdvancedSettings() {
        return parameters().stream().anyMatch(ParameterDescriptor::advanced);
    }

    /**
     * What one stored recipe of this operation reads, when it runs and what it may change.
     *
     * <p>The default reads the binding's stored slot and this operation's declared output.
     * Operations whose behaviour depends on their own parameters (Build-time application,
     * instance recipes, an owner restriction) override it from those stored parameters.</p>
     */
    default SourceEffect effect(SourceBinding binding) {
        if (binding == null) throw new IllegalArgumentException("binding is required");
        return SourceEffect.forSlot(binding.target().slot(), reads(binding), outputSchema());
    }

    /** What the recipe reads: its own summary when that names the recipe, otherwise the
     *  operation with the visible configuration that identifies it (e.g. the property). */
    default String reads(SourceBinding binding) {
        String summary = summary(binding);
        if (!summary.equals(displayName())) return summary;
        String configured = String.join(", ", configurationElements(binding).stream()
                .map(ConfigurationElement::caption).toList());
        return configured.isBlank() ? displayName() : displayName() + " — " + configured;
    }

    /** Interpret one durable recipe. Providers override when their parameters form a
     * typed executable specification; callers never decode provider keys themselves. */
    default PreparedSourceOperation prepare(SourceBinding binding) {
        if (binding == null) throw new IllegalArgumentException("binding is required");
        return new PreparedSourceOperation(binding.recipe().providerId(), displayName(),
                PreparedSourceOperation.Execution.RETAIN, displayName(),
                binding.recipe().parameters(), null);
    }
}
