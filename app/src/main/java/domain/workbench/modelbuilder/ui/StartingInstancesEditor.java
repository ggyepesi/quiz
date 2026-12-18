package domain.workbench.modelbuilder.ui;

import domain.config.FieldSourceMapping.StartingSubject;
import domain.workbench.ui.SimpleDocumentListener;
import wikidata.ui.WikidataLabels;
import wikidata.ui.WikidataLinks;

import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Edits the types kept for all starting instances, or for each selected instance. */
final class StartingInstancesEditor extends JPanel {
    private final JCheckBox restricted = new JCheckBox("Use only these starting instances");
    private final JCheckBox includeSubclasses = new JCheckBox("Include subclasses of these types");
    private final JTextField subjectIds = new JTextField();
    private final JTextField typeIds = new JTextField();
    private final JTextField excludedTypeIds = new JTextField();
    private final JLabel typeCaption = new JLabel();
    private final WikidataIdListEditor subjects;
    private final WikidataIdListEditor types = new WikidataIdListEditor(typeIds, WikidataIdListEditor.Kind.QID);
    private final WikidataIdListEditor excludedTypes =
            new WikidataIdListEditor(excludedTypeIds, WikidataIdListEditor.Kind.QID);
    // Null key is the common filter used when there is no restriction on the starting instances.
    private final Map<String, String> typeDrafts = new LinkedHashMap<>();
    private boolean loadingTypes;

    StartingInstancesEditor(Function<String, String> resolveName) {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        subjects = new WikidataIdListEditor(subjectIds, WikidataIdListEditor.Kind.QID, resolveName);
        subjects.setName("field.source.startingSubjects");
        types.setName("field.source.relatedTypes");
        includeSubclasses.setName("field.source.includeRelatedSubclasses");
        includeSubclasses.setToolTipText("Match current Wikidata type statements, including subclasses.");
        excludedTypes.setName("field.source.excludedRelatedTypes");
        for (var row : List.of(restricted, subjects, typeCaption, types, includeSubclasses,
                new JLabel("Exclude instances of"), excludedTypes)) {
            row.setAlignmentX(LEFT_ALIGNMENT);
            add(row);
        }
        restricted.addActionListener(event -> refreshFilter());
        subjects.idList().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) refreshFilter();
        });
        subjects.removeButton().addActionListener(event -> typeDrafts.remove(selectedSubject()));
        typeIds.getDocument().addDocumentListener(SimpleDocumentListener.of(() -> {
            if (!loadingTypes) typeDrafts.put(selectedSubject(), typeIds.getText());
        }));
        refreshFilter();
    }

    void edit(Map<String, StartingSubject> saved, Iterable<String> commonTypes,
            boolean includeRelatedSubclasses, Iterable<String> excluded) {
        typeDrafts.clear();
        typeDrafts.put(null, String.join(" ", commonTypes));
        var labels = new LinkedHashMap<String, String>();
        if (saved != null) saved.forEach((qid, subject) -> {
            labels.put(qid, subject.label());
            typeDrafts.put(qid, String.join(" ", subject.allowedTypeQids()));
        });
        WikidataLabels.seed(labels);
        restricted.setSelected(saved != null);
        includeSubclasses.setSelected(includeRelatedSubclasses);
        excludedTypeIds.setText(String.join(" ", excluded));
        excludedTypes.draftField().setText("");
        subjectIds.setText(saved == null ? "" : String.join(" ", saved.keySet()));
        subjects.draftField().setText("");
        subjects.idList().setSelectedIndex(0);
        refreshFilter();
    }

    Map<String, StartingSubject> selectedSubjects(Map<String, String> labels) {
        if (!restricted.isSelected()) return null;
        var result = new LinkedHashMap<String, StartingSubject>();
        subjects.shownIds().forEach(qid ->
                result.put(qid, new StartingSubject(labels.getOrDefault(qid, ""), typesFor(qid))));
        return result;
    }

    boolean isRestricted() {
        return restricted.isSelected();
    }

    boolean includesSubclasses() { return includeSubclasses.isSelected(); }
    void showTypeOrder(boolean ordered) { types.showOrderControls(ordered); }
    List<String> excludedTypes() { return excludedTypes.shownIds(); }

    List<String> commonTypes() {
        return restricted.isSelected() ? List.of() : typesFor(null);
    }

    void addCommonTypes(List<String> discovered) {
        if (isRestricted()) return;
        var merged = new java.util.LinkedHashSet<>(commonTypes());
        discovered.stream().filter(wikidata.WikidataIds::isQid).forEach(merged::add);
        typeIds.setText(String.join(" ", merged));
    }

    private List<String> typesFor(String qid) {
        String text = typeDrafts.getOrDefault(qid, "");
        return text.isBlank() ? List.of() : List.of(text.strip().split("\\s+"));
    }

    private String selectedSubject() {
        return restricted.isSelected() ? subjects.idList().getSelectedValue() : null;
    }

    private void refreshFilter() {
        boolean scoped = restricted.isSelected();
        String qid = selectedSubject();
        subjects.setVisible(scoped);
        typeCaption.setText(qid == null ? "Keep instances of" : "Keep instances of — " + WikidataLinks.labelledPlain(qid));
        typeCaption.setToolTipText("Leave the list empty to keep all types.");
        typeCaption.setVisible(!scoped || qid != null);
        types.setVisible(typeCaption.isVisible());
        loadingTypes = true;
        try {
            typeIds.setText(typeDrafts.getOrDefault(qid, ""));
            types.draftField().setText("");
        } finally {
            loadingTypes = false;
        }
        revalidate();
    }
}
