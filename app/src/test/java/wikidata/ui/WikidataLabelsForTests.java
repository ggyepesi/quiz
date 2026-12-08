package wikidata.ui;

/** The label cache is shared by the whole test run; a test that seeds it clears it again. */
public final class WikidataLabelsForTests {
    private WikidataLabelsForTests() { }

    public static void reset() {
        WikidataLabels.reset();
    }
}
