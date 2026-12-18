package domain.datasource.wikipedia;

import domain.datasource.api.SourceRecipe;
import objectview.Viewable;
import wikidata.WikidataIds;
import wikidata.api.WikidataApiClient.ApiEntity;
import wikidata.api.WikidataApiClient.ApiEntity.ApiClaimValue;
import wikidata.explore.wikiproject.WikiProjectArticle;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Projects article membership onto already-loaded instances through an explicit identity relation. */
public final class WikipediaCategoryMatchQuery implements Query<List<WikipediaCategoryMatchQuery.Match>> {
    public static final int ARTICLE_LIMIT = 500;
    public static final int TARGET_LIMIT = 500;

    public enum Outcome { MATCHED, REVIEW, UNMATCHED }

    public record Target(Viewable instance, String qid, List<String> displayedFiles) {
        public Target { displayedFiles = List.copyOf(displayedFiles); }
    }

    public record Candidate(Target target, List<String> recordedFiles) { }

    public record Match(WikiProjectArticle article, List<Candidate> candidates,
                        Outcome outcome, String reason) { }

    private final SourceRecipe recipe;
    private final String relation;
    private final String mediaProperty;
    private final List<Target> targets;
    private final WikipediaCategoryPopulationOperation category;

    public WikipediaCategoryMatchQuery(String categoryTitle, String relation, String mediaProperty,
            List<Target> targets) {
        this(categoryTitle, relation, mediaProperty, targets, new WikipediaCategoryPopulationOperation());
    }

    WikipediaCategoryMatchQuery(String categoryTitle, String relation, String mediaProperty,
            List<Target> targets, WikipediaCategoryPopulationOperation category) {
        recipe = new SourceRecipe("wikipedia", WikipediaCategoryPopulationOperation.ID, Map.of(
                WikipediaCategoryPopulationOperation.CATEGORY, categoryTitle,
                WikipediaCategoryPopulationOperation.LIMIT, String.valueOf(ARTICLE_LIMIT)));
        WikipediaCategoryPopulationOperation.category(recipe);
        if (!WikidataIds.isPid(relation) || !WikidataIds.isPid(mediaProperty) || relation.equals(mediaProperty)) {
            throw new IllegalArgumentException("Enter two distinct Wikidata property IDs, one for the relationship and one for the images.");
        }
        if (targets.isEmpty() || targets.size() > TARGET_LIMIT) {
            throw new IllegalArgumentException("The image field must be declared on between 1 and "
                    + TARGET_LIMIT + " loaded instances with a Wikidata identity.");
        }
        this.relation = relation;
        this.mediaProperty = mediaProperty;
        this.targets = List.copyOf(targets);
        this.category = category;
    }

    @Override public String purpose() { return "Preview Wikipedia category matches"; }
    @Override public String skeleton() { return "Direct category articles → Wikidata relationship → loaded instances"; }
    @Override public Map<String, String> parameters() {
        return Map.of("Category", recipe.parameter(WikipediaCategoryPopulationOperation.CATEGORY),
                "Relationship", relation, "Image property", mediaProperty,
                "Loaded instances", String.valueOf(targets.size()));
    }

    @Override public List<Match> execute(QueryContext context) throws Exception {
        List<WikiProjectArticle> articles = category.articles(recipe, context);
        if (articles.isEmpty()) return List.of();
        return context.step("Match category articles to loaded instances", "Wikidata API", skeleton(),
                parameters(), step -> {
                    var qids = targets.stream().map(Target::qid).distinct().toList();
                    var entities = WikidataAccess.api(context).getEntities(qids, List.of(relation, mediaProperty),
                            StepGenerationLog.of(context, step).batchSink());
                    context.cancellation().throwIfCancelled();
                    if (qids.stream().anyMatch(qid -> !entities.containsKey(qid))) {
                        throw new IllegalStateException("Wikidata did not answer for every loaded instance. Try the preview again.");
                    }
                    List<Match> matches = match(articles, targets, entities, relation, mediaProperty);
                    step.summary(summary(matches));
                    return matches;
                });
    }

    static List<Match> match(List<WikiProjectArticle> articles, List<Target> targets,
            Map<String, ApiEntity> entities, String relation, String mediaProperty) {
        Map<String, List<Candidate>> candidates = new LinkedHashMap<>();
        for (Target target : targets) {
            ApiEntity entity = entities.get(target.qid());
            if (entity == null || entity.missing()) continue;
            // Version inspection needs all recorded non-deprecated values, including normal-rank
            // versions when a preferred value is the one the project displays.
            var files = new LinkedHashSet<>(entity.values(mediaProperty));
            entity.claimDetails().getOrDefault(mediaProperty, List.of()).stream()
                    .map(ApiClaimValue::value).filter(value -> value != null && !value.isBlank())
                    .forEach(files::add);
            Candidate candidate = new Candidate(target, files.stream()
                    .map(WikipediaCategoryMatchQuery::normalizeFile).filter(value -> !value.isBlank())
                    .distinct().toList());
            for (String articleQid : entity.entityQids(relation).stream().distinct().toList()) {
                candidates.computeIfAbsent(articleQid, ignored -> new ArrayList<>()).add(candidate);
            }
        }
        return articles.stream().map(article -> classify(article,
                candidates.getOrDefault(article.qid(), List.of()))).toList();
    }

    private static Match classify(WikiProjectArticle article, List<Candidate> candidates) {
        if (candidates.isEmpty()) return new Match(article, candidates, Outcome.UNMATCHED,
                WikidataIds.isQid(article.qid()) ? "No loaded instance points to this article's item."
                        : "Wikipedia supplies no Wikidata identity for this article.");
        if (candidates.size() > 1) return new Match(article, List.copyOf(candidates), Outcome.REVIEW,
                "More than one loaded instance points to this article's item.");
        Candidate candidate = candidates.getFirst();
        List<String> displayed = candidate.target().displayedFiles();
        List<String> recorded = candidate.recordedFiles();
        if (recorded.size() > 1 || displayed.size() > 1) {
            return new Match(article, List.copyOf(candidates), Outcome.REVIEW,
                    "Several image versions are recorded or displayed. The category describes the whole article.");
        }
        if (recorded.isEmpty() || displayed.isEmpty() || !displayed.equals(recorded)) {
            return new Match(article, List.copyOf(candidates), Outcome.REVIEW,
                    "The displayed image could not be matched to the recorded image.");
        }
        return new Match(article, List.copyOf(candidates), Outcome.MATCHED,
                "The displayed image matches the single version recorded in Wikidata. The category describes the whole article.");
    }

    public static String normalizeFile(String title) { return title.replace('_', ' ').strip(); }

    @Override public int rowCount(List<Match> result) { return result.size(); }

    @Override public String summary(List<Match> result) {
        return result.size() + " articles read, " + result.stream().filter(m -> m.outcome() == Outcome.MATCHED).count()
                + " matched, " + result.stream().filter(m -> m.outcome() == Outcome.REVIEW).count()
                + " to review" + (result.size() == ARTICLE_LIMIT ? ". Article limit reached" : "");
    }
}
