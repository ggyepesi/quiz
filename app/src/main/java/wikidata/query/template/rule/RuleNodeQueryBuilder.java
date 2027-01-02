package wikidata.query.template.rule;

import wikidata.WikidataIds;

import domain.config.RuleDirection;
import domain.config.RelatedRankCriterion;
import domain.compile.rule.RuleLabelConfig;
import domain.compile.rule.RuleIncludedField;
import domain.compile.rule.RuleEdge;
import domain.compile.rule.RuleNode;
import domain.compile.filter.WikidataValueFilterSparql;
import wikidata.query.StatementPatterns;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.LabelService;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds all SPARQL queries for a RuleNode.
 *
 * Adds field-based GROUP_CONCAT optimization for simple Entity/Object List fields.
 */
public final class RuleNodeQueryBuilder {

    private static final String PAIR_SEPARATOR = "§";
    // At low counts the sitelink index can match most of Wikidata. Use the membership
    // relation first there, and start from the sitelink index in the selective bands.
    private static final long MIN_INDEXED_SITELINK_COUNT = 16;
    public static final int INDEXED_SITELINK_BAND_WIDTH = 4;

    private RuleNodeQueryBuilder() {}

    public static String valuesQuery(RuleNode node) {
        return valuesQueryForNode(node, node.sourceQid(), List.of(), false, false);
    }

    /** A direct multi-target membership can start with a selective sitelink count. */
    public static boolean usesIndexedSitelinkBand(RuleNode node, long from) {
        return node.rankBySitelinks() && from >= MIN_INDEXED_SITELINK_COUNT
                && !node.additionalSourceQids().isEmpty() && !node.hasQualifiedMembership()
                && !node.membershipIncludesDescendants();
    }

    /**
     * The membership backbone that ALSO exposes the membership root, so a
     * {@linkplain #membershipTargetFields target} field is captured from the same
     * join, along with any field retaining a selected starting subject.
     * NO label — the SERVICE label over
     * the thousands of members in a root batch is the borderline cost that soft-times-
     * out under WDQS load, so the backbone fetches QIDs only and the members (and
     * roots) are named later via the reliable wbgetentities pass.
     */
    public static String membershipBackboneQuery(RuleNode node) {
        return flatBackboneQuery(node, true, false);
    }

    /**
     * A label-free membership backbone WITHOUT root capture — for a large membership
     * that has no {@linkplain #membershipTargetFields target} field. Same reason as
     * {@link #membershipBackboneQuery}: QIDs only, labels via wbgetentities.
     */
    public static String membershipBackboneQueryNoLabel(RuleNode node) {
        return flatBackboneQuery(node, false, false);
    }

    /** Evaluate primary membership and expose its sitelink score over a bounded batch of candidates. */
    public static String rankedPopulationCandidates(RuleNode node, List<String> candidates) {
        RuleNode batch = node.backboneCopy(Integer.MAX_VALUE);
        batch.includedQids().clear();
        batch.includedQids().addAll(candidates);
        if (candidates.isEmpty()) throw new IllegalArgumentException("A candidate batch cannot be empty.");
        return flatBackboneQuery(batch, false, true);
    }

    /**
     * The flat membership backbone: {@code SELECT ?value [?root]} with a VALUES-first
     * join order and no label / no wrapper. The {@code hint:Query hint:optimizer
     * "None"} is essential — the membership predicate (e.g. P1411 "nominated for") is
     * generic across all of Wikidata, so without it Blazegraph scans the predicate
     * before applying the root VALUES and soft-times-out; the hint binds the batch of
     * roots FIRST, then looks up the predicate per root (measured: lightning fast).
     * QIDs only — no SERVICE label over the thousands of members in a batch (the old
     * timeout) — the members and roots are named later via wbgetentities. Membership
     * filters (type, sitelink, allow/exclude, value filters) are preserved.
     */
    private static String flatBackboneQuery(RuleNode node, boolean captureRoot, boolean boundedCandidates) {
        String pid = RuleNode.cleanPid(node.propertyPid());
        WikidataQueryBuilder q = new WikidataQueryBuilder();
        q.distinct(true);
        q.select("value");
        if (captureRoot) q.select("root");
        java.util.Map<String, String> sharedVars = sharedFilterVars(node, List.of(), "");
        appendValueFilterSelects(q, node, sharedVars.keySet());
        q.rawWhere("hint:Query hint:optimizer \"None\" .");
        if (boundedCandidates) {
            appendAllowedQids(q, node);
            // A rank band already projects the score in appendRankAndLimit; WDQS rejects
            // a second projection of the same variable.
            if (!node.hasRankBand()) q.selectRaw("(MAX(?rankMeasure) AS ?sitelinkCount)");
            if (node.labelConfig() != null && node.labelConfig().requireLabel()) {
                q.rawWhere("FILTER EXISTS { ?value rdfs:label ?valueLabel_s . "
                        + LabelService.labelFilter("valueLabel_s", labelLanguage(node)) + " }");
            }
        }
        if (node.hasQualifiedMembership()) {
            appendQualifiedMembership(q, node);
            appendMembershipFilter(q, node);
            appendSitelinkRequirement(q, node);
            appendMembershipConstraints(q, node);
            if (!boundedCandidates) appendAllowedQids(q, node);
            appendExcludedQids(q, node);
            appendPredicateObjectFilters(q, node);
            appendValueFilterPatterns(q, node, sharedVars);
            if (!appendRankAndLimit(q, node, false)) q.limit(node.limit());
            return q.build();
        }
        String configuredRoot = node.membershipIncludesDescendants()
                ? "membershipRoot" : "root";
        q.valuesQids(configuredRoot, node.allSourceQids());
        if (node.membershipIncludesDescendants()) {
            q.rawWhere("?root wdt:P279* ?membershipRoot .");
        }
        q.rawWhere(node.direction().triplePattern("?root", "?value", pid));
        appendMembershipFilter(q, node);
        appendSitelinkRequirement(q, node);
        appendMembershipConstraints(q, node);
        if (!boundedCandidates) appendAllowedQids(q, node);
        appendExcludedQids(q, node);
        appendPredicateObjectFilters(q, node);
        appendValueFilterPatterns(q, node, sharedVars);
        // The batched backbone decides membership exactly as the single-query one
        // does: a required field constrains it, and the ranking decides WHICH
        // `limit` members are kept. Omitting either silently produced an unranked
        // slice whose members need not carry the required property.
        if (!appendRankAndLimit(q, node, false)) {
            q.limit(node.limit());
        }
        return q.build();
    }

    /**
     * Stratified sample for a MULTI-target membership: one representative instance
     * per membership target (e.g. one nominee per Oscar category), via
     * {@code GROUP BY ?target / SAMPLE(?instance)}. A flat LIMIT could draw every
     * sample row from one target and miss the rest, so property discovery would
     * not see the class's full diversity (its subclass structure). Returns null
     * when there's only one (or no) target — the plain valuesQuery is fine then.
     */
    public static String stratifiedSampleQuery(RuleNode node) {
        if (node == null) {
            return null;
        }
        String pid = RuleNode.cleanPid(node.propertyPid());
        List<String> targets = new ArrayList<>();
        for (String t : node.allSourceQids()) {
            String q = RuleNode.cleanQid(t);
            if (WikidataIds.isQid(q)) {
                targets.add(q);
            }
        }
        // A qualified membership is a statement test, not "property into these
        // targets"; the plain values query states it, so there is no stratified form.
        if (targets.size() < 2 || !WikidataIds.isPid(pid) || node.hasQualifiedMembership()) {
            return null;
        }
        // direction: ITEM_TO_ROOT -> ?inst wdt:pid ?target ; ROOT_TO_ITEM -> reverse
        String triple = node.direction().triplePattern("?target", "?inst", pid);
        StringBuilder memberFilter = new StringBuilder();
        String allowedTypes = allowedTypePattern(node.allowedTypeQids(), "?inst");
        if (!allowedTypes.isEmpty()) memberFilter.append("      ").append(allowedTypes).append("\n");
        for (String pattern : membershipFilterPatterns(node, "?inst")) {
            memberFilter.append("      ").append(pattern.replace("\n", "\n      ")).append("\n");
        }
        // hint:optimizer "None" forces the written join order so the VALUES
        // binds ?target FIRST, then the predicate is looked up per bound target.
        // Without it the planner may scan every statement of a generic membership
        // predicate (e.g. P1411 "nominated for" — used by Grammy/Emmy/Nobel/…
        // across all of Wikidata) before filtering to these targets, which is the
        // worst-case that intermittently times the sample query out.
        return "SELECT ?value WHERE {\n"
                + "  { SELECT (SAMPLE(?inst) AS ?value) WHERE {\n"
                + "      hint:Query hint:optimizer \"None\" .\n"
                + "      " + wikidata.query.template.sparql.SparqlValues
                        .clause("target", targets) + "\n"
                + "      " + triple + "\n"
                + memberFilter
                + "    } GROUP BY ?target }\n"
                + "}";
    }

    public static String valuesQueryForSpecificParent(
            RuleNode node, String parentQid) {
        return valuesQueryForNode(node, parentQid, List.of(), false, false);
    }

    public static String fieldOptimizedValuesQuery(RuleNode node) {
        List<RuleIncludedField> inlined = simpleInlinedFields(node);

        if (inlined.isEmpty()) {
            return valuesQuery(node);
        }

        return valuesQueryForNode(node, node.sourceQid(), inlined, false, false);
    }

    public static List<RuleIncludedField> simpleInlinedFields(RuleNode node) {
        List<RuleIncludedField> out = new ArrayList<>();
        if (node == null) return out;

        for (RuleIncludedField field : node.includedFields()) {
            if (isInlineableEntityListField(field)) {
                out.add(field);
            }
        }

        return out;
    }

    /** Inline only Entity/Object + List fields. */
    public static boolean isInlineableEntityListField(RuleIncludedField field) {
        if (field == null) return false;
        if (field.isMediaField()) return false;

        String pid = RuleNode.cleanPid(field.propertyPid());
        if (!WikidataIds.isPid(pid)) return false;

        return field.collection() && field.isEntityField();
    }

    public static String inlinedFieldAlias(RuleIncludedField field) {
        return field.fieldName().replaceAll("[^A-Za-z0-9_]", "_") + "_inlined";
    }

    /**
     * The included fields whose value set IS the membership relation's object set —
     * so they can be read straight off the backbone membership join (the backbone
     * already binds {@code ?value <pid> ?root}, so it selects {@code ?root} too; see
     * {@link #membershipBackboneQuery}) instead of the heavy field-optimized
     * enrichment. E.g. Oscars {@code target} = the categories a value was nominated
     * for = the {@code additionalSourceQids} roots. Membership EQUIVALENCE is proven
     * per field, not merely a matching PID — see {@link #membershipEquivalent}.
     * Empty unless the node has a fixed multi-QID membership.
     */
    public static List<RuleIncludedField> membershipTargetFields(RuleNode node) {
        List<RuleIncludedField> out = new ArrayList<>();
        if (node == null || node.additionalSourceQids().isEmpty()) return out;
        for (RuleIncludedField f : node.includedFields()) {
            if (membershipEquivalent(node, f)) out.add(f);
        }
        return out;
    }

    /** Fields that retain the selected subjects from the same statements that admitted their objects. */
    public static List<RuleIncludedField> populationSubjectFields(RuleNode node) {
        if (node == null || node.direction() != RuleDirection.ROOT_TO_ITEM
                || node.allSourceQids().isEmpty()) return List.of();
        String pid = RuleNode.cleanPid(node.propertyPid());
        return node.includedFields().stream()
                .filter(field -> field.isEntityField() && field.direction() == RuleDirection.ITEM_TO_ROOT
                        && RuleNode.cleanPid(field.propertyPid()).equals(pid) && !field.hasMembership()
                        && java.util.Objects.equals(field.qualifierCondition(), node.membershipQualifierCondition()))
                .toList();
    }

    /**
     * True when {@code field}'s value set is, provably, the membership relation's
     * object set — the precondition for reading it off the backbone rather than
     * re-fetching it. Semantic equivalence, not just a matching predicate:
     * <ol>
     *   <li>an entity reference and a collection — it denotes the same many-valued
     *       relation the membership walks;</li>
     *   <li>the same normalized predicate;</li>
     *   <li>the same normalized direction — compared as the EMITTED triple so the
     *       nominal ROOT_TO_ITEM/ITEM_TO_ROOT swap is handled (target is
     *       ROOT_TO_ITEM while the node is ITEM_TO_ROOT, yet both walk
     *       {@code ?value <pid> ?root});</li>
     *   <li>no extra type constraint the membership did not itself apply — the
     *       membership is a FIXED explicit root set ({@code additionalSourceQids}),
     *       and capture binds the target to exactly those roots, so any redundant
     *       P31 type filter on the field (e.g. target's P31=award-category) is
     *       SUBSUMED: capture can never produce a value outside the modeled root set,
     *       only correctly omit an unmodeled one.</li>
     * </ol>
     * A field carries no independent value filter, allowed/excluded-QID filter, or
     * source backend, and the node-level ones apply to {@code ?value} in the same
     * backbone join the capture rides — so those criteria hold here by construction.
     */
    private static boolean membershipEquivalent(RuleNode node, RuleIncludedField field) {
        if (field == null) return false;
        if (!field.isEntityField() || !field.collection()) return false;   // (1)
        // A field reading only some statements is not the membership relation.
        if (field.hasQualifierCondition()) return false;
        String pid = RuleNode.cleanPid(node.propertyPid());
        if (!RuleNode.cleanPid(field.propertyPid()).equals(pid)) return false;   // (2)
        String memberTriple = node.direction().triplePattern("?root", "?value", pid);
        return memberTriple.equals(                                              // (3)
                field.direction().triplePattern("?value", "?root", pid));
    }

    /**
     * Slice-2 direct field query: one multivalued entity field over a batch of
     * MEMBERS, {@code SELECT DISTINCT ?value ?fieldValue}. DISTINCT is cheap here
     * (a bounded VALUES set, one predicate) and the caller keeps a LinkedHashSet as
     * the final duplicate guard. No {@code GROUP_CONCAT}, no label. A field type
     * constraint (its {@code membershipQid}) is emitted so the values match the
     * enrichment's semantics; the field's own direction places {@code ?value} on the
     * correct end.
     */
    public static String memberFieldBatchQuery(
            RuleIncludedField field, List<String> memberQids) {
        String pid = RuleNode.cleanPid(field.propertyPid());
        StringBuilder vals = new StringBuilder();
        for (String q : memberQids) {
            vals.append("wd:").append(RuleNode.cleanQid(q)).append(' ');
        }
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT DISTINCT ?value ?fieldValue WHERE {\n");
        // Force the written join order: bind ?value from VALUES FIRST, then look up
        // the predicate per bound value. Without it Blazegraph may scan the whole
        // predicate index before the VALUES filter — catastrophic for a hyper-common
        // predicate like P31 (~100M instance-of triples), which full-scans and times
        // out even for a 250-QID batch (R-rule; same hint as stratifiedSampleQuery).
        sb.append("  hint:Query hint:optimizer \"None\" .\n");
        sb.append("  VALUES ?value { ").append(vals.toString().trim()).append(" }\n");
        sb.append("  ").append(RuleIncludedFieldSparql
                .valuePattern(field, "?value", "?fieldValue")).append("\n");
        if (field.hasMembership()) {
            sb.append("  ").append(RuleIncludedFieldSparql.membershipPattern(
                    field, "?fieldValue", "fieldValue").replace("\n", "\n  "))
                    .append("\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String valuesQueryForNode(
            RuleNode node,
            String rootQidOrVar,
            List<RuleIncludedField> inlinedFields,
            boolean selectMembershipRoot,
            boolean skipValueLabel) {

        // Two or more inlined (GROUP_CONCAT) fields stacked in ONE grouped subquery
        // cross-product each other per value (e.g. types × award targets), which is
        // the WDQS timeout. Split into a bounded %values base + one GROUP_CONCAT
        // subquery per field + an OPTIONAL-INCLUDE join, so N fields add
        // sum(rows) instead of product(rows). Zero/one inlined field has no cross-
        // product, so it keeps the single-subquery path below, byte-for-byte.
        if (inlinedFields.size() >= 2) {
            return splitInlinedValuesQuery(node, rootQidOrVar, inlinedFields);
        }

        String pid = RuleNode.cleanPid(node.propertyPid());
        boolean isVariable = rootQidOrVar != null
                && rootQidOrVar.startsWith("?");

        // For a BOUNDED multi-QID membership (a VALUES set — e.g. the Oscar
        // categories, ~11k nominees), the inline all-language VALUE label
        // (?value rdfs:label ?l . FILTER(LANG=en)) fetches every language's label
        // and times out; the set is already small, so label it via SERVICE over the
        // bounded rows in the outer instead. A BROAD single-type membership (e.g.
        // Q523 "star", 3M) keeps the inline label — there it RESTRICTS the scan to
        // named entities, which SERVICE can't. Field labels stay inline either way.
        boolean serviceValueLabel = !isVariable && !node.additionalSourceQids().isEmpty();
        boolean indexedSitelinkBand = serviceValueLabel && !selectMembershipRoot
                && inlinedFields.isEmpty() && node.includedFields().isEmpty()
                && usesIndexedSitelinkBand(node, node.rankFrom());

        // Always label INLINE, never via SERVICE. Wrapping a big-class subquery
        // (e.g. Q523 "star", ~3M) in `SERVICE wikibase:label` makes Blazegraph
        // flatten it and re-scan the whole class — even with an inner LIMIT —
        // and it times out. An inline `?value rdfs:label ?l . FILTER(LANG=...)`
        // streams WITH the LIMIT (stops after `limit` rows) and, when the label
        // is required, also restricts the scan to named entities. (Measured:
        // inner alone ~1s; + SERVICE ~60s; + inline label ~1s.)
        boolean useService = false;

        // A value filter and an included field on the SAME property (e.g.
        // apparentMagnitude ≤6 + the magnitude value) would bind the property
        // twice and cross-product (R13). Reuse the included field's var for the
        // filter and skip that field's own pattern.
        java.util.Map<String, String> sharedVars =
                sharedFilterVars(node, inlinedFields, "");
        List<RuleIncludedField> patternSkip = new ArrayList<>(inlinedFields);
        for (RuleIncludedField f : node.includedFields())
            if (f != null && sharedVars.containsKey(f.fieldName())) patternSkip.add(f);

        // Optional, non-filtered display fields (e.g. a P18 image) are fetched in
        // the OUTER part of the named subquery — over the limited rows — not in
        // the inner scan. A single OPTIONAL P18 over Q523 added ~24s (R14). Only
        // for the non-inlined (potentially big-class) path; the inlined path
        // (small classes like constellations) is left unchanged.
        List<RuleIncludedField> outerFields = new ArrayList<>();
        if (inlinedFields.isEmpty()) {
            for (RuleIncludedField f : node.includedFields())
                if (f != null && f.optional()
                        && !sharedVars.containsKey(f.fieldName()))
                    outerFields.add(f);
        }
        List<RuleIncludedField> selectSkip = new ArrayList<>(inlinedFields);
        selectSkip.addAll(outerFields);
        List<RuleIncludedField> innerPatternSkip = new ArrayList<>(patternSkip);
        innerPatternSkip.addAll(outerFields);

        WikidataQueryBuilder q = new WikidataQueryBuilder();
        if (indexedSitelinkBand) appendIndexedSitelinkBand(q, node);

        // The grouped path (GROUP_CONCAT inlining) GROUP BYs by every non-
        // aggregate select. A single-valued field whose property is actually
        // multi-valued (e.g. a film's many P577 release dates / P495 countries)
        // would then cross-product the rows, and the inner LIMIT — counting ROWS,
        // not distinct entities — gets exhausted by a handful of entities (98
        // Best-Picture films collapsed to ~4). SAMPLE the scalar fields so they
        // aggregate to one value per entity and GROUP BY reduces to ?value (R11/
        // R13-style; same fix childQueryForParent already applies to child edges).
        boolean grouped = !inlinedFields.isEmpty();

        q.select("value");
        if (!useService && !serviceValueLabel && !skipValueLabel) q.select("valueLabel");
        appendValueFilterSelects(q, node, sharedVars.keySet());
        if (grouped) {
            appendGroupedScalarSelects(q, node, selectSkip, !useService);
        } else {
            appendIncludedFieldSelects(q, node, selectSkip, !useService);
        }

        for (RuleIncludedField field : inlinedFields) {
            q.groupConcat(
                    inlinedPairVar(field),
                    inlinedFieldAlias(field),
                    "|");
        }

        // A child edge generated for a SPECIFIC parent is bound by the EDGE
        // (?value <pid> wd:<parent>), so it has a real constraint even with no
        // type membership of its own (e.g. a category's nominees, reached via
        // incoming P1411 to a relational class). Treating that as the empty case
        // is what dropped such children entirely.
        boolean parentAnchored = !isVariable
                && WikidataIds.isQid(RuleNode.cleanQid(rootQidOrVar));
        boolean blankMembership = !isVariable
                && node.additionalSourceQids().isEmpty()
                && RuleNode.cleanQid(node.sourceQid()).isBlank()
                && !node.hasQualifiedMembership()
                && !parentAnchored;

        // No membership AND no seed QIDs: there's nothing to populate the class
        // from. Without a real constraint, ?value is unbound and the label
        // pattern below matches EVERY labelled entity — a full-database scan that
        // returns arbitrary junk (Q27168368 …). Bind ?value to the empty set so
        // the result is genuinely empty (and cheap), as the class definition
        // implies. (A class meant to be materialised by a Transform — e.g. an
        // Oscar/Nomination event — has no Wikidata membership and should not be
        // generated directly; it'll come from the Transform, not this query.)
        boolean emptyResult = blankMembership && node.includedQids().isEmpty();

        if (node.hasQualifiedMembership()) {
            q.rawWhere("hint:Query hint:optimizer \"None\" .");
            appendQualifiedMembership(q, node);
        } else if (blankMembership) {
            // No class membership: the instances ARE the seed QIDs, bound by the
            // VALUES ?value {…} that appendAllowedQids emits below. Emit no
            // membership triple (which would be a broken "wd: ?value …").
            if (node.includedQids().isEmpty()) {
                q.rawWhere("# no membership and no seed QIDs — empty result\n"
                        + "  VALUES ?value { }");
            }
        } else if (!isVariable && node.additionalSourceQids().isEmpty()
                && !node.membershipIncludesDescendants()) {
            // Single QID: emit the constant directly (?value wdt:P31 wd:Qxxx),
            // NOT BIND(wd:Qxxx AS ?root) + ?value wdt:P31 ?root. The BIND makes
            // the planner miss the constant/sitelink as the entry — ~18s vs ~1s
            // for the notable-star root (R15).
            q.rawWhere(node.direction().triplePattern(
                    "wd:" + RuleNode.cleanQid(rootQidOrVar), "?value", pid));
        } else {
            if (!isVariable) {
                // Multi-QID membership: relation into any configured target. With
                // descendant membership, ?root is the entity's actual direct target
                // and ?membershipRoot is the configured ancestor, preserving target
                // capture while expanding the admission rule through P279*.
                String configuredRoot = node.membershipIncludesDescendants()
                        ? "membershipRoot" : "root";
                q.valuesQids(configuredRoot, node.allSourceQids());
                if (node.membershipIncludesDescendants()) {
                    q.rawWhere("?root wdt:P279* ?membershipRoot .");
                }
                // Capture the membership root as the target field's value — it's
                // already bound here, so exposing it costs nothing (the outer
                // SELECT * carries it out; grouped=false on the backbone, so no
                // GROUP BY interaction).
                if (selectMembershipRoot) q.select("root");
            } else {
                q.rawWhere("# template: ?root supplied by VALUES clause at runtime");
            }
            q.rawWhere(node.direction().triplePattern("?root", "?value", pid));
        }
        appendMembershipFilter(q, node);
        appendSitelinkRequirement(q, node);
        appendMembershipConstraints(q, node);

        appendAllowedQids(q, node);
        appendExcludedQids(q, node);
        appendPredicateObjectFilters(q, node);
        appendValueFilterPatterns(q, node, sharedVars);
        if (grouped) {
            appendGroupedScalarPatterns(q, node, innerPatternSkip, !useService);
        } else {
            appendIncludedFieldPatterns(q, node, innerPatternSkip, !useService);
        }
        // ?root is a bound variable only in the multi-QID / template branch
        // above (not the single-constant case, which emits wd:Qxxx directly).
        boolean rootBound = !blankMembership
                && !node.hasQualifiedMembership()
                && (isVariable || !node.additionalSourceQids().isEmpty()
                    || node.membershipIncludesDescendants());
        appendInlinedFieldPatterns(q, inlinedFields, node, rootBound);
        // Skip the label pattern for the empty case — with ?value bound to the
        // empty set it would add nothing, but emitting it invites a full label
        // scan if a planner ignores the empty VALUES.
        if (!useService && !serviceValueLabel && !emptyResult && !skipValueLabel)
            appendLabelPattern(q, node);

        if (appendRankAndLimit(q, node, indexedSitelinkBand)) {
            // ranked: appendRankAndLimit applied the ORDER BY and the LIMIT
        } else if (inlinedFields.isEmpty()) {
            q.limit(node.limit());
        } else {
            // GROUP_CONCAT folds the inlined collection(s); every other
            // selected scalar (value, its label, and each non-inlined field +
            // label) is non-aggregate and so must appear in GROUP BY, or
            // Blazegraph rejects the query ("Non-aggregate variable in select
            // expression").
            q.groupByNonAggregateSelects();
            q.limit(node.limit());
        }

        // OPTIONAL display patterns for the outer part (full-list index kept).
        StringBuilder outerSb = new StringBuilder();
        if (!outerFields.isEmpty()) {
            List<RuleIncludedField> outerSkip =
                    new ArrayList<>(node.includedFields());
            outerSkip.removeAll(outerFields);
            RuleIncludedFieldSparql.appendWherePatterns(
                    outerSb, node.includedFields(), !useService, outerSkip);
        }

        String prefix = isVariable
                ? "# NOTE: query template — ?root replaced by VALUES at runtime.\n\n"
                : "";
        // When the value label is SERVICE-labelled, bind it over the bounded outer
        // rows (not inline in the inner scan).
        String outer = outerSb.toString()
                + (serviceValueLabel && !skipValueLabel
                        ? labelService(labelLanguage(node)) : "");
        if (indexedSitelinkBand) {
            // The caller can truncate the union of rank bands. Keep that truncation in
            // rank order even after the label service has supplied the bounded captions.
            return prefix + namedSubqueryOrdered(q.build(), outer,
                    memberRankOrder(node) + " ASC(STR(?value))");
        }
        if (node.rankBySitelinks() && node.hasRankBand()) {
            return prefix + namedSubqueryOrdered(q.build(), outer,
                    ordering("?sitelinkCount", node.rankDescending()) + " ASC(STR(?value))");
        }
        // Don't ORDER BY a SERVICE-resolved label: sorting forces WDQS to resolve
        // ALL of the (~11k for P1411 nominees) labels and materialise before
        // emitting a row, tipping the query over the timeout. The LIMIT already ran
        // inside %limited and the pool is QID-keyed, so leave the SERVICE-labelled
        // rows unordered (streaming). An inline-labelled value stays ordered — that
        // path is the small membership where the sort is cheap.
        String orderVar = serviceValueLabel ? "" : "valueLabel";
        return prefix + namedSubquerySort(q.build(), outer, orderVar);
    }

    /**
     * Multi-inlined-field query, de-cartesianed: a bounded {@code %values} base
     * (value + label + non-inlined scalars, grouped so a multi-valued scalar is
     * SAMPLEd not cross-producted — R11) then ONE {@code GROUP_CONCAT} subquery per
     * inlined field over that base, joined with {@code INCLUDE %values} +
     * {@code OPTIONAL { INCLUDE %field }}. N inlined fields add sum(rows) instead of
     * product(rows) — the fix for the type×target timeout. The non-OPTIONAL pattern
     * inside each subquery + OPTIONAL INCLUDE outside means a value lacking a
     * type/target keeps its row (unbound concat), and no value is dropped.
     */
    private static String splitInlinedValuesQuery(
            RuleNode node, String rootQidOrVar, List<RuleIncludedField> inlinedFields) {

        boolean isVariable = rootQidOrVar != null && rootQidOrVar.startsWith("?");
        String pid = RuleNode.cleanPid(node.propertyPid());

        // Same membership/filter/label emission as the single path, minus the
        // inlined concats/patterns (each inlined field gets its own subquery).
        java.util.Map<String, String> sharedVars = sharedFilterVars(node, inlinedFields, "");
        List<RuleIncludedField> selectSkip = new ArrayList<>(inlinedFields);
        List<RuleIncludedField> patternSkip = new ArrayList<>(inlinedFields);
        for (RuleIncludedField f : node.includedFields()) {
            if (f != null && sharedVars.containsKey(f.fieldName())) {
                patternSkip.add(f);
            }
        }

        boolean parentAnchored = !isVariable
                && WikidataIds.isQid(RuleNode.cleanQid(rootQidOrVar));
        // A qualified-statement membership is a membership even with no target, exactly
        // as in valuesQueryForNode; treating it as blank emptied the population.
        boolean blankMembership = !isVariable
                && node.additionalSourceQids().isEmpty()
                && RuleNode.cleanQid(node.sourceQid()).isBlank()
                && !node.hasQualifiedMembership()
                && !parentAnchored;
        boolean emptyResult = blankMembership && node.includedQids().isEmpty();

        // %categories reuse: a fixed multi-QID membership set, hoisted into a named
        // subquery, is reused by any inlined field that walks the SAME
        // predicate/direction — because that field's object values ARE the
        // membership set. E.g. Oscars `target` = the categories a value was
        // nominated for = the roots, so it joins the known ~59-QID set instead of a
        // self-join + `?t wdt:P31 <awardType>` re-filter per target.
        // The reuse rests on membership being "property into these roots"; a qualified
        // membership is a statement test, so it never reuses the root set.
        boolean multiQid = !isVariable && !blankMembership
                && !node.hasQualifiedMembership()
                && !node.additionalSourceQids().isEmpty();
        String memberTriple = node.direction().triplePattern("?root", "?value", pid);
        List<RuleIncludedField> reuseFields = new ArrayList<>();
        if (multiQid) {
            for (RuleIncludedField f : inlinedFields) {
                if (reusesMembership(f, memberTriple)) {
                    reuseFields.add(f);
                }
            }
        }
        boolean useCategories = !reuseFields.isEmpty();

        WikidataQueryBuilder base = new WikidataQueryBuilder();
        base.distinct(false);   // GROUP BY (below) is the deduplicator, not DISTINCT
        base.select("value");
        appendValueFilterSelects(base, node, sharedVars.keySet());
        appendGroupedScalarSelects(base, node, selectSkip, true);

        if (node.hasQualifiedMembership()) {
            base.rawWhere("hint:Query hint:optimizer \"None\" .");
            appendQualifiedMembership(base, node);
        } else if (blankMembership) {
            if (node.includedQids().isEmpty()) {
                base.rawWhere("# no membership and no seed QIDs — empty result\n"
                        + "  VALUES ?value { }");
            }
        } else if (!isVariable && node.additionalSourceQids().isEmpty()) {
            base.rawWhere(node.direction().triplePattern(
                    "wd:" + RuleNode.cleanQid(rootQidOrVar), "?value", pid));
        } else if (useCategories) {
            base.rawWhere("INCLUDE %categories .");
            base.rawWhere(node.direction().triplePattern("?category", "?value", pid));
        } else {
            if (!isVariable) {
                base.valuesQids("root", node.allSourceQids());
            } else {
                base.rawWhere("# template: ?root supplied by VALUES clause at runtime");
            }
            base.rawWhere(node.direction().triplePattern("?root", "?value", pid));
        }
        appendMembershipFilter(base, node);
        appendSitelinkRequirement(base, node);
        appendAllowedQids(base, node);
        appendExcludedQids(base, node);
        appendPredicateObjectFilters(base, node);
        appendValueFilterPatterns(base, node, sharedVars);
        appendGroupedScalarPatterns(base, node, patternSkip, true);
        // NB: no inline rdfs:label here — bound ?value first (by membership), then
        // label the bounded set via SERVICE in the outer. An inline
        // `?value rdfs:label ?l . FILTER(LANG=en)` fetches ALL-language labels for
        // every candidate and times out on a big relational membership (P1411
        // nominees ~11k: >30s → partial results → too few roots); the SERVICE labels
        // only the matched rows in the requested language (~9s, complete).
        base.groupByNonAggregateSelects();
        base.limit(node.limit());

        StringBuilder sb = new StringBuilder();
        if (isVariable) {
            sb.append("# NOTE: query template — ?root replaced by VALUES at runtime.\n\n");
        }
        sb.append("SELECT *\n");
        if (useCategories) {
            WikidataQueryBuilder cats = new WikidataQueryBuilder();
            cats.distinct(false);
            cats.select("category");
            cats.valuesQids("category", node.allSourceQids());
            sb.append("WITH {\n").append(cats.build().indent(2)).append("} AS %categories\n");
        }
        sb.append("WITH {\n")
                .append(base.build().indent(2))
                .append("} AS %values\n");

        List<String> subNames = new ArrayList<>();
        for (RuleIncludedField field : inlinedFields) {
            String subName = "%" + inlinedFieldAlias(field);   // e.g. %type_inlined
            subNames.add(subName);
            sb.append("WITH {\n")
                    .append(fieldConcatSubquery(node, field, reuseFields.contains(field))
                            .indent(2))
                    .append("} AS ").append(subName).append("\n");
        }

        sb.append("WHERE {\n  INCLUDE %values .\n");
        for (String subName : subNames) {
            sb.append("  OPTIONAL { INCLUDE ").append(subName).append(" . }\n");
        }
        // Label the bounded ?value set here (not inline in the base) — cheap over
        // the ≤ limit rows, and it can't force a full-class label scan.
        sb.append(labelService(labelLanguage(node)));
        // No outer ORDER BY: the LIMIT already lives inside %values, so ordering
        // here is purely cosmetic — but ORDER BY ?valueLabel forces WDQS to resolve
        // ALL of the (≤ limit, ~11k for P1411 nominees) SERVICE labels and globally
        // sort before emitting a row, which tips the query over the timeout. The
        // pool is keyed by QID and the app sorts/canonicalizes later, so stream it
        // unordered instead.
        sb.append("}\n");
        return sb.toString();
    }

    // One inlined field's GROUP_CONCAT over the bounded %values base.
    //   reuseCategories: the field walks the same predicate/direction as membership,
    //     so its values ARE the %categories set — reuse it (join the known set)
    //     instead of a self-join + type re-filter per value.
    //   else: ?root isn't exported by %values, so the field walks its own predicate
    //     from ?value; the INCLUDE keeps it bounded to the base values.
    private static String fieldConcatSubquery(
            RuleNode node, RuleIncludedField field, boolean reuseCategories) {
        WikidataQueryBuilder q = new WikidataQueryBuilder();
        q.select("value");
        q.groupConcat(inlinedPairVar(field), inlinedFieldAlias(field), "|");
        q.rawWhere("INCLUDE %values .");
        if (reuseCategories) {
            String pid = RuleNode.cleanPid(field.propertyPid());
            String labelVar = inlinedLabelVar(field);
            String pairVar = inlinedPairVar(field);
            q.rawWhere("INCLUDE %categories .");
            q.rawWhere(field.direction().triplePattern("?value", "?category", pid));
            q.rawWhere("""
                OPTIONAL {
                  ?category rdfs:label %s .
                  %s
                }
                BIND(CONCAT(STR(?category), "%s", COALESCE(%s, "")) AS ?%s)
                """.formatted(labelVar,
                        wikidata.query.LabelService.labelFilter(labelVar, null),
                        PAIR_SEPARATOR, labelVar, pairVar));
        } else {
            appendInlinedFieldPatterns(q, List.of(field), node, false);
        }
        q.groupByNonAggregateSelects();
        return q.build();
    }

    // A single-ENTITY inlined field whose predicate/direction matches the class
    // membership: its object values ARE the membership set, so it can reuse the
    // hoisted %categories subquery instead of self-joining the predicate + a type
    // re-filter per value. The field's own membership (e.g. target's P31=Q19020) is
    // SUBSUMED by %categories — the roots are exactly that type — so it's dropped.
    // (Mirrors the reuseRoot check in appendInlinedFieldPatterns, but keyed off the
    // named set, not a bound ?root.)
    private static boolean reusesMembership(RuleIncludedField field, String memberTriple) {
        if (field == null || field.hasQualifierCondition()) {
            return false;
        }
        String pid = RuleNode.cleanPid(field.propertyPid());
        return memberTriple.equals(
                field.direction().triplePattern("?value", "?root", pid));
    }

    // Outer wrapper that labels the limited rows via the SERVICE (no inline
    // rdfs:label scan), then orders.
    private static String sortAfterLimitWithLabelService(
            String innerQuery, String orderVar, String lang) {
        return "SELECT * WHERE {\n  {\n"
                + innerQuery.indent(4)
                + "  }\n"
                + labelService(lang)
                + "}\nORDER BY ?" + orderVar + "\n";
    }

    // Manual-mode wikibase:label binding. The automatic mode only emits ?xLabel
    // for variables *named* in the SELECT clause; these wrappers use SELECT *,
    // so automatic mode produced no ?valueLabel at all and every value rendered
    // as its bare QID. Binding ?value rdfs:label ?valueLabel inside the service
    // forces the label into the projection (with the service's QID fallback for
    // unlabelled entities, so it never drops rows).
    private static String labelService(String lang) {
        // The en,mul fallback lives in one place now — wikidata.query.LabelService.
        return wikidata.query.LabelService.service(lang, "value", "valueLabel");
    }

    /**
     * Orders the limited rows without flattening, via {@link #namedSubquerySort}.
     * Safe now that the value-filter/included-field double-bind is deduped (R13):
     * the inner is efficient, so forcing it to materialise first is cheap (~2s)
     * and we keep alphabetical order. A plain outer {@code ORDER BY} would flatten
     * + re-scan (R11).
     */
    public static String sortAfterLimit(
            String innerQuery,
            String orderVar) {

        return namedSubquerySort(innerQuery, "", orderVar);
    }

    public static String namedSubquerySort(String innerQuery, String orderVar) {
        return namedSubquerySort(innerQuery, "", orderVar);
    }

    /**
     * Order a limited subquery WITHOUT flattening it, via a Blazegraph NAMED
     * SUBQUERY ({@code WITH { … } AS %r WHERE { INCLUDE %r } ORDER BY …}). The
     * inner LIMIT is guaranteed to run first, so only those rows are sorted.
     * Validated (~2s, alphabetical) — but see R13: it forces full inner
     * materialisation, so use it only when the inner is efficient. {@code WITH …
     * AS} goes BETWEEN SELECT and WHERE. (WDQS optimization guide, "named
     * subqueries".)
     */
    public static String namedSubquerySort(
            String innerQuery,
            String outerPatterns,
            String orderVar) {

        return namedSubqueryOrdered(innerQuery, outerPatterns,
                orderVar == null || orderVar.isBlank() ? "" : "?" + orderVar);
    }

    private static String namedSubqueryOrdered(String innerQuery, String outerPatterns, String order) {
        String outer = outerPatterns == null ? "" : outerPatterns;
        // Blank order → no ORDER BY: the LIMIT already ran inside %limited, so
        // ordering is cosmetic for a QID-keyed pool; skipping it lets a
        // SERVICE-labelled result stream instead of resolve-all-then-sort.
        String orderBy = order.isBlank() ? "" : "ORDER BY " + order + "\n";
        return "SELECT *\n"
                + "WITH {\n"
                + innerQuery.indent(2)
                + "} AS %limited\n"
                + "WHERE {\n  INCLUDE %limited .\n"
                + outer
                + "}\n"
                + orderBy;
    }

    /** Preview of the runtime batched child query (the one actually executed),
     *  with a placeholder VALUES list — so "Show query logs" reflects what runs
     *  (incl. the label SERVICE), not a different template. */
    public static String batchedValuesQueryPreview(RuleNode node) {
        return "# NOTE: the ?root VALUES are the parent QIDs, supplied at runtime.\n\n"
                + batchedValuesQuery(node, List.of("Q0"))
                .replace("wd:Q0", "/* parent QIDs */");
    }

    /**
     * The residual (scalar/media) fields for an ALREADY-KNOWN set of members,
     * bounded by {@code VALUES ?value}. The whole-class form scans the class to
     * rediscover members the backbone has already produced, which is the shape
     * that soft-times-out on a large membership; here the members are given, so
     * the engine only looks up each one's properties.
     *
     * <p>Selects the same shape as {@link #valuesQuery} — {@code ?value},
     * {@code ?valueLabel} and one variable per field — so the caller maps the
     * rows with the ordinary value-query mapping, unchanged.
     */
    public static String memberBoundedValuesQuery(
            RuleNode node, List<String> memberQids) {

        WikidataQueryBuilder q = new WikidataQueryBuilder();

        q.select("value", "valueLabel");
        appendValueFilterSelects(q, node);
        appendIncludedFieldSelects(q, node, List.of(), false);

        // Bind the members FIRST, then look up each one's predicates. Without the
        // hint Blazegraph may scan a hyper-common predicate's whole index before
        // applying VALUES — the same trap memberFieldBatchQuery documents.
        q.rawWhere("hint:Query hint:optimizer \"None\" .");
        q.valuesQids("value", memberQids);

        appendValueFilterPatterns(q, node);

        StringBuilder patterns = new StringBuilder();
        RuleIncludedFieldSparql.appendWherePatterns(
                patterns, node.includedFields(), false);
        if (patterns.length() > 0) {
            q.rawWhere(patterns.toString());
        }

        // Labels via the SERVICE (never inline, hence withLabels=false above): it
        // labels only the matched rows instead of forcing a label scan.
        q.serviceLabel(labelLanguage(node));

        return q.build();
    }

    /** Identities and scores only. Limits belong to each parent, so the caller
     * selects its ranked slice before fetching any of the children's fields. */
    public static String rankedRelatedCandidatesBatch(RuleNode node, List<String> parentQids,
            Collection<String> membershipTypes, Collection<String> allowedTypes) {
        return rankedRelatedCandidatesBatch(node, parentQids, membershipTypes, allowedTypes, false);
    }

    /** Find candidates without an English article that cite a configured catalogue record. */
    public static String rankedCatalogueCandidatesBatch(RuleNode node, List<String> parentQids,
            Collection<String> membershipTypes, Collection<String> allowedTypes) {
        return rankedRelatedCandidatesBatch(node, parentQids, membershipTypes, allowedTypes, true);
    }

    private static String rankedRelatedCandidatesBatch(RuleNode node, List<String> parentQids,
            Collection<String> membershipTypes, Collection<String> allowedTypes, boolean catalogue) {
        var query = new WikidataQueryBuilder().select("parent", "value", "sitelinks");
        query.rawWhere("hint:Query hint:optimizer \"None\" .");
        query.valuesQids("parent", parentQids);
        appendRelatedCandidates(query, node, RuleNode.cleanPid(node.propertyPid()), "?parent", false);
        if (node.membershipFilterIncludesDescendants() && !membershipTypes.isEmpty()) {
            appendMembershipTypes(query, node, membershipTypes);
        } else {
            appendMembershipFilter(query, node);
        }
        appendPredicateObjectFilters(query, node, allowedTypes);
        if (catalogue) {
            appendCatalogueRequirement(query, node);
        } else {
            appendSitelinkRequirement(query, node);
        }
        appendAllowedQids(query, node);
        appendExcludedQids(query, node);
        appendMembershipConstraints(query, node);
        appendValueFilterPatterns(query, node);
        if (node.labelConfig() != null && node.labelConfig().requireLabel()) {
            query.rawWhere("FILTER EXISTS { ?value rdfs:label ?valueLabel_s . "
                    + LabelService.labelFilter("valueLabel_s", labelLanguage(node)) + " }");
        }
        query.optionalTriple("?value", "wikibase:sitelinks", "?sitelinks");
        return query.build();
    }

    public static String batchedValuesQuery(
            RuleNode node, List<String> parentQids) {

        String pid = RuleNode.cleanPid(node.propertyPid());

        WikidataQueryBuilder q = new WikidataQueryBuilder();

        q.select("parent", "value", "valueLabel");
        appendValueFilterSelects(q, node);
        appendIncludedFieldSelects(q, node, List.of());

        q.valuesQids("root", parentQids);
        q.bind("?root", "parent");

        q.rawWhere(node.direction().triplePattern("?root", "?value", pid));
        appendMembershipFilter(q, node);
        appendSitelinkRequirement(q, node);

        appendAllowedQids(q, node);
        appendExcludedQids(q, node);
        appendPredicateObjectFilters(q, node);
        appendValueFilterPatterns(q, node);
        // No inline rdfs:label for fields — the label SERVICE below provides
        // every ?xLabel (an inline one would clash with the service).
        appendIncludedFieldPatterns(q, node, List.of(), false);

        // Use the Wikidata label SERVICE instead of an inline
        // "?value rdfs:label ?valueLabel . FILTER(LANG=...)". For a batched
        // child edge (e.g. stars across every constellation) the inline pattern
        // forces a full label scan over a huge candidate set and times out; the
        // service labels only the matched rows. (?valueLabel is provided by the
        // service.)
        q.serviceLabel(labelLanguage(node));

        return q.build();
    }

    /**
     * Child query for ONE parent, with a per-parent LIMIT applied BEFORE
     * labelling. The batched (multi-parent) query can't express a per-parent
     * limit, so for a heavy edge (e.g. a constellation's stars) it pulls every
     * candidate and times out. This limits the children to {@code limit} first,
     * then labels just those via the SERVICE. Selects only {@code ?value} (the
     * parent is known by the caller).
     */
    public static String childQueryForParent(
            RuleNode node, String parentQid, int limit) {
        return childQueryForParent(node, parentQid, limit, java.util.List.of());
    }

    /**
     * The types a membership that includes subclasses admits: the class itself and
     * every class below it. One small walk down the class hierarchy (341 types under
     * "star" in 1.4 s), run once per edge rather than per parent (#399).
     */
    public static String descendantTypesQuery(String classQid) {
        return "SELECT DISTINCT ?t WHERE { ?t wdt:P279* wd:"
                + RuleNode.cleanQid(classQid) + " . }";
    }

    /**
     * {@link #childQueryForParent} with the types of a membership that includes
     * subclasses already resolved ({@link #descendantTypesQuery}). Written as a P279*
     * path, that membership times out per parent: the endpoint walks the whole tree
     * below the class. Written as "type is one of these" it is an index lookup, but the
     * endpoint then starts from every instance of those types, so the query keeps its
     * written order — the parent's members, then the value filters that keep a few of
     * them, then the type test on those few (measured on #399: 9–22 s where the path
     * form timed out). Empty {@code membershipTypes} means unresolved: the path form.
     */
    public static String childQueryForParent(
            RuleNode node, String parentQid, int limit,
            java.util.Collection<String> membershipTypes) {
        return childQueryForParent(node, parentQid, limit, membershipTypes, node.allowedTypeQids());
    }

    public static String childQueryForParent(
            RuleNode node, String parentQid, int limit,
            java.util.Collection<String> membershipTypes, java.util.Collection<String> allowedTypes) {
        return childQueryForParent(node, parentQid, limit, membershipTypes, allowedTypes,
                RankedRead.UNRANKED, List.of(), List.of(), false);
    }

    public enum RankedRead { UNRANKED, WITH_MEASURE, WITHOUT_MEASURE, ALL_VALUES }

    public static String childQueryForParent(
            RuleNode node, String parentQid, int limit,
            java.util.Collection<String> membershipTypes, java.util.Collection<String> allowedTypes,
            RankedRead read, List<String> explicitCandidates, java.util.Collection<String> selected,
            boolean bindParentFirst) {
        return childQueryForParent(node, parentQid, limit, membershipTypes, allowedTypes,
                read, explicitCandidates, selected, bindParentFirst, "", Map.of(), false, false);
    }

    /**
     * Load exactly these candidates under the edge's type, label and field rules, in one query.
     * Explicit candidates are bound by {@code VALUES ?value}; no owner is bound, so candidates
     * from many owners share the query (#197).
     */
    public static String childQueryForCandidates(
            RuleNode node, List<String> candidates,
            java.util.Collection<String> membershipTypes, java.util.Collection<String> allowedTypes) {
        if (candidates.isEmpty()) throw new IllegalArgumentException("No candidates to load.");
        return childQueryForParent(node, candidates.getFirst(), 0, membershipTypes, allowedTypes,
                RankedRead.UNRANKED, candidates, List.of(), false);
    }

    /** Same ranking, but bind the parent's candidates and measure before following the type path. */
    public static String retryRankedChildQuery(
            RuleNode node, String parentQid, int limit, java.util.Collection<String> membershipTypes,
            String typeRoot, RankedRead read, List<String> explicitCandidates,
            java.util.Collection<String> selected) {
        return childQueryForParent(node, parentQid, limit, membershipTypes, List.of(),
                read, explicitCandidates, selected, true, RuleNode.cleanQid(typeRoot), Map.of(), false, false);
    }

    /** A single limit over the configured comparison, including type when it breaks ties. */
    public static String orderedChildQuery(
            RuleNode node, String parentQid, int limit, java.util.Collection<String> membershipTypes,
            Map<String, Integer> typeRanks, List<String> explicitCandidates, boolean subclassPaths) {
        if (!node.includeRelatedSubclasses() && !subclassPaths && node.relatedRanking().stream()
                .noneMatch(criterion -> criterion.kind() == RelatedRankCriterion.Kind.TYPE)) {
            return childQueryForParent(node, parentQid, limit, membershipTypes, typeRanks.keySet(),
                    RankedRead.ALL_VALUES, explicitCandidates, List.of(), false, "", Map.of(), false, false);
        }
        return childQueryForParent(node, parentQid, limit, membershipTypes, List.of(),
                RankedRead.ALL_VALUES, explicitCandidates, List.of(), !typeRanks.isEmpty(), "", typeRanks,
                subclassPaths, false);
    }

    /** Preview the same related candidates before applying their per-instance type filter. */
    public static String relatedPopulationCandidatesQuery(RuleNode node, String parentQid) {
        return childQueryForParent(node, parentQid, node.limit(), List.of(), List.of(),
                RankedRead.UNRANKED, List.of(), List.of(), false, "", Map.of(), false, true);
    }

    private static String childQueryForParent(
            RuleNode node, String parentQid, int limit,
            java.util.Collection<String> membershipTypes, java.util.Collection<String> allowedTypes,
            RankedRead read, List<String> explicitCandidates, java.util.Collection<String> selected,
            boolean bindParentFirst, String subclassRoot, Map<String, Integer> typeRanks, boolean subclassPaths,
            boolean previewTypes) {
        boolean subclassPath = !subclassRoot.isBlank() || subclassPaths;
        var criteria = node.relatedRanking();
        boolean rankTypesTogether = !typeRanks.isEmpty()
                && criteria.stream().anyMatch(criterion -> criterion.kind() == RelatedRankCriterion.Kind.TYPE);
        boolean resolvedTypes = node.hasMembershipFilter()
                && node.membershipFilterIncludesDescendants()
                && membershipTypes != null && !membershipTypes.isEmpty();

        String pid = RuleNode.cleanPid(node.propertyPid());
        String parentTerm = "wd:" + RuleNode.cleanQid(parentQid);
        String lang = labelLanguage(node);
        LabelService.requireValidLanguages(lang);
        // Ranking exact, already-linked identities must keep the same candidates even
        // when their labels were absent during acquisition.
        boolean requireLabel = explicitCandidates.isEmpty()
                && node.labelConfig() != null && node.labelConfig().requireLabel();

        // ONE grouped query, SAMPLEing one representative value per included
        // field so there is exactly one row per entity — this is what makes the
        // per-parent LIMIT count DISTINCT entities. (A multi-valued field like
        // P1215, a star's several magnitude measurements, otherwise cross-
        // products the row LIMIT: Antlia gave 2 stars instead of 6.) It must be
        // a single grouped query, NOT an inner-DISTINCT subquery + outer re-
        // fetch: any outer triple pattern on ?value makes Blazegraph re-scan the
        // whole candidate set and time out (~65s).
        //
        // The label is bound inline and, when required, as a hard FILTER. For a
        // popular relation (P59 -> a constellation's ~20-30k catalog objects)
        // that restricts the scan to the handful of named entities — the
        // difference between ~7s and a 60s timeout — and it honours requireLabel
        // (the old SERVICE path labelled without restricting, so it scanned
        // everything and let unlabelled catalog stars through as bare QIDs).
        WikidataQueryBuilder q = new WikidataQueryBuilder();
        q.distinct(false);
        q.select("value");
        if (!subclassPath) q.selectRaw("(SAMPLE(?valueLabel_s) AS ?valueLabel)");

        // Sort the entities by one included field before the LIMIT (e.g.
        // brightest stars first), so the per-parent limit keeps the brightest N
        // rather than an arbitrary in-range set. The sort field is aggregated
        // with MIN (ascending) / MAX (descending) — both the value to order by
        // AND the value shown — so e.g. a star's brightest magnitude drives the
        // ranking; other fields stay SAMPLEd.
        String sortField = criteria.stream().filter(key -> key.kind() == RelatedRankCriterion.Kind.FIELD)
                .findFirst().map(RelatedRankCriterion::field).orElse("");
        var fieldOrders = new LinkedHashMap<String, Boolean>();
        for (var criterion : criteria) {
            if (criterion.kind() == RelatedRankCriterion.Kind.FIELD) {
                fieldOrders.put(criterion.field(), criterion.descending());
            }
        }
        var orderExpressions = new LinkedHashMap<String, String>();
        var presenceVariables = new LinkedHashMap<String, String>();

        // Dedup (R13): a value filter on the same property as an included field
        // binds that field's SAMPLE-source var (?<var>_s) instead of a second
        // ?value wdt:Pxx ?other that cross-products; skip the field's own triple.
        java.util.Map<String, String> sharedVars =
                sharedFilterVars(node, java.util.List.of(), "_s");

        StringBuilder includedPatterns = new StringBuilder();
        String earlyMeasure = "";
        int index = 0;
        for (RuleIncludedField f : node.includedFields()) {
            if (f != null && f.propertyPid() != null && !f.propertyPid().isBlank()) {
                String var = RuleIncludedFieldSparql.variableName(f, index);
                boolean isSort = sortField.equals(f.fieldName());
                Boolean descending = fieldOrders.get(f.fieldName());
                String agg = descending == null ? "SAMPLE" : descending ? "MAX" : "MIN";
                // DATE fields never share the filter's truthy binding: that leg
                // cannot carry their calendar or precision.
                boolean dated = RuleIncludedFieldSparql.readsValueNode(f);
                if (!isSort || read != RankedRead.WITHOUT_MEASURE) {
                    q.selectRaw("(" + agg + "(?" + var + "_s) AS ?" + var + ")");
                }
                if (descending != null) {
                    // Recover the typed time from THE packed value selected above.
                    // A separately aggregated time can come from another statement.
                    String expression = dated ? RuleIncludedFieldSparql.packedTimeExpression(var) : "?" + var;
                    orderExpressions.put(f.fieldName(), expression);
                }
                boolean presenceNeeded = f.optional() && criteria.stream().anyMatch(criterion ->
                        criterion.field().equals(f.fieldName())
                        && criterion.kind() != RelatedRankCriterion.Kind.TYPE)
                        && (!isSort || read == RankedRead.ALL_VALUES || read == RankedRead.UNRANKED);
                if (presenceNeeded) {
                    q.selectRaw("(COUNT(?" + var + "_s) AS ?" + var + "_rankingCount)");
                    presenceVariables.put(f.fieldName(), "?" + var + "_rankingCount");
                }
                // When the value filter binds this var (?<var>_s), don't emit the
                // field's own binding too.
                if (!sharedVars.containsKey(f.fieldName())) {
                    String triple = dated
                            ? RuleIncludedFieldSparql.datePattern(f, var, var + "_s")
                            : "  " + RuleIncludedFieldSparql.valuePattern(
                                    f.propertyPid(), RuleDirection.ROOT_TO_ITEM,
                                    f.qualifierCondition(), "?value", "?" + var + "_s")
                                    + "\n";
                    if (isSort && (read == RankedRead.WITH_MEASURE || read == RankedRead.WITHOUT_MEASURE)) {
                        if (read == RankedRead.WITHOUT_MEASURE) q.filterNotExists(triple.trim());
                        else if (subclassPath) earlyMeasure = triple;
                        else includedPatterns.append(triple);
                    } else {
                        includedPatterns.append(f.optional() ? "  OPTIONAL {\n  " + triple + "  }\n" : triple);
                    }
                }
            }
            index++;
        }

        boolean expandedRelatedTypes = subclassPath || !typeRanks.isEmpty()
                || !allowedTypes.isEmpty() && (node.ranksTypeFirst() || node.includeRelatedSubclasses());
        if (previewTypes || resolvedTypes || expandedRelatedTypes || node.hasQualifiedMembershipFilter()) {
            q.rawWhere("hint:Query hint:optimizer \"None\" .");
        }
        // The leading tier can start from its selective type index. If that did not
        // fill the list, bind this parent's candidates before inspecting wider types.
        boolean bindCandidatesFirst = bindParentFirst || !explicitCandidates.isEmpty();
        if (bindCandidatesFirst) {
            if (explicitCandidates.isEmpty()) appendRelatedCandidates(q, node, pid, parentTerm, previewTypes);
            else q.valuesQids("value", explicitCandidates);
            q.rawWhere(earlyMeasure);
            if (expandedRelatedTypes) q.triple("?value", "p:P31", "?relatedTypeStatement");
        }
        if (!typeRanks.isEmpty()) {
            if (rankTypesTogether) {
                var rows = typeRanks.entrySet().stream()
                        .map(entry -> "(wd:" + RuleNode.cleanQid(entry.getKey()) + " " + entry.getValue() + ")")
                        .toList();
                q.valuesTuples(List.of("allowedType", "typePriority"), rows);
                q.selectRaw("(MIN(?typePriority) AS ?relatedTypeRank)");
            } else {
                q.valuesQids("allowedType", List.copyOf(typeRanks.keySet()));
            }
            q.triple("?relatedTypeStatement", subclassPath ? "ps:P31/wdt:P279*" : "ps:P31", "?allowedType");
        } else if (subclassPath) {
            q.triple("?relatedTypeStatement", "ps:P31/wdt:P279*", "wd:" + subclassRoot);
        } else if (expandedRelatedTypes) {
            q.valuesQids("allowedType", List.copyOf(allowedTypes));
            q.triple("?relatedTypeStatement", "ps:P31", "?allowedType");
            if (!bindCandidatesFirst) q.triple("?value", "p:P31", "?relatedTypeStatement");
        }
        if (node.hasQualifiedMembershipFilter()) {
            // A selective qualified-statement membership (for example a catalogue
            // marker) is the edge's entry point. Its qualifier values are bound by
            // VALUES before lookup, so the written order is an indexed restriction,
            // not a scan followed by a FILTER.
            appendMembershipFilter(q, node);
        }
        if (!bindCandidatesFirst) appendRelatedCandidates(q, node, pid, parentTerm, previewTypes);
        if (expandedRelatedTypes) {
            // A valid city class can coexist with a preferred administrative type.
            appendCurrentRelatedTypeConditions(q);
        }
        if (!resolvedTypes && !node.hasQualifiedMembershipFilter()) {
            appendMembershipFilter(q, node);
        }
        appendSitelinkRequirement(q, node);
        appendAllowedQids(q, node);
        appendExcludedQids(q, node);
        q.filterNotInQids("value", selected);
        appendPredicateObjectFilters(q, node, expandedRelatedTypes ? List.of() : allowedTypes);
        appendValueFilterPatterns(q, node, sharedVars);   // shared -> bind ?<var>_s
        if (resolvedTypes) appendMembershipTypes(q, node, membershipTypes);
        if (includedPatterns.length() > 0) {
            q.rawWhere(includedPatterns.toString());
        }

        // Both branches ask LabelService, which owns what a configured language means:
        // the mul fallback, a comma-separated list, and "any" for no restriction at all.
        // Spelled here by hand, the required branch was = "en" — English or nothing, so
        // 126 offices named only in Turkish, Czech or Spanish were dropped from a domain
        // about historical positions — and a list inlined as one tag matched nothing and
        // generated an empty class in silence.
        String labelRestriction = LabelService.labelFilter("valueLabel_s", lang);
        if (subclassPath) {
            // A required label affects which candidates can enter the limit.
            if (requireLabel) {
                q.rawWhere("FILTER EXISTS { ?value rdfs:label ?valueLabel_s . "
                        + labelRestriction + " }");
            }
        } else if (requireLabel) {
            q.rawWhere("  ?value rdfs:label ?valueLabel_s ."
                    + (labelRestriction.isEmpty() ? "" : " " + labelRestriction));
        } else {
            // No hard requirement: still surface a name, with the same fallback.
            q.rawWhere("  OPTIONAL { ?value rdfs:label ?valueLabel_s ."
                    + (labelRestriction.isEmpty() ? "" : " " + labelRestriction) + " }");
        }

        q.groupBy("value");
        var order = new ArrayList<String>();
        for (var criterion : criteria) {
            switch (criterion.kind()) {
                case TYPE -> {
                    if (rankTypesTogether) order.add("ASC(?relatedTypeRank)");
                }
                case PRESENT, FIELD -> {
                    String count = presenceVariables.get(criterion.field());
                    // Counts only distinguish missing from known, not the number of source rows.
                    if (count != null) order.add("DESC(" + count + " > 0)");
                    String expression = orderExpressions.get(criterion.field());
                    if (criterion.kind() == RelatedRankCriterion.Kind.FIELD && expression != null
                            && !(read == RankedRead.WITHOUT_MEASURE && sortField.equals(criterion.field()))) {
                        order.add(ordering(expression, criterion.descending()));
                    }
                }
            }
        }
        if (!criteria.isEmpty()) {
            // Entities sharing the sort value at the limit would otherwise be chosen by
            // WDQS evaluation order (five constellations tie between their 6th and 7th
            // brightest star). The entity's IRI text breaks the tie: STR, because
            // Blazegraph orders a bare IRI by internal term id, which differs between
            // WDQS servers. The kept set is then stable across runs (#390).
            order.add("ASC(STR(?value))");
        }
        order.forEach(q::orderByRaw);
        if (limit > 0) {
            q.limit(limit);
        }

        if (!subclassPath) return q.build();
        var labelled = new WikidataQueryBuilder().distinct(false)
                .where("{\n" + q.build() + "}")
                .where(LabelService.service(lang, "value", "valueLabel"));
        order.forEach(labelled::orderByRaw);
        return labelled.build();
    }

    /** Direct type evidence for a bounded set returned by a related population lookup. */
    public static String relatedCandidateTypesQuery(List<String> candidates, RuleNode node) {
        var query = new WikidataQueryBuilder().select("value").select("type").select("typeLabel")
                .valuesQids("value", candidates);
        if (node.includeRelatedSubclasses()) {
            query.triple("?value", "p:P31", "?relatedTypeStatement")
                    .triple("?relatedTypeStatement", "ps:P31", "?type");
            appendCurrentRelatedTypeConditions(query);
        } else {
            query.triple("?value", "wdt:P31", "?type");
        }
        return query.where(LabelService.service(labelLanguage(node), "type", "typeLabel")).build();
    }

    private static void appendCurrentRelatedTypeConditions(WikidataQueryBuilder query) {
        query.filterNotExists("?relatedTypeStatement wikibase:rank wikibase:DeprecatedRank .");
        query.filterNotExists("?relatedTypeStatement pq:P582 ?typeEnd .");
    }

    private static String ordering(String expression, boolean descending) {
        return (descending ? "DESC(" : "ASC(") + expression + ")";
    }

    private static void appendRelatedCandidates(WikidataQueryBuilder q, RuleNode node,
            String pid, String parentTerm, boolean bindReverseValueFirst) {
        String primary = relatedCandidatePattern(node, pid, node.direction(), parentTerm, bindReverseValueFirst);
        var additional = node.additionalRelation();
        if (additional == null) {
            q.rawWhere(primary);
            return;
        }
        q.rawWhere("{");
        q.rawWhere(primary);
        q.rawWhere("} UNION {");
        q.rawWhere(relatedCandidatePattern(node, additional.propertyPid(), additional.direction(), parentTerm,
                bindReverseValueFirst));
        if (!additional.absentPropertyPid().isBlank()) {
            q.filterNotExists("?value wdt:" + additional.absentPropertyPid() + " ?excludedCandidateValue .");
        }
        q.rawWhere("}");
    }

    private static String relatedCandidatePattern(RuleNode node, String pid, RuleDirection direction,
            String parentTerm, boolean bindReverseValueFirst) {
        if (bindReverseValueFirst && direction == RuleDirection.ITEM_TO_ROOT && node.hasQualifiedMembership()) {
            return StatementPatterns.valueFromBoundObject("?value", pid, parentTerm,
                    node.membershipQualifierCondition(), "?value");
        }
        return node.hasQualifiedMembership()
                ? RuleIncludedFieldSparql.valuePattern(pid, direction,
                        node.membershipQualifierCondition(), parentTerm, "?value")
                : direction.triplePattern(parentTerm, "?value", pid);
    }

    // Constrains ?value to the node's class membership (e.g. ?value wdt:P31
    // wd:Q523 = "instance of star"), so a child edge keeps only the referenced
    // class's instances.
    private static void appendMembershipFilter(WikidataQueryBuilder q, RuleNode node) {
        for (String pattern : membershipFilterPatterns(node, "?value")) q.rawWhere(pattern);
    }

    /** The node's membership filter on {@code subject}, as WHERE patterns: THE one
     *  spelling, shared by every query that constrains a node's values to its class. */
    private static List<String> membershipFilterPatterns(RuleNode node, String subject) {
        List<String> out = new ArrayList<>();
        if (!node.hasMembershipFilter()) return out;
        if (node.hasQualifiedMembershipFilter()) {
            boolean capturesMainValue = !RuleNode.cleanQid(node.membershipQid()).isBlank();
            out.add(capturesMainValue
                    ? wikidata.query.StatementPatterns.qualifiedMembership(
                            subject, node.membershipPid(), "?membershipFilterStatement",
                            node.membershipFilterQualifierCondition())
                    : wikidata.query.StatementPatterns.qualifiedMembershipExists(
                            subject, node.membershipPid(), "?membershipFilterStatement",
                            node.membershipFilterQualifierCondition()));
            if (capturesMainValue) {
                if (node.membershipFilterIncludesDescendants()) {
                    out.add("?membershipFilterStatement ps:" + node.membershipPid()
                            + " ?membershipFilterValue .");
                    out.add("?membershipFilterValue wdt:P279* wd:"
                            + node.membershipQid() + " .");
                } else {
                    out.add("?membershipFilterStatement ps:" + node.membershipPid()
                            + " wd:" + node.membershipQid() + " .");
                }
            }
        } else if (node.membershipFilterIncludesDescendants()) {
            out.add(subject + " wdt:" + node.membershipPid() + " ?membershipFilterValue .");
            out.add("?membershipFilterValue wdt:P279* wd:" + node.membershipQid() + " .");
        } else {
            out.add(subject + " wdt:" + node.membershipPid()
                    + " wd:" + node.membershipQid() + " .");
        }
        return out;
    }

    private static void appendQualifiedMembership(WikidataQueryBuilder q, RuleNode node) {
        List<String> roots = node.allSourceQids();
        var condition = node.membershipQualifierCondition();
        String pid = RuleNode.cleanPid(node.propertyPid());
        boolean fromSubjects = node.direction() == RuleDirection.ROOT_TO_ITEM;
        if (fromSubjects) {
            q.valuesQids("root", roots);
            q.rawWhere(StatementPatterns.value("?root", pid, "?value", condition, "membership"));
            return;
        }
        q.rawWhere(roots.isEmpty()
                ? wikidata.query.StatementPatterns.qualifiedMembershipExists(
                        "?value", RuleNode.cleanPid(node.propertyPid()),
                        "?membershipStatement", node.membershipQualifierCondition())
                : wikidata.query.StatementPatterns.qualifiedMembership(
                        "?value", RuleNode.cleanPid(node.propertyPid()),
                        "?membershipStatement", node.membershipQualifierCondition()));
        if (roots.isEmpty()) return;
        q.valuesQids(node.membershipIncludesDescendants() ? "membershipRoot" : "root", roots);
        if (node.membershipIncludesDescendants()) {
            q.rawWhere("?root wdt:P279* ?membershipRoot .");
        }
        q.rawWhere("?membershipStatement ps:" + RuleNode.cleanPid(node.propertyPid())
                + " ?root .");
    }

    // The resolved form of a membership that includes subclasses: "type is one of
    // these", tested on the members still standing after the value filters.
    private static void appendMembershipTypes(WikidataQueryBuilder q, RuleNode node,
                                              java.util.Collection<String> types) {
        q.triple("?value", "wdt:" + node.membershipPid(), "?membershipFilterValue");
        q.rawWhere("FILTER(?membershipFilterValue IN (" + String.join(", ", types.stream()
                .map(RuleNode::cleanQid).filter(WikidataIds::isQid)
                .map(qid -> "wd:" + qid).toList()) + "))");
    }

    // "Notable only": require an English Wikipedia article. A selective entry
    // that bounds a huge class (Q523 ~3M) to its ~2886 notable members, so the
    // scan completes and returns famous entities. See SPARQL rules R10.

    /**
     * Required fields as membership CONSTRAINTS: one non-OPTIONAL triple each, into
     * a throwaway variable that is never selected. Selecting them would put a
     * multi-valued property in the row shape, and the LIMIT would then count
     * value-pairs instead of instances; the values themselves are captured later
     * over the bounded member set.
     */

    /**
     * Class-level importance ranking plus the LIMIT it governs — THE one place this
     * is emitted, because every query that decides WHICH instances to keep needs the
     * identical shape. Returns false when the node has no ranking, leaving the caller
     * to apply its own LIMIT.
     *
     * <p>ORDER BY goes INSIDE the limited subquery (R11) so the LIMIT picks the top-N
     * rather than an arbitrary N, and the GROUP BY collapses a multi-valued measure to
     * one row per entity — without it the LIMIT counts measure-rows, not instances.
     */
    private static boolean appendRankAndLimit(WikidataQueryBuilder q, RuleNode node, boolean indexedSitelinkBand) {
        if (!node.hasRank()) {
            return false;
        }
        if (indexedSitelinkBand) {
            // The input has one count per item. DISTINCT removes duplicates from
            // matching several membership targets without aggregating the count.
            q.select("rankMeasure");
            q.orderByRaw(memberRankOrder(node)).orderByRaw("ASC(STR(?value))").limit(node.limit());
            return true;
        }
        if (node.rankBySitelinks()) {
            q.rawWhere("?value wikibase:sitelinks ?rankMeasure .");
            if (node.hasRankBand()) q.selectRaw("(MAX(?rankMeasure) AS ?sitelinkCount)");
        } else {
            q.rawWhere("OPTIONAL { " + RuleIncludedFieldSparql.valuePattern(
                    node.rankPropertyPid(), RuleDirection.ROOT_TO_ITEM,
                    node.rankCondition(), "?value", "?rankMeasure") + " }");
        }
        appendRankBand(q, node);
        q.orderByRaw((node.rankDescending() ? "DESC" : "ASC") + "(MAX(?rankMeasure))");
        if (node.rankBySitelinks()) q.orderByRaw("ASC(STR(?value))");
        q.groupByNonAggregateSelects();
        q.limit(node.limit());
        return true;
    }

    private static String memberRankOrder(RuleNode node) {
        return (node.rankDescending() ? "DESC" : "ASC") + "(?rankMeasure)";
    }

    private static void appendIndexedSitelinkBand(WikidataQueryBuilder q, RuleNode node) {
        long width = node.rankUntil() - node.rankFrom();
        if (width > 0 && width <= INDEXED_SITELINK_BAND_WIDTH) {
            // Sitelink counts are integers. Exact literal lookups keep these narrow
            // bands on the object index, including a band that cannot be split further.
            q.rawWhere("hint:Query hint:optimizer \"None\" .");
            var counts = new ArrayList<String>();
            for (long count = node.rankFrom(); count < node.rankUntil(); count++) {
                counts.add(Long.toString(count));
            }
            q.valuesRaw("rankMeasure", counts);
            q.rawWhere("?value wikibase:sitelinks ?rankMeasure .");
            return;
        }
        q.rawWhere("?value wikibase:sitelinks ?rankMeasure .");
        q.rawWhere("hint:Prior hint:rangeSafe true .");
        q.rawWhere("hint:Prior hint:runFirst true .");
        appendRankBand(q, node);
    }

    /**
     * The half-open band [from, until) that restricts this query to one slice of the
     * ranking measure. Bands are how a membership scan too large for one request is
     * partitioned: the measure is per-entity and monotone, so the bands are disjoint,
     * cover the range exactly, and can be walked most-notable-first.
     */
    private static void appendRankBand(WikidataQueryBuilder q, RuleNode node) {
        if (!node.hasRankBand()) {
            return;
        }
        StringBuilder filter = new StringBuilder("FILTER(");
        if (node.rankFrom() != RuleNode.UNBOUNDED) {
            filter.append("?rankMeasure >= ").append(node.rankFrom());
        }
        if (node.rankUntil() != RuleNode.UNBOUNDED) {
            if (node.rankFrom() != RuleNode.UNBOUNDED) {
                filter.append(" && ");
            }
            filter.append("?rankMeasure < ").append(node.rankUntil());
        }
        q.rawWhere(filter.append(")").toString());
    }

    private static void appendMembershipConstraints(
            WikidataQueryBuilder q, RuleNode node) {

        int i = 0;
        for (RuleIncludedField f : node.membershipConstraints()) {
            if (f == null) continue;
            String pid = RuleNode.cleanPid(f.propertyPid());
            if (!WikidataIds.isPid(pid)) continue;
            q.rawWhere(RuleIncludedFieldSparql.valuePattern(f, "?value", "?required" + i));
            i++;
        }
    }

    private static final String ARTICLE_PATTERN =
            "?value_article schema:about ?value ; schema:isPartOf <https://en.wikipedia.org/> .";
    public static final String CATALOGUE_RECORD = "catalogueRecord";

    private static void appendSitelinkRequirement(WikidataQueryBuilder q, RuleNode node) {
        if (node.requireSitelink()) {
            q.rawWhere(ARTICLE_PATTERN);
        }
    }

    private static void appendCatalogueRequirement(WikidataQueryBuilder query, RuleNode node) {
        var fallback = node.catalogueReferenceFallback();
        String record = "?" + CATALOGUE_RECORD;
        String matches = fallback.urlPrefixes().stream().map(prefix -> {
                    String literal = "\"" + WikidataQueryBuilder.sparqlString(prefix) + "\"";
                    return "(STRSTARTS(STR(" + record + "), " + literal + ") && STR("
                            + record + ") != " + literal + ")";
                })
                .collect(java.util.stream.Collectors.joining(" || "));
        query.select(CATALOGUE_RECORD);
        query.rawWhere("?value p:" + fallback.property() + " ?catalogueStatement .\n"
                + "?catalogueStatement wikibase:rank ?catalogueRank ; prov:wasDerivedFrom/pr:P854 " + record + " .\n"
                + "FILTER(?catalogueRank != wikibase:DeprecatedRank && (" + matches + "))\n"
                + "FILTER NOT EXISTS { " + ARTICLE_PATTERN + " }");
    }

    private static String labelLanguage(RuleNode node) {
        RuleLabelConfig cfg = node.labelConfig();
        String lang = cfg == null ? "en" : cfg.language();
        return lang == null || lang.isBlank() ? "en" : lang;
    }

    public static String inlinedValuesQuery(
            RuleNode node, List<RuleEdge> simpleEdges) {
        // Keep old method available, but the new path is fieldOptimizedValuesQuery.
        return valuesQuery(node);
    }

    private static String inlinedPairVar(RuleIncludedField field) {
        return field.fieldName().replaceAll("[^A-Za-z0-9_]", "_") + "_pair";
    }

    private static String inlinedValueVar(RuleIncludedField field) {
        return "?" + field.fieldName().replaceAll("[^A-Za-z0-9_]", "_") + "_gc";
    }

    private static String inlinedLabelVar(RuleIncludedField field) {
        return "?" + field.fieldName().replaceAll("[^A-Za-z0-9_]", "_") + "_gcLabel";
    }

    private static String inlinedConcatExpression(RuleIncludedField field) {
        return "CONCAT(STR(" + inlinedValueVar(field) + "), \""
                + PAIR_SEPARATOR
                + "\", COALESCE("
                + inlinedLabelVar(field)
                + ", \"\"))";
    }

    private static void appendInlinedFieldPatterns(
            WikidataQueryBuilder q,
            List<RuleIncludedField> inlinedFields,
            RuleNode node,
            boolean rootBound) {

        // The class membership traverses this predicate/direction from ?value.
        String memberTriple = node.direction().triplePattern(
                "?root", "?value", RuleNode.cleanPid(node.propertyPid()));

        for (RuleIncludedField field : inlinedFields) {
            String pid = RuleNode.cleanPid(field.propertyPid());
            String valueVar = inlinedValueVar(field);
            String labelVar = inlinedLabelVar(field);
            String pairVar = inlinedPairVar(field);

            // If this inlined field walks the SAME predicate/direction from ?value
            // as the membership, its values ARE the matched ?root(s): reuse the
            // already-bound ?root instead of a second self-join over that predicate.
            // The self-join cross-products (N roots x M targets) per value AND
            // re-fetches values outside the root set that get restricted back to it
            // anyway — reuse both restores correctness and is far cheaper (Oscars
            // P1411 target: ~62s -> ~10s). Same predicate + direction => the field's
            // object variable is interchangeable with ?root.
            boolean reuseRoot = rootBound
                    && !field.hasMembership()
                    && !field.hasQualifierCondition()
                    && memberTriple.equals(
                            field.direction().triplePattern("?value", "?root", pid));
            if (reuseRoot) {
                q.rawWhere("""
                    OPTIONAL {
                      ?root rdfs:label %s .
                      %s
                    }
                    BIND(CONCAT(STR(?root), "§", COALESCE(%s, "")) AS ?%s)
                    """.formatted(labelVar,
                            wikidata.query.LabelService.labelFilter(labelVar, null),
                            labelVar, pairVar));
                continue;
            }

            // ROOT_TO_ITEM: ?value wdt:P ?x_gc ; ITEM_TO_ROOT: ?x_gc wdt:P ?value
            // (incoming, e.g. "episode in"/"facet of" pointing AT this entity).
            String triple = RuleIncludedFieldSparql.valuePattern(field, "?value", valueVar);
            // Constrain the value to the referenced class's type, if requested
            // (e.g. keep only P31=Episode, dropping videogames/novels).
            String typeConstraint = RuleIncludedFieldSparql.membershipPattern(
                    field, valueVar, pairVar);
            if (!typeConstraint.isEmpty()) {
                typeConstraint = "  " + typeConstraint.replace("\n", "\n  ") + "\n";
            }

            q.rawWhere("""
                OPTIONAL {
                  %s
                %s  OPTIONAL {
                    %s rdfs:label %s .
                    %s
                  }
                  BIND(CONCAT(STR(%s), "§", COALESCE(%s, "")) AS ?%s)
                }
                """.formatted(
                    triple,
                    typeConstraint,
                    valueVar,
                    labelVar,
                    wikidata.query.LabelService.labelFilter(labelVar, null),
                    valueVar,
                    labelVar,
                    pairVar));
        }
    }

    private static void appendValueFilterSelects(
            WikidataQueryBuilder q, RuleNode node) {
        appendValueFilterSelects(q, node, java.util.Set.of());
    }

    // skipFieldNames = value filters that reuse an included field's var (deduped,
    // R13) — their value is projected as the included field's var, not a second.
    private static void appendValueFilterSelects(
            WikidataQueryBuilder q, RuleNode node, java.util.Set<String> skipFieldNames) {
        for (domain.compile.filter.WikidataValueFilter vf : node.valueFilters()) {
            if (!WikidataValueFilterSparql.valid(vf)) continue;
            if (vf.fieldName() != null && skipFieldNames.contains(vf.fieldName())) continue;
            q.select(vf.variableName());
        }
    }

    // fieldName -> the included field's var, for fields that have BOTH a value
    // filter and an included field on the same property. The value filter binds
    // that one var (appendWhereOnVar) instead of a second binding that cross-
    // products (R13); the included field's own WHERE pattern is then skipped.
    private static java.util.Map<String, String> sharedFilterVars(
            RuleNode node, List<RuleIncludedField> skipFields, String varSuffix) {
        java.util.Set<String> filtered = new java.util.HashSet<>();
        for (domain.compile.filter.WikidataValueFilter vf : node.valueFilters())
            if (WikidataValueFilterSparql.valid(vf)
                    && vf.fieldName() != null && !vf.fieldName().isBlank())
                filtered.add(vf.fieldName());
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        if (filtered.isEmpty()) return map;
        int i = 0;
        for (RuleIncludedField f : node.includedFields()) {
            if (f != null && (skipFields == null || !skipFields.contains(f))
                    && !RuleIncludedFieldSparql.readsValueNode(f)
                    && f.fieldName() != null && filtered.contains(f.fieldName()))
                map.put(f.fieldName(),
                        RuleIncludedFieldSparql.variableName(f, i) + varSuffix);
            i++;
        }
        return map;
    }

    private static void appendIncludedFieldSelects(
            WikidataQueryBuilder q,
            RuleNode node,
            List<RuleIncludedField> skipFields) {
        appendIncludedFieldSelects(q, node, skipFields, true);
    }

    private static void appendIncludedFieldSelects(
            WikidataQueryBuilder q,
            RuleNode node,
            List<RuleIncludedField> skipFields,
            boolean withLabels) {

        if (node.includedFields().isEmpty()) return;
        int index = 0;
        for (RuleIncludedField field : node.includedFields()) {
            if (field == null) { index++; continue; }
            if (skipFields.contains(field)) { index++; continue; }

            String var = RuleIncludedFieldSparql.variableName(field, index);
            q.select(var);
            if (withLabels && !field.isMediaField()) q.select(var + "Label");
            index++;
        }
    }

    // Grouped-path selects: SAMPLE each single-valued field (so it aggregates to
    // one value per entity and drops out of GROUP BY); a non-inlined COLLECTION
    // field stays a plain non-aggregate select (its multiplicity is intended).
    // The SAMPLE source is ?<var>_s, projected back AS ?<var> so the SELECT name
    // and the extractor's index-based var are unchanged.
    private static void appendGroupedScalarSelects(
            WikidataQueryBuilder q, RuleNode node,
            List<RuleIncludedField> skipFields, boolean withLabels) {

        if (node.includedFields().isEmpty()) return;
        int index = 0;
        for (RuleIncludedField field : node.includedFields()) {
            if (field == null) { index++; continue; }
            if (skipFields.contains(field)) { index++; continue; }
            String var = RuleIncludedFieldSparql.variableName(field, index);
            if (field.collection()) {
                q.select(var);
                if (withLabels && !field.isMediaField()) q.select(var + "Label");
            } else {
                q.selectRaw("(SAMPLE(?" + var + "_s) AS ?" + var + ")");
                if (withLabels && !field.isMediaField()) {
                    q.selectRaw("(SAMPLE(?" + var + "_sLabel) AS ?" + var + "Label)");
                }
            }
            index++;
        }
    }

    // Grouped-path patterns matching {@link #appendGroupedScalarSelects}: scalar
    // fields bind ?<var>_s (SAMPLE source); collection fields keep the shared
    // util's plain binding. Honours direction, optionality, a membership type
    // constraint, and media (no label).
    private static void appendGroupedScalarPatterns(
            WikidataQueryBuilder q, RuleNode node,
            List<RuleIncludedField> skipFields, boolean withLabels) {

        if (node.includedFields().isEmpty()) return;

        // Collection (non-inlined) fields: delegate to the shared util, skipping
        // every scalar so only collections are emitted with plain vars.
        List<RuleIncludedField> scalarSkip = new ArrayList<>(skipFields);
        for (RuleIncludedField f : node.includedFields()) {
            if (f != null && !f.collection()) scalarSkip.add(f);
        }
        StringBuilder collSb = new StringBuilder();
        RuleIncludedFieldSparql.appendWherePatterns(
                collSb, node.includedFields(), withLabels, scalarSkip);
        if (!collSb.isEmpty()) q.rawWhere(collSb.toString());

        // Scalar fields: emit with the ?<var>_s SAMPLE source var.
        int index = 0;
        for (RuleIncludedField field : node.includedFields()) {
            if (field == null
                    || field.propertyPid() == null || field.propertyPid().isBlank()
                    || field.collection() || skipFields.contains(field)) {
                index++;
                continue;
            }
            String baseVar = RuleIncludedFieldSparql.variableName(field, index);
            String var = baseVar + "_s";
            boolean label = withLabels && !field.isMediaField();
            String triple = RuleIncludedFieldSparql.readsValueNode(field)
                    ? RuleIncludedFieldSparql.datePattern(field, baseVar, var)
                    : RuleIncludedFieldSparql.valuePattern(field, "?value", "?" + var);
            StringBuilder sb = new StringBuilder();
            sb.append("  OPTIONAL {\n    ").append(triple).append("\n");
            if (field.hasMembership()) {
                sb.append("    ").append(RuleIncludedFieldSparql.membershipPattern(
                                field, "?" + var, var)
                                .replace("\n", "\n    "))
                        .append("\n");
            }
            if (label) {
                sb.append("    OPTIONAL { ?").append(var)
                  .append(" rdfs:label ?").append(var)
                  .append("Label . FILTER(LANG(?").append(var)
                  .append("Label) = \"en\") }\n");
            }
            sb.append("  }\n");
            q.rawWhere(sb.toString());
            index++;
        }
    }

    private static void appendLabelPattern(
            WikidataQueryBuilder q, RuleNode node) {

        RuleLabelConfig cfg = node.labelConfig();
        boolean required = cfg != null && cfg.requireLabel();
        String lang = cfg == null ? "en" : cfg.language();

        q.rdfsLabelPattern("value", lang, required);
    }

    private static void appendAllowedQids(
            WikidataQueryBuilder q, RuleNode node) {
        if (node.includedQids().isEmpty()) return;
        q.filterInAsValues("value", node.includedQids());
    }

    private static void appendExcludedQids(
            WikidataQueryBuilder q, RuleNode node) {
        if (node.excludedQids().isEmpty()) return;
        q.filterNotInQids("value", node.excludedQids());
    }

    private static void appendPredicateObjectFilters(
            WikidataQueryBuilder q, RuleNode node) {
        appendPredicateObjectFilters(q, node, node.allowedTypeQids());
    }

    private static void appendPredicateObjectFilters(
            WikidataQueryBuilder q, RuleNode node, java.util.Collection<String> allowedTypes) {
        String typePattern = allowedTypePattern(allowedTypes, "?value");
        if (!typePattern.isEmpty()) q.rawWhere(typePattern);
        for (RuleNode.PredicateObjectExclusion e
                : node.excludedPredicateObjects()) {
            String pid = RuleNode.cleanPid(e.predicatePid());
            String qid = RuleNode.cleanQid(e.objectQid());
            if (!WikidataIds.isPid(pid) || !WikidataIds.isQid(qid)) continue;
            q.filterNotExists("?value wdt:" + pid + " wd:" + qid + " .");
        }
    }

    private static String allowedTypePattern(java.util.Collection<String> allowedTypes, String subject) {
        if (allowedTypes.isEmpty()) return "";
        // EXISTS keeps one row per member even when several allowed types match.
        return "FILTER EXISTS { "
                + wikidata.query.template.sparql.SparqlValues.clause("allowedType", allowedTypes)
                + " " + subject + " wdt:P31 ?allowedType . }";
    }

    private static void appendValueFilterPatterns(
            WikidataQueryBuilder q, RuleNode node) {
        appendValueFilterPatterns(q, node, java.util.Map.of());
    }

    // sharedVars: fieldName -> an already-bound included var to reuse (R13). A
    // matched filter binds that var; others emit their own binding + filter.
    private static void appendValueFilterPatterns(
            WikidataQueryBuilder q, RuleNode node,
            java.util.Map<String, String> sharedVars) {
        if (node.valueFilters().isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (domain.compile.filter.WikidataValueFilter vf : node.valueFilters()) {
            if (!WikidataValueFilterSparql.valid(vf)) continue;
            String shared = vf.fieldName() == null ? null : sharedVars.get(vf.fieldName());
            if (shared != null) {
                WikidataValueFilterSparql.appendWhereOnVar(sb, vf, shared);
            } else {
                WikidataValueFilterSparql.appendWherePatterns(sb, java.util.List.of(vf));
            }
        }
        if (!sb.isEmpty()) q.rawWhere(sb.toString());
    }

    private static void appendIncludedFieldPatterns(
            WikidataQueryBuilder q,
            RuleNode node,
            List<RuleIncludedField> skipFields) {
        appendIncludedFieldPatterns(q, node, skipFields, true);
    }

    private static void appendIncludedFieldPatterns(
            WikidataQueryBuilder q,
            RuleNode node,
            List<RuleIncludedField> skipFields,
            boolean withLabels) {

        if (node.includedFields().isEmpty()) return;

        // Pass the FULL field list + the skip set (not a pre-filtered list) so
        // the pattern var index matches the SELECT/extractor, which index over
        // the full list with skip-and-increment. Pre-filtering would re-index
        // later fields (e.g. image -> ?image_0 in the pattern but ?image_1 in
        // the SELECT, so the image never binds).
        StringBuilder sb = new StringBuilder();
        RuleIncludedFieldSparql.appendWherePatterns(
                sb, node.includedFields(), withLabels, skipFields);
        if (!sb.isEmpty()) q.rawWhere(sb.toString());
    }


}
