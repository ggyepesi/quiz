package domain.transform;

import objectview.Viewable;
import objectview.group.ViewableGroup;
import objectview.group.ViewableGroupAdapter;
import objectview.group.ViewableGroupFields;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import domain.DomainModel;
import domain.DomainField;

/** Mutable working-tree node shared by manual and rule-produced groups. */
public class EditableGroup extends ViewableGroupAdapter {

    /** The LOGICAL class of every group carrier, whatever Java class implements it. */
    public static final String GROUP_TYPE = "ViewableGroup";

    private final String name;
    private String sourceLink;

    public EditableGroup(String name) {
        super(name, name);
        this.name = name;
    }

    public String name() { return name; }

    /** A group's identity class is {@link #GROUP_TYPE}, never the Java subclass. HOW a
     *  group is produced (manual, facet, filter, type-spec) is DATA — the {@code producer}
     *  rule field {@link #copyOf} reads back — not a different kind of object. Persisting
     *  the subclass name would move a group's ⟨typeKey, id⟩ the moment it is edited, so
     *  one group loaded as ViewableGroup and re-saved from its EditableGroup copy would
     *  become two objects. */
    @Override public String typeName() { return GROUP_TYPE; }

    /** File children under the undecorated name, so a produced group's rule-decorated
     *  display name ({@link FacetGroup#getDisplayName()}) never becomes the sibling key. */
    @Override public String groupKey() { return name; }

    @Override public String getIdentifier() {
        if (getParent() == null) return name;
        String parentId = getParent().getIdentifier();
        return parentId == null || parentId.isBlank() ? name : parentId + "." + name;
    }

    public void setSourceLink(String label, String url) {
        sourceLink = label + "|" + url;
    }

    @Override public Set<String> membershipEvidenceFields() {
        return sourceLink == null ? Set.of() : Set.of(GroupSource.FIELD.name());
    }

    public void setRole(Role value) { role(value); }
    public void setKeyRef(Viewable value) { keyRef(value); }

    public void addGroup(EditableGroup child) {
        if (child == null) return;
        child.parent(this);
        putChild(child);
    }

    public void removeGroup(EditableGroup child) {
        if (child == null) return;
        removeChild(child.groupKey());
        child.parent(null);
    }

    /** Refresh model-owned children while keeping the tree's authored children. */
    public void replaceConfiguredChildren(ViewableGroup<?> source) {
        getChildren().stream().filter(ConfiguredGroup.class::isInstance)
                .map(ViewableGroup::groupKey).toList().forEach(this::removeChild);
        if (source != null) {
            source.getChildren().stream().filter(ConfiguredGroup.class::isInstance)
                    .map(EditableGroup::cast).forEach(this::putChild);
        }
    }

    public void replaceMembers(Collection<? extends Viewable> values) {
        clearMembers();
        if (values != null) values.forEach(this::putMember);
    }

    /** Recompute rule-produced descendants against their immediate parent's members. */
    public void reproduceDescendants() {
        reproduceDescendants(null);
    }

    public void reproduceDescendants(DomainModel domain) {
        reproduceDescendants(domain,
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }

    // Tree-only in practice, but guarded so a back-edge (e.g. reconstructed from a bad
    // snapshot) can't recurse forever.
    private void reproduceDescendants(DomainModel domain,
            java.util.Set<ViewableGroup<Viewable>> visited) {
        if (!visited.add(this)) return;
        for (ViewableGroup<Viewable> child : getChildren()) {
            if (child instanceof ProducedGroup produced) {
                produced.reproduce(getMembers(), domain);
            }
            if (child instanceof EditableGroup editable) {
                editable.reproduceDescendants(domain, visited);
            }
        }
    }

    public static EditableGroup copyOf(ViewableGroup<?> source) {
        return copyOf(source, null);
    }

    public static EditableGroup copyOf(
            ViewableGroup<?> source, DomainModel domain) {
        return copyOf(source, domain, new java.util.IdentityHashMap<>());
    }

    // A revisited source returns its in-progress copy, so a cyclic/DAG persisted graph
    // reconstructs without infinite recursion (and shared nodes copy once).
    private static EditableGroup copyOf(
            ViewableGroup<?> source, DomainModel domain,
            Map<ViewableGroup<?>, EditableGroup> seen) {
        EditableGroup existing = seen.get(source);
        if (existing != null) return existing;
        objectview.field.FieldSet fields = source.fields();
        String producer = text(fields.read("producer"));
        String storedName = text(fields.read("groupName"));
        String name = storedName.isBlank() ? source.getDisplayName() : storedName;
        EditableGroup copy;
        if ("facet".equals(producer)) {
            String bucketing = text(fields.read("facetBucketing"));
            copy = new FacetGroup(name, text(fields.read(SavedGroupRoots.MEMBER_TYPE)),
                    text(fields.read("facetField")),
                    bucketing.isBlank() ? FacetGroup.Bucketing.VALUE
                            : FacetGroup.Bucketing.valueOf(bucketing));
        } else if ("nearestAncestor".equals(producer)) {
            copy = new NearestAncestorGroup(name,
                    text(fields.read(SavedGroupRoots.MEMBER_TYPE)),
                    text(fields.read("ancestorField")),
                    viewables(fields.read("ancestorAnchors")));
        } else if ("relationClosure".equals(producer)) {
            copy = new RelationClosureGroup(name,
                    text(fields.read(SavedGroupRoots.MEMBER_TYPE)),
                    text(fields.read(SavedGroupRoots.BRIDGE_TYPE)),
                    text(fields.read("memberField")),
                    text(fields.read("entityField")),
                    text(fields.read("admissionSelection")),
                    viewables(fields.read("closureSeeds")));
        } else if ("filter".equals(producer)) {
            String memberType = text(fields.read(SavedGroupRoots.MEMBER_TYPE));
            String path = text(fields.read("filterField"));
            FilterOperator operator = FilterOperator.valueOf(
                            text(fields.read("filterOperator")));
            DomainField domainField =
                    new DomainField(memberType, path, false, false);
            copy = new OperationGroup(name, memberType,
                    new FilterCondition(
                            domainField, operator,
                            fields.read("filterValue"), fields.read("filterValue2")));
        } else if ("typeSpec".equals(producer)) {
            // A type-spec rule cannot be rebuilt without a domain to match against.
            // Degrading it to a plain member list would silently drop the rule and
            // stop the group tracking its parent — fail loud instead of guessing.
            if (domain == null) {
                throw new IllegalStateException(
                        "Reconstructing a TypeSpecGroup requires a domain; "
                                + "call copyOf(source, domain).");
            }
            String instanceClass = text(fields.read(SavedGroupRoots.TYPE_SPEC_CLASS));
            if (instanceClass.isBlank()) instanceClass = text(fields.read(SavedGroupRoots.MEMBER_TYPE));
            copy = new TypeSpecGroup(name,
                    TypeSpec.decode(instanceClass,
                            text(fields.read("typeSpecFields"))), domain);
        } else {
            copy = new EditableGroup(name);
        }
        seen.put(source, copy);   // register before recursing so a back-edge terminates
        if (fields.read(GroupSource.FIELD.name()) instanceof String link) copy.sourceLink = link;
        copy.setRole(source.getRole());
        copy.setKeyRef(source.getKeyRef());
        copy.replaceMembers(source.getMembers());
        for (ViewableGroup<?> child : source.getChildren()) {
            // A configured group stays the model's live group: copying it would turn
            // its member list into a manual group that Save then freezes.
            if (child instanceof ConfiguredGroup) {
                copy.putChild(cast(child));
            } else {
                copy.addGroup(copyOf(child, domain, seen));
            }
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static ViewableGroup<Viewable> cast(ViewableGroup<?> group) {
        return (ViewableGroup<Viewable>) group;
    }

    protected Map<String, Object> ruleFields() { return Map.of(); }

    @Override public objectview.field.FieldSet fields() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("groupName", name);
        values.putAll(ruleFields());
        if (sourceLink != null) values.put(GroupSource.FIELD.name(), sourceLink);
        objectview.field.FieldSet persistedRuleFields = new objectview.field.FieldSet() {
            @Override public List<objectview.field.FieldRef> fields() {
                List<objectview.field.FieldRef> refs = new java.util.ArrayList<>();
                refs.add(objectview.field.FieldRef.withStructural(
                        objectview.field.FieldRef.of(
                        "groupName", objectview.field.FieldKind.TEXT, "String",
                        false, false, true), true));
                refs.addAll(ruleFieldRefs());
                if (sourceLink != null) refs.add(GroupSource.FIELD);
                return List.copyOf(refs);
            }
            @Override public Object read(String field) { return values.get(field); }
            @Override public boolean has(String field) { return values.containsKey(field); }
            @Override public void write(String field, Object value) {
                throw new UnsupportedOperationException("read-only group fields");
            }
        };
        return ViewableGroupFields.of(this, persistedRuleFields);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static List<Viewable> viewables(Object value) {
        if (!(value instanceof Collection<?> values)) return List.of();
        return values.stream().filter(Viewable.class::isInstance)
                .map(Viewable.class::cast).toList();
    }

    /** Descriptors for persisted producer arguments. Most existing producers carry
     * only text; producers with reference-valued arguments override this method. */
    protected List<objectview.field.FieldRef> ruleFieldRefs() {
        return ruleFields().keySet().stream()
                .map(key -> objectview.field.FieldRef.of(
                        key, objectview.field.FieldKind.TEXT, "String",
                        false, false, true))
                .toList();
    }
}
