package domain.datasource.text;

import domain.datasource.EntityRef;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.text.CitedGroupDiscovery.Candidate;
import domain.datasource.text.CitedGroupDiscovery.Identity;
import domain.datasource.text.CitedGroupDiscovery.RosterReview;
import wikidata.WikidataBinding;
import wikidata.WikidataIds;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Resolves the people a reviewed museum roster names, leaving identity choices for review. */
public record MuseumRosterMembers(Candidate group) implements Query<List<MuseumRosterMembers.Member>> {
    private static final int ROW_LIMIT = 2_000;

    public record Member(String name, List<Identity> choices, List<Citation> citations) { }

    /**
     * One museum passage naming this member of the group. It keeps the exact passage, so a
     * reviewed admission can cite it and Build can show it again on the acquired card.
     */
    public record Citation(RosterReview roster, String name) {
        /** The claim the passage makes, for example "Membership of The Eight". */
        public String claim() { return "Membership of " + roster.group().label(); }

        public String kind() { return roster.evidence().document().kind(); }

        public String id() {
            var passage = roster.evidence();
            return passage.document().documentId() + "#" + passage.section() + ":" + passage.startOffset();
        }

        public String title() { return roster.evidence().document().title(); }

        public String url() { return roster.evidence().document().url(); }

        /** The museum text names this person as a member of the group. */
        public ExtractedClaim evidence() {
            return new ExtractedClaim(EntityRef.wikidata(roster.group().qid()), "named member", name, null,
                    List.of(roster.evidence()), "museum roster review", "1", "", 1.0, List.of());
        }
    }

    @Override public String purpose() { return "Find Wikidata people named in member lists"; }
    @Override public String queryType() { return "Wikidata"; }
    @Override public String skeleton() { return "Member list names → people with an exact Wikidata label or alias"; }
    @Override public Map<String, String> parameters() { return Map.of("Group", group.group().label()); }

    @Override public List<Member> execute(QueryContext context) throws Exception {
        var names = group.rosters().stream().flatMap(roster -> roster.names().stream()).distinct().toList();
        var bindings = new ArrayList<WikidataBinding>();
        for (int first = 0; first < names.size(); first += 30) {
            context.cancellation().throwIfCancelled();
            var batch = names.subList(first, Math.min(first + 30, names.size()));
            String query = WikidataQueryBuilder.peopleNamed(batch, ROW_LIMIT + 1);
            bindings.addAll(context.step("Match named people", queryType(), query,
                    Map.of("Names", String.join(", ", batch)), step -> {
                        var rows = WikidataAccess.sparql(context, Datasource.WIKIDATA).query(query);
                        if (rows.size() > ROW_LIMIT) {
                            throw new IOException("Too many Wikidata name matches to review together.");
                        }
                        return rows;
                    }));
        }
        return match(group, bindings);
    }

    @Override public int rowCount(List<Member> result) { return result.size(); }

    static List<Member> match(Candidate group, List<WikidataBinding> bindings) {
        var names = new LinkedHashMap<String, List<Citation>>();
        var choices = new LinkedHashMap<String, Map<String, Identity>>();
        for (var roster : group.rosters()) {
            for (String name : roster.names()) {
                names.computeIfAbsent(name, ignored -> new ArrayList<>()).add(new Citation(roster, name));
            }
            // Explicit Wikidata membership provides an additional identity match for this name.
            for (var member : roster.matches()) {
                choices.computeIfAbsent(member.name(), ignored -> new LinkedHashMap<>())
                        .putIfAbsent(member.qid(), new Identity(member.qid(), member.name(), ""));
            }
        }
        for (var row : bindings) {
            String name = row.value("museumName");
            String qid = row.qid("person");
            if (!names.containsKey(name) || !WikidataIds.isQid(qid)) continue;
            String label = row.value("label");
            if (label == null || label.isBlank()) label = name;
            choices.computeIfAbsent(name, ignored -> new LinkedHashMap<>())
                    .put(qid, new Identity(qid, label, row.value("description")));
        }
        return names.entrySet().stream().map(entry -> new Member(entry.getKey(),
                List.copyOf(choices.getOrDefault(entry.getKey(), Map.of()).values()),
                entry.getValue().stream().distinct().toList())).toList();
    }
}
