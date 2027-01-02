package domain.datasource.text;

import domain.config.WebPageSource;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import wikidata.WikidataIds;
import work.Query;
import work.QueryContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Discovery only. A source comparison never admits an identity or writes the input model. */
public final class WebPageSourcePreview implements Query<WebPageSourcePreview.Report> {
    public record Identity(String qid, String label, String description, boolean saved) { }
    public record Match(String name, List<EvidenceFragment> citations, List<Identity> candidates) {
        public boolean missing() { return candidates.size() == 1 && !candidates.getFirst().saved(); }
        public boolean saved() { return candidates.size() == 1 && candidates.getFirst().saved(); }
    }
    public record Issue(String url, String reason) { }
    public record Report(List<Match> matches, List<Issue> issues) { }

    @FunctionalInterface interface PageReader { byte[] read(String url) throws Exception; }
    private final WebPageSource source;
    private final Set<String> savedIds;
    private final PageReader pages;

    public WebPageSourcePreview(WebPageSource source, Set<String> savedIds) {
        this(source, savedIds, CitedGroupDiscovery::readPage);
    }

    WebPageSourcePreview(WebPageSource source, Set<String> savedIds, PageReader pages) {
        this.source = source;
        this.savedIds = Set.copyOf(savedIds);
        this.pages = pages;
    }

    @Override public String purpose() { return "Preview " + source.name(); }
    @Override public String queryType() { return "Web page"; }
    @Override public String skeleton() { return "Labelled page rows → exact Wikidata names → saved card check"; }
    @Override public Map<String, String> parameters() {
        return Map.of("Pages", String.join("\n", source.pages()), "Field label", source.fieldLabel(),
                "Read name from", source.nameText().toString());
    }

    @Override public Report execute(QueryContext context) throws Exception {
        var names = new LinkedHashMap<String, List<EvidenceFragment>>();
        var issues = new ArrayList<Issue>();
        for (String url : source.pages()) {
            context.cancellation().throwIfCancelled();
            try {
                var rows = context.step("Read " + source.fieldLabel(), queryType(), url, Map.of(), step -> {
                    var entries = readNames(url, pages.read(url));
                    step.summary(entries.size() + " names read");
                    return entries;
                });
                rows.forEach(entry -> names.computeIfAbsent(entry.name(), ignored -> new ArrayList<>())
                        .add(entry.citation()));
                if (rows.isEmpty()) issues.add(new Issue(url, "No names found in “" + source.fieldLabel()
                        + "” using " + source.nameText().toString().toLowerCase(java.util.Locale.ROOT) + "."));
            } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
                throw stopped;
            } catch (Exception failed) {
                issues.add(new Issue(url, "Could not read the page. " + failed.getMessage()));
            }
        }
        var identities = new LinkedHashMap<String, Map<String, Identity>>();
        for (var row : NamedInstances.lookup(List.copyOf(names.keySet()), source.matchType(), context)) {
            String name = row.value("citedName");
            String qid = row.qid("item");
            if (!names.containsKey(name) || !WikidataIds.isQid(qid)) continue;
            String label = row.value("label");
            identities.computeIfAbsent(name, ignored -> new LinkedHashMap<>()).putIfAbsent(qid,
                    new Identity(qid, label == null || label.isBlank() ? name : label, row.value("description"),
                            savedIds.contains(qid)));
        }
        return new Report(names.entrySet().stream().map(entry -> new Match(entry.getKey(),
                entry.getValue().stream().distinct().toList(),
                List.copyOf(identities.getOrDefault(entry.getKey(), Map.of()).values()))).toList(), List.copyOf(issues));
    }

    @Override public int rowCount(Report result) { return result.matches().size(); }

    private record Name(String name, EvidenceFragment citation) { }

    private List<Name> readNames(String url, byte[] bytes) throws IOException {
        var html = Jsoup.parse(new ByteArrayInputStream(bytes), null, url);
        var doc = new SourceDocument("cited-web-record", url, html.title(), url, "",
                ContentDigest.sha256(bytes), Instant.now().toString());
        html.select("nav, footer, script, style, form, [hidden]").remove();
        var entries = new ArrayList<Name>();
        for (var row : html.select("tr, dt")) {
            if (row.is("dt")) {
                var value = row.nextElementSibling();
                if (value != null && value.is("dd")) addNames(doc, row, value, entries);
            } else if (row.childrenSize() == 2 && row.child(0).is("th, td") && row.child(1).is("td")) {
                addNames(doc, row.child(0), row.child(1), entries);
            }
        }
        return entries;
    }

    private void addNames(SourceDocument doc, Element label, Element value, List<Name> entries) {
        if (!label.text().equalsIgnoreCase(source.fieldLabel()) || value.text().isBlank()) return;
        var links = value.select("a[href]").stream().filter(a -> PublicationSearch.https(a.absUrl("href"))
                && !a.text().isBlank()).map(a -> new EvidenceFragment.Link(a.text(), a.absUrl("href"))).toList();
        var fragment = EvidenceFragment.excerpt(doc, label.text(), label.text() + "\n" + value.text(), links);
        if (source.nameText() == WebPageSource.NameText.WHOLE_VALUE) {
            entries.add(new Name(value.text(), fragment));
        } else {
            links.stream().map(EvidenceFragment.Link::text).distinct().forEach(name -> entries.add(new Name(name, fragment)));
        }
    }
}
