package domain.build;

import domain.compile.codegen.GeneratedViewableRuntime;
import domain.compile.rule.RuleNode;
import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.curation.ManualCuration;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.wikipedia.WikipediaGroupSource;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.GenerationLog;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import wikidata.WikidataIds;
import wikidata.WikidataSparqlClient;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import work.QueryContext;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The Build step <em>Fill generated groups</em>: materializes each group class's named groups
 * against the current instances of this Build and hands the filled pool to the next step.
 *
 * <p>Members chosen as "all" or "selected" need no request. A Wikidata statement match asks
 * only about loaded candidates, through the shared batch executor, so a failed batch is
 * retried and split, cancellation stops it, and every request is logged like other acquisition.
 * Memberships are written only after every group's population was read.</p>
 */
final class GeneratedGroups {
    private static final int CANDIDATES_PER_REQUEST = 250;

    private record Filled(WikidataDynamicObject group, String sourceClass, String field,
                          List<WikidataDynamicObject> members) { }

    record Result(GenerationRun run, String summary) { }

    private GeneratedGroups() { }

    static boolean configured(GeneratedProjectModel model) {
        return model.groupTemplates().stream().anyMatch(template -> template.groupSource() != null)
                || model.classes().stream().anyMatch(clazz -> generatesGroups(model, clazz));
    }

    private static boolean generatesGroups(GeneratedProjectModel model, GeneratedClassModel clazz) {
        var source = GroupTemplate.effectiveMemberSource(model, clazz);
        return source != null && !clazz.isImported() && !source.generatedGroups().isEmpty();
    }

    /** A population rule owns the existing members field of exactly this group. */
    static boolean manages(GeneratedProjectModel model, WikidataDynamicObject owner, String field) {
        return owner.directClassNames().stream().map(model::findClass)
                .filter(clazz -> generatesGroups(model, clazz))
                .map(clazz -> GroupTemplate.effectiveMemberSource(model, clazz))
                .filter(spec -> spec.membersField().equals(field))
                .flatMap(spec -> spec.generatedGroups().stream())
                .anyMatch(rule -> rule.groupIdentifier().equals(owner.getIdentifier()));
    }

    static Result apply(GeneratedProjectModel model, GenerationRun current, QueryContext context,
                        Consumer<String> report, BuiltGroupMembership membership,
                        List<TemplateGroupSnapshot> previous, File snapshotFile, ManualCuration curation) throws Exception {
        var instances = current.dynamicObjects();
        var filled = new ArrayList<Filled>();
        var pool = new ArrayList<>(instances);
        int groups = 0;
        for (var clazz : model.classes().stream().filter(value -> generatesGroups(model, value)).toList()) {
            var specification = GroupTemplate.effectiveMemberSource(model, clazz);
            for (var rule : specification.generatedGroups()) {
                context.cancellation().throwIfCancelled();
                report.accept("Find members of " + rule.name() + " from " + rule.population().description());
                String id = rule.groupIdentifier();
                var existing = pool.stream().filter(value -> id.equals(value.getIdentifier())
                        && value.directClassNames().contains(clazz.className())).findFirst().orElse(null);
                if (existing == null && !rule.existingQid().isBlank()) {
                    throw new IllegalStateException("Build did not find " + rule.name()
                            + " (" + rule.existingQid() + ") as " + clazz.className() + ".");
                }
                var members = members(model, rule, instances, id, context, report);
                if (existing == null) {
                    existing = new WikidataDynamicObject(id, rule.name());
                    existing.type(clazz.className());
                    pool.add(existing);
                }
                filled.add(new Filled(existing, clazz.className(), specification.membersField(), members));
                report.accept(rule.name() + " — " + members.size() + " members");
                groups++;
            }
        }
        for (var result : filled) {
            membership.write(result.sourceClass(), result.group(), result.field(), result.members(), null);
            result.group().membershipDecision(result.field(), null);
        }
        List<String> summaries = new ArrayList<>();
        if (groups > 0) summaries.add(groups + (groups == 1 ? " group" : " groups") + " filled");
        var sourcedTemplates = model.groupTemplates().stream().filter(template -> template.groupSource() != null).toList();
        if (sourcedTemplates.isEmpty()) return new Result(withPool(model, current, List.copyOf(pool)), String.join(". ", summaries));
        var choices = curation.membershipReviewChoices();
        var candidates = instances.stream().filter(value -> !value.isPart()).toList();
        var imageCandidates = sourcedTemplates.stream().anyMatch(template -> matchesImages(model, template))
                ? DomainCatalog.curatedInputs(model, candidates, snapshotFile, curation) : candidates;
        for (var template : sourcedTemplates) {
            var snapshot = WikipediaListGroups.apply(model, template, matchesImages(model, template) ? imageCandidates : candidates,
                    previous, choices, context);
            membership.write(snapshot);
            int waiting = snapshot.reviewEntries().size();
            String summary = template.name() + " — " + snapshot.nodes().size() + " groups, "
                    + waiting + (waiting == 1 ? " entry" : " entries") + " waiting in Membership review";
            summaries.add(summary);
            report.accept(summary);
        }
        return new Result(filled.isEmpty() ? current : withPool(model, current, List.copyOf(pool)),
                String.join(". ", summaries));
    }

    private static boolean matchesImages(GeneratedProjectModel model, GroupTemplate template) {
        return ModelSourceExecutionPlan.resolve(model, template.groupSourceBinding()) instanceof WikipediaGroupSource source
                && !source.memberImageField(template.groupSource()).isBlank();
    }

    /** The same run, its instances materialized again from the filled pool. */
    private static GenerationRun withPool(GeneratedProjectModel model, GenerationRun current,
                                          List<WikidataDynamicObject> pool) throws Exception {
        GeneratedProjectModel snapshot = model.copy();
        GenerationPipeline pipeline = new GenerationPipeline();
        GeneratedViewableRuntime runtime = pipeline.buildRuntime(snapshot);
        List<Viewable> materialized;
        try {
            materialized = pipeline.materialize(runtime, pool);
        } catch (Exception | Error failed) {
            runtime.close();
            throw failed;
        }
        return new GenerationRun(snapshot, current.depth(), current.plan(), pool, runtime,
                materialized, current.remapState(), current.loadedDeclarations(), current.quality(),
                current.fieldCoverage(), current.selfReferenceAudit(), current.ownedCompositionAudit(),
                current.kindClassificationAudit(), current.projectionAudit()).producedLike(current);
    }

    private static List<WikidataDynamicObject> members(GeneratedProjectModel model, GeneratedGroupRule rule,
            List<WikidataDynamicObject> instances, String groupId, QueryContext context,
            Consumer<String> report) throws Exception {
        var population = rule.population();
        var candidates = new LinkedHashMap<String, WikidataDynamicObject>();
        for (var instance : instances) {
            if (!groupId.equals(instance.getIdentifier()) && !instance.isPart()
                    && instance.directClassNames().stream()
                            .anyMatch(type -> model.isSameOrSubclass(type, population.className()))) {
                candidates.putIfAbsent(instance.getIdentifier(), instance);
            }
        }
        var match = population.matching();
        if (match == null) return List.copyOf(candidates.values());
        Set<String> selected = match.kind() == EntityBound.Kind.EXPLICIT
                ? Set.copyOf(match.qids()) : matchStatements(rule, candidates.keySet(), context, report);
        return candidates.entrySet().stream().filter(entry -> selected.contains(entry.getKey()))
                .map(Map.Entry::getValue).toList();
    }

    private static Set<String> matchStatements(GeneratedGroupRule rule, Set<String> candidates,
            QueryContext context, Consumer<String> report) throws Exception {
        var qids = candidates.stream().filter(WikidataIds::isQid).toList();
        var client = WikidataAccess.sparql(context, Datasource.WIKIDATA);
        var found = ConcurrentHashMap.<String>newKeySet();
        List<batch.WorkUnit<Set<String>>> units = new ArrayList<>();
        for (int first = 0; first < qids.size(); first += CANDIDATES_PER_REQUEST) {
            units.add(unit(rule, List.copyOf(qids.subList(first,
                    Math.min(first + CANDIDATES_PER_REQUEST, qids.size()))), client));
        }
        var log = GenerationLog.of(report);
        try (GenerationLog.Group group = log.group("Match " + qids.size() + " candidates of "
                + rule.name() + " in batches of " + CANDIDATES_PER_REQUEST)) {
            // As for computed fields: the transport retries transient failures; here a failed
            // batch is split rather than repeated whole.
            batch.BatchPolicy policy = new batch.BatchPolicy(1, 4, 0L, false, 2);
            List<batch.WorkDescriptor> failed = new batch.BatchExecutor<Set<String>>(policy,
                    group.batchProgress(), wikidata.WikidataBatchFailureClassifier.INSTANCE,
                    context.cancellation(), batch.BatchCheckpointStore.NONE, client.maxParallelRequests())
                    .runBestEffort(units, (descriptor, values) -> found.addAll(values));
            if (!failed.isEmpty()) {
                throw new java.io.IOException(rule.name() + " left " + failed.size()
                        + " batch(es) unresolved: " + failed.stream().map(batch.WorkDescriptor::title)
                                .collect(java.util.stream.Collectors.joining(", ")));
            }
        }
        return Set.copyOf(found);
    }

    private static batch.WorkUnit<Set<String>> unit(GeneratedGroupRule rule, List<String> qids,
                                                     WikidataSparqlClient client) {
        return new batch.WorkUnit<>() {
            @Override public batch.WorkDescriptor descriptor() {
                String ids = String.join(",", qids);
                return new batch.WorkDescriptor("generated-group-members", rule.id() + ":" + ids,
                        rule.name() + " for " + qids.size() + " candidates",
                        Map.of("group", rule.id(), "ids", ids));
            }

            @Override public String request() { return query(rule, qids); }

            @Override public Set<String> execute() throws Exception {
                var result = new java.util.HashSet<String>();
                for (var row : client.query(query(rule, qids))) {
                    String qid = row.qid("value");
                    if (qid != null) result.add(qid);
                }
                return result;
            }

            @Override public List<? extends batch.WorkUnit<Set<String>>> split() {
                if (qids.size() < 2) return List.of();
                int middle = qids.size() / 2;
                return List.of(unit(rule, List.copyOf(qids.subList(0, middle)), client),
                        unit(rule, List.copyOf(qids.subList(middle, qids.size())), client));
            }
        };
    }

    private static String query(GeneratedGroupRule rule, List<String> qids) {
        var match = rule.population().matching();
        var node = new RuleNode(rule.name(), "value");
        node.propertyPid(match.relationPid());
        match.qids().forEach(node::addAdditionalSourceQid);
        node.membershipIncludesDescendants(match.includeDescendants());
        node.membershipQualifierCondition(match.qualifierCondition());
        node.limit(Integer.MAX_VALUE);
        qids.forEach(node::addIncludedQid);
        return RuleNodeQueryBuilder.membershipBackboneQueryNoLabel(node);
    }
}
