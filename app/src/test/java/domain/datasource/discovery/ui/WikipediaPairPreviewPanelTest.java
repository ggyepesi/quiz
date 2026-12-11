package domain.datasource.discovery.ui;

import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Outcome;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Pair;
import domain.datasource.wikipedia.WikipediaPairPreviewQuery.Result;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class WikipediaPairPreviewPanelTest {
    @Test void reviewCardLinksToTheLoadedObjectsAndExactWikipediaRevision() {
        var a = WikidataDynamicObject.typedReference("Q1", "First", "Character");
        var b = WikidataDynamicObject.typedReference("Q2", "Second", "Character");
        var pair = new Pair("First and Second", "Twins", List.of(a, b), Outcome.REVIEW, "Choose an identity.", List.of());
        var result = new Result("https://en.wikipedia.org/wiki/Special:PermanentLink/42", List.of(pair));
        var fields = FieldSet.of(WikipediaPairPreviewPanel.card(result, pair, 1));
        var links = ((LinkedTextSequence) fields.read("Matched cards")).parts();
        assertSame(a, links.get(0).reference());
        assertSame(b, links.get(2).reference());
        assertEquals("https://en.wikipedia.org/wiki/Special:PermanentLink/42#Twins",
                ((LinkedTextSequence) fields.read("List entry")).parts().getFirst().url());
    }
}
