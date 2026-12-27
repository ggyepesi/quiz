package domain.build;

import aux.FlexibleDate;
import batch.BatchExecutor.BatchFailedException;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import wikidata.CalendarModelCodec;
import wikidata.WikidataBinding;
import wikidata.WikidataIds;
import wikidata.WikidataSparqlClient;
import domain.runtime.GenerationLog;
import domain.runtime.Quantity;
import domain.runtime.AcquiredFieldSource;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.RuleDirection;
import domain.provenance.WikidataStatementSource;
import wikidata.QualifierCondition;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiEntity.ApiClaimValue;
import wikidata.api.WikidataApiClient.ApiStatement;
import work.CancellationToken;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Loads exact labels, quantities and counts for identified Wikidata instances. */
public final class WikidataComputedFieldAcquisition {
    private static final int BATCH = 50;
    private static final String UNITLESS_QUANTITY = "Q199";

    private WikidataComputedFieldAcquisition() { }

    static Result apply(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, SourceExecutionPlan plan,
            WikidataSparqlClient client, GenerationLog log) throws Exception {
        return apply(model, pool, plan, client, log, new CancellationToken());
    }

    static Result apply(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, SourceExecutionPlan plan,
            WikidataSparqlClient client, GenerationLog log,
            work.CancellationToken cancellation) throws Exception {
        return apply(model, pool, plan, client, null, log, cancellation, pool);
    }

    static Result apply(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, SourceExecutionPlan plan,
            WikidataSparqlClient client, WikidataApiClient api, GenerationLog log, CancellationToken cancellation,
            List<WikidataDynamicObject> dependencies) throws Exception {
        if (model == null || pool == null || pool.isEmpty() || plan == null) {
            return new Result(0, 0);
        }
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        int fields = 0;
        int values = 0;
        List<Exception> failures = new ArrayList<>();
        List<LabelField> labels = new ArrayList<>();
        var targetObjects = WikidataObjectGraph.reachable(pool);
        List<WikidataDynamicObject> dependencyObjects = null;
        for (GeneratedClassModel owner : model.classes()) {
            for (SourceExecutionPlan.Step step : plan.steps(BindingScope.FIELD_VALUE)) {
                if (!owner.className().equals(step.target().className())) continue;
                WikidataDatasourceProvider.ComputedFieldSpec spec =
                        step.prepared().configuration(
                                WikidataDatasourceProvider.ComputedFieldSpec.class);
                if (spec == null || step.target().fieldPath().contains(".")) continue;
                var targets = targets(model, targetObjects, owner, step.target());
                if (targets.isEmpty()) continue;
                GeneratedFieldModel field = owner.fields().stream()
                        .filter(candidate -> candidate != null
                                && step.target().fieldPath().equals(candidate.name()))
                        .findFirst().orElse(null);
                if (field == null || field.isNameField()) continue;
                if (spec.kind() == WikidataDatasourceProvider.ComputedFieldSpec.Kind.ENTITY_LABEL) {
                    labels.add(new LabelField(field.name(), spec, targets));
                    continue;
                }
                boolean readsClaims = switch (spec.kind()) {
                    case LATEST_QUANTITY, DATE_WITH_FALLBACK -> true;
                    default -> false;
                };
                if (client == null && !readsClaims) {
                    sink.message("Skipped " + owner.className() + "." + field.name()
                            + ": no Wikidata SPARQL client.\n");
                    continue;
                }
                fields++;
                try {
                    var token = cancellation == null ? new CancellationToken() : cancellation;
                    if (readsClaims && step.target().slot() == SourceBindingSlot.FALLBACK_FIELD_VALUE) {
                        targets.values().removeIf(target -> target.get(field.name()) != null);
                    }
                    int merged = switch (spec.kind()) {
                        case LATEST_QUANTITY -> loadDatedQuantities(targets, field.name(), spec, api, sink, token);
                        case DATE_WITH_FALLBACK -> loadDatesWithFallback(targets, field.name(), spec, api, sink, token);
                        case INHERITED_INCOMING_RELATION -> {
                            if (dependencyObjects == null) {
                                dependencyObjects = WikidataObjectGraph.reachable(dependencies);
                            }
                            var dependencyIds = targets(model, dependencyObjects, owner, step.target()).keySet();
                            yield loadInherited(targets, List.copyOf(dependencyIds), field, spec, client, sink, token);
                        }
                        default -> load(targets, field, spec, client, sink, token);
                    };
                    values += merged;
                    sink.message("  " + owner.className() + "." + field.name()
                            + ": " + merged + " computed value(s)\n");
                } catch (java.util.concurrent.CancellationException
                        | InterruptedException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    failures.add(failure);
                    sink.message("  " + owner.className() + "." + field.name()
                            + " failed; continuing with the next computed field: "
                            + failure.getMessage() + "\n");
                }
            }
        }
        if (!labels.isEmpty()) {
            fields += labels.size();
            values += loadLabels(labels, api, sink, failures);
        }
        if (!failures.isEmpty()) {
            throw new IOException("Wikidata field acquisition incomplete: " + failures.stream()
                    .map(Exception::getMessage).collect(java.util.stream.Collectors.joining("; ")),
                    failures.getFirst());
        }
        return new Result(fields, values);
    }

    private record LabelField(String name, WikidataDatasourceProvider.ComputedFieldSpec source,
            Map<String, WikidataDynamicObject> targets) { }

    private static int loadLabels(List<LabelField> fields, WikidataApiClient api, GenerationLog log,
            List<Exception> failures) throws Exception {
        if (api == null) {
            failures.add(new IOException("Configured labels require the Wikidata entity API"));
            return 0;
        }
        Map<String, Set<String>> languagesByQid = new LinkedHashMap<>();
        for (LabelField field : fields) {
            for (String qid : field.targets().keySet()) {
                languagesByQid.computeIfAbsent(qid, ignored -> new LinkedHashSet<>()).add(field.source().language());
            }
        }
        Map<Set<String>, List<String>> batches = new LinkedHashMap<>();
        languagesByQid.forEach((qid, languages) ->
                batches.computeIfAbsent(languages, ignored -> new ArrayList<>()).add(qid));
        Map<String, WikidataApiClient.ApiEntity> answers = new LinkedHashMap<>();
        BatchFailedException firstFailure = null;
        for (var batch : batches.entrySet()) {
            try (GenerationLog.Group group = log.group("Read exact Wikidata labels in " + batch.getKey()
                    + " for " + batch.getValue().size() + " entities")) {
                var result = api.getEntityLabelsPartial(batch.getValue(), batch.getKey(), group.batchSink());
                answers.putAll(result.entities());
            } catch (BatchFailedException failure) {
                if (firstFailure == null) firstFailure = failure;
            }
        }
        List<String> unanswered = languagesByQid.keySet().stream()
                .filter(qid -> !labelsAnswered(answers.get(qid))).toList();
        if (!unanswered.isEmpty()) {
            String reason = firstFailure == null ? "" : ": " + firstFailure.getMessage();
            failures.add(new IOException("Wikidata could not supply labels for "
                    + String.join(", ", unanswered) + reason, firstFailure));
        }
        int values = 0;
        for (LabelField field : fields) {
            for (var target : field.targets().entrySet()) {
                var answer = answers.get(target.getKey());
                if (!labelsAnswered(answer)) continue;
                String label = answer.missing() ? null : answer.exactLabels().get(field.source().language());
                if (mergeValue(target.getValue(), field.name(), field.source(), label)) values++;
            }
        }
        return values;
    }

    private static boolean labelsAnswered(WikidataApiClient.ApiEntity answer) {
        return answer != null && (answer.missing() || answer.exactLabels() != null);
    }

    private static int loadDatesWithFallback(Map<String, WikidataDynamicObject> targets, String field,
            WikidataDatasourceProvider.ComputedFieldSpec source, WikidataApiClient api,
            GenerationLog log, CancellationToken cancellation) throws Exception {
        if (targets.isEmpty()) return 0;
        if (api == null) throw new IOException("Dates with fallback require the Wikidata entity API");
        cancellation.throwIfCancelled();
        String primary = source.propertyPid();
        String fallback = source.fallbackPropertyPid();
        WikidataApiClient.PartialStatements answer;
        try (GenerationLog.Group group = log.group("Read " + field + " (" + primary
                + ", fallback " + fallback + ") for " + targets.size() + " entities")) {
            answer = api.getStatementsByPropertyPartial(List.copyOf(targets.keySet()),
                    List.of(primary, fallback), group.batchSink(),
                    WikidataApiClient.StatementBatchCommitter.NONE, WikidataApiClient.StatementDetail.RANKED);
        }
        Set<String> unavailable = Set.copyOf(answer.unavailableQids());
        var primaryStatements = answer.statements().getOrDefault(primary, Map.of());
        var fallbackStatements = answer.statements().getOrDefault(fallback, Map.of());
        var unresolvedCalendars = new java.util.TreeSet<String>();
        int filled = 0;
        for (var entry : targets.entrySet()) {
            cancellation.throwIfCancelled();
            String qid = entry.getKey();
            var target = entry.getValue();
            if (unavailable.contains(qid)) {
                target.recordFieldAnswer(field, false);
                continue;
            }
            String property = primary;
            var statements = QualifierCondition.select(primaryStatements.get(qid), null,
                    ApiStatement::rank, ApiStatement::qualifiers);
            if (statements.isEmpty()) {
                property = fallback;
                statements = QualifierCondition.select(fallbackStatements.get(qid), null,
                        ApiStatement::rank, ApiStatement::qualifiers);
            }
            target.recordFieldAnswer(field, true);
            target.remove(field);
            target.recordFieldSource(field, null);
            for (var statement : statements) {
                FlexibleDate date = CalendarModelCodec.readTimeReporting(statement.value(), unresolvedCalendars::add);
                if (date == null) continue;
                target.put(field, date);
                AcquiredFieldSource.wikidata(target, field, property, "", RuleDirection.ROOT_TO_ITEM.name());
                target.addWikidataStatementSource(new WikidataStatementSource(statement.id(), qid, property,
                        statement.value(), date.format(), statement.rank(), Map.of(), List.of()));
                filled++;
                break;
            }
        }
        if (!unresolvedCalendars.isEmpty()) {
            log.message(field + " has dates with unsupported Wikidata calendars: " + unresolvedCalendars + "\n");
        }
        if (!unavailable.isEmpty()) {
            throw new IOException("Wikidata could not supply " + field + " for "
                    + String.join(", ", answer.unavailableQids()));
        }
        return filled;
    }

    private static int loadDatedQuantities(Map<String, WikidataDynamicObject> targets, String field,
            WikidataDatasourceProvider.ComputedFieldSpec source, WikidataApiClient api,
            GenerationLog log, CancellationToken cancellation) throws Exception {
        if (targets.isEmpty()) return 0;
        if (api == null) throw new IOException("Dated numeric values require the Wikidata entity API");
        cancellation.throwIfCancelled();
        Map<String, WikidataApiClient.ApiEntity> answers;
        try (GenerationLog.Group group = log.group("Read " + field + " with its statement dates for "
                + targets.size() + " entities")) {
            answers = api.getEntityClaimsPartial(List.copyOf(targets.keySet()), List.of(source.propertyPid()),
                    Set.of(), group.batchSink()).entities();
        } catch (BatchFailedException failed) {
            throw new IOException("Wikidata could not supply " + field + " for "
                    + String.join(", ", targets.keySet()) + ": " + failed.getMessage(), failed);
        }
        int values = 0;
        for (var target : targets.entrySet()) {
            cancellation.throwIfCancelled();
            var answer = answers.get(target.getKey());
            if (answer != null && mergeValue(target.getValue(), field, source, latestQuantity(answer, source))) {
                values++;
            }
        }
        List<String> unanswered = targets.keySet().stream().filter(qid -> !answers.containsKey(qid)).toList();
        if (!unanswered.isEmpty()) {
            throw new IOException("Wikidata could not supply " + field + " for " + String.join(", ", unanswered));
        }
        return values;
    }

    private static Number latestQuantity(WikidataApiClient.ApiEntity answer,
            WikidataDatasourceProvider.ComputedFieldSpec source) {
        // claims() applies the shared Wikidata rank rule first. Among equally ranked
        // statements, dated values win and equal dates keep the source's order.
        return answer.claims(source.propertyPid()).stream()
                .max(Comparator.comparing((ApiClaimValue claim) -> claim.qualifier(source.dateQualifierPid()).stream()
                                .map(CalendarModelCodec::readTime).filter(java.util.Objects::nonNull)
                                .max(Comparator.naturalOrder()).orElse(null),
                        Comparator.nullsFirst(Comparator.<FlexibleDate>naturalOrder())))
                .map(claim -> numericAmount(claim.value())).orElse(null);
    }

    private static Number numericAmount(String value) {
        BigDecimal amount = new BigDecimal(value);
        try {
            return amount.longValueExact();
        } catch (ArithmeticException fractionalOrLarge) {
            return amount.doubleValue();
        }
    }

    private static boolean mergeValue(WikidataDynamicObject target, String field,
            WikidataDatasourceProvider.ComputedFieldSpec source, Object value) {
        target.recordFieldAnswer(field, true);
        if (value == null) {
            target.remove(field);
            target.recordFieldSource(field, null);
            return false;
        }
        target.put(field, value);
        boolean statementValue = switch (source.kind()) {
            case LATEST_QUANTITY, QUANTITY_WITH_UNIT -> true;
            default -> false;
        };
        AcquiredFieldSource.wikidata(target, field, source.propertyPid(),
                statementValue ? "" : source.kind().name(),
                statementValue ? RuleDirection.ROOT_TO_ITEM.name() : source.language());
        return true;
    }

    private static int load(Map<String, WikidataDynamicObject> targets,
            GeneratedFieldModel field, WikidataDatasourceProvider.ComputedFieldSpec spec,
            WikidataSparqlClient client, GenerationLog log,
            work.CancellationToken cancellation) throws Exception {
        List<String> qids = new ArrayList<>(targets.keySet());
        java.util.concurrent.atomic.AtomicInteger merged =
                new java.util.concurrent.atomic.AtomicInteger();
        List<batch.WorkUnit<Map<String, Object>>> units = new ArrayList<>();
        for (int offset = 0; offset < qids.size(); offset += BATCH) {
            List<String> batch = qids.subList(offset, Math.min(offset + BATCH, qids.size()));
            units.add(unit(List.copyOf(batch), spec, client, field.name()));
        }
        try (GenerationLog.Group group = log.group("Load " + field.name() + " for "
                + qids.size() + " entities in batches of " + BATCH)) {
            // The SPARQL transport already retries transient endpoint failures. At this
            // level, immediately split a failed query: repeating the same 100-QID query
            // made a timeout consume the whole family and the following computed field
            // was never attempted.
            batch.BatchPolicy policy = new batch.BatchPolicy(1, 4, 0L, false, 2);
            List<batch.WorkDescriptor> failed =
                    new batch.BatchExecutor<Map<String, Object>>(policy, group.batchProgress(),
                    wikidata.WikidataBatchFailureClassifier.INSTANCE, cancellation,
                    batch.BatchCheckpointStore.NONE, client.maxParallelRequests())
                    .runBestEffort(units, (descriptor, values) -> values.forEach((qid, value) -> {
                        WikidataDynamicObject target = targets.get(qid);
                        if (target != null && mergeValue(target, field.name(), spec, value)) merged.incrementAndGet();
                    }));
            if (!failed.isEmpty()) {
                throw new java.io.IOException(field.name() + " left " + failed.size()
                        + " batch(es) unresolved after all other batches finished: "
                        + failed.stream().map(batch.WorkDescriptor::title)
                                .collect(java.util.stream.Collectors.joining(", ")));
            }
        }
        return merged.get();
    }

    /**
     * Counts inherited sources from a bounded descendant side. Asking WDQS to start
     * with every possible statement and walk P279 toward fifty target ancestors
     * repeatedly timed out even after splitting to three targets. Here each unit
     * starts with at most fifty loaded instances, reads their direct sources, walks
     * upward, and the client merges source QIDs into distinct sets locally. Only
     * loaded instances are descendants here, so a subclass outside the population
     * contributes nothing — the offering says so.
     */
    private static int loadInherited(Map<String, WikidataDynamicObject> targets,
            List<String> qids,
            GeneratedFieldModel field, WikidataDatasourceProvider.ComputedFieldSpec spec,
            WikidataSparqlClient client, GenerationLog log,
            work.CancellationToken cancellation) throws Exception {
        Map<String, java.util.BitSet> sourcesByAncestor = new LinkedHashMap<>();
        Map<String, Integer> sourceIds = new LinkedHashMap<>();
        List<batch.WorkUnit<InheritedEdges>> units = new ArrayList<>();
        for (int offset = 0; offset < qids.size(); offset += BATCH) {
            List<String> batch = qids.subList(offset, Math.min(offset + BATCH, qids.size()));
            units.add(inheritedUnit(List.copyOf(batch), spec, client, field.name()));
        }
        try (GenerationLog.Group group = log.group("Compute " + field.name() + " for "
                + qids.size() + " instances from loaded-descendant batches of " + BATCH)) {
            batch.BatchPolicy policy = new batch.BatchPolicy(1, 4, 0L, false, 2);
            List<batch.WorkDescriptor> failed =
                    new batch.BatchExecutor<InheritedEdges>(
                            policy, group.batchProgress(),
                            wikidata.WikidataBatchFailureClassifier.INSTANCE, cancellation,
                            batch.BatchCheckpointStore.NONE, client.maxParallelRequests())
                    .runBestEffort(units, (descriptor, values) -> {
                        for (Map.Entry<String, java.util.Set<String>> descendant
                                : values.sourcesByDescendant().entrySet()) {
                            java.util.Set<String> ancestors =
                                    values.ancestorsByDescendant().getOrDefault(
                                            descendant.getKey(), java.util.Set.of());
                            for (String ancestor : ancestors) {
                                if (!targets.containsKey(ancestor)) continue;
                                java.util.BitSet sources = sourcesByAncestor.computeIfAbsent(
                                        ancestor, ignored -> new java.util.BitSet());
                                for (String source : descendant.getValue()) {
                                    int sourceId = sourceIds.computeIfAbsent(source,
                                            ignored -> sourceIds.size());
                                    sources.set(sourceId);
                                }
                            }
                        }
                    });
            if (!failed.isEmpty()) {
                throw new java.io.IOException(field.name() + " left " + failed.size()
                        + " loaded-descendant batch(es) unresolved after splitting: "
                        + failed.stream().map(batch.WorkDescriptor::title)
                                .collect(java.util.stream.Collectors.joining(", ")));
            }
        }
        for (Map.Entry<String, WikidataDynamicObject> target : targets.entrySet()) {
            target.getValue().put(field.name(),
                    (long) sourcesByAncestor.getOrDefault(target.getKey(),
                            new java.util.BitSet()).cardinality());
            domain.runtime.AcquiredFieldSource.wikidata(target.getValue(), field.name(),
                    spec.propertyPid(), spec.kind().name(), "");
        }
        return targets.size();
    }

    private static batch.WorkUnit<InheritedEdges> inheritedUnit(List<String> qids,
            WikidataDatasourceProvider.ComputedFieldSpec spec,
            WikidataSparqlClient client, String fieldName) {
        return new batch.WorkUnit<>() {
            @Override public batch.WorkDescriptor descriptor() {
                String ids = String.join(",", qids);
                return new batch.WorkDescriptor("wikidata-computed-field",
                        fieldName + ":" + ids,
                        fieldName + " from " + qids.size() + " loaded descendants",
                        Map.of("field", fieldName, "ids", ids));
            }

            @Override public String request() { return inheritedQuery(qids, spec); }

            @Override public InheritedEdges execute() throws Exception {
                Map<String, java.util.Set<String>> sources = new LinkedHashMap<>();
                Map<String, java.util.Set<String>> ancestors = new LinkedHashMap<>();
                for (WikidataBinding row : client.query(inheritedQuery(qids, spec))) {
                    String descendant = qidFromUri(row.value("descendant"));
                    String ancestor = qidFromUri(row.value("entity"));
                    String source = qidFromUri(row.value("source"));
                    if (descendant == null) continue;
                    if (source != null) {
                        sources.computeIfAbsent(descendant, ignored ->
                                new java.util.LinkedHashSet<>()).add(source);
                    }
                    if (ancestor != null) {
                        ancestors.computeIfAbsent(descendant, ignored ->
                                new java.util.LinkedHashSet<>()).add(ancestor);
                    }
                }
                return new InheritedEdges(sources, ancestors);
            }

            @Override public List<? extends batch.WorkUnit<InheritedEdges>> split() {
                if (qids.size() < 2) return List.of();
                int middle = qids.size() / 2;
                return List.of(
                        inheritedUnit(List.copyOf(qids.subList(0, middle)), spec, client,
                                fieldName),
                        inheritedUnit(List.copyOf(qids.subList(middle, qids.size())), spec,
                                client, fieldName));
            }
        };
    }

    static String inheritedQuery(List<String> descendantQids,
            WikidataDatasourceProvider.ComputedFieldSpec spec) {
        String values = descendantQids.stream().filter(WikidataIds::isQid)
                .map(qid -> "wd:" + qid).collect(java.util.stream.Collectors.joining(" "));
        return "SELECT DISTINCT ?descendant ?entity ?source WHERE { "
                + "VALUES ?descendant { " + values + " } { "
                + "?source wdt:" + spec.propertyPid() + " ?descendant . } UNION { "
                + "?descendant wdt:P279+ ?entity . } "
                + "hint:Query hint:optimizer \"None\" . }";
    }

    /**
     * The two sides of the inherited count deliberately remain separate. Joining them
     * at WDQS materializes holder x ancestor rows: one observed 25-position batch
     * returned 515,491 rows and exhausted the client heap when several responses were
     * parsed concurrently. The union returns each edge once; the compact BitSets above
     * perform the exact distinct-holder join after each bounded batch completes.
     */
    private record InheritedEdges(
            Map<String, java.util.Set<String>> sourcesByDescendant,
            Map<String, java.util.Set<String>> ancestorsByDescendant) { }

    private static batch.WorkUnit<Map<String, Object>> unit(List<String> qids,
            WikidataDatasourceProvider.ComputedFieldSpec spec,
            WikidataSparqlClient client, String fieldName) {
        return new batch.WorkUnit<>() {
            @Override public batch.WorkDescriptor descriptor() {
                String ids = String.join(",", qids);
                return new batch.WorkDescriptor("wikidata-computed-field",
                        fieldName + ":" + ids,
                        fieldName + " for " + qids.size() + " entities",
                        Map.of("field", fieldName, "ids", ids));
            }

            @Override public String request() {
                return query(qids, spec);
            }

            @Override public Map<String, Object> execute() throws Exception {
                Map<String, Object> result = new LinkedHashMap<>();
                boolean quantityWithUnit =
                        spec.kind() == WikidataDatasourceProvider.ComputedFieldSpec.Kind.QUANTITY_WITH_UNIT;
                if (quantityWithUnit) qids.forEach(qid -> result.put(qid, null));
                for (WikidataBinding row : client.query(query(qids, spec))) {
                    String qid = qidFromUri(row.value("entity"));
                    if (qid == null) continue;
                    if (spec.kind() == WikidataDatasourceProvider.ComputedFieldSpec.Kind.DESCRIPTION) {
                        result.put(qid, row.value("description"));
                        continue;
                    }
                    if (quantityWithUnit) {
                        Quantity quantity = measuredQuantity(row);
                        if (quantity != null) result.putIfAbsent(qid, quantity);
                        continue;
                    }
                    String count = row.value("count");
                    if (count == null || count.isBlank()) continue;
                    try {
                        result.put(qid, Long.parseLong(count));
                    } catch (NumberFormatException ignored) { }
                }
                return result;
            }

            @Override public List<? extends batch.WorkUnit<Map<String, Object>>> split() {
                if (qids.size() < 2) return List.of();
                int middle = qids.size() / 2;
                return List.of(
                        unit(List.copyOf(qids.subList(0, middle)), spec, client, fieldName),
                        unit(List.copyOf(qids.subList(middle, qids.size())), spec, client,
                                fieldName));
            }
        };
    }

    static String query(List<String> qids,
            WikidataDatasourceProvider.ComputedFieldSpec spec) {
        String values = qids.stream().filter(WikidataIds::isQid)
                .map(qid -> "wd:" + qid).collect(java.util.stream.Collectors.joining(" "));
        if (spec.kind() == WikidataDatasourceProvider.ComputedFieldSpec.Kind.SITELINKS) {
            return "SELECT ?entity ?count WHERE { VALUES ?entity { " + values
                    + " } OPTIONAL { ?entity wikibase:sitelinks ?sitelinks . } "
                    + "BIND(COALESCE(?sitelinks, 0) AS ?count) }";
        }
        if (spec.kind() == WikidataDatasourceProvider.ComputedFieldSpec.Kind.DESCRIPTION) {
            return "SELECT ?entity ?description WHERE { VALUES ?entity { " + values
                    + " } OPTIONAL { ?entity schema:description ?description . "
                    + "FILTER(LANG(?description) = \"" + spec.language() + "\") } }";
        }
        if (spec.kind() == WikidataDatasourceProvider.ComputedFieldSpec.Kind.QUANTITY_WITH_UNIT) {
            return "SELECT ?entity ?statement ?amount ?unit ?symbol ?unitLabel WHERE { VALUES ?entity { " + values
                    + " } ?entity p:" + spec.propertyPid() + " ?statement . "
                    + "?statement a wikibase:BestRank ; psv:" + spec.propertyPid() + " ?measurement . "
                    + "?measurement wikibase:quantityAmount ?amount ; wikibase:quantityUnit ?unit . "
                    + "OPTIONAL { ?unit wdt:P5061 ?symbol . FILTER(LANG(?symbol) IN ('en', 'mul')) } "
                    + "OPTIONAL { ?unit rdfs:label ?unitLabel . FILTER(LANG(?unitLabel) = 'en') } "
                    + "} ORDER BY ?entity ?statement STR(?symbol)";
        }
        return "SELECT ?entity (COUNT(DISTINCT ?source) AS ?count) WHERE { VALUES ?entity { "
                + values + " } OPTIONAL { ?source wdt:" + spec.propertyPid() + " "
                + "?entity . } } GROUP BY ?entity";
    }

    private static Quantity measuredQuantity(WikidataBinding row) {
        String amount = row.value("amount");
        String unitId = qidFromUri(row.value("unit"));
        if (amount == null || unitId == null) return null;
        if (UNITLESS_QUANTITY.equals(unitId)) return new Quantity(Double.parseDouble(amount), "", unitId);
        String unit = row.value("symbol");
        if (unit == null || unit.isBlank()) unit = row.value("unitLabel");
        return new Quantity(Double.parseDouble(amount), unit == null || unit.isBlank() ? unitId : unit, unitId);
    }

    private static Map<String, WikidataDynamicObject> targets(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, GeneratedClassModel owner,
            domain.datasource.api.SourceBindingTarget target) {
        Map<String, WikidataDynamicObject> result = new LinkedHashMap<>();
        for (WikidataDynamicObject object : pool) {
            if (object != null && WikidataIds.isQid(object.qid())
                    && FieldSourceTargeting.applies(model, object, owner, target)) {
                result.putIfAbsent(object.qid(), object);
            }
        }
        return result;
    }

    private static String qidFromUri(String uri) {
        if (uri == null) return null;
        String tail = uri.substring(uri.lastIndexOf('/') + 1);
        return WikidataIds.isQid(tail) ? tail : null;
    }

    public record Result(int fields, int values) { }
}
