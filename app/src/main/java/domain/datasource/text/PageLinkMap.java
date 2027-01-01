package domain.datasource.text;

/** A page and the two reusable link rules selected on the page and a sample profile. */
public record PageLinkMap(String url, Rules rules) {
    public PageLinkMap {
        PageLinks.requireHttps(url);
        java.util.Objects.requireNonNull(rules);
    }

    public PageLinkMap(String url, String entryLinks, String profileLinks) {
        this(url, new Rules(entryLinks, profileLinks));
    }

    public String entryLinks() { return rules.entryLinks(); }
    public String profileLinks() { return rules.profileLinks(); }

    /** The part of a page map that can be used on another list. */
    public record Rules(String entryLinks, String profileLinks) {
        public Rules {
            PageLinks.requireSelector("Entry link rule", entryLinks);
            PageLinks.requireSelector("Profile link rule", profileLinks);
        }
    }
}
