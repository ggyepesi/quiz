package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.schema.FieldType;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A group template's membership as membership acquisition and curation read it: the
 * collection field on the group records that holds their members, the separate child
 * groups field when there is one, and the template's generated groups.
 * {@link GroupTemplate#effectiveMemberSource} is the only producer.
 *
 * <p>Whether a group's members also include its child groups' members is the stored
 * {@code includeChildGroupMembers} decision; it is never inferred.
 */
public record GroupClassSpec(String membersField,
                             @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean includeChildGroupMembers,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<GeneratedGroupRule> generatedGroups,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) String childGroupsField) {
    public GroupClassSpec(String membersField) {
        this(membersField, false, List.of(), "");
    }

    public GroupClassSpec withGeneratedGroups(List<GeneratedGroupRule> rules) {
        return new GroupClassSpec(membersField, includeChildGroupMembers, rules, childGroupsField);
    }

    /** Whether a group class with this member class can have child groups. */
    public static boolean nestsChildGroups(String groupClass, String memberClass) {
        return groupClass != null && !groupClass.isBlank() && groupClass.equals(memberClass);
    }

    public static boolean acceptsChildGroupsField(GeneratedFieldModel field, String groupClass) {
        return acceptsMembersField(field) && nestsChildGroups(groupClass, field.entityClassName());
    }

    /** The outline fields used on this class, including those configured on a base group. */
    public static Set<String> childOutlineFields(GeneratedProjectModel project, GeneratedClassModel clazz) {
        var seen = new HashSet<String>();
        var outlines = new HashSet<String>();
        for (var group = clazz; group != null && seen.add(group.className());
                group = project.findClass(group.baseClassName())) {
            String sourceId = group.declarationId();
            var templates = project.groupTemplates().stream()
                    .filter(template -> sourceId.equals(template.sourceClassId())).toList();
            templates.stream().map(GroupTemplate::childrenField)
                    .filter(field -> !field.isBlank()).forEach(outlines::add);
        }
        return outlines;
    }

    public GroupClassSpec {
        membersField = clean(membersField);
        if (membersField.isBlank()) {
            throw new IllegalArgumentException("A group members field is required");
        }
        generatedGroups = generatedGroups == null ? List.of() : List.copyOf(generatedGroups);
        childGroupsField = clean(childGroupsField);
    }

    public static boolean acceptsMembersField(GeneratedFieldModel field) {
        return field != null && acceptsMembersDefinition(field.definition());
    }

    public static boolean acceptsMembersDefinition(FieldDefinition field) {
        return field != null && field.type() == FieldType.ENTITY
                && field.cardinality() == FieldCardinality.COLLECTION
                && !field.entityClassName().isBlank();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
