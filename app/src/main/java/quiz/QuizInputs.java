package quiz;

import domain.DomainModel;
import objectview.Viewable;
import objectview.field.FieldPath;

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
