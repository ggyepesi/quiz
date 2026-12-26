package domain.workbench.modelbuilder.ui;

import domain.config.FieldSourceMapping.StartingSubject;
import domain.config.PopulationRecipe;
import domain.workbench.ui.SimpleDocumentListener;
import wikidata.ui.WikidataLabels;
import wikidata.ui.WikidataLinks;

import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    private final JButton preview = new JButton("Choose instance and preview types…");
    private final JLabel previewStatus = new JLabel();
    private final PopulationRecipeEditor recipeEditor = new PopulationRecipeEditor(
            PopulationRecipe.Input.STARTING_INSTANCE, "field.source.savePopulationRecipe", this::refreshPreview);
    private Runnable previewTypes;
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
        preview.setName("field.source.previewRelatedTypes");
        preview.setToolTipText("Choose an instance by name and see which types its related items have.");
        preview.addActionListener(event -> {
            if (previewTypes != null) previewTypes.run();
        });
        for (var row : List.of(restricted, subjects, recipeEditor, preview, previewStatus,
                typeCaption, types, includeSubclasses,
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
        previewStatus("");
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

    void offerTypePreview(Runnable action) {
        previewTypes = action;
        refreshPreview();
    }

    void offerRecipeEditing(Runnable action) {
        recipeEditor.offerEditing(action);
    }

    void setRecipeEditingEnabled(boolean editable) {
        recipeEditor.editingEnabled(editable);
    }

    void draftRecipe(PopulationRecipe recipe, String inputClass) {
        recipeEditor.show(recipe, inputClass);
    }

    PopulationRecipe configuredRecipe() {
        return isRestricted() ? recipeEditor.configuredRecipe() : null;
    }

    void openRecipe(String defaultName, String example) {
        recipeEditor.open(this, defaultName, example, "Choose the types to keep for each input after previewing.",
                () -> previewStatus("Recipe added to the draft. Press Apply field source to keep it."));
    }

    void previewStatus(String status) {
        previewStatus.setText(status);
        refreshPreview();
    }

    private void refreshPreview() {
        boolean shown = restricted.isSelected() && previewTypes != null;
        recipeEditor.availability(isRestricted(),
                "Recipe will be removed on Apply because starting instances are unrestricted.",
                selectedSubject() == null ? "Configure and select one starting instance first." : null);
        preview.setText(configuredRecipe() == null ? "Choose instance and preview types…" : "Use recipe and preview…");
        preview.setVisible(shown);
        previewStatus.setVisible(shown && !previewStatus.getText().isBlank());
    }

    List<String> subjectIds() { return subjects.shownIds(); }

    void addPreviewTypes(String subject, List<String> found) {
        subjects.addIds(List.of(subject));
        subjects.idList().setSelectedValue(subject, true);
        var merged = new LinkedHashSet<>(typesFor(subject));
        merged.addAll(found);
        typeIds.setText(String.join(" ", merged));
    }

    String selectedSubject() {
        return restricted.isSelected() ? subjects.idList().getSelectedValue() : null;
    }

    private void refreshFilter() {
        boolean scoped = restricted.isSelected();
        String qid = selectedSubject();
        subjects.setVisible(scoped);
        refreshPreview();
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
