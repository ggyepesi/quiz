package domain.datasource.graph.execution;

import domain.datasource.EntityRef;
import domain.datasource.LiteralValue;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchExpansion;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchOutput;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.constraint.GraphEvidenceCondition;
import domain.datasource.graph.constraint.GraphPath;
import domain.datasource.graph.constraint.GraphRelationExists;
import domain.datasource.graph.constraint.GraphRelationReaches;
import domain.datasource.graph.constraint.GraphRelationReachesUnder;
import domain.datasource.graph.store.GraphAdjacencyCoverage;
import domain.datasource.graph.store.GraphAdjacencyDemand;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.LocalGraphStore;
import domain.datasource.graph.store.InMemoryGraphStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The authored graph acquires, classifies and advances through one audited path. */
class GraphDiscoveryExecutorTest {
    private static final GraphRelation SUBCLASS = relation("P279");
    private static final GraphRelation JURISDICTION = relation("P1001");
    private static final GraphRelation COUNTRY = relation("P17");
    private static final GraphRelation DISSOLVED = relation("P576");
    private static final GraphRelation SUCCESSOR = relation("P155");
    private static final GraphRelation INSTANCE_OF = relation("P31");

    @Test void eachMatchStartsItsOwnDepthAndOnlyTheChosenNodesBecomeMembers() throws Exception {
        var root = entity("Q1");
        var middle = entity("Q2");
        var matchNear = entity("Q3");
        var matchFar = entity("Q4");
        var firstChild = entity("Q5");
        var secondChild = entity("Q6");
        var grandchild = entity("Q7");
        var otherBranch = entity("Q8");
        var edges = List.of(new GraphEdge(root, SUCCESSOR, matchNear, ""),
                new GraphEdge(root, SUCCESSOR, middle, ""),
                new GraphEdge(root, SUCCESSOR, otherBranch, ""),
                new GraphEdge(middle, SUCCESSOR, matchFar, ""),
                new GraphEdge(matchNear, SUCCESSOR, firstChild, ""),
                new GraphEdge(matchFar, SUCCESSOR, secondChild, ""),
                new GraphEdge(firstChild, SUCCESSOR, grandchild, ""),
                new GraphEdge(secondChild, SUCCESSOR, root, ""));
        var repeat = new GraphDiscoveryConfiguration.NextNode(SUCCESSOR,
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Taxon", null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD, true);

        for (int depth = 0; depth <= 2; depth++) {
            var expand = new MatchExpansion(List.of(matchNear, matchFar), depth,
                    MatchOutput.MATCHES_AND_DESCENDANTS, false);
            var requests = new ArrayList<EntityRef>();
            try (var store = new InMemoryGraphStore()) {
                var result = GraphDiscoveryExecutor.execute(store, graph(List.of(repeat.withMatchExpansion(expand))),
                        List.of(root), (local, demand) -> {
                            requests.addAll(demand.nodes());
                            local.commitAdjacency(demand, edges.stream()
                                    .filter(edge -> demand.nodes().contains(edge.source())).toList(),
                                    GraphAdjacencyCoverage.COMPLETE);
                        }).nodes().getFirst();
                var expected = new ArrayList<>(List.of(matchNear, matchFar));
                if (depth >= 1) expected.addAll(List.of(firstChild, secondChild));
                if (depth >= 2) expected.add(grandchild);
                assertEquals(expected, result.accepted(), "extra steps = " + depth);
                assertEquals(List.of(root), result.outputPredecessors().get(matchFar));
                assertEquals(depth > 0, requests.contains(matchFar));
                assertEquals(depth > 1, requests.contains(firstChild));
                assertFalse(requests.contains(grandchild));
            }
        }

        var keepOnlyMatchesAndRoots = new MatchExpansion(List.of(matchNear, matchFar), 1, MatchOutput.MATCHES, true);
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store,
                    graph(List.of(repeat.withMatchExpansion(keepOnlyMatchesAndRoots))), List.of(root),
                    (local, demand) -> local.commitAdjacency(demand,
                            edges.stream().filter(edge -> demand.nodes().contains(edge.source())).toList(),
                            GraphAdjacencyCoverage.COMPLETE)).nodes().getFirst();
            assertEquals(List.of(root, matchNear, matchFar), result.accepted());
            assertTrue(result.edges().contains(new GraphEdge(matchFar, SUCCESSOR, secondChild, "")));
        }
    }

    @Test void matchingTheStartUsesZeroStepsUnlessExpansionIsRequested() throws Exception {
        var root = entity("Q1");
        var repeat = new GraphDiscoveryConfiguration.NextNode(SUCCESSOR,
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Taxon", null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD, true)
                .withMatchExpansion(new MatchExpansion(List.of(root), 0, MatchOutput.MATCHES, false));
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, graph(List.of(repeat)), List.of(root),
                    (local, demand) -> { throw new AssertionError("A matching start at depth zero has no children to read"); });
            assertEquals(List.of(root), result.nodes().getFirst().accepted());
        }
    }

    @Test
    @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void unlimitedStepsStopAtRepeatedNodesBeforeAndAfterAMatch() throws Exception {
        var root = entity("Q1");
        var cycleBefore = entity("Q2");
        var matched = entity("Q3");
        var child = entity("Q4");
        var grandchild = entity("Q5");
        var last = entity("Q6");
        var edges = List.of(new GraphEdge(root, SUCCESSOR, cycleBefore, ""),
                new GraphEdge(cycleBefore, SUCCESSOR, root, ""), new GraphEdge(cycleBefore, SUCCESSOR, matched, ""),
                new GraphEdge(matched, SUCCESSOR, child, ""), new GraphEdge(child, SUCCESSOR, grandchild, ""),
                new GraphEdge(grandchild, SUCCESSOR, child, ""), new GraphEdge(grandchild, SUCCESSOR, last, ""),
                new GraphEdge(last, SUCCESSOR, last, ""));
        var node = new GraphDiscoveryConfiguration.NextNode(SUCCESSOR,
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Taxon", null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD, true)
                .withMatchExpansion(new MatchExpansion(List.of(matched), MatchExpansion.UNLIMITED,
                        MatchOutput.MATCHES_AND_DESCENDANTS, false));
        var requested = new LinkedHashSet<EntityRef>();
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, graph(List.of(node)), List.of(root),
                    (local, demand) -> {
                        assertTrue(Collections.disjoint(requested, demand.nodes()),
                                "a cycle must not cause another request for an already read node");
                        requested.addAll(demand.nodes());
                        local.commitAdjacency(demand, edges.stream()
                                        .filter(edge -> demand.nodes().contains(edge.source())).toList(),
                                GraphAdjacencyCoverage.COMPLETE);
                    }).nodes().getFirst();
            assertEquals(List.of(matched, child, grandchild, last), result.accepted());
            assertEquals(Set.of(root, cycleBefore, matched, child, grandchild, last), requested);
        }
    }

    @Test void aPropertyMatchCountsEvenWhenAnotherClaimIsBeyondTheSearchCutoff() throws Exception {
        var root = entity("Q1");
        var matched = entity("Q2");
        var excluded = entity("Q3");
        var species = entity("Q7432");
        var subspecies = entity("Q68947");
        var variety = entity("Q767728");
        var rank = relation("P105");
        var edges = List.of(new GraphEdge(root, rank, species, ""),
                new GraphEdge(matched, rank, subspecies, ""), new GraphEdge(matched, rank, variety, ""),
                new GraphEdge(excluded, rank, variety, ""),
                new GraphEdge(root, SUCCESSOR, matched, ""), new GraphEdge(root, SUCCESSOR, excluded, ""));
        var node = new GraphDiscoveryConfiguration.NextNode(SUCCESSOR,
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Taxon", null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD, true,
                "", "", new GraphRelationReaches(rank, GraphTraversalDirection.OUTGOING, subspecies),
                List.of(species, subspecies, variety))
                .withMatchExpansion(new MatchExpansion(List.of(), 0, MatchOutput.MATCHES, false));
        try (var store = new InMemoryGraphStore()) {
            var result = GraphDiscoveryExecutor.execute(store, graph(List.of(node)), List.of(root),
                    (local, demand) -> local.commitAdjacency(demand,
                            edges.stream().filter(edge -> edge.relation().equals(demand.relation())
                                    && demand.nodes().contains(edge.source())).toList(),
                            GraphAdjacencyCoverage.COMPLETE)).nodes().getFirst();
            assertEquals(List.of(matched), result.accepted());
            assertEquals(List.of(excluded), result.rejected());
        }
    }

    @Test void inverseAlternativesRepeatReplacementExpansionToClosure() throws Exception {
        EntityRef current = entity("Q1"), previous = entity("Q2"), oldest = entity("Q3");
        GraphRelation replaces = relation("P1365"), replacedBy = relation("P1366");
        var node = new GraphDiscoveryConfiguration.NextNode(replaces,
                GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION, "PositionWithHolders", null,
                List.of(new GraphDiscoveryConfiguration.Edge(replacedBy,
                        GraphTraversalDirection.INCOMING)),
                GraphDiscoveryConfiguration.PopulationOperation.ADD, true);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(), graph(List.of(node)),
                List.of(current), (store, demand) -> {
                    if (demand.relation().equals(replaces))
                        store.addEdges(List.of(new GraphEdge(current, replaces, previous, "r1")));
                    if (demand.relation().equals(replacedBy))
                        store.addEdges(List.of(new GraphEdge(oldest, replacedBy, previous, "r2")));
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                });

        assertEquals(List.of(previous, oldest), result.nodes().getFirst().accepted());
    }

    @Test void aRepeatingGraphKeepsEachBoundaryButNeverReadsItsParent() throws Exception {
        EntityRef tree = entity("Q1"), genus = entity("Q2"), order = entity("Q3");
        EntityRef anotherOrder = entity("Q4"), aboveOrder = entity("Q5");
        GraphRelation parent = relation("P171"), rank = relation("P105");
        EntityRef orderRank = entity("Q36602");
        var node = new GraphDiscoveryConfiguration.NextNode(parent,
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Taxon", null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD,
                true, "", "", new GraphRelationReaches(rank, GraphTraversalDirection.OUTGOING, orderRank));
        List<GraphEdge> parentFacts = List.of(new GraphEdge(tree, parent, genus, ""),
                new GraphEdge(tree, parent, order, ""), new GraphEdge(genus, parent, anotherOrder, ""),
                new GraphEdge(order, parent, aboveOrder, ""),
                new GraphEdge(anotherOrder, parent, aboveOrder, ""));
        List<GraphEdge> rankFacts = List.of(new GraphEdge(order, rank, orderRank, ""),
                new GraphEdge(anotherOrder, rank, orderRank, ""));
        var parentRequests = new ArrayList<EntityRef>();
        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(), graph(List.of(node)),
                List.of(tree), (store, demand) -> {
                    boolean parents = demand.relation().equals(parent);
                    if (parents) parentRequests.addAll(demand.nodes());
                    var found = (parents ? parentFacts : rankFacts).stream()
                            .filter(edge -> demand.nodes().contains(edge.source())).toList();
                    store.commitAdjacency(demand, found, GraphAdjacencyCoverage.COMPLETE);
                });

        assertEquals(List.of(genus, order, anotherOrder), result.nodes().getFirst().accepted());
        assertEquals(List.of(tree, genus), parentRequests);
    }

    @Test void anUnreadStopConditionIsReportedAndNeverPermissionToContinue() throws Exception {
        GraphRelation parent = relation("P171"), rank = relation("P105");
        EntityRef seed = entity("Q10");
        var node = new GraphDiscoveryConfiguration.NextNode(parent,
                GraphTraversalDirection.OUTGOING, GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Taxon", null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD,
                true, "", "", new GraphRelationReaches(rank, GraphTraversalDirection.OUTGOING,
                        entity("Q36602")));
        var result = GraphDiscoveryExecutor.execute(
                new InMemoryGraphStore(), graph(List.of(node)), List.of(seed), (store, demand) -> {
                    assertEquals(rank, demand.relation(), "an unread boundary is never expanded");
                    store.markCoverage(demand, GraphAdjacencyCoverage.UNAVAILABLE);
                });
        var only = result.nodes().getFirst();
        assertEquals(List.of(), only.reached());
        assertEquals(List.of(seed), only.unavailable());
    }

    /**
     * What could not be answered is a SET of entities, not a tally of how many ways the
     * graph asked. A replacement expansion asks every equivalent edge over one frontier
     * and then asks them again from the next, so one entity whose adjacency is unfetched
     * is met once per edge per wave — and the accumulating lists reported it that many
     * times, so a two-edge closure over one incomplete entity claimed two.
     */
    @Test void anUnansweredEntityIsReportedOnceHoweverOftenItIsMet() throws Exception {
        EntityRef current = entity("Q1");
        GraphRelation replaces = relation("P1365"), replacedBy = relation("P1366");
        var node = new GraphDiscoveryConfiguration.NextNode(replaces,
                GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION, "PositionWithHolders", null,
                List.of(new GraphDiscoveryConfiguration.Edge(replacedBy,
                        GraphTraversalDirection.INCOMING)),
                GraphDiscoveryConfiguration.PopulationOperation.ADD, true);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(), graph(List.of(node)),
                List.of(current), (store, demand) ->
                        store.markCoverage(demand, GraphAdjacencyCoverage.INCOMPLETE));

        assertEquals(List.of(current), result.nodes().getFirst().incomplete(),
                "both edges meet the same unfetched entity, which is still one entity");
    }

    @Test void aReachedNodeIsClassifiedThroughItsEvidenceEntity() throws Exception {
        EntityRef position = entity("Q4164871");
        EntityRef king = entity("Q123");
        EntityRef writer = entity("Q456");
        EntityRef kingdom = entity("Q28");
        List<GraphRelation> acquired = new ArrayList<>();
        var graph = graph(List.of(node(SUBCLASS, evidenceCondition(
                GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT))));

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(), graph,
                List.of(position), (store, demand) -> {
                    acquired.add(demand.relation());
                    if (demand.relation().equals(SUBCLASS)) {
                        store.addEdges(List.of(
                                new GraphEdge(king, SUBCLASS, position, "subclass-1"),
                                new GraphEdge(writer, SUBCLASS, position, "subclass-2")));
                    } else if (demand.relation().equals(JURISDICTION)) {
                        store.addEdges(List.of(
                                new GraphEdge(king, JURISDICTION, kingdom, "jurisdiction"),
                                new GraphEdge(writer, JURISDICTION, entity("Q30"), "country")));
                    } else if (demand.relation().equals(DISSOLVED)) {
                        store.addEdges(List.of(new GraphEdge(kingdom, DISSOLVED,
                                new LiteralValue("time", "1918"), "dissolved")));
                    }
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                });

        var classified = result.nodes().getFirst();
        assertEquals(List.of(SUBCLASS, JURISDICTION, DISSOLVED), acquired);
        assertEquals(List.of(king, writer), classified.reached());
        assertEquals(List.of(king), classified.accepted());
        assertEquals(List.of(writer), classified.rejected());
        assertEquals("jurisdiction", classified.classifications().getFirst()
                .witnesses().getFirst().evidenceEdge().provenanceId());
        assertEquals("dissolved", classified.classifications().getFirst()
                .witnesses().getFirst().testEdge().provenanceId());
    }

    @Test void anUnacquirableRelationAnywhereInThePlanSpendsNothing() throws Exception {
        // The property the two-phase acquisition test defended before this executor
        // replaced it: "an invalid second hop must not spend or retain the first hop".
        // Checking each demand as it arrives is not the same rule — the first hop is
        // fetched and retained first, and when it returns nothing the bad relation
        // reaches the acquirer with an empty node list and is never examined at all,
        // so an unrunnable graph finishes quietly with everything in Review.
        GraphRelation unacquirable = new GraphRelation("dbpedia", "birthPlace");
        GraphEvidenceCondition condition = new GraphEvidenceCondition(
                "historical polity",
                List.of(GraphPath.direct(JURISDICTION, GraphTraversalDirection.OUTGOING)),
                List.of(new GraphRelationExists(
                        unacquirable, GraphTraversalDirection.OUTGOING)),
                null);
        GraphDiscoveryConfiguration graph = new GraphDiscoveryConfiguration("PositionGraph",
                new GraphDiscoveryConfiguration.StartNode("Position", null),
                List.of(new GraphDiscoveryConfiguration.NextNode(
                        SUBCLASS, GraphTraversalDirection.INCOMING,
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY,
                        "", condition)));
        List<String> demanded = new ArrayList<>();
        GraphAdjacencyAcquirer acquirer = new GraphAdjacencyAcquirer() {
            @Override public void acquire(
                    domain.datasource.graph.store.LocalGraphStore store,
                    domain.datasource.graph.store.GraphAdjacencyDemand demand) {
                demanded.add(demand.relation().relationId());
            }
            @Override public void validateRelations(
                    java.util.Collection<GraphRelation> relations) {
                for (GraphRelation relation : relations) {
                    if (!"wikidata".equals(relation.providerId())) {
                        throw new IllegalArgumentException(
                                "cannot acquire " + relation.relationId());
                    }
                }
            }
        };

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> GraphDiscoveryExecutor.execute(new InMemoryGraphStore(), graph,
                        List.of(entity("Q4164871")), acquirer));

        assertEquals("cannot acquire birthPlace", refused.getMessage());
        assertEquals(List.of(), demanded,
                "the refused plan asked for nothing, so no hop was paid for or retained");
    }

    @Test void evidenceRelationsForTheSameNodesAreOfferedAsOneAcquisition()
            throws Exception {
        EntityRef position = entity("Q4164871");
        EntityRef office = entity("Q123");
        EntityRef polity = entity("Q28");
        List<List<GraphRelation>> acquisitionGroups = new ArrayList<>();
        GraphEvidenceCondition condition = new GraphEvidenceCondition(
                "polity evidence",
                List.of(GraphPath.direct(JURISDICTION,
                                GraphTraversalDirection.OUTGOING),
                        GraphPath.direct(COUNTRY,
                                GraphTraversalDirection.OUTGOING)),
                List.of(new GraphRelationExists(
                        DISSOLVED, GraphTraversalDirection.OUTGOING)), null);
        GraphAdjacencyAcquirer acquirer = new GraphAdjacencyAcquirer() {
            @Override public void acquire(
                    LocalGraphStore store, GraphAdjacencyDemand demand) {
                acquisitionGroups.add(List.of(demand.relation()));
                if (demand.relation().equals(SUBCLASS)) {
                    store.addEdges(List.of(new GraphEdge(
                            office, SUBCLASS, position, "position")));
                }
                store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
            }

            @Override public void acquireAll(
                    LocalGraphStore store,
                    java.util.Collection<GraphAdjacencyDemand> demands) {
                acquisitionGroups.add(demands.stream()
                        .map(GraphAdjacencyDemand::relation).toList());
                for (GraphAdjacencyDemand demand : demands) {
                    if (demand.relation().equals(JURISDICTION)) {
                        store.addEdges(List.of(new GraphEdge(
                                office, JURISDICTION, polity, "jurisdiction")));
                    }
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                }
            }
        };

        GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(node(SUBCLASS, condition))), List.of(position), acquirer);

        assertEquals(List.of(
                List.of(SUBCLASS),
                List.of(JURISDICTION, COUNTRY),
                List.of(DISSOLVED)), acquisitionGroups);
    }

    @Test void reviewDispositionAloneDecidesWhetherReviewAdvances() throws Exception {
        assertEquals(List.of(SUBCLASS, JURISDICTION, DISSOLVED, SUCCESSOR),
                acquiredWith(GraphEvidenceCondition.ReviewDisposition.INCLUDE_AND_REPORT));
        assertEquals(List.of(SUBCLASS, JURISDICTION, DISSOLVED),
                acquiredWith(GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT));
    }

    @Test void nodesOutsideAnAdmissionPopulationAreReportedButNeverExpanded()
            throws Exception {
        EntityRef root = entity("Q1");
        EntityRef admitted = entity("Q2");
        EntityRef boundary = entity("Q3");
        EntityRef reachedThroughAdmitted = entity("Q4");
        EntityRef wouldHaveLeakedThroughBoundary = entity("Q5");
        GraphRelation firstRelation = relation("P39");
        var bounded = new GraphDiscoveryConfiguration.NextNode(firstRelation,
                GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Position", null, List.of(),
                GraphDiscoveryConfiguration.PopulationOperation.ADD, true,
                "PositionWithHoldersPopulation");

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(bounded)), List.of(root), (store, demand) -> {
                    if (demand.relation().equals(firstRelation)) {
                        store.addEdges(List.of(
                                new GraphEdge(root, firstRelation, admitted, "admitted"),
                                new GraphEdge(root, firstRelation, boundary, "boundary"),
                                new GraphEdge(admitted, firstRelation,
                                        reachedThroughAdmitted, "continued"),
                                new GraphEdge(boundary, firstRelation,
                                        wouldHaveLeakedThroughBoundary, "leak")));
                    }
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                }, Map.of(1, Set.of(admitted, reachedThroughAdmitted)));

        GraphDiscoveryExecutor.NodeResult first = result.nodes().getFirst();
        assertEquals(List.of(admitted, reachedThroughAdmitted), first.accepted());
        assertEquals(List.of(boundary), first.rejected());
        assertEquals("Population PositionWithHoldersPopulation",
                first.classifications().getFirst().conditionName());
        assertEquals("Not in PositionWithHoldersPopulation",
                first.classifications().getFirst().reason());
        assertEquals(List.of(admitted, boundary, reachedThroughAdmitted), first.reached(),
                "the rejected boundary remains visible but its outgoing edge is never followed");
    }

    @Test void aConfiguredAdmissionPopulationMustBeResolvedBeforeExecution() {
        var bounded = new GraphDiscoveryConfiguration.NextNode(SUBCLASS,
                GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Position", null, List.of(),
                GraphDiscoveryConfiguration.PopulationOperation.ADD, false,
                "PositionWithHoldersPopulation");

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                        graph(List.of(bounded)), List.of(entity("Q1")),
                        (store, demand) -> store.markCoverage(
                                demand, GraphAdjacencyCoverage.COMPLETE)));

        assertEquals("Admission population \"PositionWithHoldersPopulation\" "
                + "was not resolved for graph node 1", failure.getMessage());
    }

    @Test void theFirstPositionOutsideThePopulationIsKeptAsTheBoundaryPosition()
            throws Exception {
        EntityRef startingPosition = entity("Q1");
        EntityRef holder = entity("Q2");
        EntityRef admittedPosition = entity("Q3");
        EntityRef boundaryPosition = entity("Q4");
        GraphRelation officeHeld = relation("P39");
        var holders = new GraphDiscoveryConfiguration.NextNode(officeHeld,
                GraphTraversalDirection.INCOMING,
                GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY, "", null);
        var positions = new GraphDiscoveryConfiguration.NextNode(officeHeld,
                GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Position", null, List.of(),
                GraphDiscoveryConfiguration.PopulationOperation.ADD, false,
                "PositionWithHoldersPopulation");

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(holders, positions)), List.of(startingPosition),
                (store, demand) -> {
                    store.addEdges(List.of(
                            new GraphEdge(holder, officeHeld, startingPosition, "held-start"),
                            new GraphEdge(holder, officeHeld, admittedPosition, "held-admitted"),
                            new GraphEdge(holder, officeHeld, boundaryPosition, "held-boundary")));
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                }, Map.of(2, Set.of(admittedPosition)));

        assertEquals(List.of(holder), result.nodes().getFirst().accepted());
        assertEquals(List.of(admittedPosition), result.nodes().getLast().accepted());
        assertEquals(List.of(startingPosition, boundaryPosition),
                result.nodes().getLast().rejected(),
                "every reached position outside the population remains a boundary result");
        assertEquals("Not in PositionWithHoldersPopulation",
                result.nodes().getLast().classifications().getFirst().reason());
    }

    private static List<GraphRelation> acquiredWith(
            GraphEvidenceCondition.ReviewDisposition disposition) throws Exception {
        EntityRef root = entity("Q4164871");
        EntityRef candidate = entity("Q123");
        EntityRef evidence = entity("Q28");
        List<GraphRelation> acquired = new ArrayList<>();
        var first = node(SUBCLASS, evidenceCondition(disposition));
        var second = new GraphDiscoveryConfiguration.NextNode(SUCCESSOR,
                GraphTraversalDirection.OUTGOING,
                GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY, "", null);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(first, second)), List.of(root), (store, demand) -> {
                    acquired.add(demand.relation());
                    if (demand.relation().equals(SUBCLASS)) {
                        store.addEdges(List.of(new GraphEdge(
                                candidate, SUBCLASS, root, "subclass")));
                        store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                    } else if (demand.relation().equals(JURISDICTION)) {
                        store.addEdges(List.of(new GraphEdge(
                                candidate, JURISDICTION, evidence, "jurisdiction")));
                        store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                    } else if (demand.relation().equals(DISSOLVED)) {
                        store.markCoverage(demand, GraphAdjacencyCoverage.UNAVAILABLE);
                    } else {
                        store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                    }
                });

        assertEquals(List.of(candidate), result.nodes().getFirst().review());
        return acquired;
    }

    @Test void aGeneralisedJurisdictionIsAcceptedWithoutNamingEveryKindOfPolity()
            throws Exception {
        // The four offices the shipped condition rejected, each with the jurisdiction
        // type that equality could not match: a test naming country, empire and
        // historical country says no to all of them, and naming eyalet and exarchate too
        // only waits for the khanate. Each type IS a polity, by P279, and the source says
        // so — the test follows the generalisation instead of enumerating its instances.
        EntityRef root = entity("Q114962596");
        EntityRef polity = entity("Q7275");
        EntityRef confederate = entity("Q1999471");
        EntityRef dey = entity("Q3025636");
        EntityRef exarch = entity("Q27831917");
        EntityRef bishop = entity("Q22881");
        EntityRef unrecognised = entity("Q99541706");
        EntityRef eyalet = entity("Q44565");
        EntityRef exarchate = entity("Q946136");
        EntityRef spiritual = entity("Q1499065");
        EntityRef territory = entity("Q15642541");

        var condition = new GraphEvidenceCondition("Node evidence",
                List.of(GraphPath.direct(JURISDICTION, GraphTraversalDirection.OUTGOING)),
                List.of(GraphRelationReachesUnder.of(INSTANCE_OF,
                        GraphTraversalDirection.OUTGOING, polity, SUBCLASS)),
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(node(INSTANCE_OF, condition))), List.of(root),
                (store, demand) -> {
                    List<GraphEdge> edges = new ArrayList<>();
                    if (demand.relation().equals(INSTANCE_OF)
                            && demand.direction() == GraphTraversalDirection.INCOMING) {
                        for (EntityRef office
                                : List.of(confederate, dey, exarch, bishop)) {
                            edges.add(new GraphEdge(office, INSTANCE_OF, root, "p31"));
                        }
                    } else if (demand.relation().equals(JURISDICTION)) {
                        edges.add(new GraphEdge(confederate, JURISDICTION,
                                entity("Q0001"), "j1"));
                        edges.add(new GraphEdge(dey, JURISDICTION, entity("Q0002"), "j2"));
                        edges.add(new GraphEdge(exarch, JURISDICTION,
                                entity("Q0003"), "j3"));
                        edges.add(new GraphEdge(bishop, JURISDICTION,
                                entity("Q0004"), "j4"));
                    } else if (demand.relation().equals(INSTANCE_OF)) {
                        edges.add(new GraphEdge(entity("Q0001"), INSTANCE_OF,
                                unrecognised, "t1"));
                        edges.add(new GraphEdge(entity("Q0002"), INSTANCE_OF,
                                eyalet, "t2"));
                        edges.add(new GraphEdge(entity("Q0003"), INSTANCE_OF,
                                exarchate, "t3"));
                        edges.add(new GraphEdge(entity("Q0004"), INSTANCE_OF,
                                spiritual, "t4"));
                    } else if (demand.relation().equals(SUBCLASS)) {
                        // None of the four is a polity directly; each generalises to one,
                        // and the spiritual territory needs two hops to get there.
                        edges.add(new GraphEdge(unrecognised, SUBCLASS, polity, "s1"));
                        edges.add(new GraphEdge(eyalet, SUBCLASS, polity, "s2"));
                        edges.add(new GraphEdge(exarchate, SUBCLASS, polity, "s3"));
                        edges.add(new GraphEdge(spiritual, SUBCLASS, territory, "s4"));
                        edges.add(new GraphEdge(territory, SUBCLASS, polity, "s5"));
                    }
                    store.addEdges(edges);
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                });

        assertEquals(List.of(confederate, dey, exarch, bishop),
                result.nodes().getFirst().accepted(),
                "every jurisdiction that generalises to a polity is accepted, "
                        + "however it is named");
        assertEquals(List.of(), result.nodes().getFirst().review());
    }

    @Test void aJurisdictionThatGeneralisesToSomethingElseIsStillRefused()
            throws Exception {
        // The other side: widening the test must not turn it into "has a jurisdiction".
        EntityRef root = entity("Q114962596");
        EntityRef polity = entity("Q7275");
        EntityRef office = entity("Q123");
        EntityRef horse = entity("Q726");

        var condition = new GraphEvidenceCondition("Node evidence",
                List.of(GraphPath.direct(JURISDICTION, GraphTraversalDirection.OUTGOING)),
                List.of(GraphRelationReachesUnder.of(INSTANCE_OF,
                        GraphTraversalDirection.OUTGOING, polity, SUBCLASS)),
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(node(INSTANCE_OF, condition))), List.of(root),
                (store, demand) -> {
                    List<GraphEdge> edges = new ArrayList<>();
                    if (demand.relation().equals(INSTANCE_OF)
                            && demand.direction() == GraphTraversalDirection.INCOMING) {
                        edges.add(new GraphEdge(office, INSTANCE_OF, root, "p31"));
                    } else if (demand.relation().equals(JURISDICTION)) {
                        edges.add(new GraphEdge(office, JURISDICTION, entity("Q9"), "j"));
                    } else if (demand.relation().equals(INSTANCE_OF)) {
                        edges.add(new GraphEdge(entity("Q9"), INSTANCE_OF, horse, "t"));
                    }
                    store.addEdges(edges);
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                });

        assertEquals(List.of(), result.nodes().getFirst().accepted());
        assertEquals(List.of(office), result.nodes().getFirst().rejected());
    }

    @Test void anUnfetchedGeneralisationHopIsReviewedRatherThanRefused()
            throws Exception {
        // The hop that would have matched may simply not have been fetched. Refusing on
        // it turns a gap in acquisition into a verdict about the world.
        EntityRef root = entity("Q114962596");
        EntityRef polity = entity("Q7275");
        EntityRef office = entity("Q123");
        EntityRef eyalet = entity("Q44565");

        var condition = new GraphEvidenceCondition("Node evidence",
                List.of(GraphPath.direct(JURISDICTION, GraphTraversalDirection.OUTGOING)),
                List.of(GraphRelationReachesUnder.of(INSTANCE_OF,
                        GraphTraversalDirection.OUTGOING, polity, SUBCLASS)),
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(node(INSTANCE_OF, condition))), List.of(root),
                (store, demand) -> {
                    List<GraphEdge> edges = new ArrayList<>();
                    if (demand.relation().equals(INSTANCE_OF)
                            && demand.direction() == GraphTraversalDirection.INCOMING) {
                        edges.add(new GraphEdge(office, INSTANCE_OF, root, "p31"));
                    } else if (demand.relation().equals(JURISDICTION)) {
                        edges.add(new GraphEdge(office, JURISDICTION, entity("Q9"), "j"));
                    } else if (demand.relation().equals(INSTANCE_OF)) {
                        edges.add(new GraphEdge(entity("Q9"), INSTANCE_OF, eyalet, "t"));
                    }
                    store.addEdges(edges);
                    // The generalisation itself could not be fetched.
                    store.markCoverage(demand, demand.relation().equals(SUBCLASS)
                            ? GraphAdjacencyCoverage.UNAVAILABLE
                            : GraphAdjacencyCoverage.COMPLETE);
                });

        assertEquals(List.of(office), result.nodes().getFirst().review(),
                "an unknown generalisation is reviewed, not refused");
        assertEquals(List.of(), result.nodes().getFirst().rejected());
    }

    @Test void runningOutOfDepthIsARefusalRatherThanAReview() throws Exception {
        // P279 never exhausts — everything generalises to "entity" eventually — so a
        // bound treated as "unknown" makes refusal unreachable and sends every
        // non-matching node to review. The bound is the scope the test declares.
        EntityRef root = entity("Q114962596");
        EntityRef target = entity("Q56061");
        EntityRef office = entity("Q123");
        EntityRef near = entity("Q9001");
        EntityRef far = entity("Q9002");

        var condition = new GraphEvidenceCondition("Node evidence",
                List.of(GraphPath.direct(JURISDICTION, GraphTraversalDirection.OUTGOING)),
                List.of(new GraphRelationReachesUnder(INSTANCE_OF,
                        GraphTraversalDirection.OUTGOING, target, SUBCLASS, 1)),
                GraphEvidenceCondition.ReviewDisposition.EXCLUDE_AND_REPORT);

        var result = GraphDiscoveryExecutor.execute(new InMemoryGraphStore(),
                graph(List.of(node(INSTANCE_OF, condition))), List.of(root),
                (store, demand) -> {
                    List<GraphEdge> edges = new ArrayList<>();
                    if (demand.relation().equals(INSTANCE_OF)
                            && demand.direction() == GraphTraversalDirection.INCOMING) {
                        edges.add(new GraphEdge(office, INSTANCE_OF, root, "p31"));
                    } else if (demand.relation().equals(JURISDICTION)) {
                        edges.add(new GraphEdge(office, JURISDICTION, entity("Q9"), "j"));
                    } else if (demand.relation().equals(INSTANCE_OF)) {
                        edges.add(new GraphEdge(entity("Q9"), INSTANCE_OF, near, "t"));
                    } else if (demand.relation().equals(SUBCLASS)) {
                        // The target is two hops away; the test allows one.
                        edges.add(new GraphEdge(near, SUBCLASS, far, "s1"));
                        edges.add(new GraphEdge(far, SUBCLASS, target, "s2"));
                    }
                    store.addEdges(edges);
                    store.markCoverage(demand, GraphAdjacencyCoverage.COMPLETE);
                });

        assertEquals(List.of(office), result.nodes().getFirst().rejected(),
                "a target beyond the declared depth is refused, not reviewed");
        assertEquals(List.of(), result.nodes().getFirst().review());
    }

    private static GraphDiscoveryConfiguration graph(
            List<GraphDiscoveryConfiguration.NextNode> nodes) {
        return new GraphDiscoveryConfiguration("PositionGraph",
                new GraphDiscoveryConfiguration.StartNode("Position",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY), nodes);
    }

    private static GraphDiscoveryConfiguration.NextNode node(
            GraphRelation relation, GraphEvidenceCondition condition) {
        return new GraphDiscoveryConfiguration.NextNode(relation,
                GraphTraversalDirection.INCOMING,
                GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                "Position", condition);
    }

    private static GraphEvidenceCondition evidenceCondition(
            GraphEvidenceCondition.ReviewDisposition disposition) {
        return new GraphEvidenceCondition("Node evidence",
                List.of(GraphPath.direct(JURISDICTION, GraphTraversalDirection.OUTGOING)),
                List.of(new GraphRelationExists(DISSOLVED,
                        GraphTraversalDirection.OUTGOING)), disposition);
    }

    private static GraphRelation relation(String pid) {
        return new GraphRelation("wikidata", pid);
    }
    private static EntityRef entity(String qid) { return EntityRef.wikidata(qid); }
}
