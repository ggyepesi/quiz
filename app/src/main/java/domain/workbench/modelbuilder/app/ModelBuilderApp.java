package domain.workbench.modelbuilder.app;

import domain.datasource.http.SharedHttpTransport;

import domain.workbench.modelbuilder.ui.ModelBuilderFrame;
import objectview.utils.swing.SwingWindowActivation;
import wikidata.WikidataSparqlClient;

import javax.swing.*;

public final class ModelBuilderApp {

    public static void main(String[] args) throws Exception {
        SwingWindowActivation.rememberApplicationWindows();

        // A descriptive User-Agent with a contact (WDQS etiquette — a generic or
        // URL-shaped UA invites throttling), and a small concurrency budget so
        // qualifier-load / property-discovery batches actually overlap. The client
        // self-throttles (Retry-After + backoff), so a few in flight is safe.
        WikidataSparqlClient client =
                new WikidataSparqlClient(
                        SharedHttpTransport.userAgent("quiz-modelbuilder/1.0"),
                        4);

        SwingUtilities.invokeLater(() ->
                                           new ModelBuilderFrame(client).setVisible(true));
    }
}
