package domain.datasource.text;

import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery;
import domain.enrichment.WikimediaEntityLookup;
import domain.runtime.WikidataDynamicObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.select.Selector;
import wikidata.WikidataLanguageDefaults;
import work.Query;
import work.QueryContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

/** Compares a linked web list against evidenced group membership by Wikidata identity. */
public final class LinkedListGroupDiscovery implements Query<LinkedListGroupDiscovery.Result> {
    private static final int MAX_ENTRIES = 50;
    private static final String ARTICLE_HOST = WikidataLanguageDefaults.CODE + ".wikipedia.org";

    public record Settings(String listUrl, String entryLinkSelector, String articleLinkSelector,
                           WikipediaMembershipDiscovery.Settings groups, String memberSentenceStart,
                           CitedList citedList) {
        public Settings {
            requireHttps(listUrl);
            requireSelector("Entry link selector", entryLinkSelector, listUrl);
            requireSelector("Wikipedia link selector", articleLinkSelector, listUrl);
            if (memberSentenceStart.isBlank()) throw new IllegalArgumentException("Enter the start of the members sentence.");
        }
    }

    /** One explicitly cited list for a group that may have no standalone article. */
    public record CitedList(String group, String url, String beforeNames, String afterNames) {
        public CitedList {
            requireHttps(url);
            if (group.isBlank() || beforeNames.isBlank() || afterNames.isBlank()) {
                throw new IllegalArgumentException("Enter a group name and the text immediately before and after the names.");
            }
        }
    }

    public record Entry(String name, String url, String articleUrl, String qid) { }
    public record Member(String name, String qid, List<Entry> matches) { }
    public record Candidate(String name, String qid, List<EvidenceFragment> sources,
                            List<WikipediaMembershipDiscovery.Mention> mentions, List<Member> members) { }
    public record Review(String name, String url, String articleUrl, String qid, String reason) { }
    public record Result(String listUrl, List<Candidate> groups, List<Review> review, int entries) { }

    @FunctionalInterface interface PageReader { byte[] read(String url) throws Exception; }
    private record ListLink(String name, String url) { }
    private record CitedNames(EvidenceFragment passage, String names) { }

    private final Settings settings;
    private final PageReader pages;
    private final WikimediaEntityLookup identity;
    private final WikipediaMembershipDiscovery discovery;

    public LinkedListGroupDiscovery(Settings settings) {
        this(settings, CitedGroupDiscovery::readPage, new WikimediaEntityLookup(), new WikipediaMembershipDiscovery());
    }

    LinkedListGroupDiscovery(Settings settings, PageReader pages, WikimediaEntityLookup identity,
                             WikipediaMembershipDiscovery discovery) {
        this.settings = settings;
        this.pages = pages;
        this.identity = identity;
        this.discovery = discovery;
    }

    @Override public String purpose() { return "Preview groups from a linked list"; }
    @Override public String skeleton() { return "List → entry profiles → Wikipedia → group membership evidence"; }
    @Override public String queryType() { return "Web pages, Wikipedia and Wikidata"; }
    @Override public Map<String, String> parameters() {
        return Map.of("List URL", settings.listUrl(), "Entry link selector", settings.entryLinkSelector(),
                "Wikipedia link selector", settings.articleLinkSelector(), "Group instance of", settings.groups().groupType(),
                "Introduction link after phrase", String.join(" | ", settings.groups().phrases()),
                "Members sentence starts with", settings.memberSentenceStart(),
                "Additional cited list", settings.citedList() == null ? "" : settings.citedList().url());
    }

    @Override public Result execute(QueryContext context) throws Exception {
        var review = new ArrayList<Review>();
        var listing = context.step("Read links in the source list", "Web page", settings.listUrl(), Map.of(), step -> {
            var links = selectedLinks(page(settings.listUrl()), settings.entryLinkSelector());
            if (links.isEmpty() || links.size() > MAX_ENTRIES) {
                throw new IOException("The entry link selector must match between 1 and " + MAX_ENTRIES + " distinct links.");
            }
            step.summary(links.size() + " distinct links");
            return links;
        });
        var profiles = context.step("Read Wikipedia links in the entry profiles", "Web pages", settings.articleLinkSelector(),
                Map.of(), step -> {
                    var found = new LinkedHashMap<ListLink, String>();
                    for (var link : listing) {
                        context.cancellation().throwIfCancelled();
                        step.request(link.url());
                        try {
                            var articleLinks = selectedLinks(page(link.url()), settings.articleLinkSelector()).stream()
                                    .map(ListLink::url).filter(url -> articleTitle(url) != null).distinct().toList();
                            if (articleLinks.size() == 1) found.put(link, articleLinks.getFirst());
                            else review.add(new Review(link.name(), link.url(), "", null, articleLinks.isEmpty()
                                    ? "The entry has no Wikipedia article link matching the selector."
                                    : "The entry has several Wikipedia article links matching the selector."));
                        } catch (CancellationException | InterruptedException stopped) {
                            throw stopped;
                        } catch (Exception failure) {
                            review.add(new Review(link.name(), link.url(), "", null, "Could not read the entry profile. " + failure.getMessage()));
                        }
                    }
                    String summary = found.size() + " of " + listing.size() + " entries had one Wikipedia article link";
                    if (found.size() < listing.size()) step.partial(summary);
                    else step.summary(summary);
                    return found;
                });
        var resolved = identity.qidsByWikipediaTitles(profiles.values().stream()
                .map(LinkedListGroupDiscovery::articleTitle).toList()).execute(context);
        var entries = new LinkedHashMap<String, List<Entry>>();
        var population = new LinkedHashMap<String, WikidataDynamicObject>();
        profiles.forEach((link, articleUrl) -> {
            String title = articleTitle(articleUrl);
            String qid = resolved.get(title);
            if (qid == null) {
                review.add(new Review(link.name(), link.url(), articleUrl, null, "The article did not resolve to a Wikidata item."));
                return;
            }
            entries.computeIfAbsent(qid, key -> new ArrayList<>()).add(new Entry(link.name(), link.url(), articleUrl, qid));
            population.computeIfAbsent(qid, key -> {
                var item = new WikidataDynamicObject(qid, link.name());
                item.enwikiTitle(title);
                return item;
            });
        });

        var scan = discovery.groups(List.copyOf(population.values()), settings.groups()).execute(context);
        scan.problems().forEach(problem -> review.add(new Review(problem.subject(), "", wikipediaUrl(problem.articleTitle()),
                problem.wikidataId(), problem.detail())));
        var groups = new ArrayList<Candidate>();
        for (var group : scan.groups()) {
            context.cancellation().throwIfCancelled();
            try {
                var passages = discovery.members(group, settings.memberSentenceStart()).execute(context);
                var sources = passages.stream().map(WikipediaMembershipDiscovery.Passage::evidence).toList();
                if (passages.isEmpty()) {
                    review.add(new Review(group.name(), "", wikipediaUrl(group.articleTitle()), group.qid(),
                            "No linked members sentence matched the configured start."));
                    continue;
                }
                long distinctLists = passages.stream().map(passage -> passage.members().stream()
                        .map(member -> Objects.requireNonNullElse(member.qid(), member.title())).collect(Collectors.toSet()))
                        .distinct().count();
                if (distinctLists > 1) {
                    review.add(new Review(group.name(), "", wikipediaUrl(group.articleTitle()), group.qid(),
                            "Several different lists matched the members sentence. Review the cited passages."));
                    groups.add(new Candidate(group.name(), group.qid(), sources, group.mentions(), List.of()));
                    continue;
                }
                var distinctMembers = new LinkedHashMap<String, Member>();
                for (var passage : passages) for (var member : passage.members()) {
                    distinctMembers.putIfAbsent(Objects.requireNonNullElse(member.qid(), member.title()),
                            member(member.label(), member.qid(), entries));
                    if (member.qid() == null) review.add(new Review(member.label(), "", wikipediaUrl(member.title()), null,
                            "A name in the group’s member list has no Wikidata identity."));
                }
                groups.add(new Candidate(group.name(), group.qid(), sources, group.mentions(),
                        List.copyOf(distinctMembers.values())));
            } catch (CancellationException | InterruptedException stopped) {
                throw stopped;
            } catch (Exception failure) {
                review.add(new Review(group.name(), "", wikipediaUrl(group.articleTitle()), group.qid(), failure.getMessage()));
            }
        }
        if (settings.citedList() != null) {
            var citation = settings.citedList();
            try {
                groups.add(readCitedList(citation, entries, review, context));
            } catch (CancellationException | InterruptedException stopped) {
                throw stopped;
            } catch (Exception failure) {
                review.add(new Review(citation.group(), citation.url(), "", null, failure.getMessage()));
            }
        }
        var matched = groups.stream().flatMap(group -> group.members().stream()).flatMap(member -> member.matches().stream())
                .map(Entry::url).collect(Collectors.toSet());
        entries.values().stream().flatMap(List::stream).filter(entry -> !matched.contains(entry.url())).forEach(entry ->
                review.add(new Review(entry.name(), entry.url(), entry.articleUrl(), entry.qid(),
                        "None of the cited member lists include this entry.")));
        return new Result(settings.listUrl(), List.copyOf(groups), List.copyOf(review), listing.size());
    }

    @Override public int rowCount(Result result) { return result.groups().size() + result.review().size(); }
    @Override public String summary(Result result) {
        return result.groups().size() + " group candidates · " + result.entries() + " list entries checked · "
                + result.review().size() + " items for review";
    }

    private Candidate readCitedList(CitedList citation, Map<String, List<Entry>> entries, List<Review> review,
                                    QueryContext context) throws Exception {
        var cited = context.step("Read the additional cited list", "Web page", citation.url(), Map.of(
                "Group", citation.group(), "Text before names", citation.beforeNames(), "Text after names", citation.afterNames()), step -> {
                    var matches = new ArrayList<CitedNames>();
                    for (var passage : CitedGroupDiscovery.paragraphs(citation.url(), pages.read(citation.url()))) {
                        var text = passage.excerpt();
                        int from = text.indexOf(citation.beforeNames());
                        if (from < 0) continue;
                        int namesStart = from + citation.beforeNames().length();
                        int to = text.indexOf(citation.afterNames(), namesStart);
                        if (to > namesStart) matches.add(new CitedNames(passage, text.substring(namesStart, to)));
                    }
                    if (matches.size() != 1) throw new IOException("The delimiters must identify one member list in the cited page.");
                    step.summary("Found one member list");
                    return matches.getFirst();
                });
        var names = Arrays.stream(cited.names().split("\\s*,\\s*(?:and\\s+)?|\\s+and\\s+"))
                .map(String::strip).filter(name -> !name.isBlank()).distinct().toList();
        if (names.isEmpty() || names.size() > MAX_ENTRIES) throw new IOException("The cited list must name between 1 and " + MAX_ENTRIES + " members.");
        var ids = identity.qidsByWikipediaTitles(names).execute(context);
        var members = new ArrayList<Member>();
        for (var name : names) {
            String qid = ids.get(name);
            if (qid == null) review.add(new Review(name, citation.url(), "", null, "A name in the cited list could not be resolved by Wikipedia title."));
            members.add(member(name, qid, entries));
        }
        return new Candidate(citation.group(), null, List.of(cited.passage()), List.of(), List.copyOf(members));
    }

    private static Member member(String name, String qid, Map<String, List<Entry>> entries) {
        return new Member(name, qid, qid == null ? List.of() : List.copyOf(entries.getOrDefault(qid, List.of())));
    }

    private Document page(String url) throws Exception {
        return Jsoup.parse(new ByteArrayInputStream(pages.read(url)), null, url);
    }

    private static List<ListLink> selectedLinks(Document page, String selector) {
        var links = new LinkedHashMap<String, ListLink>();
        for (var element : page.select(selector)) {
            if (!element.is("a[href]")) continue;
            String url = element.absUrl("href");
            if (element.text().isBlank() || !PublicationSearch.https(url)) continue;
            links.putIfAbsent(url, new ListLink(element.text(), url));
        }
        return List.copyOf(links.values());
    }

    private static String articleTitle(String url) {
        URI link = URI.create(url);
        String path = link.getPath();
        if (!ARTICLE_HOST.equalsIgnoreCase(link.getHost()) || !path.startsWith("/wiki/") || path.length() <= 6
                || link.getRawQuery() != null || path.substring(6).contains(":")) return null;
        return path.substring(6).replace('_', ' ');
    }

    private static String wikipediaUrl(String title) {
        return title.isBlank() ? "" : "https://" + ARTICLE_HOST + "/wiki/"
                + java.net.URLEncoder.encode(title.replace(' ', '_'), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** jsoup reports a malformed selector as an IllegalStateException; the form reports it like any other input. */
    private static void requireSelector(String name, String selector, String url) {
        if (selector.isBlank()) throw new IllegalArgumentException("Enter the " + name + ".");
        try {
            Selector.select(selector, new Document(url));
        } catch (Selector.SelectorParseException invalid) {
            throw new IllegalArgumentException(name + " is not a valid CSS selector: " + invalid.getMessage());
        }
    }

    private static void requireHttps(String url) {
        if (!PublicationSearch.https(url)) throw new IllegalArgumentException("Enter an HTTPS source page URL.");
    }

}
