package domain.transform.ui;

import objectview.viewconfig.FieldTypeSource;
import objectview.Viewable;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
import domain.transform.ConfiguredGroup;
import domain.transform.app.DynamicViewableGroup;
import domain.transform.EditableGroup;
import domain.transform.SavedGroupRoots;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import domain.DelegatingDomainModel;
import domain.Derived;
import domain.DomainModel;
import domain.DomainSchemas;
import domain.curation.Mergeable;

/**
 * A {@link DomainModel} that layers PROJECT-derived classes over a base domain.
 * Derived types join {@link #types()} and their fields join the pool, so an
 * operation can consume a class produced by an earlier PROJECT — the composable
 * transform graph. Derived instances are added to {@link #instances()} for the view.
 */
public final class WorkingDomain extends DelegatingDomainModel
        implements Mergeable {

    private final Map<String, DerivedClass> derived = new LinkedHashMap<>();
    private final Map<String, String> subclassBases = new LinkedHashMap<>();
    /** Producer retained beside an in-session subclass until Save writes the model. */
    private final Map<String, SavedSubclassProducer> subclassProducers =
            new LinkedHashMap<>();
    private final java.util.IdentityHashMap<Viewable, java.util.Set<String>>
            assignedClasses = new java.util.IdentityHashMap<>();
    // Empty fields DECLARED on a base or subclass (the "New field" op) — a schema act,
    // distinct from PROJECT-derived classes. They join the field schema so they show at
    // 0% coverage, ready to be filled (e.g. via Find Data). Enumeration is schema-driven,
    // so no synthetic shape sample is needed.
    private final Map<String, List<FieldRef>> declaredFields = new LinkedHashMap<>();
    private final Map<String, domain.transform.EditableGroup> groupRoots =
            new LinkedHashMap<>();
    // The sorted member-identifier signature the cached root was last refreshed against,
    // so editableGroupRoot() only re-derives scope + recomputes produced descendants when
    // the live instance set actually changed (identity-resolve, merge, "forget", derive) —
    // leaving a stable tree, and the user's hand-nested groups, untouched otherwise.
    private final Map<String, List<String>> groupRootSignatures = new HashMap<>();
    /** Types whose group tree is being refreshed right now. A produced group may ask for
     *  selections while it is reproduced, and selections include groups; a tree asked for
     *  again mid-refresh is read as it stands instead of being refreshed again. */
    private final java.util.Set<String> refreshingGroupRoots = new java.util.HashSet<>();

    public WorkingDomain(DomainModel base) {
        super(base);
    }

    /**
     * The base domain's selections, then every group edited here as a selection of its
     * current members — named by its place in the tree, {@code Type ▸ group ▸ subgroup}.
     * A group is a scope device over instances, and anything that takes a selection (a
     * relation-closure boundary, a join, an experiment) can now be given one. Roots are
     * not listed: "All X" is the class itself. A name the base declares keeps it.
     *
     * <p>Groups stay where they are saved (the snapshot); this only makes them
     * selectable here. Freezing one into the model is Create population selection.
     */
    @Override public List<String> selectionNames() {
        java.util.LinkedHashSet<String> names =
                new java.util.LinkedHashSet<>(base.selectionNames());
        names.addAll(groupSelections().keySet());
        return List.copyOf(names);
    }
    @Override public List<Viewable> selectionMembers(String name) {
        if (base.selectionNames().contains(name)) return base.selectionMembers(name);
        return groupSelections().getOrDefault(name, List.of());
    }

    public static final String GROUP_PATH_SEPARATOR = " ▸ ";

    private synchronized Map<String, List<Viewable>> groupSelections() {
        Map<String, List<Viewable>> out = new java.util.LinkedHashMap<>();
        // Only trees that can hold a group: one opened here, or one saved with the domain.
        // A tree already built is read as it stands — the workbench refreshes it whenever
        // its type is shown — because re-checking every type's membership on each call
        // scanned every instance and made listing selections take seconds.
        java.util.LinkedHashSet<String> rooted = new java.util.LinkedHashSet<>(groupRoots.keySet());
        for (String type : types()) {
            if (base.groupRoot(type) != null) rooted.add(type);
        }
        for (String type : rooted) {
            domain.transform.EditableGroup root = groupRootSignatures.containsKey(type)
                    ? groupRoots.get(type) : editableGroupRoot(type);
            if (root != null) addGroupSelections(type, root, out);
        }
        return out;
    }

    private static void addGroupSelections(String path,
            objectview.group.ViewableGroup<?> parent, Map<String, List<Viewable>> out) {
        for (objectview.group.ViewableGroup<?> child : parent.getChildren()) {
            String name = child instanceof domain.transform.EditableGroup editable
                    ? editable.name() : child.getDisplayName();
            String childPath = path + GROUP_PATH_SEPARATOR + name;
            out.putIfAbsent(childPath, child.getMembers().stream()
                    .filter(Viewable.class::isInstance).map(Viewable.class::cast).toList());
            addGroupSelections(childPath, child, out);
        }
    }
    @Override public boolean exposesEntityUniverse() { return base.exposesEntityUniverse(); }

    /** Declare a new empty field on a base class so it appears in the field pool and at
     *  0% coverage — independent of how it is later filled. Supported only for dynamic
     *  (snapshot-backed) samples whose shape can carry it; returns false otherwise. */
    public boolean addField(String type, FieldRef field) {
        if (type == null || field == null || derived.containsKey(type)) {
            return false;
        }
        Viewable sample = subclassBases.containsKey(type)
                ? instancesOf(type).stream().findFirst().orElse(null)
                : base.representativeSample(type);
        if (!(sample instanceof WikidataDynamicObject)) {
            return false;
        }
        domain.curation.Curatable curatable = capability(domain.curation.Curatable.class);
        domain.curation.ManualCuration curation =
                curatable == null ? null : curatable.curation();
        if (curation != null) {
            curation.putFieldDeclaration(type, field);
            try {
                curation.save();
            } catch (java.io.IOException unreadable) {
                curation.removeFieldDeclaration(type, field.name());
                return false;
            }
        }
        declaredFields.computeIfAbsent(type, t -> new ArrayList<>()).add(field);
        return true;
    }

    // What the producing model declares travels through the working layer unchanged.
    // Without this the base's answer is replaced by the interface default — the model's
    // own category recipe and kind rules would be invisible the moment a PROJECT-derived
    // class is layered over the domain.
    @Override public domain.config.WikipediaCategoryRule wikipediaCategoryRule(
            String type, String field) {
        return base.wikipediaCategoryRule(type, field);
    }

    @Override public domain.config.EntityKindRule entityKindRule(String className) {
        return base.entityKindRule(className);
    }

    /** Derived classes and their instances exist only here, so the sample has to be found
     *  here too: the base has never heard of a PROJECT-derived class and would answer null. */
    @Override public objectview.Viewable representativeSample(String type) {
        for (objectview.Viewable value : instances()) {
            if (value != null && type != null && directClasses(value).contains(type)) {
                return value;
            }
        }
        return null;
    }

    /** Apply a merge to the REAL base pool — not the throwaway combined copy that
     *  {@link #instances()} returns — so the duplicate's removal takes effect live. */
    @Override public int applyMerge(domain.curation.Merge merge) {
        Mergeable mergeable = base.capability(Mergeable.class);
        return mergeable == null
                ? domain.curation.Merges.apply(base.instances(), List.of(merge), this::baseType)
                : mergeable.applyMerge(merge);
    }

    @Override public Collection<? extends Viewable> mergeableInstances() {
        return base.instances();
    }

    public void add(DerivedClass d) {
        if (d != null && d.type() != null && !d.type().isBlank()) {
            derived.put(d.type(), d);
        }
    }

    public boolean isDerived(String type) {
        return derived.containsKey(type);
    }

    /** Defines a semantic subclass and assigns it directly to the supplied instances.
     * The base class is mandatory; group structure is only a source of members. */
    public int defineSubclass(String name, String baseType,
                              Collection<? extends Viewable> members) {
        return defineSubclass(name, baseType, members, (SavedSubclassProducer) null);
    }

    public int defineSubclass(String name, String baseType,
                              Collection<? extends Viewable> members,
                              domain.transform.OperationGroup producer) {
        SavedSubclassTransformation saved = producer == null ? null
                : new SavedSubclassTransformation(baseType, filterChain(producer, baseType));
        return defineSubclass(name, baseType, members, saved);
    }

    /**
     * Every condition that produced {@code leaf}, root first. A filter group filters its
     * parent's members, so the leaf's own condition alone describes a larger population
     * than the group the author saw; saved alone, the headless run would produce it.
     * Only a chain of filters under the class's own root group can be replayed as steps.
     */
    static List<domain.transform.FilterCondition> filterChain(
            domain.transform.OperationGroup leaf, String baseType) {
        java.util.ArrayDeque<domain.transform.FilterCondition> chain =
                new java.util.ArrayDeque<>();
        objectview.group.ViewableGroup<?> group = leaf;
        while (group instanceof domain.transform.OperationGroup filter) {
            chain.addFirst(filter.condition());
            group = filter.getParent();
        }
        if (group == null || group.getParent() != null
                || group instanceof domain.transform.ProducedGroup) {
            throw new IllegalArgumentException("Filter group “" + leaf.getDisplayName()
                    + "” lies under “" + (group == null ? "no group" : group.getDisplayName())
                    + "”, which is not a filter. Only a chain of filter groups under the "
                    + "class's own group root can be saved as an executable subclass.");
        }
        String readType = leaf.memberType() == null ? "" : leaf.memberType().trim();
        if (!readType.equals(baseType == null ? "" : baseType.trim())) {
            throw new IllegalArgumentException("Filter group “" + leaf.getDisplayName()
                    + "” filters " + readType + ", so its subclass must extend " + readType
                    + ", not " + baseType + ".");
        }
        return List.copyOf(chain);
    }

    /** A hand-picked group is reproducible only as the exact datasource identities chosen. */
    public int defineManualSubclass(String name, String baseType,
                                    Collection<? extends Viewable> members,
                                    String populationName) {
        validateSubclassDefinition(name, baseType);
        List<Viewable> matched = matchedMembers(name, baseType, members);
        java.util.LinkedHashSet<String> identities = new java.util.LinkedHashSet<>();
        int missing = 0;
        for (Viewable member : matched) {
            String qid = domain.provenance.SourceIdentities.wikidataQid(member);
            if (qid == null) missing++;
            else identities.add(qid);
        }
        if (missing > 0) {
            throw new IllegalArgumentException("Every member of a manual subclass needs a "
                    + "Wikidata QID; " + missing + " of "
                    + matched.size() + " selected members have none.");
        }
        return assignSubclass(name, baseType, matched,
                new SavedManualSubclass(baseType, populationName,
                        List.copyOf(identities)));
    }

    private int defineSubclass(String name, String baseType,
                               Collection<? extends Viewable> members,
                               SavedSubclassProducer producer) {
        validateSubclassDefinition(name, baseType);
        List<Viewable> matched = matchedMembers(name, baseType, members);
        return assignSubclass(name, baseType, matched, producer);
    }

    private void validateSubclassDefinition(String name, String baseType) {
        if (name == null || name.isBlank() || baseType == null || baseType.isBlank()) {
            throw new IllegalArgumentException("Subclass name and base class are required");
        }
        String subtype = name.trim();
        String base = baseType.trim();
        if (!types().contains(base)) {
            throw new IllegalArgumentException("Unknown base class " + base);
        }
        String existingBase = subclassBases.get(subtype);
        if (types().contains(subtype)
                && (existingBase == null || !existingBase.equals(base))) {
            throw new IllegalArgumentException("Class already exists: " + subtype);
        }
        if (subtype.equals(base) || isSubclassOf(base, subtype)) {
            throw new IllegalArgumentException("Cyclic subclass definition "
                    + subtype + " extends " + base);
        }
    }

    private synchronized int assignSubclass(String name, String baseType, List<Viewable> matched,
                               SavedSubclassProducer producer) {
        String subtype = name.trim();
        String base = baseType.trim();
        subclassBases.put(subtype, base);
        if (producer != null) {
            subclassProducers.put(subtype, producer);
        }
        for (Viewable member : matched) {
            assignedClasses.computeIfAbsent(member,
                    ignored -> new java.util.LinkedHashSet<>()).add(subtype);
            if (member instanceof WikidataDynamicObject dynamic) {
                dynamic.assignSubclass(subtype, base);
            }
        }
        groupRoots.remove(subtype);
        groupRootSignatures.remove(subtype);
        return matched.size();
    }

    private List<Viewable> matchedMembers(String name, String baseType,
                                          Collection<? extends Viewable> members) {
        if (name == null || name.isBlank() || baseType == null || baseType.isBlank()) {
            throw new IllegalArgumentException("Subclass name and base class are required");
        }
        String subtype = name.trim();
        String base = baseType.trim();
        List<Viewable> matched = new ArrayList<>();
        int requested = 0;
        if (members != null) {
            for (Viewable member : members) {
                if (member == null) continue;
                requested++;
                if (isInstanceOf(member, base)) matched.add(member);
            }
        }
        if (matched.isEmpty()) {
            throw new IllegalArgumentException(requested == 0
                    ? "Select at least one member to define " + subtype + "."
                    : "None of the " + requested
                            + " selected members are instances of " + base + ".");
        }
        return matched;
    }

    public SavedSubclassProducer subclassProducer(String type) {
        return subclassProducers.get(type);
    }

    /** Once Save has written the declarations, the working model owns their recipes. */
    public void subclassProducersSaved() { subclassProducers.clear(); }

    public sealed interface SavedSubclassProducer
            permits SavedSubclassTransformation, SavedManualSubclass {
        String inputClass();
    }

    /** {@code conditions} are root first: each filters what the one before it kept. */
    public record SavedSubclassTransformation(
            String inputClass, List<domain.transform.FilterCondition> conditions)
            implements SavedSubclassProducer {
        public SavedSubclassTransformation {
            conditions = List.copyOf(conditions == null ? List.of() : conditions);
        }
    }

    public record SavedManualSubclass(
            String inputClass, String populationName, List<String> qids)
            implements SavedSubclassProducer {
        public SavedManualSubclass {
            inputClass = inputClass == null ? "" : inputClass.trim();
            populationName = populationName == null ? "" : populationName.trim();
            qids = List.copyOf(qids == null ? List.of() : qids);
        }
    }
    /** The background render and a user action can both reach the cache first.
     *  Publish one root and refresh its membership under the same lock. */
    public synchronized domain.transform.EditableGroup editableGroupRoot(String type) {
        if (type == null) return null;
        domain.transform.EditableGroup root =
                groupRoots.computeIfAbsent(type, this::createGroupRoot);
        if (refreshingGroupRoots.contains(type)) return root;
        List<? extends Viewable> live = instances().stream()
                .filter(value -> isInstanceOf(value, type))
                .toList();
        List<String> signature = live.stream()
                .map(Viewable::getIdentifier).sorted().toList();
        if (!signature.equals(groupRootSignatures.get(type))) {
            // The scope changed: re-derive the root's members and recompute every
            // rule-produced descendant against the fresh scope, so the workbench never
            // renders/validates/resolves against a stale membership snapshot.
            refreshingGroupRoots.add(type);
            try {
                root.replaceMembers(live);
                root.reproduceDescendants(this);
            } finally {
                refreshingGroupRoots.remove(type);
            }
            groupRootSignatures.put(type, signature);
        }
        return root;
    }

    synchronized void refreshConfiguredGroups() {
        groupRoots.forEach((type, root) -> root.replaceConfiguredChildren(base.groupRoot(type)));
        groupRootSignatures.clear();
    }

    /** Restore unsaved group rules over a newly accepted instance pool. */
    void restoreGroupEdits(List<LoadedGroupRoot> edited) {
        if (edited.isEmpty()) return;
        var entities = instances().stream().filter(WikidataDynamicObject.class::isInstance)
                .map(WikidataDynamicObject.class::cast).toList();
        SavedGroupRoots.rebindMembers(edited, entities);
        for (var binding : edited) {
            var group = DynamicViewableGroup.adapt(binding.root());
            if (group == null) continue;
            var root = EditableGroup.copyOf(group, this);
            var current = createGroupRoot(binding.memberType());
            for (var child : List.copyOf(current.getChildren())) {
                if (child instanceof EditableGroup authored && !(child instanceof ConfiguredGroup)) {
                    current.removeGroup(authored);
                }
            }
            for (var child : root.getChildren()) {
                if (child instanceof EditableGroup authored) current.addGroup(authored);
            }
            groupRoots.put(binding.memberType(), current);
        }
    }

    private domain.transform.EditableGroup createGroupRoot(String type) {
        objectview.group.ViewableGroup<?> declared = base.groupRoot(type);
        // Members + produced descendants are (re)derived by editableGroupRoot's refresh;
        // this only reconstructs the declared/empty tree shape.
        return declared == null
                ? new domain.transform.EditableGroup("All " + type)
                : domain.transform.EditableGroup.copyOf(declared, this);
    }

    @Override public List<String> types() {
        List<String> t = new ArrayList<>(base.types());
        t.addAll(derived.keySet());
        for (String subtype : subclassBases.keySet()) {
            if (!t.contains(subtype)) t.add(subtype);
        }
        return t;
    }

    // Serving is decided by the underlying domain; an in-progress derived/subclass type
    // is curatable (above) but not published until it is saved as a member root.
    @Override public List<String> servedTypes() { return base.servedTypes(); }

    @Override public String baseType(String type) {
        if (subclassBases.containsKey(type)) return subclassBases.get(type);
        return derived.containsKey(type) ? null : base.baseType(type);
    }

    @Override public java.util.Set<String> directClasses(Viewable instance) {
        java.util.LinkedHashSet<String> result =
                new java.util.LinkedHashSet<>(base.directClasses(instance));
        java.util.Set<String> assigned = assignedClasses.get(instance);
        if (assigned != null) {
            for (String subtype : assigned) {
                for (String ancestor = baseType(subtype); ancestor != null;
                     ancestor = baseType(ancestor)) result.remove(ancestor);
                result.add(subtype);
            }
        }
        return java.util.Collections.unmodifiableSet(result);
    }

    @Override public FieldSchema fieldSchema(String type) {
        DerivedClass d = derived.get(type);
        if (d != null) {
            return d.fieldSchema();
        }
        String subtypeBase = subclassBases.get(type);
        if (subtypeBase != null) {
            FieldSchema inherited = fieldSchema(subtypeBase);
            List<FieldRef> own = declaredFields.get(type);
            if (own == null || own.isEmpty()) return inherited;
            Map<String, FieldRef> combined = new LinkedHashMap<>();
            if (inherited != null) {
                for (FieldRef field : inherited.fields()) combined.put(field.name(), field);
            }
            for (FieldRef field : own) {
                combined.put(field.name(), field);
            }
            List<FieldRef> immutable = List.copyOf(combined.values());
            return () -> immutable;
        }
        FieldSchema baseSchema = base.fieldSchema(type);
        List<FieldRef> extra = declaredFields.get(type);
        if (extra == null || extra.isEmpty()) {
            return baseSchema;
        }
        Map<String, FieldRef> combined = new LinkedHashMap<>();
        if (baseSchema != null) {
            for (FieldRef field : baseSchema.fields()) {
                combined.put(field.name(), field);
            }
        }
        for (FieldRef field : extra) {
            combined.put(field.name(), field);
        }
        List<FieldRef> immutable = List.copyOf(combined.values());
        return () -> immutable;
    }

    @Override public java.util.Set<String> structuralFields(String type) {
        return DomainSchemas.structuralFields(fieldSchema(type));
    }

    /**
     * Delegated, not inherited. The interface default answers from the runtime FieldRef
     * — {@code reference()} — and a collapsed reference is no longer one, so the default
     * says "not an entity field" for exactly the fields that were. Only the compiled
     * domain still knows what a field was DECLARED as. A derived class has no model
     * behind it, so it keeps the default.
     */
    @Override public boolean entityOrigin(String type, objectview.field.FieldPath path) {
        if (!derived.containsKey(type)) {
            return base.entityOrigin(baseTypeOrSelf(type), path);
        }
        // A derived class exists only here, so its fields resolve against THIS domain's
        // schema rather than the base's — the derivation DomainModel would have applied,
        // written out because a wrapper no longer implements the interface directly.
        objectview.field.FieldRef field = DomainSchemas.resolve(this, type, path);
        return field != null && field.reference();
    }

    /** A subclass is served by its base class's model declaration. */
    private String baseTypeOrSelf(String type) {
        String declared = subclassBases.get(type);
        return declared == null ? type : declared;
    }

    @Override public FieldTypeSource fieldTypes(String type) {
        return DomainSchemas.fieldTypes(this, type);
    }

    @Override public Collection<? extends Viewable> instances() {
        List<Viewable> all = new ArrayList<>(base.instances());
        for (DerivedClass d : derived.values()) {
            all.addAll(d.instances());
        }
        return all;
    }

    @Override
    public Collection<? extends Viewable> memberRoots() {
        List<Viewable> roots = new ArrayList<>(base.memberRoots());
        for (DerivedClass derivedClass : derived.values()) {
            roots.addAll(derivedClass.instances());
        }
        return roots;
    }

    @Override
    public List<? extends objectview.group.ViewableGroup<?>> groupRoots() {
        // Derived from THIS domain's bindings, which include the groups edited here.
        return groupRootBindings().stream()
                .<objectview.group.ViewableGroup<?>>map(objectview.viewconfig.DomainGroupRoot::root)
                .toList();
    }

    @Override
    public List<objectview.viewconfig.DomainGroupRoot> groupRootBindings() {
        // A configured group may name an abstract member base whose concrete
        // subclasses are the only selectable/member classes (Egyptian Gods:
        // DeityGroupMember <- EgyptianDeity).  Restricting bindings to types() then
        // dropped the only tree that still carries the modeled group-class nodes, so
        // selecting DeityGroup fell back to "All DeityGroup" instance cards.  The
        // base's declared binding is semantic configuration even when its member type
        // has no direct instances; keep it in the working domain.
        java.util.LinkedHashSet<String> memberTypes = base.groupRootBindings().stream()
                .map(objectview.viewconfig.DomainGroupRoot::memberType)
                .collect(java.util.stream.Collectors.toCollection(
                        java.util.LinkedHashSet::new));
        memberTypes.addAll(types());
        return memberTypes.stream()
                .map(type -> new objectview.viewconfig.DomainGroupRoot(
                        type, editableGroupRoot(type)))
                .toList();
    }

    @Override public Class<? extends Viewable> universe() {
        // Broad enough to keep BOTH base instances and PROJECT-derived
        // DynamicViewables (which the base universe, e.g. a snapshot's WDO, excludes).
        return Viewable.class;
    }
}
