package domain.datasource.text;

import wikidata.WikidataBinding;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Batched exact label or alias lookups of one type's instances, shared by the cited-name previews. */
final class NamedInstances {
    private static final int ROW_LIMIT = 2_000;

    private NamedInstances() { }

    static List<WikidataBinding> lookup(List<String> names, String type, QueryContext context) throws Exception {
        var matches = new ArrayList<WikidataBinding>();
        for (int start = 0; start < names.size(); start += 30) {
            context.cancellation().throwIfCancelled();
            var batch = names.subList(start, Math.min(start + 30, names.size()));
            String query = WikidataQueryBuilder.instancesNamed(batch, type, ROW_LIMIT + 1);
            matches.addAll(context.step("Match names to instances of " + type, "Wikidata", query,
                    Map.of("Names", String.join(", ", batch)), step -> {
                        var rows = WikidataAccess.sparql(context, Datasource.WIKIDATA).query(query);
                        if (rows.size() > ROW_LIMIT) {
                            throw new IOException("Too many Wikidata name matches to review together.");
                        }
                        return rows;
                    }));
        }
        return matches;
    }
}
