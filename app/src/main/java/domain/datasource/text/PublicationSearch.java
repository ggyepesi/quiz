package domain.datasource.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import objectview.utils.UrlOpener;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A bibliographic search returns works to inspect. The metadata is not passage evidence. */
public record PublicationSearch(String terms, int limit) implements Query<List<PublicationSearch.Work>> {
    public PublicationSearch {
        terms = terms.strip();
        if (terms.isBlank() || terms.length() > 300 || limit < 1 || limit > 25) {
            throw new IllegalArgumentException("Enter up to 300 search characters and choose 1 to 25 results.");
        }
    }

    public record Work(String doi, String title, String authors, String pdfUrl) {
        public String recordUrl() { return "https://doi.org/" + doi; }
    }

    @Override public String purpose() { return "Search publications in Crossref"; }
    @Override public String skeleton() { return "Crossref works search by bibliographic terms"; }
    @Override public String queryType() { return "Crossref"; }
    @Override public Map<String, String> parameters() {
        return Map.of("Search terms", terms, "Result limit", Integer.toString(limit));
    }

    @Override public List<Work> execute(QueryContext context) throws Exception {
        String url = "https://api.crossref.org/works?rows=" + limit
                + "&select=DOI,title,author,link&query.bibliographic="
                + URLEncoder.encode(terms, StandardCharsets.UTF_8);
        return context.step(purpose(), queryType(), url, parameters(), ignored -> {
            try (var input = UrlOpener.open(url)) {
                byte[] json = input.readNBytes(2 * 1024 * 1024 + 1);
                if (json.length > 2 * 1024 * 1024) throw new IOException("Crossref returned too much metadata.");
                return parse(new ObjectMapper().readTree(json), limit);
            }
        });
    }

    static List<Work> parse(JsonNode response, int limit) throws IOException {
        var items = response.path("message").path("items");
        if (!items.isArray() || items.size() > limit) {
            throw new IOException("Crossref did not return the requested bounded list of publications.");
        }
        var works = new LinkedHashMap<String, Work>();
        for (var item : items) {
            String title = item.path("title").path(0).asText().strip();
            String doi = item.path("DOI").asText().strip();
            if (title.isBlank() || !doi.matches("10\\.[0-9]+/[^\\s]+")
                    || !https("https://doi.org/" + doi)) continue;
            var authors = new ArrayList<String>();
            for (var author : item.path("author")) {
                String name = (author.path("given").asText() + " " + author.path("family").asText()).strip();
                if (name.isBlank()) name = author.path("name").asText().strip();
                if (!name.isBlank()) authors.add(name);
            }
            String pdf = "";
            for (var link : item.path("link")) {
                String candidate = link.path("URL").asText();
                if ("application/pdf".equalsIgnoreCase(link.path("content-type").asText()) && https(candidate)) {
                    pdf = candidate;
                    break;
                }
            }
            works.putIfAbsent(doi.toLowerCase(java.util.Locale.ROOT), new Work(doi, title, String.join(", ", authors), pdf));
        }
        return List.copyOf(works.values());
    }

    static boolean https(String url) {
        try {
            var uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    @Override public int rowCount(List<Work> works) { return works.size(); }
    @Override public String summary(List<Work> works) { return works.size() + " publication(s)"; }
}
