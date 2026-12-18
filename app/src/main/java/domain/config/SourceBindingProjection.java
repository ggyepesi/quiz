package domain.config;

import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.SourceEffect;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static domain.config.ConfigurationNode.Kind.STORED_CONFIGURATION;

/** Displays a stored binding's effect alongside its provider-owned settings. */
final class SourceBindingProjection {
    private SourceBindingProjection() { }

    /** The node key of a binding's folded provider settings. */
    static final String SETTINGS = "settings";

    static ConfigurationNode node(ConfigurationNode.Id id,
            ConfigurationReferenceInventory.BindingSite site, DatasourceRegistry registry,
            String detail, String prefix, boolean separateAdvanced, boolean distinguishRecipe) {
        return node(id, site, registry, detail, prefix, separateAdvanced, distinguishRecipe, ignored -> null);
    }

    static ConfigurationNode node(ConfigurationNode.Id id,
            ConfigurationReferenceInventory.BindingSite site, DatasourceRegistry registry,
            String detail, String prefix, boolean separateAdvanced, boolean distinguishRecipe,
            Function<String, TextSource> textSource) {
        var binding = site.binding();
        DatasourceOperation operation;
        String provider;
        try {
            operation = binding.resolve(registry);
            provider = registry.provider(binding.recipe().providerId()).orElseThrow().displayName();
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            return new ConfigurationNode(id, STORED_CONFIGURATION,
                    prefix + binding.recipe().providerId() + " › "
                            + binding.recipe().operationId() + " — unavailable",
                    detail, null, site, List.of());
        }
        var title = prefix + provider + " — " + operation.displayName();
        var children = new ArrayList<ConfigurationNode>();
        try {
            var effect = ModelSourceExecutionPlan.prepareStep(binding, operation, textSource).effect();
            // A repeated recipe kind is told apart by what it reads; the title then carries
            // it, and the Reads row would only say it again.
            boolean readsInTitle = distinguishRecipe && !effect.reads().isBlank();
            if (readsInTitle) title += " — " + effect.reads();
            for (var element : effect.descriptionElements()) {
                if (readsInTitle && element.key().equals(SourceEffect.READS)) continue;
                children.add(elementNode(childId(id, "description"), detail, site, element));
            }
            // The exact provider settings are one expand away, so the binding reads as its
            // three description rows at a glance.
            var settings = operation.configurationElements(binding).stream()
                    .filter(element -> !separateAdvanced || !element.advanced())
                    .toList();
            if (!settings.isEmpty()) {
                var settingsId = childId(id, SETTINGS);
                children.add(new ConfigurationNode(settingsId, STORED_CONFIGURATION, "Settings",
                        detail, null, site, settings.stream()
                                .map(element -> elementNode(settingsId, detail, site, element)).toList()));
            }
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            title += " — invalid configuration";
        }
        return new ConfigurationNode(id, STORED_CONFIGURATION, title,
                detail, null, site, children);
    }

    private static ConfigurationNode elementNode(ConfigurationNode.Id parent, String detail,
            ConfigurationReferenceInventory.BindingSite site, ConfigurationElement element) {
        var id = childId(parent, element.key());
        return new ConfigurationNode(id, STORED_CONFIGURATION, element.caption(), detail, null, site,
                element.children().stream().map(child -> elementNode(id, detail, site, child)).toList());
    }

    private static ConfigurationNode.Id childId(ConfigurationNode.Id id, String key) {
        return new ConfigurationNode.Id(id.declarationId(), id.path(), id.key() + "/" + key);
    }
}
