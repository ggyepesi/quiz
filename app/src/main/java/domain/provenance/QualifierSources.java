package domain.provenance;

import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.StatementFieldSemantics;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Evidence associating a source with one qualifier value on a statement record. */
public final class QualifierSources {
    private QualifierSources() { }

    /** A non-Wikidata assertion associates a qualifier value with one of the record's
     * saved population sources. Wikidata already stores that association in its statements. */
    public record Assertion(String property, String value, String sourceId) { }

    /** The qualifier label and its source links, used only while rendering that value. */
    public static LinkedTextSequence linkedLabel(Viewable owner, String property, Object qualifier) {
        if (!(owner instanceof WikidataDynamicObject record) || !(qualifier instanceof Viewable value)) {
            return null;
        }
        String id = java.util.Objects.toString(value.getIdentifier(), "");
        var links = sources(record, property, id);
        if (links.isEmpty()) return null;

        var parts = new ArrayList<LinkedTextSequence.Part>();
        parts.add(LinkedTextSequence.text(value.getDisplayName()));
        links.forEach((url, label) -> {
            parts.add(LinkedTextSequence.text(" · "));
            parts.add(LinkedTextSequence.link(label, url));
        });
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }

    /** Convert item-valued inputs to declared text after their labels and statement evidence are available. */
    public static void projectItemLabels(GeneratedProjectModel model, Collection<WikidataDynamicObject> pool) {
        Map<String, List<GeneratedFieldModel>> fields = new LinkedHashMap<>();
        for (var type : model.classes()) {
            var labelled = type.effectiveFields(model).stream()
                    .filter(field -> StatementFieldSemantics.readsQualifierItemLabels(type, field)).toList();
            if (!labelled.isEmpty()) fields.put(type.className(), labelled);
        }
        if (fields.isEmpty()) return;
        for (var record : WikidataObjectGraph.reachable(pool)) {
            for (String type : record.directClassNames()) {
                for (var field : fields.getOrDefault(type, List.of())) {
                    projectItemLabels(record, field.name(), field.mapping().qualifierPid());
                }
            }
        }
    }

    public static void projectItemLabels(WikidataDynamicObject record, String field, String property) {
        Object raw = record.get(field);
        if (raw == null) return;
        var items = raw instanceof Collection<?> values ? values : List.of(raw);
        if (items.stream().noneMatch(Viewable.class::isInstance)) return;
        var labels = new LinkedHashSet<String>();
        var evidence = new ArrayList<CitedText>();
        for (Object item : items) {
            if (item instanceof String text) {
                labels.add(text);
            } else if (item instanceof Viewable value) {
                String label = value.getDisplayName();
                if (label == null || label.isBlank()) continue;
                labels.add(label);
                String id = value.getIdentifier();
                if (!WikidataIds.isQid(id)) continue;
                evidence.add(new CitedText(label, "Wikidata item " + id, "https://www.wikidata.org/wiki/" + id, ""));
                sources(record, property, id).forEach((url, name) -> evidence.add(new CitedText(label, name, url, "")));
            }
        }
        record.put(field, new ArrayList<>(labels));
        record.mergeCitedText(Map.of(field, evidence));
    }

    private static Map<String, String> sources(WikidataDynamicObject record, String property, String id) {
        var links = new LinkedHashMap<String, String>();
        for (var statement : record.wikidataStatementSources()) {
            if (statement.qualifiers().getOrDefault(property, List.of()).contains(id)
                    && !statement.statementUrl().isBlank()) {
                links.putIfAbsent(statement.statementUrl(), "Wikidata");
            }
        }
        var assertedBy = record.qualifierSources().stream()
                .filter(assertion -> property.equals(assertion.property()) && id.equals(assertion.value()))
                .map(Assertion::sourceId).collect(java.util.stream.Collectors.toSet());
        for (var source : record.populationSources()) {
            if (assertedBy.contains(source.id()) && !source.url().isBlank()) {
                links.putIfAbsent(source.url(), source.provenance());
            }
        }

        return links;
    }
}
