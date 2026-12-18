package domain.datasource.wikipedia;

import domain.datasource.Datasources;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Build reads the configured owner's structured article when none is retained, so the plan
 * must say this recipe acquires. It once declared RETAIN, which tells the reader that
 * nothing will be fetched (directive 17).
 */
class ArticleSentenceLinksPlanTest {

    @Test void theSentenceRecipeIsPlannedAsAnAcquisition() {
        var binding = new SourceBinding(
                SourceBindingTarget.fieldValue("DeityGroup", "members",
                        SourceBindingSlot.CANDIDATE_EVIDENCE),
                new SourceRecipe(WikipediaDatasourceProvider.ID,
                        WikipediaDatasourceProvider.ARTICLE_SENTENCE_LINKS,
                        Map.of(WikipediaDatasourceProvider.SENTENCE_OWNER_QID, "Q2984900",
                                WikipediaDatasourceProvider.TABLE_SECTION, "The triad",
                                WikipediaDatasourceProvider.SENTENCE_PREFIX,
                                "The group consisted of")));
        var operation = Datasources.standard().require(WikipediaDatasourceProvider.ID,
                WikipediaDatasourceProvider.ARTICLE_SENTENCE_LINKS, DatasourceOperation.class);

        assertEquals(PreparedSourceOperation.Execution.ACQUIRE,
                operation.prepare(binding).execution());
    }
}
