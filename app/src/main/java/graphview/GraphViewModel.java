package graphview;

import java.net.URI;
import java.util.List;
import java.util.Map;

/** Provider-neutral graph presented to an interactive renderer. */
public record GraphViewModel(List<Node> nodes, List<Edge> edges) {
    public GraphViewModel {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        edges = edges == null ? List.of() : List.copyOf(edges);
    }

    public enum State { DEFAULT, FRONTIER, EXPANDED, UNAVAILABLE }
    public enum Disclosure { NONE, EXPANDED, COLLAPSED }
    public enum EdgeKind { DEFAULT, FIELD, INHERITANCE, CONTRIBUTION }

    public record Node(String id, String label, URI link, int level, State state,
                       Map<String, String> details, Object value, Disclosure disclosure) {
        public Node(String id, String label, URI link, int level, State state,
                    Map<String, String> details, Object value) {
            this(id, label, link, level, state, details, value, Disclosure.NONE);
        }

        public Node {
            id = id == null ? "" : id;
            label = label == null || label.isBlank() ? id : label;
            state = state == null ? State.DEFAULT : state;
            details = details == null ? Map.of() : Map.copyOf(details);
            disclosure = disclosure == null ? Disclosure.NONE : disclosure;
        }
    }

    public record Edge(String id, String sourceId, String targetId, String label,
                       boolean directed, EdgeKind kind) {
        public Edge(String id, String sourceId, String targetId, String label, boolean directed) {
            this(id, sourceId, targetId, label, directed, EdgeKind.DEFAULT);
        }

        public Edge {
            id = id == null ? "" : id;
            sourceId = sourceId == null ? "" : sourceId;
            targetId = targetId == null ? "" : targetId;
            label = label == null ? "" : label;
            kind = kind == null ? EdgeKind.DEFAULT : kind;
        }
    }
}
