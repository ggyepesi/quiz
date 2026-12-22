package domain.build;

import wikidata.api.WikidataApiClient;
import domain.compile.CompiledProjectModel;
import domain.compile.transform.DisambiguationPrune;
import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.ReferencedClassMembers;
import domain.compile.transform.SnapshotEntityKindClassifier;
import domain.compile.transform.StatementTransforms;
import domain.compile.transform.StatementMapValues;
import domain.config.StatementMapFields;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedProjectModel;
import domain.provenance.QualifierSources;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Shared post-convergence stages for Generate, Enrich and Remap. */
public final class DomainFinalization {
    public record Result(int dead, int disambiguation, int orphans, int requiredDropped,
                         int ownedRenamed, int ownerlessParts, int valuelessParts,
                         List<domain.compile.transform.FieldExpectations.FieldCoverage>
                                 coverage,
                         List<WikidataDynamicObject> suspectedSelfReferences) {
        public Result {
            coverage = List.copyOf(coverage == null ? List.of() : coverage);
            suspectedSelfReferences = List.copyOf(suspectedSelfReferences == null
                    ? List.of() : suspectedSelfReferences);
        }

        /** What finalization did to owned parts, for the FINALIZE phase line: ", 3 owned
         *  part(s) renamed, 5 owned part(s) dropped without values". Silent when nothing
         *  moved — a permanent "0" reads as a stage doing nothing. */
        public String ownedPartsSummary() {
            return (ownedRenamed == 0 ? "" : ", " + ownedRenamed + " owned part(s) renamed")
                    + (ownerlessParts == 0 ? ""
                            : ", " + ownerlessParts + " owned part(s) dropped as ownerless")
                    + (valuelessParts == 0 ? ""
                            : ", " + valuelessParts + " owned part(s) dropped without values");
        }

        /** Back-compat: a result with no coverage report. */
        public Result(int dead, int disambiguation, int orphans, int requiredDropped) {
            this(dead, disambiguation, orphans, requiredDropped, 0, 0, 0,
                    List.of(), List.of());
        }
    }

    private DomainFinalization() { }

    public static Result apply(
            GeneratedProjectModel model,
            CompiledProjectModel compiled,
            List<WikidataDynamicObject> pool,
            Collection<WikidataDynamicObject> consistencyRecords,
            WikidataApiClient api,
            GenerationLog log) throws Exception {
        return apply(model, compiled, pool, consistencyRecords, pool, api, log);
    }

    public static Result apply(
            GeneratedProjectModel model,
            CompiledProjectModel compiled,
            List<WikidataDynamicObject> pool,
            Collection<WikidataDynamicObject> consistencyRecords,
            Collection<WikidataDynamicObject> vocabularyEvidence,
            WikidataApiClient api,
            GenerationLog log) throws Exception {
        return apply(model, compiled, pool, consistencyRecords, vocabularyEvidence, api, log, Set.of());
    }

    static Result apply(
            GeneratedProjectModel model,
            CompiledProjectModel compiled,
            List<WikidataDynamicObject> pool,
            Collection<WikidataDynamicObject> consistencyRecords,
            Collection<WikidataDynamicObject> vocabularyEvidence,
            WikidataApiClient api,
            GenerationLog log,
            Set<String> previouslyVettedQids) throws Exception {
        int[] counts = new int[7];
        // What EXPECTED found is the point of declaring it, so it leaves this stage as
        // a value rather than only a log line (#96).
        List<domain.compile.transform.FieldExpectations.FieldCoverage> coverage =
                new java.util.ArrayList<>();
        domain.compile.transform.FieldExpectations.Result[] expectationResult =
                new domain.compile.transform.FieldExpectations.Result[1];
        List<WikidataDynamicObject> suspectedSelfReferences = new java.util.ArrayList<>();
        List<WikidataRelationRouteCoverage.Summary> routeCoverage =
                new java.util.ArrayList<>();
        List<GenerationStage> stages = List.of(
                // Classification has settled before finalization. Apply the field's
                // configured type to the saved dynamic pool too; materialization must
                // not be the first place an unrelated QID is rejected.
                stage("field-types", "Enforce entity-field types",
                        () -> {
                            SnapshotEntityKindClassifier.applyStoredRepresentationEvidence(model, pool, log);
                            EntityFieldTypeConstraints.apply(model, pool, log);
                        }),
                // Fields can supply members that never entered the pool by query.
                // Include them before the same pruning and validation as other members.
                stage("referenced-members", "Include referenced class members",
                        () -> {
                            ModelInverts.includeOwnedTargets(model, compiled, pool);
                            ReferencedClassMembers.include(model, pool);
                        }),
                stage("canonicalize", "Canonicalize final names", () -> {
                    domain.compile.transform.Canonicalization.apply(compiled, pool, log);
                    QualifierSources.projectItemLabels(model, pool);
                }),
                // After canonicalize, because that stage can move an owner's own name,
                // and a part is named for its owner. Before the prunes, so anything
                // dropped below is dropped under the name it will be reported by.
                stage("owned-part-names", "Settle owner-derived component names",
                        () -> counts[4] = domain.compile.transform.OwnedComponents
                                .recomposeNames(model, pool)),
                stage("dead-stubs", "Prune explicitly missing entities", () -> {
                    var dead = domain.compile.transform.DeadStubPrune.apply(pool, log);
                    counts[0] = dead.size();
                    pool.removeIf(dead::contains);
                }),
                stage("disambiguation", "Prune Wikimedia internal entities", () -> {
                    if (api == null) return;
                    var bad = DisambiguationPrune.apply(model, pool, api, log, previouslyVettedQids);
                    counts[1] = bad.size();
                    pool.removeIf(bad::contains);
                }),
                stage("orphans", "Prune unreachable untyped entities", () -> {
                    var orphans = domain.compile.transform.OrphanPrune.apply(pool, log);
                    counts[2] = orphans.size();
                    pool.removeIf(orphans::contains);
                }),
                stage("expectations", "Apply field expectations", () -> {
                    var expectations = domain.compile.transform.FieldExpectations.apply(
                            compiled, pool, null);
                    expectationResult[0] = expectations;
                    counts[3] = expectations.dropped().size();
                }),
                // Components have to exist before acquisition so their fields can be
                // loaded. Only now can absence mean absence: the derived owner link by
                // itself is construction context, not a populated Discovery/Name/etc.
                // Run before statement integrity because removing a component can also
                // remove a declared statement end.
                stage("owned-part-values", "Drop owned parts with no values", () -> {
                    var valueless = domain.compile.transform.OwnedComponents
                            .pruneValuelessParts(model, pool);
                    counts[6] = valueless.size();
                    if (log != null && !valueless.isEmpty()) {
                        log.message("Dropped " + valueless.size()
                                + " owned part(s) with no populated configured "
                                + "non-owner field; cleared their producing fields.\n");
                    }
                }),
                // AFTER every prune above, because each of them can remove a statement's
                // subject or object and leave the statement behind. Before the
                // owner-presence rule, so a part of a dropped statement goes with it.
                stage("statement-ends", "Drop statements missing a declared end", () -> {
                    var incomplete = domain.compile.transform.IncompleteStatements
                            .find(model, pool);
                    if (incomplete.isEmpty()) return;
                    java.util.Set<domain.runtime.WikidataDynamicObject> drop =
                            java.util.Collections.newSetFromMap(
                                    new java.util.IdentityHashMap<>());
                    incomplete.forEach(value -> drop.add(value.statement()));
                    pool.removeIf(drop::contains);
                    if (incomplete.stream().anyMatch(value -> StatementMapFields.isMapProduction(value.end()))) {
                        StatementMapValues.unlink(pool, drop);
                    }
                    if (log != null) {
                        java.util.Map<String, Long> byEnd = incomplete.stream().collect(
                                java.util.stream.Collectors.groupingBy(
                                        value -> value.className() + "." + value.fieldName(),
                                        java.util.LinkedHashMap::new,
                                        java.util.stream.Collectors.counting()));
                        log.message("Dropped " + incomplete.size() + " statement(s) whose "
                                + "declared end was removed: " + byEnd + ".\n");
                    }
                }),
                // AFTER every prune above, because each of them can remove an owner and
                // leave its part behind — the same end state composition reaches by
                // making a part for an entity that is never served. One rule, applied
                // where nothing can still take an owner away.
                stage("owned-part-owners", "Drop parts whose owner is not served", () -> {
                    var ownerless = domain.compile.transform.OwnedComponents
                            .orphanedParts(model, pool);
                    counts[5] = ownerless.size();
                    if (!ownerless.isEmpty()) {
                        java.util.Set<domain.runtime.WikidataDynamicObject> drop =
                                java.util.Collections.newSetFromMap(
                                        new java.util.IdentityHashMap<>());
                        drop.addAll(ownerless);
                        pool.removeIf(drop::contains);
                        if (log != null) {
                            log.message("Dropped " + ownerless.size()
                                    + " owned part(s) whose owner is not served.\n");
                        }
                    }
                }),
                stage("owned-inverses", "Refresh reverse links and their derived fields", () ->
                        StatementTransforms.refreshOwnedInverses(compiled, pool, log)),
                stage("relation-route-coverage", "Settle relation-route coverage", () -> {
                    routeCoverage.addAll(WikidataRelationRouteCoverage.settle(pool));
                    if (log != null) {
                        for (WikidataRelationRouteCoverage.Summary summary : routeCoverage) {
                            log.message("Relation route field coverage " + summary.ownerClass()
                                    + "." + summary.field() + " — " + summary.route()
                                    + ": " + summary.matchedOwners() + " owner(s) matched, "
                                    + summary.retainedOwners() + " owner(s) retained "
                                    + summary.retainedMatches() + " of " + summary.matches()
                                    + " terminal match(es).\n");
                        }
                    }
                }),
                // The action audit is measured once the pool is final. Keep records
                // removed BY a REQUIRED expectation, but do not report records that a
                // different, later integrity rule removed as if they were still served.
                stage("expectation-coverage", "Measure final field expectations", () ->
                        coverage.addAll(domain.compile.transform.FieldExpectations
                                .settledCoverage(compiled, pool, expectationResult[0], log))),
                stage("vocabularies", "Build descriptive vocabularies",
                        () -> domain.compile.transform.DescriptiveVocabularyBuild.apply(
                                model, vocabularyEvidence == null ? pool
                                        : new java.util.ArrayList<>(vocabularyEvidence),
                                log)),
                stage("consistency", "Audit final statement records", () -> {
                    if (consistencyRecords != null) {
                        suspectedSelfReferences.addAll(
                                domain.compile.transform.ConsistencyReport.suspected(
                                        compiled,
                                        new java.util.ArrayList<>(consistencyRecords), log));
                    }
                }));
        for (GenerationStage stage : stages) stage.execute();
        return new Result(counts[0], counts[1], counts[2], counts[3], counts[4],
                counts[5], counts[6], coverage, suspectedSelfReferences);
    }

    private static GenerationStage stage(String id, String title, Checked action) {
        return new GenerationStage() {
            @Override public String id() { return id; }
            @Override public String title() { return title; }
            @Override public void execute() throws Exception { action.run(); }
        };
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }
}
