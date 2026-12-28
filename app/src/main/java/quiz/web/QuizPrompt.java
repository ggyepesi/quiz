package quiz.web;

import objectview.Viewable;
import objectview.field.FieldPath;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Renders the selected clues before the quiz indexes questions and answers. */
record QuizPrompt(List<String> paths, Set<String> selected, Set<String> collectionPaths,
                  Map<String, Integer> limits, boolean hideLinks, String mapField) {
    record Display(List<ViewableView.Field> fields, int mapIndex) { }

    static QuizPrompt of(ViewableJson renderer, Viewable sample, List<String> paths, List<String> answers,
                         Map<String, Integer> limits, boolean hideLinks, String mapField) {
        var selected = java.util.stream.Stream.concat(paths.stream(), answers.stream()).collect(Collectors.toSet());
        var collections = paths.stream().filter(path -> renderer.quizCollectionPath(sample, FieldPath.parse(path)))
                .collect(Collectors.toSet());
        return new QuizPrompt(paths, selected, collections, limits, hideLinks, mapField);
    }

    Display render(ViewableJson renderer, String type, Viewable owner) {
        var fields = new ArrayList<ViewableView.Field>();
        int mapIndex = 0;
        for (String path : paths) {
            if (path.equals(mapField)) {
                mapIndex = fields.size();
                continue;
            }
            var field = QuizGenerator.imageField(renderer, type, owner, path, selected, hideLinks);
            if (field == null || "empty".equals(field.kind())) {
                if (collectionPaths.contains(path)) return null;
                continue;
            }
            Integer max = limits.get(path);
            fields.add(max == null ? field : field.withMaxItems(max));
        }
        return new Display(List.copyOf(fields), mapIndex);
    }
}
