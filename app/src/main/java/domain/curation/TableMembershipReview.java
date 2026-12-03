package domain.curation;

import domain.DomainModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.evidence.ExtractedClaim;
import domain.enrichment.WikipediaTableRowInstanceEvidenceProvider;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Site;
import domain.transform.app.ConfiguredGroups;
import objectview.Viewable;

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
            entries.computeIfAbsent(new Corrections.Target(entry.type(), entry.qid(), entry.field()),
                    key -> new ArrayList<>()).add(new Contribution(entry, claims));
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
            if (type.groupSpec() == null) continue;
            var binding = ConfiguredGroups.bindingForGroupClass(domain.groupRootBindings(), type.className());
            if (binding == null) continue;
            for (var group : binding.root().getChildren()) {
                var field = binding.membersField();
                var contributions = entries.get(new Corrections.Target(type.className(), group.getIdentifier(), field));
                if (contributions == null) continue;
                var members = TypedInstanceIndex.<Viewable>of(group.getMembers());
                var site = new Site(new Identity(type.declarationId(), group.getIdentifier()), field);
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
                    groups.add(new Group(group.getDisplayName(), group.getMembers().size(), List.copyOf(rows),
                            notCurrent));
                }
            }
        }
        return List.copyOf(groups);
    }

    private record Contribution(Correction entry, List<ExtractedClaim> claims) { }
}
