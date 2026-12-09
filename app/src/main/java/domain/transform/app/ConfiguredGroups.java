package domain.transform.app;

import domain.DomainModel;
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
import objectview.field.LinkedTextSequence;

import java.util.ArrayList;
import java.util.Collection;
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
    }

    private ConfiguredGroups() { }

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
        @Override public Viewable groupCardTarget() { return source.groupCardTarget(); }
        @Override public boolean initiallyExpanded() { return source.initiallyExpanded(); }
        @Override public boolean inferParentsFromMembers() { return source.inferParentsFromMembers(); }
        @Override public ScopedGroup getParent() { return parent; }
        @Override public List<Viewable> getMembers() { return members; }
        @Override public List<ScopedGroup> getChildren() { return List.copyOf(children); }
        @Override public FieldSet fields() {
            return source instanceof ConfiguredViewableGroup configured
                    ? configured.fieldsFor(this)
                    : ViewableGroupFields.of(this, source.fields());
        }
    }

    public static List<Binding> materialize(
            GeneratedProjectModel model,
            Collection<? extends Viewable> instances) {
        if (model == null || instances == null || instances.isEmpty()) return List.of();
        List<Binding> result = new ArrayList<>();
        for (GeneratedClassModel groupClass : model.classes()) {
            if (groupClass == null || groupClass.groupSpec() == null) continue;
            GroupClassSpec spec = groupClass.groupSpec();
            GeneratedFieldModel memberField = groupClass.effectiveFields(model).stream()
                    .filter(field -> field != null
                            && spec.membersField().equals(field.name()))
                    .findFirst().orElse(null);
            if (memberField == null || memberField.entityClassName().isBlank()) continue;

            SourceRecipe recipe = ClassSourceBindings.alternativePopulationSource(groupClass);
            String category = populationCategory(recipe);
            String outlineField = spec.outlineField(groupClass.className(), memberField.entityClassName());
            Map<NodeKey, ConfiguredViewableGroup> groups = new LinkedHashMap<>();
            for (Viewable instance : instances) {
                if (instance == null) continue;
                boolean formsGroup = spec.directInstancesOnly()
                        ? instance.directClassNames().contains(groupClass.className())
                        : isInstanceOf(model, instance, groupClass.className());
                boolean memberBranch = !formsGroup && spec.includeMemberBranches()
                        && isInstanceOf(model, instance, groupClass.className());
                if (!formsGroup && !memberBranch) continue;
                ConfiguredViewableGroup group =
                        new ConfiguredViewableGroup(instance, groupClass.className(), memberField, outlineField,
                                category, memberBranch);
                if (memberBranch && group.configuredMembers().isEmpty()) continue;
                groups.putIfAbsent(NodeKey.of(instance), group);
            }
            if (groups.isEmpty()) continue;
            if (!outlineField.isBlank()) {
                organizeChildGroups(groups, spec.includeChildGroupMembers());
            }
            List<ViewableGroup<Viewable>> roots = new ArrayList<>();
            Set<Viewable> allMembers = new LinkedHashSet<>();
            for (ConfiguredViewableGroup group : groups.values()) {
                if (group.getParent() == null) roots.add(group);
                allMembers.addAll(group.getMembers());
            }
            // One node per group class, named after its source category when it has one.
            String identity = groupClass.declarationId().isBlank()
                    ? groupClass.className() : groupClass.declarationId();
            var mapping = memberField.mapping();
            String groupingField = mapping.productionKind() == FieldProductionKind.INVERT
                    ? mapping.inverseField() : "";
            result.add(new Binding(groupClass.className(), memberField.entityClassName(),
                    spec.membersField(), outlineField,
                    new ConfiguredClassGroup(
                            identity, rootName(groupClass, recipe), groupClass.className(),
                            memberField.entityClassName(), spec.membersField(), outlineField, groupingField, roots,
                            List.copyOf(allMembers))));
        }
        return List.copyOf(result);
    }

    /** A configured collection links child groups. It may also be the members field. */
    private static void organizeChildGroups(Map<NodeKey, ConfiguredViewableGroup> groups,
            boolean includeChildGroupMembers) {
        for (ConfiguredViewableGroup group : groups.values()) {
            group.includeChildGroupMembers = includeChildGroupMembers;
            boolean sharedField = group.membersField.equals(group.outlineField);
            var members = sharedField ? new ArrayList<Viewable>() : group.configuredMembers();
            var children = new LinkedHashSet<ConfiguredViewableGroup>();
            for (Viewable value : group.readCollection(group.outlineField)) {
                ConfiguredViewableGroup child = groups.get(NodeKey.of(value));
                if (sharedField && (child == null || child.memberBranch)) members.add(value);
                if (child != null) children.add(child);
            }
            group.directMembers = List.copyOf(members);
            group.children.addAll(children);
        }
        // A bad datasource cycle cannot become an unbounded outline. Keep the
        // source references intact and omit only the edge that closes the cycle.
        var visited = new HashSet<ConfiguredViewableGroup>();
        var path = new HashSet<ConfiguredViewableGroup>();
        for (ConfiguredViewableGroup group : groups.values()) {
            removeCyclicChildren(group, visited, path);
            for (ConfiguredViewableGroup child : group.children) {
                if (child.parent == null) child.parent = group;
            }
        }
    }

    private static void removeCyclicChildren(ConfiguredViewableGroup group,
            Set<ConfiguredViewableGroup> visited, Set<ConfiguredViewableGroup> path) {
        if (!visited.add(group)) return;
        path.add(group);
        group.children.removeIf(path::contains);
        group.children.forEach(child -> removeCyclicChildren(child, visited, path));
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
        return rootBindings(model, instances, materialize(model, instances));
    }

    private static List<DomainGroupRoot> rootBindings(GeneratedProjectModel model,
            Collection<? extends Viewable> instances, List<Binding> configured) {
        Map<String, List<ViewableGroup<?>>> byMember = new java.util.LinkedHashMap<>();
        for (Binding binding : configured) {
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

    /**
     * Show groupings of the same member class together under its "All" outline.
     * A group class supplies its own outline when the member class has no section
     * or itself acts as a group class.
     */
    public static List<Binding> presentationBindings(
            GeneratedProjectModel model,
            Collection<? extends Viewable> instances,
            Collection<? extends Viewable> sectionInstances) {
        Set<String> sectionTypes = new HashSet<>();
        sectionInstances.forEach(instance -> sectionTypes.add(instance.typeName()));
        List<Binding> configured = materialize(model, instances);
        List<Binding> result = new ArrayList<>();
        List<Binding> memberClassGroups = new ArrayList<>();
        Set<String> groupClasses = new HashSet<>();
        configured.forEach(binding -> groupClasses.add(binding.groupClass()));
        for (Binding binding : configured) {
            if (!binding.usesDirectChildGroups() && sectionTypes.contains(binding.memberClass())
                    && !groupClasses.contains(binding.memberClass())) {
                memberClassGroups.add(binding);
            } else {
                result.add(binding);
            }
        }
        for (DomainGroupRoot root : rootBindings(model, instances, memberClassGroups)) {
            String type = root.memberType();
            result.add(new Binding(type, type, "", "", root.root()));
        }
        return List.copyOf(result);
    }

    /**
     * One root per member type, keeping both what was saved and what is configured.
     * The saved TransformApp tree keeps its own children; the configured groups for the
     * same member type are added beside them. They are never part of the saved tree
     * (Save skips {@link ConfiguredGroup}), so nothing here can appear twice, and a
     * regenerated or removed group class shows up on the next load.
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

    private static String rootName(GeneratedClassModel groupClass, SourceRecipe recipe) {
        if (recipe != null) try {
            domain.datasource.api.DatasourceOperation operation = recipe.resolve(
                    domain.datasource.Datasources.standard(),
                    domain.datasource.api.BindingScope.CLASS_POPULATION);
            domain.datasource.api.acquisition.PopulationAcquisition acquisition =
                    operation.prepare(new domain.datasource.api.SourceBinding(
                                    domain.datasource.api.SourceBindingTarget.classPopulation(
                                            groupClass.className()), recipe))
                            .configuration(
                                    domain.datasource.api.acquisition.PopulationAcquisition.class);
            if (acquisition != null) return acquisition.displayName();
        } catch (IllegalArgumentException ignored) {
            // Validation reports the malformed recipe. A loaded result must remain
            // inspectable under the ordinary class-group label while it is repaired.
        }
        return groupClass.displayClassName() + " groups";
    }

    private static String populationCategory(SourceRecipe recipe) {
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

    /** A generated entity viewed as one group; its ordinary fields stay its fields. */
    private static final class ConfiguredViewableGroup
            implements ViewableGroup<Viewable>, ConfiguredGroup {
        private static final FieldRef GROUP_SOURCE = FieldRef.described(
                "@group-source", "Group source", FieldRole.NONE, FieldKind.TEXT,
                FieldKind.TEXT, "Linked text", false, false, null, false, false,
                false, false, "", false);
        private static final FieldRef MEMBER_SOURCES = FieldRef.described(
                "@member-sources", "Member sources", FieldRole.NONE, FieldKind.TEXT,
                FieldKind.TEXT, "Text", false, false, null, false, false, false, false, "", false);
        private static final FieldRef MEMBERSHIP_EVIDENCE = FieldRef.described(
                "@membership-evidence", "Membership evidence", FieldRole.NONE,
                FieldKind.COLLECTION, FieldKind.REFERENCE, "List<MembershipEvidence>",
                true, true, null, false, false, true, false, "", false);
        private final Viewable entity;
        private final String groupClass;
        private final GeneratedFieldModel memberField;
        private final String membersField;
        private final String outlineField;
        private final LinkedTextSequence groupSource;
        private final boolean memberBranch;
        private final List<ConfiguredViewableGroup> children = new ArrayList<>();
        private ConfiguredViewableGroup parent;
        private List<Viewable> directMembers;
        private boolean includeChildGroupMembers;
        private List<Viewable> evidenceMembers;
        private List<MembershipEvidence> membershipEvidence;
        private String memberSources;

        private ConfiguredViewableGroup(Viewable entity, String groupClass,
                GeneratedFieldModel memberField, String outlineField, String category, boolean memberBranch) {
            this.entity = entity;
            this.groupClass = groupClass;
            this.memberField = memberField;
            this.membersField = memberField.name();
            this.outlineField = outlineField;
            this.groupSource = groupSource(entity, category);
            this.memberBranch = memberBranch;
        }

        @Override public String getIdentifier() { return entity.getIdentifier(); }
        @Override public String getDisplayName() { return entity.getDisplayName(); }
        @Override public String getReferenceLabel() { return entity.getReferenceLabel(); }
        @Override public String typeName() { return entity.typeName(); }
        @Override public String identityTypeName() { return memberBranch ? groupClass : entity.identityTypeName(); }
        @Override public java.util.Set<String> directClassNames() {
            return entity.directClassNames();
        }
        @Override public boolean isPart() { return entity.isPart(); }
        @Override public Role getRole() { return Role.BUCKET; }
        @Override public Viewable getKeyRef() { return entity; }
        @Override public Viewable groupCardTarget() { return memberBranch ? this : ViewableGroup.super.groupCardTarget(); }
        @Override public Collection<? extends ViewableGroup<Viewable>> getChildren() {
            return List.copyOf(children);
        }
        @Override public ViewableGroup<Viewable> getParent() { return parent; }
        @Override public String getFullName() { return getDisplayName(); }

        @Override public List<Viewable> getMembers() {
            if (directMembers == null) return configuredMembers();
            if (!includeChildGroupMembers) return directMembers;
            // The configured roll-up is recomputed from the children, never stored.
            Set<Viewable> members = new LinkedHashSet<>(directMembers);
            var seen = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<ConfiguredViewableGroup, Boolean>());
            seen.add(this);
            addChildMembers(this, members, seen);
            return List.copyOf(members);
        }

        private static void addChildMembers(ConfiguredViewableGroup group, Set<Viewable> members,
                Set<ConfiguredViewableGroup> seen) {
            for (ConfiguredViewableGroup child : group.children) {
                if (!seen.add(child)) continue;
                members.addAll(child.directMembers);
                addChildMembers(child, members, seen);
            }
        }

        @Override public boolean inferParentsFromMembers() { return directMembers == null; }

        private List<Viewable> configuredMembers() {
            return readCollection(membersField);
        }

        private List<Viewable> readCollection(String field) {
            Object value = entity.fields().read(field);
            Collection<?> values = value instanceof Map<?, ?> map
                    ? map.values() : value instanceof Collection<?> collection
                    ? collection : value == null ? List.of() : List.of(value);
            return values.stream().filter(Viewable.class::isInstance)
                    .map(Viewable.class::cast).toList();
        }

        @Override public FieldSet fields() {
            return fieldsFor(this);
        }

        private FieldSet fieldsFor(ViewableGroup<Viewable> group) {
            FieldSet source = entity.fields();
            var members = List.copyOf(group.getMembers());
            // Disclosure is keyed by object identity. Keep the evidence objects stable
            // during redraw, but calculate again if the group's membership changes.
            if (!members.equals(evidenceMembers)) {
                evidenceMembers = members;
                membershipEvidence = MembershipEvidence.of(entity, groupClass, memberField, members);
                memberSources = MembershipEvidence.describeSources(
                        entity, groupClass, memberField, members, membershipEvidence);
            }
            var evidence = membershipEvidence;
            var memberSummary = memberSources;
            FieldSet withoutConfiguredMembers = new FieldSet() {
                @Override public List<FieldRef> fields() {
                    var visible = new ArrayList<>(source.fields().stream()
                            .filter(field -> !membersField.equals(field.name()) && !outlineField.equals(field.name()))
                            .toList());
                    if (groupSource != null) visible.add(GROUP_SOURCE);
                    if (!memberSummary.isEmpty()) visible.add(MEMBER_SOURCES);
                    if (!evidence.isEmpty()) visible.add(MEMBERSHIP_EVIDENCE);
                    return List.copyOf(visible);
                }
                @Override public Object read(String name) {
                    if (GROUP_SOURCE.name().equals(name)) return groupSource;
                    if (MEMBER_SOURCES.name().equals(name)) return memberSummary;
                    return MEMBERSHIP_EVIDENCE.name().equals(name) ? evidence : source.read(name);
                }
                @Override public boolean has(String name) {
                    if (GROUP_SOURCE.name().equals(name)) return groupSource != null;
                    if (MEMBER_SOURCES.name().equals(name)) return !memberSummary.isEmpty();
                    if (MEMBERSHIP_EVIDENCE.name().equals(name)) return !evidence.isEmpty();
                    return !membersField.equals(name) && !outlineField.equals(name) && source.has(name);
                }
                @Override public void write(String name, Object value) {
                    if (GROUP_SOURCE.name().equals(name) || MEMBER_SOURCES.name().equals(name)
                            || MEMBERSHIP_EVIDENCE.name().equals(name)) {
                        throw new UnsupportedOperationException("Group evidence is read-only");
                    }
                    source.write(name, value);
                }
            };
            return ViewableGroupFields.of(group, withoutConfiguredMembers);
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
        private final List<Viewable> members;

        private ConfiguredClassGroup(
                String identity, String label, String groupClass, String memberClass,
                String membersField, String outlineField, String groupingField,
                List<ViewableGroup<Viewable>> groups, List<Viewable> members) {
            this.identity = identity;
            this.label = label;
            this.groupClass = groupClass;
            this.memberClass = memberClass;
            this.membersField = membersField;
            this.outlineField = outlineField;
            this.groupingField = groupingField;
            this.groups = List.copyOf(groups);
            this.members = List.copyOf(members);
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
        @Override public Collection<Viewable> getMembers() { return members; }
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
