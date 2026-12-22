package domain.config;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Partitions a configured statement backlink into typed maps by group membership. */
public record GroupedMapTemplate(String id, String name, String groupTemplateId, List<Output> outputs) {
    public GroupedMapTemplate {
        id = required(id, "Template ID");
        name = required(name, "Template name");
        groupTemplateId = required(groupTemplateId, "Group template");
        outputs = List.copyOf(outputs);
        if (outputs.isEmpty() || outputs.stream().anyMatch(output -> output.groups().isEmpty())) {
            throw new IllegalArgumentException("Choose at least one group for each map field.");
        }
        if (new HashSet<>(outputs.stream().map(Output::field).toList()).size() != outputs.size()) {
            throw new IllegalArgumentException("Use a distinct field name for each output map.");
        }
    }

    public record Output(String field, List<String> groups) {
        public Output {
            field = fieldName(field);
            groups = List.copyOf(groups);
        }
    }

    public record Use(String ownerClassId, String field, String templateProject, String templateId) {
        public Use {
            ownerClassId = required(ownerClassId, "Owner class");
            field = fieldName(field);
            templateProject = required(templateProject, "Template project");
            templateId = required(templateId, "Map template");
        }

        public GeneratedClassModel owner(GeneratedProjectModel project) {
            return project.findClassById(ownerClassId);
        }

        public GeneratedFieldModel input(GeneratedProjectModel project) {
            var owner = owner(project);
            return owner == null ? null : owner.effectiveFields(project).stream()
                    .filter(candidate -> field.equals(candidate.name()) && isBacklink(candidate))
                    .findFirst().orElse(null);
        }
    }

    public static boolean isBacklink(GeneratedFieldModel field) {
        return field.cardinality() == FieldCardinality.MAP
                && field.mapping().productionKind() == FieldProductionKind.STATEMENT_OBJECT_MAP;
    }

    @Override public String toString() { return name; }

    public String keyClass(GeneratedProjectModel owner, GeneratedProjectModel consumer) {
        var groups = owner.findGroupTemplate(groupTemplateId);
        var member = groups == null ? null : groups.memberClass(owner);
        if (member == null) return "";
        return owner.name().equals(consumer.name()) ? member.className()
                : new DomainReference(owner.name(), member.className()).qualifiedName();
    }

    private static String required(String value, String label) {
        String text = Objects.toString(value, "").strip();
        if (text.isEmpty()) throw new IllegalArgumentException(label + " is required.");
        return text;
    }

    private static String fieldName(String value) {
        String name = required(value, "Field name");
        if (!name.matches("[A-Za-z][A-Za-z0-9_]*") || GeneratedClassModel.isReservedFieldName(name)) {
            throw new IllegalArgumentException("Use a field name such as territories or ambiguousStates.");
        }
        return name;
    }
}
