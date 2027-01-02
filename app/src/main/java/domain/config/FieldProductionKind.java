package domain.config;

public enum FieldProductionKind {
    INLINE_VALUE,
    DELAYED_ENTITY_FIELD,
    CHILD_OBJECTS,
    /** One component object composed from the owning entity itself. */
    OWNED_COMPONENT,
    /** On a statement class, copy the entity carrying the reified statement.
     *  This is a first-class source, not a missing-qualifier fallback. */
    STATEMENT_SUBJECT,
    /** On a statement class, copy the main value of the reified statement.
     *  The statement class owns the property; this field only declares where its
     *  object is stored. */
    STATEMENT_OBJECT,
    /** Read this statement class as reciprocal maps, keeping the endpoints as keys. */
    STATEMENT_SUBJECT_MAP,
    STATEMENT_OBJECT_MAP,
    /** On a statement class, assemble a symmetric participant collection from the
     * statement subject plus the configured entity qualifier values. */
    STATEMENT_PARTICIPANTS,
    /** DERIVED, not fetched: this field is the inverse of a forward reference on
     *  the referenced class — built in memory from data already generated, with no
     *  query. E.g. {@code Category.nominees} = the reverse of
     *  {@code Oscarnominations.categories}. */
    INVERT,
    /** DERIVED, not fetched: a collection assembled from the values already present
     *  at one or more field paths on the same instance. Source order is retained and
     *  duplicate values are removed by their normal identity. */
    UNION,
    /** The card's position among the loaded instances of its declaring class. */
    POPULATION_RANK,
    /** A Boolean derived from whether a reference field has a value. */
    REFERENCE_PRESENT,
    /** DERIVED, not fetched as a value: a BOOLEAN that is true iff a companion
     *  statement ({@code companionProperty[value, roleQualifier]}) exists on this
     *  record's subject with the same value and role. E.g. {@code Nomination.won} =
     *  a P166/P1346 award-received companion to the P1411/P2453 nomination. Generic
     *  field-value match (see CompanionMatcher); the two PIDs are the only inputs. */
    COMPANION_MATCH,
    /** DERIVED, not fetched: on an owned class, the instance at the production site
     *  that produced this one. The system declares exactly one such field per owned
     *  class; it is recognised by this stored kind, never by its name. */
    OWNER_REFERENCE,
    /** A registered datasource call evaluated by the consumer of the field. */
    ON_DEMAND,
    AUTO;

    /** Whether the model itself produces this field from already generated data or
     *  structure, so no datasource fills it. */
    public boolean producedWithinModel() {
        return switch (this) {
            case OWNED_COMPONENT, STATEMENT_SUBJECT, STATEMENT_OBJECT,
                    STATEMENT_SUBJECT_MAP, STATEMENT_OBJECT_MAP,
                    STATEMENT_PARTICIPANTS, INVERT, UNION, POPULATION_RANK, REFERENCE_PRESENT, COMPANION_MATCH,
                    OWNER_REFERENCE -> true;
            case INLINE_VALUE, DELAYED_ENTITY_FIELD, CHILD_OBJECTS, ON_DEMAND, AUTO -> false;
        };
    }

    @Override
    public String toString() {
        return switch (this) {
            case INLINE_VALUE -> "Simple property";
            case DELAYED_ENTITY_FIELD -> "Related entity values";
            case CHILD_OBJECTS -> "Related objects";
            case OWNED_COMPONENT -> "Owned component (QID from owner)";
            case STATEMENT_SUBJECT -> "Statement subject";
            case STATEMENT_OBJECT -> "Statement object";
            case STATEMENT_SUBJECT_MAP -> "Map on the statement subject";
            case STATEMENT_OBJECT_MAP -> "Map on the statement object";
            case STATEMENT_PARTICIPANTS -> "Statement participants";
            case INVERT -> "Invert (reverse of another field)";
            case UNION -> "Union of fields";
            case POPULATION_RANK -> "Rank within class";
            case REFERENCE_PRESENT -> "Has a reference";
            case COMPANION_MATCH -> "Companion match (outcome flag)";
            case OWNER_REFERENCE -> "Owner reference (producing instance)";
            case ON_DEMAND -> "On demand";
            case AUTO -> "Auto";
        };
    }
}
