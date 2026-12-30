package domain.enrichment;

import domain.DomainModel;
import domain.datasource.EntityRef;
import domain.datasource.SourceRef;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.transform.app.ConfiguredGroups.MembershipTarget;
import objectview.Viewable;

import java.util.List;

/** Turns names explicitly reviewed against a cited passage into group membership proposals. */
public final class CitedMembership {
    private static final String PROPERTY = "group membership";

    private CitedMembership() { }

    public static List<EnrichmentProposal> propose(DomainModel domain, MembershipTarget target,
            EvidenceFragment fragment, List<? extends Viewable> candidates) {
        return propose(domain, target, fragment, fragment.document().url(), candidates);
    }

    public static List<EnrichmentProposal> propose(DomainModel domain, MembershipTarget target,
            EvidenceFragment fragment, String citationUrl, List<? extends Viewable> candidates) {
        var address = target.address();
        var subject = new EnrichmentProposal.Subject(address.type(), address.identifier(),
                address.identifier(), target.group().getDisplayName());
        var document = fragment.document();
        var source = new SourceRef(document.kind(), document.sourceId(), citationUrl, PROPERTY,
                fragment.section(), "selected passage");
        return candidates.stream().distinct().filter(value -> domain.isInstanceOf(value, target.memberClass()))
                .map(value -> proposal(target, fragment, subject, source, value)).toList();
    }

    private static EnrichmentProposal proposal(MembershipTarget target, EvidenceFragment fragment,
            EnrichmentProposal.Subject subject, SourceRef source, Viewable member) {
        boolean present = target.directMembers().contains(member);
        var claim = new ExtractedClaim(new EntityRef(subject.type(), subject.targetId()), PROPERTY, null,
                new EntityRef(member.identityTypeName(), member.getIdentifier()), List.of(fragment),
                "Name in selected passage", "cited-membership-v1", "", 0.5,
                List.of(present ? "Already a member. Accept to attach this citation."
                        : "Confirm that the passage supports adding this card to the group."));
        var field = new EnrichmentProposal.FieldCandidate(claim.claimId(), "", target.address().field(),
                present ? member : null, member, source,
                present ? EnrichmentProposal.ReviewAction.CORROBORATE : EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION,
                null, true, List.of(claim));
        return new EnrichmentProposal(subject, List.of(), List.of(field), List.of());
    }
}
