package domain.datasource.text;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.jsoup.select.Selector;
import work.Query;
import work.QueryContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Text links in the fetched HTML, shared by a visual map and the operations that use it. */
public final class PageLinks {
    private static final String LINK = "a[href]";
    private static final String PICK = "#pick-";
    private static final Safelist PREVIEW = Safelist.none().addTags(
            "a", "article", "aside", "b", "blockquote", "br", "caption", "dd", "div", "dl", "dt", "em",
            "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "i", "li", "main", "nav", "ol",
            "p", "section", "small", "span", "strong", "table", "tbody", "td", "th", "thead", "tr", "ul")
            .addAttributes("a", "href", "title").preserveRelativeLinks(true);

    public record Link(int index, String name, String url) { }
    public record Selection(String rule, List<Link> matches) {
        public Selection {
            matches = List.copyOf(matches);
        }
    }

    private final Document document;
    private final Map<Element, Link> links;
    private final List<Element> anchors;

    private PageLinks(Document document) {
        this.document = document;
        anchors = List.copyOf(document.select(LINK));
        links = new IdentityHashMap<>();
        for (int index = 0; index < anchors.size(); index++) {
            var anchor = anchors.get(index);
            var name = anchor.text();
            var url = anchor.absUrl("href");
            if (!name.isBlank() && PublicationSearch.https(url)) {
                links.put(anchor, new Link(index, name, url));
            }
        }
    }

    static PageLinks parse(String url, byte[] bytes) throws IOException {
        return new PageLinks(Jsoup.parse(new ByteArrayInputStream(bytes), null, url));
    }

    public static Query<PageLinks> read(String url) {
        requireHttps(url);
        return new Query<>() {
            @Override public String purpose() { return "Read page for link selection"; }
            @Override public String skeleton() { return "Page → text links"; }
            @Override public String queryType() { return "Web page"; }
            @Override public Map<String, String> parameters() { return Map.of("Page URL", url); }
            @Override public PageLinks execute(QueryContext context) throws Exception {
                return context.step("Read web page", "Web page", url, Map.of(), step -> {
                    var page = parse(url, CitedGroupDiscovery.readPage(url));
                    step.summary(page.links.size() + " selectable links");
                    return page;
                });
            }
            @Override public int rowCount(PageLinks result) { return result.links.size(); }
        };
    }

    public String url() { return document.location(); }

    public Link clicked(String destination) {
        if (destination == null || !destination.startsWith(PICK)) return null;
        try {
            int index = Integer.parseInt(destination.substring(PICK.length()));
            return index >= 0 && index < anchors.size() ? links.get(anchors.get(index)) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public List<Link> matching(String rule, Predicate<Link> eligible) {
        var unique = new LinkedHashMap<String, Link>();
        for (var link : occurrences(rule, eligible)) unique.putIfAbsent(link.url(), link);
        return List.copyOf(unique.values());
    }

    /** Infer families of links from shared HTML structure, without paths to individual URLs. */
    public List<Selection> suggest(List<Link> examples, Predicate<Link> eligible, int maximum) {
        if (examples.isEmpty()) return List.of();
        var example = examples.getFirst();
        if (!example.equals(clicked(PICK + example.index()))) return List.of();
        var selected = anchors.get(example.index());
        var rules = new LinkedHashSet<String>();
        var genericRules = new LinkedHashSet<String>();
        var idRules = new LinkedHashSet<String>();
        var path = new ArrayList<String>();
        path.add(LINK);
        for (Element node = selected; node != null && !node.is("body") && path.size() <= 7; node = node.parent()) {
            int index = path.size() - 1;
            var suffix = index == 0 ? "[href]" : " > " + String.join(" > ", path.reversed().subList(1, path.size()));
            var tag = node.normalName();
            for (String name : node.classNames()) {
                if (cssIdentifier(name)) rules.add(tag + "." + name + suffix);
            }
            if (cssIdentifier(node.id())) idRules.add(tag + "#" + node.id() + suffix);
            var classes = node.classNames().stream().filter(PageLinks::cssIdentifier).toList();
            if (!classes.isEmpty()) path.set(index, path.get(index) + "." + String.join(".", classes));
            var pathRule = String.join(" > ", path.reversed());
            (pathRule.contains(".") ? rules : genericRules).add(pathRule);
            if (node.parent() != null) path.add(node.parent().normalName());
        }
        // Equivalent matches on the sample keep the first rule, so try shared structure before IDs.
        rules.addAll(genericRules);
        rules.addAll(idRules);
        var seen = new LinkedHashSet<List<String>>();
        var choices = new ArrayList<Selection>();
        for (String rule : rules) {
            var occurrences = occurrences(rule, eligible);
            if (!occurrences.containsAll(examples)) continue;
            var unique = new LinkedHashMap<String, Link>();
            occurrences.forEach(link -> unique.putIfAbsent(link.url(), link));
            if (unique.size() <= maximum && seen.add(List.copyOf(unique.keySet()))) {
                choices.add(new Selection(rule, List.copyOf(unique.values())));
            }
        }
        return choices.stream()
                .sorted(Comparator.comparing((Selection value) -> idRules.contains(value.rule()))
                        .thenComparing(value -> value.matches().size() == 1))
                .toList();
    }

    /** The preview destinations of every link a rule matches, for highlighting without rebuilding the preview. */
    public Set<String> destinations(String rule, Predicate<Link> eligible) {
        if (rule.isBlank()) return Set.of();
        var destinations = new LinkedHashSet<String>();
        for (var link : occurrences(rule, eligible)) destinations.add(PICK + link.index());
        return destinations;
    }

    /** Inert preview of the source structure. Only local picker links can be clicked. */
    public String preview(Predicate<Link> eligible) {
        var copy = document.clone();
        var copyLinks = copy.select(LINK);
        for (int index = 0; index < copyLinks.size(); index++) {
            var anchor = copyLinks.get(index);
            var link = links.get(anchors.get(index));
            if (link != null && eligible.test(link)) anchor.attr("href", PICK + index).attr("title", link.url());
            else anchor.removeAttr("href").removeAttr("title");
        }
        var clean = new Cleaner(PREVIEW).clean(copy);
        // Swing's HTML renderer predates these elements and would show each as a placeholder field.
        clean.select("article, aside, footer, header, main, nav, section").tagName("div");
        return clean.outerHtml();
    }

    static void requireSelector(String name, String selector) {
        if (selector == null || selector.isBlank()) throw new IllegalArgumentException("Enter the " + name + ".");
        try {
            Selector.select(selector, new Document(""));
        } catch (Selector.SelectorParseException invalid) {
            throw new IllegalArgumentException(name + " is not valid CSS: " + invalid.getMessage());
        }
    }

    static void requireHttps(String url) {
        if (!PublicationSearch.https(url)) throw new IllegalArgumentException("Enter an HTTPS source page URL.");
    }

    private List<Link> occurrences(String rule, Predicate<Link> eligible) {
        return document.select(rule).stream().map(links::get).filter(java.util.Objects::nonNull)
                .filter(eligible).toList();
    }

    private static boolean cssIdentifier(String name) {
        return name.matches("[a-zA-Z_][a-zA-Z0-9_-]*");
    }
}
