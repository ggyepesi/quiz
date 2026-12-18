package domain.build;

import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikipedia.WikipediaArticleClient;
import work.QueryContext;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikipediaArticleAcquisitionTest {
    @Test void duplicateOwnersShareOneRevisionAndReloadDoesNotReadAgain(@TempDir Path directory)
            throws Exception {
        var first = owner("Q1", "Same_page");
        var copy = owner("Q1", "Same page");
        var second = owner("Q2", "Same page");
        var reads = new AtomicInteger();
        var context = new QueryContext().with(WikipediaArticleClient.Fetcher.class, uri -> {
            reads.incrementAndGet();
            assertTrue(uri.toString().contains("action=parse"), uri.toString());
            return page("Same page");
        });

        var result = WikipediaArticleAcquisition.retain(List.of(first, copy, second), context);

        assertTrue(result.complete(), result.summary());
        assertEquals(1, result.fetched());
        assertEquals(1, reads.get());
        assertSame(first.wikipediaArticle(), copy.wikipediaArticle(), "even equal in-memory copies are filled");
        assertSame(first.wikipediaArticle(), second.wikipediaArticle());
        assertEquals("77", second.wikipediaArticle().document().revision());
        var file = directory.resolve("article.snapshot.json").toFile();
        var store = new WikidataDynamicObjectJsonStore();
        store.save(List.of(first, second), file);
        var reload = store.loadAll(file);
        var unseenCopy = owner("Q3", "Same page");
        var owners = new java.util.ArrayList<>(reload);
        owners.add(unseenCopy);
        var reused = WikipediaArticleAcquisition.retain(owners, context);
        assertTrue(reused.complete(), reused.summary());
        assertEquals(1, reads.get(), "reuse the saved revision, also for another owner of the same page");
        assertEquals("77", unseenCopy.wikipediaArticle().document().revision());
    }

    @Test void aMissingPageIsAnsweredButADeniedPageCanBeRetriedWithoutLosingTheOthers()
            throws Exception {
        var noPage = owner("Q1", "Missing");
        var denied = owner("Q2", "Denied");
        var okay = owner("Q3", "Okay");
        var reads = new AtomicInteger();
        var context = new QueryContext().with(WikipediaArticleClient.Fetcher.class, uri -> {
            reads.incrementAndGet();
            String url = uri.toString();
            if (url.contains("Missing")) return "{\"error\":{\"code\":\"missingtitle\"}}";
            if (url.contains("Denied")) throw new objectview.utils.UrlOpener.HttpStatusException(403, uri.toURL());
            return page("Okay");
        });

        var result = WikipediaArticleAcquisition.retain(List.of(noPage, denied, okay), context);

        assertFalse(result.complete());
        assertEquals(3, reads.get(), "a 403 does not retry and does not stop other titles");
        assertEquals(1, result.examinedEmpty());
        assertTrue(noPage.wikipediaArticleAnswered());
        assertFalse(denied.wikipediaArticleAnswered());
        assertTrue(okay.wikipediaArticleAnswered());
        assertTrue(result.problem().contains("Q2"), result.problem());
        assertEquals(1, WikipediaArticleAcquisition.retain(List.of(noPage, denied, okay),
                context.with(WikipediaArticleClient.Fetcher.class, uri -> {
                    assertTrue(uri.toString().contains("Denied"));
                    return page("Denied");
                })).fetched());
    }

    @Test void aTransientHttpFailureRetriesButCancellationDoesNotAnswerAnArticle() throws Exception {
        var article = owner("Q42", "Retry");
        var attempts = new AtomicInteger();
        var context = new QueryContext().with(WikipediaArticleClient.Fetcher.class, uri -> {
            if (attempts.incrementAndGet() == 1) {
                throw new objectview.utils.UrlOpener.HttpStatusException(429, uri.toURL());
            }
            return page("Retry");
        });
        assertEquals(1, WikipediaArticleAcquisition.retain(List.of(article), context).fetched());
        assertEquals(2, attempts.get());

        var cancelled = owner("Q10", "Cancel");
        var token = new work.CancellationToken();
        var aborted = new QueryContext().withCancellation(token)
                .with(WikipediaArticleClient.Fetcher.class, uri -> {
                    token.cancel();
                    token.throwIfCancelled();
                    return page("Cancel");
                });
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> WikipediaArticleAcquisition.retain(List.of(cancelled), aborted));
        assertFalse(cancelled.wikipediaArticleAnswered());
    }

    private static WikidataDynamicObject owner(String qid, String title) {
        var owner = new WikidataDynamicObject(qid, title);
        owner.type("Group");
        owner.enwikiTitle(title);
        return owner;
    }

    private static String page(String title) {
        return """
                {"parse":{"title":"%s","revid":77,"text":"<h2>Members</h2><ul><li>A</li></ul>"}}
                """.formatted(title);
    }
}
