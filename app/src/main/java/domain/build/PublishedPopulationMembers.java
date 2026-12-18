package domain.build;

import domain.config.PopulationSelection;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import wikidata.WikidataIds;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Selects the roots of a publication. Reference records on retained members stay intact. */
final class PublishedPopulationMembers {
    private PublishedPopulationMembers() { }

    static List<WikidataDynamicObject> select(PopulationSelection population,
            List<WikidataDynamicObject> pool, GenerationLog log) {
        var candidates = pool.stream()
                .filter(object -> object.directClassNames().contains(population.className()))
                .toList();
        String field = population.omitMembersListedIn();
        if (field.isBlank()) return candidates;

        Set<String> candidateIds = new LinkedHashSet<>();
        candidates.stream().map(WikidataDynamicObject::qid).filter(WikidataIds::isQid)
                .forEach(candidateIds::add);
        Map<String, Set<String>> ownersByMember = new LinkedHashMap<>();
        Set<String> owners = new LinkedHashSet<>();
        for (var candidate : candidates) {
            if (!candidateIds.contains(candidate.qid())) continue;
            for (var reference : values(candidate.get(field))) {
                if (reference instanceof WikidataDynamicObject member
                        && !candidate.qid().equals(member.qid()) && candidateIds.contains(member.qid())) {
                    ownersByMember.computeIfAbsent(member.qid(), ignored -> new LinkedHashSet<>())
                            .add(candidate.qid());
                    owners.add(candidate.qid());
                }
            }
        }

        Set<String> omitted = new LinkedHashSet<>();
        Set<String> retained = new LinkedHashSet<>();
        ownersByMember.forEach((member, sources) -> {
            // Only a direct link from a retained member can replace a separate card.
            if (sources.size() == 1 && !owners.contains(member)
                    && !ownersByMember.containsKey(sources.iterator().next())) {
                omitted.add(member);
            } else {
                retained.add(member);
            }
        });
        log.message(population.name() + ": " + omitted.size()
                + " separately listed members omitted using " + population.className() + "." + field + ".\n");
        if (!retained.isEmpty()) {
            log.message("Kept members whose reference links form a chain, cycle, or multiple matches: "
                    + String.join(", ", named(candidates, retained)) + ".\n");
        }
        return candidates.stream().filter(value -> !omitted.contains(value.qid())).toList();
    }

    /** "Name (QID)" for each member, so the log says which taxa were kept. */
    private static List<String> named(List<WikidataDynamicObject> candidates, Set<String> qids) {
        Map<String, String> names = new LinkedHashMap<>();
        for (var candidate : candidates) names.putIfAbsent(candidate.qid(), candidate.getDisplayName());
        return qids.stream().map(qid -> {
            String name = names.get(qid);
            return name == null || name.isBlank() || name.equals(qid) ? qid : name + " (" + qid + ")";
        }).toList();
    }

    private static Collection<?> values(Object fieldValue) {
        return fieldValue instanceof Collection<?> values ? values
                : fieldValue == null ? List.of() : List.of(fieldValue);
    }
}
