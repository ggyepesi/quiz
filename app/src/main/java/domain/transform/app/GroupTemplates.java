package domain.transform.app;

import domain.DomainModel;
import domain.membership.CorroboratedMembership.Decision;
import domain.membership.CorroboratedMembership.Identity;
import domain.compile.transform.PopulationSelections;
import domain.curation.Correction;
import domain.curation.Corrections;
import domain.config.FieldCardinality;
import domain.config.ClassSourceBindings;
import domain.config.FieldDefinition;
import domain.config.FieldRenderMode;
import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.datasource.SourceRef;
import domain.transform.GroupSource;
import domain.datasource.schema.FieldType;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.runtime.WikidataDynamicObject;
import domain.transform.ConfiguredGroup;
import domain.config.FieldDefinitions;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldSet;
import objectview.field.SchemaFieldSet;
import objectview.group.ViewableGroup;
import objectview.group.ViewableGroupFields;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static objectview.group.ViewableGroupFields.MEMBERS;

/** Projects the fixed group structure and its optional inverse fields from the same loaded records. */
final class GroupTemplates {

    private GroupTemplates() { }

    static List<ConfiguredGroups.Binding> materialize(GeneratedProjectModel project,
            Collection<? extends Viewable> instances, Collection<? extends Viewable> memberCards,
            BuiltGroupMembership builtMembership) {
        if (project.groupTemplates().isEmpty()) return List.of();
        Map<Key, Viewable> loaded = new LinkedHashMap<>();
        instances.forEach(value -> loaded.putIfAbsent(Key.of(value), value));
        Map<String, Map<Key, List<Group>>> membership = new LinkedHashMap<>();
        List<ConfiguredGroups.Binding> bindings = new ArrayList<>();

        for (var template : project.groupTemplates()) {
            if (template.groupSource() != null || template.groupsSavedValues()
                    || !template.problems(project).isEmpty()) continue;
            var sourceModel = template.source(project);
            var sourceClass = sourceModel.className();
            var membersField = sourceModel.effectiveFields(project).stream()
                    .filter(field -> template.membersField().equals(field.name())).findFirst().orElseThrow();
            String category = ConfiguredGroups.populationCategory(ClassSourceBindings.alternativePopulationSource(sourceModel));
            var descriptionClass = template.description(project);
            var memberClass = template.memberClass(project).className();
            var descriptionSchema = descriptionClass == null ? null : descriptionSchema(descriptionClass.className());
            var population = template.population(project);
            var records = population == null ? loaded.values() : PopulationSelections.members(project, population, loaded.values());
            Map<Key, SourceRow> rows = new LinkedHashMap<>();
            int skippedDescriptions = 0;
            for (var record : records) {
                var key = Key.of(record);
                if (!isInstanceOf(project, record, sourceClass) || key.id().isBlank()) continue;
                if (template.acquisition() != null) {
                    rows.put(key, new SourceRow(record, null, record.getDisplayName()));
                    continue;
                }
                Object value = template.descriptionField().isBlank() ? record
                        : FieldSet.of(record).read(template.descriptionField());
                if (descriptionClass != null && value instanceof Viewable description
                        && isInstanceOf(project, description, descriptionClass.className())
                        && !description.getIdentifier().isBlank()) {
                    rows.put(key, new SourceRow(record, description, description.getDisplayName()));
                } else if (descriptionClass == null && value instanceof CharSequence caption
                        && !caption.toString().isBlank()) {
                    rows.put(key, new SourceRow(record, null, caption.toString().trim()));
                } else {
                    skippedDescriptions++;
                }
            }
            if (builtMembership != null) builtMembership.reportSkippedDescriptions(template, skippedDescriptions);

            var children = outlineEdges(project, template, rows);
            Map<SourceRow, List<SourceRow>> parents = new LinkedHashMap<>();
            rows.values().forEach(row -> parents.put(row, new ArrayList<>()));
            children.forEach((parent, descendants) -> descendants.forEach(child -> parents.get(child).add(parent)));
            Map<SourceRow, String> identities = new LinkedHashMap<>();
            if (template.acquisition() != null) {
                rows.values().forEach(row -> identities.put(row, nodeId(
                        new InstanceRef(template.sourceClassId(), row.record().getIdentifier()))));
            } else if (descriptionClass == null) {
                rows.values().forEach(row -> textIdentity(row, parents, identities));
            } else {
                rows.values().forEach(row -> identities.put(row, nodeId(InstanceRef.of(project, row.description()))));
            }

            Map<String, Group> groups = new LinkedHashMap<>();
            for (var row : rows.values()) {
                var record = row.record();
                var id = identities.get(row);
                var group = groups.get(id);
                if (group == null) {
                    group = new Group(project, template, id, record, row.description(), row.label(),
                            descriptionSchema, new ConfiguredGroups.EvidenceFields(record, sourceClass, membersField, category),
                            template.includeChildGroupMembers());
                    groups.put(id, group);
                } else {
                    group.otherSources.add(record);
                }
                var built = builtMembership == null ? null : builtMembership.contribution(template, record);
                var input = built == null ? references(record, template.membersField()) : built.members();
                if (built != null && built.decision() != null) {
                    group.decisions.put(built.decision().site().owner(), built.decision());
                }
                input.stream().map(member -> loaded.get(Key.of(member)))
                        .filter(member -> member != null && isInstanceOf(project, member, memberClass))
                        .forEach(group.builtMembers::add);
            }
            children.forEach((parent, descendants) -> {
                var group = groups.get(identities.get(parent));
                descendants.stream().map(identities::get).map(groups::get).filter(child -> child != group)
                        .forEach(group.children::add);
            });
            var members = membership.computeIfAbsent(template.id(), ignored -> new LinkedHashMap<>());
            connect(groups.values());
            indexMembership(groups.values(), loaded.values(), members);
            if (!groups.isEmpty()) {
                String groupingField = membersField.mapping().productionKind() == FieldProductionKind.INVERT
                        ? membersField.mapping().inverseField() : "";
                var root = ConfiguredGroups.templateRoot(template.id(), template.name(), sourceClass, memberClass,
                        template.membersField(), template.outlineField(), groupingField, roots(groups.values()));
                bindings.add(new ConfiguredGroups.Binding(sourceClass, memberClass, template.membersField(),
                        template.outlineField(), root));
            }
        }

        addStoredValueGroups(project, loaded.values(), memberCards, membership, bindings);
        installMembership(project, loaded.values(), membership);
        return List.copyOf(bindings);
    }

    private static void addStoredValueGroups(GeneratedProjectModel project,
            Collection<? extends Viewable> instances, Collection<? extends Viewable> memberCards,
            Map<String, Map<Key, List<Group>>> membership, List<ConfiguredGroups.Binding> bindings) {
        for (var template : project.groupTemplates()) {
            if (!template.groupsSavedValues() || !template.problems(project).isEmpty()) continue;
            String field = template.savedValueField();
            String memberClass = template.memberClass(project).className();
            var groups = template.storedReferenceGroups() == null
                    ? storedTextSetGroups(project, template, template.loadedMembers(project, instances), field)
                    : storedReferenceGroups(project, template, memberCards, memberClass);
            if (groups.isEmpty()) continue;
            indexMembership(groups, instances, membership.computeIfAbsent(template.id(),
                    ignored -> new LinkedHashMap<>()));
            var ordered = template.storedReferenceGroups() != null ? List.copyOf(groups)
                    : groups.stream().sorted(java.util.Comparator
                            .comparing((Group group) -> group.id.equals("@unmatched"))
                            .thenComparing(Group::getDisplayName)).toList();
            var root = ConfiguredGroups.templateRoot(template.id(), template.name(), template.name(),
                    memberClass, template.membersField(), "", field, ordered);
            bindings.add(new ConfiguredGroups.Binding(template.name(), memberClass, template.membersField(), "", root));
        }
    }

    private static Collection<Group> storedTextSetGroups(GeneratedProjectModel project, GroupTemplate template,
            Collection<? extends Viewable> cards, String field) {
        var groups = new LinkedHashMap<List<String>, Group>();
        for (var member : cards) {
            var values = storedTextSet(member, field);
            if (values.isEmpty() && template.unmatchedGroupName().isEmpty()) continue;
            groups.computeIfAbsent(values, key -> storedTextSetGroup(project, template, key))
                    .builtMembers.add(member);
        }
        return groups.values();
    }

    private static Collection<Group> storedReferenceGroups(GeneratedProjectModel project, GroupTemplate template,
            Collection<? extends Viewable> cards, String memberClass) {
        var grouping = template.storedReferenceGroups();
        boolean typedReferences = !template.savedValueSource(project).unclassedEntity();
        var byValue = new LinkedHashMap<InstanceRef, List<Group>>();
        var groups = new ArrayList<Group>();
        for (var rule : grouping.groups()) {
            var group = new Group(project, template, rule.id(), null, null, rule.name(), null, null, false);
            groups.add(group);
            rule.values().forEach(value -> byValue.computeIfAbsent(value, ignored -> new ArrayList<>()).add(group));
        }
        var unmatched = unmatchedGroup(project, template);
        for (var member : cards) {
            boolean eligible = grouping.includeSubclasses() ? isInstanceOf(project, member, memberClass)
                    : member.directClassNames().contains(memberClass);
            if (!eligible) continue;
            Object saved = FieldSet.of(member).readStored(grouping.field());
            var matched = new LinkedHashSet<Group>();
            for (var reference : references(saved)) {
                var identity = typedReferences ? InstanceRef.of(project, reference)
                        : new InstanceRef("", reference.getIdentifier());
                matched.addAll(byValue.getOrDefault(identity, List.of()));
            }
            if (matched.isEmpty()) unmatched.builtMembers.add(member);
            else matched.forEach(group -> group.builtMembers.add(member));
        }
        if (!template.unmatchedGroupName().isEmpty()) groups.add(unmatched);
        return groups.stream().filter(group -> !group.builtMembers.isEmpty()).toList();
    }

    private static Group unmatchedGroup(GeneratedProjectModel project, GroupTemplate template) {
        return new Group(project, template, "@unmatched", null, null, template.unmatchedGroupName(),
                null, null, false);
    }

    private static List<String> storedTextSet(Viewable member, String field) {
        // A displayed fallback can explain a missing source value, but it does not supply a saved value.
        Object value = FieldSet.of(member).readStored(field);
        Collection<?> values = value instanceof Collection<?> collection ? collection : java.util.Collections.singletonList(value);
        return values.stream().filter(CharSequence.class::isInstance)
                .map(item -> item.toString().strip().toLowerCase(java.util.Locale.ROOT))
                .filter(item -> !item.isEmpty()).distinct().sorted().toList();
    }

    private static Group storedTextSetGroup(GeneratedProjectModel project, GroupTemplate template, List<String> values) {
        if (values.isEmpty()) {
            return unmatchedGroup(project, template);
        }
        String identity = values.stream().map(value -> value.length() + ":" + value).collect(Collectors.joining());
        String id = "set:" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        String caption = String.join(", ", values);
        caption = Character.toUpperCase(caption.charAt(0)) + caption.substring(1);
        return new Group(project, template, id, null, null, caption, null, null, false);
    }

    private record SourceRow(Viewable record, Viewable description, String label) { }

    private static Map<SourceRow, Set<SourceRow>> outlineEdges(GeneratedProjectModel project,
            GroupTemplate template, Map<Key, SourceRow> rows) {
        boolean fromParents = !template.parentField().isBlank();
        String field = fromParents ? template.parentField() : template.childrenField();
        Map<InstanceRef, Set<InstanceRef>> pending = new LinkedHashMap<>();
        template.parentLinksForReview().forEach(link ->
                pending.computeIfAbsent(link.child(), ignored -> new LinkedHashSet<>()).add(link.parent()));
        Map<SourceRow, Set<SourceRow>> children = new LinkedHashMap<>();
        rows.values().forEach(row -> children.put(row, new LinkedHashSet<>()));
        for (var row : rows.values()) {
            var pendingParents = pending.isEmpty() ? Set.<InstanceRef>of()
                    : pending.getOrDefault(InstanceRef.of(project, row.record()), Set.of());
            for (var reference : references(row.record(), field)) {
                var related = rows.get(Key.of(reference));
                if (related == null || related == row) continue;
                if (!fromParents) children.get(row).add(related);
                else if (pendingParents.isEmpty() || !pendingParents.contains(InstanceRef.of(project, related.record()))) {
                    children.get(related).add(row);
                }
            }
        }
        ConfiguredGroups.removeCyclicChildLinks(rows.values(), children::get);
        return children;
    }

    /** Text is scoped by its parent groups. Equal captions in the same scope share a
     * node; different parent scopes keep their independently authored membership. */
    private static String textIdentity(SourceRow row, Map<SourceRow, List<SourceRow>> parents,
                                       Map<SourceRow, String> identities) {
        var known = identities.get(row);
        if (known != null) return known;
        String scope = parents.get(row).stream().map(parent -> textIdentity(parent, parents, identities))
                .distinct().sorted().collect(Collectors.joining(","));
        String id = "text:" + UUID.nameUUIDFromBytes((scope + '\0' + row.label()).getBytes(StandardCharsets.UTF_8));
        identities.put(row, id);
        return id;
    }

    private static FieldRef descriptionSchema(String type) {
        return FieldDefinitions.toFieldRef(new FieldDefinition(ViewableGroupFields.DESCRIPTION_FIELD,
                FieldType.ENTITY, type, FieldCardinality.SINGLE, FieldRenderMode.INLINE_DETAILS));
    }

    private static String nodeId(InstanceRef description) {
        return description.classId() + "/" + description.id();
    }

    static List<TemplateGroupSnapshot> snapshotBindings(GeneratedProjectModel project,
            List<ConfiguredGroups.Binding> bindings) {
        List<TemplateGroupSnapshot> saved = new ArrayList<>();
        for (var binding : bindings) {
            var pending = new ArrayDeque<ViewableGroup<?>>(binding.root().getChildren());
            if (!(pending.peekFirst() instanceof Group first)) continue;
            var template = first.template;
            if (template.groupsSavedValues()) continue;
            var memberClass = project.findClass(binding.memberClass());
            var description = first.template.description(project);
            if (memberClass == null) continue;
            var nodes = new LinkedHashMap<String, TemplateGroupSnapshot.Node>();
            while (!pending.isEmpty()) {
                var group = (Group) pending.removeFirst();
                if (group.unmatchedMembers != null || group.referenceSubgroup || nodes.containsKey(group.id)) continue;
                nodes.put(group.id, new TemplateGroupSnapshot.Node(group.id,
                        InstanceRef.of(project, group.record), InstanceRef.of(project, group.description), group.label,
                        group.builtMembers.stream().map(member -> InstanceRef.of(project, member)).toList(),
                        group.children.stream().filter(child -> !child.referenceSubgroup)
                                .map(child -> child.id).toList(),
                        group.otherSources.stream().map(record -> InstanceRef.of(project, record)).toList(),
                        List.copyOf(group.decisions.values()), group.groupSource, group.textFields));
                pending.addAll(group.children);
            }
            saved.add(new TemplateGroupSnapshot(template.id(), template.name(), template.sourceClassId(),
                    memberClass.declarationId(), description == null ? "" : description.declarationId(),
                    binding.membersField(), binding.outlineField(),
                    ((ConfiguredGroup) binding.root()).groupingField().map(FieldPath::dotted).orElse(""),
                    template.includeChildGroupMembers(),
                    List.copyOf(nodes.values())));
        }
        return List.copyOf(saved);
    }

    /** Resolve saved edges onto this consumer's canonical typed instances. */
    static List<ConfiguredGroups.Binding> restore(GeneratedProjectModel project,
            Collection<? extends Viewable> instances, Collection<? extends Viewable> memberCards,
            List<TemplateGroupSnapshot> saved) {
        Map<InstanceRef, Viewable> loaded = new LinkedHashMap<>();
        instances.forEach(instance -> loaded.putIfAbsent(InstanceRef.of(project, instance), instance));
        Map<String, Map<Key, List<Group>>> membership = new LinkedHashMap<>();
        List<ConfiguredGroups.Binding> bindings = new ArrayList<>();
        for (var snapshot : saved) {
            var template = project.findGroupTemplate(snapshot.templateId());
            if (template == null || template.groupsSavedValues()) continue;
            boolean fromList = template.groupSource() != null;
            var source = project.resolveClass(snapshot.sourceClassId(), "");
            var member = project.resolveClass(snapshot.memberClassId(), "");
            var description = template.acquisition() == null
                    ? project.resolveClass(snapshot.descriptionClassId(), "") : null;
            if (member == null || !fromList && (source == null || template.acquisition() == null
                    && description == null && !snapshot.descriptionClassId().isBlank())) continue;
            String unmatchedName = template.unmatchedGroupName();
            if (snapshot.nodes().isEmpty() && unmatchedName.isEmpty()) continue;
            String sourceClass = fromList ? template.name() : source.className();
            var descriptionSchema = description == null ? null : descriptionSchema(description.className());
            var membersField = fromList ? null : source.effectiveFields(project).stream()
                    .filter(field -> snapshot.membersField().equals(field.name())).findFirst().orElse(null);
            String category = fromList ? "" : ConfiguredGroups.populationCategory(
                    ClassSourceBindings.alternativePopulationSource(source));
            Map<String, Group> groups = new LinkedHashMap<>();
            Map<String, Group> savedIds = new LinkedHashMap<>();
            for (var node : snapshot.nodes()) {
                var record = loaded.get(node.source());
                var details = description == null ? null : loaded.get(node.description());
                String id = node.description() == null ? node.id() : nodeId(node.description());
                var evidence = record == null || membersField == null ? null
                        : new ConfiguredGroups.EvidenceFields(record, sourceClass, membersField, category);
                var group = groups.computeIfAbsent(id, key -> new Group(project, template, key, record, details,
                        node.label(), descriptionSchema, evidence, snapshot.includeChildGroupMembers()));
                group.groupSource = node.groupSource();
                group.textFields = node.textFields();
                if (record != null && group.record != record) group.otherSources.add(record);
                node.otherSources().stream().map(loaded::get).filter(Objects::nonNull)
                        .forEach(group.otherSources::add);
                node.members().stream().map(loaded::get).filter(Objects::nonNull)
                        .filter(value -> isInstanceOf(project, value, member.className())).forEach(group.builtMembers::add);
                node.membershipDecisions().forEach(decision ->
                        group.decisions.put(decision.site().owner(), decision));
                savedIds.put(node.id(), group);
            }
            boolean fromParents = !template.parentField().isBlank();
            if (fromParents) {
                outlineSavedParentLinks(project, template, groups.values());
            } else {
                for (var node : snapshot.nodes()) {
                    var parent = savedIds.get(node.id());
                    node.children().stream().map(savedIds::get).filter(child -> child != null && child != parent)
                            .forEach(parent.children::add);
                }
            }
            connect(groups.values());
            indexMembership(groups.values(), instances, membership.computeIfAbsent(template.id(),
                    ignored -> new LinkedHashMap<>()));
            var rootGroups = roots(groups.values());
            if (!unmatchedName.isEmpty()) {
                var unmatched = new Group(project, template, "@unmatched", null, null,
                        unmatchedName, null, null, false);
                var eligible = List.copyOf(TemplateGroupSnapshot.reviewMembers(project, template, instances).values());
                unmatched.unmatchedMembers = () -> {
                    var assigned = new LinkedHashSet<Viewable>();
                    groups.values().forEach(group -> assigned.addAll(group.getMembers()));
                    return eligible.stream().filter(value -> !assigned.contains(value)).toList();
                };
                rootGroups.add(unmatched);
            }
            String outlineField = fromParents ? template.outlineField() : snapshot.childrenField();
            var root = ConfiguredGroups.templateRoot(template.id(), template.name(), sourceClass,
                    member.className(), snapshot.membersField(), outlineField, snapshot.groupingField(),
                    rootGroups);
            bindings.add(new ConfiguredGroups.Binding(sourceClass, member.className(),
                    snapshot.membersField(), outlineField, root));
        }
        addStoredValueGroups(project, instances, memberCards, membership, bindings);
        installMembership(project, instances, membership);
        return List.copyOf(bindings);
    }

    private static void outlineSavedParentLinks(GeneratedProjectModel project, GroupTemplate template,
            Collection<Group> groups) {
        Map<Key, SourceRow> rows = new LinkedHashMap<>();
        Map<SourceRow, Group> owners = new LinkedHashMap<>();
        for (var group : groups) {
            var records = new ArrayList<>(group.otherSources);
            if (group.record != null) records.add(group.record);
            for (var record : records) {
                var row = new SourceRow(record, group.description, group.label);
                rows.put(Key.of(record), row);
                owners.put(row, group);
            }
        }
        outlineEdges(project, template, rows).forEach((parent, descendants) -> {
            var group = owners.get(parent);
            descendants.stream().map(owners::get).filter(child -> child != group).forEach(group.children::add);
        });
        ConfiguredGroups.removeCyclicChildLinks(groups, group -> group.children);
    }

    static ConfiguredGroups.MembershipTarget membershipTarget(List<ConfiguredGroups.Binding> bindings,
            String ownerClass, String ownerId, String field) {
        for (var binding : bindings) {
            for (var group : nodes(binding)) {
                if (group.template.groupsSavedValues()) continue;
                boolean groupAddress = MEMBERS.equals(field) && group.identityTypeName().equals(ownerClass)
                        && group.getIdentifier().equals(ownerId);
                boolean sourceAddress = binding.membersField().equals(field)
                        && group.matchesSource(ownerClass, ownerId, binding.groupClass());
                if (groupAddress || sourceAddress) {
                    return new ConfiguredGroups.MembershipTarget(group, binding.memberClass(),
                            group.directMembers());
                }
            }
        }
        return null;
    }

    static List<ConfiguredGroups.MembershipTarget> membershipTargets(List<ConfiguredGroups.Binding> bindings) {
        return bindings.stream().flatMap(binding -> nodes(binding).stream()
                .filter(group -> !group.template.groupsSavedValues())
                .map(group -> new ConfiguredGroups.MembershipTarget(group, binding.memberClass(),
                        group.directMembers()))).toList();
    }

    static ConfiguredGroups.MembershipTarget membershipTarget(List<ConfiguredGroups.Binding> bindings,
            ViewableGroup<?> node) {
        for (var binding : bindings) {
            for (var group : nodes(binding)) {
                if (group.template.groupsSavedValues()) continue;
                if (group == node) return new ConfiguredGroups.MembershipTarget(group, binding.memberClass(),
                        group.directMembers());
            }
        }
        return null;
    }

    private static Correction retargetLegacy(List<ConfiguredGroups.Binding> bindings, Correction correction) {
        if (!Correction.REFERENCE_COLLECTION.equals(correction.valueKind())) return correction;
        var target = membershipTarget(bindings, correction.type(), correction.qid(), correction.field());
        return target == null ? correction : target.address(correction);
    }

    /** Apply saved or newly accepted edits to the existing group nodes. Source records
     * only supply Build inputs and evidence, so a group edit never writes their fields. */
    static int applyMembershipCorrections(DomainModel domain, List<ConfiguredGroups.Binding> bindings,
                                          List<Correction> corrections, boolean replayLegacy) {
        if (corrections.isEmpty() || bindings.isEmpty()) return 0;
        var edits = corrections.stream().map(correction -> replayLegacy
                ? retargetLegacy(bindings, correction) : correction).toList();
        var byTarget = new LinkedHashMap<Corrections.Target, List<Correction>>();
        for (var edit : edits) {
            if (MEMBERS.equals(edit.field())) {
                byTarget.computeIfAbsent(new Corrections.Target(edit.type(), edit.qid(), edit.field()),
                        ignored -> new ArrayList<>()).add(edit);
            }
        }
        if (byTarget.isEmpty()) return 0;
        Map<Corrections.Target, List<Viewable>> members = new LinkedHashMap<>();
        var allNodes = bindings.stream().flatMap(binding -> nodes(binding).stream()).toList();
        for (var group : allNodes) {
            if (group.template.groupsSavedValues()) continue;
            var target = new Corrections.Target(group, MEMBERS);
            if (byTarget.containsKey(target)) members.put(target, group.directMembers());
        }
        if (members.isEmpty()) return 0;
        int changed = Corrections.applyReferenceCollections(domain.instances(), members, edits);
        for (var group : allNodes) {
            var target = new Corrections.Target(group, MEMBERS);
            if (!members.containsKey(target)) continue;
            group.setCuratedMembers(members.get(target));
            group.reviewedEvidence.addAll(byTarget.get(target));
        }
        refreshMembership(domain.instances(), allNodes);
        return changed;
    }

    static List<Viewable> referenceSubgroupOwners(List<ConfiguredGroups.Binding> bindings, String templateId) {
        return bindings.stream().flatMap(binding -> binding.independentTargets().stream())
                .filter(Group.class::isInstance).map(Group.class::cast)
                .filter(group -> group.referenceSubgroup && group.template.id().equals(templateId))
                .map(group -> group.record).distinct().toList();
    }

    private static List<Group> nodes(ConfiguredGroups.Binding binding) {
        return binding.nodes().stream().filter(Group.class::isInstance)
                .map(Group.class::cast).filter(group -> !group.referenceSubgroup).toList();
    }

    private static void refreshMembership(Collection<? extends Viewable> instances, List<Group> groups) {
        Map<String, Map<Key, List<Group>>> membership = new LinkedHashMap<>();
        groups.stream().collect(Collectors.groupingBy(group -> group.template.id(), LinkedHashMap::new,
                Collectors.toList())).forEach((template, nodes) ->
                indexMembership(nodes, instances, membership.computeIfAbsent(template, ignored -> new LinkedHashMap<>())));
        if (!groups.isEmpty()) installMembership(groups.getFirst().project, instances, membership);
    }

    private static void connect(Collection<Group> groups) {
        ConfiguredGroups.removeCyclicChildLinks(groups, group -> group.children);
        groups.forEach(group -> group.children.forEach(child -> child.parents.add(group)));
    }

    private static void indexMembership(Collection<Group> groups, Collection<? extends Viewable> instances,
                                        Map<Key, List<Group>> members) {
        for (var group : groups) group.children.removeIf(child -> child.referenceSubgroup);
        for (var group : groups) {
            group.effectiveMembers = null;
            if (group.includeChildMembers) group.includeDescendantMembers();
            group.getMembers().forEach(member -> members.computeIfAbsent(Key.of(member), ignored -> new ArrayList<>())
                    .add(group));
        }
        if (groups.isEmpty()) return;
        var first = groups.iterator().next();
        inheritMembership(first, instances, members);
        addReferenceSubgroups(groups, instances, members, first.template.referenceSubgroups());
        for (var group : groups) {
            if (group.recordIsCard() && group.record instanceof WikidataDynamicObject card) {
                card.runtimeFieldValue(group.template.membersField(), group.getMembers());
                card.groupCardFields(group::withEvidence);
            }
        }
    }

    private static void inheritMembership(Group first, Collection<? extends Viewable> instances,
                                          Map<Key, List<Group>> members) {
        String field = first.template.inheritMembershipFrom();
        if (field.isBlank()) return;
        Map<Key, List<Group>> inherited = new LinkedHashMap<>();
        Map<Group, List<Viewable>> additions = new LinkedHashMap<>();
        for (var instance : first.template.loadedMembers(first.project, instances)) {
            var identity = Key.of(instance);
            if (members.containsKey(identity)) continue;
            if (!(FieldSet.of(instance).read(field) instanceof Viewable reference)) continue;
            var sourceGroups = members.get(Key.of(reference));
            if (sourceGroups == null) continue;
            inherited.put(identity, sourceGroups);
            sourceGroups.forEach(group -> additions.computeIfAbsent(group, ignored -> new ArrayList<>()).add(instance));
        }
        // Only direct matches can supply inherited membership. Curated and built members stay separate.
        additions.forEach((group, values) -> {
            var effective = new LinkedHashSet<>(group.getMembers());
            effective.addAll(values);
            group.effectiveMembers = List.copyOf(effective);
        });
        members.putAll(inherited);
    }

    /** Subdivide a group from the loaded reference collections. The parent's effective
     * membership stays available to grouped maps and other consumers. Its backlinks prefer
     * the derived children for members that have a matching reference. */
    private static void addReferenceSubgroups(Collection<Group> groups,
            Collection<? extends Viewable> instances, Map<Key, List<Group>> membership,
            GroupTemplate.ReferenceSubgroups rule) {
        if (rule == null) return;
        var parent = groups.stream().filter(group -> group.id.equals(rule.parentGroupId()))
                .findFirst().orElse(null);
        if (parent == null) return;
        var eligible = new LinkedHashMap<Key, Viewable>();
        parent.getMembers().forEach(member -> eligible.put(Key.of(member), member));
        for (var owner : parent.template.loadedMembers(parent.project, instances)) {
            var members = references(owner, rule.membersField()).stream()
                    .map(value -> eligible.get(Key.of(value))).filter(Objects::nonNull).distinct().toList();
            if (members.isEmpty()) continue;
            var identity = InstanceRef.of(parent.project, owner);
            String name = rule.subgroupName(identity.classId(), identity.id(), owner.getDisplayName());
            var subgroup = new Group(parent.project, parent.template,
                    parent.id + "/references/" + nodeId(identity), owner, null, name, null, null, false);
            subgroup.referenceSubgroup = true;
            subgroup.builtMembers.addAll(members);
            subgroup.parents.add(parent);
            parent.children.add(subgroup);
            for (var member : members) {
                var key = Key.of(member);
                var links = new ArrayList<>(membership.getOrDefault(key, List.of()));
                links.remove(parent);
                links.add(subgroup);
                membership.put(key, links);
            }
        }
    }

    private static void installMembership(GeneratedProjectModel project, Collection<? extends Viewable> instances,
                                          Map<String, Map<Key, List<Group>>> membership) {
        for (var instance : instances) {
            var clazz = project.findClass(instance.typeName());
            if (clazz == null) continue;
            for (var field : clazz.effectiveFields(project)) {
                String templateId = field.membershipTemplateId();
                if (templateId.isBlank()) continue;
                var groupsByMember = membership.getOrDefault(templateId, Map.of());
                String mapField = field.membershipMapField();
                Collection<Group> groups = groupsByMember.getOrDefault(Key.of(instance), List.of());
                if (!mapField.isEmpty()) {
                    Object saved = FieldSet.of(instance).read(mapField);
                    groups = saved instanceof Map<?, ?> map ? references(map.keySet()).stream()
                            .flatMap(key -> groupsByMember.getOrDefault(Key.of(key), List.of()).stream())
                            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new))
                            : List.of();
                }
                String valueField = field.membershipValueField();
                List<?> values = valueField.isEmpty() ? groups.stream().map(group -> group.recordIsCard() ? group.record : group)
                        .toList() : groups.stream()
                        .flatMap(group -> group.textFields.getOrDefault(valueField, List.of()).stream())
                        .distinct().toList();
                if (instance instanceof WikidataDynamicObject dynamic) {
                    if (!valueField.isEmpty() && !field.sourceBindings().isEmpty()) {
                        dynamic.runtimeCollectionFallback(field.name(), values);
                    } else {
                        dynamic.runtimeFieldValue(field.name(), values);
                    }
                } else {
                    FieldSet.of(instance).write(field.name(), values);
                }
            }
        }
    }

    private static boolean isInstanceOf(GeneratedProjectModel project, Viewable instance, String type) {
        return instance.directClassNames().stream().anyMatch(actual -> project.isSameOrSubclass(actual, type));
    }

    private static List<Viewable> references(Viewable source, String field) {
        if (field.isBlank()) return List.of();
        return references(FieldSet.of(source).read(field));
    }

    private static List<Viewable> references(Object value) {
        Collection<?> values = value instanceof Map<?, ?> map ? map.values()
                : value instanceof Collection<?> collection ? collection
                : value == null ? List.of() : List.of(value);
        return values.stream().filter(Viewable.class::isInstance).map(Viewable.class::cast).toList();
    }

    private static List<Group> roots(Collection<Group> groups) {
        List<Group> roots = new ArrayList<>(groups.stream().filter(group -> group.parents.isEmpty()).toList());
        Set<Group> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<>(roots);
        for (var group : groups) {
            while (!pending.isEmpty()) {
                var current = pending.removeFirst();
                if (seen.add(current)) pending.addAll(current.children);
            }
            // A cycle can leave a component without a root. Keep its actual groups inspectable.
            if (!seen.contains(group)) {
                roots.add(group);
                pending.add(group);
            }
        }
        return roots;
    }

    private record Key(String type, String id) {
        private static Key of(Viewable value) {
            return new Key(value.identityTypeName(), value.getIdentifier());
        }
    }

    private static final class Group implements ViewableGroup<Viewable>, ConfiguredGroup {
        private final GeneratedProjectModel project;
        private final GroupTemplate template;
        private final String id;
        private final Viewable record;
        private final Viewable description;
        private final String label;
        private final FieldRef descriptionSchema;
        private final boolean includeChildMembers;
        private final Set<Viewable> builtMembers = new LinkedHashSet<>();
        private List<Viewable> curatedMembers;
        // A live complement, so accepting or editing a group also updates the remainder.
        private Supplier<List<Viewable>> unmatchedMembers;
        private final Set<Viewable> otherSources = new LinkedHashSet<>();
        private final Map<Identity, Decision> decisions = new LinkedHashMap<>();
        private final Set<Correction> reviewedEvidence = new LinkedHashSet<>();
        private final ConfiguredGroups.EvidenceFields evidence;
        private SourceRef groupSource;
        private Map<String, List<String>> textFields = Map.of();
        private List<Viewable> effectiveMembers;
        private boolean referenceSubgroup;
        private final Set<Group> children = new LinkedHashSet<>();
        private final Set<Group> parents = new LinkedHashSet<>();

        private Group(GeneratedProjectModel project, GroupTemplate template, String id, Viewable record, Viewable description, String label,
                      FieldRef descriptionSchema, ConfiguredGroups.EvidenceFields evidence, boolean includeChildMembers) {
            this.project = project;
            this.template = template;
            this.id = id;
            this.record = record;
            this.description = description;
            this.label = label;
            this.descriptionSchema = descriptionSchema;
            this.includeChildMembers = includeChildMembers;
            this.evidence = evidence;
        }

        private boolean matchesSource(String type, String id, String sourceClass) {
            return matchesSource(record, type, id, sourceClass)
                    || otherSources.stream().anyMatch(value -> matchesSource(value, type, id, sourceClass));
        }

        private boolean matchesSource(Viewable source, String type, String id, String sourceClass) {
            return source != null && id.equals(source.getIdentifier())
                    && (sourceClass.equals(type) || source.identityTypeName().equals(type)
                            || type != null && source.directClassNames().contains(type));
        }

        private List<Viewable> directMembers() {
            return curatedMembers == null ? List.copyOf(builtMembers) : curatedMembers;
        }

        private void setCuratedMembers(List<Viewable> values) {
            var memberClass = template.memberClass(project);
            curatedMembers = values.stream().filter(value -> isInstanceOf(project, value, memberClass.className()))
                    .distinct().toList();
        }

        private boolean recordIsCard() {
            return template.recordAsCard() && record != null && record == description;
        }

        @Override public String getIdentifier() { return recordIsCard() ? record.getIdentifier() : id; }
        @Override public String typeName() { return recordIsCard() ? record.typeName() : template.name(); }
        @Override public String identityTypeName() { return recordIsCard() ? record.identityTypeName() : template.id(); }
        @Override public String getDisplayName() { return description == null ? label : description.getDisplayName(); }
        @Override public String getFullName() { return getDisplayName(); }
        @Override public boolean navigationOnly() { return !recordIsCard(); }
        @Override public Role getRole() { return Role.BUCKET; }
        @Override public Viewable getKeyRef() { return record; }
        @Override public Viewable sourceRecord() { return record; }
        @Override public List<Viewable> sourceRecords() {
            if (otherSources.isEmpty()) return ConfiguredGroup.super.sourceRecords();
            var records = new ArrayList<Viewable>();
            if (record != null) records.add(record);
            records.addAll(otherSources);
            return List.copyOf(records);
        }
        @Override public Viewable description() { return recordIsCard() ? null : description; }
        @Override public Set<String> membershipEvidenceFields() {
            return evidence == null ? groupSource == null ? Set.of() : Set.of(GroupSource.FIELD.name())
                    : ConfiguredGroups.EvidenceFields.FIELD_NAMES;
        }
        @Override public Viewable recordCard() { return recordIsCard() ? record : null; }
        @Override public Viewable groupCardTarget() {
            var card = recordCard();
            return card != null ? card : unmatchedMembers == null ? this : null;
        }
        @Override public List<Viewable> getMembers() {
            if (unmatchedMembers != null) return unmatchedMembers.get();
            return effectiveMembers == null ? directMembers() : effectiveMembers;
        }
        @Override public List<Group> getChildren() { return List.copyOf(children); }
        @Override public Group getParent() { return parents.isEmpty() ? null : parents.iterator().next(); }
        @Override public boolean inferParentsFromMembers() { return false; }

        private void includeDescendantMembers() {
            var seen = Collections.newSetFromMap(new IdentityHashMap<Group, Boolean>());
            var pending = new ArrayDeque<Group>();
            var combined = new LinkedHashSet<Viewable>();
            pending.add(this);
            while (!pending.isEmpty()) {
                var group = pending.removeFirst();
                if (!seen.add(group)) continue;
                combined.addAll(group.directMembers());
                pending.addAll(group.children);
            }
            effectiveMembers = List.copyOf(combined);
        }

        private Decision decision(Viewable source) {
            var ref = InstanceRef.of(project, source);
            return decisions.get(new Identity(ref.classId(), ref.id()));
        }

        private FieldSet withEvidence(FieldSet fields) {
            return evidence == null ? fields : evidence.overlay(fields, getMembers(), otherSources,
                    List.copyOf(reviewedEvidence), this::decision);
        }

        @Override public FieldSet fields() {
            if (recordIsCard()) {
                FieldRef members = template.cardMembers(project);
                return new SchemaFieldSet(record.fields(), () -> List.of(members));
            }
            var fields = new FieldSet() {
                @Override public List<FieldRef> fields() {
                    var declared = new ArrayList<FieldRef>();
                    if (descriptionSchema != null) declared.add(descriptionSchema);
                    if (groupSource != null) declared.add(GroupSource.FIELD);
                    textFields.keySet().forEach(name ->
                            declared.add(FieldRef.of(name, FieldKind.COLLECTION, "Text", false, true, false)));
                    return List.copyOf(declared);
                }
                @Override public Object read(String name) {
                    if (groupSource != null && GroupSource.FIELD.name().equals(name)) {
                        return GroupSource.link(groupSource);
                    }
                    if (textFields.containsKey(name)) return textFields.get(name);
                    return has(name) ? description : null;
                }
                @Override public boolean has(String name) {
                    return textFields.containsKey(name) || groupSource != null && GroupSource.FIELD.name().equals(name)
                            || descriptionSchema != null && descriptionSchema.name().equals(name);
                }
                @Override public void write(String name, Object value) {
                    throw new UnsupportedOperationException("The group description is read-only.");
                }
            };
            return ViewableGroupFields.describedGroup(this, withEvidence(fields));
        }
    }
}
