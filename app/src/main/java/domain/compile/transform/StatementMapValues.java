package domain.compile.transform;

import domain.config.StatementMapFields;
import domain.runtime.WikidataDynamicObject;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Installs the two keyed views of one qualified relationship. */
public final class StatementMapValues {
    private StatementMapValues() { }

    public static void put(StatementMapFields maps, WikidataDynamicObject subject,
            WikidataDynamicObject object, WikidataDynamicObject details) {
        put(subject, maps.subject().fieldName(), object, details);
        maps.localObjectMap().ifPresent(end -> put(object, end.fieldName(), subject, details));
    }

    /** Finalization removes incomplete statement records from both maps. */
    public static void unlink(Collection<WikidataDynamicObject> pool, Collection<WikidataDynamicObject> removed) {
        for (var owner : pool) {
            for (var field : new java.util.ArrayList<>(owner.dynamicFields().entrySet())) {
                if (!(field.getValue() instanceof Map<?, ?> entries)
                        || entries.keySet().stream().noneMatch(WikidataDynamicObject.class::isInstance)) continue;
                var kept = new LinkedHashMap<>(entries);
                kept.values().removeIf(removed::contains);
                if (kept.isEmpty()) owner.remove(field.getKey());
                else if (kept.size() != entries.size()) owner.put(field.getKey(), kept);
            }
        }
    }

    private static void put(WikidataDynamicObject owner, String field,
            WikidataDynamicObject key, WikidataDynamicObject details) {
        var entries = new LinkedHashMap<Object, Object>();
        if (owner.get(field) instanceof Map<?, ?> existing) entries.putAll(existing);
        entries.put(key, details);
        owner.put(field, entries);
    }
}
