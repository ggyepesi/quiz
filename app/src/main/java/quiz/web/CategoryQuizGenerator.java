package quiz.web;

import objectview.field.FieldPath;
import quiz.QuizCategories;
import quiz.QuizHints;
import quiz.QuizInputs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class CategoryQuizGenerator {
    private CategoryQuizGenerator() { }

    static Quiz generate(ViewableJson renderer, ViewableStore.Address address, List<QuizCategories.Category> categories,
            List<FieldPath> paths, int count, HintField hint, boolean hideQueryLinks, Map<String, Integer> promptLimits) {
        List<String> fields = QuizInputs.withoutCoveredParents(paths.stream().map(FieldPath::dotted).toList());
        var choices = categories.stream().map(category -> new Quiz.Choice(category.group().getFullName(),
                category.group().getName(), null, null)).toList();
        var sample = categories.stream().flatMap(category -> category.members().stream()).findFirst().orElse(null);
        var clueFields = QuizPrompt.of(renderer, sample, fields, List.of(), promptLimits, hideQueryLinks, null);
        Map<List<ViewableView.Field>, List<Match>> byPrompt = new LinkedHashMap<>();
        for (var category : categories) {
            for (var member : category.members()) {
                var display = clueFields.render(renderer, address.toString(), member);
                if (display != null && !display.fields().isEmpty()) {
                    byPrompt.computeIfAbsent(display.fields(), ignored -> new ArrayList<>())
                        .add(new Match(category.group().getFullName(),
                                hint == null ? null : hint.render(renderer, address.toString(), member)));
                }
            }
        }
        var entries = new ArrayList<>(byPrompt.entrySet());
        Collections.shuffle(entries);
        var questions = entries.stream().limit(count).map(entry -> {
            var matches = entry.getValue();
            var correct = new LinkedHashSet<>(matches.stream().map(Match::category).toList());
            var clue = QuizHints.choose(matches.stream().map(Match::hint).iterator(),
                    java.util.function.Function.identity());
            return new Quiz.Question(entry.getKey(), null, correct.iterator().next(), null, clue, List.copyOf(correct), null);
        }).toList();
        return new Quiz(address.toString(), String.join(", ", fields), "category", questions, choices);
    }

    private record Match(String category, ViewableView.Field hint) { }
}
