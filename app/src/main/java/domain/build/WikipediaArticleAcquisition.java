package domain.build;

import batch.BatchCheckpointStore;
import batch.BatchExecutor;
import batch.BatchPolicy;
import batch.FailureClassifier;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.SourceBinding;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import wikidata.api.WikidataApiClient;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.core.WikidataAccess;
import wikipedia.WikipediaArticleClient;
import work.CancellationToken;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/** One acquisition of versioned Wikipedia structure, retained on the ordinary correspondence. */
public final class WikipediaArticleAcquisition {
    private WikipediaArticleAcquisition() { }

    public record Result(int fetched, int examinedEmpty, List<WikidataDynamicObject> failed) {
        public Result { failed = List.copyOf(failed); }
        public boolean complete() { return failed.isEmpty(); }
        public String problem() {
            return "Could not read structured Wikipedia articles for "
                    + String.join(", ", failed.stream().map(owner -> owner.getDisplayName()
                            + " (" + owner.qid() + ")").distinct().toList());
        }
        public String summary() {
            return fetched + " structured articles retained, " + examinedEmpty
                    + " examined empty, " + failed.size() + " owner(s) unread";
        }
    }

    static List<WikidataDynamicObject> targets(GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool, List<SourceBinding> bindings) {
        return targets(model, pool, bindings, (object, binding) -> true);
    }

    static List<WikidataDynamicObject> targets(GeneratedProjectModel model,
            Collection<WikidataDynamicObject> pool, List<SourceBinding> bindings,
            java.util.function.BiPredicate<WikidataDynamicObject, SourceBinding> include) {
        List<Predicate<WikidataDynamicObject>> scopes = new ArrayList<>();
        for (var binding : bindings) {
            var required = WikipediaDatasourceProvider.structuredArticleScope(binding);
            if (required.isEmpty()) continue;
            var owner = model.findClass(binding.target().className());
            if (owner == null) continue;
            String qid = required.get();
            scopes.add(object -> (qid.isEmpty() || qid.equals(object.qid()))
                    && FieldSourceTargeting.applies(model, object, owner, binding.target())
                    && include.test(object, binding));
        }
        return pool.stream().filter(object -> scopes.stream().anyMatch(scope -> scope.test(object)))
                .toList();
    }

    public static Result retain(Collection<WikidataDynamicObject> owners, QueryContext context)
            throws Exception {
        return retain(owners, List.of(), context);
    }

    static Result retain(Collection<WikidataDynamicObject> owners,
            Collection<WikidataDynamicObject> retainedOwners, QueryContext context) throws Exception {
        var access = context.optional(WikidataAccess.class);
        var fetcher = context.optional(WikipediaArticleClient.Fetcher.class);
        return context.step("Retain structured Wikipedia articles", "Wikipedia API",
                "One MediaWiki parse per unread article; reuse the retained revision",
                Map.of("owners", Integer.toString(owners.size())), step -> {
                    Result result = retain(owners, retainedOwners, access == null ? null : access.api(),
                            fetcher == null ? new WikipediaArticleClient() : new WikipediaArticleClient(fetcher),
                            StepGenerationLog.of(context, step), context.cancellation());
                    step.summary(result.complete() ? result.summary() : result.summary() + ". " + result.problem());
                    return result;
                });
    }

    static Result retain(Collection<WikidataDynamicObject> owners,
            Collection<WikidataDynamicObject> retainedOwners, WikidataApiClient api,
            WikipediaArticleClient articles, GenerationLog log, CancellationToken cancellation)
            throws Exception {
        cancellation.throwIfCancelled();
        var seen = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<WikidataDynamicObject, Boolean>());
        var pending = owners.stream().filter(Objects::nonNull).filter(seen::add)
                .filter(WikipediaArticleAcquisition::unread).toList();
        if (pending.isEmpty()) return new Result(0, 0, List.of());
        Map<String, WikidataDynamicObject> retained = new LinkedHashMap<>();
        java.util.stream.Stream.concat(owners.stream(), retainedOwners.stream())
                .filter(Objects::nonNull).filter(owner -> !unread(owner)).forEach(owner -> {
                    String title = canonicalTitle(WikipediaCorrespondence.title(owner));
                    remember(retained, title, owner);
                    if (owner.wikipediaArticle() != null) {
                        String canonical = canonicalTitle(owner.wikipediaArticle().document().title());
                        remember(retained, canonical, owner);
                    }
                });

        var failed = new ArrayList<WikidataDynamicObject>();
        var missingTitle = pending.stream()
                .filter(owner -> WikipediaCorrespondence.title(owner).isBlank()).toList();
        if (!missingTitle.isEmpty()) {
            try {
                WikipediaArticleCorrespondence.byTitle(missingTitle, api, log);
            } catch (Exception failure) {
                if (failure instanceof InterruptedException interrupted) throw interrupted;
                if (failure instanceof java.util.concurrent.CancellationException cancelled) throw cancelled;
                cancellation.throwIfCancelled();
                failed.addAll(missingTitle);
                log.message("Could not resolve Wikipedia article titles: " + failure.getMessage());
            }
        }

        Map<String, List<WikidataDynamicObject>> byTitle = new LinkedHashMap<>();
        int missing = 0;
        for (var owner : pending) {
            if (failed.contains(owner)) continue;
            String title = canonicalTitle(WikipediaCorrespondence.title(owner));
            if (title.isEmpty()) {
                owner.wikipediaArticleEvidence(null, true);
                missing++;
            } else if (retained.containsKey(title)) {
                owner.wikipediaArticleEvidence(retained.get(title).wikipediaArticle(), true);
            } else {
                byTitle.computeIfAbsent(title, ignored -> new ArrayList<>()).add(owner);
            }
        }
        if (byTitle.isEmpty()) return new Result(0, missing, failed);

        try (var group = log.group("Read " + byTitle.size()
                + " structured Wikipedia article(s), one MediaWiki parse request each")) {
            int[] counts = new int[2];
            var rejected = new BatchExecutor<WikipediaArticleClient.ArticleRead>(
                    BatchPolicy.defaults().withResume(false), group.batchProgress(),
                    FailureClassifier.standard(), cancellation, BatchCheckpointStore.NONE,
                    api == null ? 1 : api.entityConcurrency())
                    .runBestEffort(byTitle.keySet().stream().map(articles::structuredWork).toList(),
                            (descriptor, answer) -> {
                                var copies = byTitle.get(descriptor.key());
                                if (!answer.failure().isEmpty()) {
                                    failed.addAll(copies);
                                    return;
                                }
                                var page = answer.page();
                                for (var owner : copies) {
                                    owner.wikipediaArticleEvidence(page == null ? null
                                            : page.article().structuredArticle(), true);
                                }
                                counts[page == null ? 1 : 0]++;
                            });
            for (var descriptor : rejected) failed.addAll(byTitle.get(descriptor.key()));
            cancellation.throwIfCancelled();
            return new Result(counts[0], missing + counts[1], failed);
        }
    }

    private static void remember(Map<String, WikidataDynamicObject> retained, String title,
            WikidataDynamicObject owner) {
        if (!title.isEmpty()) {
            retained.merge(title, owner, (known, other) ->
                    known.wikipediaArticle() != null ? known : other);
        }
    }

    static boolean unread(WikidataDynamicObject owner) {
        return owner.wikipediaArticle() == null && !owner.wikipediaArticleAnswered();
    }

    private static String canonicalTitle(String title) {
        return title.replace('_', ' ').strip();
    }
}
