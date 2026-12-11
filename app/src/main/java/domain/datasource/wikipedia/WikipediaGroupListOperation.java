package domain.datasource.wikipedia;

import domain.datasource.SourceRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaArticle.ArticleLink;
import domain.enrichment.WikimediaEntityLookup;
import domain.enrichment.WikimediaEntityLookup.EntityRecord;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import objectview.Viewable;
import wikidata.WikidataIds;
import wikipedia.WikipediaArticleClient;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** A structured list supplies groups of existing members, with uncertainty retained for review. */
public final class WikipediaGroupListOperation implements DatasourceOperation {
    public static final String ID = "article-list-groups";
    public static final String ARTICLE = "article";
    public static final String SECTIONS = "sections";
    public static final String CONTEXT_LINKS = "contextLinks";
    public static final String MEMBER_PROPERTY = "memberProperty";
    public static final String MEMBERS_PER_ENTRY = "membersPerEntry";
    private static final String PERMANENT_LINK = "https://en.wikipedia.org/wiki/Special:PermanentLink/";

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Groups from a Wikipedia list"; }
    @Override public BindingScope scope() { return BindingScope.GROUP_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() {
        return List.of(text(ARTICLE, "English Wikipedia article", true, "Article title or Wikipedia URL."),
                text(SECTIONS, "Section paths", false, "Separate paths with commas. Use / between nested headings."),
                text(CONTEXT_LINKS, "Entry tags", false, "Comma-separated link titles, such as Greek mythology."),
                new ParameterDescriptor(MEMBER_PROPERTY, "Linked group’s Wikidata member property",
                        ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                        "Follow this property when the entry links to one article about the group."),
                new ParameterDescriptor(MEMBERS_PER_ENTRY, "Members per entry", ParameterDescriptor.Kind.INTEGER,
                        false, "", List.of(), "An optional expected number of distinct members.")
                        .withBlankValueLabel("Any"));
    }

    private static ParameterDescriptor text(String key, String label, boolean required, String help) {
        return new ParameterDescriptor(key, label, ParameterDescriptor.Kind.TEXT, required, "", List.of(), help);
    }

    @Override public SourceValueSchema outputSchema() { return SourceValueSchema.collection(SourceValueKind.GROUP); }
    @Override public String contributionInput(SourceBinding binding) { return binding.recipe().parameter(ARTICLE); }
    @Override public ContributionMethod contributionMethod() {
        return new ContributionMethod(displayName(), "Reads structured list entries and links existing members. Unclear entries wait for review.");
    }

    @Override public PreparedSourceOperation prepare(SourceBinding binding) {
        return new PreparedSourceOperation(binding.recipe().providerId(), displayName(),
                PreparedSourceOperation.Execution.ACQUIRE, displayName(), binding.recipe().parameters(), null);
    }

    private record Settings(String article, List<String> sections, List<String> tags, String property, Integer count) { }
    private record Entry(String caption, String section, List<ArticleLink> links) { }

    public record ListEntry(String caption, String section, String groupQid, SourceRef source,
                            List<Viewable> members, List<String> linkedArticles, List<String> problems,
                            Map<String, List<String>> identities) {
        public boolean awaitingReview() { return !problems.isEmpty(); }
    }
    public record Group(String id, List<ListEntry> entries) {
        public ListEntry first() { return entries.getFirst(); }

        public List<Viewable> matchedMembers() {
            return entries.stream().flatMap(entry -> entry.members().stream()).distinct().toList();
        }

        public List<String> linkedArticles() {
            return entries.stream().flatMap(entry -> entry.linkedArticles().stream()).distinct().toList();
        }

        public String reviewReason() {
            var first = first();
            boolean conflict = entries.stream().skip(1).anyMatch(other ->
                    other.awaitingReview() != first.awaitingReview()
                            || !Set.copyOf(other.members()).equals(Set.copyOf(first.members())));
            String details = conflict ? "Several list entries make different claims about this group. " : "";
            return (details + entries.stream().flatMap(entry -> entry.problems().stream()).distinct()
                    .collect(Collectors.joining(" "))).strip();
        }
    }

    public record Reading(List<Group> groups) { }

    public void validate(SourceRecipe recipe) { settings(recipe); }

    public Integer membersPerEntry(SourceRecipe recipe) { return settings(recipe).count(); }

    private static Settings settings(SourceRecipe recipe) {
        var property = recipe.parameter(MEMBER_PROPERTY).strip();
        if (!property.isBlank() && !WikidataIds.isPid(property)) {
            throw new IllegalArgumentException("Choose a Wikidata member property.");
        }
        var count = recipe.parameter(MEMBERS_PER_ENTRY).strip();
        if (!count.isBlank() && !count.matches("[1-9][0-9]{0,8}")) {
            throw new IllegalArgumentException("Members per entry must be a positive whole number.");
        }
        return new Settings(articleTitle(recipe.parameter(ARTICLE)), terms(recipe.parameter(SECTIONS)),
                terms(recipe.parameter(CONTEXT_LINKS)), property, count.isBlank() ? null : Integer.valueOf(count));
    }

    private static List<String> terms(String text) {
        return Arrays.stream(text.split(",")).map(String::strip).filter(value -> !value.isBlank()).distinct().toList();
    }

    public Query<Reading> query(SourceRecipe recipe, List<? extends Viewable> cards) {
        var settings = settings(recipe);
        var members = List.copyOf(cards);
        return new Query<>() {
            @Override public String purpose() { return displayName(); }
            @Override public String description() { return contributionMethod().how(); }
            @Override public String skeleton() { return "Wikipedia list entries → loaded members"; }
            @Override public Map<String, String> parameters() { return Map.of("Article", settings.article()); }
            @Override public Reading execute(QueryContext context) throws Exception { return read(settings, members, context); }
            @Override public int rowCount(Reading reading) { return reading.groups().size(); }
        };
    }

    private static Reading read(Settings settings, List<? extends Viewable> cards, QueryContext context) throws Exception {
        var client = context.optional(WikipediaArticleClient.class);
        if (client == null) client = new WikipediaArticleClient();
        var lookup = context.optional(WikimediaEntityLookup.class);
        if (lookup == null) lookup = new WikimediaEntityLookup();
        var page = client.structuredByTitle(settings.article()).execute(context);
        if (page == null || page.article().structuredArticle() == null) {
            throw new IOException("Wikipedia could not supply a structured article for " + settings.article());
        }
        var article = page.article().structuredArticle();
        String revision = article.document().revision();
        if (!revision.matches("[0-9]+")) throw new IOException("Wikipedia did not supply the revision of " + settings.article());
        var entries = entries(article, settings.tags()).stream()
                .filter(entry -> settings.sections().isEmpty() || settings.sections().contains(entry.section())).toList();
        var resolver = new WikipediaLinkedReferenceResolver(cards);
        var titles = entries.stream().flatMap(entry -> entry.links().stream()).map(ArticleLink::targetTitle).distinct().toList();
        var qids = lookup.qidsByWikipediaTitles(titles).execute(context);
        var unknown = settings.property().isBlank() ? List.<String>of() : entries.stream()
                .filter(WikipediaGroupListOperation::wholeEntryLink)
                .map(entry -> qids.get(entry.links().getFirst().targetTitle()))
                .filter(qid -> qid != null && resolver.candidates(qid).isEmpty()).distinct().toList();
        var records = new LinkedHashMap<String, EntityRecord>();
        for (int start = 0; start < unknown.size(); start += 50) {
            records.putAll(lookup.byQids(unknown.subList(start, Math.min(start + 50, unknown.size()))).execute(context));
        }
        var groups = entries.stream().map(entry -> resolve(settings, entry,
                page.article().title(), revision, resolver, qids, records)).collect(Collectors.groupingBy(
                        entry -> groupId(article.document().documentId(), entry), LinkedHashMap::new, Collectors.toList()));
        return new Reading(groups.entrySet().stream()
                .map(group -> new Group(group.getKey(), List.copyOf(group.getValue()))).toList());
    }

    private static String groupId(String article, ListEntry entry) {
        if (!entry.groupQid().isBlank()) return entry.groupQid();
        return "text:" + UUID.nameUUIDFromBytes(String.join("\n", article, entry.section(), entry.caption())
                .getBytes(StandardCharsets.UTF_8));
    }

    private static boolean wholeEntryLink(Entry entry) {
        return entry.links().size() == 1 && entry.caption().equalsIgnoreCase(entry.links().getFirst().text());
    }

    private static ListEntry resolve(Settings settings, Entry entry, String article, String revision,
                                    WikipediaLinkedReferenceResolver resolver, Map<String, String> titleQids,
                                    Map<String, EntityRecord> records) {
        var candidates = new LinkedHashSet<Viewable>();
        var memberIds = new LinkedHashSet<String>();
        var problems = new ArrayList<String>();
        var identities = new LinkedHashMap<String, List<String>>();
        String groupQid = "";
        for (var link : entry.links()) {
            String qid = titleQids.get(link.targetTitle());
            String retained = retainedQid(resolver, link);
            identities.put(link.targetTitle(), List.of(qid == null ? "" : qid, retained == null ? "" : retained));
            if (qid != null && retained != null && !qid.equals(retained)) {
                candidates.addAll(resolver.candidates(qid));
                candidates.addAll(resolver.candidates(retained));
                problems.add(link.text() + " has conflicting saved and current article targets.");
                continue;
            }
            if (qid == null) qid = retained;
            if (wholeEntryLink(entry) && resolver.candidates(qid).isEmpty()) {
                var record = qid == null ? null : records.get(qid);
                var listed = record == null || settings.property().isBlank()
                        ? List.<String>of() : record.entityQids(settings.property()).stream().distinct().toList();
                if (qid != null) groupQid = qid;
                identities.put("member property", List.of(settings.property()));
                identities.put("listed members", listed);
                if (listed.isEmpty()) {
                    problems.add(settings.property().isBlank() ? "The entry links to one article and has no configured member property."
                            : "The linked article did not identify members through the configured Wikidata property.");
                } else {
                    listed.forEach(id -> addMember(id, "A member listed in Wikidata", resolver, candidates, memberIds, problems));
                }
            } else {
                addMember(qid, link.text(), resolver, candidates, memberIds, problems);
            }
        }
        if (settings.count() != null && memberIds.size() != settings.count()) {
            problems.add("Expected " + settings.count() + " distinct members. Found " + memberIds.size() + ".");
        } else if (memberIds.isEmpty() && problems.isEmpty()) {
            problems.add("This list entry does not identify any loaded members.");
        }
        String source = PERMANENT_LINK + revision;
        if (!entry.section().equals("Introduction")) {
            int parent = entry.section().lastIndexOf(" / ");
            String heading = parent < 0 ? entry.section() : entry.section().substring(parent + 3);
            source += '#' + URLEncoder.encode(heading.replace(' ', '_'), StandardCharsets.UTF_8);
        }
        return new ListEntry(entry.caption(), entry.section(), groupQid, new SourceRef("Wikipedia", article, source),
                List.copyOf(candidates), entry.links().stream().map(ArticleLink::targetTitle).distinct().toList(),
                List.copyOf(problems), java.util.Collections.unmodifiableMap(identities));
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

    public static String articleTitle(String text) {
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
