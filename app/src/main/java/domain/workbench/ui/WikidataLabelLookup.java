package domain.workbench.ui;

import wikidata.explore.WikidataPropertyStore;
import domain.workbench.execution.ui.SwingQueryRunner;
import wikidata.ui.WikidataLabels;

/**
 * Gives {@link WikidataLabels} what it needs in a workbench (#404): the property labels
 * already held locally, and the batched entity-label lookup run through the
 * application's own query runner, so each fetch appears in its query log. One
 * installation per application, shared by ModelBuilder and TransformApp.
 */
public final class WikidataLabelLookup {

    private WikidataLabelLookup() {
    }

    public static void install(SwingQueryRunner runner) {
        domain.enrichment.WikimediaEntityLookup lookup =
                new domain.enrichment.WikimediaEntityLookup();
        WikidataLabels.resolveWith((ids, found) ->
                runner.runQuiet(lookup.labels(ids), found::accept, ignored -> { }));
        Thread seed = new Thread(WikidataLabelLookup::seedProperties,
                "Read property labels");
        seed.setDaemon(true);
        seed.start();
    }

    private static void seedProperties() {
        try {
            WikidataLabels.seed(new WikidataPropertyStore().labels());
        } catch (Exception ignored) {
            // No local property list: PIDs are then looked up like any other id.
        }
    }
}
