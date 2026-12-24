package domain.build;

import domain.config.ConfigurationReferenceInventory;
import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedProjectModel;
import domain.config.GraphConfigurationProjection;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphTraversalDirection;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Read-only paths through the applied configuration. The datasource index points at these rules. */
public final class ConfigurationPaths {
    public record Destination(String className, BindingScope scope, String field) {
        public String section() {
            return switch (scope) {
                case CLASS_POPULATION -> "Population";
                case GROUP_POPULATION -> "Group template";
                case CLASS_IDENTITY -> "Identity";
                case CLASS_NAMES -> "Display name";
                case SOURCE_CORRESPONDENCE -> "Article correspondence";
                case FIELD_VALUE -> field;
                case CLASS_ACTION -> field.isBlank() ? "Open map" : field;
                case DOCUMENT_EVIDENCE -> scope.label();
            };
        }

        public String caption() { return className + " → " + section(); }
    }

    public record Rule(Destination destination, String datasource, BuildSources.Item item, int occurrence) {
        public String caption(Function<String, String> labels) {
            return item.caption(labels);
        }

        public String pathCaption(Function<String, String> labels) {
            var mapping = item.mapping();
            if (mapping.source() != null && mapping.output().equals(destination.section())) {
                return mapping.source().operation().displayName();
            }
            return caption(labels);
        }

        public List<Destination> inputs() {
            return item.mapping().references().stream()
                    .filter(ref -> ref.relation() == ConfigurationReferenceInventory.Relation.DATASOURCE_INPUT
                            && ConfigurationReferenceInventory.ARTICLE_CORRESPONDENCE_INPUT.equals(ref.target().name()))
                    .map(ref -> new Destination(ref.target().className(), BindingScope.SOURCE_CORRESPONDENCE, ""))
                    .distinct().toList();
        }

        public String description(Function<String, String> labels) {
            var mapping = item.mapping();
            var lines = new ArrayList<String>();
            lines.add("Datasource: " + datasource);
            lines.add(item.how());
            if (!mapping.effect().reads().isBlank()) lines.add("Reads: " + mapping.effect().reads());
            lines.add("Configured at: " + mapping.configuredAt());
            lines.add(item.when());
            lines.add("Build: " + mapping.buildPlacement());
            lines.addAll(mapping.referencedInputs());
            if (!mapping.settings().isEmpty()) lines.add("Settings");
            appendSettings(lines, mapping.settings(), "  ");
            return BuildSources.withSavedLabels(String.join("\n", lines), labels);
        }
    }

    public record GraphProducer(Destination destination, GraphDiscoveryConfiguration graph,
                                String placement) {
        public Destination start() {
            String owner = graph.startNode().qidSourceClass();
            return owner.isBlank() ? null : population(owner);
        }

        /** Properties and entities are named through the lookups given, keeping their ids beside the names. */
        public String description(Function<String, String> propertyNames, Function<String, String> entityNames) {
            Function<String, String> property = pid -> GraphConfigurationProjection.labelled(pid, propertyNames.apply(pid));
            Function<String, String> entity = qid -> GraphConfigurationProjection.labelled(qid, entityNames.apply(qid));
            var start = graph.startNode();
            var lines = new ArrayList<String>();
            lines.add("Starts from " + (start.qidSourceClass().isBlank()
                    ? start.populationSelection() : "loaded " + start.qidSourceClass() + " instances"));
            for (var node : graph.nextNodes()) {
                lines.add("Follow " + String.join(" or ", node.edges().stream().map(edge ->
                        property.apply(edge.property().relationId()) + " (" + direction(edge.direction()) + ")").toList()));
                var evidence = node.evidenceCondition();
                if (evidence != null) {
                    lines.add("Check " + evidence.name());
                    evidence.evidencePaths().forEach(path -> lines.add("  Read " + property.apply(path.relation().relationId())
                            + " (" + direction(path.direction()) + ", up to " + path.maximumDepth() + ")"));
                    evidence.tests().forEach(test -> lines.add("  " + GraphConfigurationProjection
                            .evidenceTestCaption(test, property, entity)));
                }
                if (destination.className().equals(node.populationClass())) {
                    lines.add(node.populationOperation() == GraphDiscoveryConfiguration.PopulationOperation.ADD
                            ? "Add to " + destination.className() : "Narrow " + destination.className());
                    break;
                }
            }
            lines.add("Build: " + placement);
            return String.join("\n", lines);
        }

        private static String direction(GraphTraversalDirection value) {
            return value == GraphTraversalDirection.INCOMING ? "incoming" : "outgoing";
        }
    }

    public record Path(Destination destination, List<Rule> rules, List<GraphProducer> graphs, String membershipPolicy) {
        public Path {
            rules = List.copyOf(rules);
            graphs = List.copyOf(graphs);
        }

        public String overview(Function<String, String> labels) {
            var lines = new ArrayList<String>();
            graphs.forEach(graph -> lines.add(graph.graph().name()));
            rules.forEach(rule -> lines.add(rule.datasource() + " — " + rule.caption(labels)));
            if (!membershipPolicy.isBlank()) lines.add("Membership policy");
            return String.join("\n", lines);
        }
    }

    private final Map<Destination, Path> paths;
    private final List<Rule> rules;

    private ConfigurationPaths(Map<Destination, Path> paths, List<Rule> rules) {
        this.paths = paths;
        this.rules = List.copyOf(rules);
    }

    public List<Path> paths() { return List.copyOf(paths.values()); }
    public List<Rule> rules() { return rules; }
    public Path path(Destination destination) { return paths.get(destination); }

    public static ConfigurationPaths of(GeneratedProjectModel model, List<BuildSources.Source> sources) {
        Map<Destination, List<Rule>> byDestination = new LinkedHashMap<>();
        var rules = new ArrayList<Rule>();
        for (var row : BuildSources.rows(sources)) {
            for (var item : row.items()) {
                var mapping = item.mapping();
                var scope = mapping.source() == null
                        ? (mapping.fieldPath().isBlank() ? BindingScope.CLASS_POPULATION : BindingScope.FIELD_VALUE)
                        : mapping.source().target().scope();
                var destination = new Destination(row.className(), scope, mapping.fieldPath());
                var rule = new Rule(destination, row.source(), item, rules.size());
                rules.add(rule);
                byDestination.computeIfAbsent(destination, ignored -> new ArrayList<>()).add(rule);
            }
        }
        Map<Destination, List<GraphProducer>> graphs = new LinkedHashMap<>();
        var inventory = ConfigurationReferenceInventory.of(model);
        for (var reference : inventory.references()) {
            if (reference.relation() != ConfigurationReferenceInventory.Relation.GRAPH_OUTPUT_CLASS) continue;
            var owner = model.findClassById(reference.source().declarationId());
            var graph = owner.graphSource().configurationFor(owner.className());
            var output = population(reference.target().className());
            String placement = String.join("; ", model.buildOperations().stream()
                    .filter(step -> step.target(model) == owner).map(step -> step.describe(model)).toList());
            graphs.computeIfAbsent(output, ignored -> new ArrayList<>()).add(
                    new GraphProducer(output, graph, placement.isBlank() ? "Not scheduled for this Build" : placement));
            byDestination.putIfAbsent(output, List.of());
        }
        Map<Destination, Path> paths = new LinkedHashMap<>();
        byDestination.forEach((destination, contributors) -> {
            String policy = "";
            if (MembershipBuild.manages(model, destination.className(), destination.field())) {
                var owner = model.findClass(destination.className());
                var field = owner.effectiveFields(model).stream().filter(value ->
                        value.name().equals(destination.field())).findFirst().orElseThrow();
                policy = CorroboratedMembershipInputs.describe(model, owner, field);
            }
            paths.put(destination, new Path(destination, contributors, graphs.getOrDefault(destination, List.of()), policy));
        });
        return new ConfigurationPaths(paths, rules);
    }

    /**
     * The checked-in text form of the given paths: each destination's overview, then its rules, graph
     * producers and membership policy, in the order the graph lists them.
     */
    public String report(String title, List<Destination> destinations, Function<String, String> labels,
                         Function<String, String> propertyNames) {
        var report = new StringBuilder("# ").append(title).append("\n");
        for (var destination : destinations) {
            var path = path(destination);
            report.append("\n").append(destination.caption()).append("\n")
                    .append(path.overview(labels)).append("\n");
            path.graphs().forEach(graph -> report.append("\n").append(graph.graph().name()).append("\n")
                    .append(graph.description(propertyNames, labels)).append("\n"));
            path.rules().forEach(rule -> {
                report.append("\n").append(rule.caption(labels)).append("\n")
                        .append(rule.description(labels)).append("\n");
                rule.inputs().forEach(input -> report.append("Uses ").append(input.caption()).append("\n"));
            });
            if (!path.membershipPolicy().isBlank()) {
                report.append("\nMembership policy\n").append(path.membershipPolicy()).append("\n");
            }
        }
        return report.toString();
    }

    /**
     * Property names from the local Wikidata property cache. A missing or unreadable cache leaves
     * properties shown by their ids; it never stops the paths from being shown.
     */
    public static Map<String, String> propertyNames(File cache) {
        var names = new HashMap<String, String>();
        if (!cache.isFile()) return names;
        try {
            new wikidata.explore.WikidataPropertyStore(cache).read()
                    .forEach(property -> names.put(property.pid(), property.label()));
        } catch (IOException unreadable) {
            names.clear();
        }
        return names;
    }

    private static Destination population(String className) {
        return new Destination(className, BindingScope.CLASS_POPULATION, "");
    }

    private static void appendSettings(List<String> lines, List<ConfigurationElement> settings, String indent) {
        for (var setting : settings) {
            lines.add(indent + setting.caption());
            appendSettings(lines, setting.children(), indent + "  ");
        }
    }
}
