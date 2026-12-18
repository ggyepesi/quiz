package domain.compile.transform;

import domain.config.EntityBound;
import domain.config.LinkPopulationBound;
import wikidata.QualifierCondition;
import wikidata.WikidataIds;

import java.util.List;

/**
 * A Load-time construct: load a property's STATEMENTS (not just the direct
 * claim) with their qualifiers, as nested statement objects on each entity.
 *
 * <p>The direct claim {@code ?film wdt:P166 ?award} loses everything but the
 * award. The statement path {@code ?film p:P166 ?st . ?st ps:P166 ?award} lets
 * us also read {@code ?st pq:P585 ?year} (ceremony year), {@code pq:P1686 ?for}
 * (for-work). This config drives {@link QualifierLoader}, which attaches one
 * {@code statementType} object per statement under {@code entityType.statementField},
 * holding the main value under {@code valueField} plus each qualifier.
 *
 * <p>e.g. {@code QualifierLoadConfig("Film", "P166", "awards", "AwardStatement",
 * "award", [P585→year YEAR, P1686→forWork ENTITY])}. A {@code reify(promote)}
 * construct then lifts those statements into top-level {@code Nomination} events.
 */
public record QualifierLoadConfig(
        String entityType,
        String propertyPid,
        String statementField,
        String statementType,
        String valueField,
        EntityBound objectBound,
        EntityBound subjectBound,
        List<Qualifier> qualifiers,
        List<String> discoveryValueQids,
        boolean discoverSubjects,
        String valueDomainName,
        LinkPopulationBound.Publication linkPopulation,
        QualifierCondition qualifierCondition,
        boolean keepIndividualStatements) {

    public QualifierLoadConfig(String entityType, String propertyPid,
            String statementField, String statementType, String valueField,
            EntityBound objectBound, EntityBound subjectBound, List<Qualifier> qualifiers,
            List<String> discoveryValueQids, boolean discoverSubjects, String valueDomainName,
            LinkPopulationBound.Publication linkPopulation, QualifierCondition qualifierCondition) {
        this(entityType, propertyPid, statementField, statementType, valueField, objectBound,
                subjectBound, qualifiers, discoveryValueQids, discoverSubjects, valueDomainName,
                linkPopulation, qualifierCondition, false);
    }

    QualifierLoadConfig withProperty(String property) {
        return new QualifierLoadConfig(entityType, property, statementField, statementType,
                valueField, objectBound, subjectBound, qualifiers, discoveryValueQids,
                discoverSubjects, valueDomainName, linkPopulation, qualifierCondition, keepIndividualStatements);
    }

    /** A statement load without a cross-domain link bound. */
    public QualifierLoadConfig(String entityType, String propertyPid,
            String statementField, String statementType, String valueField,
            EntityBound objectBound, EntityBound subjectBound, List<Qualifier> qualifiers,
            List<String> discoveryValueQids, boolean discoverSubjects, String valueDomainName) {
        this(entityType, propertyPid, statementField, statementType, valueField, objectBound,
                subjectBound, qualifiers, discoveryValueQids, discoverSubjects, valueDomainName, null, null);
    }

    /** Full form with an unbounded subject — the shape everything had before a
     *  subject could be bounded at all. */
    public QualifierLoadConfig(String entityType, String propertyPid,
            String statementField, String statementType, String valueField,
            EntityBound objectBound, List<Qualifier> qualifiers,
            List<String> discoveryValueQids, boolean discoverSubjects,
            String valueDomainName) {
        this(entityType, propertyPid, statementField, statementType, valueField,
                objectBound, EntityBound.unbounded(), qualifiers, discoveryValueQids,
                discoverSubjects, valueDomainName);
    }

    /** Previous canonical form: one value domain both discovers subjects and filters
     *  their statements. Explicit vocabularies intentionally retain that behaviour. */
    public QualifierLoadConfig(String entityType, String propertyPid,
            String statementField, String statementType, String valueField,
            EntityBound objectBound, List<Qualifier> qualifiers,
            boolean discoverSubjects, String valueDomainName) {
        this(entityType, propertyPid, statementField, statementType, valueField,
                objectBound, EntityBound.unbounded(), qualifiers,
                objectBound.kind() == EntityBound.Kind.EXPLICIT
                        ? objectBound.qids() : List.of(),
                discoverSubjects, valueDomainName);
    }

    /** Subjects already exist in the pool: no discovery, no named domain. */
    public QualifierLoadConfig(String entityType, String propertyPid,
            String statementField, String statementType, String valueField,
            EntityBound objectBound, List<Qualifier> qualifiers) {
        this(entityType, propertyPid, statementField, statementType, valueField,
                objectBound, qualifiers, false, "");
    }

    /** An end with no bound at all: every value of the property is accepted. */
    public QualifierLoadConfig(String entityType, String propertyPid,
            String statementField, String statementType, String valueField,
            List<Qualifier> qualifiers) {
        this(entityType, propertyPid, statementField, statementType, valueField,
                EntityBound.unbounded(), qualifiers, false, "");
    }

    /** A human label for where the value domain came from (a VOCABULARY Selection
     *  name), for the discovery log; blank => describe it generically. */
    public String valueDomainLabel() {
        if (valueDomainName != null && !valueDomainName.isBlank()) {
            return "Selection '" + valueDomainName + "'";
        }
        // "Seeds" only where they seed something. Every config carries discovery
        // values — the compatibility constructors set them to the accepted values —
        // so their presence says nothing; discovering subjects with a domain that
        // does not also filter them is what makes a value a seed.
        if (discoversOnly()) {
            return discoveryValueQids.size() + " discovery seed(s)";
        }
        return switch (objectBound.kind()) {
            case RELATION -> "objects matching " + objectBound.relationPid()
                    + (objectBound.includeDescendants() ? "/P279*" : "")
                    + " = " + String.join(", ", objectBound.qids());
            case EXPLICIT -> objectBound.qids().size() + " allowed values";
            case VOCABULARY -> "Selection '" + objectBound.selectionName() + "'";
            case UNBOUNDED -> "unbounded objects";
        };
    }

    /** Whether the value domain finds subjects without also filtering their
     *  statements — the seeded-target-class case, as opposed to a vocabulary that
     *  does both jobs. */
    public boolean discoversOnly() {
        return discoverSubjects() && hasDiscoveryValueQids() && !objectBound.bounded();
    }

    /**
     * How the object end is bounded — EXPLICIT QIDs (e.g. the 59 Oscar categories),
     * the instances of a type (e.g. Q19020 "Academy Awards", dropping every other
     * award a winner received), or unbounded.
     *
     * <p>These were two independent fields and both could be set, in which case the
     * QIDs won and the type filter did nothing without saying so. One value cannot
     * be in two states, so there is no longer a rule to get wrong.
     */
    public EntityBound objectBound() {
        return objectBound;
    }

    /** Values used only to find the initial statement subjects. They need not be the
     *  accepted statement-value domain: a seeded Position may discover its holders,
     *  after which every P39 statement of those holders is materialized. */
    public boolean hasDiscoveryValueQids() {
        return discoveryValueQids != null && !discoveryValueQids.isEmpty();
    }

    public enum Kind {
        /** Resolve the qualifier to a labelled entity (e.g. P1686 for-work). */
        ENTITY,
        /** A time qualifier reduced to its 4-digit year (e.g. P585) — enough for a
         *  ceremony, and wrong for anything a day belongs to. */
        YEAR,
        /** A time qualifier kept whole: the precision the value states, and the
         *  calendar it states it in. A reign beginning on 25 December 1000 is a day
         *  in the Julian calendar, and {@link YEAR} would keep neither fact. */
        DATE,
        /** A raw literal qualifier kept as a string. */
        STRING
    }

    /**
     * @param multi the qualifier repeats on one statement (e.g. P2453 nominee for a
     *              shared award lists every co-nominee) — collect ALL values into a
     *              list instead of keeping one. Driven by the model field's
     *              "Count: List" cardinality.
     */
    /**
     * @param language for a monolingual-text value, the language to keep. Blank keeps
     *                 every wording, which is the only honest answer when none was
     *                 asked for. Ignored by the other kinds, whose values state no
     *                 language of their own.
     */
    public record Qualifier(String pid, String fieldName, Kind kind, boolean multi,
                            String language) {
        public Qualifier {
            language = language == null ? "" : language.trim();
        }

        public Qualifier(String pid, String fieldName, Kind kind, boolean multi) {
            this(pid, fieldName, kind, multi, "");
        }

        /** Back-compat single-valued form. */
        public Qualifier(String pid, String fieldName, Kind kind) {
            this(pid, fieldName, kind, false, "");
        }
    }

    public boolean valid() {
        return entityType != null && !entityType.isBlank()
                && propertyPid != null && WikidataIds.isPid(propertyPid)
                && statementField != null && !statementField.isBlank();
    }
}
