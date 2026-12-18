package domain.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.datasource.SourceRef;
import domain.membership.CorroboratedMembership.Decision;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.membership.CorroboratedMembership.Site;
import objectview.group.ViewableGroupFields;
import objectview.Viewable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A template's saved group graph. Parent links and inherited members follow from these edges. */
public record TemplateGroupSnapshot(String templateId, String name, String sourceClassId,
                                    String memberClassId, String descriptionClassId,
                                    String membersField, String childrenField, String groupingField,
                                    boolean includeChildGroupMembers, List<Node> nodes,
                                    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ReviewEntry> reviewEntries) {
    public TemplateGroupSnapshot(String templateId, String name, String sourceClassId,
            String memberClassId, String descriptionClassId, String membersField, String childrenField,
            String groupingField, boolean includeChildGroupMembers, List<Node> nodes) {
        this(templateId, name, sourceClassId, memberClassId, descriptionClassId, membersField, childrenField,
                groupingField, includeChildGroupMembers, nodes, List.of());
    }

    public TemplateGroupSnapshot {
        reviewEntries = reviewEntries == null ? List.of() : List.copyOf(reviewEntries);
    }

    public record ReviewCandidate(InstanceRef target, String label) {
        public Identity identity() { return new Identity(target.classId(), target.id()); }
        @Override public String toString() { return label; }
    }

    public record ReviewEntry(String groupId, String caption, String reason, SourceRef source,
                              List<String> linkedArticles, List<ReviewCandidate> candidates,
                              Integer expectedCount, String evidenceKey,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, List<String>> textFields,
                              @JsonInclude(JsonInclude.Include.NON_EMPTY) List<InstanceRef> confirmedMembers) {
        public ReviewEntry(String groupId, String caption, String reason, SourceRef source,
                List<String> linkedArticles, List<ReviewCandidate> candidates, Integer expectedCount,
                String evidenceKey) {
            this(groupId, caption, reason, source, linkedArticles, candidates, expectedCount, evidenceKey, Map.of(), List.of());
        }

        public ReviewEntry {
            linkedArticles = linkedArticles == null ? List.of() : List.copyOf(linkedArticles);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            textFields = copyTextFields(textFields);
            confirmedMembers = confirmedMembers == null ? List.of() : List.copyOf(confirmedMembers);
        }

        public List<String> matchedMembers() { return candidates.stream().map(ReviewCandidate::label).toList(); }

        public Site site(String templateId) {
            return new Site(new Identity(templateId, groupId), ViewableGroupFields.MEMBERS);
        }

        public boolean canChooseFrom(Set<Identity> available) {
            long distinctMembers = available.stream().map(Identity::id).distinct().count();
            return distinctMembers >= (expectedCount == null ? 1 : expectedCount);
        }

        /** What stops this many selected members from being accepted, or null when they can be. */
        public String selectionProblem(int selected) {
            if (selected == 0) return "Select the members to accept.";
            if (expectedCount != null && selected != expectedCount) {
                return "Select exactly " + expectedCount + " members. " + selected + " selected.";
            }
            return null;
        }

        public ReviewChoice choose(String templateId, List<Identity> members, Set<Identity> available) {
            var choice = new ReviewChoice(site(templateId), evidenceKey, members);
            if (!matches(choice, available) || choice.members().size() != members.size()) {
                throw new IllegalArgumentException("Choose distinct loaded members in the expected number, or reject this entry.");
            }
            return choice;
        }

        public ReviewChoice savedChoice(String templateId, List<ReviewChoice> choices, Set<Identity> available) {
            var site = site(templateId);
            return choices.stream().filter(choice -> site.equals(choice.site()) && matches(choice, available))
                    .findFirst().orElse(null);
        }

        private boolean matches(ReviewChoice choice, Set<Identity> available) {
            return evidenceKey != null && evidenceKey.equals(choice.evidenceKey())
                    && (choice.members().isEmpty() || selectionProblem(choice.members().size()) == null
                        && choice.members().stream().map(Identity::id).distinct().count() == choice.members().size()
                        && available.containsAll(choice.members()));
        }

        public Node acceptedNode(ReviewChoice choice) {
            var members = new LinkedHashSet<>(confirmedMembers);
            choice.members().stream().map(member -> new InstanceRef(member.declaration(), member.id()))
                    .forEach(members::add);
            return new Node(groupId, null, null, caption, List.copyOf(members),
                    List.of(), List.of(), List.of(), source, textFields);
        }
    }

    public static Map<Identity, Viewable> reviewMembers(GeneratedProjectModel model, GroupTemplate template,
            Collection<? extends Viewable> instances) {
        var members = new LinkedHashMap<Identity, Viewable>();
        for (var member : template.loadedMembers(model, instances)) {
            if (member.isPart() || member.getIdentifier().isBlank()) continue;
            var target = InstanceRef.of(model, member);
            members.putIfAbsent(new Identity(target.classId(), target.id()), member);
        }
        return java.util.Collections.unmodifiableMap(members);
    }

    /** Project saved choices over the source evidence, without changing the saved Build graph. */
    public List<Node> reviewedNodes(List<ReviewChoice> choices, Set<Identity> available) {
        if (reviewEntries.isEmpty() || choices.isEmpty()) return nodes;
        var reviewed = new LinkedHashMap<String, Node>();
        nodes.forEach(node -> reviewed.put(node.id(), node));
        for (var row : reviewEntries) {
            var choice = row.savedChoice(templateId, choices, available);
            if (choice != null && (!choice.members().isEmpty() || !row.confirmedMembers().isEmpty())) {
                reviewed.put(row.groupId(), row.acceptedNode(choice));
            }
        }
        return List.copyOf(reviewed.values());
    }

    public TemplateGroupSnapshot withNodes(List<Node> updatedNodes) {
        return new TemplateGroupSnapshot(templateId, name, sourceClassId, memberClassId, descriptionClassId,
                membersField, childrenField, groupingField, includeChildGroupMembers, updatedNodes, reviewEntries);
    }

    public record InstanceRef(String classId, String id) {
        public static InstanceRef of(GeneratedProjectModel model, Viewable record) {
            if (record == null) return null;
            var type = model.findClass(record.identityTypeName());
            if (type == null) type = model.findClass(record.typeName());
            return new InstanceRef(type == null ? record.identityTypeName() : type.declarationId(),
                    record.getIdentifier());
        }
    }

    public record Node(String id, InstanceRef source, InstanceRef description, String label,
                       List<InstanceRef> members, List<String> children,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<InstanceRef> otherSources,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Decision> membershipDecisions,
                       @JsonInclude(JsonInclude.Include.NON_NULL) SourceRef groupSource,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, List<String>> textFields) {
        public Node(String id, InstanceRef source, InstanceRef description, String label,
                    List<InstanceRef> members, List<String> children, List<InstanceRef> otherSources,
                    List<Decision> membershipDecisions) {
            this(id, source, description, label, members, children, otherSources, membershipDecisions, null);
        }

        public Node(String id, InstanceRef source, InstanceRef description, String label,
                List<InstanceRef> members, List<String> children, List<InstanceRef> otherSources,
                List<Decision> membershipDecisions, SourceRef groupSource) {
            this(id, source, description, label, members, children, otherSources, membershipDecisions, groupSource,
                    Map.of());
        }

        public Node {
            otherSources = otherSources == null ? List.of() : List.copyOf(otherSources);
            membershipDecisions = membershipDecisions == null ? List.of() : List.copyOf(membershipDecisions);
            textFields = copyTextFields(textFields);
        }
    }

    private static Map<String, List<String>> copyTextFields(Map<String, List<String>> fields) {
        if (fields == null || fields.isEmpty()) return Map.of();
        var copy = new LinkedHashMap<String, List<String>>();
        fields.forEach((name, values) -> copy.put(name, List.copyOf(values)));
        return java.util.Collections.unmodifiableMap(copy);
    }
}
