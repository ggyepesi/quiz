package domain.datasource.graph;

import domain.datasource.EntityRef;

import java.util.List;
import java.util.Objects;

/** Scope for a closure whose frontier is a place and its governing office. */
public record QualifiedClosureScope(EntityRef startRealm, Relations relations, Types types) {

    public QualifiedClosureScope {
        Objects.requireNonNull(startRealm, "Choose a starting realm");
        Objects.requireNonNull(relations, "Configure the closure's relations");
        Objects.requireNonNull(types, "Configure the closure's scope");
    }

    /** Source relations used for the pair, its classification, and its dated statements. */
    public record Relations(GraphRelation jurisdiction, GraphRelation country, GraphRelation headOfState,
            GraphRelation type, GraphRelation superclass, GraphRelation directs, GraphRelation partOf,
            GraphRelation inception, GraphRelation dissolution, GraphRelation startDate, GraphRelation endDate) {
        public Relations {
            List.of(jurisdiction, country, headOfState, type, superclass, directs, partOf,
                    inception, dissolution, startDate, endDate);
        }
    }

    /** The exact classification values and the maximum number of superclass steps. */
    public record Types(EntityRef sovereign, List<EntityRef> municipalRealms, List<EntityRef> municipalOffices,
            List<EntityRef> heirs, List<EntityRef> dynasties, List<EntityRef> governingBodies,
            List<EntityRef> excludedHeadTypes, int superclassDepth, boolean deferUnidentifiedPairs) {
        public Types {
            Objects.requireNonNull(sovereign, "Choose the sovereign classification");
            municipalRealms = copy(municipalRealms);
            municipalOffices = copy(municipalOffices);
            heirs = copy(heirs);
            dynasties = copy(dynasties);
            governingBodies = copy(governingBodies);
            excludedHeadTypes = copy(excludedHeadTypes);
            if (superclassDepth < 0) throw new IllegalArgumentException("The superclass depth must be non-negative");
        }

        private static List<EntityRef> copy(List<EntityRef> values) {
            return values == null ? List.of() : values.stream().distinct().toList();
        }
    }
}
