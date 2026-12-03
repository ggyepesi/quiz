package domain.curation;

import domain.DomainModel;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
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
import java.util.Set;
import java.util.function.Function;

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

    /** Whether any field of the model is filled by a Wikipedia table-row instance recipe. */
    public static boolean configured(GeneratedProjectModel model) {
        return model.classes().stream().flatMap(type -> type.fields().stream())
                .flatMap(field -> FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE).stream())
                .anyMatch(WikipediaDatasourceProvider::articleTableRowInstanceOperation);
    }

    /** The saved domain supplies both membership and its normal curation overlay. */
    public static List<Group> read(GeneratedProjectModel model, DomainModel domain, ManualCuration curation) {
        Map<Corrections.Target, List<Correction>> entries = new LinkedHashMap<>();
        for (var entry : curation.corrections()) {
            if (entry.effectivePolicy() != CorrectionPolicy.ADD_TO_COLLECTION
                    || !Correction.REFERENCE_COLLECTION.equals(entry.valueKind())
                    || !(entry.value() instanceof String) || entry.source() == null) continue;
            entries.computeIfAbsent(new Corrections.Target(entry.type(), entry.qid(), entry.field()),
                    key -> new ArrayList<>()).add(entry);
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
                for (var entry : contributions) {
                    var claims = entry.source().evidence().stream()
                            .filter(WikipediaTableRowInstanceEvidenceProvider::isTableRowClaim).toList();
                    if (claims.isEmpty()) continue;
                    String id = (String) entry.value();
                    var member = members.getAssignable(entry.referenceType(), id, domain::baseType);
                    var memberClass = member == null ? null
                            : currentClass(model, member, entry.referenceType(), domain::baseType);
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

    /**
     * The configured class the member itself carries: its one direct class that is the field's
     * accepted type or a subclass of it. Several such classes leave the field's accepted type.
     */
    private static GeneratedClassModel currentClass(GeneratedProjectModel model, Viewable member, String accepted,
                                                    Function<String, String> baseType) {
        Set<String> own = new java.util.LinkedHashSet<>();
        for (String name : member.directClassNames()) {
            if (model.findClass(name) == null) continue;
            var seen = new HashSet<String>();
            for (String at = name; at != null && seen.add(at); at = baseType.apply(at)) {
                if (at.equals(accepted)) {
                    own.add(name);
                    break;
                }
            }
        }
        return model.findClass(own.size() == 1 ? own.iterator().next() : accepted);
    }
}
