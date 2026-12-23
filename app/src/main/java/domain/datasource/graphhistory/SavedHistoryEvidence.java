package domain.datasource.graphhistory;

import aux.FlexibleDate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.EntityRef;
import domain.datasource.LiteralValue;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.constraint.GraphPeriod.Days;
import domain.datasource.graph.execution.QualifiedGraphClosure;
import domain.datasource.graph.store.GraphEdge;
import domain.datasource.graph.store.InMemoryGraphStore;
import domain.datasource.graph.store.LocalGraphStore;
import wikidata.CalendarModelCodec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.JulianFields;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Adapts the saved Wikidata evidence for the experiment to the ordinary local graph store. */
public final class SavedHistoryEvidence implements QualifiedGraphClosure.Evidence {
    private static final GraphRelation HOLDING = relation("P39");
    private static final GraphRelation HEAD_OF_STATE = relation("P1906");
    private static final GraphRelation START = relation("P580");
    private static final GraphRelation END = relation("P582");

    private final InMemoryGraphStore store = new InMemoryGraphStore();
    private final Map<EntityRef, String> labels = new HashMap<>();
    private final Map<EntityRef, List<GraphEdge>> realmIndex = new LinkedHashMap<>();
    private final Map<String, Map<GraphRelation, List<Days>>> qualifiers = new HashMap<>();
    private final Map<GraphEdge, Days> dates = new HashMap<>();
    private final Map<EntityRef, Map<GraphRelation, List<GraphEdge>>> dateEdges = new HashMap<>();
    private final Map<GraphEdge, String> dateLabels = new HashMap<>();

    private SavedHistoryEvidence() {}

    public static SavedHistoryEvidence load(Path file) throws IOException {
        try (var input = new GZIPInputStream(Files.newInputStream(file))) {
            var result = new SavedHistoryEvidence();
            result.read(new ObjectMapper().readTree(input));
            return result;
        }
    }

    private void read(JsonNode archive) {
        archive.path("names").fields().forEachRemaining(entry -> labels.put(ref(entry.getKey()), entry.getValue().asText()));
        var edges = new ArrayList<GraphEdge>();
        archive.path("facts").fields().forEachRemaining(entry -> {
            EntityRef item = ref(entry.getKey());
            String label = entry.getValue().path("name").asText();
            if (!label.isBlank()) labels.put(item, label);
            entry.getValue().path("claims").fields().forEachRemaining(relation -> {
                GraphRelation property = relation(relation.getKey());
                for (JsonNode claim : relation.getValue()) {
                    JsonNode value = claim.path("value");
                    String statement = claim.path("id").asText();
                    String target = value.path("id").asText();
                    if (!target.isBlank()) {
                        edges.add(new GraphEdge(item, property, ref(target), statement));
                    } else {
                        FlexibleDate date = recordedDate(value);
                        if (date != null) {
                            var edge = new GraphEdge(item, property, new LiteralValue(date.format()), statement);
                            dates.put(edge, days(date));
                            dateLabels.put(edge, date.format());
                            dateEdges.computeIfAbsent(item, ignored -> new HashMap<>())
                                    .computeIfAbsent(property, ignored -> new ArrayList<>()).add(edge);
                        }
                    }
                    qualifiers.put(statement, datedQualifiers(claim.path("period")));
                }
            });
        });
        for (JsonNode item : archive.path("realm_office_index")) {
            EntityRef realm = ref(item.path(0).asText());
            EntityRef office = ref(item.path(1).asText());
            realmIndex.computeIfAbsent(office, ignored -> new ArrayList<>())
                    .add(new GraphEdge(realm, HEAD_OF_STATE, office, item.path(2).asText()));
        }
        var verified = new HashMap<String, JsonNode>();
        archive.path("verified_dates").fields().forEachRemaining(entry ->
                verified.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue()));
        for (JsonNode row : archive.path("history_terms")) {
            String id = row.path("id").asText();
            edges.add(new GraphEdge(ref(row.path("ruler").asText()), HOLDING, ref(row.path("position").asText()), id));
            JsonNode dates = verified.get(id.toLowerCase(Locale.ROOT));
            qualifiers.put(id, dates == null
                    ? Map.of(START, bounds(FlexibleDate.parse(row.path("start").asText())),
                            END, bounds(FlexibleDate.parse(row.path("end").asText())))
                    : datedQualifiers(dates));
        }
        store.addEdges(edges);
    }

    private static Map<GraphRelation, List<Days>> datedQualifiers(JsonNode period) {
        return Map.of(START, ranges(period.path("start")), END, ranges(period.path("end")));
    }

    private static List<Days> ranges(JsonNode dates) {
        var result = new ArrayList<Days>();
        for (JsonNode value : dates) {
            FlexibleDate date = recordedDate(value);
            if (date != null) result.add(days(date));
        }
        return List.copyOf(result);
    }

    private static List<Days> bounds(FlexibleDate date) {
        return date == null ? List.of() : List.of(days(date));
    }

    private static FlexibleDate recordedDate(JsonNode value) {
        int precision = value.path("precision").asInt();
        if (precision < 9 || !value.hasNonNull("time")) return null;
        return CalendarModelCodec.readTimeReporting(value.path("time").asText()
                + CalendarModelCodec.calendarMark(value.path("calendarmodel").asText())
                + CalendarModelCodec.precisionMark(precision), ignored -> {});
    }

    private static Days days(FlexibleDate date) {
        int year = date.getYear();
        int month = date.getMonth();
        int day = date.getDay();
        if (month == 0) return new Days(day(year, 1, 1, date.calendar()), day(year + 1, 1, 1, date.calendar()) - 1);
        if (day == 0) {
            long next = month == 12 ? day(year + 1, 1, 1, date.calendar())
                    : day(year, month + 1, 1, date.calendar());
            return new Days(day(year, month, 1, date.calendar()), next - 1);
        }
        long exact = day(year, month, day, date.calendar());
        return new Days(exact, exact);
    }

    private static long day(int year, int month, int day, FlexibleDate.Calendar calendar) {
        if (calendar == FlexibleDate.Calendar.GREGORIAN) {
            return LocalDate.of(year, month, day).getLong(JulianFields.JULIAN_DAY);
        }
        int shift = (14 - month) / 12;
        long adjustedYear = (long) year + 4800 - shift;
        int adjustedMonth = month + 12 * shift - 3;
        return day + (153 * adjustedMonth + 2) / 5 + 365 * adjustedYear + Math.floorDiv(adjustedYear, 4) - 32083;
    }

    public Map<String, String> knownLabels() {
        var result = new LinkedHashMap<String, String>();
        labels.forEach((ref, label) -> result.put(ref.id(), label));
        return Map.copyOf(result);
    }

    public String label(EntityRef ref) {
        if (ref == null) return "Realm unidentified";
        return labels.getOrDefault(ref, ref.id());
    }

    public String evidenceLabel(GraphEdge edge) {
        String target = edge.target() instanceof EntityRef ref ? label(ref) : dateLabels.getOrDefault(edge, "Date");
        return switch (edge.relation().relationId()) {
            case "P39" -> label(edge.source()) + " held " + target;
            case "P1906" -> label(edge.source()) + " names " + target + " as head-of-state office";
            case "P31" -> label(edge.source()) + " is an instance of " + target;
            case "P279" -> label(edge.source()) + " is a subclass of " + target;
            case "P361" -> label(edge.source()) + " is part of " + target;
            case "P1001" -> label(edge.source()) + " has jurisdiction over " + target;
            case "P17" -> label(edge.source()) + " names " + target + " as its country";
            case "P2389" -> label(edge.source()) + " directs " + target;
            case "P571" -> label(edge.source()) + " began · " + target;
            case "P576" -> label(edge.source()) + " ended · " + target;
            default -> label(edge.source()) + " → " + target;
        };
    }

    @Override public LocalGraphStore store() { return store; }
    @Override public List<GraphEdge> indexedIncoming(EntityRef office, GraphRelation relation) {
        return HEAD_OF_STATE.equals(relation) ? realmIndex.getOrDefault(office, List.of()) : List.of();
    }
    @Override public List<GraphEdge> dates(EntityRef item, GraphRelation relation) {
        return dateEdges.getOrDefault(item, Map.of()).getOrDefault(relation, List.of());
    }
    @Override public List<Days> qualifiers(GraphEdge statement, GraphRelation relation) {
        return qualifiers.getOrDefault(statement.provenanceId(), Map.of()).getOrDefault(relation, List.of());
    }
    @Override public Days date(GraphEdge statement) { return dates.get(statement); }
    private static EntityRef ref(String id) { return EntityRef.wikidata(id); }
    private static GraphRelation relation(String id) { return new GraphRelation(EntityRef.WIKIDATA, id); }
}
