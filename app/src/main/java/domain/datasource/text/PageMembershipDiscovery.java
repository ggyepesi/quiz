package domain.datasource.text;

import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Group;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Member;
import domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.Passage;
import domain.enrichment.WikimediaEntityLookup;
import wikidata.WikidataIds;
import wikidata.api.WikidataApiClient.SearchResult;
import wikidata.query.core.WikidataAccess;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Turns names marked in source text into a read-only, cited group preview. */
public final class PageMembershipDiscovery {
    private static final Pattern MEMBER_LIST_SEPARATOR = Pattern.compile("[,;\r\n]+|\\s+(?:and|&)\\s+", Pattern.CASE_INSENSITIVE);
    public record Link(int start, int end, String url) { }
    public record TextBlock(EvidenceFragment evidence, List<Link> links) {
        public TextBlock { links = List.copyOf(links); }
        public String text() { return evidence.excerpt(); }
    }

    public record Page(SourceDocument document, List<TextBlock> blocks) {
        public Page { blocks = List.copyOf(blocks); }
    }

    public record Mark(TextBlock block, int start, int end) {
        public Mark {
            if (start < 0 || end <= start || end > block.text().length()
                    || block.text().substring(start, end).isBlank()) {
                throw new IllegalArgumentException("Select a name within one passage.");
            }
        }

        public String name() { return block.text().substring(start, end); }
        private String url() {
            return block.links().stream().filter(link -> start >= link.start() && end <= link.end())
                    .map(Link::url).findFirst().orElse("");
        }
    }

    /** Individual names read from one explicitly selected list. */
    public record MemberList(List<Mark> names) {
        public MemberList {
            names = List.copyOf(names);
            if (names.isEmpty()) throw new IllegalArgumentException("Select the names in the members list.");
        }

        public static MemberList fromSelection(List<Mark> ranges) {
            var names = new ArrayList<Mark>();
            for (var range : ranges) {
                var links = range.block().links().stream()
                        .filter(link -> link.start() < range.end() && link.end() > range.start()).toList();
                var separator = MEMBER_LIST_SEPARATOR.matcher(range.block().text()).region(range.start(), range.end());
                int start = range.start();
                while (separator.find()) {
                    if (links.stream().anyMatch(link -> link.start() < separator.end() && link.end() > separator.start())) continue;
                    addName(range.block(), start, separator.start(), links, names);
                    start = separator.end();
                }
                addName(range.block(), start, range.end(), links, names);
            }
            return new MemberList(names);
        }

        private static void addName(TextBlock block, int start, int end, List<Link> links, List<Mark> names) {
            String text = block.text().substring(start, end);
            if (text.isBlank()) return;
            int from = start + text.length() - text.stripLeading().length();
            int to = end - text.length() + text.stripTrailing().length();
            var covering = links.stream().filter(link -> link.start() < to && link.end() > from).toList();
            if (!covering.isEmpty() && (covering.size() != 1
                    || covering.getFirst().start() != from || covering.getFirst().end() != to)) {
                throw new IllegalArgumentException("Select complete names in the list and leave out the surrounding sentence.");
            }
            names.add(new Mark(block, from, to));
        }

        private String pattern() {
            String kind = names.stream().allMatch(name -> !name.url().isEmpty()) ? "Linked names" : "Separate names";
            return kind + " in the selected members list from “" + names.getFirst().name() + "” through “"
                    + names.getLast().name() + "”";
        }
    }

    public record Marks(Mark group, List<Mark> members, List<MemberList> memberLists) {
        public Marks {
            members = List.copyOf(members);
            memberLists = List.copyOf(memberLists);
        }

        public Marks(Mark group, List<Mark> members) {
            this(group, members, List.of());
        }
    }

    public record NameMatch(String name, boolean group, EvidenceFragment evidence, String qid,
                            List<SearchResult> candidates, String lookupError) {
        public NameMatch { candidates = List.copyOf(candidates); }
    }

    public record Preview(Group group, EvidenceFragment evidence, String pattern, List<Passage> passages,
                          List<NameMatch> nameMatches) {
        public Preview {
            passages = List.copyOf(passages);
            nameMatches = List.copyOf(nameMatches);
        }
    }

    private final WikipediaArticleClient wikipedia;
    private final WikimediaEntityLookup identity;

    public PageMembershipDiscovery() {
        this(new WikipediaArticleClient(), new WikimediaEntityLookup());
    }

    public PageMembershipDiscovery(WikipediaArticleClient wikipedia, WikimediaEntityLookup identity) {
        this.wikipedia = wikipedia;
        this.identity = identity;
    }

    public Query<Page> open(String url) {
        PageLinks.requireHttps(url);
        String title = LinkedListGroupDiscovery.articleTitle(url);
        return new Query<>() {
            @Override public String purpose() { return "Open page for group Discovery"; }
            @Override public String skeleton() { return "Page → selectable passages and links"; }
            @Override public String queryType() { return "Web page"; }
            @Override public Map<String, String> parameters() { return Map.of("Page URL", url); }
            @Override public int rowCount(Page result) { return result.blocks().size(); }
            @Override public Page execute(QueryContext context) throws Exception {
                if (title != null) {
                    return article(wikipedia.requiredStructuredArticle(WikipediaArticleClient.Site.WIKIPEDIA, title, context));
                }
                return context.step("Read web page", "Web page", url, Map.of(), step -> {
                    step.request(url);
                    var excerpts = CitedGroupDiscovery.paragraphs(url, CitedGroupDiscovery.readPage(url), true);
                    var document = excerpts.getFirst().document();
                    var blocks = new ArrayList<TextBlock>();
                    blocks.add(title(document));
                    excerpts.forEach(excerpt -> blocks.add(webBlock(excerpt)));
                    return new Page(document, blocks);
                });
            }
        };
    }

    private static Page article(WikipediaArticle article) {
        var blocks = new ArrayList<TextBlock>();
        blocks.add(title(article.document()));
        collect(article.document(), article.sections(), blocks);
        return new Page(article.document(), blocks);
    }

    private static TextBlock title(SourceDocument document) {
        String name = document.title();
        return new TextBlock(EvidenceFragment.excerpt(document, "Page title", name,
                List.of(new EvidenceFragment.Link(name, document.url()))),
                List.of(new Link(0, name.length(), document.url())));
    }

    private static void collect(SourceDocument document, List<WikipediaArticle.Section> sections, List<TextBlock> blocks) {
        for (var section : sections) {
            for (var block : section.blocks()) {
                var sentences = WikipediaSentenceLinks.sentences(block);
                if (sentences.isEmpty() && !block.value().isBlank()) {
                    blocks.add(articleBlock(document, section.heading(), block.value(), block.start(), block.links()));
                }
                for (var sentence : sentences) {
                    if (!sentence.text().isBlank()) blocks.add(articleBlock(document, section.heading(), sentence.text(),
                            sentence.startOffset(), sentence.links()));
                }
            }
            collect(document, section.sections(), blocks);
        }
    }

    private static TextBlock articleBlock(SourceDocument document, String section, String text, int start,
            List<WikipediaArticle.ArticleLink> sourceLinks) {
        var links = sourceLinks.stream().filter(link -> link.start() >= start && link.end() <= start + text.length())
                .toList();
        return new TextBlock(new EvidenceFragment(document, section, start, start + text.length(), text,
                links.stream().map(link -> new EvidenceFragment.Link(link.text(),
                        WikipediaArticleClient.pageUrl(link.targetTitle()))).toList()),
                links.stream().map(link -> new Link(link.start() - start, link.end() - start,
                        WikipediaArticleClient.pageUrl(link.targetTitle()))).toList());
    }

    private static TextBlock webBlock(EvidenceFragment evidence) {
        var links = new ArrayList<Link>();
        for (var link : evidence.links().stream().distinct().toList()) {
            int start = evidence.excerpt().indexOf(link.text());
            if (start >= 0 && start == evidence.excerpt().lastIndexOf(link.text())) {
                links.add(new Link(start, start + link.text().length(), link.url()));
            }
        }
        return new TextBlock(evidence, links);
    }

    public Query<Preview> preview(Marks marks, Function<String, String> savedGroup,
            Function<String, String> savedMember) {
        var selected = infer(marks);
        var group = marks.group();
        var names = new ArrayList<>(selected.members());
        names.addFirst(group);
        return new Query<>() {
            @Override public String purpose() { return "Preview group and members from marked names"; }
            @Override public String skeleton() { return "Marked names → cited matches"; }
            @Override public String queryType() { return "Wikipedia, Wikidata and saved cards"; }
            @Override public int rowCount(Preview result) {
                return 1 + result.passages().stream().mapToInt(passage -> passage.members().size()).sum();
            }
            @Override public Map<String, String> parameters() {
                return Map.of("Group", group.name(), "Page URL", group.block().evidence().document().url(),
                        "Pattern", selected.pattern());
            }
            @Override public Preview execute(QueryContext context) throws Exception {
                var titles = names.stream().map(mark -> LinkedListGroupDiscovery.articleTitle(mark.url()))
                        .filter(Objects::nonNull).distinct().toList();
                var ids = titles.isEmpty() ? Map.<String, String>of() : identity.qidsByWikipediaTitles(titles).execute(context);
                var searches = new LinkedHashMap<String, NameSearch>();
                for (var mark : names) {
                    if (LinkedListGroupDiscovery.articleTitle(mark.url()) == null && linkedQid(mark) == null
                            && !searches.containsKey(mark.name())) {
                        searches.put(mark.name(), search(mark.name(), context));
                    }
                }
                var matches = new ArrayList<NameMatch>();
                String groupId = identity(group, true, ids, searches, savedGroup, matches);
                String groupTitle = LinkedListGroupDiscovery.articleTitle(group.url());
                var passages = new LinkedHashMap<TextBlock, List<Member>>();
                for (var mark : selected.members()) {
                    String qid = identity(mark, false, ids, searches, savedMember, matches);
                    if (groupId != null && groupId.equals(qid)) continue;
                    passages.computeIfAbsent(mark.block(), ignored -> new ArrayList<>()).add(
                            new Member(qid, mark.name(), mark.name(), mark.start()));
                }
                var result = passages.entrySet().stream().map(entry -> new Passage(entry.getKey().evidence(), "",
                        entry.getValue().stream().distinct().toList())).toList();
                return new Preview(new Group(groupId, group.name(), groupTitle == null ? "" : groupTitle, List.of()),
                        group.block().evidence(), selected.pattern(), result, matches);
            }
        };
    }

    private record NameSearch(List<SearchResult> candidates, String error) { }

    private static NameSearch search(String name, QueryContext context) throws InterruptedException {
        context.cancellation().throwIfCancelled();
        try {
            var candidates = context.step("Search Wikidata for " + name, "Wikidata API", "Item label or alias",
                    Map.of("Name", name), step -> WikidataAccess.api(context).searchEntities(name, 50).stream()
                            .filter(candidate -> WikidataIds.isQid(candidate.qid())).toList());
            return new NameSearch(candidates, "");
        } catch (InterruptedException | CancellationException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            context.cancellation().throwIfCancelled();
            return new NameSearch(List.of(), Objects.toString(failure.getMessage(), "Wikidata could not be reached."));
        }
    }

    private static String identity(Mark mark, boolean group, Map<String, String> ids,
            Map<String, NameSearch> searches, Function<String, String> saved, List<NameMatch> matches) {
        String title = LinkedListGroupDiscovery.articleTitle(mark.url());
        if (title != null) return ids.get(title);
        String linked = linkedQid(mark);
        if (linked != null) return linked;
        var lookup = searches.get(mark.name());
        String savedId = saved.apply(mark.name());
        var exact = new java.util.LinkedHashSet<String>();
        var candidates = new LinkedHashMap<String, SearchResult>();
        for (var candidate : lookup.candidates()) {
            candidates.putIfAbsent(candidate.qid(), candidate);
            if (mark.name().equalsIgnoreCase(candidate.label()) || mark.name().equalsIgnoreCase(candidate.matchedText())) {
                exact.add(candidate.qid());
            }
        }
        if (WikidataIds.isQid(savedId)) {
            candidates.putIfAbsent(savedId, new SearchResult(savedId, mark.name(), "Saved card", ""));
        }
        // Search results are review candidates only. A name is identified by the one saved card that bears it,
        // and another exact Wikidata match leaves even that name for review.
        exact.remove(savedId);
        String qid = WikidataIds.isQid(savedId) && lookup.error().isEmpty() && exact.isEmpty() ? savedId : null;
        matches.add(new NameMatch(mark.name(), group, mark.block().evidence(), qid,
                List.copyOf(candidates.values()), lookup.error()));
        return qid;
    }

    private static String linkedQid(Mark mark) {
        if (!mark.url().isEmpty()) {
            URI source = URI.create(mark.url());
            if ("www.wikidata.org".equalsIgnoreCase(source.getHost()) && source.getPath().startsWith("/wiki/")) {
                String id = source.getPath().substring("/wiki/".length());
                if (WikidataIds.isQid(id)) return id;
            }
        }
        return null;
    }

    private record Inferred(String pattern, List<Mark> members) { }

    private static Inferred infer(Marks marks) {
        var individuals = inferIndividuals(marks.members());
        if (marks.memberLists().isEmpty()) return individuals;
        var patterns = new ArrayList<String>();
        var found = new ArrayList<>(individuals.members());
        if (!found.isEmpty()) patterns.add(individuals.pattern());
        for (var list : marks.memberLists()) {
            patterns.add(list.pattern());
            found.addAll(list.names());
        }
        return new Inferred(String.join("\n", patterns), found.stream()
                .filter(name -> !name.equals(marks.group())).distinct().toList());
    }

    private static Inferred inferIndividuals(List<Mark> markedNames) {
        var members = markedNames.stream().distinct().toList();
        if (members.isEmpty()) return new Inferred("Marked group name", members);
        var first = members.getFirst();
        if (members.size() > 1 && members.stream().allMatch(mark -> mark.block() == first.block() && !mark.url().isEmpty())) {
            int start = members.stream().mapToInt(Mark::start).min().orElseThrow();
            int end = members.stream().mapToInt(Mark::end).max().orElseThrow();
            var between = first.block().links().stream().filter(link -> link.start() >= start && link.end() <= end)
                    .map(link -> new Mark(first.block(), link.start(), link.end())).toList();
            if (between.containsAll(members) && consecutive(between)) {
                return new Inferred("Linked names from “" + between.getFirst().name() + "” through “"
                        + between.getLast().name() + "” in the same passage", between);
            }
        }
        return new Inferred("Names marked in the source passages", members);
    }

    private static boolean consecutive(List<Mark> names) {
        for (int i = 1; i < names.size(); i++) {
            var before = names.get(i - 1);
            var after = names.get(i);
            if (after.start() < before.end()
                    || !before.block().text().substring(before.end(), after.start()).matches("(?i)[\\s,;]*(?:and\\s+)?")) {
                return false;
            }
        }
        return true;
    }
}
