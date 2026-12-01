package domain.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/** Projects the reference inventory into the same Uses and Used by branches for each editor. */
public final class ConfigurationReferenceProjection {
    static final String DETAIL = "reference";
    public static final String TEXT_SOURCE_OVERVIEW = "text-source-overview";

    private ConfigurationReferenceProjection() { }

    public static ConfigurationNode forTextSource(
            GeneratedProjectModel project, TextSource text) {
        var site = ConfigurationReferenceInventory.textSourceSite(text);
        List<ConfigurationNode> children = new ArrayList<>();
        children.add(new ConfigurationNode(id(site, "definition"),
                ConfigurationNode.Kind.STORED_CONFIGURATION, "Definition", "definition", List.of()));
        children.add(new ConfigurationNode(id(site, TEXT_SOURCE_OVERVIEW),
                ConfigurationNode.Kind.INVENTORY_SUMMARY, "Overview", TEXT_SOURCE_OVERVIEW, List.of()));
        if (project != null) {
            var inventory = ConfigurationReferenceInventory.of(project);
            usedBy(site, inventory.referencesToTextSource(text)).ifPresent(children::add);
        }
        return new ConfigurationNode(id(site, "text-source"),
                ConfigurationNode.Kind.STORED_CONFIGURATION, "Text source", "definition", children);
    }

    static Optional<ConfigurationNode> uses(ConfigurationReferenceInventory.Site owner,
            List<ConfigurationReferenceInventory.Reference> references) {
        return group(owner, "needs", "Uses", references, true);
    }

    static Optional<ConfigurationNode> usedBy(ConfigurationReferenceInventory.Site owner,
            List<ConfigurationReferenceInventory.Reference> references) {
        return group(owner, "used-by", "Used by", references, false);
    }

    private static Optional<ConfigurationNode> group(ConfigurationReferenceInventory.Site owner,
            String key, String caption, List<ConfigurationReferenceInventory.Reference> references,
            boolean outgoing) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<ConfigurationNode> children = new ArrayList<>();
        for (var reference : references) {
            if (reference.relation() == ConfigurationReferenceInventory.Relation.SOURCE_BINDING_TARGET)
                continue;
            var endpoint = outgoing ? reference.target() : reference.source();
            String unique = reference.relation() + "|" + endpoint + "|" + reference.role();
            if (!seen.add(unique)) continue;
            String role = reference.relation() == ConfigurationReferenceInventory.Relation.EXTENDS
                    ? (outgoing ? ClassConfigurationProjection.SUPERCLASS_LABEL : "Subclass") : reference.role();
            children.add(new ConfigurationNode(id(owner, key + ":" + unique),
                    ConfigurationNode.Kind.REFERENCE,
                    role + ": " + endpoint.displayName(), DETAIL, endpoint, List.of()));
        }
        return children.isEmpty() ? Optional.empty() : Optional.of(new ConfigurationNode(
                id(owner, key), ConfigurationNode.Kind.REFERENCE, caption, DETAIL, children));
    }

    private static ConfigurationNode.Id id(ConfigurationReferenceInventory.Site owner, String key) {
        return new ConfigurationNode.Id(owner.declarationId(), owner.fieldPath(), key);
    }
}
