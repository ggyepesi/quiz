package domain.transform.app;

import dataset.DomainStorage;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupedMapTemplate;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Projects the configured maps from the loaded relationship and saved group graph. */
final class GroupedMaps {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(GroupedMaps.class);

    private record Source(GeneratedProjectModel model, List<TemplateGroupSnapshot> groups) { }
    private record Binding(String owner, GroupedMapTemplate.Use use, GroupedMapTemplate template,
                           GeneratedFieldModel input, Map<String, Set<String>> members) {
        // A specialization belongs to its one output field and can never be a top-level card.
        String type() { return owner + "@" + use.field(); }
    }

    private final GeneratedProjectModel project;
    private final List<Binding> bindings = new ArrayList<>();

    GroupedMaps(GeneratedProjectModel project, DomainStorage storage, List<TemplateGroupSnapshot> savedGroups) {
        this.project = project;
        if (project == null || project.groupedMapUses().isEmpty()) return;
        var sources = new HashMap<String, Source>();
        sources.put(project.name(), new Source(project, savedGroups == null ? List.of() : savedGroups));
        for (var use : project.groupedMapUses()) {
            try {
                var source = sources.get(use.templateProject());
                if (source == null && storage != null) {
                    source = read(storage, use.templateProject());
                    sources.put(use.templateProject(), source);
                }
                if (source == null) continue;
                var input = use.input(project);
                var template = source.model().groupedMapTemplate(use.templateId());
                if (input == null || template == null) {
                    throw new IllegalArgumentException("The input map or template is unavailable.");
                }
                String memberType = template.keyClass(source.model(), project);
                if (memberType.isBlank() || !project.isSameOrSubclass(input.mapKeyClassName(), memberType)) {
                    throw new IllegalArgumentException("The map keys must match the group member class.");
                }
                var graph = source.groups().stream().filter(g -> g.templateId().equals(template.groupTemplateId()))
                        .findFirst().orElse(null);
                bindings.add(new Binding(use.owner(project).className(), use, template, input, members(template, graph)));
            } catch (IOException | IllegalArgumentException unavailable) {
                LOG.warn("Cannot fill grouped map {} in {}: {}", use.field(), project.name(), unavailable.getMessage());
            }
        }
    }

    private static Source read(DomainStorage storage, String name) throws IOException {
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf(name));
        var snapshot = storage.snapshotFileOf(name);
        return new Source(model, snapshot.isFile() ? new WikidataDynamicObjectJsonStore().loadTemplateGroups(snapshot)
                : List.of());
    }

    private static Map<String, Set<String>> members(GroupedMapTemplate template, TemplateGroupSnapshot graph) {
        if (graph == null) return Map.of();
        var nodes = new HashMap<String, TemplateGroupSnapshot.Node>();
        graph.nodes().forEach(node -> nodes.put(node.id(), node));
        var byOutput = new LinkedHashMap<String, Set<String>>();
        for (var output : template.outputs()) {
            if (!nodes.keySet().containsAll(output.groups())) continue;
            var ids = new HashSet<String>();
            var pending = new ArrayDeque<>(output.groups());
            var visited = new HashSet<String>();
            while (!pending.isEmpty()) {
                String id = pending.removeFirst();
                var node = nodes.get(id);
                if (node == null || !visited.add(id)) continue;
                node.members().forEach(member -> ids.add(member.id()));
                if (graph.includeChildGroupMembers()) pending.addAll(node.children());
            }
            byOutput.put(output.field(), ids);
        }
        return byOutput;
    }

    ProductSchema schema(ProductSchema base) {
        if (bindings.isEmpty()) return base;
        var classes = new ArrayList<ProductClass>();
        for (String name : base.allClassNames()) {
            var type = base.get(name);
            var fields = type.fields().stream().map(field -> {
                for (var binding : bindings) {
                    if (field.name().equals(binding.use().field()) && project.isSameOrSubclass(name, binding.owner())) {
                        return groupedField(binding, field.asFieldRef().label());
                    }
                }
                return field;
            }).toList();
            classes.add(new ProductClass(name, type.displayName(), type.baseClassName(), type.entityIdentity(),
                    type.quizInput(), type.standaloneInstances(), fields));
        }
        for (var binding : bindings) {
            var fields = binding.template().outputs().stream().map(output -> mapField(binding, output.field())).toList();
            classes.add(new ProductClass(binding.type(), binding.template().name(), null, false, false, false, fields));
        }
        return new ProductSchema(classes, base.memberClasses());
    }

    private static ProductField groupedField(Binding binding, String label) {
        String field = binding.use().field();
        return ProductField.declared(FieldRef.described(field, label, FieldRole.NONE,
                FieldKind.REFERENCE, FieldKind.REFERENCE, binding.template().name(), true, false,
                binding.type(), false, false, false, true, false, "", false, true));
    }

    private static ProductField mapField(Binding binding, String field) {
        var input = binding.input();
        var description = FieldRef.described(field, field, FieldRole.NONE,
                FieldKind.COLLECTION, FieldKind.REFERENCE, input.displayType(), true, true,
                input.entityClassName(), false, false, false, false, false, "", false,
                input.renderMode().opensWithOwner());
        return ProductField.declared(FieldRef.withMapKeyType(description, input.mapKeyClassName()));
    }

    void apply(List<WikidataDynamicObject> pool, ProductSchema schema) {
        for (var binding : bindings) {
            for (var owner : pool) {
                if (owner.directClassNames().stream().noneMatch(type -> project.isSameOrSubclass(type, binding.owner()))
                        || !(owner.viewFieldValues().get(binding.use().field()) instanceof Map<?, ?> entries)) continue;
                var grouped = new WikidataDynamicObject(owner.getIdentifier() + "@" + binding.use().field(),
                        binding.template().name());
                grouped.type(binding.type());
                grouped.dynamicFieldSchema(schema.fieldSchema(binding.type()));
                for (var output : binding.template().outputs()) {
                    var ids = binding.members().get(output.field());
                    if (ids == null) continue;
                    var values = new LinkedHashMap<Object, Object>();
                    entries.forEach((key, details) -> {
                        if (key instanceof Viewable link && ids.contains(link.getIdentifier())) values.put(key, details);
                    });
                    grouped.put(output.field(), java.util.Collections.unmodifiableMap(values));
                }
                owner.runtimeFieldValue(binding.use().field(), grouped.dynamicFieldValues().isEmpty() ? null : grouped);
            }
        }
    }
}
