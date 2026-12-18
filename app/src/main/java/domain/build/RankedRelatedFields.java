package domain.build;

import batch.BatchCheckpointStore;
import batch.BatchExecutor;
import batch.BatchPolicy;
import batch.WorkDescriptor;
import batch.WorkUnit;
import domain.compile.rule.RuleEdge;
import domain.compile.rule.RuleTreeCompiler;
import domain.config.GeneratedProjectModel;
import domain.runtime.GenerationLog;
import domain.runtime.RankedLookupRecovery;
import domain.runtime.RuleTreeExtractor;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.render.FieldLabels;
import wikidata.WikidataBatchFailureClassifier;
import wikidata.WikidataIds;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Ranks already-linked candidates with the same type order as the related-object lookup. */
final class RankedRelatedFields {
    private RankedRelatedFields() {}

    static boolean configured(GeneratedProjectModel model) {
        return model.classes().stream().flatMap(owner -> owner.fields().stream())
                .anyMatch(field -> !field.mapping().additionalRankedCandidates().isBlank());
    }

    static void apply(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
                      QueryContext context, GenerationLog log) throws Exception {
        var extractor = new RuleTreeExtractor(WikidataAccess.sparql(context, Datasource.WIKIDATA))
                .cancellation(context.cancellation())
                .lookupRecovery(context.optional(RankedLookupRecovery.Step.class));
        var jobs = new ArrayList<Ranking>();
        try (var group = log.group("Rank additional linked candidates")) {
            prepare(model, pool, extractor, group, jobs);
            if (jobs.isEmpty()) return;
            var updates = new ArrayList<RankedUpdate>();
            // The transport already retries. A single parent is the smallest unit.
            var executor = new BatchExecutor<RankedUpdate>(new BatchPolicy(1, 0, 0, false),
                    group.batchProgress(), WikidataBatchFailureClassifier.INSTANCE, context.cancellation(),
                    BatchCheckpointStore.NONE, Math.min(jobs.size(), extractor.relatedLookupConcurrency()));
            executor.run(jobs, (descriptor, update) -> updates.add(update));
            context.cancellation().throwIfCancelled();
            updates.forEach(RankedUpdate::apply);
        }
    }

    private static void prepare(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            RuleTreeExtractor extractor, GenerationLog log, List<Ranking> jobs) {
        for (var owner : model.classes()) {
            if (owner.fields().stream().noneMatch(field -> !field.mapping().additionalRankedCandidates().isBlank())) continue;
            var rule = RuleTreeCompiler.compileClass(owner, model);
            for (var edge : rule.edges()) {
                var child = edge.childNode();
                if (child.additionalRankedCandidates().isBlank()) continue;
                var path = FieldPath.parse(child.additionalRankedCandidates());
                for (var item : pool) {
                    if (!item.directClassNames().contains(owner.className()) || !edge.readsSubject(item.qid())
                            || edge.allowedTypesForSubject(item.qid()).isEmpty()) continue;
                    var candidates = new LinkedHashMap<String, WikidataDynamicObject>();
                    candidates(item.get(edge.fieldName())).filter(value -> WikidataIds.isQid(value.qid()))
                            .forEach(value -> candidates.putIfAbsent(value.qid(), value));
                    int originalSize = candidates.size();
                    candidates(FieldAccess.getPathValues(item, path))
                            .filter(value -> WikidataIds.isQid(value.qid()))
                            .forEach(value -> candidates.putIfAbsent(value.qid(), value));
                    if (candidates.size() == originalSize) continue;
                    jobs.add(new Ranking(owner.className(), edge, item, candidates,
                            Math.min(originalSize, child.limit()), extractor, log));
                }
            }
        }
    }

    private record Ranking(String ownerClass, RuleEdge edge, WikidataDynamicObject item,
                           Map<String, WikidataDynamicObject> candidates, int minimum,
                           RuleTreeExtractor extractor, GenerationLog log) implements WorkUnit<RankedUpdate> {
        @Override public WorkDescriptor descriptor() {
            return new WorkDescriptor("rank-linked-candidates", ownerClass + "." + edge.fieldName() + ":" + item.getIdentifier(),
                    item.getDisplayName() + " (" + item.qid() + ") → " + FieldLabels.humanize(edge.fieldName()));
        }

        @Override public RankedUpdate execute() throws Exception {
            var ranked = extractor.rankRelatedCandidates(ownerClass, edge, item,
                    List.copyOf(candidates.keySet()), minimum, log);
            if (ranked.size() < minimum) {
                throw new IOException("Wikidata returned " + ranked.size() + " for " + descriptor().title()
                        + " after " + minimum + " had already been acquired. The existing list was kept.");
            }
            return new RankedUpdate(item, edge.fieldName(), ranked.stream().map(candidates::get).toList());
        }

        @Override public List<Ranking> split() { return List.of(); }
    }

    private record RankedUpdate(WikidataDynamicObject owner, String field, List<WikidataDynamicObject> values) {
        void apply() {
            owner.put(field, values);
        }
    }

    private static Stream<WikidataDynamicObject> candidates(Object value) {
        if (value instanceof Map<?, ?> map) return candidates(map.keySet());
        if (value instanceof Collection<?> values) return values.stream().flatMap(RankedRelatedFields::candidates);
        return value instanceof WikidataDynamicObject object ? Stream.of(object) : Stream.empty();
    }
}
