package domain.datasource.wikipedia.discovery;

import batch.BatchCheckpointStore;
import batch.BatchExecutor;
import batch.BatchPolicy;
import domain.curation.ReviewedAdmission;
import domain.curation.ValueSource;
import domain.datasource.EntityRef;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.enrichment.WikimediaEntityLookup;
import domain.membership.CorroboratedMembership.Identity;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import wikidata.WikidataBatchFailureClassifier;
import wikidata.WikidataIds;
import wikidata.api.FactDemand;
import wikidata.api.WikidataApiClient;
import wikidata.explore.query.logical.StepGenerationLog;
import wikipedia.WikipediaArticleClient;
import wikipedia.WikipediaIntroductions;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Two explicit, read-only steps over a bounded population and one selected source article. */
public final class WikipediaMembershipDiscovery {
    private static final String INSTANCE_OF = "P31";
    private static final Pattern MEMBER_SEPARATOR = Pattern.compile(
            "(?i)\\s*(?:\\((?:c\\.\\s*)?\\d{3,4}(?:\\s*[-–—]\\s*(?:c\\.\\s*)?\\d{3,4})?\\)\\s*)?"
                    + "[\\s,;]*(?:and\\s+)?");
    private final Map<String, WikipediaIntroductions.Introduction> introductions = new HashMap<>();
    private final Map<String, WikipediaArticle> articles = new HashMap<>();
    private final WikipediaArticleClient reader;
    private final WikimediaEntityLookup identity;
    private final WikipediaIntroductions.Fetcher introductionFetcher;

    public WikipediaMembershipDiscovery() {
        this(new WikipediaArticleClient(), new WikimediaEntityLookup(), WikipediaIntroductions::fetchRemote);
    }

    public WikipediaMembershipDiscovery(WikipediaArticleClient reader, WikimediaEntityLookup identity,
            WikipediaIntroductions.Fetcher introductionFetcher) {
        this.reader = reader;
        this.identity = identity;
        this.introductionFetcher = introductionFetcher;
    }

    public record Settings(List<String> phrases, String groupType) {
        public Settings {
            phrases = phrases.stream().map(String::strip).filter(value -> !value.isBlank()).distinct().toList();
            groupType = groupType.strip();
            if (phrases.isEmpty() || !WikidataIds.isQid(groupType)) {
                throw new IllegalArgumentException("Enter a link phrase and an instance-of Wikidata item.");
            }
        }
    }

    public record Mention(String qid, String name, EvidenceFragment evidence) {}
    public record Group(String qid, String name, String articleTitle, List<Mention> mentions) {}
    public record Problem(String subject, String articleTitle, String wikidataId, String detail) {}
    public record Scan(List<Group> groups, int checked, int noArticle, List<Problem> problems) {
        public String summary() {
            return groups.size() + " group candidates · " + checked + " introductions checked · "
                    + noArticle + " without an article · " + problems.size() + " items to review";
        }
    }
    public record Member(String qid, String label, String title, int linkIndex) {}
    public record Passage(EvidenceFragment evidence, String sentenceKey, List<Member> members) {}

    private record SourcePassage(EvidenceFragment evidence, WikipediaSentenceLinks.Sentence sentence,
            List<WikipediaArticle.ArticleLink> linksAfterPrefix) {}

    public Query<Scan> groups(List<WikidataDynamicObject> input, Settings settings) {
        var population = List.copyOf(input);
        return new Query<>() {
            @Override public String purpose() { return "Discover groups from Wikipedia introductions"; }
            @Override public String skeleton() { return "Read introductions, verify linked passages, resolve and check candidate types"; }
            @Override public String queryType() { return "Wikipedia and Wikidata"; }
            @Override public String description() { return "Read-only group discovery from saved instances"; }
            @Override public Map<String, String> parameters() {
                return Map.of("cards", Integer.toString(population.size()), "link phrases",
                        String.join(" | ", settings.phrases()), "instance of", settings.groupType());
            }
            @Override public Scan execute(QueryContext context) throws Exception {
                return scan(population, settings, context);
            }
            @Override public int rowCount(Scan result) { return result.groups().size(); }
            @Override public String summary(Scan result) { return result.summary(); }
        };
    }

    private Scan scan(List<WikidataDynamicObject> population, Settings settings, QueryContext context) throws Exception {
        var byTitle = new LinkedHashMap<String, List<WikidataDynamicObject>>();
        int noArticle = 0;
        for (var instance : population) {
            String title = WikipediaCorrespondence.title(instance);
            if (title.isBlank()) {
                noArticle++;
                continue;
            }
            byTitle.computeIfAbsent(title, ignored -> new ArrayList<>()).add(instance);
            if (instance.wikipediaArticle() != null) articles.putIfAbsent(title, instance.wikipediaArticle());
            if (instance.articleIntroduction() != null) introductions.putIfAbsent(title,
                    new WikipediaIntroductions.Introduction(instance.articleIntroduction(), ""));
        }
        var problems = new ArrayList<Problem>();
        var missing = byTitle.keySet().stream().filter(title -> !articles.containsKey(title)
                && !introductions.containsKey(title)).toList();
        readIntroductions(missing, problems, context);
        var titlesToResolve = new LinkedHashSet<String>();
        for (String title : byTitle.keySet()) {
            var intro = introductions.get(title);
            var article = articles.get(title);
            if ((article != null || intro != null && intro.evidence() != null)
                    && (intro == null || intro.qid().isBlank())) {
                titlesToResolve.add(title);
            }
            if (article != null && !article.document().title().equals(title)) {
                titlesToResolve.add(article.document().title());
            }
            if (intro != null && intro.evidence() != null && intro.qid().isBlank()
                    && !intro.evidence().document().title().equals(title)) {
                titlesToResolve.add(intro.evidence().document().title());
            }
        }
        var resolvedTitles = identity.qidsByWikipediaTitles(titlesToResolve).execute(context);
        var links = new LinkedHashMap<String, Map<String, Mention>>();
        int checked = 0;
        for (var entry : byTitle.entrySet()) {
            context.cancellation().throwIfCancelled();
            String title = entry.getKey();
            var intro = introductions.get(title);
            var article = articles.get(title);
            var leadText = intro == null ? null : intro.evidence();
            if (article == null && leadText == null) {
                if (intro != null) noArticle += entry.getValue().size();
                continue;
            }
            String ownerId = intro == null || intro.qid().isBlank() ? resolvedTitles.get(title) : intro.qid();
            var owners = new ArrayList<WikidataDynamicObject>();
            for (var owner : entry.getValue()) {
                if (owner.qid().equals(ownerId)) owners.add(owner);
                else problems.add(new Problem(owner.getDisplayName(), title, owner.qid(),
                        ownerId == null ? "The article did not resolve to a Wikidata item."
                                : "The article resolves to " + ownerId + ". Check the article identity."));
            }
            if (owners.isEmpty()) continue;
            String retainedTitle = article == null ? title : article.document().title();
            String leadTitle = leadText == null || !intro.qid().isBlank() ? title : leadText.document().title();
            for (String documentTitle : List.of(retainedTitle, leadTitle).stream().distinct().toList()) {
                if (!title.equals(documentTitle) && !ownerId.equals(resolvedTitles.get(documentTitle))) {
                    problems.add(new Problem(owners.getFirst().getDisplayName(), documentTitle, ownerId,
                            "The retained article does not resolve to the saved card's Wikidata item."));
                    owners.clear();
                    break;
                }
            }
            if (owners.isEmpty()) continue;
            if (leadText != null && !hasPhrase(leadText.text(), settings.phrases())) {
                checked += owners.size();
                continue;
            }

            if (article == null) {
                try {
                    article = article(title, context);
                } catch (java.util.concurrent.CancellationException | InterruptedException stopped) {
                    throw stopped;
                } catch (Exception failure) {
                    problems.add(new Problem(title, title, ownerId,
                            "Could not read the structured article. " + failure.getMessage()));
                    continue;
                }
            }
            for (var owner : owners) {
                checked++;
                if (article.sections().isEmpty()) continue;
                var lead = article.sections().getFirst();
                for (var block : lead.blocks()) {
                    for (var link : block.links()) {
                        int offset = link.start() - block.start();
                        if (offset < 0 || offset > block.value().length()) continue;
                        String before = block.value().substring(0, offset);
                        if (!follows(before, settings.phrases())) continue;
                        var sentence = WikipediaSentenceLinks.sentences(block).stream()
                                .filter(item -> item.links().contains(link)).findFirst().orElse(null);
                        if (sentence == null) continue;
                        var evidence = EvidenceFragment.excerpt(article.document(), lead.heading(), sentence.text());
                        links.computeIfAbsent(link.targetTitle(), ignored -> new LinkedHashMap<>())
                                .putIfAbsent(owner.qid(), new Mention(owner.qid(), owner.getDisplayName(), evidence));
                    }
                }
            }
        }
        var ids = identity.qidsByWikipediaTitles(links.keySet()).execute(context);
        Set<String> candidateIds = new LinkedHashSet<>(ids.values());
        var typed = readTypes(candidateIds, context);
        typed.unavailableQids().forEach(id -> problems.add(new Problem(id, "", id,
                "Could not check the item's Wikidata type.")));
        var groups = new LinkedHashMap<String, Group>();
        links.forEach((title, claims) -> {
            String qid = ids.get(title);
            if (qid == null) {
                problems.add(new Problem(title, title, "", "The linked article did not resolve to a Wikidata item."));
                return;
            }
            var item = typed.entities().get(qid);
            if (item == null || !item.entityQids(INSTANCE_OF).contains(settings.groupType())) return;
            var group = groups.computeIfAbsent(qid, key -> new Group(qid,
                    item.label().isBlank() ? title : item.label(),
                    item.enwikiTitle().isBlank() ? title : item.enwikiTitle(), new ArrayList<>()));
            for (var claim : claims.values()) if (!group.mentions().contains(claim)) group.mentions().add(claim);
        });
        return new Scan(groups.values().stream().map(group -> new Group(group.qid(), group.name(),
                group.articleTitle(), List.copyOf(group.mentions()))).toList(), checked, noArticle, List.copyOf(problems));
    }

    private void readIntroductions(List<String> titles, List<Problem> problems, QueryContext context) throws Exception {
        if (titles.isEmpty()) return;
        context.step("Read " + titles.size() + " Wikipedia introductions", "Wikipedia API",
                "Versioned introduction and article identity", Map.of(), step -> {
                    var units = new ArrayList<batch.WorkUnit<Map<String, WikipediaIntroductions.Introduction>>>();
                    int batchSize = WikipediaIntroductions.BATCH_SIZE;
                    for (int from = 0; from < titles.size(); from += batchSize) {
                        units.add(WikipediaIntroductions.unit(titles.subList(from,
                                Math.min(from + batchSize, titles.size())), introductionFetcher));
                    }
                    var log = StepGenerationLog.of(context, step).batchProgress();
                    int before = introductions.size();
                    var failed = new BatchExecutor<Map<String, WikipediaIntroductions.Introduction>>(
                            BatchPolicy.defaults().withResume(false), log, WikidataBatchFailureClassifier.INSTANCE,
                            context.cancellation(), BatchCheckpointStore.NONE, 1)
                            .runBestEffort(units, (descriptor, batch) -> {
                                introductions.putAll(batch);
                                step.progress((introductions.size() - before) + " of " + titles.size() + " introductions checked");
                            });
                    for (var batch : failed) {
                        for (String title : batch.parameters().get("titles").split("\\|")) {
                            problems.add(new Problem(title, title, "",
                                    "Could not read the introduction. See Query logs for details."));
                        }
                    }
                    if (!failed.isEmpty()) step.partial(failed.size() + " introduction batches unavailable");
                    return null;
                });
    }

    private WikidataApiClient.PartialEntities readTypes(Collection<String> ids, QueryContext context) throws Exception {
        if (ids.isEmpty()) return new WikidataApiClient.PartialEntities(Map.of(), 0);
        var supplied = context.optional(WikidataApiClient.class);
        var api = supplied == null ? new WikidataApiClient(WikidataApiClient.DEFAULT_USER_AGENT) : supplied;
        return context.step("Check Wikidata types for " + ids.size() + " linked items", "Wikidata API",
                "Direct instance-of statements", Map.of(), step -> {
                    var items = api.cancellation(context.cancellation()).getEntitiesBestEffort(
                            List.copyOf(ids), List.of(INSTANCE_OF), Set.of(FactDemand.EntityMetadata.SITELINKS),
                            StepGenerationLog.of(context, step).batchSink());
                    if (items.failedBatches() > 0) step.partial(items.unavailableQids().size() + " items unavailable");
                    return items;
                });
    }

    record LinkedExample(String target, String qid, String beforeLink, EvidenceFragment evidence,
                         Map<String, String> types) {}
    private record SampleLink(WikipediaArticle.ArticleLink link, String beforeLink, EvidenceFragment evidence) {}

    /** Read versioned, linked examples using the same article cache as Discovery and sample Preview. */
    List<LinkedExample> suggestionExamples(List<WikidataDynamicObject> sample, QueryContext context) throws Exception {
        var titles = sample.stream().map(WikipediaCorrespondence::title).filter(title -> !title.isBlank()).distinct().toList();
        var identities = identity.qidsByWikipediaTitles(titles).execute(context);
        var sources = new LinkedHashMap<WikidataDynamicObject, WikipediaArticle>();
        for (var owner : sample) {
            String title = WikipediaCorrespondence.title(owner);
            if (!owner.qid().equals(identities.get(title))) continue;
            var retained = owner.wikipediaArticle();
            if (retained != null && title.equals(retained.document().title())) articles.putIfAbsent(title, retained);
            sources.put(owner, article(title, context));
        }
        var canonical = identity.qidsByWikipediaTitles(sources.values().stream().map(value -> value.document().title())
                .filter(title -> !identities.containsKey(title)).distinct().toList()).execute(context);
        var links = new ArrayList<SampleLink>();
        for (var source : sources.entrySet()) {
            var article = source.getValue();
            String title = article.document().title();
            if (!source.getKey().qid().equals(identities.getOrDefault(title, canonical.get(title)))) continue;
            if (article.sections().isEmpty()) continue;
            var lead = article.sections().getFirst();
            int before = links.size();
            for (var block : lead.blocks()) {
                for (var sentence : WikipediaSentenceLinks.sentences(block)) {
                    if (sentence.text().length() > 600) continue;
                    for (var link : sentence.links()) {
                        if (links.size() - before >= 24) break;
                        int offset = link.start() - sentence.startOffset();
                        if (offset <= 0 || offset > sentence.text().length()) continue;
                        var evidence = EvidenceFragment.excerpt(article.document(), lead.heading(), sentence.text());
                        links.add(new SampleLink(link, sentence.text().substring(0, offset), evidence));
                    }
                }
            }
        }

        var resolved = identity.qidsByWikipediaTitles(links.stream().map(link -> link.link().targetTitle()).toList())
                .execute(context);
        var items = readTypes(new LinkedHashSet<>(resolved.values()), context).entities();
        var typeIds = new LinkedHashSet<String>();
        for (var item : items.values()) typeIds.addAll(item.entityQids(INSTANCE_OF));
        var names = readTypes(typeIds, context).entities();
        var examples = new ArrayList<LinkedExample>();
        for (var link : links) {
            String id = resolved.get(link.link().targetTitle());
            var item = id == null ? null : items.get(id);
            if (item == null) continue;
            var types = new LinkedHashMap<String, String>();
            for (String type : item.entityQids(INSTANCE_OF)) {
                var named = names.get(type);
                types.put(type, named == null || named.label().isBlank() ? type : named.label());
            }
            if (!types.isEmpty()) examples.add(new LinkedExample(link.link().text(), id, link.beforeLink(),
                    link.evidence(), types));
        }
        return List.copyOf(examples);
    }

    public Query<List<Passage>> members(Group group, String prefix) {
        String start = prefix.strip();
        if (start.isBlank()) throw new IllegalArgumentException("Enter the start of the members passage.");
        return new Query<>() {
            @Override public String purpose() { return "Read members from the selected Wikipedia article"; }
            @Override public String skeleton() { return "Select source sentences by prefix and resolve consecutive linked names"; }
            @Override public String queryType() { return "Wikipedia API"; }
            @Override public String description() { return "Preview article passages before reviewing membership"; }
            @Override public Map<String, String> parameters() {
                return Map.of("article", group.articleTitle(), "sentence starts with", start);
            }
            @Override public List<Passage> execute(QueryContext context) throws Exception {
                var document = article(group.articleTitle(), context);
                if (!group.qid().equals(identity.qidsByWikipediaTitles(List.of(document.document().title()))
                        .execute(context).get(document.document().title()))) {
                    throw new IllegalArgumentException("The selected article no longer resolves to " + group.qid());
                }
                var passages = new ArrayList<SourcePassage>();
                collect(document, document.sections(), start, passages);
                var ids = identity.qidsByWikipediaTitles(passages.stream().flatMap(passage -> passage.linksAfterPrefix().stream())
                        .map(WikipediaArticle.ArticleLink::targetTitle).toList()).execute(context);
                return passages.stream().map(passage -> new Passage(passage.evidence(), passage.sentence().contentKey(),
                        leadingList(document, passage.linksAfterPrefix(), group.qid(), ids).stream()
                                .map(link -> new Member(ids.get(link.targetTitle()), link.text(), link.targetTitle(),
                                        passage.sentence().links().indexOf(link))).distinct().toList()))
                        .filter(passage -> !passage.members().isEmpty()).toList();
            }
            @Override public int rowCount(List<Passage> result) { return result.size(); }
        };
    }

    private static void collect(WikipediaArticle doc, List<WikipediaArticle.Section> sections, String prefix,
            List<SourcePassage> output) {
        for (var section : sections) {
            for (var block : section.blocks()) {
                for (var sentence : WikipediaSentenceLinks.sentences(block)) {
                    if (!sentence.text().regionMatches(true, 0, prefix, 0, prefix.length())) continue;
                    int prefixEnd = sentence.startOffset() + prefix.length();
                    var links = sentence.links().stream().filter(link -> link.start() >= prefixEnd).toList();
                    if (links.isEmpty()) continue;
                    output.add(new SourcePassage(EvidenceFragment.excerpt(doc.document(),
                            section.heading(), sentence.text()), sentence, links));
                }
            }
            collect(doc, section.sections(), prefix, output);
        }
    }

    private static List<WikipediaArticle.ArticleLink> leadingList(WikipediaArticle document,
            List<WikipediaArticle.ArticleLink> links, String groupId, Map<String, String> ids) {
        var selected = new ArrayList<WikipediaArticle.ArticleLink>();
        for (var link : links) {
            if (selected.isEmpty() && groupId.equals(ids.get(link.targetTitle()))) continue;
            if (!selected.isEmpty()) {
                String between = document.text().substring(selected.getLast().end(), link.start());
                if (!MEMBER_SEPARATOR.matcher(between).matches()) break;
            }
            selected.add(link);
        }
        return List.copyOf(selected);
    }

    private WikipediaArticle article(String title, QueryContext context) throws Exception {
        var cached = articles.get(title);
        if (cached != null) return cached;
        var value = reader.requiredStructuredArticle(WikipediaArticleClient.Site.WIKIPEDIA, title, context);
        articles.put(title, value);
        articles.put(value.document().title(), value);
        return value;
    }

    static boolean follows(String beforeLink, List<String> phrases) {
        return phrases.stream().anyMatch(phrase -> WikipediaSentenceLinks.followsPhrase(beforeLink, phrase));
    }

    private static boolean hasPhrase(String text, List<String> phrases) {
        String lowercase = text.toLowerCase(java.util.Locale.ROOT);
        return phrases.stream().map(phrase -> phrase.toLowerCase(java.util.Locale.ROOT))
                .anyMatch(lowercase::contains);
    }

    public static ReviewedAdmission admission(String declaration, String qid, String subject,
            String relationship, EvidenceFragment evidence) {
        return new ReviewedAdmission(null, new Identity(declaration, qid),
                source(subject, qid, relationship, evidence));
    }

    private static ValueSource source(String subject, String object, String relationship, EvidenceFragment evidence) {
        var claim = new ExtractedClaim(EntityRef.wikidata(subject), relationship, null, EntityRef.wikidata(object),
                List.of(evidence), "Wikipedia article links", "1", "", 1, List.of());
        return new ValueSource("wikipedia", evidence.document().sourceId(), "", relationship, "",
                revisionUrl(evidence), List.of(claim));
    }

    public static String revisionUrl(EvidenceFragment evidence) {
        var document = evidence.document();
        return document.revision().matches("[1-9][0-9]*")
                ? "https://en.wikipedia.org/w/index.php?oldid=" + document.revision() : document.url();
    }
}
