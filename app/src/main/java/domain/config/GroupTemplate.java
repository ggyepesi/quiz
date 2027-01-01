package domain.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.Datasources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBinding;
import domain.datasource.wikipedia.WikipediaGroupSource;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.group.ViewableGroupFields;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Projects a fixed group structure from loaded records with instance or text descriptions. */
public record GroupTemplate(String id, String name, String sourceClassId,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String descriptionField,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String membersField,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String childrenField,
                            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean includeChildGroupMembers,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<GeneratedGroupRule> generatedGroups,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String memberClassId,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String memberClassName,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String parentField,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String populationSelectionId,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String populationSelectionName,
                            @JsonInclude(JsonInclude.Include.NON_NULL) Acquisition acquisition,
                            @JsonInclude(JsonInclude.Include.NON_NULL) SourceRecipe groupSource,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String unmatchedGroupName,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String inheritMembershipFrom,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) String storedTextSetField,
                            @JsonInclude(JsonInclude.Include.NON_NULL) ReferenceSubgroups referenceSubgroups,
                            @JsonInclude(JsonInclude.Include.NON_NULL) StoredReferenceGroups storedReferenceGroups,
                            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean recordAsCard,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ParentLinkReview> parentLinksForReview) {
    /** A saved parent link that is omitted from this outline until reviewed. */
    public record ParentLinkReview(InstanceRef child, InstanceRef parent, String reason) {
        public ParentLinkReview {
            Objects.requireNonNull(child, "Choose the child card.");
            Objects.requireNonNull(parent, "Choose the parent card.");
            reason = reason == null ? "" : reason.strip();
        }
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition, SourceRecipe groupSource, String unmatchedGroupName,
                         String inheritMembershipFrom, String storedTextSetField, ReferenceSubgroups referenceSubgroups,
                         StoredReferenceGroups storedReferenceGroups, boolean recordAsCard) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId, populationSelectionName,
                acquisition, groupSource, unmatchedGroupName, inheritMembershipFrom, storedTextSetField,
                referenceSubgroups, storedReferenceGroups, recordAsCard, List.of());
    }

    /** Named groups that match any of their configured references in one saved field. */
    public record StoredReferenceGroups(String field, List<ReferenceValueGroup> groups,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean includeSubclasses) {
        public StoredReferenceGroups {
            field = DeclarationIds.clean(field);
            groups = groups == null ? List.of() : List.copyOf(groups);
        }

        public StoredReferenceGroups withField(String name) {
            return new StoredReferenceGroups(name, groups, includeSubclasses);
        }
    }

    /** A classless reference identifies a Wikidata item. A typed reference identifies a card. */
    public record ReferenceValueGroup(String id, String name, List<InstanceRef> values) {
        public ReferenceValueGroup {
            id = DeclarationIds.clean(id);
            name = DeclarationIds.clean(name);
            values = values == null ? List.of() : values.stream().filter(java.util.Objects::nonNull)
                    .map(value -> new InstanceRef(DeclarationIds.clean(value.classId()), value.id()))
                    .distinct().toList();
        }

        public String description(java.util.function.Function<InstanceRef, String> label) {
            return name + " · " + values.stream().map(label).collect(java.util.stream.Collectors.joining(", "));
        }
    }


    /** Derive child groups from one reference collection on instances of the member class. */
    public record ReferenceSubgroups(String parentGroupId, String membersField, String namePrefix,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SubgroupName> customNames) {
        public ReferenceSubgroups(String parentGroupId, String membersField, String namePrefix) {
            this(parentGroupId, membersField, namePrefix, List.of());
        }

        public ReferenceSubgroups {
            parentGroupId = DeclarationIds.clean(parentGroupId);
            membersField = DeclarationIds.clean(membersField);
            namePrefix = DeclarationIds.clean(namePrefix);
            customNames = customNames == null ? List.of() : List.copyOf(customNames);
        }

        public ReferenceSubgroups withMembersField(String field) {
            return new ReferenceSubgroups(parentGroupId, field, namePrefix, customNames);
        }

        public String suggestedName(String displayName) {
            return namePrefix.isBlank() ? displayName : namePrefix + " " + displayName;
        }

        public String subgroupName(String ownerClassId, String ownerId, String displayName) {
            return customNames.stream().filter(name -> name.isFor(ownerClassId, ownerId))
                    .map(SubgroupName::name).filter(name -> !name.isBlank()).findFirst()
                    .orElseGet(() -> suggestedName(displayName));
        }
    }

    /** Explicit caption for a subgroup, keyed by its source instance's stable typed identity. */
    public record SubgroupName(String ownerClassId, String ownerId, String name) {
        public SubgroupName {
            ownerClassId = DeclarationIds.clean(ownerClassId);
            ownerId = DeclarationIds.clean(ownerId);
            name = DeclarationIds.clean(name);
        }

        public boolean isFor(String classId, String id) {
            return ownerClassId.equals(classId) && ownerId.equals(id);
        }
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition, SourceRecipe groupSource, String unmatchedGroupName,
                         String inheritMembershipFrom, String storedTextSetField, ReferenceSubgroups referenceSubgroups,
                         StoredReferenceGroups storedReferenceGroups) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, acquisition, groupSource, unmatchedGroupName, inheritMembershipFrom,
                storedTextSetField, referenceSubgroups, storedReferenceGroups, false);
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition, SourceRecipe groupSource, String unmatchedGroupName,
                         String inheritMembershipFrom, String storedTextSetField) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, acquisition, groupSource, unmatchedGroupName, inheritMembershipFrom,
                storedTextSetField, null, null);
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition, SourceRecipe groupSource, String unmatchedGroupName,
                         String inheritMembershipFrom, String storedTextSetField, ReferenceSubgroups referenceSubgroups) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, acquisition, groupSource, unmatchedGroupName, inheritMembershipFrom,
                storedTextSetField, referenceSubgroups, null);
    }

    public static GroupTemplate fromDatasource(String id, String name, GeneratedClassModel member, SourceRecipe source) {
        return fromDatasource(id, name, member, source, "");
    }

    /** {@code unmatchedGroupName} names a group of the eligible members no sourced group holds. */
    public static GroupTemplate fromDatasource(String id, String name, GeneratedClassModel member, SourceRecipe source,
                                               String unmatchedGroupName) {
        return fromDatasource(id, name, member, source, unmatchedGroupName, "");
    }

    public static GroupTemplate fromStoredTextSets(String id, String name, GeneratedClassModel member,
                                                    String field, String unmatchedGroupName) {
        return new GroupTemplate(id, name, "", "", "", "", false, List.of(),
                member == null ? "" : member.declarationId(), member == null ? "" : member.className(),
                "", "", "", null, null, unmatchedGroupName, "", field);
    }

    public static GroupTemplate fromStoredReferences(String id, String name, GeneratedClassModel member,
            StoredReferenceGroups grouping, String unmatchedGroupName) {
        return new GroupTemplate(id, name, "", "", "", "", false, List.of(),
                member == null ? "" : member.declarationId(), member == null ? "" : member.className(),
                "", "", "", null, null, unmatchedGroupName, "", "", null, grouping);
    }

    public boolean groupsSavedValues() {
        return !storedTextSetField.isEmpty() || storedReferenceGroups != null;
    }

    public String savedValueField() {
        return storedReferenceGroups == null ? storedTextSetField : storedReferenceGroups.field();
    }

    GroupTemplate withSavedValueField(GeneratedProjectModel project, String field) {
        var member = memberClass(project);
        return storedReferenceGroups == null ? fromStoredTextSets(id, name, member, field, unmatchedGroupName)
                : fromStoredReferences(id, name, member, storedReferenceGroups.withField(field), unmatchedGroupName);
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition, SourceRecipe groupSource, String unmatchedGroupName,
                         String inheritMembershipFrom) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, acquisition, groupSource, unmatchedGroupName, inheritMembershipFrom, "");
    }

    public static GroupTemplate fromDatasource(String id, String name, GeneratedClassModel member, SourceRecipe source,
                                               String unmatchedGroupName, String inheritMembershipFrom) {
        return new GroupTemplate(id, name, "", "", "", "", false, List.of(),
                member == null ? "" : member.declarationId(), member == null ? "" : member.className(),
                "", "", "", null, source, unmatchedGroupName, inheritMembershipFrom);
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition, SourceRecipe groupSource) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, acquisition, groupSource, "", "");
    }

    public SourceBinding groupSourceBinding() {
        return groupSource == null ? null : new SourceBinding(new SourceBindingTarget(BindingScope.GROUP_POPULATION,
                name, "", SourceBindingSlot.GROUP_POPULATION, id), groupSource);
    }

    public List<String> groupTextFields() {
        try {
            var source = registeredGroupSource();
            return source == null ? List.of() : source.groupTextFields(groupSource);
        } catch (IllegalArgumentException invalid) {
            // The template's validation reports the source problem.
            return List.of();
        }
    }

    private WikipediaGroupSource registeredGroupSource() {
        if (groupSource == null) return null;
        try {
            var operation = groupSourceBinding().resolve(Datasources.standard());
            return operation instanceof WikipediaGroupSource source ? source : null;
        } catch (IllegalArgumentException invalid) {
            // The template's validation reports the source problem.
            return null;
        }
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName,
                         Acquisition acquisition) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, acquisition, null);
    }
    /** Source facts for groups acquired directly by this template. */
    public record Acquisition(String recordName, SourceRecipe population, SourceRecipe primaryMembers,
                              List<SourceRecipe> memberEvidence, boolean corroboratedMembership) {
        public Acquisition {
            recordName = DeclarationIds.clean(recordName);
            memberEvidence = memberEvidence == null ? List.of() : List.copyOf(memberEvidence);
        }
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups, String memberClassId, String memberClassName,
                         String parentField, String populationSelectionId, String populationSelectionName) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, includeChildGroupMembers,
                generatedGroups, memberClassId, memberClassName, parentField, populationSelectionId,
                populationSelectionName, null);
    }
    public GroupTemplate {
        id = DeclarationIds.clean(id);
        name = DeclarationIds.clean(name);
        sourceClassId = DeclarationIds.clean(sourceClassId);
        descriptionField = DeclarationIds.clean(descriptionField);
        membersField = acquisition == null ? DeclarationIds.clean(membersField) : "";
        childrenField = DeclarationIds.clean(childrenField);
        generatedGroups = generatedGroups == null ? List.of() : List.copyOf(generatedGroups);
        memberClassId = DeclarationIds.clean(memberClassId);
        memberClassName = DeclarationIds.clean(memberClassName);
        parentField = DeclarationIds.clean(parentField);
        parentLinksForReview = parentLinksForReview == null ? List.of() : List.copyOf(parentLinksForReview);
        populationSelectionId = DeclarationIds.clean(populationSelectionId);
        populationSelectionName = DeclarationIds.clean(populationSelectionName);
        unmatchedGroupName = unmatchedGroupName == null ? "" : unmatchedGroupName.strip();
        inheritMembershipFrom = DeclarationIds.clean(inheritMembershipFrom);
        storedTextSetField = DeclarationIds.clean(storedTextSetField);
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField, boolean includeChildGroupMembers,
                         List<GeneratedGroupRule> generatedGroups) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups, "", "", "", "", "");
    }

    public GroupTemplate(String id, String name, String sourceClassId, String descriptionField,
                         String membersField, String childrenField) {
        this(id, name, sourceClassId, descriptionField, membersField, childrenField, false, List.of());
    }

    public GroupTemplate(String name, GeneratedClassModel sourceClass, String descriptionField,
                         String membersField, String childrenField) {
        this(DeclarationIds.create(), name, sourceClass.declarationId(),
                descriptionField, membersField, childrenField);
    }

    public String membersField() {
        return acquisition == null && groupSource == null && !groupsSavedValues()
                ? membersField : ViewableGroupFields.MEMBERS;
    }

    /** The members of the group on its own typed card, at the authored field path. */
    public FieldRef cardMembers(GeneratedProjectModel project) {
        var type = memberClass(project);
        return type == null ? null : FieldRef.described(membersField(), "Members", FieldRole.NONE,
                FieldKind.COLLECTION, FieldKind.REFERENCE, type.className(), true, true, type.className(),
                false, false, false, false, "", true);
    }

    public GroupTemplate withRecordAsCard(boolean value) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups, memberClassId, memberClassName, parentField,
                populationSelectionId, populationSelectionName, acquisition, groupSource, unmatchedGroupName,
                inheritMembershipFrom, storedTextSetField, referenceSubgroups, storedReferenceGroups, value, parentLinksForReview);
    }

    public GroupTemplate withParentLinksForReview(List<ParentLinkReview> links) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups, memberClassId, memberClassName, parentField,
                populationSelectionId, populationSelectionName, acquisition, groupSource, unmatchedGroupName,
                inheritMembershipFrom, storedTextSetField, referenceSubgroups, storedReferenceGroups, recordAsCard, links);
    }

    public GeneratedClassModel source(GeneratedProjectModel project) {
        return project.resolveClass(sourceClassId, "");
    }

    public GeneratedClassModel description(GeneratedProjectModel project) {
        if (acquisition != null || groupSource != null) return null;
        if (descriptionField.isBlank()) return source(project);
        var field = field(project, descriptionField);
        return field == null ? null : project.findClass(field.entityClassName());
    }

    /** Lower the group's inputs to the shared population and field acquisition plan. */
    GeneratedClassModel acquisitionClass() {
        var record = new GeneratedClassModel(acquisition.recordName());
        record.declarationId(sourceClassId);
        record.populationSource(acquisition.population());
        record.generationDepth(0);
        record.excludeFromQuiz(true);
        record.alias(name);
        if (acquisition.population() != null) {
            record.sourceBindings().add(new SourceBinding(SourceBindingTarget.classPopulation(record.className()),
                    acquisition.population()));
        }
        ClassSourceBindings.synchronize(record);
        var field = record.addField(membersField(), FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(memberClassName);
        field.entityDeclarationId(memberClassId);
        field.renderMode(FieldRenderMode.REFERENCE);
        field.corroboratedMembership(acquisition.corroboratedMembership());
        if (acquisition.primaryMembers() != null) {
            FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(record.className(),
                    membersField(), SourceBindingSlot.PRIMARY_FIELD_VALUE), acquisition.primaryMembers()));
        }
        for (var recipe : acquisition.memberEvidence()) {
            FieldSourceBindings.put(field, new SourceBinding(SourceBindingTarget.fieldValue(record.className(),
                    membersField(), SourceBindingSlot.CANDIDATE_EVIDENCE), recipe));
        }
        return record;
    }

    public boolean textDescription(GeneratedProjectModel project) {
        var field = field(project, descriptionField);
        return field != null && isText(field.type());
    }

    public static boolean acceptsDescriptionField(GeneratedFieldModel field) {
        return field != null && field.cardinality() == FieldCardinality.SINGLE
                && (field.type() == FieldType.ENTITY || isText(field.type()));
    }

    private static boolean isText(FieldType type) {
        return type == FieldType.STRING || type == FieldType.TEXT;
    }

    public static boolean acceptsStoredTextSetField(GeneratedFieldModel field) {
        return field != null && isText(field.type())
                && (field.cardinality() == FieldCardinality.SINGLE || field.cardinality() == FieldCardinality.COLLECTION);
    }

    public static boolean acceptsStoredReferenceGroupField(GeneratedProjectModel project, GeneratedFieldModel field) {
        return field != null && field.type() == FieldType.ENTITY && field.cardinality() == FieldCardinality.COLLECTION
                && (field.unclassedEntity() || referenceValueClass(project, field) != null);
    }

    public static GeneratedClassModel referenceValueClass(GeneratedProjectModel project, GeneratedFieldModel field) {
        return field == null || field.unclassedEntity() ? null
                : project.resolveClass(field.entityDeclarationId(), field.entityClassName());
    }

    public GeneratedFieldModel savedValueSource(GeneratedProjectModel project) {
        var member = memberClass(project);
        return member == null ? null : member.effectiveFields(project).stream()
                .filter(field -> field.name().equals(savedValueField())).findFirst().orElse(null);
    }

    public GeneratedClassModel memberClass(GeneratedProjectModel project) {
        if (hasMemberClass()) return project.resolveClass(memberClassId, memberClassName);
        var field = field(project, membersField());
        return field == null ? null : project.findClass(field.entityClassName());
    }

    public boolean hasMemberClass() { return !memberClassId.isBlank() || !memberClassName.isBlank(); }

    public PopulationSelection population(GeneratedProjectModel project) {
        return project.resolveSelection(populationSelectionId, populationSelectionName) instanceof PopulationSelection population
                ? population : null;
    }

    /** The name of the child list in the outline, independently of the direction of its source. */
    public String outlineField() { return parentField.isBlank() ? childrenField : ViewableGroupFields.CHILDREN; }

    public boolean acceptsMemberClass(GeneratedProjectModel project, String memberClass) {
        var declared = memberClass(project);
        return declared != null && project.isSameOrSubclass(memberClass, declared.className());
    }

    public List<? extends Viewable> loadedMembers(GeneratedProjectModel project,
            Collection<? extends Viewable> instances) {
        var member = memberClass(project);
        if (member == null) return List.of();
        return instances.stream().filter(value -> value.directClassNames().stream()
                .anyMatch(type -> project.isSameOrSubclass(type, member.className()))).toList();
    }

    GroupTemplate renameMemberClass(String from, String to) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups.stream().map(rule -> {
                    var population = rule.population();
                    return from.equals(population.className()) ? rule.withPopulation(
                            new GeneratedGroupRule.MemberPopulation(to, population.matching())) : rule;
                }).toList(), memberClassId, memberClassName, parentField, populationSelectionId, populationSelectionName, acquisition, groupSource,
                unmatchedGroupName, inheritMembershipFrom, storedTextSetField, referenceSubgroups, storedReferenceGroups, recordAsCard, parentLinksForReview);
    }

    public GroupTemplate withGeneratedGroups(List<GeneratedGroupRule> rules) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, rules, memberClassId, memberClassName,
                parentField, populationSelectionId, populationSelectionName, acquisition, groupSource,
                unmatchedGroupName, inheritMembershipFrom, storedTextSetField, referenceSubgroups, storedReferenceGroups, recordAsCard, parentLinksForReview);
    }

    GroupTemplate withMemberClass(String declarationId, String className) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups, declarationId, className,
                parentField, populationSelectionId, populationSelectionName, acquisition, groupSource,
                unmatchedGroupName, inheritMembershipFrom, storedTextSetField, referenceSubgroups, storedReferenceGroups, recordAsCard, parentLinksForReview);
    }

    GroupTemplate withPopulation(String declarationId, String selectionName) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups, memberClassId, memberClassName,
                parentField, declarationId, selectionName, acquisition, groupSource, unmatchedGroupName,
                inheritMembershipFrom, storedTextSetField, referenceSubgroups, storedReferenceGroups, recordAsCard, parentLinksForReview);
    }

    public GroupTemplate withReferenceSubgroups(ReferenceSubgroups value) {
        return new GroupTemplate(id, name, sourceClassId, descriptionField, membersField, childrenField,
                includeChildGroupMembers, generatedGroups, memberClassId, memberClassName,
                parentField, populationSelectionId, populationSelectionName, acquisition, groupSource,
                unmatchedGroupName, inheritMembershipFrom, storedTextSetField, value, storedReferenceGroups, recordAsCard, parentLinksForReview);
    }

    public List<GeneratedFieldModel> membershipMapFields(GeneratedProjectModel project, GeneratedClassModel owner) {
        return owner.effectiveFields(project).stream()
                .filter(field -> field.cardinality() == FieldCardinality.MAP)
                .filter(field -> acceptsMemberClass(project, field.mapKeyClassName())).toList();
    }

    public List<GeneratedFieldModel> referenceSubgroupFields(GeneratedProjectModel project) {
        var member = memberClass(project);
        return member == null ? List.of() : member.effectiveFields(project).stream()
                .filter(GroupClassSpec::acceptsMembersField)
                .filter(field -> project.isSameOrSubclass(field.entityClassName(), member.className())).toList();
    }

    public static boolean suppliesMembers(GeneratedProjectModel project, GeneratedClassModel owner, String field) {
        var source = effectiveMemberSource(project, owner);
        return source != null && source.membersField().equals(field);
    }

    /** The input to existing membership acquisition and curation. The template owns presentation. */
    public static GroupClassSpec effectiveMemberSource(GeneratedProjectModel project, GeneratedClassModel owner) {
        if (owner == null) return null;
        var template = forSource(project, owner);
        if (template == null) return null;
        return new GroupClassSpec(template.membersField(),
                template.includeChildGroupMembers(), template.generatedGroups(),
                template.membersField().equals(template.childrenField()) ? "" : template.childrenField());
    }

    /** The one template whose group records are instances of {@code owner}; the validator refuses a second. */
    public static GroupTemplate forSource(GeneratedProjectModel project, GeneratedClassModel owner) {
        return project.groupTemplates().stream()
                .filter(template -> template.sourceClassId().equals(owner.declarationId()))
                .findFirst().orElse(null);
    }

    public static boolean acceptsParentField(GeneratedFieldModel field, String sourceClass) {
        return field != null && field.type() == FieldType.ENTITY && sourceClass.equals(field.entityClassName());
    }

    public static List<String> membershipInheritanceFields(GeneratedProjectModel project, GeneratedClassModel member) {
        if (member == null) return List.of();
        return member.effectiveFields(project).stream()
                .filter(field -> field.type() == FieldType.ENTITY && field.cardinality() == FieldCardinality.SINGLE
                        && project.isSameOrSubclass(field.entityClassName(), member.className()))
                .map(GeneratedFieldModel::name).toList();
    }

    private void validateReferenceGroups(GeneratedProjectModel project, GeneratedFieldModel field,
            List<String> problems) {
        var ids = new HashSet<String>();
        var names = new HashSet<String>();
        var target = referenceValueClass(project, field);
        if (!unmatchedGroupName.isEmpty()) names.add(unmatchedGroupName);
        if (storedReferenceGroups.groups().isEmpty()) problems.add("Add at least one group of matching items.");
        for (var group : storedReferenceGroups.groups()) {
            if (group.id().isEmpty() || !ids.add(group.id()) || group.name().isEmpty() || !names.add(group.name())) {
                problems.add("Give each group a distinct name and identity.");
            }
            if (group.values().isEmpty() || group.values().stream().anyMatch(value -> !validReference(project, target, value))) {
                problems.add("Choose " + (target == null ? "Wikidata items" : target.className() + " cards")
                        + " for " + group.name() + ".");
            }
        }
    }

    private static boolean validReference(GeneratedProjectModel project, GeneratedClassModel target, InstanceRef value) {
        if (value == null || value.id() == null || value.id().isBlank()) return false;
        if (target == null) return "".equals(value.classId()) && WikidataIds.isQid(value.id());
        var identityClass = project.findClassById(value.classId());
        // A subtype card can keep the identity of the base class that supplied it.
        return identityClass != null && (project.isSameOrSubclass(identityClass.className(), target.className())
                || project.isSameOrSubclass(target.className(), identityClass.className()));
    }

    public List<String> problems(GeneratedProjectModel project) {
        List<String> problems = new ArrayList<>();
        if (!parentLinksForReview.isEmpty()) {
            var groupClass = source(project);
            Set<List<InstanceRef>> pairs = new HashSet<>();
            if (groupClass == null || parentField.isBlank() || groupSource != null || acquisition != null || groupsSavedValues()) {
                problems.add("Choose a parent field before setting parent links aside for review.");
            } else if (parentLinksForReview.stream().anyMatch(link -> !validReference(project, groupClass, link.child())
                    || !validReference(project, groupClass, link.parent()) || link.child().equals(link.parent())
                    || !pairs.add(List.of(link.child(), link.parent())))) {
                problems.add("Each parent link for review needs two different group cards and must occur only once.");
            }
        }
        if (referenceSubgroups != null && (groupSource != null || acquisition != null
                || groupsSavedValues() || referenceSubgroups.parentGroupId().isBlank()
                || referenceSubgroupFields(project).stream().noneMatch(
                        field -> field.name().equals(referenceSubgroups.membersField())))) {
            problems.add("Choose a parent group and a collection of member references to supply its subgroups.");
        }
        if (id.isBlank() || name.isBlank()) problems.add("Name the group template.");
        if (recordAsCard && (groupsSavedValues() || groupSource != null
                || !descriptionField.isBlank() || acquisition != null)) {
            problems.add("The group record can be the card only for a group from a loaded class.");
        }
        if (groupsSavedValues()) {
            var member = memberClass(project);
            var field = savedValueSource(project);
            boolean validField = storedReferenceGroups == null ? acceptsStoredTextSetField(field)
                    : acceptsStoredReferenceGroupField(project, field);
            if (member == null) problems.add("Choose a member class.");
            else if (!validField) {
                problems.add("Choose a " + (storedReferenceGroups == null ? "text field or text collection" : "reference collection")
                        + " on " + member.className() + ".");
            }
            if (groupSource != null || acquisition != null || !sourceClassId.isBlank()
                    || storedReferenceGroups != null && !storedTextSetField.isEmpty()) {
                problems.add("Groups from saved values have one member field as their source.");
            }
            if (storedReferenceGroups != null && validField) validateReferenceGroups(project, field, problems);
            return List.copyOf(problems);
        }
        if (groupSource != null) {
            String media = "";
            try {
                var operation = ModelSourceExecutionPlan.resolve(project, groupSourceBinding());
                if (operation instanceof WikipediaGroupSource source) {
                    source.validate(groupSource);
                    media = source.memberImageField(groupSource);
                }
            } catch (IllegalArgumentException invalid) {
                problems.add(invalid.getMessage());
            }
            var member = memberClass(project);
            if (member == null) {
                problems.add("Choose a member class.");
            } else {
                String image = media;
                if (!image.isBlank() && member.effectiveFields(project).stream()
                        .noneMatch(field -> field.name().equals(image) && field.type() == FieldType.IMAGE)) {
                    problems.add("Choose an image field on " + member.className() + ".");
                }
                if (!inheritMembershipFrom.isBlank()
                        && !membershipInheritanceFields(project, member).contains(inheritMembershipFrom)) {
                    problems.add("Choose a field on " + member.className() + " that links to a single member.");
                }
            }
            return List.copyOf(problems);
        }
        var source = source(project);
        if (source == null) {
            problems.add("Choose the class that supplies the group records.");
            return List.copyOf(problems);
        }
        if (acquisition != null) {
            if (sourceClassId.isBlank() || acquisition.recordName().isBlank() || acquisition.population() == null) {
                problems.add("Choose the datasource that finds the groups.");
            }
            if (!descriptionField.isBlank() || !hasMemberClass()) {
                problems.add("Choose a member class for a group without a description.");
            }
        } else if (!descriptionField.isBlank()) {
            var field = field(project, descriptionField);
            if (!acceptsDescriptionField(field) || !textDescription(project) && description(project) == null) {
                problems.add("Choose a description field with a single instance reference or text value.");
            }
        }
        var claimed = forSource(project, source);
        if (claimed != null && !claimed.id().equals(id)) {
            problems.add("Only one group template can use " + source.className() + " for its group records.");
        }
        var descriptionClass = description(project);
        if (descriptionClass != null && project.groupTemplates().stream()
                .anyMatch(other -> !id.equals(other.id()) && descriptionClass == other.description(project))) {
            problems.add("Only one group template can use " + descriptionClass.className() + " as its description class.");
        }
        var memberField = field(project, membersField());
        var memberClass = memberClass(project);
        if (!GroupClassSpec.acceptsMembersField(memberField)) {
            problems.add("Choose a collection of instances for the members.");
        } else if (memberClass == null || !project.isSameOrSubclass(memberClass.className(), memberField.entityClassName())) {
            problems.add("Choose a member class accepted by the members field.");
        }
        if (!childrenField.isBlank()) {
            var field = field(project, childrenField);
            if (!GroupClassSpec.acceptsChildGroupsField(field, source.className())) {
                problems.add("Choose a collection of group records for the children.");
            }
        }
        if (!parentField.isBlank()) {
            var field = field(project, parentField);
            if (!acceptsParentField(field, source.className())) {
                problems.add("Choose a parent reference to the class that supplies the group records.");
            }
            if (!childrenField.isBlank()) problems.add("Choose either child links or parent links for the outline.");
        }
        var population = population(project);
        if ((!populationSelectionId.isBlank() || !populationSelectionName.isBlank())
                && (population == null || !project.isSameOrSubclass(population.className(), source.className()))) {
            problems.add("Choose a population of the class that supplies the group records.");
        }
        return List.copyOf(problems);
    }

    private GeneratedFieldModel field(GeneratedProjectModel project, String name) {
        var source = source(project);
        if (source == null || name.isBlank()) return null;
        return source.effectiveFields(project).stream()
                .filter(field -> name.equals(field.name())).findFirst().orElse(null);
    }

    @Override public String toString() { return name; }
}
