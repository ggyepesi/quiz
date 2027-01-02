package domain.config;

import java.net.URI;
import java.util.List;

/** A saved Discovery rule for reading names from labelled rows of a set of web pages. */
public record WebPageSource(String name, List<String> pages, String fieldLabel, NameText nameText,
                            String classDeclarationId, String matchType) {
    /** The match type a new source starts with: human. */
    public static final String PEOPLE = "Q5";

    public static final int MAX_PAGES = 20;

    public enum NameText {
        LINK_TEXT("Link text"), WHOLE_VALUE("Whole value");

        private final String label;
        NameText(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** Normalizes only: a saved file with a broken source still opens, and the validator names it. */
    public WebPageSource {
        name = strip(name);
        fieldLabel = strip(fieldLabel);
        classDeclarationId = strip(classDeclarationId);
        matchType = strip(matchType).toUpperCase(java.util.Locale.ROOT);
        pages = pages == null ? List.of() : pages.stream().filter(java.util.Objects::nonNull).map(String::strip)
                .filter(page -> !page.isEmpty()).distinct().toList();
    }

    /** What must be fixed before this source can be applied or saved, or empty. */
    public String problem() {
        if (name.isEmpty()) return "Enter a source name.";
        if (fieldLabel.isEmpty()) return "Enter the label shown beside the name.";
        if (nameText == null) return "Choose which text supplies the name.";
        if (classDeclarationId.isEmpty()) return "Choose the class to check for saved cards.";
        if (!wikidata.WikidataIds.isQid(matchType)) {
            return "Enter the Wikidata item whose instances the names are matched against, such as Q5 (human).";
        }
        if (pages.isEmpty() || pages.size() > MAX_PAGES) return "Enter between 1 and " + MAX_PAGES + " source pages.";
        for (String page : pages) {
            try {
                URI url = URI.create(page);
                if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null) {
                    return "Enter an HTTPS source page URL: " + page;
                }
            } catch (IllegalArgumentException malformed) {
                return "Enter an HTTPS source page URL: " + page;
            }
        }
        return "";
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }

    @Override public String toString() { return name; }
}
