package quiz;

import domain.DomainModel;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldKind;
import objectview.field.FieldRole;
import objectview.plan.TypeShape;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Class eligibility and field selection shared by quiz configuration and play. */
public final class QuizInputs {
    private QuizInputs() { }

    public record QuizClass(String name, int instances) {
        @Override public String toString() {
            return name + "  (" + instances + " instance"
                    + (instances == 1 ? "" : "s") + ")";
        }
    }

    public static List<QuizClass> classes(DomainModel domain) {
        if (domain == null) return List.of();
        // Count eligible classes in one pass over the loaded domain, including membership
        // inherited by an instance, without counting a multi-stamped instance twice.
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String name : domain.quizInputTypes()) {
            if (name != null && !name.isBlank()) counts.putIfAbsent(name, 0);
        }
        Map<String, List<String>> ancestry = new LinkedHashMap<>();
        for (Viewable instance : domain.instances()) {
            Set<String> classes = domain.directClasses(instance);
            if (classes.size() == 1) {
                classMembership(domain, ancestry, counts.keySet(), classes.iterator().next())
                        .forEach(name -> counts.computeIfPresent(name, (key, count) -> count + 1));
            } else if (!classes.isEmpty()) {
                Set<String> inherited = new HashSet<>();
                classes.forEach(name -> inherited.addAll(
                        classMembership(domain, ancestry, counts.keySet(), name)));
                inherited.forEach(name -> counts.computeIfPresent(name, (key, count) -> count + 1));
            }
        }
        return counts.entrySet().stream()
                .filter(entry -> entry.getValue() > 0)
                .map(entry -> new QuizClass(entry.getKey(), entry.getValue())).toList();
    }

    private static List<String> classMembership(DomainModel domain,
            Map<String, List<String>> cache, Set<String> types, String type) {
        return cache.computeIfAbsent(type, name -> types.stream()
                .filter(candidate -> domain.isSubclassOf(name, candidate)).toList());
    }

    public static boolean offersField(FieldRef field) {
        return field != null && !field.structural()
                && field.role() != FieldRole.PROVENANCE && field.role() != FieldRole.IDENTITY;
    }

    /** A path can produce several values if any of its steps is a collection. */
    public static boolean collectionPath(TypeShape shape, FieldPath path) {
        for (String name : path.segments()) {
            if (shape == null) return false;
            var field = shape.fields().stream().filter(ref -> ref.name().equals(name)).findFirst().orElse(null);
            if (field == null) return false;
            if (field.collection() || field.kind() == FieldKind.COLLECTION) return true;
            shape = shape.nested(field);
        }
        return false;
    }

    /** A selected child supplies the content instead of the standalone parent caption. */
    public static List<String> withoutCoveredParents(List<String> fields) {
        if (fields == null) return List.of();
        return fields.stream().filter(field -> fields.stream().noneMatch(
                other -> other.startsWith(field + "."))).toList();
    }

    public record ConnectionField(FieldPath path, String label, FieldRef field) { }

    /** Offer the parts of embedded records alongside the card's ordinary fields. */
    public static List<ConnectionField> connectionFields(TypeShape shape) {
        if (shape == null) return List.of();
        var choices = new java.util.ArrayList<ConnectionField>();
        for (var field : shape.fields()) {
            if (!offersField(field)) continue;
            var path = FieldPath.of(field.name());
            choices.add(new ConnectionField(path, field.label(), field));
            var nested = field.embedded() || field.opensWithOwner() || !field.mapKeyType().isBlank()
                    ? shape.nested(field) : null;
            if (nested == null) continue;
            for (var child : nested.fields()) {
                if (!offersField(child)) continue;
                choices.add(new ConnectionField(path.append(child.name()), field.label() + " → " + child.label(), child));
            }
        }
        return List.copyOf(choices);
    }

    /** A configuration view of the same schema with technical rows hidden at every level. */
    public static TypeShape fieldChoices(TypeShape shape) {
        if (shape == null) return null;
        return new TypeShape() {
            @Override public List<FieldRef> fields() {
                return shape.fields().stream()
                        .map(field -> offersField(field) ? field : FieldRef.withStructural(field, true)).toList();
            }

            @Override public TypeShape nested(FieldRef field) {
                return offersField(field) ? fieldChoices(shape.nested(field)) : null;
            }

            @Override public java.lang.reflect.Field javaField(FieldRef field) { return shape.javaField(field); }
            @Override public String typeName() { return shape.typeName(); }
        };
    }

    public static String disjointFieldProblem(
            Collection<FieldPath> questionFields,
            Collection<FieldPath> answerFields) {
        if (questionFields == null || answerFields == null) return null;
        LinkedHashSet<FieldPath> overlaps = new LinkedHashSet<>(questionFields);
        overlaps.retainAll(new LinkedHashSet<>(answerFields));
        if (overlaps.isEmpty()) return null;
        String fields = overlaps.stream().map(FieldPath::dotted)
                .collect(java.util.stream.Collectors.joining(", "));
        return "Question and answer fields must be disjoint. Used on both sides: "
                + fields + ".";
    }
}
