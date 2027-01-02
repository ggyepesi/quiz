package domain.runtime;

import domain.datasource.http.SharedHttpTransport;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.wikidata.CatalogueReferenceFallback;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.WikidataStatementSource;

import wikidata.WikidataIds;

import domain.runtime.WikidataDynamicObject;

import wikidata.query.template.rule.RuleIncludedFieldSparql;
import wikidata.api.WikidataApiClient;
import domain.config.RuleDirection;
import domain.config.ParentRankLimit;
import wikidata.query.template.rule.RuleNodeQueryBuilder;
import wikidata.query.template.rule.RuleNodeQueryBuilder.RankedRead;
import domain.config.RelatedRankCriterion;
import domain.compile.rule.RuleIncludedField;
import domain.compile.rule.RuleEdge;
import domain.compile.rule.RuleNode;
import wikidata.api.FactDemand;
import wikidata.api.FactDemandBinder;
import wikidata.WikidataBinding;
import wikidata.WikidataBatchFailureClassifier;
import wikidata.WikidataSparqlClient;
import wikidata.explore.CommonsMedia;
import domain.compile.filter.WikidataValueFilter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Field-based extractor.
 *
 * User-visible fields remain fields. Internally:
 * - media/scalar fields -> normal included fields
 * - simple Entity/Object List fields -> GROUP_CONCAT in root query
 * - complex child edges -> batched child queries
 */
public class RuleTreeExtractor {
    // Not final: a shared registry can be injected so several class runs
    // (a whole-domain generation) pool into one graph — an entity referenced by
    // one class and generated as another's root is then a single, type-stamped
    // object, with references already linked.
    private final WikidataObjectRegistry registry;

    private static final int BATCH_SIZE = 50;
    private static final int RANKED_RELATED_BATCH_SIZE = 10;
    // Where the open top band starts. Bands below it halve down to zero, so this only
    // sets how finely the notable tail is cut, not what is covered.
    private static final long TOP_RANK_BAND = 64;
    private static final int POOL_SIZE  = 3;
    // Concurrent per-parent child queries within one edge (kept modest so we
    // don't hammer the SPARQL endpoint).
    private static final int EDGE_PARENT_POOL = 4;
    private static final String PIPE_REGEX = "\\|";
    private static final String PAIR_SEPARATOR = "§";

    private final WikidataSparqlClient client;
    private GenerationLog log = GenerationLog.NOOP;

    // How the batched stages retry and narrow. Run-scoped, never part of the model:
    // with correct partitioning the result is identical whatever the batch size.
    private batch.BatchPolicy batchPolicy = batch.BatchPolicy.defaults().withResume(false);
    private work.CancellationToken cancellation = new work.CancellationToken();

    public int relatedLookupConcurrency() {
        return Math.min(EDGE_PARENT_POOL, client.maxParallelRequests());
    }

    public RuleTreeExtractor batchPolicy(batch.BatchPolicy policy) {
        this.batchPolicy = policy == null
                ? batch.BatchPolicy.defaults().withResume(false) : policy;
        return this;
    }

    /** Binds every adaptive batch stage to the owning process cancellation token. */
    public RuleTreeExtractor cancellation(work.CancellationToken token) {
        this.cancellation = token == null ? new work.CancellationToken() : token;
        return this;
    }

    // The action-API client for wbgetentities (labels + outgoing entity claims) —
    // the reliable, non-SPARQL path. Lazily created with the project user agent;
    // override via api(...) to share one / inject logging.
    private WikidataApiClient api;
    private boolean deferLabels;
    private List<FactDemand> factDemands = List.of();
    private RankedLookupRecovery.Step lookupRecovery;

    public RuleTreeExtractor lookupRecovery(RankedLookupRecovery.Step recovery) {
        this.lookupRecovery = recovery;
        return this;
    }

    public RuleTreeExtractor api(WikidataApiClient api) {
        this.api = api;
        return this;
    }

    /** Whole-domain generation hydrates labels once after semantic closure. */
    public RuleTreeExtractor deferLabels(boolean defer) {
        this.deferLabels = defer;
        return this;
    }

    /** Prospective downstream claims to retain with this root population's fetch. */
    public RuleTreeExtractor factDemands(List<FactDemand> demands) {
        this.factDemands = demands == null ? List.of() : List.copyOf(demands);
        return this;
    }

    private WikidataApiClient api() {
        if (api == null) {
            api = new WikidataApiClient(SharedHttpTransport.userAgent("QuizProject/1.0"));
        }
        return api;
    }

    // Per-parent child queries that fail (timeout / error) are caught so one
    // parent doesn't abort the run — but they're COUNTED so a partial extraction
    // is surfaced loudly, not silent (a swallowed failure = missing children).
    // Field name -> the calendar models seen on it that this build cannot translate.
    // Written from the parallel child-query workers, so it is concurrent by the same
    // rule any worker-written collection is.
    private final java.util.Map<String, java.util.Set<String>> untranslatedCalendars =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Fields that carried a calendar model this build does not know, and which
     *  models they were. Empty when every date was translated. */
    public java.util.Map<String, java.util.Set<String>> untranslatedCalendars() {
        return java.util.Map.copyOf(untranslatedCalendars);
    }

    private final java.util.concurrent.atomic.AtomicInteger childQueryFailures =
            new java.util.concurrent.atomic.AtomicInteger();

    /** Child (per-parent edge) queries that failed during this run — a non-zero
     *  count means the extracted pool is PARTIAL. */
    public int childQueryFailures() {
        return childQueryFailures.get();
    }

    public RuleTreeExtractor(WikidataSparqlClient client) {
        this(client, new WikidataObjectRegistry());
    }

    /** Shares {@code registry} across runs (whole-domain generation). */
    public RuleTreeExtractor(WikidataSparqlClient client, WikidataObjectRegistry registry) {
        this.client = client;
        this.registry = registry == null ? new WikidataObjectRegistry() : registry;
    }

    public void log(GenerationLog log) {
        this.log = log == null ? GenerationLog.NOOP : log;
    }

    public void log(Consumer<String> log) {
        this.log = GenerationLog.of(log);
    }

    public WikidataObjectRegistry registry() {
        return registry;
    }

    public static String valuesQuery(RuleNode node) {
        return RuleNodeQueryBuilder.valuesQuery(node);
    }

    public static String valuesQueryForSpecificParent(
            RuleNode node, String parentQid) {
        return RuleNodeQueryBuilder.valuesQueryForSpecificParent(node, parentQid);
    }

    public static String batchedValuesQuery(
            RuleNode node, List<String> parentQids) {
        return RuleNodeQueryBuilder.batchedValuesQuery(node, parentQids);
    }

    public static String fieldOptimizedValuesQuery(RuleNode node) {
        return RuleNodeQueryBuilder.fieldOptimizedValuesQuery(node);
    }

    public static List<RuleEdge> simpleEdges(RuleNode parent) {
        List<RuleEdge> simple = new ArrayList<>();
        for (RuleEdge edge : parent.edges()) {
            if (edge == null || edge.childNode() == null || edge.readsUniqueStatement()) continue;
            RuleNode child = edge.childNode();
            if (!child.edges().isEmpty()) continue;
            if (!child.includedFields().isEmpty() || child.hasRelatedRanking()) continue;
            if (!child.valueFilters().isEmpty()) continue;
            if (edge.restrictedToStartingSubjects() || child.hasQualifiedMembership()
                    || child.additionalRelation() != null || !child.allowedTypeQids().isEmpty()) continue;
            if (!child.excludedPredicateObjects().isEmpty()) continue;
            String pid = RuleNode.cleanPid(child.propertyPid());
            if (!WikidataIds.isPid(pid)) continue;
            simple.add(edge);
        }
        return simple;
    }

    public static List<RuleEdge> complexEdges(RuleNode parent) {
        Set<RuleEdge> simpleSet = new java.util.HashSet<>(simpleEdges(parent));
        List<RuleEdge> complex = new ArrayList<>();
        for (RuleEdge edge : parent.edges())
            if (edge != null && !simpleSet.contains(edge)) complex.add(edge);
        return complex;
    }

    public List<WikidataDynamicObject> load(
            RuleNode rootNode, int childDepth) throws Exception {
        return load(rootNode, childDepth, log);
    }

    public List<WikidataDynamicObject> load(
            RuleNode rootNode,
            int childDepth,
            GenerationLog progress) throws Exception {

        if (progress == null) progress = GenerationLog.NOOP;

        List<RuleIncludedField> inlinedFields =
                RuleNodeQueryBuilder.simpleInlinedFields(rootNode);
        List<RuleEdge> complex = complexEdges(rootNode);
        System.out.println("Included fields:");
        for (RuleIncludedField f : rootNode.includedFields()) {
            System.out.println(
                    "  " + f.fieldName()
                            + " pid=" + f.propertyPid()
                            + " kind=" + f.kind()
                            + " collection=" + f.collection()
                            + " inline=" + RuleNodeQueryBuilder.isInlineableEntityListField(f));
        }

        System.out.println("Inlined fields: " + inlinedFields.size());
        List<WikidataDynamicObject> roots;

        List<RuleIncludedField> membershipTargets = needsRankedParents(rootNode) || rankedCandidatePopulation(rootNode)
                || rootNode.orderedExplicitPopulation() ? List.of() : membershipFields(rootNode, !inlinedFields.isEmpty());
        if (!inlinedFields.isEmpty() || !membershipTargets.isEmpty() || needsRankedParents(rootNode)
                || rankedCandidatePopulation(rootNode) || rootNode.orderedExplicitPopulation()) {
            // Stage 1 – Membership backbone.
            //
            // Logical operation:
            //   Discover the complete set of root members.
            //
            // Physical execution:
            //   sampleCopy keeps every membership constraint (multi-target QIDs,
            //   value filters, sitelink requirements and exclusions) but removes
            //   included fields. The resulting label-free backbone has no
            //   GROUP_CONCAT and can therefore return the complete member set
            //   reliably.
            //
            // For a large fixed multi-root membership, a membership target field
            // can be captured directly from the same backbone join. The query
            // exposes both ?value and ?root, producing membership edges
            // (member -> membership root). Those edges are materialized as fields
            // without repeating the expensive relation in a later enrichment query.
            //
            // Keeping membership discovery separate from field capture makes the
            // served roots deterministic without confusing a failed capture with a
            // genuinely missing value. Any field-capture failure aborts generation.
            MembershipBackbone backbone =
                    runBackbone(rootNode, membershipTargets, progress);
            List<WikidataDynamicObject> members = backbone.members();
            progress.message("wbgetentities will fetch for " + members.size()
                                     + " member entities (plus any QID-only label refs).\n");
            if (!membershipTargets.isEmpty()) {
                materializeMembershipTargets(
                        members, membershipTargets, backbone.edges());
            }

            // Stage 2 – Member field capture.
            //
            // Populate the remaining direct fields over the already discovered
            // members. OUTGOING fields are the member's own claims (QIDs, literals
            // and media alike), so they are fetched together through wbgetentities;
            // querying common outgoing properties through WDQS can trigger full scans.
            //
            // INCOMING fields have no corresponding claim on the member itself, so
            // they remain on the member-batched SPARQL path.
            List<RuleIncludedField> directFields = new ArrayList<>();
            for (RuleIncludedField f : rootNode.includedFields()) {
                if (!membershipTargets.contains(f)) directFields.add(f);
            }
            List<RuleIncludedField> outgoing = new ArrayList<>();
            List<RuleIncludedField> incoming = new ArrayList<>();
            for (RuleIncludedField f : directFields) {
                if (f.direction() == RuleDirection.ROOT_TO_ITEM) {
                    requireApiProperty(rootNode, f);
                    outgoing.add(f);
                }
                else if (inlinedFields.contains(f)) incoming.add(f);
            }
            if (!outgoing.isEmpty() || !factDemands.isEmpty()) {
                captureOutgoingFieldsViaApi(members, outgoing, progress);
            }
            if (!incoming.isEmpty()) {
                captureMemberFields(members, incoming, progress);
            }

            // Residual enrichment handles only fields not covered by Stage 1 or
            // Stage 2. It runs against a copy of the node with membership-target and
            // member-captured fields removed. If no inlined field remains, the heavy
            // field-optimized query is skipped entirely.
            List<RuleIncludedField> specialized = new ArrayList<>(membershipTargets);
            specialized.addAll(outgoing);
            specialized.addAll(incoming);
            RuleNode enrichNode = rootNode;
            List<RuleIncludedField> enrichFields = inlinedFields;
            if (!specialized.isEmpty()) {
                enrichNode = rootNode.sampleCopy(rootNode.limit());
                for (RuleIncludedField f : rootNode.includedFields()) {
                    if (!specialized.contains(f)) enrichNode.addIncludedField(f);
                }
                enrichFields = RuleNodeQueryBuilder.simpleInlinedFields(enrichNode);
            }

            // Stage 2 captures EVERY entity-list field, so no inlined field can
            // reach the residual: the heavy fieldOptimizedValuesQuery — the shape
            // that soft-timed-out on a large membership — is unreachable by
            // construction and no longer called here.
            if (!enrichFields.isEmpty()) {
                throw new IllegalStateException(
                        "entity-list field(s) " + enrichFields.stream()
                                .map(RuleIncludedField::fieldName).toList()
                                + " reached the residual query; Stage 2 must capture them");
            }

            // Scalar/media fields still need a query, but bounded by the members the
            // backbone already found rather than re-scanning the class.
            List<WikidataDynamicObject> enriched = enrichNode == rootNode ? List.of()
                    : captureResidualFields(enrichNode, members, progress);

            // Union by qid (both paths share registry instances). Enrichment errors
            // propagate before this point, so an incomplete field set is never
            // published as a successful result.
            LinkedHashMap<String, WikidataDynamicObject> byQid = new LinkedHashMap<>();
            for (WikidataDynamicObject o : members) byQid.put(o.qid(), o);
            for (WikidataDynamicObject o : enriched) byQid.putIfAbsent(o.qid(), o);
            roots = new ArrayList<>(byQid.values());
        } else {
            String sparql = RuleNodeQueryBuilder.valuesQuery(rootNode);
            roots = runRootQuery("Root query", sparql, progress,
                                 () -> runValueQuery(rootNode, sparql));
            if (!factDemands.isEmpty()) {
                captureOutgoingFieldsViaApi(roots, List.of(), progress);
            }
        }

        // Stage 4 – Recursive child extraction.
        //
        // Complex child edges are loaded only after the root membership and root
        // fields are stable. Each child load reuses the shared registry, so repeated
        // references resolve to the same canonical object.
        if (childDepth > 0 && !complex.isEmpty()) {
            loadComplexEdgesParallel(roots, rootNode, complex,
                                     childDepth, progress);
        } else if (childDepth == 0 && !rootNode.edges().isEmpty()) {
            progress.message("Child depth is 0; child edges were not loaded.\n");
        }

        if (!untranslatedCalendars.isEmpty()) {
            StringBuilder note = new StringBuilder(
                    "WARNING: calendar model(s) not translated during \""
                            + rootNode.name() + "\" extraction — those values are kept "
                            + "as text rather than dated, which is the honest answer "
                            + "when the calendar they state is unknown:\n");
            untranslatedCalendars.entrySet().stream()
                    .sorted(java.util.Map.Entry.comparingByKey())
                    .forEach(e -> note.append("    ").append(e.getKey()).append(" ← ")
                            .append(String.join(", ",
                                    new java.util.TreeSet<>(e.getValue())))
                            .append('\n'));
            progress.message(note.toString());
        }

        if (childQueryFailures.get() > 0) {
            progress.message("WARNING: " + childQueryFailures.get()
                                     + " child query(ies) FAILED during \"" + rootNode.name()
                                     + "\" extraction — the result is PARTIAL for those parents "
                                     + "(not silently complete). Re-run if completeness matters.\n");
        }

        // Stage 3 – Label resolution.
        //
        // Resolve names for QID-only references created by Stage 1 and Stage 2
        // through one shared wbgetentities pass. This is a no-op when every registry
        // object already has a real label.
        if (!deferLabels) resolveLabels(progress);

        return roots;
    }

    public List<String> previewQueries(RuleNode rootNode, int childDepth) {
        List<String> queries = new ArrayList<>();

        List<RuleIncludedField> inlinedFields =
                RuleNodeQueryBuilder.simpleInlinedFields(rootNode);
        List<RuleEdge> complex = complexEdges(rootNode);

        // Mirror load(): every direct entity-list field is captured over the bounded
        // member set; a large fixed multi-QID membership can additionally capture
        // an equivalent target field from the backbone itself.
        boolean largeMembership = !needsRankedParents(rootNode)
                && rootNode.additionalSourceQids().size() > membershipTargetBatchSize;
        List<RuleIncludedField> membershipTargets = needsRankedParents(rootNode) || rankedCandidatePopulation(rootNode)
                || rootNode.orderedExplicitPopulation() ? List.of() : membershipFields(rootNode, !inlinedFields.isEmpty());
        boolean useBackbone = !inlinedFields.isEmpty() || !membershipTargets.isEmpty()
                || needsRankedParents(rootNode) || rankedCandidatePopulation(rootNode)
                || rootNode.orderedExplicitPopulation();

        if (rootNode.orderedExplicitPopulation()) {
            var candidates = List.copyOf(rootNode.includedQids());
            if (!candidates.isEmpty()) {
                queries.add("# Load " + candidates.size() + " selected members in rank order, in QID batches. First batch:\n"
                        + explicitMemberQuery(rootNode, candidates.subList(0, Math.min(memberFieldBatchSize, candidates.size()))));
            }
        } else if (rankedCandidatePopulation(rootNode)) {
            var candidates = List.copyOf(rootNode.includedQids());
            int previewCount = Math.min(candidates.size(), memberFieldBatchSize);
            queries.add("# Rank " + candidates.size() + " candidates in QID batches, "
                    + "then apply the limit to the merged ranking. First batch:\n"
                    + RuleNodeQueryBuilder.rankedPopulationCandidates(rootNode, candidates.subList(0, previewCount)));
        } else if (useBackbone && largeMembership) {
            // Stage 1 – show the actual physical membership queries that load()
            // executes. Previewing the original node would misleadingly display one
            // large VALUES query even though runBackbone() partitions the roots.
            List<String> targets = new ArrayList<>(rootNode.additionalSourceQids());
            int totalBatches = (targets.size() + membershipTargetBatchSize - 1)
                    / membershipTargetBatchSize;
            int batchNumber = 0;
            for (int from = 0; from < targets.size(); from += membershipTargetBatchSize) {
                List<String> batch = new ArrayList<>(targets.subList(
                        from,
                        Math.min(from + membershipTargetBatchSize, targets.size())));
                RuleNode backbone = rootNode.backboneCopy(rootNode.limit());
                backbone.additionalSourceQids().clear();
                batch.forEach(backbone::addAdditionalSourceQid);

                boolean capture = !membershipTargets.isEmpty();
                String sparql = capture
                        ? RuleNodeQueryBuilder.membershipBackboneQuery(backbone)
                        : RuleNodeQueryBuilder.membershipBackboneQueryNoLabel(backbone);
                String captured = capture
                        ? " capturing target field(s) "
                          + membershipTargets.stream()
                                             .map(RuleIncludedField::fieldName)
                                             .reduce((a, b) -> a + ", " + b)
                                             .orElse("")
                        : "";
                queries.add("# Membership backbone batch " + (++batchNumber)
                                    + "/" + totalBatches + " (" + batch.size() + " root"
                                    + (batch.size() == 1 ? "" : "s") + ")"
                                    + captured + ":\n" + sparql);
            }

        } else if (useBackbone) {
            RuleNode backbone = rootNode.backboneCopy(rootNode.limit());
            queries.add("# Root membership (backbone):\n" + (membershipTargets.isEmpty()
                    ? RuleNodeQueryBuilder.valuesQuery(backbone)
                    : RuleNodeQueryBuilder.membershipBackboneQuery(backbone)));
        }

        if (useBackbone) {
            // Stage 2 – every OUTGOING field comes from the same wbgetentities claims
            // documents, regardless of whether its value is a QID or a literal.
            // INCOMING entity fields still require a member-bounded SPARQL query.
            for (RuleIncludedField f : rootNode.includedFields()) {
                if (membershipTargets.contains(f)) continue;
                if (f.direction() == RuleDirection.ROOT_TO_ITEM) {
                    requireApiProperty(rootNode, f);
                    queries.add("# Field \"" + f.fieldName() + "\" via wbgetentities "
                                        + "claims (props=labels|claims, ids batched by 50): each "
                                        + "member's " + RuleNode.cleanPid(f.propertyPid())
                                        + " values — not SPARQL.");
                } else if (inlinedFields.contains(f)) {
                    queries.add("# Member field \"" + f.fieldName() + "\" (batched by "
                                        + memberFieldBatchSize + " members):\n"
                                        + RuleNodeQueryBuilder
                            .memberFieldBatchQuery(f, List.of("Q_MEMBER_BATCH"))
                            .replace("wd:Q_MEMBER_BATCH", "<member batch>"));
                }
            }

            queries.add("# Labels for QID-only refs via wbgetentities "
                                + "(props=labels, ids batched by 50).");
            queries.add("# (no whole-class field query: every entity-list field is "
                                + "captured over the bounded member set above.)");

            RuleNode residual = rootNode.sampleCopy(rootNode.limit());
            for (RuleIncludedField f : rootNode.includedFields()) {
                if (!membershipTargets.contains(f)
                        && f.direction() == RuleDirection.ITEM_TO_ROOT
                        && !inlinedFields.contains(f)) {
                    residual.addIncludedField(f);
                }
            }
            if (!residual.includedFields().isEmpty()) {
                queries.add("# Residual scalar/media fields (batched by "
                                    + memberFieldBatchSize + " members):\n"
                                    + RuleNodeQueryBuilder
                        .memberBoundedValuesQuery(residual, List.of("Q0"))
                        .replace("wd:Q0", "<member batch>"));
            }
        } else {
            queries.add(RuleNodeQueryBuilder.valuesQuery(rootNode));
        }

        if (childDepth > 0) {
            appendChildPreviewQueries(
                    queries, rootNode, complex, childDepth,
                    "?each_" + rootNode.itemVar());
        }

        return queries;
    }

    private void appendChildPreviewQueries(
            List<String> queries,
            RuleNode parentNode,
            List<RuleEdge> edges,
            int remainingDepth,
            String parentVar) {

        if (remainingDepth <= 0) return;
        for (RuleEdge edge : edges) {
            RuleNode child = edge.childNode();
            // The same phases the run executes: a membership that includes subclasses
            // lists them once, and each parent's query tests against that list.
            java.util.List<String> types = java.util.List.of();
            if (child.hasMembershipFilter() && child.membershipFilterIncludesDescendants()) {
                String classQid = RuleNode.cleanQid(child.membershipQid());
                queries.add("# Once, before edge \"" + edge.fieldName() + "\": the subclasses "
                        + "of " + classQid + " it admits:\n"
                        + RuleNodeQueryBuilder.descendantTypesQuery(classQid));
                types = java.util.List.of(classQid);
            }
            var outgoing = edgeOutgoingFields(edge);
            RuleNode queryNode = edgeQueryNode(child, outgoing);
            Set<String> parentQids = edge.restrictedToStartingSubjects()
                    ? edge.startingSubjectQids() : Set.of("Q_PARENT");
            if (edge.readsUniqueStatement()) {
                queries.add("# Read " + child.propertyPid()
                        + " through wbgetentities. Load a related object only when the best-ranked statements name one target.");
                queries.add(RuleNodeQueryBuilder.childQueryForCandidates(queryNode, List.of("Q0"), types,
                        child.allowedTypeQids()).replace("wd:Q0", "/* best-ranked targets, "
                        + UNIQUE_TARGET_BATCH + " per query */"));
                appendChildPreviewQueries(queries, child, complexEdges(child),
                        remainingDepth - 1, "?each_" + child.itemVar());
                continue;
            }
            if (child.includeRelatedSubclasses()) {
                parentQids.stream().flatMap(parent -> edge.allowedTypesForSubject(parent).stream()).distinct()
                        .forEach(type -> queries.add((child.ranksTypeFirst()
                                ? "# If this tier is needed, list the subclasses of "
                                : "# Once, list the subclasses of ") + type
                                + " for edge \"" + edge.fieldName() + "\":\n"
                                + RuleNodeQueryBuilder.descendantTypesQuery(type)));
            }
            if (!child.parentRankLimits().isEmpty()) {
                var batch = RuleNodeQueryBuilder.rankedRelatedCandidatesBatch(
                        child.backboneCopy(child.limit()), List.of("Q0"), types, child.allowedTypeQids());
                queries.add("# Discover related IDs and sitelinks for edge \"" + edge.fieldName()
                        + "\" in batches. Apply the limits by parent rank, then load the selected details.\n"
                        + batch.replace("wd:Q0", "/* parent QIDs */"));
                if (child.catalogueReferenceFallback() != null) {
                    var catalogue = RuleNodeQueryBuilder.rankedCatalogueCandidatesBatch(
                            child.backboneCopy(child.limit()), List.of("Q0"), types, child.allowedTypeQids());
                    queries.add("# Discover related items with catalogue records and no English article in separate batches. "
                            + "Merge both sets of candidates before ranking.\n"
                            + catalogue.replace("wd:Q0", "/* parent QIDs */"));
                }
                appendChildPreviewQueries(queries, child, complexEdges(child),
                        remainingDepth - 1, "?each_" + child.itemVar());
                continue;
            }
            for (String parentQid : parentQids) {
                var allowed = edge.allowedTypesForSubject(parentQid);
                boolean ranked = child.ranksTypeFirst() && !allowed.isEmpty();
                var first = ranked ? List.of(allowed.iterator().next()) : allowed;
                String childPreview;
                if (!child.relatedRanking().isEmpty() && !ranked) {
                    childPreview = RuleNodeQueryBuilder.orderedChildQuery(queryNode, parentQid, child.limit(),
                            types, orderedTypes(first), List.of(), false);
                } else {
                    var read = ranked ? tierReads(child).getFirst() : RankedRead.UNRANKED;
                    childPreview = RuleNodeQueryBuilder.childQueryForParent(queryNode, parentQid,
                            child.limit(), types, first, read, List.of(), List.of(), false);
                }
                childPreview = childPreview.replace("wd:Q_PARENT", "wd:<parent>");
                if (ranked && child.includeRelatedSubclasses()) {
                    childPreview = childPreview.replaceAll("VALUES \\?allowedType \\{[^}]*}",
                            "VALUES ?allowedType { <the first type and its subclasses from the lookup above> }");
                }
                if (!types.isEmpty()) {
                    childPreview = childPreview.replace(
                            "FILTER(?membershipFilterValue IN (wd:"
                                    + RuleNode.cleanQid(child.membershipQid()) + "))",
                            "FILTER(?membershipFilterValue IN (<subclass QIDs returned above>))");
                }
                String subject = edge.restrictedToStartingSubjects() ? "For " + parentQid
                        : "For each " + parentNode.name() + " result";
                String expanded = types.isEmpty() && !child.includeRelatedSubclasses() ? ""
                        : "; the type list includes the subclasses listed above";
                queries.add("# " + subject + ", load complex edge \"" + edge.fieldName()
                        + "\" (limit " + child.limit() + expanded + "):\n" + childPreview);
                if (ranked) {
                    queries.add("# Move through the configured types in order only while slots remain. "
                            + "Each query leaves out already selected items. Finish each type before moving to the next.");
                }
            }
            if (!outgoing.isEmpty()) {
                queries.add("# Read " + fieldList(outgoing) + " from the loaded " + child.name()
                        + " instances through wbgetentities.");
            }
            appendChildPreviewQueries(
                    queries, child, complexEdges(child),
                    remainingDepth - 1, "?each_" + child.itemVar());
        }
    }

    @FunctionalInterface
    private interface RootQuery {
        List<WikidataDynamicObject> run() throws Exception;
    }

    // Runs the root query and records it in the log EITHER way: a successful
    // subquery with its row count, or a subqueryFailed carrying the SPARQL so a
    // timeout is debuggable from the UI (it used to log only on success, so a
    // timed-out root query left no query text in the log at all).
    // Physical batch sizes used by the staged extraction plan (see
    // docs/extraction-batched-membership.md). Configurable; defaults chosen to keep
    // each query well under the WDQS soft timeout.
    //   membershipTargetBatchSize — membership roots per backbone query. A big
    //     relational membership (e.g. P1411 → 58 Oscar categories) finds too many
    //     members to label in one query and soft-times-out; splitting the roots
    //     keeps each query small.
    //   memberFieldBatchSize — members per Stage-2 direct-field query.
    //   labelBatchSize — QIDs per Stage-3 label-resolution batch.
    private int membershipTargetBatchSize = 10;
    private int memberFieldBatchSize = 100;
    private int labelBatchSize = 500;

    public RuleTreeExtractor membershipTargetBatchSize(int n) {
        if (n > 0) this.membershipTargetBatchSize = n;
        return this;
    }

    public RuleTreeExtractor memberFieldBatchSize(int n) {
        if (n > 0) this.memberFieldBatchSize = n;
        return this;
    }

    public RuleTreeExtractor labelBatchSize(int n) {
        if (n > 0) this.labelBatchSize = n;
        return this;
    }

    /**
     * Stage-1 result: the complete member registry plus any captured membership
     * registry and, when a {@linkplain RuleNodeQueryBuilder#membershipTargetFields
     * target} field was captured, the membership-edge map (member qid →
     * insertion-ordered set of target qids). The edge map is empty when nothing was
     * captured.
     */
    private record MembershipBackbone(
            List<WikidataDynamicObject> members,
            Map<String, LinkedHashSet<String>> edges) {}

    private List<RuleIncludedField> membershipFields(RuleNode rootNode, boolean hasInlinedFields) {
        var subjects = RuleNodeQueryBuilder.populationSubjectFields(rootNode);
        if (!subjects.isEmpty()) return subjects;
        return hasInlinedFields && rootNode.additionalSourceQids().size() > membershipTargetBatchSize
                ? RuleNodeQueryBuilder.membershipTargetFields(rootNode)
                : List.of();
    }

    /**
     * Stage 1 – Membership backbone. For a large multi-target relational
     * roots into batches and union the members by qid — each query stays well under
     * the WDQS timeout, and the union can't drop a member. When {@code targetFields}
     * is non-empty the batched query ALSO exposes the membership root (one query, no
     * second request), and every (member, root) edge is collected into the edge map
     * for the caller to materialize the target field from. A small membership runs
     * as a single query and also exposes the starting subject when a field retains it.
     */
    private MembershipBackbone runBackbone(
            RuleNode rootNode,
            List<RuleIncludedField> targetFields,
            GenerationLog progress) throws Exception {

        // Taken before discovery starts, so a rejected candidate can be told apart
        // from an object another class run already put in the shared pool.
        Set<String> pooledBefore = registry.qids();

        if (rootNode.orderedExplicitPopulation()) {
            return new MembershipBackbone(runOrderedMembers(rootNode, progress), new LinkedHashMap<>());
        }
        if (rankedCandidatePopulation(rootNode)) {
            return new MembershipBackbone(runRankedCandidates(rootNode, progress), new LinkedHashMap<>());
        }
        if (needsRankedParents(rootNode) && !explicitMembers(rootNode)) {
            return new MembershipBackbone(runBandedBackbone(rootNode, pooledBefore, progress), new LinkedHashMap<>());
        }
        List<String> targets = new ArrayList<>(rootNode.additionalSourceQids());
        if (targets.size() <= membershipTargetBatchSize) {
            if (!targetFields.isEmpty()) {
                RuleNode backbone = rootNode.backboneCopy(rootNode.limit());
                Map<String, LinkedHashSet<String>> edges = new LinkedHashMap<>();
                String sparql = RuleNodeQueryBuilder.membershipBackboneQuery(backbone);
                var members = runRootQuery("Root membership (backbone)", sparql, progress,
                        () -> runMembershipBatch(backbone, sparql, true, edges));
                return new MembershipBackbone(members, edges);
            }
            // A ranked class is scanned in bands: one request over the whole class is
            // what exceeds the endpoint's ceiling, and the ranking measure is the only
            // per-entity quantity available before the members are known.
            List<WikidataDynamicObject> members = rootNode.hasRank()
                    && !(needsRankedParents(rootNode) && explicitMembers(rootNode))
                    ? runBandedBackbone(rootNode, pooledBefore, progress)
                    : runSingleBackbone(rootNode, progress);
            return new MembershipBackbone(members, new LinkedHashMap<>());
        }

        boolean capture = !targetFields.isEmpty();
        LinkedHashMap<String, WikidataDynamicObject> byQid = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> edges = new LinkedHashMap<>();
        int total = (targets.size() + membershipTargetBatchSize - 1)
                / membershipTargetBatchSize;
        int n = 0;
        for (int from = 0; from < targets.size(); from += membershipTargetBatchSize) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException(
                        "Interrupted while loading membership backbone");
            }
            List<String> batch = new ArrayList<>(targets.subList(
                    from, Math.min(from + membershipTargetBatchSize, targets.size())));
            RuleNode backbone = rootNode.backboneCopy(rootNode.limit());
            backbone.additionalSourceQids().clear();
            batch.forEach(backbone::addAdditionalSourceQid);
            String sparql = capture
                    ? RuleNodeQueryBuilder.membershipBackboneQuery(backbone)
                    : RuleNodeQueryBuilder.membershipBackboneQueryNoLabel(backbone);
            List<WikidataDynamicObject> part = runRootQuery(
                    "Root membership (backbone " + (++n) + "/" + total + ")",
                    sparql, progress,
                    () -> runMembershipBatch(backbone, sparql, capture, edges));
            for (WikidataDynamicObject o : part) {
                byQid.putIfAbsent(o.qid(), o);
            }
        }

        // Every physical batch has its own defensive LIMIT, but the configured
        // node limit is a logical limit on the DISTINCT union, not a multiplier
        // applied once per target batch. Process all batches first so nominees that
        // are retained can still collect membership edges from later categories,
        // then truncate the insertion-ordered union and discard edges for members
        // outside that final set.
        keepTopMembers(byQid, rootNode.limit(), pooledBefore);
        edges.keySet().retainAll(byQid.keySet());

        // Per-root member counts as a distinct, copy-pasteable log entry: the member
        // count each membership root contributed, sorted by root QID so two runs'
        // blocks diff cleanly (e.g. which category an 11181-vs-11176 shift came from).
        // A structured subquery (not a message) so it's its own card with the total
        // as the summary and the full per-root list in the request. Only when the
        // root was captured (edges present).
        if (capture && !edges.isEmpty()) {
            java.util.TreeMap<String, Integer> membersPerRoot = new java.util.TreeMap<>();
            for (LinkedHashSet<String> roots : edges.values()) {
                for (String r : roots) membersPerRoot.merge(r, 1, Integer::sum);
            }
            StringBuilder sb = new StringBuilder("root\tmembers\n");
            for (Map.Entry<String, Integer> e : membersPerRoot.entrySet()) {
                sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
            }
            progress.subquery(
                    rootNode.name() + " membership — per-root member counts",
                    sb.toString(),
                    byQid.size() + " members across " + membersPerRoot.size() + " roots");
        }

        return new MembershipBackbone(new ArrayList<>(byQid.values()), edges);
    }

    /**
     * Parses one membership backbone batch: each {@code ?value} becomes a registry
     * member and, when capturing, each {@code (?value, ?root)}
     * row adds an edge to {@code edges} (member qid → insertion-ordered set of
     * target qids). Returns this batch's members so the log shows a row count.
     */
    private List<WikidataDynamicObject> runMembershipBatch(
            RuleNode node, String sparql, boolean capture,
            Map<String, LinkedHashSet<String>> edges) throws Exception {

        Map<String, WikidataDynamicObject> rowsByQid = new LinkedHashMap<>();
        for (WikidataBinding b : client.query(sparql)) {
            String qid = b.qid("value");
            String label = b.label("value");
            if (qid == null || !WikidataIds.isQid(qid)) continue;

            WikidataDynamicObject obj = rowsByQid.computeIfAbsent(
                    qid, k -> registry.getOrCreate(qid, label));
            obj.type(node.name());
            addValueFilterFields(obj, node, b);

            if (capture) {
                String targetQid = b.qid("root");
                if (targetQid != null && WikidataIds.isQid(targetQid)) {
                    edges.computeIfAbsent(qid, k -> new LinkedHashSet<>())
                         .add(targetQid);
                }
            }
        }
        return new ArrayList<>(rowsByQid.values());
    }

    /**
     * Stage 1 – Materialize membership-target fields directly from the
     * edge map: each target qid resolves to its canonical registry object and is
     * merged onto the member (merge dedups + preserves the insertion order the
     * LinkedHashSet already fixed). Labels are placeholders (the qid) until the
     * shared Stage-3 label pass resolves them.
     */
    // Package-visible for RuleTreeExtractorMembershipTargetTest.
    void materializeMembershipTargets(
            List<WikidataDynamicObject> members,
            List<RuleIncludedField> targetFields,
            Map<String, LinkedHashSet<String>> edges) {

        for (WikidataDynamicObject member : members) {
            LinkedHashSet<String> targetQids = edges.get(member.qid());
            if (targetQids == null || targetQids.isEmpty()) continue;
            for (String targetQid : targetQids) {
                WikidataDynamicObject ref = registry.getOrCreate(targetQid, targetQid);
                for (RuleIncludedField tf : targetFields) {
                    member.merge(tf.fieldName(), ref);
                }
            }
        }
    }

    /** An unranked class has no measure to band on, so it stays one request. */
    private List<WikidataDynamicObject> runSingleBackbone(
            RuleNode rootNode, GenerationLog progress) throws Exception {
        RuleNode backbone = rootNode.backboneCopy(rootNode.limit());
        String sparql = RuleNodeQueryBuilder.valuesQuery(backbone);
        return runRootQuery("Root membership (backbone)", sparql, progress,
                            () -> runValueQuery(backbone, sparql));
    }

    /**
     * Membership discovered band by band, most notable first, stopping as soon as the
     * configured limit is reached.
     *
     * <p>Stopping early is the point of descending order: the limit asks for the top N by
     * the ranking measure, so once N distinct members are in hand every remaining band
     * holds only lower-ranked ones. For the movies case that turns a scan of 47,639
     * candidates into the first few bands. Each band runs through the executor, so one
     * the endpoint refuses is retried and then bisected rather than failing the run.
     */
    private List<WikidataDynamicObject> runBandedBackbone(
            RuleNode rootNode, Set<String> pooledBefore, GenerationLog progress)
            throws Exception {

        int limit = rootNode.limit();
        LinkedHashMap<String, WikidataDynamicObject> byQid = new LinkedHashMap<>();

        String measure = rootNode.rankBySitelinks()
                ? "sitelinks" : RuleNode.cleanPid(rootNode.rankPropertyPid());
        String goal = "Find the top " + limit + " " + rootNode.name() + " by " + measure
                + " — scanned in descending bands, stopping at the limit "
                + "(one request over the whole class exceeds the endpoint's ceiling)";

        try (GenerationLog.Group group = progress.group(goal)) {
            for (RankBandWorkUnit band
                    : RankBandWorkUnit.descendingBands(rootNode, client, TOP_RANK_BAND)) {
                if (byQid.size() >= limit) {
                    group.message("Reached the limit of " + limit
                                          + " members; lower-ranked bands are not scanned.\n");
                    break;
                }
                executor(group).run(List.of(band), (descriptor, rows) -> {
                    for (WikidataDynamicObject member : mapValueRows(rootNode, rows)) {
                        byQid.putIfAbsent(member.qid(), member);
                    }
                });
            }
        }

        // The limit is logical, over the DISTINCT union: each band carries it only as a
        // defensive per-request cap, so the band that crosses the limit takes the total
        // past it — for movies, five bands found 31,630 candidates for a limit of 20,000.
        keepTopMembers(byQid, limit, pooledBefore);
        return new ArrayList<>(byQid.values());
    }

    /**
     * Truncates a discovered union to the node's limit — in the pool as well as in the
     * returned list.
     *
     * <p>Discovery over-produces on both batched paths: a rank band returns everything
     * in it, and a multi-root union counts each root's members. Dropping the excess from
     * the returned list is not enough, because every candidate was created in the shared
     * registry and the SAVE writes the registry, not the returned list. The rejected
     * candidates were therefore persisted as field-less instances — 11,634 of them in a
     * 20,000-limit movies run, indistinguishable in the pool from real members whose
     * fields genuinely failed to load.
     *
     * <p>Only candidates this pass created are removed. The pool is shared across class
     * runs, so an object that was already there belongs to another run.
     */
    private void keepTopMembers(
            LinkedHashMap<String, WikidataDynamicObject> byQid,
            int limit,
            Set<String> pooledBefore) {

        if (limit <= 0 || byQid.size() <= limit) {
            return;
        }
        Iterator<Map.Entry<String, WikidataDynamicObject>> entries =
                byQid.entrySet().iterator();
        int position = 0;
        while (entries.hasNext()) {
            String qid = entries.next().getKey();
            if (position++ < limit) continue;   // insertion order IS rank order
            entries.remove();
            if (!pooledBefore.contains(qid)) {
                registry.remove(qid);
            }
        }
    }

    /**
     * Stage 2 – Member field capture. Fetch each remaining multivalued direct
     * with its own MEMBER-batched row query instead of an inline GROUP_CONCAT over
     * the whole class. A failed batch aborts generation: returning the complete
     * membership with that batch empty would turn an extraction error into false
     * "missing field" results.
     */
    private void captureMemberFields(
            List<WikidataDynamicObject> members,
            List<RuleIncludedField> fields,
            GenerationLog progress) throws Exception {

        List<String> memberQids = members.stream()
                                         .map(WikidataDynamicObject::qid)
                                         .filter(q -> q != null && WikidataIds.isQid(q))
                                         .toList();
        if (memberQids.isEmpty()) return;

        List<batch.WorkUnit<List<WikidataBinding>>> units = new ArrayList<>();
        Map<String, RuleIncludedField> fieldsByName = new LinkedHashMap<>();
        for (RuleIncludedField field : fields) {
            fieldsByName.put(field.fieldName(), field);
            for (int from = 0; from < memberQids.size(); from += memberFieldBatchSize) {
                List<String> batchQids = memberQids.subList(
                        from, Math.min(from + memberFieldBatchSize, memberQids.size()));
                units.add(new MemberBatchQueryUnit(
                        "wikidata.memberField",
                        "Member field \"" + field.fieldName() + "\"",
                        batchQids,
                        qids -> RuleNodeQueryBuilder.memberFieldBatchQuery(field, qids),
                        client,
                        Map.of("field", field.fieldName())));
            }
        }

        // The executor owns retrying, narrowing a batch the endpoint refuses, and
        // failing the run rather than leaving a field half-filled. Publication happens
        // here, once per successful batch, so a retried attempt cannot merge twice.
        String goal = "Fill " + fieldList(fields) + " for " + memberQids.size()
                + " members — " + units.size() + " batches of " + memberFieldBatchSize
                + " (incoming references, one query per batch)";
        try (GenerationLog.Group group = progress.group(goal)) {
            executor(group).run(units,
                    (descriptor, rows) -> mergeMemberField(descriptor, rows));
        }
    }

    /** An outgoing field is read from a member's claims document. A missing PID is a
     * broken model, not an empty field: fail before it can fall between the API path
     * and the incoming-only residual SPARQL path. */
    private static void requireApiProperty(RuleNode owner, RuleIncludedField field) {
        String pid = RuleNode.cleanPid(field.propertyPid());
        if (WikidataIds.isPid(pid)) return;
        String qualified = owner == null || owner.name() == null
                ? field.fieldName() : owner.name() + "." + field.fieldName();
        throw new IllegalArgumentException(
                "Outgoing field '" + qualified
                        + "' requires a Wikidata property PID; got '"
                        + field.propertyPid() + "'");
    }

    /** Publishes one member-field batch onto the registry-shared backbone members.
     *  merge() is the final duplicate guard, so replaying a committed batch is safe. */
    private void mergeMemberField(
            batch.WorkDescriptor descriptor, List<WikidataBinding> rows) {
        String fieldName = descriptor.parameters().get("field");
        for (WikidataBinding row : rows) {
            String memberQid = row.qid("value");
            String fieldValueQid = row.qid("fieldValue");
            if (memberQid == null || !WikidataIds.isQid(memberQid)) continue;
            if (fieldValueQid == null || !WikidataIds.isQid(fieldValueQid)) continue;
            WikidataDynamicObject member = registry.get(memberQid);
            if (member == null) continue;   // not a backbone member
            member.merge(fieldName, registry.getOrCreate(fieldValueQid, fieldValueQid));
        }
    }

    /** The fields a stage is filling, named — {@code [locations, director]}. A stage
     *  that reports only how MANY fields it carries leaves a reader of a failed batch
     *  with no way to tell what went unfilled. */
    private static String fieldList(List<RuleIncludedField> fields) {
        return fields.stream()
                     .map(RuleIncludedField::fieldName)
                     .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
    }

    /** The executor every batched stage runs on. */
    private batch.BatchExecutor<List<WikidataBinding>> executor(GenerationLog progress) {
        return executor(progress, 1);
    }

    private batch.BatchExecutor<List<WikidataBinding>> executor(GenerationLog progress, int parallelism) {
        return new batch.BatchExecutor<>(
                batchPolicy,
                progress.batchProgress(),
                wikidata.WikidataBatchFailureClassifier.INSTANCE,
                cancellation,
                batch.BatchCheckpointStore.NONE, parallelism);
    }

    /**
     * Runs one member-field batch and merges each {@code (?value, ?fieldValue)} onto
     * the existing backbone member (registry-shared, canonical). merge is the final
     * duplicate guard (dedup + insertion order). Returns the members it touched so
     * the log shows a row count.
     */
    /**
     * Residual (scalar/media) field capture, bounded by the members the backbone
     * already found and batched like every other Stage-2 query.
     *
     * <p>The whole-class form re-scans the class to rediscover those members — the
     * shape that soft-times-out on a large membership, and the one that used to
     * leave fields silently unfilled. Failures propagate: an unfilled scalar is
     * indistinguishable from a genuinely absent value once the run is saved.
     */
    private List<WikidataDynamicObject> captureResidualFields(
            RuleNode enrichNode,
            List<WikidataDynamicObject> members,
            GenerationLog progress) throws Exception {

        if (enrichNode.includedFields().isEmpty()) {
            return new ArrayList<>();
        }

        List<String> memberQids = members.stream()
                                         .map(WikidataDynamicObject::qid)
                                         .filter(q -> q != null && WikidataIds.isQid(q))
                                         .toList();
        if (memberQids.isEmpty()) {
            return new ArrayList<>();
        }

        String names = fieldList(enrichNode.includedFields());
        Map<String, WikidataDynamicObject> byQid = new LinkedHashMap<>();

        List<batch.WorkUnit<List<WikidataBinding>>> units = new ArrayList<>();
        for (int i = 0; i < memberQids.size(); i += memberFieldBatchSize) {
            units.add(new MemberBatchQueryUnit(
                    "wikidata.residualFields",
                    // Named, not counted: "(+2)" said how many fields a batch carried
                    // but never which, so a failure gave no clue what went unfilled.
                    "Residual fields " + names,
                    memberQids.subList(
                            i, Math.min(i + memberFieldBatchSize, memberQids.size())),
                    qids -> RuleNodeQueryBuilder.memberBoundedValuesQuery(enrichNode, qids),
                    client,
                    Map.of()));
        }

        String goal = "Fill " + names + " for " + memberQids.size() + " members — "
                + units.size() + " batches of " + memberFieldBatchSize
                + " (scalar/media values, bounded by the members already found)";
        try (GenerationLog.Group group = progress.group(goal)) {
            executor(group).run(units, (descriptor, rows) -> {
                for (WikidataDynamicObject o : mapValueRows(enrichNode, rows)) {
                    byQid.putIfAbsent(o.qid(), o);
                }
            });
        }

        return new ArrayList<>(byQid.values());
    }

    /**
     * Stage 2 – Fetch OUTGOING direct fields (the member's own claims, e.g. type =
     * P31 and publicationDate = P577) from the reliable wbgetentities API instead of
     * the SPARQL query engine (P31 full-scans and times out there). One claims pass over the
     * members. A failed API batch aborts generation so the UI cannot present a
     * partially fetched claim set as genuinely missing data. Also fills any blank
     * member label the API returns.
     */
    private void captureOutgoingFieldsViaApi(
            List<WikidataDynamicObject> members,
            List<RuleIncludedField> outgoingFields,
            GenerationLog progress) throws Exception {
        captureOutgoingFieldsViaApi(members, outgoingFields, progress, factDemands);
    }

    private void captureOutgoingFieldsViaApi(List<WikidataDynamicObject> members,
            List<RuleIncludedField> outgoingFields, GenerationLog progress,
            List<FactDemand> factDemands) throws Exception {
        List<String> memberQids = members.stream()
                                         .map(WikidataDynamicObject::qid)
                                         .filter(q -> q != null && WikidataIds.isQid(q))
                                         .toList();
        if (memberQids.isEmpty()) return;

        for (RuleIncludedField field : outgoingFields) {
            requireApiProperty(null, field);
        }

        LinkedHashSet<String> directPids = new LinkedHashSet<>();
        outgoingFields.stream()
                .map(f -> RuleNode.cleanPid(f.propertyPid()))
                .filter(WikidataIds::isPid)
                .forEach(directPids::add);
        LinkedHashSet<String> pids = new LinkedHashSet<>(directPids);
        factDemands.stream().flatMap(d -> d.propertyPids().stream()).forEach(pids::add);

        // A class with nothing to fetch but a LABEL or ALIASES demand is asked anyway,
        // and this deliberately costs a request the old condition avoided. Labels
        // resolved HERE are in place before anything derives from them; left to final
        // hydration they settle two phases later, after composition has already named
        // an owned part from a QID — which is how ten Oscars Name parts kept the title
        // "Q312674" after their Person owners had labels (#115). Correctness does not need it, since
        // hydration still covers every class whose binding declares labels; the run
        // reads better for it, and fewer derived names are built from a placeholder.
        Set<String> labelLanguages = FactDemand.labelLanguages(factDemands);
        boolean retainsMetadata = !labelLanguages.isEmpty() || factDemands.stream()
                .anyMatch(demand -> !demand.metadata().isEmpty());
        if (pids.isEmpty() && !retainsMetadata) return;

        if (!directPids.isEmpty()) {
            api().facts().recordDemand(
                    "root fields " + fieldList(outgoingFields), memberQids, directPids);
        }
        FactDemandBinder.Binding binding = FactDemandBinder.bind(
                factDemands, memberQids, api().facts(), "root acquisition");

        String names = fieldList(outgoingFields);
        String propagated = factDemands.isEmpty() ? "" : factDemands.stream()
                .filter(d -> !d.propertyPids().isEmpty() || !d.metadata().isEmpty() || !d.labelLanguages().isEmpty())
                .map(d -> d.consumer() + " needs "
                        + (d.propertyPids().isEmpty() ? "" : d.propertyPids())
                        + (d.metadata().isEmpty() ? "" : d.metadata())
                        + (d.labelLanguages().isEmpty() ? "" : " labels " + d.labelLanguages()))
                .distinct().collect(java.util.stream.Collectors.joining("; "));
        int batches = (memberQids.size() + 49) / 50;
        try (GenerationLog.Group g = progress.group(
                (names.isBlank() ? "Retain downstream facts" : "Fill " + names)
                        + " for " + memberQids.size() + " members — "
                        + batches + " batches of 50 (the members' own claims, fetched "
                        + "via wbgetentities: these properties full-scan in SPARQL)"
                        + (propagated.isBlank() ? "" : "; propagated: " + propagated))) {
            Map<String, WikidataApiClient.ApiEntity> details =
                    api().getEntities(memberQids, new ArrayList<>(pids),
                            factDemands.stream().flatMap(d -> d.metadata().stream())
                                    .collect(java.util.stream.Collectors.toSet()),
                            labelLanguages,
                            g.batchSink());
            boolean retainAliases = factDemands.stream().anyMatch(demand ->
                    demand.metadata().contains(FactDemand.EntityMetadata.ALIASES));
            boolean retainLabel = factDemands.stream().anyMatch(demand ->
                    demand.metadata().contains(FactDemand.EntityMetadata.LABEL));
            boolean retainSitelinks = factDemands.stream().anyMatch(demand ->
                    demand.metadata().contains(FactDemand.EntityMetadata.SITELINKS));
            int filled = applyEntityClaims(
                    members, outgoingFields, details, retainLabel, retainAliases,
                    retainSitelinks);
            if (!outgoingFields.isEmpty()) {
                g.message("Fetched field(s) [" + names + "] for " + filled + "/"
                                  + memberQids.size() + " members via wbgetentities.\n");
            }
            if (!propagated.isBlank()) {
                g.message("Retained prospective downstream claim(s): "
                                  + propagated + "; bound " + binding.claimPairs()
                                  + " QID/property and " + binding.metadataPairs()
                                  + " QID/metadata pair(s).\n");
            }
        }
    }

    /**
     * Merges each member's outgoing-field claim values (canonical registry refs,
     * typed dates, strings or media) and fills a blank member label from the API.
     * Returns how many members got at least one value. Package-visible for
     * RuleTreeExtractorLabelTest.
     */
    int applyEntityClaims(
            List<WikidataDynamicObject> members,
            List<RuleIncludedField> outgoingFields,
            Map<String, WikidataApiClient.ApiEntity> details) {
        return applyEntityClaims(members, outgoingFields, details, true, true, true);
    }

    private int applyEntityClaims(
            List<WikidataDynamicObject> members,
            List<RuleIncludedField> outgoingFields,
            Map<String, WikidataApiClient.ApiEntity> details,
            boolean retainLabel,
            boolean retainAliases,
            boolean retainSitelinks) {

        int filled = 0;
        for (WikidataDynamicObject member : members) {
            WikidataApiClient.ApiEntity e = details.get(member.qid());
            if (e == null) continue;
            if (retainAliases) member.aliases(e.aliases());
            if (retainSitelinks) member.enwikiTitle(e.enwikiTitle());
            if (retainLabel && isPlaceholderLabel(member) && !e.label().isBlank()) {
                member.name(e.label());
            }
            boolean any = false;
            for (RuleIncludedField f : outgoingFields) {
                String pid = RuleNode.cleanPid(f.propertyPid());
                for (String raw : e.valuesWhere(pid, f.qualifierCondition())) {
                    Object value = toFieldValue(f, raw, null);
                    member.merge(f.fieldName(), value instanceof String text
                            ? wikidata.MonolingualTextCodec.text(text) : value);
                    any = true;
                }
                // The source SAID this field is unknown / none rather than staying
                // silent. Recorded so curation stops offering a gap nothing can fill.
                // That answer is about every statement of the property, so it says
                // nothing about a field that reads only some of them.
                String valueless = f.qualifierCondition() == null
                        ? e.valuelessClaim(pid) : null;
                if (valueless != null) {
                    member.fieldStatus(f.fieldName(), "novalue".equals(valueless)
                            ? FieldStatus.ASSERTED_NONE : FieldStatus.ASSERTED_UNKNOWN);
                }
            }
            if (any) filled++;
        }
        return filled;
    }

    /**
     * Stage 3 – Label resolution. Resolve every registry object still carrying a
     * placeholder name (the qid), including references created by Stage 1
     * membership-target capture and Stage 2 member-field capture. One shared
     * best-effort wbgetentities pass (labels only) over the distinct placeholder
     * qids, resolved best-effort: a throttled batch leaves only its own placeholders
     * named by QID instead of discarding the labels every other batch returned.
     * That isolation lives in the API client, so the batches still fan out.
     * No-op when nothing is unlabeled (e.g. a small membership whose SERVICE labels
     * already named everything).
     */
    void resolveLabels(GenerationLog progress) {
        List<WikidataDynamicObject> placeholders = new ArrayList<>();
        for (WikidataDynamicObject o : registry.values()) {
            if (isPlaceholderLabel(o)) placeholders.add(o);
        }
        if (placeholders.isEmpty()) return;

        // isPlaceholderLabel already required a valid QID, so this is every
        // placeholder — no index-parallel pairing to keep aligned.
        List<String> qids = placeholders.stream()
                                        .map(WikidataDynamicObject::qid)
                                        .toList();
        int totalBatches = (qids.size() + BATCH_SIZE - 1) / BATCH_SIZE;
        try (GenerationLog.Group g = progress.group("wbgetentities LABELS — "
                                                            + qids.size() + " refs, " + totalBatches
                                                            + " batches (names for QID-only references)")) {
            // The shared resolver owns label semantics for both generation and the
            // TransformApp repair flow. Generation selects its bounded-parallel mode;
            // interactive repair selects sequential mode to avoid a user-triggered burst.
            wikidata.api.WikidataEntityLabelResolver.Result resolved =
                    new wikidata.api.WikidataEntityLabelResolver(api()).resolve(
                            qids,
                            wikidata.api.WikidataEntityLabelResolver.Execution.BOUNDED_PARALLEL,
                            g.batchSink());
            Map<String, WikidataApiClient.ApiEntity> details = new LinkedHashMap<>();
            resolved.labels().forEach((qid, label) -> details.put(
                    qid, new WikidataApiClient.ApiEntity(qid, label, Map.of())));
            resolved.missing().forEach(qid -> details.put(
                    qid, new WikidataApiClient.ApiEntity(qid, "", Map.of(), true)));
            int filled = applyLabels(placeholders, details);
            g.message("Resolved " + filled + "/" + placeholders.size()
                              + " entity label(s) via wbgetentities"
                              + (resolved.failedBatches() == 0 ? ".\n"
                                      : "; " + resolved.failedBatches()
                                              + " batch(es) failed and keep their QIDs.\n"));
        } catch (Exception e) {
            // Only interruption and a fatal setup error reach here now; a throttled
            // batch is absorbed above and costs only its own labels.
            if (Thread.currentThread().isInterrupted()) return;
            progress.message("WARNING: label resolution via wbgetentities failed ("
                                     + e.getMessage() + ") — " + placeholders.size()
                                     + " entity ref(s) keep their QID as the name this run.\n");
        }
    }

    /**
     * Sets each placeholder object's name from the resolved label. Returns how many
     * were filled. Package-visible for RuleTreeExtractorLabelTest.
     */
    int applyLabels(
            List<WikidataDynamicObject> objects,
            Map<String, WikidataApiClient.ApiEntity> details) {
        int filled = 0;
        for (WikidataDynamicObject o : objects) {
            if (!isPlaceholderLabel(o)) continue;
            WikidataApiClient.ApiEntity e = details.get(o.qid());
            if (e != null && e.missing()) {
                o.wikidataEntityMissing(true);
            } else if (e != null && !e.label().isBlank()) {
                o.name(e.label());
                filled++;
            }
        }
        return filled;
    }

    /** A ref whose name was never resolved — blank or still equal to its qid. */
    private static boolean isPlaceholderLabel(WikidataDynamicObject o) {
        if (o == null) return false;
        String qid = o.qid();
        if (qid == null || !WikidataIds.isQid(qid)) return false;
        String name = o.getDisplayName();
        return name == null || name.isBlank() || name.equals(qid);
    }

    private List<WikidataDynamicObject> runRootQuery(
            String title, String sparql, GenerationLog progress, RootQuery body)
            throws Exception {
        // Open the node BEFORE issuing, so the (often slow) root query shows in the
        // log while it runs instead of only once it returns.
        GenerationLog.Running running = progress.subqueryStarted(title, sparql);
        long start = System.currentTimeMillis();
        try {
            List<WikidataDynamicObject> roots = body.run();
            running.done(roots.size() + " objects");
            return roots;
        } catch (Exception e) {
            long ms = System.currentTimeMillis() - start;
            String msg = e.getMessage();
            running.failed(
                    (msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg)
                            + " (after " + ms + " ms)");
            throw e;
        }
    }

    private List<WikidataDynamicObject> runFieldOptimizedQuery(
            RuleNode node,
            List<RuleIncludedField> inlinedFields,
            String sparql) throws Exception {

        Map<String, WikidataDynamicObject> rowsByQid = new LinkedHashMap<>();

        for (WikidataBinding b : client.query(sparql)) {
            String qid   = b.qid("value");
            String label = b.label("value");
            if (qid == null || !WikidataIds.isQid(qid)) continue;

            WikidataDynamicObject obj = rowsByQid.computeIfAbsent(
                    qid, k -> registry.getOrCreate(qid, label));
            obj.type(node.name()); // stamp the class so it renders as its type

            addValueFilterFields(obj, node, b);
            addIncludedFields(obj, node, b, inlinedFields);

            for (RuleIncludedField field : inlinedFields) {
                String concat = b.value(RuleNodeQueryBuilder.inlinedFieldAlias(field));
                if (concat == null || concat.isBlank()) continue;

                for (String token : concat.split(PIPE_REGEX)) {
                    token = token.trim();
                    if (token.isBlank()) continue;
                    obj.merge(field.fieldName(), parseInlinedEntityPair(token));
                }
            }
        }

        return new ArrayList<>(rowsByQid.values());
    }

    private Object parseInlinedEntityPair(String token) {
        String[] parts = token.split(PAIR_SEPARATOR, 2);
        String uriOrQid = parts.length > 0 ? parts[0].trim() : "";
        String label = parts.length > 1 ? parts[1].trim() : "";

        String childQid = entityQid(uriOrQid);
        if (childQid == null && WikidataIds.isQid(uriOrQid)) {
            childQid = uriOrQid;
        }

        if (childQid != null) {
            return registry.getOrCreate(
                    childQid,
                    StringUtils.firstNonBlank(label, childQid));
        }

        return StringUtils.firstNonBlank(label, uriOrQid);
    }

    private void loadComplexEdgesParallel(
            List<WikidataDynamicObject> parentObjects,
            RuleNode parentNode,
            List<RuleEdge> edges,
            int remainingDepth,
            GenerationLog progress) throws Exception {

        if (edges.isEmpty() || parentObjects.isEmpty()) return;

        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(POOL_SIZE, edges.size()));
        try {
            List<Future<EdgeResult>> futures = new ArrayList<>();
            for (RuleEdge edge : edges)
                futures.add(pool.submit(
                        () -> loadEdgeBatched(edge, parentNode, parentObjects, progress)));

            for (Future<EdgeResult> future : futures) {
                EdgeResult result = future.get();
                applyEdgeResult(result, parentObjects);

                if (remainingDepth > 1 && !result.allChildren.isEmpty()) {
                    List<RuleEdge> grandchildComplex =
                            complexEdges(result.edge.childNode());
                    if (!grandchildComplex.isEmpty())
                        loadComplexEdgesParallel(
                                result.allChildren,
                                result.edge.childNode(),
                                grandchildComplex,
                                remainingDepth - 1,
                                progress);
                }
            }
        } finally {
            pool.shutdown();
        }
    }

    /** The types of each class whose membership includes subclasses, listed once per
     *  extraction (#399). */
    private final Map<String, java.util.concurrent.CompletableFuture<java.util.List<String>>>
            descendantTypes =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The types an edge admits when its class includes subclasses: the class and every
     * class below it, listed once as a step of its own and reused for every parent. If
     * they cannot be listed, the edge fails closed before any per-parent request starts.
     * Empty is reserved for an edge that does not request subclass expansion.
     */
    java.util.List<String> membershipTypes(RuleNode childNode, GenerationLog progress)
            throws Exception {
        if (!childNode.hasMembershipFilter() || !childNode.membershipFilterIncludesDescendants()) {
            return java.util.List.of();
        }
        String classQid = RuleNode.cleanQid(childNode.membershipQid());
        return descendantsOf(classQid, progress);
    }

    private List<String> descendantsOf(String classQid, GenerationLog progress) throws Exception {
        java.util.concurrent.CompletableFuture<java.util.List<String>> mine =
                new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<java.util.List<String>> shared =
                descendantTypes.putIfAbsent(classQid, mine);
        if (shared != null) {
            try {
                return shared.get();
            } catch (java.util.concurrent.ExecutionException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof Exception e) throw e;
                throw new IllegalStateException(cause);
            }
        }
        String sparql = RuleNodeQueryBuilder.descendantTypesQuery(classQid);
        GenerationLog.Running lookup =
                progress.subqueryStarted("Subclasses of " + classQid, sparql);
        try {
            Set<String> types = new LinkedHashSet<>();
            types.add(classQid);
            for (WikidataBinding b : client.query(sparql)) {
                String type = b.qid("t");
                if (type != null && WikidataIds.isQid(type)) types.add(type);
            }
            lookup.done(types.size() + " type(s)");
            java.util.List<String> resolved = java.util.List.copyOf(types);
            mine.complete(resolved);
            return resolved;
        } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
            lookup.cancelled("Stopped");
            mine.completeExceptionally(stopped);
            throw stopped;
        } catch (Exception failed) {
            lookup.failed(failed.getMessage());
            mine.completeExceptionally(failed);
            throw new IllegalStateException("The subclasses of " + classQid + " could not be listed", failed);
        }
    }

    private static String explicitMemberQuery(RuleNode root, List<String> ids) {
        RuleNode batch = root.backboneCopy(Integer.MAX_VALUE);
        batch.includedQids().clear();
        ids.forEach(batch::addIncludedQid);
        return RuleNodeQueryBuilder.valuesQuery(batch);
    }

    private List<WikidataDynamicObject> runOrderedMembers(RuleNode root, GenerationLog progress) throws Exception {
        var ids = List.copyOf(root.includedQids());
        List<batch.WorkUnit<List<WikidataBinding>>> units = new ArrayList<>();
        for (int first = 0; first < ids.size(); first += memberFieldBatchSize) {
            var candidates = ids.subList(first, Math.min(first + memberFieldBatchSize, ids.size()));
            units.add(new MemberBatchQueryUnit("wikidata.orderedPopulation", "Load selected " + root.name()
                    + " members", candidates, qids -> explicitMemberQuery(root, qids), client, Map.of()));
        }
        var members = new LinkedHashMap<String, WikidataDynamicObject>();
        try (GenerationLog.Group group = progress.group("Load " + ids.size() + " selected "
                + root.name() + " members in " + units.size() + " batches")) {
            var failed = executor(group, relatedLookupConcurrency()).runBestEffort(units, (descriptor, rows) ->
                    mapValueRows(root, rows).forEach(member -> members.putIfAbsent(member.qid(), member)));
            if (!failed.isEmpty()) throw new PopulationAcquisition.Incomplete(
                    "Could not load " + root.name() + " after " + failed.size() + " incomplete member batches.");
        } catch (batch.BatchExecutor.BatchFailedException failed) {
            throw new PopulationAcquisition.Incomplete(failed.getMessage(), failed);
        }
        var missing = ids.stream().filter(qid -> !members.containsKey(qid)).toList();
        if (!missing.isEmpty()) throw new PopulationAcquisition.Incomplete("Wikidata omitted " + missing.size()
                + " selected " + root.name() + " members, including " + String.join(", ", missing.stream().limit(5).toList()) + ".");
        return ids.stream().map(members::get).toList();
    }

    private static boolean rankedCandidatePopulation(RuleNode root) {
        return root.rankBySitelinks() && !root.includedQids().isEmpty()
                && (!root.allSourceQids().isEmpty() || root.hasQualifiedMembership());
    }

    private List<WikidataDynamicObject> runRankedCandidates(RuleNode root, GenerationLog progress) throws Exception {
        var ids = List.copyOf(root.includedQids());
        List<batch.WorkUnit<List<WikidataBinding>>> units = new ArrayList<>();
        for (int first = 0; first < ids.size(); first += memberFieldBatchSize) {
            var candidates = ids.subList(first, Math.min(first + memberFieldBatchSize, ids.size()));
            units.add(new MemberBatchQueryUnit("wikidata.rankPopulationCandidates", "Rank " + root.name()
                    + " candidates", candidates, qids -> RuleNodeQueryBuilder.rankedPopulationCandidates(root, qids),
                    client, Map.of()));
        }
        var rowsByQid = new LinkedHashMap<String, List<WikidataBinding>>();
        try (GenerationLog.Group group = progress.group("Rank " + ids.size() + " " + root.name()
                + " candidates in " + units.size() + " batches before applying the limit of " + root.limit())) {
            var failed = executor(group, relatedLookupConcurrency()).runBestEffort(units, (descriptor, rows) -> {
                for (var row : rows) {
                    var qid = row.qid("value");
                    if (WikidataIds.isQid(qid)) rowsByQid.computeIfAbsent(qid, ignored -> new ArrayList<>()).add(row);
                }
            });
            if (!failed.isEmpty()) throw new PopulationAcquisition.Incomplete(
                    "Could not rank " + root.name() + " after " + failed.size() + " incomplete candidate batches.");
        } catch (batch.BatchExecutor.BatchFailedException failed) {
            throw new PopulationAcquisition.Incomplete(failed.getMessage(), failed);
        }
        var rank = Comparator.<String>comparingLong(qid -> populationSitelinks(rowsByQid.get(qid).getFirst()));
        if (root.rankDescending()) rank = rank.reversed();
        var ordered = rowsByQid.keySet().stream().sorted(rank.thenComparing(Comparator.naturalOrder()))
                .limit(root.limit()).flatMap(qid -> rowsByQid.get(qid).stream()).toList();
        return mapValueRows(root, ordered);
    }

    private static long populationSitelinks(WikidataBinding row) {
        return Long.parseLong(row.value("sitelinkCount"));
    }

    private static boolean needsRankedParents(RuleNode parent) {
        return parent.edges().stream().anyMatch(edge -> !edge.childNode().parentRankLimits().isEmpty());
    }

    private static boolean explicitMembers(RuleNode parent) {
        return !parent.includedQids().isEmpty() && parent.sourceQid().isBlank()
                && parent.additionalSourceQids().isEmpty() && !parent.hasQualifiedMembership();
    }

    private EdgeResult loadEdgeBatched(
            RuleEdge edge,
            RuleNode parentNode,
            List<WikidataDynamicObject> parentObjects,
            GenerationLog progress) throws Exception {
        RuleNode child = edge.childNode();
        boolean rankedBatch = !child.parentRankLimits().isEmpty();
        boolean additionalMembers = rankedBatch && explicitMembers(parentNode) && !parentNode.orderedExplicitPopulation();
        Map<String, String> parents = new LinkedHashMap<>();
        for (WikidataDynamicObject parent : parentObjects) {
            if (parent != null && WikidataIds.isQid(parent.qid()) && edge.readsSubject(parent.qid())
                    && (!additionalMembers || parent.get(edge.fieldName()) == null)) {
                parents.putIfAbsent(parent.qid(), parent.getDisplayName());
            }
        }
        if (parents.isEmpty()) return new EdgeResult(edge, Map.of());
        String field = edge.fieldName();
        int limit = child.limit();
        List<RuleIncludedField> outgoing = edgeOutgoingFields(edge);
        try (GenerationLog.Group group = progress.group(field + " for " + parents.size()
                + " " + parentNode.name() + " instances"
                + (limit > 0 ? " · up to " + limit + " each" : ""))) {
            reportEdgeProgress(group, 0, parents.size(), 0, 0);
            EdgeResult result = rankedBatch
                    ? loadRankedEdgeBatches(edge, parentNode, parents, parentObjects, group)
                    : loadEdgeQueries(parentNode.name(), edge, parents, outgoing, group);
            if (rankedBatch || !outgoing.isEmpty()) {
                var children = result.childrenByParent.values().stream()
                        .flatMap(childrenByQid -> childrenByQid.values().stream())
                        .distinct().toList();
                captureOutgoingFieldsViaApi(children, outgoing, group, List.of());
                if (rankedBatch) {
                    var remainingFields = edgeQueryNode(child, outgoing);
                    captureResidualFields(remainingFields, children, group);
                }
            }
            return result;
        }
    }

    private EdgeResult loadRankedEdgeBatches(RuleEdge edge, RuleNode parentNode,
            Map<String, String> parents, List<WikidataDynamicObject> rankedParents,
            GenerationLog.Group progress) throws Exception {
        boolean additionalMembers = explicitMembers(parentNode) && !parentNode.orderedExplicitPopulation();
        if (!additionalMembers && !parentNode.orderedExplicitPopulation()
                && (!parentNode.rankBySitelinks() || !parentNode.rankDescending())) {
            throw new IllegalArgumentException("Limits by parent rank need parents ranked by descending sitelinks.");
        }
        RuleNode child = edge.childNode();
        var limits = new LinkedHashMap<String, Integer>();
        if (additionalMembers) {
            int limit = child.parentRankLimits().getLast().limit();
            parents.keySet().forEach(qid -> limits.put(qid, limit));
        } else {
            int rank = 0;
            for (var parent : rankedParents) {
                rank++;
                if (parents.containsKey(parent.qid())) {
                    limits.putIfAbsent(parent.qid(), ParentRankLimit.limitAt(child.parentRankLimits(), rank));
                }
            }
        }
        var membershipTypes = membershipTypes(child, progress);
        var parentGroups = new LinkedHashMap<Set<String>, List<String>>();
        for (var parent : parents.keySet()) {
            var allowedTypes = new LinkedHashSet<>(edge.allowedTypesForSubject(parent));
            if (child.includeRelatedSubclasses()) {
                for (String type : List.copyOf(allowedTypes)) allowedTypes.addAll(descendantsOf(type, progress));
            }
            parentGroups.computeIfAbsent(allowedTypes, ignored -> new ArrayList<>()).add(parent);
        }

        RuleNode queryNode = child.backboneCopy(child.limit());
        var fallback = queryNode.catalogueReferenceFallback();
        List<batch.WorkUnit<List<WikidataBinding>>> units = new ArrayList<>();
        parentGroups.forEach((types, group) -> {
            for (int start = 0; start < group.size(); start += RANKED_RELATED_BATCH_SIZE) {
                var batchParents = group.subList(start, Math.min(start + RANKED_RELATED_BATCH_SIZE, group.size()));
                units.add(new MemberBatchQueryUnit("wikidata.rankedRelatedCandidates",
                        edge.fieldName() + " candidate IDs and sitelinks", batchParents,
                        ids -> RuleNodeQueryBuilder.rankedRelatedCandidatesBatch(queryNode, ids, membershipTypes, types),
                        client, Map.of()));
                if (fallback != null) {
                    units.add(new MemberBatchQueryUnit("wikidata.rankedCatalogueCandidates",
                            edge.fieldName() + " candidates with catalogue records", batchParents,
                            ids -> RuleNodeQueryBuilder.rankedCatalogueCandidatesBatch(
                                    queryNode, ids, membershipTypes, types), client, Map.of()));
                }
            }
        });
        progress.message("Read IDs and sitelink scores for " + parents.size() + " starting instances in "
                + units.size() + " batches"
                + (fallback == null ? "" : " across the English article and catalogue lookups")
                + ". Apply each parent's limit before loading related fields.\n");

        var byParent = new LinkedHashMap<String, List<WikidataBinding>>();
        var failed = executor(progress, relatedLookupConcurrency()).runBestEffort(units, (descriptor, rows) -> {
            for (var row : rows) {
                byParent.computeIfAbsent(row.qid("parent"), ignored -> new ArrayList<>()).add(row);
            }
        });
        var failedParents = new LinkedHashSet<String>();
        for (var descriptor : failed) {
            failedParents.addAll(List.of(descriptor.parameters().get(MemberBatchQueryUnit.P_MEMBERS).split(",")));
        }

        var selectedByParent = new LinkedHashMap<String, Map<String, WikidataDynamicObject>>();
        for (var parent : parents.keySet()) {
            if (failedParents.contains(parent)) continue;
            var selectedIds = new LinkedHashSet<String>();
            var candidates = byParent.getOrDefault(parent, List.of());
            var selected = candidates.stream()
                    .filter(row -> WikidataIds.isQid(row.qid("value")))
                    .sorted(Comparator.comparingLong(RuleTreeExtractor::relatedSitelinks).reversed()
                            .thenComparing(row -> row.qid("value")))
                    .filter(row -> selectedIds.add(row.qid("value")))
                    .limit(limits.get(parent)).toList();
            var members = publishValueRows(queryNode, selected);
            if (fallback != null) retainCatalogueSources(candidates, members, fallback);
            selectedByParent.put(parent, members);
        }
        childQueryFailures.addAndGet(failedParents.size());
        int selected = selectedByParent.values().stream().mapToInt(Map::size).sum();
        reportEdgeProgress(progress, parents.size(), parents.size(), selected, failedParents.size());
        return new EdgeResult(edge, selectedByParent);
    }

    private static void retainCatalogueSources(List<WikidataBinding> candidates,
                                              Map<String, WikidataDynamicObject> selected,
                                              CatalogueReferenceFallback fallback) {
        for (var row : candidates) {
            var member = selected.get(row.qid("value"));
            String record = row.value(RuleNodeQueryBuilder.CATALOGUE_RECORD);
            if (member != null && record != null && !record.isBlank()) {
                member.addPopulationSources(List.of(new PopulationSource(
                        WikidataDatasourceProvider.CATALOGUE_SOURCE, record, "Catalogue record",
                        fallback.recordLink(record))));
            }
        }
    }

    private static long relatedSitelinks(WikidataBinding row) {
        String sitelinks = row.value("sitelinks");
        return sitelinks == null || sitelinks.isBlank() ? 0 : Long.parseLong(sitelinks);
    }

    private EdgeResult loadEdgeQueries(String parentClass, RuleEdge edge, Map<String, String> parents,
            List<RuleIncludedField> outgoing, GenerationLog.Group progress) throws Exception {
        RuleNode child = edge.childNode();
        RuleNode queryNode = edgeQueryNode(child, outgoing);
        List<String> membershipTypes;
        Map<String, Collection<String>> relatedTypes = new LinkedHashMap<>();
        UniqueRelatedClaims unique;
        try {
            membershipTypes = membershipTypes(child, progress);
            if (!child.hasRelatedRanking()) {
                for (String parentQid : parents.keySet()) {
                    var roots = edge.allowedTypesForSubject(parentQid);
                    if (!child.includeRelatedSubclasses()) {
                        relatedTypes.put(parentQid, roots);
                        continue;
                    }
                    var expanded = new LinkedHashSet<String>();
                    for (String root : roots) expanded.addAll(descendantsOf(root, progress));
                    relatedTypes.put(parentQid, expanded);
                }
            }
            unique = edge.readsUniqueStatement() ? readUniqueRelatedClaims(parentClass, edge, parents, progress) : null;
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception failed) {
            childQueryFailures.incrementAndGet();
            progress.message("WARNING: Could not start " + edge.fieldName()
                    + ": " + failed.getMessage() + "\n");
            return new EdgeResult(edge, Map.of());
        }

        if (unique != null) {
            return loadUniqueTargets(edge, queryNode, parents, membershipTypes, relatedTypes, unique, progress);
        }

        // The limit applies independently to each parent. A bounded pool keeps
        // per-parent lookups from flooding the endpoint.
        Map<String, Map<String, WikidataDynamicObject>> childrenByParent =
                new java.util.concurrent.ConcurrentHashMap<>();
        AtomicInteger edgeFailures = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger links = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(relatedLookupConcurrency(), parents.size()));
        try {
            List<Future<?>> futures = new ArrayList<>();
            int scheduled = 0;
            for (var entry : parents.entrySet()) {
                String title = "Lookup " + ++scheduled + " of " + parents.size() + " — " + entry.getValue();
                futures.add(pool.submit(() -> {
                    String parentQid = entry.getKey();
                    var roots = edge.allowedTypesForSubject(parentQid);
                    try {
                        List<WikidataBinding> rows;
                        if (child.hasRelatedRanking()) {
                            try (var parentLog = progress.group(title)) {
                                rows = rankedRelatedRows(parentClass, edge.fieldName(), entry.getValue(),
                                        queryNode, parentQid, membershipTypes, roots, List.of(), 0, parentLog);
                            }
                        } else {
                            var allowed = relatedTypes.getOrDefault(parentQid, List.of());
                            String query = RuleNodeQueryBuilder.childQueryForParent(
                                    queryNode, parentQid, child.limit(), membershipTypes, allowed);
                            rows = readRelatedRows(query, progress, title, true);
                        }
                        var kids = publishValueRows(queryNode, rows);
                        if (!kids.isEmpty()) childrenByParent.put(parentQid, kids);
                        links.addAndGet(kids.size());
                    } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
                        throw stopped;
                    } catch (Exception failed) {
                        childQueryFailures.incrementAndGet();
                        edgeFailures.incrementAndGet();
                    }
                    synchronized (progress) {
                        reportEdgeProgress(progress, completed.incrementAndGet(), parents.size(),
                                links.get(), edgeFailures.get());
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) future.get();
        } finally {
            pool.shutdownNow();
        }

        int failed = edgeFailures.get();
        if (failed > 0) {
            progress.message("Could not check " + edge.fieldName()
                    + " for " + failed + " of " + parents.size() + " instances.\n");
        }
        reportEdgeProgress(progress, completed.get(), parents.size(), links.get(), failed);
        return new EdgeResult(edge, childrenByParent);
    }

    /** Candidates per query when loading the single best-ranked targets of many owners. */
    static final int UNIQUE_TARGET_BATCH = 200;

    /**
     * Load each owner's single best-ranked target. Owners that allow the same related
     * types share one query per batch of distinct targets, instead of one query per owner.
     */
    private EdgeResult loadUniqueTargets(RuleEdge edge, RuleNode queryNode, Map<String, String> parents,
            List<String> membershipTypes, Map<String, Collection<String>> relatedTypes,
            UniqueRelatedClaims unique, GenerationLog.Group progress) throws Exception {
        var ownersByTypes = new LinkedHashMap<List<String>, Map<String, String>>();
        unique.targets().forEach((owner, target) -> ownersByTypes.computeIfAbsent(
                List.copyOf(relatedTypes.getOrDefault(owner, List.of())), types -> new LinkedHashMap<>())
                .put(owner, target));
        int failed = unique.unavailable().size();
        int completed = parents.size() - unique.targets().size();
        int links = 0;
        var childrenByParent = new LinkedHashMap<String, Map<String, WikidataDynamicObject>>();
        int batches = ownersByTypes.values().stream().mapToInt(owners -> (int) Math.ceil(
                owners.values().stream().distinct().count() / (double) UNIQUE_TARGET_BATCH)).sum();
        int batch = 0;
        for (var group : ownersByTypes.entrySet()) {
            var targets = List.copyOf(new LinkedHashSet<>(group.getValue().values()));
            for (int first = 0; first < targets.size(); first += UNIQUE_TARGET_BATCH) {
                cancellation.throwIfCancelled();
                var chunk = targets.subList(first, Math.min(first + UNIQUE_TARGET_BATCH, targets.size()));
                var chunkTargets = Set.copyOf(chunk);
                var owners = group.getValue().entrySet().stream()
                        .filter(owner -> chunkTargets.contains(owner.getValue())).toList();
                String title = "Batch " + ++batch + " of " + batches + " — " + chunk.size() + " "
                        + edge.fieldName() + " targets for " + owners.size() + " instances";
                try {
                    var loaded = publishValueRows(queryNode, readRelatedRows(RuleNodeQueryBuilder
                            .childQueryForCandidates(queryNode, chunk, membershipTypes, group.getKey()),
                            progress, title, true));
                    for (var owner : owners) {
                        var child = loaded.get(owner.getValue());
                        if (child == null) continue;
                        childrenByParent.put(owner.getKey(), Map.of(owner.getValue(), child));
                        links++;
                    }
                } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
                    throw stopped;
                } catch (Exception batchFailed) {
                    failed += owners.size();
                }
                completed += owners.size();
                reportEdgeProgress(progress, completed, parents.size(), links, failed);
            }
        }
        childQueryFailures.addAndGet(failed);
        if (failed > 0) {
            progress.message("Could not check " + edge.fieldName()
                    + " for " + failed + " of " + parents.size() + " instances.\n");
        }
        reportEdgeProgress(progress, completed, parents.size(), links, failed);
        return new EdgeResult(edge, childrenByParent, unique.evidence(), unique.several());
    }

    private record UniqueRelatedClaims(Map<String, String> targets,
            Map<String, List<WikidataStatementSource>> evidence, Set<String> several, List<String> unavailable) { }

    private UniqueRelatedClaims readUniqueRelatedClaims(String parentClass, RuleEdge edge,
            Map<String, String> parents, GenerationLog.Group progress) throws Exception {
        RuleNode child = edge.childNode();
        String property = child.propertyPid();
        var acquired = api().getStatementsByPropertyPartial(List.copyOf(parents.keySet()), List.of(property),
                progress.batchSink(), WikidataApiClient.StatementBatchCommitter.NONE,
                WikidataApiClient.StatementDetail.RANKED);
        var statements = acquired.statements().getOrDefault(property, Map.of());
        var targets = new LinkedHashMap<String, String>();
        var evidence = new LinkedHashMap<String, List<WikidataStatementSource>>();
        var several = new LinkedHashSet<String>();
        for (var parent : statements.entrySet()) {
            cancellation.throwIfCancelled();
            var best = wikidata.QualifierCondition.select(parent.getValue(), child.membershipQualifierCondition(),
                    WikidataApiClient.ApiStatement::rank, WikidataApiClient.ApiStatement::qualifiers).stream()
                    .filter(statement -> WikidataIds.isQid(statement.value())).toList();
            var ids = best.stream().map(WikidataApiClient.ApiStatement::value).distinct().toList();
            if (ids.size() == 1) {
                targets.put(parent.getKey(), ids.getFirst());
            } else if (ids.size() > 1) {
                several.add(parent.getKey());
                progress.message("Needs review · " + parentClass + "." + edge.fieldName() + " on "
                        + parents.get(parent.getKey()) + " (" + parent.getKey() + "): "
                        + property + " has equally ranked targets " + String.join(", ", ids)
                        + ". The field stays empty until one is chosen in Membership review.\n");
            }
            evidence.put(parent.getKey(), best.stream().filter(statement -> !statement.id().isBlank())
                    .map(statement -> new WikidataStatementSource(statement.id(), parent.getKey(), property,
                            statement.value(), "", statement.rank(), statement.qualifiers(), List.of())).toList());
        }
        return new UniqueRelatedClaims(Map.copyOf(targets), Map.copyOf(evidence), Set.copyOf(several),
                acquired.unavailableQids());
    }

    private List<WikidataBinding> rankedRelatedRows(String ownerClass, String field, String ownerName,
            RuleNode rule, String parentQid, List<String> membershipTypes, Collection<String> roots,
            List<String> candidates, int minimum, GenerationLog progress) throws Exception {
        var recovery = rule.includeRelatedSubclasses() ? lookupRecovery : null;
        if (recovery == null) {
            return readRankedRelatedRows(rule, parentQid, membershipTypes, roots, candidates,
                    false, progress);
        }
        // The configured query and ordered roots describe this lookup without
        // fetching any subclasses before deciding whether its completed rows can be reused.
        String shape = RuleNodeQueryBuilder.childQueryForParent(rule, parentQid, rule.limit(),
                membershipTypes, roots, RankedRead.WITH_MEASURE, candidates, List.of(), false);
        String key = recovery.key(ownerClass, field, shape + "\nType order: " + roots
                + "\nRanking: " + rule.relatedRanking());
        var saved = recovery.previous(key);
        if (saved != null && !saved.failed() && saved.rows().size() >= minimum) {
            recovery.reused();
            progress.message("Reuse the completed lookup for " + ownerName + ".\n");
            return saved.bindings();
        }
        boolean retry = saved != null && saved.failed();
        if (retry) {
            recovery.retried();
            progress.message("Retry the failed lookup for " + ownerName + ".\n");
        }
        try {
            var rows = readRankedRelatedRows(rule, parentQid, membershipTypes, roots, candidates,
                    retry, progress);
            cancellation.throwIfCancelled();
            if (rows.size() >= minimum) recovery.completed(key, rows);
            else recovery.failed(key, "Fewer values were returned than had already been acquired.");
            return rows;
        } catch (Exception failure) {
            switch (WikidataBatchFailureClassifier.INSTANCE.classify(failure).failure()) {
                case UNAVAILABLE, TOO_HEAVY, TRANSIENT ->
                        recovery.failed(key, failure.getMessage());
                case FATAL -> recovery.forget(key);
                case CANCELLED -> { }
            }
            throw failure;
        }
    }

    /** A leading type order can fill its slots without fetching the broader tiers. */
    private List<WikidataBinding> readRankedRelatedRows(RuleNode rule, String parentQid,
            List<String> membershipTypes, Collection<String> roots, List<String> candidates,
            boolean retry, GenerationLog progress) throws Exception {
        if (!rule.ranksTypeFirst() || roots.isEmpty()) {
            String alternate = retry && rule.includeRelatedSubclasses() && !roots.isEmpty()
                    ? orderedRelatedQuery(rule, parentQid, membershipTypes, roots, candidates, true, progress)
                    : null;
            return readRankedQuery(alternate,
                    () -> orderedRelatedQuery(rule, parentQid, membershipTypes, roots, candidates, false, progress),
                    progress, "Rank related objects", candidates.isEmpty() && !retry);
        }
        var selected = new LinkedHashMap<String, WikidataBinding>();
        var reads = tierReads(rule);
        int tier = 0;
        for (String root : roots) {
            tier++;
            for (var read : reads) {
                if (selected.size() == rule.limit() || !candidates.isEmpty() && selected.size() == candidates.size()) {
                    return List.copyOf(selected.values());
                }
                cancellation.throwIfCancelled();
                int remaining = rule.limit() - selected.size();
                String alternate = retry ? RuleNodeQueryBuilder.retryRankedChildQuery(rule, parentQid, remaining,
                        membershipTypes, root, read, candidates, selected.keySet()) : null;
                boolean bindParentFirst = tier > 1 || read == RankedRead.WITHOUT_MEASURE;
                String title = "Type " + tier + switch (read) {
                    case WITH_MEASURE -> " · with a value";
                    case WITHOUT_MEASURE -> " · without a value";
                    default -> "";
                };
                var rows = readRankedQuery(alternate, () -> RuleNodeQueryBuilder.childQueryForParent(rule,
                        parentQid, remaining, membershipTypes,
                        rule.includeRelatedSubclasses() ? descendantsOf(root, progress) : List.of(root),
                        read, candidates, selected.keySet(), bindParentFirst),
                        progress, title, candidates.isEmpty() && !retry);
                for (var row : rows) {
                    String qid = row.qid("value");
                    if (WikidataIds.isQid(qid) && (candidates.isEmpty() || candidates.contains(qid))) {
                        selected.putIfAbsent(qid, row);
                        if (selected.size() == rule.limit()) return List.copyOf(selected.values());
                    }
                }
            }
        }
        return List.copyOf(selected.values());
    }

    private String orderedRelatedQuery(RuleNode rule, String parentQid, List<String> membershipTypes,
            Collection<String> roots, List<String> candidates, boolean subclassPaths, GenerationLog progress)
            throws Exception {
        var types = new LinkedHashMap<String, Integer>();
        int position = 0;
        for (String root : roots) {
            var members = rule.includeRelatedSubclasses() && !subclassPaths
                    ? descendantsOf(root, progress) : List.of(root);
            for (String member : members) types.putIfAbsent(member, position);
            position++;
        }
        return RuleNodeQueryBuilder.orderedChildQuery(rule, parentQid, rule.limit(),
                membershipTypes, types, candidates, subclassPaths);
    }

    private static List<RankedRead> tierReads(RuleNode rule) {
        if (rule.relatedRanking().size() > 1
                && rule.relatedRanking().get(1).kind() == RelatedRankCriterion.Kind.FIELD) {
            return List.of(RankedRead.WITH_MEASURE, RankedRead.WITHOUT_MEASURE);
        }
        return List.of(RankedRead.ALL_VALUES);
    }

    private static Map<String, Integer> orderedTypes(Collection<String> roots) {
        var types = new LinkedHashMap<String, Integer>();
        for (String root : roots) types.put(root, types.size());
        return types;
    }

    private List<WikidataBinding> readRelatedRows(String query, GenerationLog progress,
            String title, boolean retry) throws Exception {
        return readRelatedRows(query, progress, title, retry, null);
    }

    private List<WikidataBinding> readRankedQuery(String alternate, Callable<String> original,
            GenerationLog progress, String title, boolean retryOriginal) throws Exception {
        return alternate == null ? readRelatedRows(original.call(), progress, title, retryOriginal)
                : readRelatedRows(alternate, progress, title, false, original);
    }

    private List<WikidataBinding> readRelatedRows(String query, GenerationLog progress,
            String title, boolean retry, Callable<String> originalOnTimeout) throws Exception {
        long start = System.currentTimeMillis();
        GenerationLog.Running entry;
        synchronized (progress) { entry = progress.subqueryStarted(title, query); }
        try {
            List<WikidataBinding> rows;
            String note = "";
            try {
                rows = client.query(query);
            } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
                throw stopped;
            } catch (Exception firstAttempt) {
                if (!retry) throw firstAttempt;
                Thread.sleep(500);
                rows = client.query(query);
                note = " (retry)";
            }
            synchronized (progress) { entry.done(rows.size() + " found" + note
                    + " (" + (System.currentTimeMillis() - start) + " ms)"); }
            return rows;
        } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
            synchronized (progress) { entry.cancelled("Stopped"); }
            throw stopped;
        } catch (Exception failed) {
            if (originalOnTimeout != null && WikidataSparqlClient.isTimeout(failed)) {
                synchronized (progress) { entry.adapted("Alternate query timed out. Use the original query."); }
                cancellation.throwIfCancelled();
                return readRelatedRows(originalOnTimeout.call(), progress, title + " · original query", false);
            }
            synchronized (progress) { entry.failed(failed.getMessage()); }
            throw failed;
        }
    }

    /** Rank an explicit set with the same per-tier queries as the initial lookup. */
    public List<String> rankRelatedCandidates(String ownerClass, RuleEdge edge, WikidataDynamicObject owner,
            List<String> candidates, int minimum, GenerationLog progress) throws Exception {
        String parentQid = owner.qid();
        var roots = edge.allowedTypesForSubject(parentQid);
        var child = edge.childNode();
        if (candidates.isEmpty()) return List.of();
        var queryNode = edgeQueryNode(child, edgeOutgoingFields(edge));
        return rankedRelatedRows(ownerClass, edge.fieldName(), owner.getDisplayName(), queryNode, parentQid,
                membershipTypes(child, progress), roots, candidates, minimum, progress)
                .stream().map(row -> row.qid("value")).toList();
    }

    private void reportEdgeProgress(GenerationLog progress, int completed, int total,
            int links, int failed) {
        String recovery = lookupRecovery == null ? "" : lookupRecovery.summary();
        progress.progress(completed + " of " + total + " lookups finished · " + links + " links found"
                + (failed == 0 ? "" : " · " + failed + " failed")
                + (recovery.isEmpty() ? "" : " · " + recovery));
    }

    private static List<RuleIncludedField> edgeOutgoingFields(RuleEdge edge) {
        RuleNode child = edge.childNode();
        return edge.restrictedToStartingSubjects() || child.includeRelatedSubclasses()
                || !child.parentRankLimits().isEmpty() ? child.includedFields().stream()
                .filter(RuleIncludedField::optional)
                .filter(field -> field.direction() == RuleDirection.ROOT_TO_ITEM)
                .filter(field -> child.relatedRanking().stream().noneMatch(rank -> field.fieldName().equals(rank.field())))
                .toList() : List.of();
    }

    private static RuleNode edgeQueryNode(RuleNode node, List<RuleIncludedField> fetchedViaApi) {
        if (fetchedViaApi.isEmpty()) return node;
        RuleNode query = node.sampleCopy(node.limit());
        node.includedFields().stream().filter(field -> !fetchedViaApi.contains(field))
                .forEach(query::addIncludedField);
        return query;
    }

    private void applyEdgeResult(
            EdgeResult result,
            List<WikidataDynamicObject> parentObjects) {

        RuleNode childNode = result.edge.childNode();

        for (WikidataDynamicObject parent : parentObjects) {
            result.evidence.getOrDefault(parent.qid(), List.of()).forEach(parent::addWikidataStatementSource);
            Map<String, WikidataDynamicObject> childMap =
                    result.childrenByParent.getOrDefault(
                            parent.qid(), Map.of());

            List<WikidataDynamicObject> children =
                    new ArrayList<>(childMap.values());

            List<WikidataDynamicObject> trimmed =
                    trimChildren(children, childNode.limit());

            if (result.edge.collection()) {
                if (!childNode.parentRankLimits().isEmpty()
                        && result.childrenByParent.containsKey(parent.qid())) {
                    parent.put(result.edge.fieldName(), new ArrayList<>(trimmed));
                } else {
                    parent.mergeCollection(result.edge.fieldName(), trimmed);
                }
            } else if (result.edge.readsUniqueStatement() && result.evidence.containsKey(parent.qid())) {
                if (trimmed.isEmpty()) parent.remove(result.edge.fieldName());
                else parent.put(result.edge.fieldName(), trimmed.getFirst());
                parent.fieldStatus(result.edge.fieldName(),
                        result.several.contains(parent.qid()) ? FieldStatus.ASSERTED_SEVERAL : null);
            } else {
                parent.merge(result.edge.fieldName(),
                             trimmed.isEmpty() ? null : trimmed.get(0));
            }

            result.allChildren.addAll(trimmed);
        }
    }

    private static class EdgeResult {
        final RuleEdge edge;
        final Map<String, Map<String, WikidataDynamicObject>> childrenByParent;
        final Map<String, List<WikidataStatementSource>> evidence;
        final Set<String> several;
        final List<WikidataDynamicObject> allChildren = new ArrayList<>();

        EdgeResult(RuleEdge edge,
                   Map<String, Map<String, WikidataDynamicObject>> childrenByParent) {
            this(edge, childrenByParent, Map.of(), Set.of());
        }

        EdgeResult(RuleEdge edge, Map<String, Map<String, WikidataDynamicObject>> childrenByParent,
                Map<String, List<WikidataStatementSource>> evidence, Set<String> several) {
            this.edge = edge;
            this.childrenByParent = childrenByParent;
            this.evidence = evidence;
            this.several = several;
        }
    }

    private List<WikidataDynamicObject> runValueQuery(
            RuleNode node, String sparql) throws Exception {
        return mapValueRows(node, client.query(sparql));
    }

    /**
     * Maps value rows onto registry objects — this IS the publication step, so it runs
     * only after a batch has fully succeeded. Shared by the batched stages (through a
     * committer) and by the queries not yet converted, so there is one mapping.
     */
    private List<WikidataDynamicObject> mapValueRows(
            RuleNode node, List<WikidataBinding> rows) {
        return new ArrayList<>(publishValueRows(node, rows).values());
    }

    private Map<String, WikidataDynamicObject> publishValueRows(RuleNode node, List<WikidataBinding> rows) {
        // Parent lookups fetch in parallel. Publishing their rows mutates one registry and can
        // also reach the exact same instance through several parent lookups.
        synchronized (registry) {
            Map<String, WikidataDynamicObject> rowsByQid = new LinkedHashMap<>();
            for (WikidataBinding b : rows) {
                String qid = b.qid("value");
                if (qid == null || !WikidataIds.isQid(qid)) continue;

                WikidataDynamicObject obj = rowsByQid.computeIfAbsent(
                        qid, key -> registry.getOrCreate(key, b.label("value")));
                obj.type(node.name());
                addValueFilterFields(obj, node, b);
                addIncludedFields(obj, node, b);
            }
            return rowsByQid;
        }
    }

    private void addValueFilterFields(
            WikidataDynamicObject obj, RuleNode node, WikidataBinding b) {
        if (node == null || node.valueFilters().isEmpty()) return;
        for (WikidataValueFilter filter : node.valueFilters()) {
            if (filter == null) continue;
            String var   = filter.variableName();
            String value = b.value(var);
            if (value != null && !value.isBlank()) obj.merge(var, value);
        }
    }

    private void addIncludedFields(
            WikidataDynamicObject obj, RuleNode node, WikidataBinding b) {
        addIncludedFields(obj, node, b, List.of());
    }

    private void addIncludedFields(
            WikidataDynamicObject obj,
            RuleNode node,
            WikidataBinding b,
            List<RuleIncludedField> skipFields) {

        if (node == null || node.includedFields().isEmpty()) return;
        int index = 0;
        for (RuleIncludedField field : node.includedFields()) {
            if (field == null) { index++; continue; }
            if (skipFields.contains(field)) { index++; continue; }

            String var   = RuleIncludedFieldSparql.variableName(field, index);
            String raw   = b.value(var);
            String label = b.value(var + "Label");
            if (raw != null && !raw.isBlank())
                obj.merge(field.fieldName(), toFieldValue(field, raw, label));
            index++;
        }
    }

    private Object toFieldValue(
            RuleIncludedField field, String raw, String label) {
        if (field.isMediaField()) {
            String src   = StringUtils.firstNonBlank(raw, label);
            String mLabel = CommonsMedia.fileName(src);
            String mUrl   = CommonsMedia.filePathUrl(src);
            return new WikidataMediaValue(mLabel, mUrl,
                                          CommonsMedia.isSvg(mLabel));
        }
        String qid = entityQid(raw);
        if (qid != null)
            return registry.getOrCreate(
                    qid, StringUtils.firstNonBlank(label, qid));
        // A time literal ([+-]YYYY-MM-DDThh:mm:ssZ) becomes a typed date, carrying
        // the calendar and precision its value node stated.
        aux.FlexibleDate date = dateOrReport(field, raw);
        if (date == null) {
            date = dateOrReport(field, label);
        }
        if (date != null) {
            return date;
        }
        return StringUtils.firstNonBlank(label, raw);
    }

    /**
     * A date, or nothing when this value carries a calendar model the codec cannot
     * translate. An unknown calendar is recorded against the field and the run
     * carries on: the value is kept as its raw text rather than typed, so nothing is
     * lost and nothing is dated wrongly. One unusual value must not end an
     * extraction that has already cost tens of minutes — and reading it as Gregorian
     * would misdate precisely the value that was unusual enough to say otherwise.
     */
    private aux.FlexibleDate dateOrReport(RuleIncludedField field, String value) {
        String name = field == null || field.fieldName() == null
                ? "(unnamed field)" : field.fieldName();
        return wikidata.CalendarModelCodec.readTimeReporting(value, model ->
                untranslatedCalendars
                        .computeIfAbsent(name,
                                k -> java.util.concurrent.ConcurrentHashMap.newKeySet())
                        .add(model));
    }

    private static String entityQid(String value) {
        if (value == null) return null;
        int idx = value.lastIndexOf('/');
        String tail = idx >= 0 ? value.substring(idx + 1) : value;
        return WikidataIds.isQid(tail) ? tail : null;
    }

    private static List<WikidataDynamicObject> trimChildren(
            List<WikidataDynamicObject> children, int limit) {
        if (children == null || children.isEmpty()) return List.of();
        int max = Math.max(1, limit);
        return children.size() <= max
                ? children
                : new ArrayList<>(children.subList(0, max));
    }
}
