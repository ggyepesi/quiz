package quiz;

import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.field.FieldSchema;
import objectview.field.ValuePresence;

import java.lang.reflect.Array;
import java.util.Collection;
import java.util.Iterator;
import java.util.Objects;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Hints use values which the round has not shown or asked the player to supply. */
public final class QuizHints {
    private QuizHints() { }

    public record Clue<T>(T field, boolean example) { }

    public static boolean overlaps(FieldPath hint, Collection<FieldPath> paths) {
        return hint != null && paths.stream().anyMatch(path -> hint.startsWith(path) || path.startsWith(hint));
    }

    public static Object newValue(Viewable owner, FieldPath hint, Collection<FieldPath> visible,
            Function<Viewable, FieldSchema> schemas) {
        if (owner == null || hint == null || hint.isRoot()) return null;
        Object value = FieldAccess.getPathValues(owner, hint, schemas);
        if (!ValuePresence.isPresent(value)) return null;
        var shown = visible.stream().map(path -> FieldAccess.getPathValues(owner, path, schemas))
                .flatMap(QuizHints::values).toList();
        return values(value).anyMatch(clue -> shown.stream().noneMatch(clue::equals)) ? value : null;
    }

    private static Stream<Object> values(Object value) {
        if (value instanceof Collection<?> items) return items.stream().flatMap(QuizHints::values);
        if (value instanceof Map<?, ?> map) return values(map.values());
        if (value != null && value.getClass().isArray()) {
            return IntStream.range(0, Array.getLength(value)).mapToObj(index -> Array.get(value, index))
                    .flatMap(QuizHints::values);
        }
        return ValuePresence.isPresent(value) ? Stream.of(value) : Stream.empty();
    }

    /** A common value describes the whole question. A missing or different value on
     * another valid source makes the first usable value an example instead. */
    public static <T> Clue<T> choose(Iterator<T> candidates, Function<T, ?> value) {
        T first = null;
        boolean example = false;
        boolean missing = false;
        while (candidates.hasNext()) {
            T next = candidates.next();
            if (next == null) {
                missing = true;
            } else if (first == null) {
                first = next;
            } else if (!Objects.deepEquals(value.apply(first), value.apply(next))) {
                example = true;
            }
        }
        return first == null ? null : new Clue<>(first, example || missing);
    }
}
