package domain.datasource.text;

/** A page and the two reusable link rules selected on the page and a sample profile. */
public record PageLinkMap(String url, String entryLinks, String profileLinks) {
    public PageLinkMap {
        PageLinks.requireHttps(url);
        PageLinks.requireSelector("Entry link rule", entryLinks, url);
        PageLinks.requireSelector("Profile link rule", profileLinks, url);
    }
}
