package domain.transform;

import domain.config.GeneratedProjectModel;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.Edge;
import domain.datasource.graph.GraphDiscoveryConfiguration.NextNode;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.provenance.SourceIdentities;
import objectview.Viewable;
import wikidata.WikidataIds;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Projects the accepted targets of a configured Part of edge into temporary groups. */
public final class PartOfGroupPreview {
    private static final GraphRelation PART_OF = new GraphRelation("wikidata", "P361");
    private static final Edge EDGE = new Edge(PART_OF, GraphTraversalDirection.OUTGOING);

    private PartOfGroupPreview() { }

    public static List<GraphDiscoveryConfiguration> configurations(GeneratedProjectModel model, String type) {
        if (model == null || type == null) return List.of();
        var choices = new ArrayList<GraphDiscoveryConfiguration>();
        for (var declaration : model.classes()) {
            var source = declaration.graphSource();
            if (source == null || source.startNode() == null
                    || !type.equals(source.startNode().qidSourceClass())
                    || source.nextNodes().size() != 1) continue;
            var node = source.nextNodes().getFirst();
            if (node.repeatUntilStable() || !node.edges().contains(EDGE)
                    || node.evidenceCondition() == null) continue;
            var configuration = source.configurationFor(model, declaration.className());
            var resolved = configuration.nextNodes().getFirst();
            if (configuration.hierarchyScope() != null || !resolved.edges().contains(EDGE)) continue;
            // Use the graph's classification and admission population on the selected edge.
            // The preview has no output into the working domain.
            var step = new NextNode(PART_OF, EDGE.direction(), resolved.use(),
                    resolved.populationClass(), resolved.evidenceCondition(), List.of(),
                    resolved.populationOperation(), false, resolved.admissionPopulationSelection(),
                    resolved.admissionPopulationSelectionId());
            choices.add(new GraphDiscoveryConfiguration(configuration.name(), configuration.startNode(), List.of(step)));
        }
        return List.copyOf(choices);
    }

    public record Group(String qid, String label, List<Viewable> members) {
        public Group {
            members = List.copyOf(members);
        }
    }

    public static List<Group> groups(ConfiguredGraphDiscoveryQuery.Result result, List<Viewable> loaded) {
        var node = result.graph().nodes().getFirst();
        Set<EntityRef> accepted = Set.copyOf(node.accepted());
        Map<EntityRef, Viewable> membersByQid = new LinkedHashMap<>();
        String memberType = node.traversal().sourceNodeClass();
        for (Viewable member : loaded) {
            if (!member.directClassNames().contains(memberType)) continue;
            String qid = SourceIdentities.wikidataQid(member);
            if (WikidataIds.isQid(qid)) membersByQid.putIfAbsent(EntityRef.wikidata(qid), member);
        }
        Map<EntityRef, LinkedHashSet<Viewable>> byTarget = new LinkedHashMap<>();
        for (var edge : node.edges()) {
            Viewable member = membersByQid.get(edge.source());
            if (member == null || !PART_OF.equals(edge.relation())
                    || !(edge.target() instanceof EntityRef target) || !accepted.contains(target)) continue;
            byTarget.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(member);
        }
        return byTarget.entrySet().stream()
                .map(entry -> new Group(entry.getKey().id(), result.label(entry.getKey()), entry.getValue().stream()
                        .sorted(Comparator.comparing(Viewable::getDisplayName, String.CASE_INSENSITIVE_ORDER))
                        .toList()))
                .sorted(Comparator.comparing(Group::label, String.CASE_INSENSITIVE_ORDER).thenComparing(Group::qid))
                .toList();
    }
}
