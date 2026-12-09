package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.schema.FieldType;

import java.util.List;

/**
 * Declares that each instance of a class is a group whose members are held by one
 * ordinary collection field.
 *
 * <p>This is presentation structure on the class, not a population producer: the
 * class may still be generated from a source, graph, aggregate or transformation in
 * the usual way. Consumers adapt the same instances to {@code ViewableGroup}; they do
 * not infer group semantics from a class name or from a field that happens to be a
 * collection.
 *
 * <p>When the members field targets the group class itself, referenced instances that
 * form groups are child groups and the rest are direct members. Whether a group's
 * members also include its child groups' members is the stored
 * {@code includeChildGroupMembers} decision; it is never inferred.
 */
public record GroupClassSpec(String membersField,
                             @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean directInstancesOnly,
                             @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean includeChildGroupMembers,
                             @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean includeMemberBranches,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<GeneratedGroupRule> generatedGroups) {
    public GroupClassSpec(String membersField) {
        this(membersField, false, false);
    }

    public GroupClassSpec(String membersField, boolean directInstancesOnly) {
        this(membersField, directInstancesOnly, false);
    }

    public GroupClassSpec(String membersField, boolean directInstancesOnly, boolean includeChildGroupMembers) {
        this(membersField, directInstancesOnly, includeChildGroupMembers, false);
    }

    public GroupClassSpec(String membersField, boolean directInstancesOnly,
                          boolean includeChildGroupMembers, boolean includeMemberBranches) {
        this(membersField, directInstancesOnly, includeChildGroupMembers, includeMemberBranches, List.of());
    }

    public GroupClassSpec withGeneratedGroups(List<GeneratedGroupRule> rules) {
        return new GroupClassSpec(membersField, directInstancesOnly, includeChildGroupMembers,
                includeMemberBranches, rules);
    }

    public GroupClassSpec renameMemberClass(String from, String to) {
        return withGeneratedGroups(generatedGroups.stream().map(rule ->
                from.equals(rule.population().className()) ? rule.withPopulation(
                        new GeneratedGroupRule.MemberPopulation(to, rule.population().matching()))
                        : rule).toList());
    }

    /** Whether a group class with this member class can have child groups. */
    public static boolean nestsChildGroups(String groupClass, String memberClass) {
        return groupClass != null && !groupClass.isBlank() && groupClass.equals(memberClass);
    }

    /** A self-referencing membership supplies the outline and Children tab, including on inherited cards. */
    public static boolean isChildOutlineField(GeneratedProjectModel project, GeneratedFieldModel field) {
        GeneratedClassModel owner = project.declaringClass(field);
        return owner != null && owner.groupSpec() != null
                && owner.groupSpec().membersField().equals(field.name())
                && nestsChildGroups(owner.className(), field.entityClassName());
    }

    public GroupClassSpec {
        membersField = clean(membersField);
        if (membersField.isBlank()) {
            throw new IllegalArgumentException("A group members field is required");
        }
        generatedGroups = generatedGroups == null ? List.of() : List.copyOf(generatedGroups);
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
