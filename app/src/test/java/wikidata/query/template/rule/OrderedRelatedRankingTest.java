package wikidata.query.template.rule;

import domain.compile.rule.RuleIncludedField;
import domain.compile.rule.RuleNode;
import domain.config.RelatedRankCriterion;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderedRelatedRankingTest {
    @Test void queryComparesEveryCriterionInItsConfiguredPositionBeforeTheLimit() {
        var node = new RuleNode("Settlement", "settlement");
        node.propertyPid("P17");
        node.addIncludedField(new RuleIncludedField("population", "P1082", "population",
                RuleIncludedField.FieldKind.AUTO, true));
        node.addIncludedField(new RuleIncludedField("area", "P2046", "area",
                RuleIncludedField.FieldKind.AUTO, true));
        node.relatedRanking(List.of(RelatedRankCriterion.value("population", true),
                RelatedRankCriterion.typeOrder(), RelatedRankCriterion.value("area", false)));
        var types = new LinkedHashMap<String, Integer>();
        types.put("Q515", 0);
        types.put("Q3957", 1);
        String query = RuleNodeQueryBuilder.orderedChildQuery(
                node, "Q28", 5, List.of(), types, List.of(), false);
        assertTrue(query.contains("VALUES (?allowedType ?typePriority) { (wd:Q515 0) (wd:Q3957 1) }"), query);
        assertTrue(query.contains("MIN(?typePriority) AS ?relatedTypeRank"), query);
        assertTrue(query.contains("ORDER BY DESC(?population_0_rankingCount > 0) DESC(?population_0)"
                + " ASC(?relatedTypeRank) DESC(?area_1_rankingCount > 0) ASC(?area_1) ASC(STR(?value))"), query);
        assertTrue(query.indexOf("LIMIT 5") > query.indexOf("ORDER BY"), query);

        String retry = RuleNodeQueryBuilder.orderedChildQuery(
                node, "Q28", 5, List.of(), types, List.of(), true);
        assertTrue(retry.contains("?relatedTypeStatement ps:P31/wdt:P279* ?allowedType"), retry);
        assertTrue(retry.indexOf("LIMIT 5") < retry.indexOf("SERVICE wikibase:label"), retry);
    }
}
