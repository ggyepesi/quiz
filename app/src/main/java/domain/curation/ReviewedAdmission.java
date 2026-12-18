package domain.curation;

import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Site;
import wikidata.WikidataIds;

import java.util.Objects;

/**
 * An explicitly reviewed Wikidata identity to acquire as a class member, not a decision
 * that it belongs in the originating group's list. The citation explains the admission;
 * fields come from ordinary acquisition, never from a second copy in curation.
 */
public record ReviewedAdmission(Site site, Identity member, ValueSource source) {
    public ReviewedAdmission {
        Objects.requireNonNull(site, "An admission needs its originating group and field");
        requireIdentity(site.owner());
        if (site.field() == null || site.field().isBlank()) {
            throw new IllegalArgumentException("An admission needs its originating field");
        }
        requireIdentity(member);
        if (!WikidataIds.isQid(member.id())) {
            throw new IllegalArgumentException("Reviewed admissions currently acquire Wikidata entities");
        }
        if (source == null || !source.isPresent()) {
            throw new IllegalArgumentException("A reviewed admission needs a source citation");
        }
    }

    private static void requireIdentity(Identity identity) {
        if (identity == null || identity.declaration() == null || identity.declaration().isBlank()
                || identity.id() == null || identity.id().isBlank()) {
            throw new IllegalArgumentException("A reviewed admission needs a typed identity");
        }
    }
}
