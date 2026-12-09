package domain.build;

import domain.compile.rule.RuleNode;
import domain.config.EntityBound;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedGroupRule;
import domain.config.GeneratedProjectModel;
import domain.runtime.WikidataDynamicObject;
import wikidata.WikidataIds;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import work.QueryContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Materializes named groups against the final instances of this Build. */
final class GeneratedGroups {
    private static final int CANDIDATES_PER_REQUEST = 250;

    private record Result(WikidataDynamicObject group, String field,
                          List<WikidataDynamicObject> members) { }

    private GeneratedGroups() { }

    static boolean configured(GeneratedProjectModel model) {
        return model.classes().stream().anyMatch(GeneratedGroups::generatesGroups);
    }

    private static boolean generatesGroups(GeneratedClassModel clazz) {
        return !clazz.isImported() && clazz.groupSpec() != null
                && !clazz.groupSpec().generatedGroups().isEmpty();
    }

    static List<WikidataDynamicObject> apply(GeneratedProjectModel model,
            List<WikidataDynamicObject> instances, QueryContext context, Consumer<String> report)
            throws Exception {
        var groups = model.classes().stream().filter(GeneratedGroups::generatesGroups).toList();
        if (groups.isEmpty()) return instances;
        var results = new ArrayList<Result>();
        var pool = new ArrayList<>(instances);
        for (var clazz : groups) {
            var specification = clazz.groupSpec();
            for (var rule : specification.generatedGroups()) {
                if (context.cancellation() != null) context.cancellation().throwIfCancelled();
                report.accept("Find members of " + rule.name() + " from " + rule.population().description());
                String id = rule.groupIdentifier();
                var existing = pool.stream().filter(value -> id.equals(value.getIdentifier())
                        && value.directClassNames().contains(clazz.className())).findFirst().orElse(null);
                if (existing == null && !rule.existingQid().isBlank()) {
                    throw new IllegalStateException("Build did not find " + rule.name()
                            + " (" + rule.existingQid() + ") as " + clazz.className() + ".");
                }
                var members = members(model, rule, instances, id, context);
                if (existing == null) {
                    existing = new WikidataDynamicObject(id, rule.name());
                    existing.type(clazz.className());
                    pool.add(existing);
                }
                results.add(new Result(existing, specification.membersField(), members));
                report.accept(rule.name() + " — " + members.size() + " members");
            }
        }
        // Publish memberships together only after all population reads succeeded.
        results.forEach(result -> result.group().put(result.field(), result.members()));
        return List.copyOf(pool);
    }

    private static List<WikidataDynamicObject> members(GeneratedProjectModel model, GeneratedGroupRule rule,
            List<WikidataDynamicObject> instances, String groupId, QueryContext context) throws Exception {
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
                ? Set.copyOf(match.qids()) : matchStatements(rule, candidates.keySet(), context);
        return candidates.entrySet().stream().filter(entry -> selected.contains(entry.getKey()))
                .map(java.util.Map.Entry::getValue).toList();
    }

    private static Set<String> matchStatements(GeneratedGroupRule rule, Set<String> candidates,
            QueryContext context) throws Exception {
        var match = rule.population().matching();
        var qids = candidates.stream().filter(WikidataIds::isQid).toList();
        var found = new HashSet<String>();
        for (int first = 0; first < qids.size(); first += CANDIDATES_PER_REQUEST) {
            if (context.cancellation() != null) context.cancellation().throwIfCancelled();
            var batch = qids.subList(first, Math.min(first + CANDIDATES_PER_REQUEST, qids.size()));
            var node = new RuleNode(rule.name(), "value");
            node.propertyPid(match.relationPid());
            match.qids().forEach(node::addAdditionalSourceQid);
            node.membershipIncludesDescendants(match.includeDescendants());
            node.membershipQualifierCondition(match.qualifierCondition());
            node.limit(Integer.MAX_VALUE);
            batch.forEach(node::addIncludedQid);
            for (var row : WikidataAccess.sparql(context, Datasource.WIKIDATA)
                    .query(RuleNodeQueryBuilder.membershipBackboneQueryNoLabel(node))) {
                String qid = row.qid("value");
                if (qid != null) found.add(qid);
            }
        }
        return found;
    }
}
