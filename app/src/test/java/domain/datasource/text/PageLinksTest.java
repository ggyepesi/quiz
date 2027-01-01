package domain.datasource.text;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class PageLinksTest {
    private static final String LIST = "https://example.test/entries";
    private static final String PROFILE = "https://example.test/entries/ari";

    @Test void selectingEntriesInfersTheRepeatedLinksThatDiscoveryWillFollow() throws Exception {
        var page = exampleList();
        var first = click(page, "Ari");
        var second = click(page, "Bela");
        var proposal = page.suggest(List.of(first, second), ignored -> true, 50).getFirst();

        assertEquals(List.of("Ari", "Bela", "Casey"), proposal.matches().stream().map(PageLinks.Link::name).toList());
        assertEquals(proposal.matches(), page.matching(proposal.rule(), ignored -> true));
        assertEquals(PROFILE, first.url());
    }

    @Test void selectingAWikipediaLinkPrefersTheSharedStructureAcrossProfilesWithDifferentIds() throws Exception {
        var first = page(PROFILE, profile("Ari_North"));
        var clicked = click(first, "Wikipedia");
        var proposal = first.suggest(List.of(clicked), LinkedListGroupDiscovery::isWikipediaArticle, 1).getFirst();
        assertEquals(List.of(clicked), proposal.matches());
        assertFalse(proposal.rule().contains("#"), proposal.rule());

        var second = page("https://example.test/entries/bela", profile("Bela_South"));
        assertEquals(List.of("https://en.wikipedia.org/wiki/Bela_South"),
                second.matching(proposal.rule(), LinkedListGroupDiscovery::isWikipediaArticle).stream()
                        .map(PageLinks.Link::url).toList());
    }

    @Test void thePagePreviewUsesOnlyLocalPickerLinksAndDoesNotLoadPageResources() throws Exception {
        var page = page(LIST, """
                <head><link rel="stylesheet" href="https://example.test/design.css"></head>
                <main>
                  <a href="/entries/ari" style="color: red">Ari</a>
                  <img src="https://example.test/photo.png" alt="Photo">
                  <a href="mailto:contact@example.test">Contact</a>
                </main>
                """);
        var preview = Jsoup.parse(page.preview(ignored -> true));
        assertEquals(List.of("Ari"), preview.select("a[href]").eachText());
        assertTrue(preview.select("link, img, [style]").isEmpty());
        assertEquals(PROFILE, page.clicked(preview.selectFirst("a[href]").attr("href")).url());
    }

    public static PageLinks exampleList() throws Exception {
        return page(LIST, """
                <nav><a href="/news">News</a></nav>
                <main>
                  <ul class="entries">
                    <li><div class="entry-name"><a href="/entries/ari">Ari</a></div></li>
                    <li><div class="entry-name"><a href="/entries/bela">Bela</a></div></li>
                    <li><div class="entry-name"><a href="/entries/casey">Casey</a></div></li>
                  </ul>
                </main>
                <footer><a href="/about">About</a></footer>
                """);
    }

    public static PageLinks exampleProfile() throws Exception {
        return page(PROFILE, profile("Ari_North"));
    }

    public static PageLinks anotherList() throws Exception {
        return page("https://example.test/another-list", """
                <main>
                  <div class="entry-name"><a href="/members/drew">Drew</a></div>
                  <div class="entry-name"><a href="/members/elliot">Elliot</a></div>
                  <a href="/help">Help</a>
                </main>
                """);
    }

    public static PageLinks anotherProfile() throws Exception {
        return page("https://example.test/members/drew", profile("Drew_West"));
    }

    private static PageLinks page(String url, String html) throws Exception {
        return PageLinks.parse(url, html.getBytes(StandardCharsets.UTF_8));
    }

    private static PageLinks.Link click(PageLinks page, String name) {
        var renderedLink = Jsoup.parse(page.preview(ignored -> true)).select("a[href]").stream()
                .filter(anchor -> name.equals(anchor.text())).findFirst().orElseThrow();
        return page.clicked(renderedLink.attr("href"));
    }

    private static String profile(String title) {
        return """
                <article>
                  <p>See also <a href="https://en.wikipedia.org/wiki/Painting">Painting</a>.</p>
                  <ul><li class="reference"><a id="article-%s" href="https://en.wikipedia.org/wiki/%s">Wikipedia</a></li></ul>
                </article>
                """.formatted(title, title);
    }
}
