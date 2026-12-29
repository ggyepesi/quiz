package domain.build;

import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.evidence.ArticleIntroduction;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import wikidata.WikidataIds;
import wikipedia.WikipediaIntroductions;
import wikipedia.WikipediaIntroductions.Introduction;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Batched acquisition and configured projection of versioned Wikipedia article leads. */
public final class WikipediaArticleIntroductionAcquisition {
    private static final int BATCH = WikipediaIntroductions.BATCH_SIZE;

    private WikipediaArticleIntroductionAcquisition() { }

    public static Result apply(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, GenerationLog log,
            work.CancellationToken cancellation, wikidata.api.WikidataApiClient api,
            SourceExecutionPlan plan) throws Exception {
        return apply(model, pool, log, cancellation, api, plan,
                WikipediaIntroductions::fetchRemote);
    }

    static Result apply(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, GenerationLog log,
            work.CancellationToken cancellation, wikidata.api.WikidataApiClient api,
            SourceExecutionPlan plan, Fetcher fetcher) throws Exception {
        List<Declaration> declarations = declarations(model, plan);
        if (declarations.isEmpty() || pool == null || pool.isEmpty()) {
            return new Result(0, 0, 0);
        }
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        work.CancellationToken token = cancellation == null
                ? new work.CancellationToken() : cancellation;
        java.util.concurrent.atomic.AtomicInteger values =
                new java.util.concurrent.atomic.AtomicInteger();

        // Reinterpret retained evidence before deciding that a request is necessary.
        for (WikidataDynamicObject object : pool) {
            ArticleIntroduction retained = object == null
                    ? null : object.articleIntroduction();
            if (object != null && object.articleIntroductionAnswered()) {
                recordAnswers(model, object, declarations);
            }
            if (retained != null) values.addAndGet(fill(
                    model, object, declarations, retained).size());
        }

        List<WikidataDynamicObject> targets = pool.stream()
                .filter(java.util.Objects::nonNull)
                .filter(object -> WikidataIds.isQid(object.qid()))
                .filter(object -> !object.articleIntroductionAnswered())
                .filter(object -> declarations.stream().anyMatch(declaration ->
                        FieldSourceTargeting.applies(model, object,
                                declaration.owner(), declaration.target())
                                && object.get(declaration.field().name()) == null))
                .toList();
        Map<String, List<WikidataDynamicObject>> byTitle =
                WikipediaArticleCorrespondence.byTitle(targets, api, sink);
        List<String> titles = List.copyOf(byTitle.keySet());
        if (titles.isEmpty()) return new Result(0, values.get(), 0);

        java.util.concurrent.atomic.AtomicInteger pages =
                new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger batches =
                new java.util.concurrent.atomic.AtomicInteger();
        try (GenerationLog.Group group = sink.group(
                "Acquire Wikipedia article text — " + titles.size()
                        + " article(s) in batches of " + BATCH)) {
            List<batch.WorkUnit<Map<String, Introduction>>> units = new ArrayList<>();
            for (int from = 0; from < titles.size(); from += BATCH) {
                units.add(WikipediaIntroductions.unit(List.copyOf(titles.subList(from,
                        Math.min(titles.size(), from + BATCH))), fetcher::fetch));
            }
            new batch.BatchExecutor<Map<String, Introduction>>(
                    batch.BatchPolicy.defaults().withResume(false), group.batchProgress(),
                    wikidata.WikidataBatchFailureClassifier.INSTANCE, token,
                    batch.BatchCheckpointStore.NONE,
                    api == null ? 1 : api.entityConcurrency())
                    .run(units, (descriptor, result) -> {
                        result.forEach((title, acquired) -> {
                            List<WikidataDynamicObject> copies = byTitle.get(title);
                            if (copies == null || copies.isEmpty()) return;
                            ArticleIntroduction evidence = acquired == null
                                    ? null : acquired.evidence();
                            if (evidence != null && !evidence.text().isBlank()) {
                                pages.incrementAndGet();
                            }
                            LinkedHashSet<String> supplied = new LinkedHashSet<>();
                            for (WikidataDynamicObject object : copies) {
                                object.articleIntroductionEvidence(evidence, true);
                                recordAnswers(model, object, declarations);
                                if (evidence != null) supplied.addAll(
                                        fill(model, object, declarations, evidence));
                            }
                            values.addAndGet(supplied.size());
                        });
                        batches.incrementAndGet();
                    });
        }
        sink.message("Wikipedia article text: " + values.get()
                + " field value(s) from " + pages.get() + " page(s), "
                + batches.get() + " batch(es).\n");
        return new Result(pages.get(), values.get(), batches.get());
    }

    private static void recordAnswers(GeneratedProjectModel model,
            WikidataDynamicObject object, List<Declaration> declarations) {
        for (var declaration : declarations) {
            String name = declaration.field().name();
            if (object.capturesFieldSource(name) && object.get(name) == null
                    && FieldSourceTargeting.applies(model, object, declaration.owner(),
                            declaration.target())) {
                object.recordFieldAnswer(name, true);
            }
        }
    }

    private static List<Declaration> declarations(
            GeneratedProjectModel model, SourceExecutionPlan plan) {
        if (model == null || plan == null) return List.of();
        List<Declaration> result = new ArrayList<>();
        for (SourceExecutionPlan.Step step : plan.steps(BindingScope.FIELD_VALUE)) {
            if (!WikipediaDatasourceProvider.FAMILY_ARTICLE_INTRODUCTION_FIELD.equals(
                    step.prepared().familyId())) continue;
            GeneratedClassModel owner = model.findClass(step.target().className());
            GeneratedFieldModel field = domain.config.OwnedFieldSources
                    .declaredField(model, step.target().className(),
                            step.target().fieldPath());
            if (owner == null || field == null) {
                throw new IllegalArgumentException("Datasource plan targets unknown field "
                        + step.target().className() + "." + step.target().fieldPath());
            }
            WikipediaDatasourceProvider.ArticleTextProjection projection =
                    step.prepared().configuration(
                            WikipediaDatasourceProvider.ArticleTextProjection.class);
            result.add(new Declaration(owner, field, step.target(), projection == null
                    ? WikipediaDatasourceProvider.ArticleTextProjection.INTRODUCTION
                    : projection));
        }
        return List.copyOf(result);
    }

    private static List<String> fill(GeneratedProjectModel model,
            WikidataDynamicObject object, List<Declaration> declarations,
            ArticleIntroduction evidence) {
        if (evidence == null || evidence.text().isBlank()) return List.of();
        List<String> filled = new ArrayList<>();
        for (Declaration declaration : declarations) {
            if (!FieldSourceTargeting.applies(
                    model, object, declaration.owner(), declaration.target())
                    || object.get(declaration.field().name()) != null) continue;
            String value = declaration.projection().project(evidence);
            if (value.isBlank()) continue;
            object.put(declaration.field().name(), value);
            domain.runtime.AcquiredFieldSource.wikipedia(object, declaration.field().name(),
                    declaration.projection().name(), evidence.document());
            filled.add(declaration.owner().className() + "."
                    + declaration.field().name());
        }
        return filled;
    }

    @FunctionalInterface interface Fetcher { String fetch(URI uri) throws Exception; }

    private record Declaration(GeneratedClassModel owner, GeneratedFieldModel field,
                               SourceBindingTarget target,
                               WikipediaDatasourceProvider.ArticleTextProjection projection) { }
    public record Result(int pages, int values, int batches) { }
}
