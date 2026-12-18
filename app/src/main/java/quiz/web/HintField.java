package quiz.web;

import objectview.Viewable;
import objectview.field.FieldPath;
import quiz.QuizHints;

import java.util.List;

record HintField(FieldPath path, List<FieldPath> visible, boolean hideInstanceLinks) {
    ViewableView.Field render(ViewableJson renderer, String type, Viewable owner) {
        if (QuizHints.newValue(owner, path, visible, renderer::schema) == null) return null;
        var field = renderer.servedField(owner, path.dotted(), hideInstanceLinks);
        return field == null || "empty".equals(field.kind()) ? null
                : QuizGenerator.blurredIfNeeded(type, owner, path.dotted(), field);
    }
}
