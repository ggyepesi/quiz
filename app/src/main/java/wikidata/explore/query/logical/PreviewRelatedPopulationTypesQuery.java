package wikidata.explore.query.logical;

import domain.compile.rule.RuleNode;
import wikidata.WikidataIds;
import wikidata.explore.query.result.MembershipTypeCandidate.Member;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Inspect candidates of a configured relationship before choosing its per-instance type filter. */
public final class PreviewRelatedPopulationTypesQuery implements Query<PreviewRelatedPopulationTypesQuery.Result> {
    private static final int CANDIDATE_LIMIT = 500;
    private static final int TYPE_BATCH_SIZE = 100;
    private final RuleNode candidateRule;
    private final String subjectId;
    private final String subjectName;

    public record Type(String qid, String label, int count, List<Member> examples) { }
    public record Result(int candidateCount, int untypedCount, boolean capped, List<Type> types) { }

    public PreviewRelatedPopulationTypesQuery(RuleNode rule, String subjectId, String subjectName) {
        if (!WikidataIds.isQid(subjectId)) throw new IllegalArgumentException("Choose a Wikidata item.");
        this.subjectId = subjectId;
        this.subjectName = subjectName;
        candidateRule = rule.sampleCopy(CANDIDATE_LIMIT + 1);
        candidateRule.relatedRanking(List.of());
        rule.includedFields().stream().filter(field -> !field.optional())
                .forEach(candidateRule::addIncludedField);
    }

    @Override public String purpose() { return "Preview related types for " + subjectName; }

    @Override public String skeleton() {
        return "Configured related candidates before type selection and ranking, then their direct Wikidata types";
    }

    @Override public Map<String, String> parameters() {
        return Map.of("subject", subjectId, "candidateLimit", Integer.toString(CANDIDATE_LIMIT));
    }

    @Override public Result execute(QueryContext context) throws Exception {
        var client = WikidataAccess.sparql(context, Datasource.WIKIDATA);
        // Keep the configured relationship and exclusions. Discover the type choices
        // before applying a type filter or ranking the selected population.
        String request = RuleNodeQueryBuilder.relatedPopulationCandidatesQuery(candidateRule, subjectId);
        var candidates = context.step("Read candidates for " + subjectName, "SPARQL",
                skeleton(), parameters(), step -> {
                    step.request(request);
                    var found = new LinkedHashMap<String, Member>();
                    for (var row : client.query(request)) {
                        String id = row.qid("value");
                        if (WikidataIds.isQid(id)) found.putIfAbsent(id, new Member(id, row.label("value")));
                    }
                    step.summary(found.size() + " candidates returned");
                    return found;
                });
        var ids = candidates.keySet().stream().limit(CANDIDATE_LIMIT).toList();
        var labels = new LinkedHashMap<String, String>();
        var byType = new LinkedHashMap<String, LinkedHashSet<Member>>();
        var typed = new LinkedHashSet<String>();
        for (int from = 0; from < ids.size(); from += TYPE_BATCH_SIZE) {
            context.cancellation().throwIfCancelled();
            var batch = ids.subList(from, Math.min(from + TYPE_BATCH_SIZE, ids.size()));
            String typeQuery = RuleNodeQueryBuilder.relatedCandidateTypesQuery(batch, candidateRule);
            int batchNumber = from / TYPE_BATCH_SIZE + 1;
            int batches = (ids.size() + TYPE_BATCH_SIZE - 1) / TYPE_BATCH_SIZE;
            context.step("Read candidate types, batch " + batchNumber + " of " + batches, "SPARQL",
                    "Direct Wikidata types of these candidates", Map.of(), step -> {
                        step.request(typeQuery);
                        var rows = client.query(typeQuery);
                        for (var row : rows) {
                            String id = row.qid("value");
                            String type = row.qid("type");
                            if (!WikidataIds.isQid(id) || !batch.contains(id) || !WikidataIds.isQid(type)) continue;
                            typed.add(id);
                            String label = row.label("type");
                            if (label != null && !label.isBlank()) labels.putIfAbsent(type, label);
                            byType.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).add(candidates.get(id));
                        }
                        step.summary(rows.size() + " type rows");
                        return null;
                    });
        }
        var types = new ArrayList<Type>();
        byType.forEach((qid, members) -> types.add(new Type(qid, labels.getOrDefault(qid, qid), members.size(),
                members.stream().sorted(Comparator.comparing(Member::label, String.CASE_INSENSITIVE_ORDER))
                        .limit(5).toList())));
        types.sort(Comparator.comparingInt(Type::count).reversed()
                .thenComparing(Type::label, String.CASE_INSENSITIVE_ORDER).thenComparing(Type::qid));
        return new Result(ids.size(), ids.size() - typed.size(), candidates.size() > CANDIDATE_LIMIT,
                List.copyOf(types));
    }

    @Override public int rowCount(Result result) { return result.types().size(); }
}
