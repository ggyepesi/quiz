package domain.config;

import canonical.StableKey;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Structural identity encoding for model key values. A value type's own
 * process-independent form wins. Inline values include their fields, references use
 * their identifier, and collections are order-independent and include every member.
 */
public final class StableIdentity {

    private StableIdentity() {}

    public static String of(Object value) {
        if (value == null) return "";
        if (value instanceof aux.StableValue stable) {
            return safe(stable.stableForm());
        }
        if (value instanceof WikidataDynamicObject object && object.isValueObject()) {
            return inline(object);
        }
        if (value instanceof Viewable viewable) {
            return safe(viewable.getIdentifier());
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream()
                    .map(StableIdentity::of)
                    .sorted()
                    .collect(Collectors.joining(",", "[", "]"));
        }
        return value.toString();
    }

    private static String inline(WikidataDynamicObject object) {
        List<String> contents = new ArrayList<>();
        contents.add(object.typeKey());
        object.dynamicFields().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(field -> {
                    contents.add(field.getKey());
                    contents.add(inlineField(field.getValue()));
                });
        // Keep the existing caption order while using the fields to distinguish values.
        return object.getDisplayName() + "\u0000" + StableKey.encode(contents);
    }

    private static String inlineField(Object value) {
        if (value instanceof Viewable reference
                && !(value instanceof WikidataDynamicObject object && object.isValueObject())) {
            return StableKey.encode(List.of(safe(reference.identityTypeName()), safe(reference.getIdentifier())));
        }
        if (value instanceof Collection<?> values) {
            return StableKey.encode(values.stream().map(StableIdentity::inlineField).sorted().toList());
        }
        if (value instanceof Map<?, ?> entries) {
            return StableKey.encode(entries.entrySet().stream()
                    .map(entry -> StableKey.encode(List.of(inlineField(entry.getKey()), inlineField(entry.getValue()))))
                    .sorted().toList());
        }
        return of(value);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
