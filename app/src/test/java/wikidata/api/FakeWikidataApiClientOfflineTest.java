package wikidata.api;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Build opens a per-run client from the bound one. The fake inherited a copy that was a plain
 * client on the live transport, so USPresidentsBuildTest read Trump's terms from live Wikidata
 * and broke when an edit there gave both terms the ordinal "45 și 47" (#627). A run must keep
 * the fake's answers, and anything the fake does not answer must fail rather than go online.
 */
class FakeWikidataApiClientOfflineTest {

    @Test void aRunClientKeepsTheFakesRecordedStatements() throws Exception {
        var fake = new FakeWikidataApiClient()
                .statement("Q1", "P39", "Q1$a", "Q2", Map.of("P1545", List.of("45")));
        var run = fake.newRunClient();
        assertSame(fake, run);
        assertEquals("45", run.getStatements(List.of("Q1"), "P39", List.of("P1545"), null).get("Q1").getFirst()
                .qualifiers().get("P1545").getFirst());
    }

    @Test void aCallTheFakeDoesNotAnswerFailsInsteadOfReachingWikidata() {
        var refused = assertThrows(AssertionError.class,
                () -> new FakeWikidataApiClient().searchEntities("star", 1));
        assertTrue(refused.getMessage().contains("www.wikidata.org"), refused.getMessage());
    }
}
