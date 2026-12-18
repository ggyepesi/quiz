package domain.curation;

/** How a persisted field-value directive is replayed over regenerated base data. */
public enum CorrectionPolicy {
    /** Replace the base value with the reviewed value. */
    REPLACE,
    /** Apply only while the target field has no usable value. */
    FILL_IF_EMPTY,
    /** Add the reviewed value(s) to the target collection without duplicates. */
    ADD_TO_COLLECTION,
    /** Remove the reviewed value(s) without freezing the rest of the collection. */
    REMOVE_FROM_COLLECTION,
    /** Retain source/evidence for the observed value but never write it into an instance. */
    EVIDENCE_ONLY
}
