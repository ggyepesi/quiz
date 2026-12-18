package domain.membership;

import domain.membership.CorroboratedMembership.Evidence;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Kind;
import domain.membership.CorroboratedMembership.Rule;
import domain.membership.CorroboratedMembership.Site;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorroboratedMembershipTest {
    private static final Site SITE = new Site(new Identity("group", "Q1"), "members");
    private static final Identity FIRST = new Identity("deity", "Q2");
    private static final Identity SECOND = new Identity("deity", "Q3");

    @Test void agreeingMemberClaimCorroboratesButAnExtraClaimDoesNotEnlargeTheList() {
        var group = evidence("list", Kind.GROUP_LIST, "", FIRST);
        var member = evidence("claim", Kind.MEMBER_CLAIM, "", FIRST);
        var extra = evidence("outside claim", Kind.MEMBER_CLAIM, "", SECOND);
        assertEquals(Rule.CORROBORATED,
                CorroboratedMembership.assess(SITE, List.of(group, member), null).decision().rule());
        var review = CorroboratedMembership.assess(SITE, List.of(group, member, extra), null);
        assertTrue(review.awaitingDecision());
        var reviewed = CorroboratedMembership.assess(SITE, List.of(group, member, extra), review.choose(0));
        assertEquals(Rule.REVIEWED, reviewed.decision().rule());
        assertEquals(List.of(FIRST), reviewed.decision().members());
        var accepted = CorroboratedMembership.assess(SITE, List.of(group, member, extra), review.choose(1));
        assertEquals(Rule.REVIEWED, accepted.decision().rule());
        assertEquals(List.of(FIRST, SECOND), accepted.decision().members());
    }

    @Test void groupCanBeEmptyOrRelyOnMemberClaimsWhenNoListIsRetained() {
        var empty = CorroboratedMembership.assess(SITE, List.of(), null).decision();
        assertEquals(Rule.NO_CLAIMS, empty.rule());
        assertTrue(empty.members().isEmpty());
        var onlyClaims = CorroboratedMembership.assess(SITE,
                List.of(evidence("claim", Kind.MEMBER_CLAIM, "", FIRST)), null).decision();
        assertEquals(Rule.MEMBER_CLAIMS, onlyClaims.rule());
        assertEquals(List.of(FIRST), onlyClaims.members());
    }

    @Test void sharedOriginDoesNotMakeAMemberClaimCorroboration() {
        var list = evidence("list", Kind.GROUP_LIST, "shared", FIRST);
        var member = evidence("claim", Kind.MEMBER_CLAIM, "shared", FIRST);
        var result = CorroboratedMembership.assess(SITE, List.of(list, member), null);
        assertEquals(Rule.SINGLE_LIST, result.decision().rule());
        assertEquals(2, result.evidence().size());
    }

    private static Evidence evidence(String key, Kind kind, String origin, Identity... members) {
        return new Evidence(key, kind, origin, key, List.of(members), List.of());
    }
}
