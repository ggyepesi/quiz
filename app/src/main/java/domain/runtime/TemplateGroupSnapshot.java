package domain.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.config.GeneratedProjectModel;
import domain.membership.CorroboratedMembership.Decision;
import objectview.Viewable;

import java.util.List;

/** A template's saved group graph. Parent links and inherited members follow from these edges. */
public record TemplateGroupSnapshot(String templateId, String name, String sourceClassId,
                                    String memberClassId, String descriptionClassId,
                                    String membersField, String childrenField, String groupingField,
                                    boolean includeChildGroupMembers, List<Node> nodes) {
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
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Decision> membershipDecisions) {
        public Node {
            otherSources = otherSources == null ? List.of() : List.copyOf(otherSources);
            membershipDecisions = membershipDecisions == null ? List.of() : List.copyOf(membershipDecisions);
        }
    }
}
