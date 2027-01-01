package domain.transform.app;

import domain.DomainModel;
import domain.membership.CorroboratedMembership.Decision;
import domain.curation.Correction;
import domain.curation.Corrections;
import domain.curation.CorrectionPolicy;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSet;
import objectview.group.MultiRootGroup;
import objectview.group.ViewableGroup;
import objectview.group.ViewableGroupFields;
import objectview.viewconfig.DomainGroupRoot;
import domain.transform.ConfiguredGroup;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.TemplateGroupSnapshot;
import domain.transform.NodeKey;
import domain.config.ClassSourceBindings;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.datasource.api.SourceRecipe;
import domain.datasource.wikipedia.WikipediaCategoryPopulationOperation;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.provenance.WikipediaSource;
import domain.runtime.WikidataDynamicObject;
import domain.transform.GroupSource;
import objectview.field.LinkedTextSequence;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The one adaptation from a configured group class to ordinary ObjectView groups.
 *
 * <p>The model supplies the semantic fact (which field holds members); the generated
 * or loaded instance supplies the values. ModelBuilder and TransformApp consume these
 * same bindings, so neither infers a group from a class name or field shape.
 */
public final class ConfiguredGroups {

    public record Binding(
            String groupClass,
            String memberClass,
            String membersField,
            String outlineField,
            ViewableGroup<?> root) {
        public boolean usesDirectChildGroups() {
            return !outlineField.isBlank();
        }

        /** Groups with their own card identity can reveal this section from a link. */
        public List<Viewable> independentTargets() {
            return nodes().stream().filter(group -> group.groupCardTarget() == group)
                    .map(Viewable.class::cast).toList();
        }

        /** The outline owns independent group cards and the instance cards it displays directly. */
        public Map<Viewable, ViewableGroup<?>> outlineTargets() {
            Map<Viewable, ViewableGroup<?>> targets = new LinkedHashMap<>();
            for (var group : nodes()) {
                var record = group.recordCard();
                if (record != null) targets.putIfAbsent(record, group);
                else if (group.groupCardTarget() == group) targets.putIfAbsent(group, group);
            }
            return targets;
        }

        List<ViewableGroup<?>> nodes() {
            var nodes = new ArrayList<ViewableGroup<?>>();
            var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<ViewableGroup<?>, Boolean>());
            var pending = new java.util.ArrayDeque<ViewableGroup<?>>(root.getChildren());
            while (!pending.isEmpty()) {
                var group = pending.removeFirst();
                if (!seen.add(group)) continue;
                nodes.add(group);
                pending.addAll(group.getChildren());
            }
            return List.copyOf(nodes);
        }
    }

    private ConfiguredGroups() { }

    /** Linkable groups in the saved outline, indexed under their own and description identities. */
    public static final class LinkIndex {
        public record Target(String memberClass, ViewableGroup<?> group) { }

        private final DomainModel domain;
        private final Map<String, List<Target>> byId = new HashMap<>();

        public LinkIndex(DomainModel domain) {
            this.domain = domain;
            if (domain == null) return;
            for (var binding : presentationBindings(domain)) {
                for (var node : binding.independentTargets()) {
                    if (!(node instanceof ViewableGroup<?> group)) continue;
                    var target = new Target(binding.memberClass(), group);
                    add(group.getIdentifier(), target);
                    if (group.description() != null) {
                        add(group.description().getIdentifier(), target);
                    }
                }
            }
        }

        private void add(String id, Target target) {
            if (id != null && !id.isBlank()) byId.computeIfAbsent(id, ignored -> new ArrayList<>()).add(target);
        }

        public Optional<Target> find(String type, String id) {
            var candidates = byId.getOrDefault(id, List.of());
            var exact = candidates.stream().filter(target -> id.equals(target.group().getIdentifier())
                            && (type.equals(target.group().typeName())
                            || type.equals(target.group().identityTypeName())))
                    .distinct().limit(2).toList();
            if (!exact.isEmpty()) return exact.size() == 1 ? Optional.of(exact.getFirst()) : Optional.empty();

            var descriptions = candidates.stream()
                    .filter(target -> target.group().description() != null
                            && id.equals(target.group().description().getIdentifier())
                            && (type.equals(target.memberClass()) || domain.isSubclassOf(target.memberClass(), type)))
                    .distinct().limit(2).toList();
            return descriptions.size() == 1 ? Optional.of(descriptions.getFirst()) : Optional.empty();
        }
    }

    public static Viewable sourceRecord(ViewableGroup<?> group) {
        if (group instanceof ConfiguredGroup configured && configured.sourceRecord() != null) {
            return configured.sourceRecord();
        }
        return group.getKeyRef();
    }

    public static List<Viewable> sourceRecords(ViewableGroup<?> group) {
        if (group instanceof ConfiguredGroup configured) {
            var records = configured.sourceRecords();
            if (!records.isEmpty()) return records;
        }
        var record = group.getKeyRef();
        return record == null ? List.of() : List.of(record);
    }

    static ViewableGroup<?> templateRoot(String id, String label, String sourceClass, String memberClass,
                                         String membersField, String childrenField,
                                         String groupingField,
                                         List<? extends ViewableGroup<Viewable>> groups) {
        return new ConfiguredClassGroup(id, label, sourceClass, memberClass, membersField,
                childrenField, groupingField, List.copyOf(groups));
    }

    /** The selected class's own groups and inherited group roots, restricted to its pool. */
    public static ViewableGroup<?> forClass(
            DomainModel domain, String type, Collection<? extends Viewable> instances) {
        var scope = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<Viewable, Boolean>());
        scope.addAll(instances);
        List<ViewableGroup<?>> roots = new ArrayList<>();
        ViewableGroup<?> exact = domain.groupRoot(type);
        if (exact != null) roots.add(exact);
        for (DomainGroupRoot binding : domain.groupRootBindings()) {
            if (type.equals(binding.memberType()) || !domain.isSubclassOf(type, binding.memberType())) continue;
            var path = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<ViewableGroup<?>, Boolean>());
            // The ancestor's "All" container is not itself a category. Add its
            // applicable branches beside the selected class's own root.
            for (ViewableGroup<?> child : binding.root().getChildren()) {
                ScopedGroup branch = ScopedGroup.of(child, null, scope, path);
                if (branch != null) roots.add(branch);
            }
        }
        if (roots.size() == 1 && exact != null) return exact;
        return MultiRootGroup.container(roots, "All " + type, instances);
    }

    /** A read-only projection of existing groups, not a new membership or facet rule. */
    private static final class ScopedGroup implements ViewableGroup<Viewable> {
        private final ViewableGroup<?> source;
        private final ScopedGroup parent;
        private final List<Viewable> members;
        private final List<ScopedGroup> children = new ArrayList<>();

        private ScopedGroup(ViewableGroup<?> source, ScopedGroup parent, java.util.Set<Viewable> scope) {
            this.source = source;
            this.parent = parent;
            this.members = source.getMembers().stream().filter(scope::contains)
                    .map(Viewable.class::cast).toList();
        }

        private static ScopedGroup of(ViewableGroup<?> source, ScopedGroup parent,
                                      java.util.Set<Viewable> scope,
                                      java.util.Set<ViewableGroup<?>> path) {
            if (!path.add(source)) return null;
            var group = new ScopedGroup(source, parent, scope);
            for (ViewableGroup<?> child : source.getChildren()) {
                ScopedGroup projected = of(child, group, scope, path);
                if (projected != null) group.children.add(projected);
            }
            path.remove(source);
            return group.members.isEmpty() && group.children.isEmpty() ? null : group;
        }

        @Override public String getIdentifier() { return source.getIdentifier(); }
        @Override public String getDisplayName() { return source.getDisplayName(); }
        @Override public String getFullName() { return source.getFullName(); }
        @Override public String getReferenceLabel() { return source.getReferenceLabel(); }
        @Override public String groupKey() { return source.groupKey(); }
        @Override public String typeName() { return source.typeName(); }
        @Override public String identityTypeName() { return source.identityTypeName(); }
        @Override public Role getRole() { return source.getRole(); }
        @Override public Viewable getKeyRef() { return source.getKeyRef(); }
        @Override public Viewable description() { return source.description(); }
        @Override public Set<String> membershipEvidenceFields() { return source.membershipEvidenceFields(); }
        @Override public Viewable recordCard() { return source.recordCard(); }
        @Override public Viewable groupCardTarget() { return source.groupCardTarget(); }
        @Override public boolean initiallyExpanded() { return source.initiallyExpanded(); }
        @Override public boolean inferParentsFromMembers() { return source.inferParentsFromMembers(); }
        @Override public ScopedGroup getParent() { return parent; }
        @Override public List<Viewable> getMembers() { return members; }
        @Override public List<ScopedGroup> getChildren() { return List.copyOf(children); }
        @Override public FieldSet fields() {
            return ViewableGroupFields.of(this, source.fields());
        }
    }

    public static List<Binding> materialize(
            GeneratedProjectModel model,
            Collection<? extends Viewable> instances) {
        return materialize(model, instances, null, null, instances);
    }

    private static List<Binding> materialize(GeneratedProjectModel model,
            Collection<? extends Viewable> instances, List<TemplateGroupSnapshot> savedTemplates,
            BuiltGroupMembership membership, Collection<? extends Viewable> memberCards) {
        if (model == null || instances == null || instances.isEmpty()) return List.of();
        return savedTemplates == null ? GroupTemplates.materialize(model, instances, memberCards, membership)
                : GroupTemplates.restore(model, instances, memberCards, savedTemplates);
    }

    static <G> void removeCyclicChildLinks(Collection<G> groups,
            java.util.function.Function<G, Collection<G>> children) {
        Set<G> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Set<G> path = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (G group : groups) removeCyclicChildLinks(group, children, visited, path);
    }

    private static <G> void removeCyclicChildLinks(G group, java.util.function.Function<G, Collection<G>> children,
            Set<G> visited, Set<G> path) {
        if (!visited.add(group)) return;
        path.add(group);
        children.apply(group).removeIf(path::contains);
        children.apply(group).forEach(child -> removeCyclicChildLinks(child, children, visited, path));
        path.remove(group);
    }

    /** The already-materialized configured group-class root in a loaded domain. This
     * is the one discovery path for consumers that show a group class itself: they must
     * not reinterpret its member field or rebuild another group adapter. */
    public static Binding bindingForGroupClass(
            Collection<objectview.viewconfig.DomainGroupRoot> roots,
            String groupClass) {
        if (roots == null || groupClass == null || groupClass.isBlank()) return null;
        java.util.Set<ViewableGroup<?>> seen = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        for (objectview.viewconfig.DomainGroupRoot root : roots) {
            Binding found = findBinding(root == null ? null : root.root(), groupClass, seen);
            if (found != null) return found;
        }
        return null;
    }

    private static Binding findBinding(
            ViewableGroup<?> group, String groupClass,
            java.util.Set<ViewableGroup<?>> seen) {
        if (group == null || !seen.add(group)) return null;
        if (group instanceof ConfiguredClassGroup configured
                && groupClass.equals(configured.groupClass)) {
            return new Binding(configured.groupClass, configured.memberClass,
                    configured.membersField, configured.outlineField, configured);
        }
        for (ViewableGroup<?> child : group.getChildren()) {
            Binding found = findBinding(child, groupClass, seen);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * The configured groups as the one root bound to each member type: an "All" root
     * over every instance of that type, holding one child per configured group class.
     * TransformApp starts from the same root name for a type it has no saved tree for.
     */
    public static List<DomainGroupRoot> rootBindings(
            GeneratedProjectModel model,
            Collection<? extends Viewable> instances) {
        return rootBindings(model, instances, null, null);
    }

    public static List<DomainGroupRoot> rootBindings(GeneratedProjectModel model,
            Collection<? extends Viewable> instances, List<TemplateGroupSnapshot> savedTemplates,
            BuiltGroupMembership membership) {
        return rootBindings(model, instances, savedTemplates, membership, instances);
    }

    public static List<DomainGroupRoot> rootBindings(GeneratedProjectModel model,
            Collection<? extends Viewable> instances, List<TemplateGroupSnapshot> savedTemplates,
            BuiltGroupMembership membership, Collection<? extends Viewable> memberCards) {
        Map<String, List<ViewableGroup<?>>> byMember = new java.util.LinkedHashMap<>();
        for (Binding binding : materialize(model, instances, savedTemplates, membership, memberCards)) {
            byMember.computeIfAbsent(binding.memberClass(), ignored -> new ArrayList<>())
                    .add(binding.root());
        }
        List<DomainGroupRoot> result = new ArrayList<>();
        byMember.forEach((memberClass, roots) -> {
            List<Viewable> all = instances.stream()
                    .filter(value -> value != null && isInstanceOf(model, value, memberClass))
                    .map(Viewable.class::cast).toList();
            result.add(new DomainGroupRoot(memberClass,
                    MultiRootGroup.container(roots, "All " + memberClass, all)));
        });
        return List.copyOf(result);
    }

    /** One outline of actual root groups for each configured member class. */
    public static List<Binding> presentationBindings(
            GeneratedProjectModel model,
            Collection<? extends Viewable> instances) {
        return outlines(materialize(model, instances));
    }

    /** One outline per member class, with authored and configured groups side by side. */
    public static List<Binding> presentationBindings(DomainModel domain) {
        Map<String, Binding> outlines = new LinkedHashMap<>();
        var scopes = domain.groupRootBindings();
        outlines(templateBindings(scopes)).forEach(binding -> outlines.put(binding.memberClass(), binding));
        for (var scope : scopes) {
            var children = scope.root().getChildren();
            if (children.stream().allMatch(ConfiguredClassGroup.class::isInstance)) continue;

            var template = outlines.get(scope.memberType());
            var root = MultiRootGroup.container(outlineRoots(children),
                    scope.memberType() + " groups",
                    template == null ? List.of() : template.root().getMembers());
            outlines.put(scope.memberType(), template == null
                    ? new Binding("", scope.memberType(), "", "", root)
                    : new Binding(template.groupClass(), template.memberClass(),
                            template.membersField(), template.outlineField(), root));
        }
        return List.copyOf(outlines.values());
    }

    public static List<TemplateGroupSnapshot> snapshotTemplates(GeneratedProjectModel model, DomainModel domain) {
        return GroupTemplates.snapshotBindings(model, domainBindings(domain));
    }

    public record MembershipTarget(ViewableGroup<?> group, String memberClass, List<Viewable> directMembers) {
        public Corrections.Target address() {
            return new Corrections.Target(group, ViewableGroupFields.MEMBERS);
        }

        /** Keep the evidence and policy while addressing the group itself. */
        public Correction address(Correction correction) {
            var target = address();
            return new Correction(target.type(), target.identifier(), target.field(), correction.value(),
                    correction.origin(), correction.valueKind(), correction.policy(), correction.source(),
                    correction.referenceType());
        }
    }

    public static MembershipTarget membershipTarget(DomainModel domain, String ownerClass, String ownerId,
                                                     String field) {
        return GroupTemplates.membershipTarget(domainBindings(domain), ownerClass, ownerId, field);
    }

    public static MembershipTarget membershipTarget(DomainModel domain, ViewableGroup<?> group) {
        if (!(group instanceof ConfiguredGroup)) return null;
        return GroupTemplates.membershipTarget(domainBindings(domain), group);
    }

    public static List<MembershipTarget> membershipTargets(DomainModel domain, String candidateClass) {
        return GroupTemplates.membershipTargets(domainBindings(domain)).stream()
                .filter(target -> domain.isSubclassOf(candidateClass, target.memberClass())).toList();
    }

    /** Save explicit member changes independently of the source field and the other members. */
    public static void editMembership(DomainModel domain, ViewableGroup<?> group, Viewable member,
                                      boolean add) throws IOException {
        var target = membershipTarget(domain, group);
        var curatable = domain.capability(Curatable.class);
        if (target == null || curatable == null) {
            throw new IllegalArgumentException("Select a configured group in a saved project.");
        }
        if (!domain.isInstanceOf(member, target.memberClass()) || !domain.instances().contains(member)) {
            throw new IllegalArgumentException("Select a loaded member of " + target.memberClass() + ".");
        }
        var address = target.address();
        var edit = new Correction(address.type(), address.identifier(), address.field(), member.getIdentifier(),
                Correction.MANUAL, Correction.REFERENCE_COLLECTION,
                add ? CorrectionPolicy.ADD_TO_COLLECTION : CorrectionPolicy.REMOVE_FROM_COLLECTION,
                null, member.identityTypeName());
        var edits = List.of(edit);
        CurationStaging.forCuration(curatable.curation()).applyBatch(edits, List.of(), List.of());
        applyMembershipCorrections(domain, edits);
    }

    public static int applyMembershipCorrections(DomainModel domain, List<Correction> corrections) {
        return GroupTemplates.applyMembershipCorrections(domain, domainBindings(domain), corrections, false);
    }

    static void replayMembershipCuration(DomainModel domain, List<Correction> corrections) {
        GroupTemplates.applyMembershipCorrections(domain, domainBindings(domain), corrections, true);
    }

    public static List<Viewable> referenceSubgroupOwners(DomainModel domain, String templateId) {
        return GroupTemplates.referenceSubgroupOwners(domainBindings(domain), templateId);
    }

    private static List<Binding> domainBindings(DomainModel domain) {
        return templateBindings(domain.groupRootBindings());
    }

    private static List<Binding> templateBindings(List<DomainGroupRoot> scopes) {
        return scopes.stream().flatMap(binding -> binding.root().getChildren().stream())
                .filter(ConfiguredClassGroup.class::isInstance).map(ConfiguredClassGroup.class::cast)
                .map(group -> new Binding(group.groupClass, group.memberClass, group.membersField,
                        group.outlineField, group)).toList();
    }

    private static List<Binding> outlines(List<Binding> configured) {
        Map<String, List<Binding>> byMember = new LinkedHashMap<>();
        for (Binding binding : configured) {
            byMember.computeIfAbsent(binding.memberClass(), ignored -> new ArrayList<>()).add(binding);
        }
        List<Binding> result = new ArrayList<>();
        byMember.forEach((memberClass, bindings) -> {
            if (bindings.size() == 1) {
                result.add(bindings.getFirst());
            } else {
                var roots = outlineRoots(bindings.stream().map(Binding::root).toList());
                result.add(new Binding("", memberClass, "", "",
                        MultiRootGroup.container(roots, memberClass + " groups", List.of())));
            }
        });
        return List.copyOf(result);
    }

    /** Keep the template names when they distinguish several sets of groups in one outline. */
    private static List<ViewableGroup<?>> outlineRoots(Collection<? extends ViewableGroup<?>> roots) {
        if (roots.stream().filter(ConfiguredClassGroup.class::isInstance).limit(2).count() > 1) {
            return List.copyOf(roots);
        }
        List<ViewableGroup<?>> visible = new ArrayList<>();
        for (var root : roots) {
            if (root instanceof ConfiguredClassGroup configured) visible.addAll(configured.getChildren());
            else visible.add(root);
        }
        return visible;
    }

    /**
     * One root per member type, keeping both what was saved and what is configured.
     * The saved TransformApp tree keeps its own children; the configured groups for the
     * same member type are added beside them. Each input supplies its own children.
     */
    public static List<DomainGroupRoot> combine(
            Collection<DomainGroupRoot> configured,
            Collection<DomainGroupRoot> saved) {
        Map<String, DomainGroupRoot> byMember = new java.util.LinkedHashMap<>();
        if (saved != null) {
            for (DomainGroupRoot binding : saved) {
                if (binding != null) byMember.putIfAbsent(binding.memberType(), binding);
            }
        }
        if (configured != null) {
            for (DomainGroupRoot binding : configured) {
                if (binding == null) continue;
                DomainGroupRoot savedRoot = byMember.get(binding.memberType());
                byMember.put(binding.memberType(), savedRoot == null ? binding
                        : new DomainGroupRoot(binding.memberType(), new WithConfiguredGroups(
                                savedRoot.root(), binding.root())));
            }
        }
        return List.copyOf(byMember.values());
    }

    static String populationCategory(SourceRecipe recipe) {
        if (recipe == null || !WikipediaDatasourceProvider.ID.equals(recipe.providerId())
                || !WikipediaCategoryPopulationOperation.ID.equals(recipe.operationId())
                || recipe.parameter(WikipediaCategoryPopulationOperation.CATEGORY).isBlank()) return "";
        return WikipediaCategoryPopulationOperation.category(recipe);
    }

    private static LinkedTextSequence groupSource(Viewable entity, String category) {
        if (category.isEmpty() || !(entity instanceof WikidataDynamicObject owner)) return null;
        String name = WikipediaCategoryPopulationOperation.displayCategory(category).replace('_', ' ');
        return owner.categoryMemberships().stream().filter(membership ->
                name.equalsIgnoreCase(WikipediaCategoryPopulationOperation
                        .displayCategory(membership.category()).replace('_', ' ')))
                .findFirst().map(membership -> LinkedTextSequence.of(
                        LinkedTextSequence.text("Included as a group from "),
                        LinkedTextSequence.link("Wikipedia category: " + name,
                                new WikipediaSource(category).url())))
                .orElse(null);
    }

    private static boolean isInstanceOf(
            GeneratedProjectModel model, Viewable value, String expected) {
        for (String direct : value.directClassNames()) {
            if (model.isSameOrSubclass(direct, expected)) return true;
        }
        return expected.equals(value.typeName());
    }

    /** Evidence fields shared by group templates and group-class declarations during migration. */
    static final class EvidenceFields {
        private static final FieldRef GROUP_SOURCE = GroupSource.FIELD;
        private static final FieldRef MEMBER_SOURCES = FieldRef.described(
                "@member-sources", "Member sources", FieldRole.NONE, FieldKind.TEXT,
                FieldKind.TEXT, "Text", false, false, null, false, false, false, false, "", false);
        private static final FieldRef MEMBERSHIP_EVIDENCE = FieldRef.described(
                "@membership-evidence", "Membership evidence", FieldRole.PROVENANCE,
                FieldKind.COLLECTION, FieldKind.REFERENCE, "List<MembershipEvidence>",
                true, true, MembershipEvidence.TYPE, false, false, true, false, "", false);
        static final Set<String> FIELD_NAMES = Set.of(GROUP_SOURCE.name(), MEMBER_SOURCES.name(),
                MEMBERSHIP_EVIDENCE.name());
        private final Viewable entity;
        private final String groupClass;
        private final GeneratedFieldModel memberField;
        private final String category;
        private volatile EvidenceSnapshot cached;

        private record EvidenceSnapshot(List<Viewable> members, List<Correction> reviewed,
                                        LinkedTextSequence source, List<MembershipEvidence> evidence,
                                        String summary) { }

        EvidenceFields(Viewable entity, String groupClass, GeneratedFieldModel memberField, String category) {
            this.entity = entity;
            this.groupClass = groupClass;
            this.memberField = memberField;
            this.category = category;
        }

        FieldSet overlay(FieldSet source, Collection<? extends Viewable> groupMembers,
                         Collection<Viewable> otherSources, List<Correction> accepted,
                         java.util.function.Function<Viewable, Decision> decisions) {
            List<Viewable> members = List.copyOf(groupMembers);
            var snapshot = cached;
            if (snapshot == null || !members.equals(snapshot.members()) || !accepted.equals(snapshot.reviewed())) {
                var records = new ArrayList<Viewable>();
                records.add(entity);
                records.addAll(otherSources);
                var all = new ArrayList<MembershipEvidence>();
                var summaries = new LinkedHashSet<String>();
                for (var record : records) {
                    var decision = decisions.apply(record);
                    var items = MembershipEvidence.of(record, groupClass, memberField, members, decision);
                    all.addAll(items);
                    String summary = MembershipEvidence.describeSources(record, groupClass, memberField, members, items, decision);
                    if (!summary.isBlank()) summaries.add(summary);
                }
                all.addAll(MembershipEvidence.reviewed(accepted, members));
                var sourceLink = records.stream().map(record -> groupSource(record, category))
                        .filter(java.util.Objects::nonNull).findFirst().orElse(null);
                snapshot = new EvidenceSnapshot(members, List.copyOf(accepted), sourceLink,
                        List.copyOf(all), String.join(" ", summaries));
                cached = snapshot;
            }
            var evidence = snapshot.evidence();
            var summary = snapshot.summary();
            var groupSource = snapshot.source();
            return new FieldSet() {
                @Override public List<FieldRef> fields() {
                    var fields = new ArrayList<>(source.fields());
                    if (groupSource != null) fields.add(GROUP_SOURCE);
                    if (!summary.isEmpty()) fields.add(MEMBER_SOURCES);
                    if (!evidence.isEmpty()) fields.add(MEMBERSHIP_EVIDENCE);
                    return List.copyOf(fields);
                }
                @Override public Object read(String name) {
                    if (GROUP_SOURCE.name().equals(name)) return groupSource;
                    if (MEMBER_SOURCES.name().equals(name)) return summary;
                    return MEMBERSHIP_EVIDENCE.name().equals(name) ? evidence : source.read(name);
                }
                @Override public boolean has(String name) {
                    if (GROUP_SOURCE.name().equals(name)) return groupSource != null;
                    if (MEMBER_SOURCES.name().equals(name)) return !summary.isEmpty();
                    if (MEMBERSHIP_EVIDENCE.name().equals(name)) return !evidence.isEmpty();
                    return source.has(name);
                }
                @Override public void write(String name, Object value) {
                    if (GROUP_SOURCE.name().equals(name) || MEMBER_SOURCES.name().equals(name)
                            || MEMBERSHIP_EVIDENCE.name().equals(name)) {
                        throw new UnsupportedOperationException("Group evidence is read-only");
                    }
                    source.write(name, value);
                }
            };
        }
    }

    /** All instances of one group class, under one node. */
    private static final class ConfiguredClassGroup
            implements ViewableGroup<Viewable>, ConfiguredGroup {
        private final String identity;
        private final String label;
        private final String groupClass;
        private final String memberClass;
        private final String membersField;
        private final String outlineField;
        private final String groupingField;
        private final List<ViewableGroup<Viewable>> groups;

        private ConfiguredClassGroup(
                String identity, String label, String groupClass, String memberClass,
                String membersField, String outlineField, String groupingField,
                List<ViewableGroup<Viewable>> groups) {
            this.identity = identity;
            this.label = label;
            this.groupClass = groupClass;
            this.memberClass = memberClass;
            this.membersField = membersField;
            this.outlineField = outlineField;
            this.groupingField = groupingField;
            this.groups = List.copyOf(groups);
        }

        @Override public String getIdentifier() { return identity; }
        @Override public String getDisplayName() { return label; }
        @Override public String getFullName() { return label; }
        @Override public String groupKey() { return identity; }
        @Override public Optional<FieldPath> groupingField() {
            return groupingField.isBlank() ? Optional.empty() : Optional.of(FieldPath.parse(groupingField));
        }
        @Override public Role getRole() { return Role.UNIVERSE; }
        @Override public Viewable getKeyRef() { return null; }
        @Override public ViewableGroup<Viewable> getParent() { return null; }
        @Override public Collection<ViewableGroup<Viewable>> getChildren() { return groups; }
        @Override public Collection<Viewable> getMembers() {
            var members = new LinkedHashSet<Viewable>();
            groups.forEach(group -> members.addAll(group.branchMembers()));
            return List.copyOf(members);
        }
    }

    /** A saved root shown with the configured groups of its member type beside its own
     *  children. Everything else, including its saved producer fields, is the saved root. */
    private static final class WithConfiguredGroups implements ViewableGroup<Viewable> {
        private final ViewableGroup<Viewable> saved;
        private final ViewableGroup<Viewable> configured;
        private final List<ViewableGroup<Viewable>> children;

        @SuppressWarnings("unchecked")
        private WithConfiguredGroups(
                ViewableGroup<?> saved, ViewableGroup<?> configured) {
            this.saved = (ViewableGroup<Viewable>) saved;
            this.configured = (ViewableGroup<Viewable>) configured;
            List<ViewableGroup<Viewable>> all = new ArrayList<>(this.saved.getChildren());
            all.addAll(this.configured.getChildren());
            this.children = List.copyOf(all);
        }

        @Override public String getIdentifier() { return saved.getIdentifier(); }
        @Override public String getDisplayName() { return saved.getDisplayName(); }
        @Override public String getReferenceLabel() { return saved.getReferenceLabel(); }
        @Override public String typeName() { return saved.typeName(); }
        @Override public String identityTypeName() { return saved.identityTypeName(); }
        @Override public String getFullName() { return saved.getFullName(); }
        @Override public String groupKey() { return saved.groupKey(); }
        @Override public Role getRole() { return saved.getRole(); }
        @Override public Viewable getKeyRef() { return saved.getKeyRef(); }
        @Override public ViewableGroup<Viewable> getParent() { return saved.getParent(); }
        @Override public Collection<ViewableGroup<Viewable>> getChildren() { return children; }
        // The saved tree owns authored children, not the current class population.
        // Regeneration may have added or removed members since that tree was saved.
        @Override public Collection<Viewable> getMembers() { return configured.getMembers(); }
        @Override public FieldSet fields() {
            return ViewableGroupFields.of(this, saved.fields());
        }
    }
}
