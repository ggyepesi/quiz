package domain.build;

import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.PoolCopy;
import domain.config.EntityRepresentations;
import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.config.PopulationSelection;
import domain.datasource.schema.FieldType;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import wikidata.WikidataIds;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Selects the roots of a publication. Reference records on retained members stay intact. */
final class PublishedPopulationMembers {
    private PublishedPopulationMembers() { }

    static List<WikidataDynamicObject> select(GeneratedProjectModel model, PopulationSelection population,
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
        int restored = retainForwardTargets(model, population, candidates, omitted);
        log.message(population.name() + ": " + omitted.size()
                + " separately listed members omitted using " + population.className() + "." + field + ".\n");
        if (restored > 0) {
            log.message("Kept " + restored + " members needed by other configured references.\n");
        }
        if (!retained.isEmpty()) {
            log.message("Kept members whose reference links form a chain, cycle, or multiple matches: "
                    + String.join(", ", named(candidates, retained)) + ".\n");
        }
        if (omitted.isEmpty()) return candidates;
        var published = PoolCopy.deepCopy(candidates.stream()
                .filter(value -> !omitted.contains(value.qid())).toList());
        var reachable = WikidataObjectGraph.reachable(published);
        // Keep the remaining records as values without admitting them again on import.
        reachable.stream().filter(value -> omitted.contains(value.qid()))
                .forEach(value -> value.retractClassMembership(population.className()));
        EntityFieldTypeConstraints.apply(model, reachable, log);
        return published;
    }

    private static int retainForwardTargets(GeneratedProjectModel model, PopulationSelection population,
                                            List<WikidataDynamicObject> candidates, Set<String> omitted) {
        if (omitted.isEmpty()) return 0;
        Map<String, List<WikidataDynamicObject>> omittedCopies = new LinkedHashMap<>();
        var pending = new ArrayDeque<WikidataDynamicObject>();
        for (var candidate : candidates) {
            if (omitted.contains(candidate.qid())) {
                omittedCopies.computeIfAbsent(candidate.qid(), ignored -> new ArrayList<>()).add(candidate);
            } else {
                pending.addLast(candidate);
            }
        }
        Map<WikidataDynamicObject, Boolean> visited = new IdentityHashMap<>();
        String membership = population.className();
        int restored = 0;
        while (!pending.isEmpty()) {
            var owner = pending.removeFirst();
            boolean ownerOmitted = omitted.contains(owner.qid());
            Boolean previouslyOmitted = visited.put(owner, ownerOmitted);
            if (previouslyOmitted != null && previouslyOmitted == ownerOmitted) continue;
            var ownerClasses = owner.directClassNames();
            String primaryType = owner.typeName();
            if (ownerOmitted) {
                omittedCopies.get(owner.qid()).add(owner);
                // A nested record can require targets through the roles it still has.
                ownerClasses = withoutMembership(ownerClasses, membership);
                if (membership.equals(primaryType)) primaryType = null;
            }
            Set<String> checkedFields = new LinkedHashSet<>();
            for (var ownerClass : model.classesOf(ownerClasses, primaryType)) {
                for (var field : ownerClass.effectiveFields(model)) {
                    // Inverses describe the published population after omitting a member.
                    // They cannot require that member to remain in the population.
                    if (field == null || field.type() != FieldType.ENTITY || !checkedFields.add(field.name())
                            || field.mapping().productionKind() == FieldProductionKind.INVERT) continue;
                    String expected = field.entityClassName();
                    if (model.findClass(expected) == null) continue;
                    for (var value : values(owner.get(field.name()))) {
                        if (!(value instanceof WikidataDynamicObject target)) continue;
                        var targetClasses = target.directClassNames();
                        if (!EntityRepresentations.fieldAccepts(model, expected, targetClasses)) continue;
                        if (omitted.contains(target.qid())) {
                            var remaining = withoutMembership(targetClasses, membership);
                            if (!EntityRepresentations.fieldAccepts(model, expected, remaining)) {
                                // The omission field keeps compatible nested records but cannot admit them.
                                if (field.name().equals(population.omitMembersListedIn())) continue;
                                omitted.remove(target.qid());
                                pending.addAll(omittedCopies.remove(target.qid()));
                                restored++;
                            }
                        }
                        pending.addLast(target);
                    }
                }
            }
        }
        return restored;
    }

    private static Set<String> withoutMembership(Set<String> classes, String membership) {
        if (!classes.contains(membership)) return classes;
        var remaining = new LinkedHashSet<>(classes);
        remaining.remove(membership);
        return remaining;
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
