package domain.transform.ui;

import objectview.Viewable;
import objectview.viewconfig.FieldTypeSource;
import objectview.field.FieldSchema;
import objectview.field.FieldPath;
import domain.transform.EditableGroup;
import domain.config.GeneratedClassModel;
import domain.config.TransformationClassSource;
import domain.transform.FacetGroup;
import domain.transform.FilterCondition;
import domain.transform.NearestAncestorGroup;
import domain.transform.OperationGroup;
import domain.transform.ProducedGroup;
import domain.transform.ReferenceField;
import domain.transform.RelationClosureGroup;
import domain.transform.TypeSpec;
import domain.transform.TypeSpecGroup;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import domain.DomainField;
import domain.DomainModel;
import domain.DomainSchemas;
import domain.provenance.InstanceSources;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
import domain.transform.app.ViewableToWdo;

/**
 * The transform workbench's logic, with NO Swing: it owns the {@link WorkingDomain}
 * (base + PROJECT/JOIN-derived classes), the per-type group tree, and the selected
 * member type. The {@link TransformWorkbenchPanel} is a thin Swing view over this —
 * it renders the controller's state and forwards user actions here.
 *
 * <p>Methods return outcomes or throw with a message rather than showing dialogs,
 * so the view owns all user-facing feedback and this stays headless (and testable).
 */
public final class TransformController {

    public static final String ALL_ENTITIES = "All entities";

    private WorkingDomain domain;
    private TypeSpec activeTypeSpec;
    private DomainModel activeView;   // cached TypeSpecDomainView for activeTypeSpec
    private final DomainWriter writer;
    private String selectedType;

    // Per member type, a lazily-built map from field path -> a representative
    // non-null value — so field-shape inference is ONE pass over the instances per
    // type (built on first use), not a fresh scan on every field selection.
    private final Map<String, Map<FieldPath, Object>> fieldValueCache = new HashMap<>();

    public TransformController(DomainModel base, DomainWriter writer) {
        this.domain = new WorkingDomain(base);
        this.writer = writer;
    }

    /** Replace the loaded project while keeping the controller used by mounted tools. */
    public void replaceLoadedDomain(DomainModel base) {
        replaceLoadedDomain(base, List.of());
    }

    public void replaceLoadedDomain(DomainModel base, List<LoadedGroupRoot> editedGroups) {
        domain = new WorkingDomain(base);
        domain.restoreGroupEdits(editedGroups);
        activeTypeSpec = null;
        activeView = null;
        selectedType = null;
        fieldValueCache.clear();
    }

    public void refreshConfiguredGroups() {
        domain.refreshConfiguredGroups();
    }

    /** Convert the edited trees through the same snapshot codec used by TransformApp. */
    public List<LoadedGroupRoot> editedGroupRoots(
            Collection<String> types) {
        if (types.isEmpty()) return List.of();
        var bindings = types.stream()
                .map(type -> new objectview.viewconfig.DomainGroupRoot(type, domain.editableGroupRoot(type)))
                .toList();
        return ViewableToWdo.convertDomain(List.of(), bindings, domain)
                .groupRootBindings().stream().map(binding ->
                        new LoadedGroupRoot(
                                binding.memberType(), binding.root())).toList();
    }

    // --- domain queries -------------------------------------------------------

    /** The working domain (base + derived) — for capability checks like {@link
     *  SchemaView}. No Swing here; the view does the instanceof + rendering. */
    public DomainModel domain() { return domain; }

    public List<String> types() {
        if (!domain.exposesEntityUniverse()) return domain.types();
        ArrayList<String> result = new ArrayList<>();
        result.addAll(domain.types());
        result.add(ALL_ENTITIES);
        return result;
    }
    public List<DomainField> fields(String type) {
        if (ALL_ENTITIES.equals(type)) return List.of();
        // Nested group-scoped types resolve inside the view chosen for the root type.
        DomainModel view = schemaDomain(type);
        return DomainSchemas.fields(name -> InstanceSources.backingSchema(view.fieldSchema(name)),
                type, field -> true);
    }

    /** Declare a new empty scalar/media field on {@code type} — a schema act that surfaces
     *  it in the field pool + at 0% coverage, to be filled later (e.g. via Find Data).
     *  Returns false if the domain can't carry a declared field (non-dynamic sample). */
    public boolean addField(String type, String name, objectview.field.FieldKind kind) {
        if (type == null || name == null || name.isBlank()) {
            return false;
        }
        objectview.field.FieldKind actualKind = kind == null
                ? objectview.field.FieldKind.UNKNOWN : kind;
        objectview.field.FieldRef field = objectview.field.FieldRef.described(
                name.trim(), actualKind, actualKind, actualKind.name(),
                false, false, null, false, false,
                false, false, "", false);
        return domain.addField(type, field);
    }

    public boolean addField(String type, objectview.field.FieldRef field) {
        return domain.addField(type, field);
    }
    public Set<String> structuralFields(String type) {
        return ALL_ENTITIES.equals(type) ? Set.of() : domain.structuralFields(type);
    }
    public FieldTypeSource fieldTypes(String type) {
        return ALL_ENTITIES.equals(type) ? name -> null : schemaDomain(type).fieldTypes(type);
    }
    public FieldSchema fieldSchema(String type) {
        return ALL_ENTITIES.equals(type) ? null : schemaDomain(type).fieldSchema(type);
    }

    /** Operation pickers use the stored paths, including evidence grouped elsewhere on cards. */
    public FieldSchema operationFieldSchema(String type) {
        return InstanceSources.backingSchema(fieldSchema(type));
    }

    /** Schema for a rendered object in a group-scoped view. The root instance uses the
     *  TypeSpec projection; a referenced object uses its own actual modeled class. */
    public FieldSchema renderedFieldSchema(Viewable instance, String rootType) {
        if (instance == null) return null;
        FieldSchema schema;
        if (rootType != null && domain.isInstanceOf(instance, rootType)) {
            schema = fieldSchema(mostSpecificClass(instance, rootType));
        } else {
            String actual = domain.mostSpecificClass(instance);
            schema = domain.fieldSchema(actual == null ? instance.typeName() : actual);
        }
        if (schema != null) return schema;
        // Provider-owned reference values (such as Wikidata statement evidence) are
        // outside the product's domain-class set. Their own declared FieldSet is the
        // same schema ModelBuilder reflection consumes.
        java.util.List<objectview.field.FieldRef> fields =
                objectview.field.FieldSet.of(instance).fields();
        return fields.isEmpty() ? null : () -> fields;
    }

    private DomainModel schemaDomain(String type) {
        return activeView != null && activeTypeSpec.instanceClass().equals(type)
                ? activeView : domain;
    }

    /** Select a group and report whether its effective schema differs from the active one. */
    public boolean selectGroup(objectview.group.ViewableGroup<?> group) {
        TypeSpec effective = effectiveTypeSpec(group);
        if (java.util.Objects.equals(activeTypeSpec, effective)) return false;
        if (effective != null) {
            activeTypeSpec = effective;
            // Cache one view per selected group: rebuildFieldTree and the field-config
            // paths call fields()/fieldTypes()/fieldSchema() repeatedly for the same
            // selection, and each would otherwise rebuild the projection from scratch.
            activeView = new TypeSpecDomainView(domain, activeTypeSpec);
        } else {
            activeTypeSpec = null;
            activeView = null;
        }
        return true;
    }

    /** Type constraints are inherited through ordinary and rule-produced child groups. */
    private static TypeSpec effectiveTypeSpec(
            objectview.group.ViewableGroup<?> group) {
        java.util.ArrayDeque<TypeSpec> specs = new java.util.ArrayDeque<>();
        java.util.Set<objectview.group.ViewableGroup<?>> seen =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (objectview.group.ViewableGroup<?> current = group;
             current != null && seen.add(current); current = current.getParent()) {
            if (current instanceof TypeSpecGroup typed) {
                specs.addFirst(typed.spec());
            }
        }
        TypeSpec effective = null;
        for (TypeSpec spec : specs) {
            effective = effective == null ? spec : effective.refinedBy(spec);
        }
        return effective;
    }

    public TypeSpec effectiveTypeSpec(
            EditableGroup group) {
        return effectiveTypeSpec((objectview.group.ViewableGroup<?>) group);
    }
    public String baseType(String type) { return domain.baseType(type); }
    public List<String> subtypesOf(String type) { return domain.subtypesOf(type); }
    public boolean isInstanceOf(Viewable instance, String type) {
        return domain.isInstanceOf(instance, type);
    }

    public String mostSpecificClass(Viewable instance, String withinType) {
        if (withinType == null) return null;
        String concrete = domain.mostSpecificClass(instance, withinType);
        return concrete == null ? withinType : concrete;
    }

    public Set<String> additionalFields(String subtype) {
        return domain.additionalFields(subtype);
    }

    /** The per-subclass View configurations for a list typed by {@code type}. A base
     *  class may declare few or no fields of its own (DeityGroupMember), so its members'
     *  own fields reach the view only through these. Every instance view of a class
     *  hierarchy uses this one list. */
    public List<objectview.search.SearchPanel.SubtypeConfig> subtypeConfigs(String type) {
        if (type == null || ALL_ENTITIES.equals(type)) return List.of();
        return DomainSchemas.subtypeConfigs(schemaDomain(type), type);
    }

    /** The explicit group root paired with the selected member type. */
    public objectview.group.ViewableGroup<?> groupRoot(String type) {
        if (ALL_ENTITIES.equals(type)) {
            EditableGroup root = new EditableGroup(ALL_ENTITIES);
            root.replaceMembers(domain.instances().stream().map(Viewable.class::cast).toList());
            return root;
        }
        return domain.editableGroupRoot(type);
    }

    public FacetGroup addFacetGroup(
            String type, EditableGroup parent,
            String name, DomainField field) {
        return addFacetGroup(type, parent, name, field,
                FacetGroup.Bucketing.VALUE);
    }

    public FacetGroup addFacetGroup(
            String type, EditableGroup parent,
            String name, DomainField field,
            FacetGroup.Bucketing bucketing) {
        if (parent == null || field == null) return null;
        FacetGroup group = new FacetGroup(
                name, type, field.field(), bucketing);
        group.reproduce(parent.getMembers());
        return addGroup(parent, group);
    }

    public NearestAncestorGroup addNearestAncestorGroup(
            String type, EditableGroup parent,
            String name, DomainField field,
            Collection<? extends Viewable> anchors) {
        if (parent == null || field == null || !field.reference()
                || anchors == null || anchors.isEmpty()) return null;
        NearestAncestorGroup group =
                new NearestAncestorGroup(
                        name, type, field.field(), anchors);
        group.reproduce(parent.getMembers());
        return addGroup(parent, group);
    }

    /** One schema-valid way to traverse a statement/relation class between the
     * selected member type and entities represented by a named selection. */
    public record RelationClosureOption(String bridgeType, String memberField,
            String entityField, String admissionSelection) {
        @Override public String toString() {
            return bridgeType + "." + memberField + " ↔ " + bridgeType + "."
                    + entityField + " · continue through " + admissionSelection;
        }
    }

    public List<RelationClosureOption> relationClosureOptions(String memberType) {
        if (memberType == null) return List.of();
        // Which bridge fields hold the member type does not depend on the boundary, and
        // answering it scans the bridge's rows — so it is asked once per bridge, not once
        // per selection (which made listing take seconds on History).
        Map<String, List<objectview.field.FieldRef>> referencesByBridge = new LinkedHashMap<>();
        Map<String, List<objectview.field.FieldRef>> membersByBridge = new LinkedHashMap<>();
        for (String bridge : domain.types()) {
            objectview.field.FieldSchema schema = domain.fieldSchema(bridge);
            if (schema == null) continue;
            List<objectview.field.FieldRef> references = schema.fields().stream()
                    .filter(objectview.field.FieldRef::reference).toList();
            // Asked as the group asks it: does this field hold instances of the member
            // type? A role-typed field (OfficeHolding.source is declared PositionHolder)
            // holds Persons although neither class is a subclass of the other, so a
            // schema subclass test hid the relation it carries.
            Map<String, List<Viewable>> held = heldValueRepresentatives(bridge, references);
            List<objectview.field.FieldRef> members = references.stream()
                    .filter(field -> held.getOrDefault(field.name(), List.of()).stream()
                            .anyMatch(value -> domain.isInstanceOf(value, memberType)))
                    .toList();
            if (members.isEmpty()) continue;
            referencesByBridge.put(bridge, references);
            membersByBridge.put(bridge, members);
        }
        List<RelationClosureOption> result = new ArrayList<>();
        for (String selection : domain.selectionNames()) {
            List<Viewable> admitted = classRepresentatives(domain.selectionMembers(selection));
            if (admitted.isEmpty()) continue;
            membersByBridge.forEach((bridge, members) -> {
                for (objectview.field.FieldRef member : members) {
                    for (objectview.field.FieldRef entity : referencesByBridge.get(bridge)) {
                        if (entity == member || !acceptsAny(entity.targetType(), admitted)) {
                            continue;
                        }
                        result.add(new RelationClosureOption(bridge, member.name(),
                                entity.name(), selection));
                    }
                }
            });
        }
        return List.copyOf(result);
    }

    public List<Viewable> relationClosureSeeds(RelationClosureOption option) {
        if (option == null) return List.of();
        objectview.field.FieldPath path = objectview.field.FieldPath.parse(option.entityField());
        Map<String, Viewable> values = new LinkedHashMap<>();
        for (Viewable row : domain.instancesOf(option.bridgeType())) {
            for (Viewable value : ReferenceField.values(row, path)) {
                String id = value == null ? null : value.getIdentifier();
                if (id != null && !id.isBlank()) {
                    String type = value.identityTypeName();
                    values.putIfAbsent((type == null ? "" : type) + "\u001f" + id, value);
                }
            }
        }
        return List.copyOf(values.values());
    }

    public RelationClosureGroup addRelationClosureGroup(
            String type, EditableGroup parent, String name,
            RelationClosureOption option, Collection<? extends Viewable> seeds) {
        if (parent == null || option == null || seeds == null || seeds.isEmpty()) return null;
        RelationClosureGroup group = new RelationClosureGroup(
                name, type, option.bridgeType(), option.memberField(), option.entityField(),
                option.admissionSelection(), seeds);
        group.reproduce(parent.getMembers(), domain);
        return addGroup(parent, group);
    }

    private boolean acceptsAny(String targetType, Collection<? extends Viewable> values) {
        return targetType != null && values.stream()
                .anyMatch(value -> domain.isInstanceOf(value, targetType));
    }

    /** One member per distinct set of classes: whether a value is an instance of a type
     *  depends on its classes only, so asking every one of 21k members asked the same
     *  question 21k times. */
    private static List<Viewable> classRepresentatives(Collection<? extends Viewable> values) {
        Map<Object, Viewable> byClasses = new LinkedHashMap<>();
        for (Viewable value : values) {
            if (value == null) continue;
            byClasses.putIfAbsent(List.of(String.valueOf(value.identityTypeName()),
                    value.directClassNames()), value);
        }
        return List.copyOf(byClasses.values());
    }

    /** For each reference field, one value per distinct class set it holds — read in a
     *  single pass over the bridge's rows. */
    private Map<String, List<Viewable>> heldValueRepresentatives(
            String bridge, List<objectview.field.FieldRef> references) {
        Map<String, objectview.field.FieldPath> paths = new LinkedHashMap<>();
        for (objectview.field.FieldRef field : references) {
            paths.put(field.name(), objectview.field.FieldPath.parse(field.name()));
        }
        Map<String, List<Viewable>> values = new LinkedHashMap<>();
        for (Viewable row : domain.instancesOf(bridge)) {
            paths.forEach((name, path) -> values.computeIfAbsent(name,
                    ignored -> new ArrayList<>())
                    .addAll(ReferenceField.values(row, path)));
        }
        Map<String, List<Viewable>> representatives = new LinkedHashMap<>();
        values.forEach((name, held) -> representatives.put(name, classRepresentatives(held)));
        return representatives;
    }

    /** Whether the selected path ends in a reference back to the class that owns
     * that path. The choice is schema-driven; a currently empty field remains valid. */
    public boolean isRecursiveReference(DomainField field) {
        if (field == null || !field.reference()) return false;
        String currentType = field.type();
        objectview.field.FieldRef leaf = null;
        for (String segment : field.fieldPath().segments()) {
            FieldSchema schema = domain.fieldSchema(currentType);
            leaf = schema == null ? null : schema.field(segment);
            if (leaf == null) return false;
            currentType = leaf.targetType();
        }
        return leaf != null && leaf.reference()
                && currentType != null
                && (field.type().equals(currentType)
                    || domain.isSubclassOf(currentType, field.type())
                    || domain.isSubclassOf(field.type(), currentType));
    }

    /**
     * One stable ancestor with the two sizes that decide whether it is worth choosing:
     * how many nodes name it directly through the selected field, and how many it
     * reaches through any number of steps.
     *
     * <p>Both are needed because neither answers the question alone. In the Wikidata
     * position hierarchy "mayor" has 668 direct children and 48 175 below it, while
     * "mayor of a place in France" has 39 158 of each — so ranking on the direct count
     * puts the flat leaf bucket first and buries the layer anyone would actually group
     * by. Discovery evidence; neither number is persisted group configuration.
     */
    public record AncestorCandidate(
            Viewable value, int directChildren, int descendants) { }

    /** Stable, named entities reachable through the selected reference field, ranked
     * by how much each one would classify. These are chooser candidates only;
     * inspecting them performs no fetch or mutation. */
    public List<AncestorCandidate> ancestorCandidates(
            EditableGroup parent, DomainField field) {
        if (parent == null || field == null || !field.reference()) return List.of();
        java.util.ArrayDeque<Viewable> pending = new java.util.ArrayDeque<>();
        parent.getMembers().stream().filter(java.util.Objects::nonNull)
                .forEach(pending::addLast);
        Map<String, Viewable> stable = new LinkedHashMap<>();
        Map<String, Integer> directChildren = new LinkedHashMap<>();
        Map<String, Set<String>> childKeys = new LinkedHashMap<>();
        Set<Viewable> anonymous = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        while (!pending.isEmpty()) {
            Viewable value = pending.removeFirst();
            String key = stableIdentity(value);
            if (key == null ? !anonymous.add(value) : stable.putIfAbsent(key, value) != null) {
                continue;
            }
            List<Viewable> parents = new java.util.ArrayList<>();
            addViewables(objectview.field.FieldAccess.getPathValues(
                    value, field.fieldPath()), parents);
            Set<String> countedParents = new java.util.HashSet<>();
            for (Viewable ancestor : parents) {
                String ancestorKey = stableIdentity(ancestor);
                if (ancestorKey != null && countedParents.add(ancestorKey)) {
                    directChildren.merge(ancestorKey, 1, Integer::sum);
                    if (key != null) {
                        childKeys.computeIfAbsent(ancestorKey,
                                ignored -> new java.util.LinkedHashSet<>()).add(key);
                    }
                }
                pending.addLast(ancestor);
            }
        }
        Map<String, Integer> descendants = descendantCounts(childKeys);
        return stable.entrySet().stream()
                .map(entry -> new AncestorCandidate(entry.getValue(),
                        directChildren.getOrDefault(entry.getKey(), 0),
                        descendants.getOrDefault(entry.getKey(), 0)))
                .sorted(java.util.Comparator
                        .comparingInt(AncestorCandidate::descendants).reversed()
                        .thenComparing(java.util.Comparator
                                .comparingInt(AncestorCandidate::directChildren).reversed())
                        .thenComparing(candidate -> candidate.value().getReferenceLabel(),
                                java.util.Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(candidate -> candidate.value().getIdentifier()))
                .toList();
    }

    /**
     * How many distinct nodes each ancestor reaches downward, counted once however
     * many paths lead to them.
     *
     * <p>One search per ancestor, which is enough: the whole position hierarchy is
     * 4 518 ancestors over 76 924 nodes and the searches together visit 2.3 million
     * nodes. Repeated visits are cut by the seen set, which is also what makes a
     * P279 cycle terminate.
     */
    private static Map<String, Integer> descendantCounts(
            Map<String, Set<String>> childKeys) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String ancestor : childKeys.keySet()) {
            Set<String> seen = new java.util.HashSet<>();
            seen.add(ancestor);
            java.util.ArrayDeque<String> pending =
                    new java.util.ArrayDeque<>(childKeys.get(ancestor));
            while (!pending.isEmpty()) {
                String node = pending.removeFirst();
                if (!seen.add(node)) continue;
                Set<String> below = childKeys.get(node);
                if (below != null) pending.addAll(below);
            }
            counts.put(ancestor, seen.size() - 1);
        }
        return counts;
    }

    private static String stableIdentity(Viewable value) {
        if (value == null) return null;
        String id = value.getIdentifier();
        return id == null || id.isBlank() ? null
                : (value.identityTypeName() == null ? "" : value.identityTypeName())
                + "\u001f" + id;
    }

    private static void addViewables(Object value, Collection<Viewable> out) {
        if (value instanceof Viewable viewable) {
            out.add(viewable);
        } else if (value instanceof Collection<?> values) {
            values.stream().filter(Viewable.class::isInstance)
                    .map(Viewable.class::cast).forEach(out::add);
        } else if (value != null && value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) {
                Object element = java.lang.reflect.Array.get(value, i);
                if (element instanceof Viewable viewable) out.add(viewable);
            }
        }
    }

    public OperationGroup addFilterGroup(
            String type, EditableGroup parent,
            String name, FilterCondition condition) {
        if (parent == null || condition == null) return null;
        OperationGroup group = new OperationGroup(
                name, type, condition);
        group.reproduce(parent.getMembers());
        return addGroup(parent, group);
    }

    public TypeSpecGroup addTypeSpecGroup(
            EditableGroup parent, String name,
            TypeSpec spec) {
        if (parent == null || spec == null || !spec.isConfigured()) return null;
        validateSpecClasses(spec);
        TypeSpec inherited = effectiveTypeSpec(parent);
        TypeSpec effective = inherited == null ? spec : inherited.refinedBy(spec);
        validateSpecPaths(effective);
        TypeSpecGroup group = new TypeSpecGroup(
                name, spec, domain);
        // A group admitting nothing is NOT rejected: the rule can be right before the data
        // it matches is loaded or stamped, and the group refills itself whenever the scope
        // is re-derived. Whether an empty result means "typo" or "not yet" is the author's
        // call, so the workbench confirms it against the preview count instead.
        group.reproduce(parent.getMembers());
        return addGroup(parent, group);
    }

    /** Reject a spec whose paths cannot be typed against the schema, using the SAME walk
     *  {@code TypeSpecDomainView} projects with ({@link TypeSpecPaths}). Admission
     *  navigates values at runtime while the projection resolves classes statically, so
     *  sharing the walk is what keeps them in agreement — and turns a typo into a clear
     *  message rather than a mystifying empty group. */
    private void validateSpecPaths(TypeSpec spec) {
        new TypeSpecPaths(domain, spec).validate();
    }

    /** Every class an instance can be admitted BY. The modeled types plus the classes
     *  instances are actually stamped with: a stamped, fieldless class (a Person the
     *  domain has not given fields yet) is a valid restriction even though the field
     *  graph has no shape to enumerate for it. The class picker MUST offer this set and
     *  not the narrower {@link #types()}, or the UI refuses rules the rule engine accepts
     *  — the fieldless-Person case is exactly the one type-spec groups exist for. */
    public List<String> admissionClasses() {
        java.util.LinkedHashSet<String> known =
                new java.util.LinkedHashSet<>(domain.types());
        domain.instances().stream().filter(java.util.Objects::nonNull)
                .flatMap(value -> domain.directClasses(value).stream()).forEach(known::add);
        return List.copyOf(known);
    }

    private void validateSpecClasses(TypeSpec spec) {
        java.util.Set<String> known = java.util.Set.copyOf(admissionClasses());
        java.util.LinkedHashSet<String> unknown = new java.util.LinkedHashSet<>();
        if (!known.contains(spec.instanceClass())) unknown.add(spec.instanceClass());
        spec.fieldClasses().values().stream().flatMap(java.util.Set::stream)
                .filter(type -> !known.contains(type)).forEach(unknown::add);
        if (!unknown.isEmpty()) throw new IllegalArgumentException(
                "Unknown modeled class(es): " + String.join(", ", unknown));
    }

    public EditableGroup addManualGroup(
            EditableGroup parent, String name) {
        return addManualGroup(parent, name, List.of());
    }

    public EditableGroup addManualGroup(EditableGroup parent, String name, List<? extends Viewable> members) {
        if (parent == null) return null;
        var group = new EditableGroup(name);
        group.replaceMembers(members);
        return addGroup(parent, group);
    }

    private <G extends EditableGroup> G addGroup(EditableGroup parent, G group) {
        parent.addGroup(group);
        var project = domain.capability(ProjectBacking.class);
        if (project != null) project.recordModelChange("Added " + groupSubject(parent, group));
        return group;
    }

    private static String groupSubject(EditableGroup parent, EditableGroup group) {
        String kind = group instanceof OperationGroup ? "filter group" : "group";
        return kind + " “" + group.name() + "” under “" + parent.getFullName() + "”";
    }

    private static boolean forgetAddedGroups(
            ProjectBacking project, EditableGroup parent, EditableGroup group) {
        boolean addedInSession = project.forgetModelChange("Added " + groupSubject(parent, group));
        for (var child : group.getChildren()) {
            if (child instanceof EditableGroup editable && editable.getParent() == group) {
                forgetAddedGroups(project, group, editable);
            }
        }
        return addedInSession;
    }

    /** Define a subclass from a group's members; returns how many were assigned (members
     *  not of {@code baseType} are skipped). Rejects an empty group. */
    public int createSubclassFromGroup(
            String name, String baseType,
            objectview.group.ViewableGroup<?> source) {
        if (source == null) throw new IllegalArgumentException("Select a source group");
        if (source.getMembers().isEmpty()) {
            throw new IllegalArgumentException("The selected group “"
                    + source.getDisplayName() + "” has no members.");
        }
        if (source instanceof OperationGroup operation) {
            return domain.defineSubclass(name, baseType, source.getMembers(), operation);
        }
        if (source instanceof TypeSpecGroup) {
            throw new IllegalArgumentException("This type-spec group cannot yet be saved as "
                    + "an executable subclass. Type-spec transformation steps are not "
                    + "implemented.");
        }
        if (source instanceof ProducedGroup produced) {
            throw new IllegalArgumentException("This " + produced.ruleDescription()
                    + " group cannot yet be saved as an executable subclass.");
        }
        return domain.defineManualSubclass(name, baseType, source.getMembers(),
                name.trim() + "Population");
    }

    /** Declare the same filter-produced class as TransformApp's Save, without stamping
     *  the preview matches or writing any files. A build materializes the declaration. */
    public GeneratedClassModel declareTransformedClass(String className, OperationGroup source) {
        ProjectBacking backing = domain.capability(ProjectBacking.class);
        if (backing == null || backing.projectModel() == null) {
            throw new IllegalArgumentException("Open a model-backed project first.");
        }
        String name = className == null ? "" : className.trim();
        if (!javax.lang.model.SourceVersion.isIdentifier(name)
                || javax.lang.model.SourceVersion.isKeyword(name)) {
            throw new IllegalArgumentException("Enter a Java class name, for example SelectedPosition.");
        }
        var model = backing.projectModel();
        if (model.findClass(name) != null || types().contains(name)) {
            throw new IllegalArgumentException("Class already exists: " + name);
        }
        if (source == null || source.getMembers().isEmpty()) {
            throw new IllegalArgumentException("Select a filter group with matching instances.");
        }
        String base = source.memberType();
        var conditions = WorkingDomain.filterChain(source, base);
        GeneratedClassModel input = model.findClass(base);
        if (input == null) throw new IllegalArgumentException("No declared input class: " + base);
        GeneratedClassModel output = new GeneratedClassModel(name);
        output.baseClassName(input.className());
        output.baseClassId(input.declarationId());
        TransformationClassSource.applyFilters(model, output, base, conditions);
        model.addClass(output);
        backing.recordModelChange("Create transformed class " + name);
        return output;
    }

    public boolean removeGroup(
            String type, EditableGroup group) {
        EditableGroup root = domain.editableGroupRoot(type);
        if (group == null || group == root
                || !(group.getParent() instanceof EditableGroup parent)) {
            return false;
        }
        // Read descendant paths while the branch is still attached.
        var project = domain.capability(ProjectBacking.class);
        if (project != null && !forgetAddedGroups(project, parent, group)) {
            project.recordModelChange("Removed " + groupSubject(parent, group));
        }
        parent.removeGroup(group);
        return true;
    }

    /** How many loaded instances are of {@code type} — shown next to the member-type
     *  selector so the domain's size is visible. */
    public int instanceCount(String type) {
        if (type == null) {
            return 0;
        }
        return ALL_ENTITIES.equals(type) ? domain.instances().size()
                : domain.instancesOf(type).size();
    }

    /** The sample a field-config table enumerates from — null for a schema-backed type so
     *  its structure comes straight from the schema (see {@link DomainModel#configSample}),
     *  which cannot drift and needs no synthetic shape. */
    public Viewable configSample(String type) {
        if (ALL_ENTITIES.equals(type)) return null;
        return domain.configSample(type);
    }

    /** A representative non-null value of {@code path} for {@code type} — used to
     *  infer a field's shape when the first instance's value happens to be null (a
     *  common case, e.g. Star.apparentMagnitude). Reads the per-type value map,
     *  built once (see {@link #fieldValues}). */
    public Object sampleFieldValue(String type, FieldPath path) {
        if (type == null || path == null) {
            return null;
        }
        return fieldValues(type).get(path);
    }

    /** Candidate filter values for {@code path}: the full constant set if the field is
     *  a (live) enum, {@code true/false} for a boolean, else its distinct observed
     *  values when low-cardinality. Empty for a high-cardinality or non-scalar field
     *  (numbers, dates, references) so the filter falls back to free-text entry. Lets
     *  the value input offer a picker for enum/categorical fields — e.g. a domain enum
     *  like NobelPrize.Domain or a low-cardinality vocabulary — instead of a blank box. */
    public List<String> candidateValues(String type, FieldPath path) {
        return candidateValueSelection(type, path).values();
    }

    public DomainModel.ValueSelection candidateValueSelection(String type, FieldPath path) {
        if (type == null || path == null) {
            return new DomainModel.ValueSelection(List.of(), false);
        }
        DomainModel.ValueSelection declared = domain.valueSelection(type, path);
        if (declared != null) {
            return declared;
        }
        Object sample = sampleFieldValue(type, path);
        if (sample instanceof Enum<?> e) {
            List<String> out = new ArrayList<>();
            for (Object c : e.getClass().getEnumConstants()) {
                String s = c.toString();
                if (!s.isBlank()) {
                    out.add(s);
                }
            }
            return new DomainModel.ValueSelection(out, true);
        }
        if (sample instanceof Boolean) {
            return new DomainModel.ValueSelection(List.of("true", "false"), true);
        }
        if (!(sample instanceof CharSequence)) {
            return new DomainModel.ValueSelection(List.of(), false);
        }
        final int cap = 25;
        java.util.TreeSet<String> distinct = new java.util.TreeSet<>();
        for (Viewable q : domain.instances()) {
            if (q == null || !domain.isInstanceOf(q, type)) {
                continue;
            }
            Object v = objectview.field.FieldAccess.getPath(q, path);
            if (v == null) {
                continue;
            }
            if (!(v instanceof CharSequence)) {
                return new DomainModel.ValueSelection(List.of(), false);
            }
            String s = v.toString();
            if (!s.isBlank()) {
                distinct.add(s);
            }
            if (distinct.size() > cap) {
                return new DomainModel.ValueSelection(List.of(), false);
            }
        }
        return new DomainModel.ValueSelection(new ArrayList<>(distinct), false);
    }

    /** The per-type {@code path -> representative non-null value} map, built in ONE
     *  pass over the instances (stopping once every field is resolved) and cached. */
    private Map<FieldPath, Object> fieldValues(String type) {
        return fieldValueCache.computeIfAbsent(type, t -> {
            List<FieldPath> paths = new ArrayList<>();
            for (DomainField f : fields(t)) {
                paths.add(f.fieldPath());
            }
            Map<FieldPath, Object> values = new HashMap<>();
            int scanned = 0;
            for (Viewable q : domain.instances()) {
                if (q == null || !domain.isInstanceOf(q, t)) {
                    continue;
                }
                boolean complete = true;
                for (FieldPath p : paths) {
                    if (values.containsKey(p)) {
                        continue;
                    }
                    Object v = objectview.field.FieldAccess.getPath(q, p);
                    if (v != null) {
                        values.put(p, v);
                    } else {
                        complete = false;
                    }
                }
                if (complete || ++scanned >= 5000) {
                    break;
                }
            }
            return values;
        });
    }

    /** A DomainField for a dotted path — shape from the domain (else scalar). */
    public DomainField field(String type, FieldPath path) {
        for (DomainField df : fields(type)) {
            if (df.fieldPath().equals(path)) {
                return df;
            }
        }
        return new DomainField(type, path, false, false);
    }

    /** Resolve the checked dotted paths to typed DomainFields of {@code type}. */
    public List<DomainField> resolveFields(String type, List<FieldPath> paths) {
        List<DomainField> out = new ArrayList<>();
        for (FieldPath p : paths) {
            out.add(field(type, p));
        }
        return out;
    }

    // --- selection state ------------------------------------------------------

    public String selectedType() { return selectedType; }

    /** Select a member type. Each type's group tree is remembered independently
     *  (see {@link #groupRoot}), so switching classes and back is non-destructive. */
    public void selectType(String type) {
        this.selectedType = type;
    }

    /** Parse a filter literal: true/false, int, double, else the trimmed string. */
    public static Object parseValue(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String s = text.trim();
        if (s.equalsIgnoreCase("true")) return Boolean.TRUE;
        if (s.equalsIgnoreCase("false")) return Boolean.FALSE;
        try { return Integer.valueOf(s); } catch (NumberFormatException ignored) { }
        try { return Double.valueOf(s); } catch (NumberFormatException ignored) { }
        return s;
    }

    // --- save -----------------------------------------------------------------

    public boolean canSave() { return writer != null; }

    public String describeSaveAsDomain(String name) {
        return writer == null ? "" : writer.describeSave(name, domain.instances(), domain);
    }

    /** Persist the WHOLE domain — every type's instances, the full reachable closure —
     *  as a first-class domain, regardless of the selected type or pipeline, so picking
     *  a nested type can't silently drop the roots. (Saving a derived/transformed subset
     *  will be a separate action.) Returns the writer's status; throws on failure. */
    public String saveAsDomain(String name) throws Exception {
        return writer.save(name, domain.instances(), domain);
    }
}
