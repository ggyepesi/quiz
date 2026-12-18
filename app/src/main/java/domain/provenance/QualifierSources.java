package domain.provenance;

import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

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

        if (links.isEmpty()) return null;
        var parts = new ArrayList<LinkedTextSequence.Part>();
        parts.add(LinkedTextSequence.text(value.getDisplayName()));
        links.forEach((url, label) -> {
            parts.add(LinkedTextSequence.text(" · "));
            parts.add(LinkedTextSequence.link(label, url));
        });
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }
}
