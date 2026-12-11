package domain.datasource.wikipedia;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaArticle.ArticleLink;
import domain.enrichment.WikimediaEntityLookup;
import domain.enrichment.WikimediaEntityLookup.EntityRecord;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.provenance.SourceIdentities;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.group.ViewableGroup;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Compare authored list entries with saved group membership, without admitting new cards. */
public final class WikipediaPairPreviewQuery implements Query<WikipediaPairPreviewQuery.Result> {
    public static final String MYTHOLOGICAL_PAIRS = "List of mythological pairs";
    private static final String PERMANENT_LINK = "https://en.wikipedia.org/wiki/Special:PermanentLink/";

    public enum Outcome { MISSING, SAVED, REVIEW, DUPLICATE, ACCEPTED }

    public record Selection(String title, List<String> contextLinks) {
        public Selection {
            title = articleTitle(title);
            contextLinks = contextLinks.stream().map(String::strip).filter(link -> !link.isBlank()).distinct().toList();
        }
    }

    /** Reopen exactly the saved model, snapshot and curation for the comparison baseline. */
    public record SavedProject(File snapshot, File model, DomainStorage storage) { }

    public record Pair(String caption, String section, List<Viewable> members, Outcome outcome,
            String explanation, List<ArticleLink> links) {
        public Pair {
            members = List.copyOf(members);
            links = List.copyOf(links);
        }

        Pair withOutcome(Outcome outcome, String explanation) {
            return new Pair(caption, section, members, outcome, explanation, links);
        }
    }

    public record Result(String sourceUrl, List<Pair> pairs) {
        public Result { pairs = List.copyOf(pairs); }

        public boolean hasRevision() {
            return sourceUrl.startsWith(PERMANENT_LINK)
                    && sourceUrl.substring(PERMANENT_LINK.length()).matches("[0-9]+");
        }

        public long count(Outcome outcome) {
            return pairs.stream().filter(pair -> pair.outcome() == outcome).count();
        }
    }

    private record Entry(String caption, String section, List<ArticleLink> links) { }
    private record SavedGroup(String name, Set<String> qids, boolean identifiedMembers) { }
    private record SavedGroups(Map<String, List<SavedGroup>> byQid, Map<Set<String>, List<SavedGroup>> byMembers) { }

    private final Selection selection;
    private final String memberClass;
    private final List<Viewable> cards;
    private final SavedProject saved;

    public WikipediaPairPreviewQuery(Selection selection, String memberClass,
            List<Viewable> cards, SavedProject saved) {
        this.selection = selection;
        this.memberClass = memberClass;
        this.cards = List.copyOf(cards);
        this.saved = saved;
    }

    @Override public String purpose() { return "Preview pairs from a Wikipedia list"; }
    @Override public String skeleton() { return "Article list items → linked identities → saved group membership"; }
    @Override public String description() { return "Read-only comparison with the saved groups."; }
    @Override public Map<String, String> parameters() {
        return Map.of("Wikipedia article", selection.title(), "Member class", memberClass,
                "Context links", String.join(", ", selection.contextLinks()), "Loaded cards", String.valueOf(cards.size()));
    }

    @Override public Result execute(QueryContext context) throws Exception {
        var client = context.optional(WikipediaArticleClient.class);
        if (client == null) client = new WikipediaArticleClient();
        var lookup = context.optional(WikimediaEntityLookup.class);
        if (lookup == null) lookup = new WikimediaEntityLookup();
        var page = client.structuredByTitle(selection.title()).execute(context);
        if (page == null || page.article().structuredArticle() == null) {
            throw new IllegalArgumentException("Wikipedia could not supply a structured article for " + selection.title());
        }
        var article = page.article().structuredArticle();
        var entries = entries(article, selection.contextLinks());
        var resolver = new WikipediaLinkedReferenceResolver(cards);
        var titles = entries.stream().flatMap(entry -> entry.links().stream()).map(ArticleLink::targetTitle)
                .distinct().toList();
        var qids = lookup.qidsByWikipediaTitles(titles).execute(context);
        var baseline = DomainCatalog.open(saved.snapshot(), saved.model(), saved.storage());
        var groups = savedGroups(baseline, memberClass);
        var unknown = titles.stream().map(qids::get).filter(qid -> qid != null && !groups.byQid().containsKey(qid)
                && resolver.candidates(qid).isEmpty()).distinct().toList();
        var records = new LinkedHashMap<String, EntityRecord>();
        for (int start = 0; start < unknown.size(); start += 50) {
            records.putAll(lookup.byQids(unknown.subList(start, Math.min(start + 50, unknown.size()))).execute(context));
        }
        return compare(article, entries, resolver, groups, qids, records);
    }

    @Override public int rowCount(Result result) { return result.pairs().size(); }

    @Override public String summary(Result result) {
        return result.pairs().size() + " list entries · " + result.count(Outcome.MISSING) + " missing pairs · "
                + result.count(Outcome.SAVED) + " already saved · " + result.count(Outcome.REVIEW)
                + " need review · " + result.count(Outcome.DUPLICATE) + " repeats";
    }

    static Result compare(WikipediaArticle article, List<String> contextLinks, String memberClass,
            List<Viewable> loaded, DomainModel saved, Map<String, String> titleQids, Map<String, EntityRecord> records) {
        return compare(article, entries(article, contextLinks), new WikipediaLinkedReferenceResolver(loaded),
                savedGroups(saved, memberClass), titleQids, records);
    }

    private static Result compare(WikipediaArticle article, List<Entry> entries,
            WikipediaLinkedReferenceResolver resolver, SavedGroups groups,
            Map<String, String> titleQids, Map<String, EntityRecord> records) {
        var seen = new LinkedHashMap<Set<String>, String>();
        List<Pair> pairs = new ArrayList<>();
        for (var entry : entries) {
            var candidates = new LinkedHashSet<Viewable>();
            var memberIds = new LinkedHashSet<String>();
            List<String> problems = new ArrayList<>();
            ArticleLink single = entry.links().size() == 1 ? entry.links().getFirst() : null;
            String shared = single == null ? null : titleQids.get(single.targetTitle());
            String retained = single == null ? null : retainedQid(resolver, single);
            if (retained != null && !retained.equals(shared)) shared = null;
            List<SavedGroup> namedGroups = shared == null ? List.of() : groups.byQid().getOrDefault(shared, List.of());
            if (!namedGroups.isEmpty()) {
                var memberSets = namedGroups.stream().map(SavedGroup::qids).distinct().toList();
                var ids = memberSets.getFirst();
                if (memberSets.size() != 1 || ids.size() != 2 || namedGroups.stream().anyMatch(group -> !group.identifiedMembers())) {
                    problems.add("The linked saved group does not identify a single pair of members.");
                    namedGroups.forEach(group -> group.qids().forEach(qid -> candidates.addAll(resolver.candidates(qid))));
                } else {
                    ids.forEach(qid -> addMember(qid, "Saved member", resolver, candidates, memberIds, problems));
                }
            } else if (shared != null && entry.caption().equalsIgnoreCase(entry.links().getFirst().text())
                    && records.containsKey(shared)
                    && resolver.candidates(shared).isEmpty()
                    && records.get(shared).entityQids("P527").stream().distinct().count() == 2) {
                records.get(shared).entityQids("P527").stream().distinct()
                        .forEach(qid -> addMember(qid, "Listed member", resolver, candidates, memberIds, problems));
            } else {
                for (var link : entry.links()) {
                    String qid = titleQids.get(link.targetTitle());
                    String savedQid = retainedQid(resolver, link);
                    if (qid != null && savedQid != null && !qid.equals(savedQid)) {
                        candidates.addAll(resolver.candidates(savedQid));
                        candidates.addAll(resolver.candidates(qid));
                        problems.add(link.text() + " has conflicting saved and current article targets.");
                        continue;
                    }
                    if (qid == null) qid = savedQid;
                    var record = qid == null ? null : records.get(qid);
                    if (record != null && resolver.candidates(qid).isEmpty() && !record.entityQids("P527").isEmpty()) {
                        record.entityQids("P527").forEach(candidate -> candidates.addAll(resolver.candidates(candidate)));
                        problems.add(link.text() + " points to a page with several possible members.");
                    } else {
                        addMember(qid, link.text(), resolver, candidates, memberIds, problems);
                    }
                }
            }
            if (problems.isEmpty() && (memberIds.size() != 2 || candidates.size() != 2)) {
                problems.add("This list entry does not identify exactly two loaded members.");
            }
            Outcome outcome;
            String explanation;
            if (!problems.isEmpty()) {
                outcome = Outcome.REVIEW;
                explanation = String.join(" ", problems);
            } else {
                var ids = Set.copyOf(memberIds);
                String earlier = seen.putIfAbsent(ids, entry.caption());
                var existing = namedGroups.isEmpty() ? groups.byMembers().getOrDefault(ids, List.of()) : namedGroups;
                outcome = earlier != null ? Outcome.DUPLICATE : existing.isEmpty() ? Outcome.MISSING : Outcome.SAVED;
                explanation = switch (outcome) {
                    case DUPLICATE -> "Same two members as " + earlier + ".";
                    case SAVED -> "Saved group: " + String.join(", ", existing.stream().map(SavedGroup::name).distinct().toList());
                    case MISSING -> "Both members are loaded. No saved group has exactly these two members.";
                    case REVIEW, ACCEPTED -> throw new IllegalStateException();
                };
            }
            pairs.add(new Pair(entry.caption(), entry.section(), List.copyOf(candidates), outcome, explanation, entry.links()));
        }
        String revision = article.document().revision();
        String url = revision.matches("[0-9]+")
                ? PERMANENT_LINK + revision : article.document().url();
        return new Result(url, pairs);
    }

    private static String retainedQid(WikipediaLinkedReferenceResolver resolver, ArticleLink link) {
        return resolver.retainedQid(new WikipediaLinkedReferenceResolver.Link(
                link.text(), link.targetTitle(), link.start(), link.end()));
    }

    private static void addMember(String qid, String label, WikipediaLinkedReferenceResolver resolver,
            Set<Viewable> candidates, Set<String> ids, List<String> problems) {
        var matches = resolver.candidates(qid);
        candidates.addAll(matches);
        if (matches.size() == 1) ids.add(qid);
        else if (matches.isEmpty()) problems.add(label + " has no matching loaded card.");
        else problems.add(label + " matches more than one loaded card.");
    }

    private static SavedGroups savedGroups(DomainModel saved, String memberClass) {
        var byQid = new LinkedHashMap<String, List<SavedGroup>>();
        var byMembers = new LinkedHashMap<Set<String>, List<SavedGroup>>();
        Set<ViewableGroup<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<ViewableGroup<?>>();
        for (var binding : saved.groupRootBindings()) {
            if (saved.isSubclassOf(memberClass, binding.memberType())
                    || saved.isSubclassOf(binding.memberType(), memberClass)) {
                pending.addAll(binding.root().getChildren());
            }
        }
        while (!pending.isEmpty()) {
            var group = pending.removeFirst();
            if (!visited.add(group)) continue;
            pending.addAll(group.getChildren());
            // The type and facet headings aggregate several groups. Only their real children count.
            if (group.getRole() == ViewableGroup.Role.FACET
                    || group.getRole() == ViewableGroup.Role.UNIVERSE && group.getParent() == null
                            && group.getKeyRef() == null) continue;
            var members = group.getMembers();
            Set<String> ids = new LinkedHashSet<>();
            boolean identified = true;
            for (var member : members) {
                String qid = SourceIdentities.wikidataQid(member);
                if (qid == null || !saved.isInstanceOf(member, memberClass)) identified = false;
                else ids.add(qid);
            }
            var value = new SavedGroup(group.getDisplayName(), Set.copyOf(ids), identified);
            for (var record : ConfiguredGroups.sourceRecords(group)) {
                String qid = SourceIdentities.wikidataQid(record);
                if (qid != null) byQid.computeIfAbsent(qid, ignored -> new ArrayList<>()).add(value);
            }
            if (identified && ids.size() == 2) byMembers.computeIfAbsent(value.qids(), ignored -> new ArrayList<>()).add(value);
        }
        return new SavedGroups(byQid, byMembers);
    }

    static Set<Set<String>> existingPairs(DomainModel domain, String memberClass) {
        return Set.copyOf(savedGroups(domain, memberClass).byMembers().keySet());
    }

    private static List<Entry> entries(WikipediaArticle article, List<String> contexts) {
        Set<String> wanted = new LinkedHashSet<>();
        contexts.forEach(title -> wanted.add(titleKey(title)));
        List<Entry> entries = new ArrayList<>();
        for (var section : article.sections()) collect(section, "", wanted, entries);
        return List.copyOf(entries);
    }

    private static void collect(WikipediaArticle.Section section, String parent, Set<String> contexts, List<Entry> entries) {
        String path = parent.isEmpty() ? section.heading() : parent + " / " + section.heading();
        for (var block : section.blocks()) {
            if (block.list() == null || block.element().contains(".references")) continue;
            collect(block.list(), path, contexts, entries);
        }
        for (var child : section.sections()) collect(child, path, contexts, entries);
    }

    private static void collect(WikipediaArticle.ArticleList list, String section, Set<String> contexts, List<Entry> entries) {
        for (var item : list.items()) {
            int nestedStart = item.lists().stream().mapToInt(WikipediaArticle.ArticleList::start).min().orElse(item.end());
            List<ArticleLink> own = item.links().stream().filter(link -> link.end() <= nestedStart).toList();
            int tagStart = own.stream().filter(link -> contexts.contains(titleKey(link.targetTitle())))
                    .mapToInt(ArticleLink::start).min().orElse(nestedStart);
            if ((contexts.isEmpty() || tagStart != nestedStart) && !item.value().isBlank()) {
                int end = Math.min(item.value().length(), tagStart - item.start());
                String caption = item.value().substring(0, Math.max(0, end)).strip().replaceFirst("\\s*\\($", "");
                if (!caption.isBlank()) entries.add(new Entry(caption, section,
                        own.stream().filter(link -> link.end() <= tagStart).toList()));
            }
            for (var child : item.lists()) collect(child, section, contexts, entries);
        }
    }

    /** Link to a named section in the actual revision read, or to the article opening. */
    public static String sourceUrl(Result result, Pair pair) {
        if (pair.section().equals("Introduction")) return result.sourceUrl();
        int parent = pair.section().lastIndexOf(" / ");
        String heading = parent < 0 ? pair.section() : pair.section().substring(parent + 3);
        return result.sourceUrl() + '#' + URLEncoder.encode(heading.replace(' ', '_'), StandardCharsets.UTF_8);
    }

    private static String articleTitle(String text) {
        String value = text == null ? "" : text.strip();
        if (value.isBlank()) throw new IllegalArgumentException("Enter a Wikipedia list title or article URL.");
        if (!value.contains("://")) return value;
        URI uri = URI.create(value);
        String path = uri.getPath();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !"en.wikipedia.org".equalsIgnoreCase(uri.getHost())
                || path == null || !path.startsWith("/wiki/") || path.length() <= 6 || path.startsWith("/wiki/Special:")) {
            throw new IllegalArgumentException("Enter an English Wikipedia article URL or the list’s title.");
        }
        return path.substring(6).replace('_', ' ');
    }

    private static String titleKey(String title) { return title.replace('_', ' ').strip().toLowerCase(Locale.ROOT); }
}
