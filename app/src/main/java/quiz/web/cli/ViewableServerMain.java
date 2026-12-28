package quiz.web.cli;

import dataset.DomainStorage;
import domain.transform.app.DomainCatalog;
import quiz.QuizInputs;
import quiz.web.ViewableHttpServer;
import quiz.web.ViewableStore;
import quiz.web.sources.DomainModelSource;

import java.util.LinkedHashMap;
import java.util.List;

/**
 * Launches the Viewable and quiz JSON API.
 *
 * <pre>{@code
 *   mvn -o exec:java -Dexec.mainClass=quiz.web.cli.ViewableServerMain
 *   curl http://localhost:7070/api/domains
 *   curl 'http://localhost:7070/api/viewables?type=Oscars:Nomination'
 *   curl http://localhost:7070/api/viewable/Oscars:Nomination/<id>
 * }</pre>
 */
public class ViewableServerMain {

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 7070;

        // Don't render images during dataset load — the image endpoint
        // produces them on demand. Keeps the (image-heavy) State load fast.
        System.setProperty("objectview.lazyImages", "true");

        var server = createServer(DomainStorage.inDefaultLocation());
        server.start(port);
        server.printQuizEditorCredentials(System.out);
        Thread.currentThread().join();
    }

    /** The same saved domain entries and curation-aware openers used by QuizFactory. */
    static ViewableHttpServer createServer(DomainStorage storage) {
        var store = new ViewableStore();
        var domains = new LinkedHashMap<String, List<String>>();
        var quizClasses = new LinkedHashMap<String, List<String>>();
        for (var entry : DomainCatalog.configured(storage)) {
            try {
                var domain = entry.opener().open();
                List<String> types = DomainModelSource.register(store, entry.name(), domain);
                if (!types.isEmpty()) domains.put(entry.name(), types);
                var eligible = QuizInputs.classes(domain).stream().map(QuizInputs.QuizClass::name)
                        .filter(type -> types.contains(new ViewableStore.Address(entry.name(), type).toString()))
                        .toList();
                if (!eligible.isEmpty()) quizClasses.put(entry.name(), eligible);
            } catch (Exception failure) {
                System.err.println("Could not load domain '" + entry.name() + "': " + failure.getMessage());
            }
        }
        return new ViewableHttpServer(store, storage).domains(domains).savedQuizzes(storage, quizClasses);
    }
}
