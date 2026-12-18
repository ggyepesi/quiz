package domain.config;

import java.util.ArrayList;
import java.util.List;

/**
 * How a class is canonicalized: how to derive its stable {@code identifier} and
 * its human {@code displayName}. These are rules ON the class, not stored
 * {@code name}/{@code qid} data fields — see docs/canonicalization-model.md.
 *
 * <p>It no longer says which identity REGIME a class is in. That follows from how the
 * class is built, which {@link ClassKind} already states — so this holds the rules that
 * regime needs: the natural key for a class that derives one, and how a display name is
 * composed for any class that does not simply take the source's label.
 */
public class CanonicalSpec {

    public enum DuplicatePolicy {
        /** Preserve the preferred complete copy. This is the historic behaviour. */
        KEEP_ONE {
            @Override public String toString() { return "Keep one"; }
        },
        /** Preserve scalar values from the preferred copy and union collection values. */
        MERGE_RECORDS {
            @Override public String toString() { return "Merge records"; }
        }
    }


    public enum DisplayNameMode {
        /** Wikidata label (entities only). */
        LABEL,
        /** A single-valued field's value (or a single reference's displayName). */
        FIELD,
        /** A template composing several fields, e.g. {@code "{nominee} · {year}"}. */
        TEMPLATE
    }


    // Identity for STATEMENT classes: the natural-key fields (the grain), in order.
    // Empty => surrogate. SOURCE and OWNED obtain identity elsewhere.
    private final List<String> keyFields = new ArrayList<>();
    // What happens to a non-key field when several candidates share a key. Absent means
    // nobody chose, and the cardinality default applies — which is safe precisely
    // because both defaults can only keep or report. See canonical.Reduction.
    private final java.util.Map<String, canonical.Reduction> reductions =
            new java.util.LinkedHashMap<>();
    // What becomes of a candidate whose key cannot be computed. Beside the key, because
    // it decides whether the candidate takes part at all.
    private canonical.MissingKeyPolicy missingKeyPolicy =
            canonical.MissingKeyPolicy.defaultPolicy();
    private DuplicatePolicy duplicatePolicy = DuplicatePolicy.KEEP_ONE;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
    private boolean keepIndividualStatements;

    private DisplayNameMode displayNameMode = DisplayNameMode.LABEL;
    private String displayNameField = "";       // DisplayNameMode.FIELD
    private String displayNameTemplate = "";    // DisplayNameMode.TEMPLATE
    private String labelLanguage = wikidata.WikidataLanguageDefaults.CODE;

    // Which collection field marks the CANONICAL copy of a reified statement (#92).
    // Blank => fall back to structural inference; see primaryListField().
    private String primaryListField = "";


    public CanonicalSpec() {}



    /** The natural-key fields for a STATEMENT class (mutable). */
    /** The chosen reduction per field; absent means the cardinality default applies. */
    public java.util.Map<String, canonical.Reduction> reductions() {
        return reductions;
    }

    public canonical.MissingKeyPolicy missingKeyPolicy() {
        return missingKeyPolicy == null
                ? canonical.MissingKeyPolicy.defaultPolicy() : missingKeyPolicy;
    }

    public void missingKeyPolicy(canonical.MissingKeyPolicy value) {
        missingKeyPolicy = value == null
                ? canonical.MissingKeyPolicy.defaultPolicy() : value;
    }

    public List<String> keyFields() { return keyFields; }

    public boolean keepIndividualStatements() { return keepIndividualStatements; }

    public void keepIndividualStatements(boolean value) { keepIndividualStatements = value; }

    public DuplicatePolicy duplicatePolicy() {
        return duplicatePolicy == null ? DuplicatePolicy.KEEP_ONE : duplicatePolicy;
    }

    public CanonicalSpec duplicatePolicy(DuplicatePolicy policy) {
        duplicatePolicy = policy == null ? DuplicatePolicy.KEEP_ONE : policy;
        return this;
    }

    /**
     * Which collection field marks the canonical copy of a reified statement (#92).
     *
     * <p>Wikidata records a shared award on every recipient, so the same nomination
     * arrives once per endpoint. The copy that carries the full recipient LIST is the
     * complete one; the copies that carry only an inverse reference are denormalized
     * duplicates and are dropped. Which field that is used to be inferred — "the first
     * multi-valued entity qualifier" — so a class with two such qualifiers had the
     * answer decided by field order, silently. It belongs here, next to
     * {@link #keyFields()}: both are how the class decides which record is the real one.
     *
     * <p>Blank keeps the structural inference, which is what every model saved before
     * this declaration existed relies on.
     */
    public String primaryListField() { return primaryListField; }

    public CanonicalSpec primaryListField(String field) {
        this.primaryListField = field == null ? "" : field.trim();
        return this;
    }

    public DisplayNameMode displayNameMode() { return displayNameMode; }

    public CanonicalSpec displayNameMode(DisplayNameMode mode) {
        this.displayNameMode = mode == null ? DisplayNameMode.LABEL : mode;
        return this;
    }

    public String displayNameField() { return displayNameField; }

    public CanonicalSpec displayNameField(String field) {
        this.displayNameField = field == null ? "" : field.trim();
        return this;
    }

    public String displayNameTemplate() { return displayNameTemplate; }

    public CanonicalSpec displayNameTemplate(String template) {
        this.displayNameTemplate = template == null ? "" : template;
        return this;
    }

    public String labelLanguage() { return labelLanguage; }

    public CanonicalSpec labelLanguage(String language) {
        this.labelLanguage = language == null || language.isBlank()
                ? wikidata.WikidataLanguageDefaults.CODE : language.trim();
        return this;
    }

    public CanonicalSpec copy() {
        CanonicalSpec c = new CanonicalSpec();
        c.keyFields.addAll(keyFields);
        c.duplicatePolicy = duplicatePolicy();
        c.keepIndividualStatements = keepIndividualStatements;
        c.displayNameMode = displayNameMode;
        c.displayNameField = displayNameField;
        c.displayNameTemplate = displayNameTemplate;
        c.labelLanguage = labelLanguage;
        c.primaryListField = primaryListField;
        c.reductions.putAll(reductions);
        c.missingKeyPolicy = missingKeyPolicy();
        return c;
    }
}
