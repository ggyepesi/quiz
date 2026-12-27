package domain.workbench.execution.ui;

import domain.build.ConfigurationPaths;
import domain.config.ConfigurationReferenceInventory;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.config.MembershipPattern;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceEffect;
import graphview.GraphViewModel;
import graphview.GraphViewModel.EdgeKind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Structural overview of the same saved rules and references used by the configuration paths. */
final class ConfigurationGraphOverview {
    record Detail(String title, String explanation, Object path) { }
    record View(GraphViewModel model, Map<String, Detail> details) { }
    private record Endpoints(String source, String target) { }
    private record Connection(Endpoints endpoints, EdgeKind kind, String label, Detail detail) { }

    private final Map<String, GraphViewModel.Node> nodes = new LinkedHashMap<>();
    private final Map<String, Detail> details = new LinkedHashMap<>();
    private final Map<String, String> fieldOwners = new LinkedHashMap<>();
    private final List<Connection> connections = new ArrayList<>();
    private final ConfigurationPaths paths;
    private final Function<String, String> names;

    ConfigurationGraphOverview(GeneratedProjectModel project, ConfigurationPaths paths,
            Function<String, String> names, Function<String, String> properties) {
        this.paths = paths;
        this.names = names;
        var pathsByClass = paths.paths().stream().collect(Collectors.groupingBy(path -> path.destination().className()));
        for (var clazz : project.classes()) {
            List<ConfigurationPaths.Path> classPaths = pathsByClass.getOrDefault(clazz.className(), List.of());
            addClass(project, clazz, classPaths);
            addFields(clazz.className(), "", clazz.fields());
            // A compiled source can target a contextual field on a producing class.
            for (var path : classPaths) {
                if (path.destination().scope() == BindingScope.FIELD_VALUE) {
                    addField(path.destination(), "");
                }
            }
        }
        for (var template : project.groupTemplates()) {
            if (template.groupSource() == null && !template.groupsSavedValues()) continue;
            addNode(groupTemplateId(template.name()), "Group template · " + template.name(), 1,
                    GraphViewModel.State.DEFAULT, template.name() + " groups use loaded "
                            + template.memberClassName() + " members.", null);
        }
        var groupFields = new HashSet<Endpoints>();
        for (var reference : ConfigurationReferenceInventory.of(project).references()) {
            var from = reference.source();
            var to = reference.target();
            switch (reference.relation()) {
                case EXTENDS -> connect(from.className(), to.className(), EdgeKind.INHERITANCE, "extends",
                        from.className() + " inherits the declared fields of " + to.className() + ".",
                        classPath(from.className()));
                case ENTITY_FIELD_TARGET, OWNED_COMPONENT_TARGET -> connect(from.displayName(), to.className(),
                        EdgeKind.FIELD, "accepts", "The declared field type is " + to.className() + ".",
                        fieldPath(from.className(), from.fieldPath()));
                case GROUP_MEMBERS_FIELD -> {
                    groupFields.add(new Endpoints(from.className(), to.displayName()));
                    var path = fieldPath(to.className(), to.fieldPath());
                    boolean policy = path != null && !paths.path(path).membershipPolicy().isBlank();
                    connect(from.className(), to.displayName(), EdgeKind.FIELD, "uses as members",
                            "This field holds the group's members."
                                    + (policy ? "\n\n" + paths.path(path).membershipPolicy() : ""),
                            policy ? new ConfigurationPathsView.MembershipPolicy(path) : path);
                }
                case GROUP_MEMBER_CLASS -> {
                    String id = groupTemplateId(from.name());
                    if (nodes.containsKey(id)) connect(id, to.className(), EdgeKind.FIELD, "links members from",
                            to.className() + " supplies the loaded members.", null);
                }
                case GROUP_MEMBERSHIP_INHERITANCE_FIELD -> connect(groupTemplateId(from.name()), to.displayName(),
                        EdgeKind.FIELD, "inherits membership through",
                        "A member without a group joins the groups of the member linked by this field.",
                        fieldPath(to.className(), to.fieldPath()));
                case GROUP_STORED_TEXT_SET_FIELD -> connect(to.displayName(), groupTemplateId(from.name()),
                        EdgeKind.FIELD, "groups by saved values",
                        "Instances with the same set of saved values share a group.",
                        fieldPath(to.className(), to.fieldPath()));
                case GROUP_STORED_REFERENCE_FIELD -> connect(to.displayName(), groupTemplateId(from.name()),
                        EdgeKind.FIELD, "groups by saved values",
                        "A card joins each group that matches one of its saved references.",
                        fieldPath(to.className(), to.fieldPath()));
                case GROUP_REFERENCE_SUBGROUP_FIELD -> {
                    var template = project.findGroupTemplate(from.declarationId());
                    var source = template == null ? null : template.source(project);
                    if (source != null) {
                        connect(to.displayName(), source.className(), EdgeKind.FIELD, "supplies subgroup members",
                                "Each non-empty collection supplies a subgroup within the configured parent group.",
                                fieldPath(to.className(), to.fieldPath()));
                    }
                }
                case GROUP_CHILDREN_FIELD -> {
                    groupFields.add(new Endpoints(from.className(), to.displayName()));
                    connect(from.className(), to.displayName(), EdgeKind.FIELD, "uses as child groups",
                            "This field holds the group's child groups.", fieldPath(to.className(), to.fieldPath()));
                }
                case GROUP_PARENT_FIELD -> {
                    groupFields.add(new Endpoints(from.className(), to.displayName()));
                    connect(from.className(), to.displayName(), EdgeKind.FIELD, "reads parent links",
                            "Build uses these parent links to place groups in the selected population.",
                            fieldPath(to.className(), to.fieldPath()));
                }
                case AGGREGATE_SOURCE, TRANSFORMATION_INPUT -> connect(to.className(), from.className(),
                        EdgeKind.DEFAULT, reference.relation() == ConfigurationReferenceInventory.Relation.TRANSFORMATION_INPUT
                                ? "supplies transformation input" : "supplies rows",
                        reference.role() + " — " + to.displayName(), classPath(from.className()));
                default -> { }
            }
        }
        for (var clazz : project.classes()) {
            for (var field : clazz.fields()) {
                var template = project.findGroupTemplate(field.membershipTemplateId());
                if (template == null) continue;
                String groupNode = template.groupSource() != null || template.groupsSavedValues()
                        ? groupTemplateId(template.name())
                        : template.source(project) == null ? "" : template.source(project).className();
                if (groupNode.isEmpty()) continue;
                connect(clazz.className() + "." + field.name(), groupNode, EdgeKind.FIELD,
                        field.membershipValueField().isEmpty() ? "member of" : "reads group values",
                        field.groupMembershipDescription(template),
                        fieldPath(clazz.className(), field.name()));
            }
        }
        fieldOwners.forEach((field, owner) -> {
            if (!groupFields.contains(new Endpoints(owner, field))) {
                var detail = details.get(field);
                connect(owner, field, EdgeKind.FIELD, "has field", detail.explanation(), detail.path());
            }
        });
        for (var path : paths.paths()) {
            for (var producer : path.graphs()) {
                String graphClass = producer.graph().name();
                String explanation = producer.description(properties, names);
                if (producer.start() != null) {
                    connect(producer.start().className(), graphClass, EdgeKind.DEFAULT,
                            "seeds graph discovery", explanation, producer);
                } else if (!producer.graph().startNode().populationSelection().isBlank()) {
                    String name = producer.graph().startNode().populationSelection();
                    String id = "selection:" + name;
                    if (!nodes.containsKey(id)) {
                        addNode(id, "Selection · " + name, 0, GraphViewModel.State.DEFAULT,
                                "The saved population “" + name + "” supplies starting instances for graph discovery.", null);
                    }
                    connect(id, graphClass, EdgeKind.DEFAULT, "seeds graph discovery", explanation, producer);
                }
                connect(graphClass, path.destination().className(), EdgeKind.DEFAULT,
                        "sets population", explanation, producer);
            }
            path.rules().forEach(this::addContribution);
        }
    }

    private void addClass(GeneratedProjectModel project, GeneratedClassModel clazz,
            List<ConfigurationPaths.Path> classPaths) {
        String name = clazz.className();
        var pattern = MembershipPattern.of(clazz, project);
        String explanation = clazz.classKind().label() + (clazz.isImported() ? " · Imported from " + clazz.importedFrom() : "")
                + "\n" + pattern.label();
        var group = GroupTemplate.effectiveMemberSource(project, clazz);
        if (group != null) explanation += "\nMembers field: " + group.membersField();
        if (!classPaths.isEmpty()) {
            var classSettings = classPaths.stream().filter(path -> path.destination().scope() != BindingScope.FIELD_VALUE)
                    .map(path -> path.destination().section() + "\n" + path.overview(names)).toList();
            if (!classSettings.isEmpty()) explanation += "\n\n" + String.join("\n\n", classSettings);
        }
        String caption = name;
        if (project.groupAcquisitionRecord(name)) {
            var template = GroupTemplate.forSource(project, clazz);
            caption = "Group template · " + template.name();
            explanation = "Description class: Void\nMember class: " + template.memberClassName();
        }
        addNode(name, caption, MembershipPattern.superclassOnlyInConfiguration(clazz, project) ? 3 : 1,
                GraphViewModel.State.DEFAULT, explanation, classPaths.isEmpty() ? null : name);
    }

    private void addFields(String owner, String prefix, List<GeneratedFieldModel> fields) {
        for (var field : fields) {
            String path = prefix + field.name();
            addField(new ConfigurationPaths.Destination(owner, BindingScope.FIELD_VALUE, path),
                    field.cardinality() + " · " + field.type());
            addFields(owner, path + ".", field.fields());
        }
    }

    private void addField(ConfigurationPaths.Destination destination, String type) {
        String owner = destination.className();
        String id = fieldId(destination);
        if (nodes.containsKey(id)) return;
        var path = paths.path(destination);
        String label = "Field · " + destination.section();
        addNode(id, label, 2, GraphViewModel.State.DEFAULT,
                owner + " → " + destination.section()
                        + (type.isBlank() ? "" : "\n" + type)
                        + (path == null ? "" : "\n\n" + path.overview(names)), path == null ? null : destination);
        fieldOwners.put(id, owner);
    }

    private ConfigurationPaths.Destination fieldPath(String owner, String field) {
        var destination = new ConfigurationPaths.Destination(owner, BindingScope.FIELD_VALUE, field);
        return paths.path(destination) == null ? null : destination;
    }

    private Object classPath(String name) {
        var detail = details.get(name);
        return detail == null ? null : detail.path();
    }

    private static String groupTemplateId(String name) { return "group-template:" + name; }

    private static String fieldId(ConfigurationPaths.Destination field) {
        return field.className() + "." + field.field();
    }

    private void addContribution(ConfigurationPaths.Rule rule) {
        String source = "datasource:" + rule.datasource();
        if (!nodes.containsKey(source)) {
            addNode(source, rule.datasource(), 0, GraphViewModel.State.FRONTIER,
                    "Select an outgoing arrow to see what " + rule.datasource() + " contributes.", null);
        }
        var destination = rule.destination();
        boolean field = destination.scope() == BindingScope.FIELD_VALUE;
        String target = switch (destination.scope()) {
            case FIELD_VALUE -> fieldId(destination);
            case GROUP_POPULATION -> groupTemplateId(destination.className());
            default -> destination.className();
        };
        var mapping = rule.item().mapping();
        String caption = switch (destination.scope()) {
            case CLASS_POPULATION -> "finds instances";
            case GROUP_POPULATION -> "finds groups";
            case CLASS_IDENTITY, CLASS_NAMES -> "supplies names or identity";
            case SOURCE_CORRESPONDENCE -> "supplies article link";
            case ON_DEMAND_FIELD -> "supplies a value on demand";
            case DOCUMENT_EVIDENCE -> "supplies evidence";
            case FIELD_VALUE -> changes(rule, SourceEffect.Kind.CREATE_ON_ACCEPT) ? "proposes records"
                    : changes(rule, SourceEffect.Kind.FILL) ? "fills field" : "supplies links or evidence";
        };
        String explanation = rule.caption(names) + "\n\n" + rule.description(names);
        connect(source, target, EdgeKind.CONTRIBUTION, caption, explanation, rule);
        // A record-producing recipe has both a concrete class and a receiving field.
        if (field && changes(rule, SourceEffect.Kind.CREATE_ON_ACCEPT)) {
            mapping.references().stream()
                    .filter(ref -> ref.relation() == ConfigurationReferenceInventory.Relation.DATASOURCE_RECIPE_CLASS)
                    .map(ref -> ref.target().className()).distinct()
                    .forEach(type -> {
                        connect(source, type, EdgeKind.CONTRIBUTION, "proposes records", explanation, rule);
                        connect(type, target, EdgeKind.DEFAULT, "review can link", explanation, rule);
                    });
        }
    }

    private static boolean changes(ConfigurationPaths.Rule rule, SourceEffect.Kind kind) {
        return rule.item().mapping().effect().activities().stream().flatMap(activity -> activity.changes().stream())
                .anyMatch(change -> change.kind() == kind);
    }

    Set<String> foldableClasses() {
        return Set.copyOf(fieldOwners.values());
    }

    /**
     * Every class with its fields folded. Folded fields keep their external connections, grouped by
     * the visible endpoints and edge kind.
     */
    View overview() {
        var foldedClasses = foldableClasses();
        var visibleNodes = nodes.values().stream().filter(node -> visibleId(node.id(), foldedClasses).equals(node.id()))
                .map(node -> withDisclosure(node, foldedClasses)).toList();
        return projectView(visibleNodes, connections, foldedClasses);
    }

    /** One class's fields and the connections that directly touch those fields. */
    View focus(String owner) {
        var fields = fieldOwners.entrySet().stream().filter(entry -> entry.getValue().equals(owner))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
        var visible = new HashSet<>(fields);
        visible.add(owner);
        var fieldConnections = connections.stream().filter(connection -> {
            var ends = connection.endpoints();
            return fields.contains(ends.source()) || fields.contains(ends.target());
        }).toList();
        for (var connection : fieldConnections) {
            visible.add(connection.endpoints().source());
            visible.add(connection.endpoints().target());
        }
        var foldedClasses = new HashSet<>(foldableClasses());
        foldedClasses.remove(owner);
        var visibleNodes = nodes.values().stream().filter(node -> visible.contains(node.id()))
                .map(node -> withDisclosure(node, foldedClasses)).toList();
        return projectView(visibleNodes, fieldConnections, Set.of());
    }

    private View projectView(List<GraphViewModel.Node> visibleNodes, List<Connection> visibleConnections,
            Set<String> foldedClasses) {
        var shownDetails = new LinkedHashMap<String, Detail>();
        visibleNodes.forEach(node -> shownDetails.put(node.id(), details.get(node.id())));
        var grouped = new LinkedHashMap<Endpoints, List<Connection>>();
        for (var connection : visibleConnections) {
            String from = visibleId(connection.endpoints().source(), foldedClasses);
            String to = visibleId(connection.endpoints().target(), foldedClasses);
            if (!from.equals(to) || connection.endpoints().source().equals(connection.endpoints().target())) {
                grouped.computeIfAbsent(new Endpoints(from, to), ignored -> new ArrayList<>()).add(connection);
            }
        }
        var shownEdges = new ArrayList<GraphViewModel.Edge>();
        grouped.forEach((ends, originals) -> {
            String id = "connection:" + shownEdges.size();
            var first = originals.getFirst();
            EdgeKind kind = originals.stream().allMatch(connection -> connection.kind() == first.kind())
                    ? first.kind() : EdgeKind.DEFAULT;
            String label = originals.stream().map(Connection::label).distinct().limit(2).count() == 1
                    ? first.label() : originals.size() + (kind == EdgeKind.CONTRIBUTION ? " contributions" : " connections");
            shownEdges.add(new GraphViewModel.Edge(id, ends.source(), ends.target(), label, true, kind));
            String title = edgeTitle(ends, label);
            String explanation = originals.size() == 1 && ends.equals(first.endpoints()) ? first.detail().explanation()
                    : originals.stream().map(Connection::detail).map(detail -> detail.title() + "\n" + detail.explanation())
                            .distinct().collect(Collectors.joining("\n\n"));
            shownDetails.put(id, new Detail(title, explanation, commonPath(originals)));
        });
        return new View(new GraphViewModel(visibleNodes, shownEdges), Map.copyOf(shownDetails));
    }

    /**
     * The checked-in text form of one diagram state: every box and its disclosure, then every arrow
     * with its endpoints, caption and kind.
     */
    static String describe(View view) {
        var out = new StringBuilder();
        var labels = new LinkedHashMap<String, String>();
        for (var node : view.model().nodes()) {
            String label = node.label().equals(node.id()) ? node.label() : node.label() + " (" + node.id() + ")";
            labels.put(node.id(), label);
            out.append("box ").append(label);
            if (node.disclosure() != GraphViewModel.Disclosure.NONE) {
                out.append(" [fields ").append(node.disclosure() == GraphViewModel.Disclosure.COLLAPSED ? "folded" : "shown")
                        .append("]");
            }
            out.append("\n");
        }
        for (var edge : view.model().edges()) {
            out.append(labels.get(edge.sourceId())).append(" → ").append(labels.get(edge.targetId()))
                    .append(": ").append(edge.label()).append(" (")
                    .append(edge.kind().name().toLowerCase(java.util.Locale.ROOT)).append(")\n");
        }
        return out.toString();
    }

    private Object commonPath(List<Connection> originals) {
        var targets = originals.stream().map(connection -> connection.detail().path()).distinct().toList();
        if (targets.size() == 1) return targets.getFirst();
        if (targets.stream().allMatch(ConfigurationPaths.Rule.class::isInstance)) {
            var destinations = targets.stream().map(ConfigurationPaths.Rule.class::cast)
                    .map(ConfigurationPaths.Rule::destination).distinct().toList();
            if (destinations.size() == 1) return destinations.getFirst();
        }
        return null;
    }

    private String visibleId(String id, Set<String> foldedClasses) {
        String owner = fieldOwners.get(id);
        return owner != null && foldedClasses.contains(owner) ? owner : id;
    }

    private GraphViewModel.Node withDisclosure(GraphViewModel.Node node, Set<String> foldedClasses) {
        if (!fieldOwners.containsValue(node.id())) return node;
        var disclosure = foldedClasses.contains(node.id())
                ? GraphViewModel.Disclosure.COLLAPSED : GraphViewModel.Disclosure.EXPANDED;
        return new GraphViewModel.Node(node.id(), node.label(), node.link(), node.level(), node.state(),
                node.details(), node.value(), disclosure);
    }

    private void addNode(String id, String label, int level, GraphViewModel.State state,
            String explanation, Object path) {
        nodes.put(id, new GraphViewModel.Node(id, label, null, level, state, Map.of(), path));
        details.put(id, new Detail(label, explanation, path));
    }

    private void connect(String from, String to, EdgeKind kind, String label, String explanation, Object path) {
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) return;
        var endpoints = new Endpoints(from, to);
        connections.add(new Connection(endpoints, kind, label, new Detail(edgeTitle(endpoints, label), explanation, path)));
    }

    private String edgeTitle(Endpoints ends, String label) {
        return nodes.get(ends.source()).label() + " → " + nodes.get(ends.target()).label() + " — " + label;
    }
}
