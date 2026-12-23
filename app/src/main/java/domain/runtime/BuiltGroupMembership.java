package domain.runtime;

import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.membership.CorroboratedMembership.Decision;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import objectview.Viewable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Contributions to template groups prepared during one Build. Each replaces the
 * member input from one source record when the group graph is materialized. */
public final class BuiltGroupMembership {
    private record Source(String templateId, InstanceRef record) { }

    public record Contribution(List<Viewable> members, Decision decision) { }

    private final GeneratedProjectModel model;
    private final Consumer<String> log;
    private final Map<Source, Contribution> contributions = new LinkedHashMap<>();

    private final Map<String, TemplateGroupSnapshot> readGroups = new LinkedHashMap<>();

    public void write(TemplateGroupSnapshot groups) {
        readGroups.put(groups.templateId(), groups);
    }

    public List<TemplateGroupSnapshot> readGroups() { return List.copyOf(readGroups.values()); }

    public BuiltGroupMembership(GeneratedProjectModel model, Consumer<String> log) {
        this.model = model;
        this.log = log;
    }

    public void reportSkippedDescriptions(GroupTemplate template, int count) {
        if (count > 0) log.accept(template.name() + ": skipped " + count
                + " source record(s) without a usable group description.");
    }

    public boolean write(String sourceClass, Viewable record, String field,
                         Collection<?> members, Decision decision) {
        var template = template(sourceClass, field);
        if (template == null) return false;
        contributions.put(new Source(template.id(), InstanceRef.of(model, record)),
                new Contribution(members.stream().filter(Viewable.class::isInstance)
                        .map(Viewable.class::cast).toList(), decision));
        return true;
    }

    public GroupTemplate template(String sourceClass, String field) {
        var owner = model.findClass(sourceClass);
        var template = owner == null ? null : GroupTemplate.forSource(model, owner);
        return template != null && template.membersField().equals(field) ? template : null;
    }

    public List<Object> currentMembers(String sourceClass, Viewable record, String field, List<Object> sourceMembers) {
        var template = template(sourceClass, field);
        var current = template == null ? null : contribution(template, record);
        return current == null ? sourceMembers : new ArrayList<>(current.members());
    }

    /** Every instance this Build links into a template group, from its own contributions and
     *  from the saved groups it read; a group's member link is as real as a field's. */
    public Set<InstanceRef> members() {
        var members = new LinkedHashSet<InstanceRef>();
        contributions.values().forEach(contribution ->
                contribution.members().forEach(member -> members.add(InstanceRef.of(model, member))));
        readGroups.values().forEach(groups -> groups.nodes().forEach(node -> members.addAll(node.members())));
        return members;
    }

    public void clear() {
        contributions.clear();
        readGroups.clear();
    }

    public Contribution contribution(GroupTemplate template, Viewable record) {
        return contributions.get(new Source(template.id(), InstanceRef.of(model, record)));
    }

}
