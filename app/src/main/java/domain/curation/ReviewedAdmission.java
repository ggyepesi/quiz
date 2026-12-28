package domain.curation;

import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Site;
import wikidata.WikidataIds;

import domain.datasource.api.acquisition.PopulationSource;

import java.util.Objects;
import java.util.stream.Collectors;

/**
 * An explicitly reviewed Wikidata identity to acquire as a class member, not a decision
 * that it belongs in the originating group's list. The citation explains the admission;
 * fields come from ordinary acquisition, never from a second copy in curation.
 *
 * <p>{@code site} names the modelled group and field that nominated the member, when one
 * did. A member nominated by a cited source page outside the model, such as a museum
 * roster, has no site: its origin is the cited record itself, so the source must name
 * that record's address.
 */
public record ReviewedAdmission(Site site, Identity member, ValueSource source) {
    public ReviewedAdmission {
        if (site != null) {
            requireIdentity(site.owner());
            if (site.field() == null || site.field().isBlank()) {
                throw new IllegalArgumentException("An admission needs its originating field");
            }
        }
        requireIdentity(member);
        if (!WikidataIds.isQid(member.id())) {
            throw new IllegalArgumentException("Reviewed admissions currently acquire Wikidata entities");
        }
        if (source == null || !source.isPresent()) {
            throw new IllegalArgumentException("A reviewed admission needs a source citation");
        }
        if (site == null && (source.recordUrl() == null || source.recordUrl().isBlank())) {
            throw new IllegalArgumentException("An admission from a cited page needs the page address");
        }
    }

    /** Whether the cited record, not a modelled group, nominated this member. */
    public boolean citedOutsideTheModel() {
        return site == null;
    }

    /** A cited page can supply multiple independent passages for the same member. */
    boolean sameDecision(ReviewedAdmission other) {
        return member.equals(other.member) && Objects.equals(site, other.site)
                && (site != null || (Objects.equals(source.kind(), other.source.kind())
                        && Objects.equals(source.recordUrl(), other.source.recordUrl())
                        && Objects.equals(source.entityId(), other.source.entityId())));
    }

    /** The cited page's title when its evidence names one, otherwise its address. */
    public String citedPage() {
        return source.evidence().stream().flatMap(claim -> claim.evidence().stream())
                .map(fragment -> fragment.document().title())
                .filter(title -> title != null && !title.isBlank())
                .findFirst().orElse(source.recordUrl());
    }

    /**
     * The citation a member nominated outside the model shows under its Sources: the cited
     * page and the exact passages accepted with it. Review and Build both read it from here.
     */
    public PopulationSource citation() {
        String claim = source.propertyLabel() == null || source.propertyLabel().isBlank()
                ? "" : source.propertyLabel() + " · ";
        String passage = source.evidence().stream().flatMap(value -> value.evidence().stream())
                .map(fragment -> fragment.excerpt()).filter(text -> text != null && !text.isBlank())
                .distinct().collect(Collectors.joining("\n\n"));
        return new PopulationSource(source.kind(), source.entityId(), claim + citedPage(),
                source.recordUrl(), null, passage);
    }

    private static void requireIdentity(Identity identity) {
        if (identity == null || identity.declaration() == null || identity.declaration().isBlank()
                || identity.id() == null || identity.id().isBlank()) {
            throw new IllegalArgumentException("A reviewed admission needs a typed identity");
        }
    }
}
