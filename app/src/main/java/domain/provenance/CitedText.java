package domain.provenance;

import objectview.field.LinkedTextSequence;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** A plain text value and the exact passage that supports it. */
public record CitedText(String value, String source, String url, String excerpt) {
    public CitedText {
        value = required(value, "Value");
        source = required(source, "Source name");
        url = required(url, "Source link");
        URI address = URI.create(url);
        if (address.getHost() == null
                || !("https".equals(address.getScheme()) || "http".equals(address.getScheme()))) {
            throw new IllegalArgumentException("The source link must be an HTTP or HTTPS address.");
        }
        excerpt = excerpt == null ? "" : excerpt;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required.");
        }
        return value;
    }

    /** Source links are a display projection of the underlying text. */
    public static LinkedTextSequence links(Object value, List<CitedText> citations) {
        if (!(value instanceof String text)) return null;
        var links = new LinkedHashMap<String, String>();
        for (var citation : citations) {
            if (text.equals(citation.value())) links.putIfAbsent(citation.url(), citation.source());
        }
        if (links.isEmpty()) return null;

        var parts = new ArrayList<LinkedTextSequence.Part>();
        parts.add(LinkedTextSequence.text(text));
        links.forEach((url, label) -> {
            parts.add(LinkedTextSequence.text(" · "));
            parts.add(LinkedTextSequence.link(label, url));
        });
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }
}
