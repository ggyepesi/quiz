package domain.datasource.api.acquisition;

import domain.datasource.EntityRef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The bounded entity identities returned by one self-acquiring class population.
 *
 * <p>Unresolved source records are named separately: they are evidence that the source
 * was examined, never anonymous entities invented to make the population look complete.
 */
public record AcquiredPopulation(
        List<EntityRef> members,
        List<String> unresolvedSourceRecords,
        Map<EntityRef, List<PopulationSource>> sources,
        List<Record> records) {

    /** A catalogue member already has a source identity, values and references of its own. */
    public record Record(EntityRef identity, String label, String className,
                         Map<String, Object> values,
                         Map<String, List<EntityRef>> referenceFields,
                         List<PopulationSource> sources) { }

    public AcquiredPopulation(List<EntityRef> members, List<String> unresolvedSourceRecords,
                              Map<EntityRef, List<PopulationSource>> sources) {
        this(members, unresolvedSourceRecords, sources, List.of());
    }

    public AcquiredPopulation(List<EntityRef> members, List<String> unresolvedSourceRecords) {
        this(members, unresolvedSourceRecords, Map.of());
    }

    public AcquiredPopulation {
        members = List.copyOf(members == null ? List.of() : members);
        unresolvedSourceRecords = List.copyOf(
                unresolvedSourceRecords == null ? List.of() : unresolvedSourceRecords);
        var retained = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        for (EntityRef member : members) {
            var citations = sources == null ? null : sources.get(member);
            if (citations != null && !citations.isEmpty()) retained.put(member, List.copyOf(citations));
        }
        sources = Map.copyOf(retained);
        records = List.copyOf(records == null ? List.of() : records);
    }
}
