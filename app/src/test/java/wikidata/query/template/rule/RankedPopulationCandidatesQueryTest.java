package wikidata.query.template.rule;

import domain.compile.rule.RuleNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Admit only ranks its candidates in QID batches. The batch query projects each
 * candidate's sitelink score, and a rank band projects the same score again; WDQS
 * rejects a query that projects one variable twice, so the score appears once.
 */
class RankedPopulationCandidatesQueryTest {
    private static RuleNode painters() {
        var node = new RuleNode("Painter", "value");
        node.propertyPid("P106");
        node.sourceQid("Q1028181");
        node.rankBySitelinks(true);
        return node;
    }

    private static int projections(String query) {
        return query.split("AS \\?sitelinkCount", -1).length - 1;
    }

    @Test void aCandidateBatchProjectsTheSitelinkScoreOnce() {
        String query = RuleNodeQueryBuilder.rankedPopulationCandidates(painters(), List.of("Q5582", "Q5598"));
        assertEquals(1, projections(query), query);
        assertTrue(query.contains("VALUES ?value"), query);
    }

    @Test void aRankBandDoesNotProjectTheSitelinkScoreASecondTime() {
        var node = painters();
        node.rankBand(10, 500);
        String query = RuleNodeQueryBuilder.rankedPopulationCandidates(node, List.of("Q5582", "Q5598"));
        assertEquals(1, projections(query), query);
    }
}
