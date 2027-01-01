package quiz.ui;

import domain.DomainModel;
import domain.datasource.api.MapViewOperation.BackgroundChoice;
import domain.datasource.api.MapViewOperation.Extent;
import domain.transform.app.ConfiguredGroups;
import objectview.field.FieldPath;
import objectview.group.ViewableGroup;
import objectview.plan.LiteralPaths;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigEditor;
import process.swing.Dialogs;
import process.swing.SwingActionRunner;
import quiz.QuizInputs;
import quiz.data.QuizTopN;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths.MoveMode;
import quiz.model.QuizMode;
import quiz.ordering.OrderingSettings;
import quiz.ordering.SortDirection;
import quiz.web.QuizMapClue;
import quiz.web.SavedQuizzes;
import quiz.web.SavedQuizzes.Definition;
import quiz.web.SavedQuizzes.Format;
import quiz.web.SavedQuizzes.SaveRequest;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Edits the domain's shared saved quiz definitions using the ordinary desktop field picker. */
public final class SavedQuizEditor extends JPanel {
    private record Scope(String path, String label) {
        @Override public String toString() { return label; }
    }

    private final String domainName;
    private final DomainModel domain;
    private final SavedQuizzes quizzes;
    private final BiFunction<String, ViewConfig, ViewConfigEditor> fields;
    private final JComboBox<Definition> saved = new JComboBox<>();
    private final JButton reload = new JButton("Reload saved quizzes");
    private final JButton save = new JButton("Save quiz");
    private final JButton trial = new JButton("Try quiz");
    private final JButton play = new JButton("Play saved quiz");
    private final JLabel status = new JLabel(" ");
    private final JPanel form = new JPanel(new BorderLayout(8, 8));
    private Draft draft;
    private boolean loading;

    public SavedQuizEditor(String domainName, DomainModel domain, SavedQuizzes quizzes,
                           BiFunction<String, ViewConfig, ViewConfigEditor> fields) {
        super(new BorderLayout(8, 8));
        this.domainName = domainName;
        this.domain = domain;
        this.quizzes = quizzes;
        this.fields = fields;
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        var toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        saved.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list,
                        value instanceof Definition quiz ? quiz.name() : "New quiz", index, selected, focus);
            }
        });
        var savedLabel = new JLabel("Saved quiz");
        savedLabel.setLabelFor(saved);
        toolbar.add(savedLabel);
        toolbar.add(saved);
        toolbar.add(reload);
        add(toolbar, BorderLayout.NORTH);
        add(form, BorderLayout.CENTER);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.add(save);
        actions.add(trial);
        actions.add(play);
        actions.add(status);
        add(actions, BorderLayout.SOUTH);

        saved.addActionListener(event -> {
            if (!loading) open((Definition) saved.getSelectedItem());
        });
        reload.addActionListener(event -> reload((Definition) saved.getSelectedItem()));
        save.addActionListener(event -> saveDraft());
        trial.addActionListener(event -> playOrdering(trial, true));
        play.addActionListener(event -> playOrdering(play, false));
        reload(null);
    }

    private void reload(Definition selected) {
        try {
            var definitions = quizzes.definitions(domainName);
            loading = true;
            saved.removeAllItems();
            saved.addItem(null);
            definitions.forEach(saved::addItem);
            var current = selected == null ? null : definitions.stream()
                    .filter(quiz -> quiz.name().equals(selected.name())).findFirst().orElse(null);
            saved.setSelectedItem(current);
            loading = false;
            open(current);
        } catch (Exception failure) {
            loading = false;
            showFailure(failure);
        }
    }

    private void open(Definition original) {
        form.removeAll();
        draft = new Draft(original);
        form.add(draft, BorderLayout.CENTER);
        status.setText(" ");
        form.revalidate();
        form.repaint();
        updatePlayActions();
    }

    private void updatePlayActions() {
        boolean ordering = draft != null && draft.mode() == QuizMode.ORDERING;
        trial.setVisible(ordering);
        play.setVisible(ordering && draft.original != null && draft.original.mode() == QuizMode.ORDERING);
    }

    private void playOrdering(JButton action, boolean useDraft) {
        try {
            var quiz = useDraft ? draft.request().quiz() : draft.original;
            SwingActionRunner.run(action, "Preparing quiz…", this, () -> quizzes.playOrdering(domainName, quiz),
                    game -> OrderingPlayer.show(this, domain, quiz, game), this::showFailure);
        } catch (IllegalArgumentException failure) {
            showFailure(failure);
        }
    }

    private void saveDraft() {
        final SaveRequest request;
        try {
            request = draft.request();
        } catch (IllegalArgumentException failure) {
            showFailure(failure);
            return;
        }
        var editing = draft;
        Map<Component, Boolean> enablement = new IdentityHashMap<>();
        disableDraft(editing, enablement);
        saved.setEnabled(false);
        reload.setEnabled(false);
        SwingActionRunner.run(save, "Checking and saving quiz…", this, () -> quizzes.save(request), result -> {
            reload(result.quiz());
            status.setText("Saved “" + result.quiz().name() + "” · " + result.count() + " playable items");
            saved.setEnabled(true);
            reload.setEnabled(true);
        }, failure -> {
            enablement.forEach(Component::setEnabled);
            saved.setEnabled(true);
            reload.setEnabled(true);
            showFailure(failure);
        });
    }

    private void showFailure(Throwable failure) {
        String message = failure.getMessage() == null ? "Could not open or save the quiz." : failure.getMessage();
        if (isShowing()) Dialogs.showMessage(this, message, "Saved quiz", JOptionPane.ERROR_MESSAGE);
        else status.setText(message);
    }

    private final class Draft extends JPanel {
        private final Definition original;
        private final JTextField name = new JTextField(22);
        private final JTextArea description = new JTextArea(2, 22);
        private final JComboBox<String> type = new JComboBox<>();
        private final JComboBox<Format> format = new JComboBox<>(SavedQuizzes.formats().toArray(Format[]::new));
        private final JComboBox<Scope> group = new JComboBox<>();
        private final JSpinner size = new JSpinner();
        private final JLabel sizeLabel = new JLabel("Questions");
        private final JSpinner cardsPerRound = new JSpinner(new SpinnerNumberModel(6, 2, null, 1));
        private final JPanel orderingPanel = new JPanel(new BorderLayout(0, 6));
        private final JCheckBox limitToTopN = new JCheckBox("Limit to Top N");
        private final JTextField topN = new JTextField(5);
        private final JPanel ranking = new JPanel(new BorderLayout(0, 6));
        private QuizSortConfig rankingSort;
        private QuizSortConfig orderingSort;
        private final JCheckBox hideQueryLinks = new JCheckBox("Hide links to instances");
        private final JCheckBox hideAnswerLinks = new JCheckBox("Hide links to instances");
        private final JComboBox<MoveMode> moves = new JComboBox<>(MoveMode.values());
        private final JPanel fieldHost = new JPanel(new BorderLayout());
        private final JPanel limitRows = new JPanel(new GridLayout(0, 2, 8, 4));
        private final Map<String, JTextField> limitEdits = new LinkedHashMap<>();
        private final JComboBox<QuizMapClue.Offer> maps = new JComboBox<>();
        private final JComboBox<Extent> extent = new JComboBox<>();
        private final JComboBox<BackgroundChoice> background = new JComboBox<>();
        private final JCheckBox placeNames = new JCheckBox("Place names");
        private JPanel queryPanel;
        private JPanel answerPanel;
        private JPanel hintPanel;
        private ViewConfigEditor query;
        private ViewConfigEditor answer;
        private ViewConfigEditor hint;
        private QuizConnectionEditor connections;
        private TypeShape shape;
        private QuizMapClue.Selection mapDraft;
        private boolean rebuilding;

        Draft(Definition original) {
            super(new BorderLayout(8, 8));
            this.original = original;
            var details = new JPanel(new GridLayout(0, 2, 8, 4));
            description.setLineWrap(true);
            description.setWrapStyleWord(true);
            row(details, "Name", name);
            row(details, "Description", new JScrollPane(description));
            row(details, "Class", type);
            row(details, "Quiz type", format);
            row(details, "Group", group);
            sizeLabel.setLabelFor(size);
            details.add(sizeLabel);
            details.add(size);
            add(details, BorderLayout.NORTH);
            add(fieldHost, BorderLayout.CENTER);
            var rankSettings = new JPanel(new FlowLayout(FlowLayout.LEFT));
            rankSettings.add(limitToTopN);
            row(rankSettings, "Top N", topN);
            ranking.add(rankSettings, BorderLayout.NORTH);
            var orderSettings = new JPanel(new GridLayout(0, 2, 8, 4));
            row(orderSettings, "Cards per round", cardsPerRound);
            orderingPanel.add(orderSettings, BorderLayout.NORTH);
            quizzes.classes(domainName).forEach(type::addItem);
            maps.setRenderer(labelled(offer -> offer.field()));
            extent.setRenderer(labelled(Extent::label));
            background.setRenderer(labelled(BackgroundChoice::label));

            if (original != null) {
                name.setText(original.name());
                description.setText(original.description());
                if (!quizzes.classes(domainName).contains(original.className())) type.addItem(original.className());
                type.setSelectedItem(original.className());
                SavedQuizzes.formats().stream().filter(item -> item.mode() == original.mode())
                        .findFirst().ifPresent(format::setSelectedItem);
                hideQueryLinks.setSelected(original.hideQueryLinks());
                hideAnswerLinks.setSelected(original.hideAnswerLinks());
                moves.setSelectedItem(original.connectionMoveMode());
            }
            resetQuestionCount((Format) format.getSelectedItem());
            if (original != null) size.setValue(original.size());
            type.addActionListener(event -> buildFields(null));
            format.addActionListener(event -> {
                resetQuestionCount((Format) format.getSelectedItem());
                showMode();
                updatePlayActions();
            });
            maps.addActionListener(event -> {
                if (!rebuilding) populateMap(null);
            });
            limitToTopN.addActionListener(event -> showTopNSort());
            topN.setToolTipText("Take this many cards in the selected sort order before checking clues.");
            buildFields(original);
        }

        private void resetQuestionCount(Format selected) {
            if (selected == null) return;
            size.setModel(new SpinnerNumberModel((Number) selected.defaultSize(), selected.min(), selected.max(), 1));
        }

        private void buildFields(Definition loaded) {
            rebuilding = true;
            String className = (String) type.getSelectedItem();
            fieldHost.removeAll();
            group.removeAllItems();
            group.addItem(new Scope("", "All instances"));
            topN.setText("");
            maps.removeAllItems();
            maps.addItem(null);
            limitEdits.clear();
            if (className == null || !quizzes.classes(domainName).contains(className)) {
                fieldHost.add(new JLabel("Choose an available quiz class."), BorderLayout.NORTH);
                query = null;
                rebuilding = false;
                return;
            }

            var sample = domain.configSample(className);
            shape = sample == null ? TypeShape.of(domain.fieldTypes(className), className)
                    : TypeShape.of(sample, domain.fieldSchema(className), domain::fieldSchema);
            var instances = domain.instancesOf(className);
            var sortChoices = quizzes.sortFields(domainName, className, instances.getFirst());
            var savedRanking = loaded == null ? null : loaded.topN();
            if (rankingSort != null) ranking.remove(rankingSort);
            rankingSort = new QuizSortConfig(sample, shape, sortChoices,
                    savedRanking == null ? List.of() : savedRanking.sort(), SortDirection.DESCENDING, () -> { });
            ranking.add(rankingSort, BorderLayout.CENTER);
            limitToTopN.setSelected(savedRanking != null);
            if (savedRanking != null) topN.setText(Integer.toString(savedRanking.limit()));
            showTopNSort();
            if (orderingSort != null) orderingPanel.remove(orderingSort);
            orderingSort = new QuizSortConfig(sample, shape, sortChoices,
                    loaded == null || loaded.ordering() == null ? List.of() : loaded.ordering().sort(),
                    SortDirection.ASCENDING, this::refreshSortExclusions);
            orderingPanel.add(orderingSort, BorderLayout.CENTER);
            cardsPerRound.setValue(loaded == null || loaded.ordering() == null ? 6 : loaded.ordering().cardsPerRound());
            var root = ConfiguredGroups.forClass(domain, className, instances);
            if (root != null) for (var child : root.getChildren()) addGroup(child);
            if (loaded != null && !loaded.group().isBlank()) {
                var oldScope = new Scope(loaded.group(), loaded.group());
                boolean found = false;
                for (int i = 1; i < group.getItemCount(); i++) {
                    if (group.getItemAt(i).path().equals(loaded.group())) {
                        group.setSelectedIndex(i);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    group.addItem(oldScope);
                    group.setSelectedItem(oldScope);
                }
            }

            mapDraft = loaded == null ? null : loaded.mapClue();
            String mapField = mapDraft == null ? null : mapDraft.field();
            var queryPaths = loaded == null ? List.<String>of() : loaded.queryFields().stream()
                    .filter(path -> !path.equals(mapField)).toList();
            query = fields.apply(className, selection(queryPaths));
            answer = fields.apply(className, selection(loaded == null ? List.of() : loaded.answerFields()));
            hint = fields.apply(className, selection(loaded == null || loaded.hintField() == null
                    ? List.of() : List.of(loaded.hintField())));
            if (loaded != null) loaded.promptLimits().forEach((path, max) -> limitEdits.put(path, limitField(max)));
            connections = new QuizConnectionEditor(QuizInputs.connectionFields(shape));
            if (loaded != null) connections.selectRules(SavedQuizzes.connectionRules(loaded));
            query.setChangeListener(this::refreshLimits);

            try {
                quizzes.mapOffers(domainName, className, instances.getFirst()).forEach(maps::addItem);
            } catch (Exception failure) {
                showFailure(failure);
            }
            if (mapDraft != null) for (int i = 1; i < maps.getItemCount(); i++) {
                if (maps.getItemAt(i).field().equals(mapField)) maps.setSelectedIndex(i);
            }
            populateMap(mapDraft);
            rebuilding = false;

            queryPanel = new JPanel(new BorderLayout(4, 4));
            queryPanel.add(new JScrollPane(query), BorderLayout.CENTER);
            answerPanel = fieldPanel(answer, hideAnswerLinks);
            hintPanel = fieldPanel(hint, null);
            showMode();
        }

        private void addGroup(ViewableGroup<?> groupNode) {
            String path = groupNode.getFullName();
            group.addItem(new Scope(path, path));
            groupNode.getChildren().forEach(this::addGroup);
        }

        private void showTopNSort() {
            topN.setEnabled(limitToTopN.isSelected());
            if (rankingSort != null) rankingSort.setVisible(limitToTopN.isSelected());
        }

        private void populateMap(QuizMapClue.Selection selected) {
            var offer = (QuizMapClue.Offer) maps.getSelectedItem();
            extent.removeAllItems();
            background.removeAllItems();
            if (offer == null) {
                extent.setEnabled(false);
                background.setEnabled(false);
                placeNames.setEnabled(false);
                placeNames.setVisible(false);
                if (selected == null) mapDraft = null;
                return;
            }
            mapDraft = null;
            offer.extents().forEach(extent::addItem);
            selectBy(extent, Extent::id, selected == null ? offer.defaultExtent() : selected.extent());
            offer.appearanceOptions().backgrounds().forEach(background::addItem);
            selectBy(background, BackgroundChoice::id,
                    selected == null ? offer.defaultAppearance().background() : selected.background());
            extent.setEnabled(true);
            background.setEnabled(background.getItemCount() > 0);
            placeNames.setEnabled(offer.appearanceOptions().placeNames());
            placeNames.setVisible(placeNames.isEnabled());
            placeNames.setSelected(placeNames.isEnabled()
                    && (selected == null ? offer.defaultAppearance().placeNames() : selected.placeNames()));
        }

        private void showMode() {
            if (query == null || rebuilding) return;
            var mode = mode();
            sizeLabel.setText(mode == QuizMode.ORDERING ? "Rounds" : "Questions");
            boolean mapMode = mode == QuizMode.ABCD || mode == QuizMode.LIST;
            var options = new JPanel();
            options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));
            options.add(hideQueryLinks);
            if (mapMode && maps.getItemCount() > 1) {
                var mapOptions = new JPanel(new FlowLayout(FlowLayout.LEFT));
                row(mapOptions, "Blind map", maps);
                row(mapOptions, "Extent", extent);
                row(mapOptions, "Background", background);
                mapOptions.add(placeNames);
                options.add(mapOptions);
            }
            if (!mode.usesConnectionFields() && mode != QuizMode.ORDERING) {
                var limits = new JScrollPane(limitRows);
                limits.setBorder(BorderFactory.createEmptyBorder());
                options.add(limits);
            }
            Component old = ((BorderLayout) queryPanel.getLayout()).getLayoutComponent(BorderLayout.SOUTH);
            if (old != null) queryPanel.remove(old);
            queryPanel.add(options, BorderLayout.SOUTH);

            var tabs = new JTabbedPane();
            boolean ordering = mode == QuizMode.ORDERING;
            tabs.addTab(mode.usesConnectionFields() || ordering ? "Card fields" : "Query fields", queryPanel);
            if (ordering) {
                tabs.addTab("Sort", orderingPanel);
            } else if (mode.usesConnectionFields()) {
                var connectionPanel = new JPanel(new BorderLayout());
                if (mode == QuizMode.SIX_DEGREES) {
                    var moveOptions = new JPanel(new FlowLayout(FlowLayout.LEFT));
                    row(moveOptions, "Move selection", moves);
                    connectionPanel.add(moveOptions, BorderLayout.NORTH);
                }
                connectionPanel.add(new JScrollPane(connections), BorderLayout.CENTER);
                tabs.addTab("Connections", connectionPanel);
            } else if (mode != QuizMode.CATEGORIZE) {
                tabs.addTab("Answer fields", answerPanel);
            }
            if (!ordering) tabs.addTab("Hint", hintPanel);
            tabs.addTab("Top N", ranking);
            fieldHost.removeAll();
            fieldHost.add(tabs, BorderLayout.CENTER);
            refreshSortExclusions();
            fieldHost.revalidate();
            fieldHost.repaint();
        }

        private QuizMode mode() { return ((Format) format.getSelectedItem()).mode(); }

        private void refreshSortExclusions() {
            if (query == null || rebuilding) return;
            query.setExcludedFieldPaths(mode() == QuizMode.ORDERING ? orderingSort.sort().stream()
                    .map(choice -> FieldPath.parse(choice.field()))
                    .collect(java.util.stream.Collectors.toSet()) : Set.of());
        }

        private OrderingSettings ordering() {
            try {
                cardsPerRound.commitEdit();
            } catch (java.text.ParseException invalid) {
                throw new IllegalArgumentException("Enter a valid number of cards per round.");
            }
            return new OrderingSettings(orderingSort.sort(), (Integer) cardsPerRound.getValue());
        }

        private void refreshLimits() {
            limitRows.removeAll();
            if (!mode().usesConnectionFields() && mode() != QuizMode.ORDERING) for (String path : paths(query, List.of())) {
                if (QuizInputs.collectionPath(shape, FieldPath.parse(path))) {
                    row(limitRows, "Max items for " + path,
                            limitEdits.computeIfAbsent(path, ignored -> limitField(null)));
                }
            }
            limitRows.revalidate();
            limitRows.repaint();
        }

        private List<String> paths(ViewConfigEditor editor, List<String> original) {
            // Read the draft, including selected children of folded field rows.
            var literal = ViewConfigDesugar.preparedSelection(editor.getConfig(), shape);
            var selected = LiteralPaths.leaves(literal, shape).stream().map(info -> info.path().dotted()).toList();
            var ordered = new ArrayList<>(original.stream().filter(selected::contains).toList());
            for (String path : selected) if (!ordered.contains(path)) ordered.add(path);
            return List.copyOf(ordered);
        }

        SaveRequest request() {
            if (query == null) throw new IllegalArgumentException("Choose a quiz class from the selected domain.");
            try {
                size.commitEdit();
            } catch (java.text.ParseException invalid) {
                throw new IllegalArgumentException("Enter a valid number of questions.");
            }
            var mode = mode();
            var queryPaths = new ArrayList<>(paths(query, original == null ? List.of() : original.queryFields()));
            var map = (QuizMapClue.Offer) maps.getSelectedItem();
            var mapSelection = mode == QuizMode.ABCD || mode == QuizMode.LIST ? mapDraft : null;
            if ((mode == QuizMode.ABCD || mode == QuizMode.LIST) && map != null) {
                var frame = (Extent) extent.getSelectedItem();
                var appearance = (BackgroundChoice) background.getSelectedItem();
                mapSelection = new QuizMapClue.Selection(map.field(), frame == null ? "" : frame.id(),
                        appearance == null ? "" : appearance.id(), placeNames.isSelected());
            }
            if (mapSelection != null) {
                int index = original == null ? -1 : original.queryFields().indexOf(mapSelection.field());
                queryPaths.add(index < 0 ? queryPaths.size() : Math.min(index, queryPaths.size()), mapSelection.field());
            }
            var answerPaths = mode.usesConnectionFields() || mode == QuizMode.CATEGORIZE || mode == QuizMode.ORDERING ? List.<String>of()
                    : paths(answer, original == null ? List.of() : original.answerFields());
            var hintPaths = mode == QuizMode.ORDERING ? List.<String>of() : paths(hint, List.of());
            if (hintPaths.size() > 1) throw new IllegalArgumentException("Choose one value field for the hint.");
            var rules = mode.usesConnectionFields() ? connections.rules() : List.<ConnectionRule>of();
            var limits = new LinkedHashMap<String, Integer>();
            if (!mode.usesConnectionFields() && mode != QuizMode.ORDERING) for (String field : queryPaths) {
                var editor = limitEdits.get(field);
                if (editor == null || editor.getText().isBlank()) continue;
                try {
                    limits.put(field, Integer.parseInt(editor.getText().strip()));
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("Enter a positive maximum number of items for " + field + ".");
                }
            }
            var selected = (Scope) group.getSelectedItem();
            return new SaveRequest(domainName, new Definition(name.getText(), description.getText(),
                    (String) type.getSelectedItem(), mode, selected.path(), queryPaths, answerPaths, (Integer) size.getValue(),
                    rulePaths(rules, ConnectionRule.Kind.RELATION), rulePaths(rules, ConnectionRule.Kind.SHARED_VALUE),
                    hintPaths.isEmpty() ? null : hintPaths.getFirst(), hideQueryLinks.isSelected(),
                    !answerPaths.isEmpty() && hideAnswerLinks.isSelected(), mapSelection,
                    mode == QuizMode.SIX_DEGREES ? (MoveMode) moves.getSelectedItem() : null, limits, ranking(),
                    mode == QuizMode.ORDERING ? ordering() : null), original);
        }

        private QuizTopN ranking() {
            if (!limitToTopN.isSelected()) return null;
            try {
                return new QuizTopN(rankingSort.sort(), Integer.parseInt(topN.getText().strip()));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Enter a positive Top N.");
            }
        }

    }

    private static void disableDraft(java.awt.Container parent, Map<Component, Boolean> original) {
        for (var child : parent.getComponents()) {
            original.put(child, child.isEnabled());
            child.setEnabled(false);
            if (child instanceof java.awt.Container nested) disableDraft(nested, original);
        }
    }

    private static JTextField limitField(Integer value) {
        var field = new JTextField(value == null ? "" : value.toString(), 5);
        field.setToolTipText("Leave blank to show all available items.");
        return field;
    }

    static ViewConfig selection(List<String> paths) {
        var root = ViewConfig.leaf();
        for (String path : paths) {
            var config = root;
            for (String name : FieldPath.parse(path).segments()) {
                if (!config.hasField(name)) config.addField(name, ViewConfig.leaf());
                config = config.getFieldConfig(name);
            }
        }
        return root;
    }

    private static List<String> rulePaths(List<ConnectionRule> rules, ConnectionRule.Kind kind) {
        return rules.stream().filter(rule -> rule.kind() == kind).map(rule -> rule.field().dotted()).toList();
    }

    private static JPanel fieldPanel(ViewConfigEditor editor, JComponent options) {
        var panel = new JPanel(new BorderLayout());
        panel.add(new JScrollPane(editor), BorderLayout.CENTER);
        if (options != null) panel.add(options, BorderLayout.SOUTH);
        return panel;
    }

    private static void row(JPanel panel, String label, JComponent control) {
        var text = new JLabel(label);
        text.setLabelFor(control);
        panel.add(text);
        panel.add(control);
    }

    private static <T> void selectBy(JComboBox<T> options, Function<T, String> id, String desired) {
        for (int i = 0; i < options.getItemCount(); i++) {
            if (java.util.Objects.equals(id.apply(options.getItemAt(i)), desired)) {
                options.setSelectedIndex(i);
                return;
            }
        }
    }

    private static <T> ListCellRenderer<? super T> labelled(Function<T, String> label) {
        var renderer = new DefaultListCellRenderer();
        return (list, value, index, selected, focus) -> renderer.getListCellRendererComponent(list,
                value == null ? "None" : label.apply(value), index, selected, focus);
    }
}
