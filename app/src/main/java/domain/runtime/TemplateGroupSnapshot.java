package domain.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.config.GeneratedProjectModel;
import domain.datasource.SourceRef;
import domain.membership.CorroboratedMembership.Decision;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.membership.CorroboratedMembership.Site;
import objectview.group.ViewableGroupFields;
import objectview.Viewable;

import java.util.List;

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
                              Integer expectedCount, String evidenceKey) {
        public ReviewEntry {
            linkedArticles = linkedArticles == null ? List.of() : List.copyOf(linkedArticles);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }

        public List<String> matchedMembers() { return candidates.stream().map(ReviewCandidate::label).toList(); }

        public Site site(String templateId) {
            return new Site(new Identity(templateId, groupId), ViewableGroupFields.MEMBERS);
        }

        /** What stops this many selected members from being accepted, or null when they can be. */
        public String selectionProblem(int selected) {
            if (selected == 0) return "Select the members to accept.";
            if (expectedCount != null && selected != expectedCount) {
                return "Select exactly " + expectedCount + " members. " + selected + " selected.";
            }
            return null;
        }

        public ReviewChoice choose(String templateId, List<ReviewCandidate> selected) {
            var members = selected.stream().map(ReviewCandidate::identity).toList();
            var choice = new ReviewChoice(site(templateId), evidenceKey, members);
            if (!matches(choice) || choice.members().size() != members.size()) {
                throw new IllegalArgumentException("Choose distinct loaded members in the expected number, or reject this entry.");
            }
            return choice;
        }

        public boolean matches(ReviewChoice choice) {
            return evidenceKey != null && evidenceKey.equals(choice.evidenceKey())
                    && (choice.members().isEmpty() || (expectedCount == null || expectedCount == choice.members().size())
                        && choice.members().stream().map(Identity::id).distinct().count() == choice.members().size()
                        && candidates.stream().map(ReviewCandidate::identity).toList().containsAll(choice.members()));
        }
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
                       @JsonInclude(JsonInclude.Include.NON_NULL) SourceRef groupSource) {
        public Node(String id, InstanceRef source, InstanceRef description, String label,
                    List<InstanceRef> members, List<String> children, List<InstanceRef> otherSources,
                    List<Decision> membershipDecisions) {
            this(id, source, description, label, members, children, otherSources, membershipDecisions, null);
        }
        public Node {
            otherSources = otherSources == null ? List.of() : List.copyOf(otherSources);
            membershipDecisions = membershipDecisions == null ? List.of() : List.copyOf(membershipDecisions);
        }
    }
}
