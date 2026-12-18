package quiz.web;

import objectview.field.FieldPath;
import quiz.QuizCategories;
import quiz.QuizHints;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class CategoryQuizGenerator {
    private CategoryQuizGenerator() { }

    static Quiz generate(ViewableJson renderer, ViewableStore.Address address, List<QuizCategories.Category> categories,
            List<FieldPath> paths, int count, HintField hint, boolean hideQueryLinks) {
        List<String> fields = QuizGenerator.withoutCoveredParents(paths.stream().map(FieldPath::dotted).toList());
        var choices = categories.stream().map(category -> new Quiz.Choice(category.group().getFullName(),
                category.group().getName(), null, null)).toList();
        Map<List<ViewableView.Field>, List<Match>> byPrompt = new LinkedHashMap<>();
        for (var category : categories) {
            for (var member : category.members()) {
                var prompt = fields.stream().map(path -> {
                    var value = renderer.servedField(member, path, hideQueryLinks);
                    return value == null ? null : QuizGenerator.blurredIfNeeded(address.toString(), member, path, value);
                }).filter(Objects::nonNull).toList();
                if (!prompt.isEmpty()) byPrompt.computeIfAbsent(prompt, ignored -> new ArrayList<>())
                        .add(new Match(category.group().getFullName(),
                                hint == null ? null : hint.render(renderer, address.toString(), member)));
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
