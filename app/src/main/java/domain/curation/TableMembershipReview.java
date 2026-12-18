package domain.curation;

import domain.DomainModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.datasource.evidence.ExtractedClaim;
import domain.enrichment.WikipediaTableRowInstanceEvidenceProvider;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Site;
import domain.transform.app.ConfiguredGroups;
import objectview.Viewable;
import objectview.group.ViewableGroup;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Review the typed member each saved table contribution currently identifies. */
public final class TableMembershipReview {
    private TableMembershipReview() { }

    /** The citation points to claims already retained with the accepted contribution. */
    public record Decision(Site site, Identity member, List<String> claims) {
        public Decision { claims = List.copyOf(claims); }
    }

    public record Row(Viewable member, String memberClass, boolean tableRecord,
                      List<ExtractedClaim> evidence, Decision decision) { }

    /** {@code notCurrent} counts saved table contributions whose member is no longer in the group. */
    public record Group(String name, int memberCount, List<Row> rows, int notCurrent) {
        @Override public String toString() { return name; }
    }

    /** A loaded instance named by its class name; distinct from a declaration-keyed {@link Identity}. */
    private record ClassInstance(String className, String id) { }

    /** Retained table decisions remain reviewable when their source recipe is removed. */
    public static boolean hasRetainedEvidence(ManualCuration curation) {
        return curation.corrections().stream().anyMatch(entry -> !tableClaims(entry).isEmpty());
    }

    private static List<ExtractedClaim> tableClaims(Correction entry) {
        if (entry.effectivePolicy() != CorrectionPolicy.ADD_TO_COLLECTION
                || !Correction.REFERENCE_COLLECTION.equals(entry.valueKind())
                || !(entry.value() instanceof String) || entry.source() == null) return List.of();
        return entry.source().evidence().stream()
                .filter(WikipediaTableRowInstanceEvidenceProvider::isTableRowClaim).toList();
    }

    /** The saved domain supplies both membership and its normal curation overlay. */
    public static List<Group> read(GeneratedProjectModel model, DomainModel domain, ManualCuration curation) {
        Map<Corrections.Target, List<Contribution>> entries = new LinkedHashMap<>();
        for (var entry : curation.corrections()) {
            var claims = tableClaims(entry);
            if (claims.isEmpty()) continue;
            var target = ConfiguredGroups.membershipTarget(domain, entry.type(), entry.qid(), entry.field());
            var address = target == null ? new Corrections.Target(entry.type(), entry.qid(), entry.field())
                    : target.address();
            entries.computeIfAbsent(address, key -> new ArrayList<>()).add(new Contribution(entry, claims));
        }
        var records = new HashSet<ClassInstance>();
        for (var instance : curation.instances()) {
            if (instance.source() != null && instance.source().evidence().stream()
                    .anyMatch(WikipediaTableRowInstanceEvidenceProvider::isTableRowClaim)) {
                records.add(new ClassInstance(instance.type(), instance.id()));
            }
        }
        var groups = new ArrayList<Group>();
        for (var type : model.classes()) {
            if (GroupTemplate.effectiveMemberSource(model, type) == null) continue;
            var binding = ConfiguredGroups.bindingForGroupClass(domain.groupRootBindings(), type.className());
            if (binding == null) continue;
            for (var target : binding.independentTargets()) {
                if (!(target instanceof ViewableGroup<?> group)) continue;
                var field = binding.membersField();
                var record = ConfiguredGroups.sourceRecord(group);
                String identifier = record == null ? group.getIdentifier() : record.getIdentifier();
                var membership = ConfiguredGroups.membershipTarget(domain, group);
                if (membership == null) continue;
                var contributions = entries.getOrDefault(membership.address(), List.of());
                if (contributions.isEmpty()) continue;
                var direct = membership.directMembers();
                var members = TypedInstanceIndex.<Viewable>of(direct);
                var site = new Site(new Identity(type.declarationId(), identifier), field);
                var rows = new ArrayList<Row>();
                int notCurrent = 0;
                for (var contribution : contributions) {
                    var entry = contribution.entry();
                    var claims = contribution.claims();
                    String id = (String) entry.value();
                    var member = members.getAssignable(entry.referenceType(), id, domain::baseType);
                    var memberClass = model.findClass(domain.mostSpecificClass(member, entry.referenceType()));
                    if (memberClass == null) {
                        notCurrent++;
                        continue;
                    }
                    var decision = new Decision(site, new Identity(memberClass.declarationId(), id),
                            claims.stream().map(ExtractedClaim::claimId).distinct().sorted().toList());
                    boolean tableRecord = records.contains(new ClassInstance(memberClass.className(), id));
                    rows.add(new Row(member, memberClass.className(), tableRecord, claims, decision));
                }
                if (!rows.isEmpty() || notCurrent > 0) {
                    groups.add(new Group(group.getDisplayName(), direct.size(), List.copyOf(rows),
                            notCurrent));
                }
            }
        }
        return List.copyOf(groups);
    }

    private record Contribution(Correction entry, List<ExtractedClaim> claims) { }
}
