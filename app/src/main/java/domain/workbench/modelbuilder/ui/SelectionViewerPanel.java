package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.OrderedChoiceList;

import wikidata.WikidataSparqlClient;
import wikidata.api.WikidataApiClient;
import wikidata.ui.WikidataLinks;
import domain.runtime.SelectionContentResolver;
import domain.runtime.WikidataDynamicObject;
import domain.config.ConfigurationReferenceInventory;
import domain.config.GeneratedProjectModel;
import domain.config.PopulationSelection;
import domain.config.Selection;
import domain.config.VocabularySelection;
import domain.workbench.ui.SelectionsButton;
import domain.workbench.ui.WorkbenchSelections;
import objectview.Viewable;
import objectview.view.SearchableView;
import process.swing.Dialogs;

import javax.swing.*;
import java.awt.*;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** A deliberately small editor: one named selection and one list of its entities. */
public class SelectionViewerPanel extends JPanel {
    private final GeneratedProjectModel project;
    private final WikidataApiClient api;
    private final WikidataSparqlClient sparql;
    private final JComboBox<Selection> selectionBox = new JComboBox<>();
    private final JPanel chooser = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
    private final JPanel entities = new JPanel(new BorderLayout());
    private SearchableView entitiesView;
    private List<? extends Viewable> shownEntities = List.of();
    private List<String> selectedQids = List.of();
    private final JPanel reusableHolder = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JButton removeButton = new JButton("Remove selected");
    private final JButton addQids = new JButton("Add QIDs…");
    private final JButton editLevelOrder = new JButton("Edit level order…");
    private boolean editingEnabled = true;
    private final JButton addPopulationMembers = new JButton("Add selected instances");
    private final JCheckBox publishInstances = new JCheckBox("Publish instances during Build");
    private final JComboBox<String> omitMembers = new JComboBox<>();
    private final JPanel publicationFilter = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
    private boolean updatingPublicationFilter;
    private final JCheckBox usePublishedInstances = new JCheckBox("Use published instances in this project");
    // Labels this panel has been told, by QID. A vocabulary stores QIDs only, so
    // without this the six prizes just picked BY LABEL redraw as six bare QIDs.
    private final Map<String, String> knownLabels = new HashMap<>();
    private final JLabel status = new JLabel(" ");
    private Consumer<Selection> afterChange = ignored -> {};
    private Predicate<Selection> editable = value -> !value.isImported()
            && value instanceof VocabularySelection;
    private Function<PopulationSelection, List<String>> populationMembers = ignored -> List.of();

    public SelectionViewerPanel(GeneratedProjectModel project, WikidataApiClient api,
                                WikidataSparqlClient sparql) {
        super(new BorderLayout(6, 6));
        this.project = project;
        this.api = api;
        this.sparql = sparql;

        chooser.add(new JLabel("Vocabulary / population:"));
        chooser.add(selectionBox);
        selectionBox.setRenderer((list, value, index, selected, focus) -> {
            JLabel label = new JLabel(
                    value == null ? "" : value.name() + "  [" + value.kind() + "]");
            label.setOpaque(true);
            label.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
            label.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            label.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            return label;
        });

        JPanel entityActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        entityActions.add(reusableHolder);
        addQids.setVisible(false);
        entityActions.add(addQids);
        entityActions.add(editLevelOrder);
        entityActions.add(addPopulationMembers);
        entityActions.add(removeButton);
        entityActions.add(publishInstances);
        entityActions.add(usePublishedInstances);
        JPanel south = new JPanel(new BorderLayout());
        publicationFilter.add(new JLabel("Omit members listed in"));
        publicationFilter.add(omitMembers);
        omitMembers.setToolTipText("Omit a member listed by a single retained member. "
                + "Keep members involved in conflicting or chained links.");
        south.add(entityActions, BorderLayout.NORTH);
        south.add(publicationFilter, BorderLayout.CENTER);
        south.add(status, BorderLayout.SOUTH);

        add(chooser, BorderLayout.NORTH);
        add(entities, BorderLayout.CENTER);
        add(south, BorderLayout.SOUTH);

        selectionBox.addActionListener(e -> showChosen());
        removeButton.addActionListener(e -> removeSelectedEntities());
        addQids.addActionListener(e -> addQids());
        editLevelOrder.addActionListener(e -> editLevelOrder());
        addPopulationMembers.addActionListener(e -> addPopulationMembers());
        publishInstances.addActionListener(e -> {
            if (chosenSelection() instanceof PopulationSelection population) {
                population.publishInstances(publishInstances.isSelected());
                afterChange.accept(population);
                updateActions();
            }
        });
        omitMembers.addActionListener(e -> {
            if (updatingPublicationFilter || !(chosenSelection() instanceof PopulationSelection population)) {
                return;
            }
            String field = omitMembers.getSelectedIndex() > 0
                    ? (String) omitMembers.getSelectedItem() : "";
            population.omitMembersListedIn(field);
            afterChange.accept(population);
        });
        usePublishedInstances.addActionListener(e -> {
            if (chosenSelection() instanceof PopulationSelection population) {
                project.usePopulationInput(population, usePublishedInstances.isSelected());
                afterChange.accept(population);
            }
        });
        refreshSelections();
    }

    public void selections(WorkbenchSelections value) {
        reusableHolder.removeAll();
        if (value != null) {
            SelectionsButton button = new SelectionsButton(value).useEntities(
                    "Add selected entities",
                    SelectionsButton.Cardinality.MULTIPLE,
                    () -> chosenSelection() instanceof VocabularySelection,
                    this::addEntities);
            button.setName("vocabularyReusableSelections");
            reusableHolder.add(button);
        }
        reusableHolder.revalidate();
        reusableHolder.repaint();
        updateActions();
    }

    public void afterChange(Consumer<Selection> consumer) {
        afterChange = consumer == null ? ignored -> {} : consumer;
    }

    public void inspect(Predicate<Selection> editable,
            Function<PopulationSelection, List<String>> populationMembers) {
        this.editable = editable;
        this.populationMembers = populationMembers;
        updateActions();
    }

    public void editExplicitQids() {
        addQids.setVisible(true);
        updateActions();
    }

    public void setEditingEnabled(boolean enabled) {
        editingEnabled = enabled;
        updateActions();
    }

    private boolean writable(Selection selection) {
        return editingEnabled && selection != null && editable.test(selection)
                && (!(selection instanceof PopulationSelection population) || !population.publishesInstances(project));
    }

    private void addQids() {
        Selection selection = chosenSelection();
        if (!writable(selection)) return;
        List<String> qids = chooseQids(this, "Add QIDs to " + selection.name());
        if (!qids.isEmpty()) addQids(selection, qids);
    }

    void addQids(Selection selection, List<String> qids) {
        if (!writable(selection)) return;
        if (selection instanceof VocabularySelection) {
            grow(qids, 0);
        } else if (selection instanceof PopulationSelection population) {
            growPopulation(population, qids);
        }
    }

    static List<String> chooseQids(Component owner, String title) {
        JTextArea qids = new JTextArea();
        var editor = WikidataIdLines.qidList(qids);
        int result = JOptionPane.showConfirmDialog(owner, editor, title,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        return result == JOptionPane.OK_OPTION
                ? java.util.Arrays.stream(qids.getText().split("[,;\\s]+"))
                    .filter(wikidata.WikidataIds::isQid).distinct().toList()
                : List.of();
    }

    private void editLevelOrder() {
        if (!(chosenSelection() instanceof VocabularySelection vocabulary) || !writable(vocabulary)) return;
        var editor = new OrderedChoiceList<String>(true);
        editor.mode(OrderedChoiceList.Mode.REORDER_ONLY);
        editor.describe(WikidataLinks::labelledPlain);
        editor.show(vocabulary.valueQids(), List.of());
        if (Dialogs.choose(this, "Level order for " + vocabulary.name(), editor,
                new String[]{"Apply", "Cancel"}, 1) != 0) return;
        var order = editor.chosen();
        if (order.equals(vocabulary.valueQids())) return;
        vocabulary.valueQids(order);
        showChosen();
        afterChange.accept(vocabulary);
    }

    private Selection chosenSelection() {
        return (Selection) selectionBox.getSelectedItem();
    }

    public void refreshSelections() {
        // Carry the chosen SELECTION across the rebuild, not its name or its position.
        // A rename mutates the object, so the name it had no longer finds it; a
        // position is only correct while nothing reorders the model.
        Selection previous = chosenSelection();
        selectionBox.removeAllItems();
        for (Selection selection : project.selections()) {
            selectionBox.addItem(selection);
        }
        choose(previous);
        showChosen();
    }

    /** Shows the Selection chosen in the model tree, rather than making the reader
     * find the same object again in this panel's combo box. */
    public void edit(Selection selection) {
        chooser.setVisible(!addQids.isVisible() || selection == null);
        refreshSelections();
        choose(selection);
        showChosen();
    }

    /** Points the selector at one selection, falling back to the first that exists. */
    private void choose(Selection selection) {
        if (selection != null && project.selections().contains(selection)) {
            selectionBox.setSelectedItem(selection);
            return;
        }
        if (selectionBox.getItemCount() > 0) selectionBox.setSelectedIndex(0);
    }

    private void showChosen() {
        showEntities(List.of());
        Selection selection = chosenSelection();
        if (selection == null) {
            status.setText("No vocabulary or population declared in this domain.");
            updateActions();
            return;
        }
        if (selection instanceof VocabularySelection vocabulary) {
            // Show what is known WITHOUT waiting: a vocabulary is explicit QIDs, and the
            // panel must stay usable offline. Labels arrive after, if a client exists.
            showEntities(vocabulary.valueQids().stream().map(this::entity).toList());
            status.setText(vocabulary.name() + ": " + vocabulary.valueQids().size() + " entities");
            updateActions();
            if (api != null && !vocabulary.valueQids().isEmpty()) resolveLabels(vocabulary);
            return;
        }
        if (selection instanceof PopulationSelection population) {
            showEntities(population.instanceQids().stream().map(this::entity).toList());
            status.setText(selection.name() + " — " + population.instanceQids().size()
                    + " instances of " + population.className());
        }
        updateActions();
    }

    private WikidataDynamicObject entity(String qid) {
        WikidataDynamicObject value = new WikidataDynamicObject(
                qid, knownLabels.getOrDefault(qid, qid));
        value.type("Selection member");
        return value;
    }

    private void showEntities(List<? extends Viewable> values) {
        shownEntities = List.copyOf(values);
        selectedQids = List.of();
        entities.removeAll();
        if (values.isEmpty()) {
            entities.add(new JLabel("  (none)"), BorderLayout.CENTER);
            entitiesView = null;
        } else {
            entitiesView = SearchableView.builder(values)
                    .sample(values.getFirst()).columns(2)
                    .valueLinker(wikidata.ui.WikidataLinks.valueLinker())
                    .selectionSetListener(selected -> {
                        selectedQids = selected.stream().filter(Viewable.class::isInstance)
                                .map(Viewable.class::cast)
                                .map(domain.provenance.SourceIdentities::wikidataQid)
                                .filter(java.util.Objects::nonNull).distinct().toList();
                        updateActions();
                    }).build();
            entities.add(entitiesView, BorderLayout.CENTER);
        }
        entities.revalidate();
        entities.repaint();
    }

    SearchableView entitiesViewForTest() { return entitiesView; }
    List<? extends Viewable> shownEntitiesForTest() { return shownEntities; }

    /** Learns the labels of a vocabulary's QIDs, then redraws it with them. */
    private void resolveLabels(VocabularySelection vocabulary) {
        new SwingWorker<List<WikidataDynamicObject>, Void>() {
            @Override protected List<WikidataDynamicObject> doInBackground() {
                return new SelectionContentResolver().resolve(vocabulary, api, null);
            }
            @Override protected void done() {
                List<WikidataDynamicObject> content;
                try { content = get(); } catch (Exception ex) { return; }
                content.forEach(value -> learn(value.qid(), value.getDisplayName()));
                if (vocabulary != chosenSelection()) return;
                showEntities(vocabulary.valueQids().stream()
                        .map(SelectionViewerPanel.this::entity).toList());
            }
        }.execute();
    }

    private void learn(String qid, String label) {
        if (qid != null && label != null && !label.isBlank() && !label.equals(qid)) {
            knownLabels.put(qid, label);
        }
    }

    private void addEntities(List<WorkbenchSelections.Entity> selected) {
        selected.forEach(entity -> learn(entity.qid(), entity.label()));
        // Reusable entities are validated when they enter WorkbenchSelections, so this
        // source has no rejects. Keep that fact explicit at the shared growth boundary:
        // another add source may accept raw tokens and must report what it rejected.
        grow(selected.stream().map(WorkbenchSelections.Entity::qid).toList(), 0);
    }

    /** The one way a vocabulary grows: added in order, never twice, rejects reported. */
    private void grow(List<String> qids, long rejected) {
        if (!(chosenSelection() instanceof VocabularySelection vocabulary)
                || !writable(vocabulary)) return;
        LinkedHashSet<String> values = new LinkedHashSet<>(vocabulary.valueQids());
        int before = values.size();
        values.addAll(qids);
        vocabulary.valueQids(List.copyOf(values));
        showChosen();
        status.setText("Added " + (values.size() - before) + " — " + values.size()
                + " total" + (rejected > 0 ? ", " + rejected + " rejected" : "") + ".");
        afterChange.accept(vocabulary);
    }

    private void removeSelectedEntities() {
        Selection selection = chosenSelection();
        if (!writable(selection) || selectedQids.isEmpty()) return;
        LinkedHashSet<String> removed = new LinkedHashSet<>(selectedQids);
        switch (selection) {
            case VocabularySelection vocabulary -> vocabulary.valueQids(vocabulary.valueQids().stream()
                    .filter(qid -> !removed.contains(qid)).toList());
            case PopulationSelection population -> {
                List<String> kept = population.instanceQids().stream()
                        .filter(qid -> !removed.contains(qid)).toList();
                if (kept.isEmpty()) return;
                population.instanceQids(kept);
            }
            default -> { return; }
        }
        showChosen();
        afterChange.accept(selection);
    }

    private void addPopulationMembers() {
        if (!(chosenSelection() instanceof PopulationSelection population)
                || !writable(population)) return;
        growPopulation(population, populationMembers.apply(population));
    }

    private void growPopulation(PopulationSelection population, List<String> qids) {
        var members = new LinkedHashSet<>(population.instanceQids());
        if (!members.addAll(qids)) return;
        population.instanceQids(List.copyOf(members));
        showChosen();
        afterChange.accept(population);
    }

    private void updatePublicationFilter(PopulationSelection population, boolean localGenerated) {
        boolean authorsPublication = addQids.isVisible() && localGenerated && population.publishInstances();
        boolean configured = population != null && !population.omitMembersListedIn().isBlank();
        publicationFilter.setVisible(authorsPublication || configured);
        omitMembers.setEnabled(authorsPublication && editingEnabled);
        if (!publicationFilter.isVisible()) return;

        updatingPublicationFilter = true;
        try {
            omitMembers.removeAllItems();
            omitMembers.addItem("Keep all members");
            var fields = population.memberReferenceFields(project);
            fields.forEach(omitMembers::addItem);
            if (configured && !fields.contains(population.omitMembersListedIn())) {
                omitMembers.addItem(population.omitMembersListedIn());
            }
            if (configured) omitMembers.setSelectedItem(population.omitMembersListedIn());
        } finally {
            updatingPublicationFilter = false;
        }
    }

    void updateActions() {
        Selection selection = chosenSelection();
        var selectedPopulation = selection instanceof PopulationSelection population ? population : null;
        var selectedClass = selectedPopulation == null ? null : project.findClass(selectedPopulation.className());
        boolean localGenerated = selectedClass != null && !selectedClass.isImported()
                && !selectedClass.materializedByTransformation() && !selectedPopulation.isImported();
        publishInstances.setVisible(addQids.isVisible() && localGenerated);
        publishInstances.setEnabled(editingEnabled);
        publishInstances.setSelected(localGenerated && selectedPopulation.publishInstances());
        updatePublicationFilter(selectedPopulation, localGenerated);
        boolean importedPublication = selectedPopulation != null && selectedPopulation.isImported()
                && selectedPopulation.publishesInstances(project);
        usePublishedInstances.setVisible(addQids.isVisible() && importedPublication);
        usePublishedInstances.setEnabled(editingEnabled);
        usePublishedInstances.setSelected(importedPublication
                && project.populationInputIds().contains(selectedPopulation.declarationId()));
        boolean writable = writable(selection);
        addQids.setEnabled(writable);
        editLevelOrder.setVisible(addQids.isVisible() && writable && selection instanceof VocabularySelection
                && ConfigurationReferenceInventory.of(project).references().stream().anyMatch(reference ->
                        reference.relation() == ConfigurationReferenceInventory.Relation.GRAPH_LEVEL_VOCABULARY
                                && reference.target().declarationId().equals(selection.declarationId())));
        boolean population = selection instanceof PopulationSelection;
        addPopulationMembers.setVisible(writable && population
                && (!addQids.isVisible() || !populationMembers.apply((PopulationSelection) selection).isEmpty()));
        addPopulationMembers.setEnabled(writable && selection instanceof PopulationSelection p
                && !p.instanceQids().containsAll(populationMembers.apply(p)));
        removeButton.setEnabled(writable && !selectedQids.isEmpty()
                && (!(selection instanceof PopulationSelection p)
                        || !selectedQids.containsAll(p.instanceQids())));
    }
}
