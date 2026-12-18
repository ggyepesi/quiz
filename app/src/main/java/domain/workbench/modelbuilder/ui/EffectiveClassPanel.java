package domain.workbench.modelbuilder.ui;

import domain.workbench.advisor.EffectiveClassExplanation;
import domain.workbench.advisor.EffectiveClassExplanations;
import domain.workbench.advisor.EffectiveFieldExplanation;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;

import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Font;
import java.util.List;

/** Read-only explanation tab for the currently selected class or field. */
final class EffectiveClassPanel extends JPanel {
    private final JEditorPane body = new JEditorPane("text/html", "");

    EffectiveClassPanel() {
        super(new BorderLayout());
        body.setEditable(false);
        body.setOpaque(false);
        Font font = UIManager.getFont("Label.font");
        if (font != null) {
            body.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
            body.setFont(font);
        }
        add(new JScrollPane(body), BorderLayout.CENTER);
        clear();
    }

    void showClass(GeneratedProjectModel project, GeneratedClassModel clazz) {
        if (clazz == null) { clear(); return; }
        body.setText(classHtml(EffectiveClassExplanations.explain(project, clazz)));
        body.setCaretPosition(0);
    }

    void showField(GeneratedProjectModel project, GeneratedClassModel owner,
                   GeneratedFieldModel field, List<String> appliedSettings) {
        if (owner == null || field == null) { clear(); return; }
        var selected = EffectiveClassExplanations.explainField(project, owner, field);
        body.setText(fieldHtml(owner.className() + "." + field.name(), selected, appliedSettings));
        body.setCaretPosition(0);
    }

    /** The explanation as the reader sees it, without markup. */
    String plainText() {
        try {
            var document = body.getDocument();
            return document.getText(0, document.getLength());
        } catch (javax.swing.text.BadLocationException impossible) {
            return "";
        }
    }

    void clear() {
        body.setText("<html><body style='margin:8px'>Select a class or field to explain it.</body></html>");
        body.setCaretPosition(0);
    }

    private static String fieldHtml(String fieldName, EffectiveFieldExplanation value, List<String> appliedSettings) {
        StringBuilder out = new StringBuilder("<html><body style='margin:8px'><h2>Field: ")
                .append(esc(fieldName)).append("</h2>");
        if (value.available()) {
            row(out, "Value", value.valueShape());
            row(out, "Source", value.source());
            row(out, "Target", value.target());
            row(out, "Role", value.role());
        } else {
            row(out, "Unavailable", value.unavailableReason());
        }
        for (String section : appliedSettings) {
            out.append("<p>").append(esc(section).replace("\n", "<br>")).append("</p>");
        }
        return out.append("</body></html>").toString();
    }

    private static String classHtml(EffectiveClassExplanation value) {
        StringBuilder out = new StringBuilder("<html><body style='margin:8px'>");
        if (!value.available()) {
            out.append("<h2>Effective class</h2><b>Unavailable:</b> ")
                    .append(esc(value.unavailableReason()));
            return out.append("</body></html>").toString();
        }
        out.append("<h2>Effective class: ").append(esc(value.className())).append("</h2>");
        row(out, "Declaration", value.declaration());
        // The three stages, named and in order: what is produced, what groups it, what
        // combines the rest. A reader who saw only the first two could not tell whether
        // Nobel's laureates are unioned or one of them is thrown away.
        row(out, "1 · Produced from", value.instances());
        out.append("<h3>Fields</h3><ul>");
        if (value.hasParts()) {
            // A reified statement is one fact with things said about it. Listing the
            // six as peers hides that two of them ARE the statement, and that only
            // some of the rest tell one statement from another that looks the same.
            section(out, "It is the statement",
                    value.fields(EffectiveClassExplanation.Part.SUBJECT),
                    value.fields(EffectiveClassExplanation.Part.VALUE));
            section(out, "Which one it is",
                    value.fields(EffectiveClassExplanation.Part.DISTINGUISHING));
            section(out, "Said about it",
                    value.fields(EffectiveClassExplanation.Part.DESCRIBING));
        } else {
            for (var field : value.fields()) {
                out.append("<li>").append(esc(field.name())).append(" — ")
                        .append(esc(field.type())).append(" · ")
                        .append(esc(field.origin())).append("</li>");
            }
            if (value.fields().isEmpty()) out.append("<li>none</li>");
        }
        out.append("</ul>");
        out.append("<h3>2 · Grouped by</h3><ul><li>")
                .append(value.identity().isBlank()
                        ? "<i>nothing chosen yet — a domain must settle this before it "
                                + "can generate</i>"
                        : esc(value.identity()))
                .append("</li></ul>");
        if (!value.reduction().isBlank()) {
            out.append("<h3>3 · When two share that</h3><ul><li>")
                    .append(esc(value.reduction())).append("</li>");
        } else {
            out.append("<ul>");
        }
        out.append("</ul><h3>Used by</h3><ul>");
        // Three states, not two. Nobody has looked yet is not the same as looked and
        // found nothing, and rendering them alike would report a finding never made.
        if (value.uses().isEmpty()) {
            out.append("<li><i>not yet worked out — which fields and rules refer to "
                    + "this class is not computed here</i></li>");
        } else if (value.uses().get().isEmpty()) {
            out.append("<li>nothing in this project refers to it</li>");
        } else {
            for (String use : value.uses().get()) {
                out.append("<li>").append(esc(use)).append("</li>");
            }
        }
        return out.append("</ul></body></html>").toString();
    }

    @SafeVarargs
    private static void section(StringBuilder out, String title,
            java.util.List<EffectiveClassExplanation.Field>... groups) {
        java.util.List<EffectiveClassExplanation.Field> all = new java.util.ArrayList<>();
        for (var group : groups) all.addAll(group);
        if (all.isEmpty()) return;
        out.append("<li><b>").append(title).append("</b><ul>");
        for (var field : all) {
            // What fills it comes first: a reader asking about a field wants the
            // property, not where the declaration happens to live.
            out.append("<li>").append(esc(field.name()));
            if (!field.filledBy().isBlank()) {
                out.append(" ← ").append(esc(field.filledBy()));
            }
            out.append(" <i>(").append(esc(field.type()));
            if (!field.origin().isBlank()) out.append(", ").append(esc(field.origin()));
            out.append(")</i></li>");
        }
        out.append("</ul></li>");
    }

    private static void row(StringBuilder out, String label, String value) {
        out.append("<b>").append(label).append(":</b> ")
                .append(esc(value)).append("<br>");
    }

    private static String esc(String value) {
        return value == null ? "" : value.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }
}
