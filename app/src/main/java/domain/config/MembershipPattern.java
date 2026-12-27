package domain.config;

import domain.datasource.schema.FieldType;

import wikidata.WikidataIds;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A named classification of how a class gathers its members — the "shape" of its
 * membership configuration — so the pattern is explicit and visible (e.g. on the
 * class tree node) instead of having to be inferred from the relation pid + QID
 * sets. Helps the advisor identify which explicitly declared grouping fields may
 * be useful (see {@link MembershipFields}).
 */
public enum MembershipPattern {

    /** No usable membership relation and no seed QIDs yet. */
    UNCONFIGURED("Unconfigured"),
    /** Instances are REIFIED from statements — configured by a statement property
     *  (+ an optional source class or discovered subjects), not by a membership
     *  query. So a statement class is never "Unconfigured". */
    REIFIED("Reified statements"),
    /** A class with no identity of its own: one instance is produced per owning
     *  instance by each ENTITY field marked OWNED_COMPONENT, carrying that owner's
     *  identifier. Being owned is a property of the CLASS; WHERE it is produced is a
     *  property of the field, and a class may be produced at several sites. */
    OWNED_COMPONENT("Owned class"),
    /** Members are grouped offline from another modeled class. */
    AGGREGATED("Aggregate class"),
    GRAPH("Graph constraint"),
    MATERIALIZED_TRANSFORM("Materialized by saved transformation"),
    POPULATION("Saved population"),
    /** A datasource operation independently acquires the class's members. */
    DATASOURCE("Datasource population"),
    /** A referenced-only ("identity holder") class: it has no membership rule of its
     *  own — its members are DERIVED as the range of a field that targets it (an
     *  entity at the value-end of that field's property). Complete the moment a field
     *  points at it, so never "Unconfigured". Requires project context to detect (see
     *  {@link #of(GeneratedClassModel, GeneratedProjectModel)}). */
    REFERENCED("Referenced only"),
    /** Members are not queried at all: an evidence rule assigns this class to entities
     *  already in the pool (P31 = Q5 → Person). Configured, but by classification rather
     *  than by a membership query — so it must not read as "Unconfigured". */
    EVIDENCE_KIND("Evidence-derived kind"),
    /** Members are inherited from the base and classified locally by whether their
     * QID is inside or outside one saved PopulationSelection. */
    POPULATION_SUBCLASS("Population-derived subclass"),
    /** Members are the base class's members that also satisfy this subclass's
     * property/value condition: the base's population query, narrowed by the condition
     * (Norse realms are the Norse locations that are part of Norse cosmology). It has a
     * population, so it is never "Unconfigured", and it is queried, not classified
     * locally. */
    CONDITIONED_SUBCLASS("Subclass by condition"),
    /** {@code P31 = Qx} — every member is the same single type. */
    SINGLE_TYPE("Single type"),
    /** {@code P31 ∈ {type, subtypes…}} — members span several (sub)types. */
    MULTI_TYPE("Type + subtypes"),
    /** {@code <relation> → one target} (a non-P31 relation to a single entity). */
    SINGLE_TARGET_RELATION("Single-target relation"),
    /** {@code <relation> → {target set}} (e.g. P1411 → award categories). */
    MULTI_TARGET_RELATION("Multi-target relation"),
    /** Members carry a statement admitted by a qualifier condition; its main value
     * may be unrestricted (P528 with P972 = Bright Star Catalogue). */
    QUALIFIED_STATEMENT("Qualified-statement membership"),
    /** Members are an explicit curated QID list (seed QIDs). */
    SEEDED("Seeded");

    /**
     * Wikidata's "instance of". Not a default and not a choice: wherever a filter is
     * defined as being about what an entity IS — a subtype discriminator, an excluded
     * type — this is the property that says so, whatever relation the class's own
     * membership happens to use. {@link #DEFAULT_PROPERTY} is the separate fact that a
     * membership with nothing configured falls back to the same property, and the two
     * are only equal by coincidence of Wikidata's modelling.
     */
    public static final String INSTANCE_OF = "P31";

    /**
     * The property a membership is by when nothing says otherwise: instance of.
     *
     * <p>A named default, because the literal was doing four different jobs — the value
     * a reader is shown, the value read when none is stored, the label beside it, and a
     * question about what KIND of membership this is. The first three are this constant
     * and {@link #DEFAULT_PROPERTY_LABEL}; the fourth is {@link #relational(String)},
     * which is not a literal problem and must not be solved as one.
     */
    public static final String DEFAULT_PROPERTY = INSTANCE_OF;

    /** What {@link #DEFAULT_PROPERTY} is called. */
    public static final String DEFAULT_PROPERTY_LABEL = "instance of";

    /**
     * Whether a membership on this property relates its members to something OTHER than
     * their type.
     *
     * <p>This is the question {@code equals("P31")} was being asked to answer in four
     * places, and it is a question about the membership, not about a string: a class
     * whose members are "the entities that won this award" has targets, qualifiers and a
     * target field, and one whose members are "the entities of this type" has none of
     * them. Reading it off the literal meant every place that asked had to know that P31
     * means by-type, and a blank property means P31.
     */
    public static boolean relational(String propertyPid) {
        String pid = clean(propertyPid);
        return WikidataIds.isPid(pid) && !pid.equals(DEFAULT_PROPERTY);
    }

    /** Whether THIS pattern relates its members to something other than their type. */
    public boolean relational() {
        return this == SINGLE_TARGET_RELATION || this == MULTI_TARGET_RELATION
                || this == QUALIFIED_STATEMENT;
    }

    /**
     * Whether this class receives members by classifying entities already acquired for
     * another class, rather than by executing a population source of its own.
     *
     * <p>This is one population decision shared by source-plan construction and runtime
     * resolution. If either path independently lists these patterns, a locally classified
     * subclass can once again inherit its base's query in one path but not the other.</p>
     */
    public boolean classifiedLocally() {
        return this == EVIDENCE_KIND || this == POPULATION_SUBCLASS;
    }

    /**
     * An unconfigured class with a concrete descendant contributes schema only. It has no
     * direct members to preserve: instances carry the concrete descendant stamp instead.
     */
    public static boolean schemaOnlyBase(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz == null || project == null || of(clazz, project) != UNCONFIGURED) {
            return false;
        }
        return hasConfiguredDescendant(clazz, project);
    }

    /** Navigation treats an unpopulated base used only to type already-loaded group members
     * as a superclass, not as another population of its own. This is not a save or admission rule. */
    public static boolean superclassOnlyInConfiguration(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (schemaOnlyBase(clazz, project)) return true;
        if (clazz == null || project == null || of(clazz, project) != REFERENCED
                || !hasConfiguredDescendant(clazz, project)) return false;
        // A corroborated member field links compatible instances already admitted elsewhere.
        // An ordinary field naming the same class may still produce its own referents.
        return project.classes().stream().allMatch(owner -> owner.fields().stream()
                .filter(field -> project.resolveClass(field.entityDeclarationId(), field.entityClassName()) == clazz)
                .allMatch(field -> GroupTemplate.suppliesMembers(project, owner, field.name())
                        && field.corroboratedMembership()));
    }

    private static boolean hasConfiguredDescendant(GeneratedClassModel clazz, GeneratedProjectModel project) {
        String name = clean(clazz.className());
        return !name.isEmpty() && project.classes().stream()
                .filter(java.util.Objects::nonNull)
                .filter(candidate -> of(candidate, project) != UNCONFIGURED)
                .anyMatch(candidate -> inheritsFrom(candidate, name, project,
                        new java.util.LinkedHashSet<>()));
    }

    /** A property/value subclass condition over a base that has a population of its
     *  own: the subclass's members come from that population, narrowed. */
    private static boolean conditionsAPopulatedBase(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz == null || project == null || !clazz.hasBase()) return false;
        SubclassCondition condition = clazz.subclassCondition();
        if (condition.kind() != SubclassCondition.Kind.PROPERTY_VALUE
                || !condition.configured()) return false;
        GeneratedClassModel base = project.findClass(clazz.baseClassName());
        if (base == null || base == clazz) return false;
        return PopulationSourceBindings.hasNarrowableWikidataPopulation(base);
    }

    private static boolean inheritsFrom(
            GeneratedClassModel candidate, String ancestor,
            GeneratedProjectModel project, Set<String> visited) {
        if (candidate == null) return false;
        String name = clean(candidate.className());
        if (name.isEmpty() || !visited.add(name)) return false;
        String base = clean(candidate.baseClassName());
        if (base.isEmpty()) return false;
        return base.equals(ancestor)
                || inheritsFrom(project.findClass(base), ancestor, project, visited);
    }

    private final String label;

    MembershipPattern(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Where a referenced-only class's membership is derived from: the field that
     *  targets it, its owner class, and the property (direct or qualifier) whose
     *  range the class IS. */
    public record DerivedFrom(String ownerClass, String fieldName, String pid) {}
    public record OwnedBy(String ownerClass, String fieldName) {}

    /** Project-aware classification: a class with no membership of its own is
     *  REFERENCED (an identity holder) when some field targets it; otherwise falls
     *  back to the single-argument {@link #of(GeneratedClassModel)}. */
    public static MembershipPattern of(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz != null && clazz.ownedClass()) {
            return OWNED_COMPONENT;
        }
        if (clazz != null && clazz.classKind() == ClassKind.AGGREGATE) {
            return AGGREGATED;
        }
        if (clazz != null && clazz.classKind() == ClassKind.GRAPH) return GRAPH;
        if (clazz != null && clazz.materializedByTransformation()) {
            return MATERIALIZED_TRANSFORM;
        }
        if (clazz != null && clazz.hasBase()
                && clazz.subclassCondition().populationBased()
                && clazz.subclassCondition().configured()) return POPULATION_SUBCLASS;
        MembershipPattern base = of(clazz);
        if (base == UNCONFIGURED && conditionsAPopulatedBase(clazz, project)) {
            return CONDITIONED_SUBCLASS;
        }
        if (base != UNCONFIGURED) {
            return base;
        }
        if (!ownedBy(clazz, project).isEmpty()) {
            return OWNED_COMPONENT;
        }
        // REFERENCED first: being a field's target drives real machinery (role
        // inference, referent field loads), which an evidence rule does not.
        if (derivedFrom(clazz, project) != null) {
            return REFERENCED;
        }
        if (clazz != null && project != null && project.selections().stream()
                .anyMatch(selection -> selection instanceof PopulationSelection population
                        && population.className().equalsIgnoreCase(clazz.className()))) {
            return POPULATION;
        }
        return kindRule(clazz, project) == null ? base : EVIDENCE_KIND;
    }

    /**
     * The Wikidata type its entities ARE, for the tools that need one to sample or to
     * discover properties against.
     *
     * <p>The declared membership type where the class has one; otherwise the evidence a
     * kind rule classifies by (P31 = Q5 → Person). An evidence-derived kind is stamped,
     * never queried, so it declares no membership source — but its rule already says
     * what those entities are, and asking the class to ALSO declare a membership query
     * would turn a stamped kind into an extracted one. Blank when nothing says.
     */
    public static String typeQid(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz == null) return "";
        EntityBound membership = project == null
                ? clazz.membership() : clazz.effectiveMembership(project);
        if (!membership.qids().isEmpty()) return clean(membership.qids().get(0));
        EntityKindRule rule = kindRule(clazz, project);
        if (rule != null) {
            for (String evidence : rule.evidenceQids()) {
                String qid = clean(evidence);
                if (!qid.isEmpty()) return qid;
            }
        }
        return "";
    }

    /**
     * The class whose ENTITIES a component's instances actually are — itself, unless it
     * is an owned component, in which case the owner, and so on up a chain of components.
     *
     * <p>A component has no members of its own: one is made per owning instance and
     * carries the OWNER's identifier, which is exactly why its fields load properties
     * from the owner's QID. So every question asked of the Wikidata entities behind a
     * component — what properties do they have, what does a sample look like — has to be
     * asked of the class that supplies those entities. Null when the chain never reaches
     * one (an unowned component).
     */
    public static GeneratedClassModel owningEntityClass(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        List<GeneratedClassModel> bearers = owningEntityClasses(clazz, project);
        return bearers.size() == 1 ? bearers.getFirst() : null;
    }

    /**
     * Every class whose entities stand behind this one, over ALL production sites.
     *
     * <p>One entry is the answer. Several means the owned class is produced from
     * different kinds of entity — {@code Person.fullname} and {@code Organisation.legalName}
     * — and no single type speaks for it: the sites disagree, and a caller must say so
     * rather than take whichever was declared first. Note that two sites on the SAME
     * owner ({@code Person.fullname}, {@code Person.birthName}) agree perfectly; it is
     * the owner's kind that matters here, not the number of sites. Empty for an owned
     * class nothing produces.
     */
    public static List<GeneratedClassModel> owningEntityClasses(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        java.util.LinkedHashMap<String, GeneratedClassModel> bearers =
                new java.util.LinkedHashMap<>();
        collectOwningEntityClasses(clazz, project, bearers,
                new java.util.LinkedHashSet<>());
        return List.copyOf(bearers.values());
    }

    private static void collectOwningEntityClasses(
            GeneratedClassModel clazz, GeneratedProjectModel project,
            java.util.Map<String, GeneratedClassModel> bearers,
            java.util.Set<String> visiting) {
        if (clazz == null || project == null) return;
        if (of(clazz, project) != OWNED_COMPONENT) {
            bearers.putIfAbsent(clean(clazz.className()), clazz);
            return;
        }
        if (!visiting.add(clean(clazz.className()))) return;   // cyclic model
        for (OwnedBy site : ownedBy(clazz, project)) {
            collectOwningEntityClasses(
                    project.findClass(site.ownerClass()), project, bearers, visiting);
        }
        visiting.remove(clean(clazz.className()));
    }

    /**
     * Every class that is produced as a PART of another.
     *
     * <p>A part has no independent existence — one is made per owning instance, carrying
     * that owner's identifier — so it is not a thing to list beside the classes that do.
     * The web already knows this and does not serve them; this is the same rule, asked
     * once, for the views that show instances.
     */
    public static List<String> partClassNames(GeneratedProjectModel project) {
        if (project == null) return List.of();
        List<String> parts = new java.util.ArrayList<>();
        for (GeneratedClassModel clazz : project.classes()) {
            if (clazz == null) continue;
            String name = clean(clazz.className());
            if (!name.isEmpty() && of(clazz, project) == OWNED_COMPONENT
                    && !parts.contains(name)) {
                parts.add(name);
            }
        }
        return List.copyOf(parts);
    }

    /** Field-defined production sites; the target class carries no duplicate owner config. */
    public static List<OwnedBy> ownedBy(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz == null || project == null) return List.of();
        String target = clean(clazz.className());
        if (target.isEmpty()) return List.of();
        java.util.ArrayList<OwnedBy> sites = new java.util.ArrayList<>();
        for (GeneratedClassModel owner : project.classes()) {
            if (owner == null) continue;
            for (GeneratedFieldModel field : owner.fields()) {
                GeneratedClassModel fieldTarget = field == null ? null
                        : project.resolveClass(
                                field.entityDeclarationId(), field.entityClassName());
                if (OwnedClassSemantics.isOwnerQidField(field, project)
                        && fieldTarget == clazz) {
                    sites.add(new OwnedBy(owner.className(), field.name()));
                }
            }
        }
        return List.copyOf(sites);
    }

    /** The field that derives a referenced-only class's membership, or null. The
     *  first ENTITY field in the project whose target names this class. */
    public static DerivedFrom derivedFrom(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        if (clazz == null || project == null) {
            return null;
        }
        String name = clean(clazz.className());
        if (name.isEmpty()) {
            return null;
        }
        DerivedFrom best = null;
        int bestRank = Integer.MAX_VALUE;
        for (GeneratedClassModel owner : project.classes()) {
            if (owner == null) {
                continue;
            }
            for (GeneratedFieldModel f : owner.fields()) {
                if (f == null || f.type() != FieldType.ENTITY) {
                    continue;
                }
                if (f.mapping().productionKind() == FieldProductionKind.STATEMENT_SUBJECT_MAP
                        && name.equals(f.mapKeyClassName())) {
                    var details = project.findClass(f.entityClassName());
                    if (details != null && details.statementSource() != null) {
                        return new DerivedFrom(owner.className(), f.name(), details.statementSource().propertyPid());
                    }
                }
                if (!name.equals(clean(f.entityClassName()))) {
                    continue;
                }
                // An inverse or a union only links members that already exist, so it
                // cannot be where a class's members come from (Mammal was "Derived from
                // MammalDiscoverer.discoveries").
                FieldProductionKind kind = f.mapping() == null
                        ? null : f.mapping().productionKind();
                if (kind == FieldProductionKind.INVERT || kind == FieldProductionKind.UNION) {
                    continue;
                }
                int rank = derivationRank(owner, f, name);
                if (rank >= bestRank) {
                    continue;
                }
                String pid = clean(f.mapping().qualifierPid());
                if (!pid.matches("(?i)P\\d+")) {
                    pid = clean(f.mapping().propertyPid());
                }
                if (pid.isEmpty() && owner.reifiesStatements()
                        && StatementFieldSemantics.isStatementSubject(owner, f)) {
                    // The subject reads no property of its own; the property that
                    // reaches it is the statement's, which is what the reader means
                    // by "derived from OfficeHolding.source (P39)".
                    StatementClassSource statement = owner.statementSource();
                    if (statement != null) pid = clean(statement.propertyPid());
                }
                best = new DerivedFrom(owner.className(), f.name(), pid);
                bestRank = rank;
            }
        }
        return best;
    }

    /**
     * How well a field explains where a class's instances come from — lower is better.
     *
     * <p>The first field that happens to target a class is not the answer. Iteration
     * order is declaration order, so Person was "Derived from Person.spouse": arbitrary,
     * and circular — a self-reference cannot say where the class came from, because it
     * presupposes it. The roles on a reified statement DO produce a population: the
     * subject is the entity the statement was found on, the value is what the statement
     * pointed at. Those are ranked first, a self-reference last.
     */
    private static int derivationRank(
            GeneratedClassModel owner, GeneratedFieldModel field, String className) {
        boolean self = className.equals(clean(owner.className()));
        if (owner.reifiesStatements()
                && (StatementFieldSemantics.receivesStatementSubject(owner, field)
                    || StatementFieldSemantics.isStatementValueField(owner, field))) {
            return self ? 3 : 0;
        }
        return self ? 4 : 1;
    }

    /** The configured evidence rule naming this class, or null. */
    public static EntityKindRule kindRule(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        return kindRule(clazz, project, new java.util.HashSet<>());
    }

    private static EntityKindRule kindRule(
            GeneratedClassModel clazz, GeneratedProjectModel project,
            java.util.Set<String> visited) {
        if (clazz == null || project == null) {
            return null;
        }
        String name = clean(clazz.className());
        if (name.isEmpty() || !visited.add(name)) {
            return null;
        }
        for (EntityKindRule rule : project.entityKindRules()) {
            if (rule != null && rule.isConfigured() && name.equals(clean(rule.className()))) {
                return rule;
            }
        }
        return clazz.hasBase()
                ? kindRule(project.findClass(clazz.baseClassName()), project, visited)
                : null;
    }

    /** Classify a class's membership configuration. */
    public static MembershipPattern of(GeneratedClassModel clazz) {
        if (clazz == null) {
            return UNCONFIGURED;
        }
        // A statement/reify class draws its members from a statement property (+ an
        // optional source class or discovered subjects), not from a membership query —
        // so it's configured by its reify, never "Unconfigured".
        if (clazz.reifiesStatements()) {
            return REIFIED;
        }
        if (clazz.classKind() == ClassKind.AGGREGATE) {
            return AGGREGATED;
        }
        if (clazz.classKind() == ClassKind.GRAPH) return GRAPH;
        var source = clazz.declaredPopulationSource();
        if (PopulationSourceBindings.ownsPopulation(source)) {
            if (ConfiguredLookup.namesLookup(source)) {
                int types = WikidataTypeLookup.types(source).size();
                return types > 1 ? MULTI_TYPE : types == 1 ? SINGLE_TYPE : UNCONFIGURED;
            }
            return DATASOURCE;
        }
        EntityBound membership = clazz.membership();
        String pid = clean(membership.relationPid());
        boolean seeded = !clazz.seedQids().isEmpty();

        if (!WikidataIds.isPid(pid)) {
            return seeded ? SEEDED : UNCONFIGURED;
        }
        // How many types, not which field they were typed into. "P31 and at least one
        // ADDITIONAL type" and "two types" are the same question, and only the second
        // survives a value that does not know which of its QIDs came first.
        int targets = targetCount(membership);
        if (membership.qualifierCondition() != null) {
            return QUALIFIED_STATEMENT;
        }
        if (!relational(pid)) {
            if (targets > 1) {
                return MULTI_TYPE;
            }
            return targets == 1 ? SINGLE_TYPE : seeded ? SEEDED : UNCONFIGURED;
        }
        if (targets > 1) {
            return MULTI_TARGET_RELATION;
        }
        if (targets == 1) {
            return SINGLE_TARGET_RELATION;
        }
        return seeded ? SEEDED : UNCONFIGURED;
    }

    /** Project-aware label: a referenced-only class reads as "Derived from
     *  Nomination.forWork (P1686)" instead of "Unconfigured"; otherwise the
     *  single-argument {@link #describe(GeneratedClassModel)}. */
    public static String describe(
            GeneratedClassModel clazz, GeneratedProjectModel project) {
        var lookup = clazz == null ? null : WikidataTypeLookup.of(project, clazz.declaredPopulationSource());
        if (lookup != null) return lookup.displayName();
        MembershipPattern pattern = of(clazz, project);
        if (pattern == DATASOURCE) {
            return ClassConfigurationProjection.operationName(project, clazz.declaredPopulationSource());
        }
        if (pattern == OWNED_COMPONENT) {
            // What the CLASS is, then where it is produced. "Owned by Person.fullname"
            // read as though the class belonged to that owner; a field is a production
            // SITE, and the same owned class may be produced at several of them.
            List<OwnedBy> sites = ownedBy(clazz, project);
            String shown = sites.stream().map(s -> s.ownerClass() + "." + s.fieldName())
                    .collect(java.util.stream.Collectors.joining(", "));
            return shown.isBlank() ? "Owned class (no producing field yet)"
                    : "Owned class — produced at " + shown;
        }
        if (pattern == REFERENCED) {
            DerivedFrom d = derivedFrom(clazz, project);
            String via = d.ownerClass() + "." + d.fieldName();
            return "Derived from " + via
                    + (d.pid().matches("(?i)P\\d+") ? " (" + d.pid() + ")" : "");
        }
        EntityKindRule kind = kindRule(clazz, project);
        if (pattern == EVIDENCE_KIND && kind != null) {
            List<String> qids = kind.evidenceQids();
            String shown = String.join(", ", qids.subList(0, Math.min(3, qids.size())));
            return EVIDENCE_KIND.label + " (" + kind.propertyPid() + " = " + shown
                    + (qids.size() > 3 ? ", +" + (qids.size() - 3) : "") + ")";
        }
        if (pattern == POPULATION_SUBCLASS) {
            SubclassCondition condition = clazz.subclassCondition();
            return POPULATION_SUBCLASS.label + " (QID "
                    + (condition.kind() == SubclassCondition.Kind.IN_POPULATION
                            ? "is in " : "is outside ")
                    + condition.selectionName() + ")";
        }
        if (pattern == CONDITIONED_SUBCLASS) {
            SubclassCondition condition = clazz.subclassCondition();
            return CONDITIONED_SUBCLASS.label + " (" + condition.propertyPid()
                    + " = " + condition.qid() + ")";
        }
        return describe(clazz);
    }

    /** Label plus a short concrete detail, e.g. "Multi-target relation (P1411 → 59)". */
    public static String describe(GeneratedClassModel clazz) {
        MembershipPattern p = of(clazz);
        if (clazz == null) {
            return p.label;
        }
        if (ConfiguredLookup.namesLookup(clazz.declaredPopulationSource())) {
            return p.label + " (" + WikidataTypeLookup.types(clazz.declaredPopulationSource()).size() + " selected)";
        }
        EntityBound membership = clazz.membership();
        if (membership.fromValues()) return "Wikidata — " + membership.describe();
        String pid = clean(membership.relationPid());
        return switch (p) {
            case REIFIED -> {
                StatementClassSource s = clazz.statementSource();
                yield s == null ? p.label : p.label + " (" + s.describeTriple() + ")";
            }
            case SINGLE_TYPE -> p.label + " ("
                    + (membership.qids().isEmpty() ? "" : membership.qids().get(0)) + ")";
            case MULTI_TYPE -> p.label + " (P31, +"
                    + (targetCount(membership) - 1) + ")";
            case SINGLE_TARGET_RELATION, MULTI_TARGET_RELATION ->
                    p.label + " (" + pid + " → " + targetCount(membership) + ")";
            case QUALIFIED_STATEMENT -> {
                wikidata.QualifierCondition condition = membership.qualifierCondition();
                yield p.label + " (" + pid + " qualified by "
                        + (condition == null ? "?" : condition.display()) + ")";
            }
            case SEEDED -> p.label + " (" + clazz.seedQids().size() + ")";
            case CONDITIONED_SUBCLASS -> p.label + " ("
                    + clazz.subclassCondition().propertyPid() + " = "
                    + clazz.subclassCondition().qid() + ")";
            case AGGREGATED -> {
                AggregateClassSource a = clazz.aggregateSource();
                yield a == null ? p.label : p.label + " (" + a.sourceClassName()
                        + " → " + a.membersField() + ")";
            }
            case GRAPH -> {
                GraphClassSource graph = clazz.graphSource();
                if (graph == null || !graph.configured()) yield "Graph constraint (incomplete)";
                String start = graph.startNode().populationSelection().isBlank()
                        ? graph.startNode().qidSourceClass()
                        : graph.startNode().populationSelection();
                yield "Graph constraint (" + start + " → " + graph.outputClassName() + ")";
            }
            case DATASOURCE, POPULATION, MATERIALIZED_TRANSFORM -> p.label;
            // REFERENCED needs project context to name its deriving field, so it is
            // only produced by of(clazz, project); reached here only if a caller uses
            // the single-arg path, where the bare label is the best we can say.
            case OWNED_COMPONENT, REFERENCED, EVIDENCE_KIND, POPULATION_SUBCLASS,
                    UNCONFIGURED -> p.label;
        };
    }

    private static int targetCount(EntityBound membership) {
        Set<String> t = new LinkedHashSet<>();
        for (String q : membership.qids()) {
            String c = clean(q);
            if (WikidataIds.isQid(c)) {
                t.add(c);
            }
        }
        return t.size();
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        s = s.trim();
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }
}
