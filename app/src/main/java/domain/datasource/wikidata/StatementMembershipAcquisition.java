package domain.datasource.wikidata;

import domain.compile.rule.RuleNode;
import domain.datasource.EntityRef;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationRequest;
import domain.datasource.api.acquisition.PopulationSource;
import wikidata.WikidataIds;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Candidate acquisition for the statement-membership operation. */
final class StatementMembershipAcquisition {
    private StatementMembershipAcquisition() { }

    static PopulationAcquisition prepare(String name, SourceRecipe recipe, PopulationRequest selection,
                                         List<String> types) {
        var values = selection.values();
        var queries = new ArrayList<String>();
        for (int first = 0; first < Math.max(1, values.size()); first += 180) {
            var batch = values.subList(first, Math.min(first + 180, values.size()));
            var node = new RuleNode("Members", "value");
            node.relationMembership(new PopulationRequest(selection.kind(), selection.namespace(),
                    selection.relationId(), batch, selection.includeDescendants(),
                    selection.relationCondition(), selection.fromValues()));
            node.allowedTypeQids().addAll(types);
            node.limit(Integer.MAX_VALUE);
            queries.add(RuleNodeQueryBuilder.membershipBackboneQuery(node));
        }
        return new PopulationAcquisition(EntityRef.WIKIDATA, name, new Query<>() {
            @Override public String purpose() { return name; }
            @Override public String skeleton() { return queries.getFirst(); }
            @Override public Map<String, String> parameters() { return recipe.parameters(); }
            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }

            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                var client = WikidataAccess.sparql(context, Datasource.WIKIDATA);
                var citations = new LinkedHashMap<EntityRef, LinkedHashSet<PopulationSource>>();
                for (String sparql : queries) {
                    var rows = context.step(purpose(), "Wikidata", sparql, parameters(), step -> client.query(sparql));
                    for (var row : rows) {
                        context.cancellation().throwIfCancelled();
                        String qid = row.qid("value");
                        String subject = selection.fromValues() ? row.qid("root") : qid;
                        if (!WikidataIds.isQid(qid) || !WikidataIds.isQid(subject)) continue;
                        var evidence = citations.computeIfAbsent(EntityRef.wikidata(qid), ignored -> new LinkedHashSet<>());
                        String property = selection.relationId();
                        evidence.add(new PopulationSource(EntityRef.WIKIDATA, subject, property,
                                "https://www.wikidata.org/wiki/" + subject + "#" + property));
                        if (!types.isEmpty()) evidence.add(new PopulationSource(EntityRef.WIKIDATA, qid,
                                "Instance of (P31)", "https://www.wikidata.org/wiki/" + qid + "#P31"));
                    }
                }
                var sources = new LinkedHashMap<EntityRef, List<PopulationSource>>();
                citations.forEach((member, evidence) -> sources.put(member, List.copyOf(evidence)));
                return new AcquiredPopulation(List.copyOf(sources.keySet()), List.of(), sources);
            }
        });
    }
}
