package domain.datasource.api.acquisition;

import domain.datasource.EntityRef;

import java.util.List;

/**
 * A provider-neutral condition on a relation statement: the statement must carry
 * {@code relationId} with one of {@code values}. Providers translate this into their
 * native statement model (for Wikidata, a qualifier property and its allowed entities).
 * An absence condition requires the qualifier to be missing.
 */
public record RelationCondition(String relationId, List<EntityRef> values, boolean absent) {

    public RelationCondition(String relationId, List<EntityRef> values) {
        this(relationId, values, false);
    }

    public RelationCondition {
        relationId = relationId == null ? "" : relationId.trim();
        values = List.copyOf(values == null ? List.of() : values);
        if (relationId.isBlank()) {
            throw new IllegalArgumentException("A relation condition needs a relation id");
        }
        if (!absent && values.isEmpty()) {
            throw new IllegalArgumentException("A relation condition needs allowed values");
        }
        if (absent && !values.isEmpty()) {
            throw new IllegalArgumentException("An absent qualifier has no allowed values");
        }
    }
}
