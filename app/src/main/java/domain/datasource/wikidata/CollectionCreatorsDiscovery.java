package domain.datasource.wikidata;

import domain.datasource.EntityRef;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationSource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.util.List;
import java.util.Map;

/** Shows the existing collection-holdings acquisition as a read-only list of creators. */
public record CollectionCreatorsDiscovery(PopulationAcquisition acquisition) implements Query<CollectionCreatorsDiscovery.Result> {
    public static final int DISPLAY_LIMIT = 200;

    public record Creator(EntityRef identity, String label, Long statements, List<PopulationSource> holdings) { }
    public record Result(int qualifyingCreators, List<Creator> shown) { }

    @Override public String purpose() { return acquisition.query().purpose(); }
    @Override public String skeleton() { return acquisition.query().skeleton(); }
    @Override public String queryType() { return acquisition.query().queryType(); }
    @Override public Map<String, String> parameters() { return acquisition.query().parameters(); }

    @Override public Result execute(QueryContext context) throws Exception {
        var result = acquisition.query().execute(context);
        var shown = result.members().stream().limit(DISPLAY_LIMIT).toList();
        var ids = shown.stream().map(EntityRef::id).toList();
        var labels = CollectionCandidateDiscovery.entities(context, WikidataAccess.api(context),
                "Read names of displayed creators", ids, List.of());
        var counts = CollectionCandidateDiscovery.statementCounts(context, ids);
        return new Result(result.members().size(), shown.stream()
                .map(identity -> new Creator(identity, CollectionCandidateDiscovery.label(identity.id(), labels.get(identity.id())),
                        counts.get(identity.id()),
                        result.sources().getOrDefault(identity, List.of())))
                .toList());
    }

    @Override public int rowCount(Result result) { return result.qualifyingCreators(); }
}
