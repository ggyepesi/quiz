package domain.build;

import objectview.Viewable;
import objectview.field.FieldRef;
import objectview.field.FieldSet;
import objectview.media.MediaValue;
import objectview.media.MediaValueData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Changes to instance cards between the loaded and staged results of a run. */
public record GenerationChanges(List<Viewable> added, List<Viewable> removed, List<Values> changed) {

    public record Values(Viewable instance, String field, String before, String after) { }

    public GenerationChanges {
        added = List.copyOf(added);
        removed = List.copyOf(removed);
        changed = List.copyOf(changed);
    }

    public static GenerationChanges between(GenerationRun loaded, GenerationRun staged) {
        return between(loaded.instances(), staged.instances());
    }

    public static GenerationChanges between(List<? extends Viewable> loaded, List<? extends Viewable> staged) {
        var old = new LinkedHashMap<GenerationRuns.InstanceIdentity, Viewable>();
        loaded.forEach(card -> old.put(GenerationRuns.InstanceIdentity.of(card), card));
        var added = new ArrayList<Viewable>();
        var changed = new ArrayList<Values>();
        var path = path();
        for (var card : staged) {
            var before = old.remove(GenerationRuns.InstanceIdentity.of(card));
            if (before == null) {
                added.add(card);
                continue;
            }
            if (!Objects.equals(before.getDisplayName(), card.getDisplayName())) {
                changed.add(new Values(card, "Display name", before.getDisplayName(), card.getDisplayName()));
            }
            if (!before.directClassNames().equals(card.directClassNames())) {
                changed.add(new Values(card, "Classes", classNames(before), classNames(card)));
            }
            var oldFields = FieldSet.of(before);
            var newFields = FieldSet.of(card);
            var fields = fieldsOf(oldFields);
            fields.putAll(fieldsOf(newFields));
            for (var field : fields.values()) {
                var previous = oldFields.readStored(field.name());
                var next = newFields.readStored(field.name());
                boolean details = field.embedded();
                if (!Objects.equals(key(previous, details, path), key(next, details, path))) {
                    changed.add(new Values(card, field.name(), describe(previous, details, path),
                            describe(next, details, path)));
                }
            }
        }
        return new GenerationChanges(added, new ArrayList<>(old.values()), changed);
    }

    public String summary() {
        if (added.isEmpty() && removed.isEmpty() && changed.isEmpty()) {
            return "No displayed instance or field values changed.";
        }
        long updated = changed.stream().map(Values::instance)
                .map(GenerationRuns.InstanceIdentity::of).distinct().count();
        return added.size() + " added, " + removed.size() + " removed, " + updated
                + " updated (" + changed.size() + (changed.size() == 1 ? " change)." : " changes).");
    }

    public List<String> byClass() {
        var counts = new java.util.TreeMap<String, int[]>();
        added.forEach(card -> counts.computeIfAbsent(card.typeName(), ignored -> new int[3])[0]++);
        removed.forEach(card -> counts.computeIfAbsent(card.typeName(), ignored -> new int[3])[1]++);
        changed.stream().map(Values::instance).map(GenerationRuns.InstanceIdentity::of).distinct()
                .forEach(card -> counts.computeIfAbsent(card.type(), ignored -> new int[3])[2]++);
        return counts.entrySet().stream().map(entry -> {
            int[] count = entry.getValue();
            return entry.getKey() + " — " + count[0] + " added, " + count[1] + " removed, " + count[2] + " updated";
        }).toList();
    }

    private static String classNames(Viewable card) {
        return card.directClassNames().stream().sorted().collect(Collectors.joining(", "));
    }

    private static Map<String, FieldRef> fieldsOf(FieldSet fields) {
        var result = new LinkedHashMap<String, FieldRef>();
        fields.fields().stream().filter(field -> !field.structural() && !field.role().renderedInHeader())
                .forEach(field -> result.put(field.name(), field));
        return result;
    }

    private static Set<Viewable> path() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static Object key(Object value, boolean details, Set<Viewable> path) {
        if (value instanceof MediaValue media) {
            return new MediaValueData(media.mediaLabel(), media.mediaUrl(), media.mediaSvg());
        }
        if (value instanceof Viewable card) {
            var identity = GenerationRuns.InstanceIdentity.of(card);
            if (!includeFields(card, details) || !path.add(card)) return identity;
            try {
                var fields = FieldSet.of(card);
                var values = new LinkedHashMap<String, Object>();
                for (var field : fieldsOf(fields).values()) {
                    var item = key(fields.readStored(field.name()), field.embedded(), path);
                    if (item != null) values.put(field.name(), item);
                }
                return new Detail(identity, card.getDisplayName(), values);
            } finally {
                path.remove(card);
            }
        }
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) return null;
            var entries = new LinkedHashMap<>();
            map.forEach((k, v) -> entries.put(key(k, false, path), key(v, true, path)));
            return entries;
        }
        if (value instanceof Collection<?> values) {
            return values.isEmpty() ? null : values.stream().map(item -> key(item, details, path)).toList();
        }
        if (value instanceof CharSequence text) return text.toString().isBlank() ? null : text.toString();
        return value;
    }

    private record Detail(GenerationRuns.InstanceIdentity identity, String name, Map<String, Object> values) { }

    private static boolean includeFields(Viewable card, boolean details) {
        return !card.navigationOnly() && (details || card.isPart());
    }

    private static String describe(Object value, boolean details, Set<Viewable> path) {
        if (value instanceof MediaValue media) {
            String url = media.mediaUrl();
            if (url.startsWith("data:")) return media.mediaLabel() + " (embedded image)";
            return media.mediaLabel().isBlank() ? url : media.mediaLabel() + "\n" + url;
        }
        if (value instanceof Viewable card) {
            String name = card.getDisplayName();
            if (!includeFields(card, details) || !path.add(card)) return name;
            try {
                var fields = FieldSet.of(card);
                var values = new ArrayList<String>();
                for (var field : fieldsOf(fields).values()) {
                    var item = fields.readStored(field.name());
                    if (item != null) {
                        values.add(field.name() + " = " + describe(item, field.embedded(), path));
                    }
                }
                return values.isEmpty() ? name : name + " [" + String.join(", ", values) + "]";
            } finally {
                path.remove(card);
            }
        }
        if (value instanceof Map<?, ?> map) {
            return map.isEmpty() ? "Empty" : map.entrySet().stream()
                    .map(entry -> describe(entry.getKey(), false, path) + " → "
                            + describe(entry.getValue(), true, path))
                    .collect(Collectors.joining("\n"));
        }
        if (value instanceof Collection<?> values) {
            return values.isEmpty() ? "Empty" : values.stream().map(item -> describe(item, details, path))
                    .collect(Collectors.joining("\n"));
        }
        return value == null || value.toString().isBlank() ? "Empty" : value.toString();
    }
}
