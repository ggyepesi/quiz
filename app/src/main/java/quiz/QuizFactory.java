package quiz;

import aux.SplitPaneUtils;
import dataset.DomainStorage;
import objectview.Viewable;
import quiz.QuizInputs.QuizClass;
import quiz.graph.ConnectionRule;
import quiz.graph.SixDegreesPaths.MoveMode;
import quiz.ui.QuizConnectionEditor;
import quiz.ui.SavedQuizEditor;
import quiz.web.SavedQuizzes;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.field.ViewableFieldPaths.PathInfo;
import objectview.group.ViewableGroup;
import objectview.viewconfig.ViewConfig;
import objectview.media.ImageBlurrer;
import objectview.plan.LiteralPaths;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import objectview.render.GroupView;
import objectview.search.MultiSearchBar;
import objectview.viewconfig.ViewConfigEditor;
import domain.DomainModel;
import domain.DomainSchemas;
import domain.persistence.DatasetRegistry;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.workbench.execution.ui.LinkedInstancesWindow;
import objectview.render.RenderContext;
import domain.transform.FacetGroup;
import domain.transform.ui.DomainEntry;
import process.swing.Dialogs;

import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ItemEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.prefs.Preferences;

import javax.swing.*;

public class QuizFactory {

    // Register the quiz answer-image blur policy with objectview (which has no quiz/OCR
    // dependency of its own — it just calls the active blurrer).
    static {
        ImageBlurrer.setActive(new ImageBlurrer() {
            @Override public boolean blurs(String type, String name) {
                return quiz.ocr.QuizImageBlurrer.blurs(type, name);
            }
            @Override public java.awt.image.BufferedImage blur(
                    String type, String name, java.awt.image.BufferedImage src) {
                return quiz.ocr.QuizImageBlurrer.blur(type, name, src);
            }
        });
        // (SVG rasterization is registered via ServiceLoader — see
        // META-INF/services/objectview.utils.swing.SvgRasterizer -> aux.BatikSvgRasterizer,
        // so it works from any entry point, not only those that load QuizFactory.)
    }

    private static final String PREF_LAST_DOMAIN = "lastDomain";
    private static final Preferences PREFS =
            Preferences.userNodeForPackage(QuizFactory.class);

    private static JFrame quizFrame;

    private final String type;
    private final DomainModel domain;
    private final RenderContext.ReferenceOpener links;
    private final boolean configuredGrouping;
    private final Map<String, ? extends Viewable> viewables;
    private final List<Viewable> instances;
    private final GroupView rootView;
    private final RenderContext instanceContext = new RenderContext();

    record QuizSource(
            String type,
            List<Viewable> instances,
            Map<String, Viewable> viewables,
            ViewableGroup<?> root,
            boolean configuredGrouping) {}

    public static void showQuizSelector() {
        List<DomainEntry> configured = DomainCatalog.configured();
        JFrame frame = new JFrame("Select Quiz Source");
        frame.setLayout(new BoxLayout(frame.getContentPane(), BoxLayout.Y_AXIS));

        ButtonGroup group = new ButtonGroup();

        JPanel optionsPanel = new JPanel();
        optionsPanel.setLayout(new BoxLayout(optionsPanel, BoxLayout.Y_AXIS));
        optionsPanel.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        String lastDomain = PREFS.get(PREF_LAST_DOMAIN, "");

        java.awt.Font optionFont = new java.awt.Font(
                java.awt.Font.SANS_SERIF,
                java.awt.Font.PLAIN,
                22
        );

        for (int i = 0; i < configured.size(); i++) {
            DomainEntry option = configured.get(i);
            String label = option.name();
            JRadioButton radioButton = new JRadioButton(label);
            radioButton.setFont(optionFont);
            radioButton.setActionCommand(String.valueOf(i));
            radioButton.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            group.add(radioButton);
            optionsPanel.add(radioButton);

            if (option.name().equals(lastDomain)
                    || (lastDomain.isBlank() && i == 0)) {
                radioButton.setSelected(true);
            }
        }
        if (!configured.isEmpty() && group.getSelection() == null) {
            group.getElements().nextElement().setSelected(true);
        }

        if (configured.isEmpty()) {
            JLabel empty = new JLabel("<html>No configured domain is available.<br>"
                    + "Build a domain in Unified Workbench, then reopen QuizApp."
                    + "<br>QuizFactory reads "
                    + escapeHtml(DatasetRegistry.defaultFile().getPath()) + ".</html>");
            empty.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
            optionsPanel.add(empty);
        }

        JScrollPane optionsScrollPane = new JScrollPane(optionsPanel);
        optionsScrollPane.setPreferredSize(new Dimension(900, 420));

        JPanel buttonPanel = getButtonPanel(optionFont, group, configured, frame);

        frame.add(optionsScrollPane, BorderLayout.CENTER);
        frame.add(buttonPanel);

        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setPreferredSize(new Dimension(600, 400));
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setResizable(true);
        frame.setVisible(true);
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }

        return s
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static JPanel getButtonPanel(
            Font optionFont, ButtonGroup group,
            List<DomainEntry> configured, JFrame selectorFrame) {
        JButton startButton = new JButton("Load selected domain");
        startButton.setFont(optionFont);
        startButton.setEnabled(!configured.isEmpty());

        startButton.addActionListener(e -> {
            if (quizFrame != null && quizFrame.isDisplayable()) {
                quizFrame.setVisible(true);
                quizFrame.toFront();
                quizFrame.requestFocus();
                return;
            }

            if (group.getSelection() == null) return;
            int index = Integer.parseInt(group.getSelection().getActionCommand());
            DomainEntry selected = configured.get(index);
            PREFS.put(PREF_LAST_DOMAIN, selected.name());
            if (!Dialogs.confirmPersistence(
                    selectorFrame, "Load domain", selected.loadDescription())) return;

            startButton.setText("Loading \"" + selected.name() + "\"…");
            startButton.setEnabled(false);
            new SwingWorker<DomainModel, Void>() {
                @Override protected DomainModel doInBackground() throws Exception {
                    return selected.opener().open();
                }

                @Override protected void done() {
                    try {
                        DomainModel loaded = get();
                        quizFrame = showQuizzes(selected.name(), loaded);
                        startButton.setText("Show \"" + selected.name() + "\"");
                        quizFrame.addWindowListener(new WindowAdapter() {
                            @Override public void windowClosed(WindowEvent event) {
                                quizFrame = null;
                                startButton.setText("Load selected domain");
                                startButton.setEnabled(true);
                            }
                        });
                    } catch (Exception ex) {
                        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                        JOptionPane.showMessageDialog(selectorFrame,
                                "Could not load domain \"" + selected.name()
                                        + "\":\n" + cause.getMessage(),
                                "Load domain failed", JOptionPane.ERROR_MESSAGE);
                        startButton.setText("Load selected domain");
                    } finally {
                        startButton.setEnabled(true);
                    }
                }
            }.execute();
        });

        JPanel buttonPanel = new JPanel();
        buttonPanel.setBorder(BorderFactory.createEmptyBorder(8, 12, 12, 12));
        buttonPanel.add(startButton);
        return buttonPanel;
    }

    private QuizFactory(DomainModel domain, String type, RenderContext.ReferenceOpener links) {
        this.domain = java.util.Objects.requireNonNull(domain, "domain");
        this.links = links;
        QuizSource source = sourceFor(domain, type);
        this.type = source.type();
        this.viewables = source.viewables();
        this.instances = source.instances();
        this.configuredGrouping = source.configuredGrouping();
        instanceContext.setFieldSchemaResolver(this::fieldSchemaFor);
        instanceContext.setTypeSchemaResolver(domain::fieldSchema);
        this.rootView = new GroupView(source.root(), instanceContext, type,
                domain.configSample(type), domain.fieldTypes(type), DomainSchemas.subtypeConfigs(domain, type));
    }

    private objectview.field.FieldSchema fieldSchemaFor(Viewable value) {
        if (value == null) return null;
        String actual = domain.mostSpecificClass(value);
        return domain.fieldSchema(actual == null ? value.typeName() : actual);
    }

    static QuizSource sourceFor(DomainModel domain, String type) {
        if (domain == null) throw new IllegalArgumentException("Domain is required");
        if (type == null || !domain.quizInputTypes().contains(type)) {
            throw new IllegalArgumentException(
                    "Class \"" + type + "\" is not a quiz input in this domain");
        }
        // Keep a read-only view rather than copying the reference array before the
        // real quiz index is built. History's served classes can exceed 100,000 rows.
        List<Viewable> instances = java.util.Collections.unmodifiableList(
                domain.instancesOf(type));
        if (instances.isEmpty()) {
            throw new IllegalArgumentException(
                    "Class \"" + type + "\" has no saved instances");
        }
        java.util.LinkedHashMap<String, Viewable> byId = new java.util.LinkedHashMap<>();
        for (Viewable instance : instances) {
            if (instance == null || instance.getIdentifier() == null) {
                throw new IllegalArgumentException(
                        "Class \"" + type + "\" contains an instance without an identifier");
            }
            byId.putIfAbsent(instance.getIdentifier(), instance);
        }
        ViewableGroup<?> configuredRoot = ConfiguredGroups.forClass(domain, type, instances);
        ViewableGroup<?> root = configuredRoot;
        if (root == null) {
            domain.group.ViewableGroup flat = new domain.group.ViewableGroup("All " + type);
            instances.forEach(instance -> flat.addMember(instance, false));
            root = flat;
        }
        return new QuizSource(type, instances,
                java.util.Collections.unmodifiableMap(byId), root,
                configuredRoot != null);
    }

    static ViewConfigEditor fieldEditor(
            DomainModel domain, String type, boolean answer) {
        ViewConfig config = new ViewConfig();
        config.setAddListener(!answer);
        config.setThumb(answer);
        Viewable sample = domain.configSample(type);
        if (answer) {
            // An answer starts as the instance's display name alone; other fields
            // are added by ticking them. The question side starts with every field.
            config.setAllFields(false);
            config.addField(displayKey(sample), ViewConfig.leaf());
        }
        return fieldEditor(domain, type, config, sample);
    }

    private static ViewConfigEditor fieldEditor(DomainModel domain, String type, ViewConfig config, Viewable sample) {
        // Object fields and their children are independent selections. DISPLAY is an
        // ordinary child field: checking Person.spouse selects the object-field caption
        // only, until the reader explicitly checks spouse.Display label or another
        // nested field.
        TypeShape shape = sample == null ? TypeShape.of(domain.fieldTypes(type), type)
                : TypeShape.of(sample, domain.fieldSchema(type), domain::fieldSchema);
        ViewConfigEditor editor = new ViewConfigEditor(config, true, sample);
        editor.setConfigRows(config, sample, TypeShape.fieldTypes(QuizInputs.fieldChoices(shape)),
                domain.structuralFields(type));
        return editor;
    }

    private static String displayKey(Viewable sample) {
        return sample == null
                ? objectview.field.ViewableContractFieldSet.DISPLAY_KEY
                : objectview.field.ViewableContractFieldSet.displayKey(
                        objectview.field.FieldSet.of(sample));
    }

    /**
     * Keeps question and answer fields disjoint while a quiz type requires it: every
     * field ticked on {@code changed} that is also ticked on {@code other} is unticked
     * on {@code other}, visibly, as unticking its box would.
     *
     * @return the fields unticked on {@code other}
     */
    static List<FieldPath> keepDisjoint(
            ViewConfigEditor changed, ViewConfigEditor other) {
        List<FieldPath> changedFields = changed.selectedFieldPaths();
        List<FieldPath> otherFields = other.selectedFieldPaths();
        Set<FieldPath> overlap = new java.util.LinkedHashSet<>(changedFields);
        overlap.retainAll(new java.util.HashSet<>(otherFields));
        // When nested fields are selected, compare those concrete paths rather than
        // treating their parent object field as a duplicate of every child. Unticking
        // a child leaves the independently selected parent caption intact.
        overlap.removeIf(path -> changed.isObjectFieldPath(path)
                || other.isObjectFieldPath(path));
        return other.uncheckFieldPaths(overlap);
    }

    private ViewConfigEditor fieldEditor(boolean answer) {
        return fieldEditor(domain, type, answer);
    }

    private static JFrame showQuizzes(String domainName, DomainModel domain) {
        JFrame frame = new JFrame("Quiz - " + domainName);
        var tabs = new JTabbedPane();
        tabs.addTab("Create quiz", domainSetupPanel(domain, LinkedInstancesWindow.forDomain(domainName, domain)));
        var savedTab = new JPanel(new BorderLayout());
        tabs.addTab("Saved quizzes", savedTab);
        tabs.addChangeListener(event -> {
            if (tabs.getSelectedComponent() != savedTab || savedTab.getComponentCount() != 0) return;
            savedTab.add(savedQuizEditor(DomainStorage.inDefaultLocation(), domainName, domain));
            savedTab.revalidate();
            savedTab.repaint();
        });
        frame.setContentPane(tabs);
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setPreferredSize(new Dimension(1400, 900));
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        return frame;
    }

    static SavedQuizEditor savedQuizEditor(DomainStorage storage, String name, DomainModel domain) {
        var service = SavedQuizzes.forDomain(storage, name, domain);
        return new SavedQuizEditor(name, domain, service,
                (type, config) -> fieldEditor(domain, type, config, domain.configSample(type)));
    }

    static JPanel domainSetupPanel(DomainModel domain) {
        return domainSetupPanel(domain, null);
    }

    /** {@code links} follows links to other domains from every quiz of this domain; it
     *  is shared so one inspection window serves them all. */
    static JPanel domainSetupPanel(DomainModel domain, RenderContext.ReferenceOpener links) {
        JPanel panel = new JPanel(new BorderLayout());
        List<QuizClass> classes = QuizInputs.classes(domain);
        JComboBox<QuizClass> picker = new JComboBox<>(classes.toArray(QuizClass[]::new));
        picker.setName("quiz.inputClass");
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JLabel label = new JLabel("Quiz class:");
        label.setLabelFor(picker);
        row.add(label);
        row.add(picker);
        panel.add(row, BorderLayout.NORTH);
        JPanel configuration = new JPanel(new BorderLayout());
        panel.add(configuration, BorderLayout.CENTER);

        // Keep only the active class's setup, not one potentially large instance
        // view and quiz pool for every class the reader visits.
        Runnable select = () -> {
            QuizClass selected = (QuizClass) picker.getSelectedItem();
            configuration.removeAll();
            if (selected == null) {
                configuration.add(new JLabel("  No quiz input classes with saved instances in this domain."),
                        BorderLayout.NORTH);
            } else {
                configuration.add(new QuizFactory(domain, selected.name(), links).classSetupPanel(picker));
            }
            configuration.revalidate();
            configuration.repaint();
        };
        picker.addItemListener(event -> {
            if (event.getStateChange() == ItemEvent.SELECTED) select.run();
        });
        select.run();
        return panel;
    }

    private JPanel classSetupPanel(JComboBox<?> classPicker) {
        ViewConfigEditor queryEditor = fieldEditor(false);
        ViewConfigEditor answerEditor = fieldEditor(true);
        var hintEditor = new AtomicReference<ViewConfigEditor>();

        JPanel queryEditorPanel = new JPanel();
        queryEditorPanel.setLayout(new BoxLayout(queryEditorPanel, BoxLayout.Y_AXIS));
        queryEditorPanel.setBorder(BorderFactory.createTitledBorder("Query fields"));
        queryEditorPanel.add(new JScrollPane(queryEditor));
        JCheckBox hideQueryLinks = hideInstanceLinksChoice();
        queryEditorPanel.add(hideQueryLinks);
        JLabel categoryFieldNotice = new JLabel();
        categoryFieldNotice.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        categoryFieldNotice.setVisible(false);
        queryEditorPanel.add(categoryFieldNotice);
        String categorizeUnavailable = quizTypeUnavailableReason(
                QuizAnswerType.CATEGORIZE, type, configuredGrouping);
        if (categorizeUnavailable != null) {
            JLabel noGroups = new JLabel(categorizeUnavailable);
            noGroups.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            queryEditorPanel.add(noGroups);
        }

        JPanel answerEditorPanel = new JPanel();
        answerEditorPanel.setLayout(new BoxLayout(answerEditorPanel, BoxLayout.Y_AXIS));
        answerEditorPanel.setBorder(BorderFactory.createTitledBorder("Answer fields"));
        answerEditorPanel.add(new JScrollPane(answerEditor));
        JCheckBox hideAnswerLinks = hideInstanceLinksChoice();
        hideAnswerLinks.setEnabled(false);
        answerEditorPanel.add(hideAnswerLinks);

        var connections = new QuizConnectionEditor(connectionFields());
        var moveMode = new JComboBox<>(MoveMode.values());
        var moveLabel = new JLabel("Move selection");
        moveLabel.setLabelFor(moveMode);
        var moveSettings = new JPanel(new FlowLayout(FlowLayout.LEFT));
        moveSettings.add(moveLabel);
        moveSettings.add(moveMode);
        var connectionsPanel = new JPanel(new BorderLayout());
        connectionsPanel.add(moveSettings, BorderLayout.NORTH);
        connectionsPanel.add(new JScrollPane(connections), BorderLayout.CENTER);
        var fieldTabs = new JTabbedPane();
        fieldTabs.addTab("Answers", answerEditorPanel);
        var hintPanel = new JPanel(new BorderLayout());
        hintPanel.add(new JLabel("Choose one optional field to reveal as a hint."), BorderLayout.NORTH);
        fieldTabs.addTab("Hint", hintPanel);
        fieldTabs.addChangeListener(event -> {
            if (fieldTabs.getSelectedComponent() != hintPanel || hintEditor.get() != null) return;
            var editor = fieldEditor(domain, type, ViewConfig.leaf(), domain.configSample(type));
            hintEditor.set(editor);
            hintPanel.add(new JScrollPane(editor), BorderLayout.CENTER);
            hintPanel.revalidate();
        });

        JSplitPane configSplit = new JSplitPane(
                JSplitPane.HORIZONTAL_SPLIT,
                queryEditorPanel,
                fieldTabs
        );
        configSplit.setResizeWeight(0.5);
        configSplit.setOneTouchExpandable(true);

        JPanel groupPanel = instanceBrowser();
        configSplit.setPreferredSize(new Dimension(540, 800));
        groupPanel.setPreferredSize(new Dimension(820, 800));
        configSplit.setMinimumSize(new Dimension());
        groupPanel.setMinimumSize(new Dimension());
        JSplitPane mainSplit = SplitPaneUtils.horizontal(configSplit, groupPanel, 0.4);
        mainSplit.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        ButtonGroup group = new ButtonGroup();

        JButton createQuizButton = getCreateQuizButton(
                group, queryEditor, answerEditor, connections, hintEditor, categoryFieldNotice,
                hideQueryLinks, hideAnswerLinks, moveMode);
        createQuizButton.addPropertyChangeListener("enabled",
                event -> classPicker.setEnabled(createQuizButton.isEnabled()));

        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.add(mainSplit);

        for (QuizAnswerType type : QuizAnswerType.values()) {
            JRadioButton radioButton = new JRadioButton(type == QuizAnswerType.SIXDEGREES ? "Six Degrees" : type.name());
            radioButton.setActionCommand(type.name());
            String unavailable = quizTypeUnavailableReason(
                    type, this.type, configuredGrouping);
            if (unavailable != null) {
                radioButton.setEnabled(false);
                radioButton.setToolTipText(unavailable);
            }
            radioButton.addActionListener(event -> {
                boolean sixDegrees = type == QuizAnswerType.SIXDEGREES;
                queryEditorPanel.setBorder(BorderFactory.createTitledBorder(sixDegrees ? "Card fields" : "Query fields"));
                fieldTabs.setComponentAt(0, sixDegrees ? connectionsPanel : answerEditorPanel);
                fieldTabs.setTitleAt(0, sixDegrees ? "Connections" : "Answers");
                hideAnswerLinks.setEnabled(type.requiresDisjointQuestionAndAnswerFields());
                updateFieldExclusions(group, queryEditor, connections, categoryFieldNotice);
                // Choosing a type that needs disjoint fields resolves an existing
                // overlap in favour of the answer, the smaller deliberate choice.
                if (requiresDisjoint(group)) keepDisjoint(answerEditor, queryEditor);
            });
            group.add(radioButton);
            panel.add(radioButton);
        }

        // Ticking a field on one side unticks it on the other while the chosen quiz
        // type needs disjoint question and answer fields.
        queryEditor.setChangeListener(() -> {
            if (requiresDisjoint(group)) keepDisjoint(queryEditor, answerEditor);
        });
        answerEditor.setChangeListener(() -> {
            if (requiresDisjoint(group)) keepDisjoint(answerEditor, queryEditor);
        });
        connections.onChange(() -> updateFieldExclusions(group, queryEditor, connections, categoryFieldNotice));

        rootView.setSelectionHandler(selected -> updateFieldExclusions(
                group, queryEditor, connections, categoryFieldNotice));

        panel.add(createQuizButton);
        return panel;
    }

    private JPanel instanceBrowser() {
        Action sourceFields = new AbstractAction("Show source fields") {
            @Override public void actionPerformed(ActionEvent event) {
                instanceContext.showSourceFields(Boolean.TRUE.equals(getValue(SELECTED_KEY)));
            }
        };
        sourceFields.putValue(Action.SELECTED_KEY, true);
        var search = new MultiSearchBar(List.of(), instanceContext, sourceFields);
        rootView.coordinateSearch(type, engine -> search.showEngines(engine == null ? List.of() : List.of(engine)));

        var controls = new JPanel(new BorderLayout());
        var navigation = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        navigation.add(new JButton(instanceContext.backAction()));
        controls.add(navigation, BorderLayout.NORTH);
        controls.add(search, BorderLayout.CENTER);
        var browser = new JPanel(new BorderLayout());
        browser.add(controls, BorderLayout.NORTH);
        browser.add(rootView, BorderLayout.CENTER);
        return browser;
    }

    private static JCheckBox hideInstanceLinksChoice() {
        JCheckBox choice = new JCheckBox("Hide links to instances");
        choice.setToolTipText("Keep the words and external links, but make instance mentions"
                + " non-clickable on this side of the quiz.");
        return choice;
    }

    static String quizTypeUnavailableReason(
            QuizAnswerType quizType, String className, boolean configuredGrouping) {
        return quizType == QuizAnswerType.CATEGORIZE && !configuredGrouping
                ? "Categorize is unavailable: class \"" + className
                        + "\" has no saved group root."
                : null;
    }

    private List<QuizInputs.ConnectionField> connectionFields() {
        var sample = domain.configSample(type);
        var shape = sample == null ? TypeShape.of(domain.fieldTypes(type), type)
                : TypeShape.of(sample, domain.fieldSchema(type), domain::fieldSchema);
        return QuizInputs.connectionFields(shape);
    }

    private void updateFieldExclusions(
            ButtonGroup quizTypes,
            ViewConfigEditor queryEditor,
            QuizConnectionEditor connections,
            JLabel notice) {
        var quizType = selectedQuizType(quizTypes);
        if (quizType == QuizAnswerType.SIXDEGREES) {
            queryEditor.setExcludedFieldPaths(connections.rules().stream().map(ConnectionRule::field)
                    .collect(java.util.stream.Collectors.toSet()));
            notice.setVisible(false);
            return;
        }
        Set<FieldPath> excluded = categorizeExcludedFields(quizType, rootView.selectedGroup());
        queryEditor.setExcludedFieldPaths(excluded);
        if (excluded.isEmpty()) {
            notice.setText("");
            notice.setVisible(false);
        } else {
            String fields = excluded.stream().map(FieldPath::dotted)
                    .collect(java.util.stream.Collectors.joining(", "));
            notice.setText("Categorize excludes the category field from questions: "
                    + fields);
            notice.setVisible(true);
        }
    }

    private static boolean requiresDisjoint(ButtonGroup group) {
        QuizAnswerType type = selectedQuizType(group);
        return type != null && type.requiresDisjointQuestionAndAnswerFields();
    }

    private static QuizAnswerType selectedQuizType(ButtonGroup group) {
        return group == null || group.getSelection() == null ? null
                : QuizAnswerType.valueOf(group.getSelection().getActionCommand());
    }

    static Set<FieldPath> categorizeExcludedFields(
            QuizAnswerType type,
            objectview.group.ViewableGroup<?> selectedGroup) {
        return type == QuizAnswerType.CATEGORIZE
                ? FacetGroup.fieldPathOf(selectedGroup)
                        .map(Set::of).orElseGet(Set::of)
                : Set.of();
    }

    static String fieldSelectionProblem(
            QuizAnswerType type,
            java.util.Collection<FieldPath> questionFields,
            java.util.Collection<FieldPath> answerFields) {
        return type != null && type.requiresDisjointQuestionAndAnswerFields()
                ? QuizInputs.disjointFieldProblem(questionFields, answerFields)
                : null;
    }

    private JButton getCreateQuizButton(ButtonGroup group,
                                        ViewConfigEditor queryEditor,
                                        ViewConfigEditor answerEditor,
                                        QuizConnectionEditor connections,
                                        AtomicReference<ViewConfigEditor> hintEditor,
                                        JLabel categoryFieldNotice,
                                        JCheckBox hideQueryLinks,
                                        JCheckBox hideAnswerLinks,
                                        JComboBox<MoveMode> moveMode) {
        JButton createQuizButton = new JButton("Create quiz");
        createQuizButton.addActionListener(e -> {
            if (group.getSelection() == null) {
                JOptionPane.showMessageDialog(quizFrame, "Quiz type is not selected.");
                return;
            }
            ViewableGroup<?> selectedGroup = rootView.selectedGroup();

            // Read the editor only after applying the current quiz/group policy. This
            // keeps creation and the visible list of allowed fields on one answer.
            updateFieldExclusions(
                    group, queryEditor, connections, categoryFieldNotice);

            ViewConfig queryConfig = queryEditor.getConfig().copy();
            ViewConfig answerConfig = answerEditor.getConfig().copy();
            if (hideQueryLinks.isSelected()) queryConfig.instanceTextLinksVisible(false);
            if (hideAnswerLinks.isEnabled() && hideAnswerLinks.isSelected()) {
                answerConfig.instanceTextLinksVisible(false);
            }

            QuizAnswerType answerType = QuizAnswerType.valueOf(
                    group.getSelection().getActionCommand());
            String overlap = fieldSelectionProblem(
                    answerType, queryEditor.selectedFieldPaths(),
                    answerEditor.selectedFieldPaths());
            if (overlap != null) {
                JOptionPane.showMessageDialog(
                        quizFrame, overlap, "Question and answer fields overlap",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }

            queryConfig.setAddListener(false);
            answerConfig.setAddListener(false);

            Quiz quiz;
            try {
                var rules = connections.rules();
                var hint = configuredHint(hintEditor.get(), queryConfig, answerConfig, answerType, selectedGroup,
                        rules.stream().map(ConnectionRule::field).toList());
                quiz = createQuiz(queryConfig, answerConfig, answerType,
                        selectedGroup, viewables, rules, moveMode.getItemAt(moveMode.getSelectedIndex()));
                if (hint != null) quiz.setHint(hint.path(), hint.config());
            } catch (RuntimeException failure) {
                showQuizCreationFailure(failure);
                return;
            }
            process.swing.SwingActionRunner.run(
                    createQuizButton, "Preparing quiz…", quizFrame,
                    quiz::prepareQuiz,
                    problem -> {
                        if (problem == null) quiz.show();
                        else JOptionPane.showMessageDialog(quizFrame, problem);
                    },
                    this::showQuizCreationFailure);
        });
        return createQuizButton;
    }

    private record HintSelection(FieldPath path, ViewConfig config) { }

    private HintSelection configuredHint(ViewConfigEditor editor, ViewConfig query, ViewConfig answer,
            QuizAnswerType mode, ViewableGroup<?> group, List<FieldPath> connections) {
        if (editor == null || editor.selectedFieldPaths().isEmpty()) return null;
        var shape = TypeShape.of(domain.configSample(type), domain.fieldSchema(type), domain::fieldSchema);
        var config = ViewConfigDesugar.preparedSelection(editor.getConfig().copy(), shape);
        var selected = LiteralPaths.selection(config, shape, false);
        if (selected.size() != 1 || LiteralPaths.leaves(config, shape).size() != 1) {
            throw new IllegalArgumentException("Choose one value field for the hint.");
        }
        FieldPath path = selected.getFirst().path();
        var blocked = switch (mode) {
            case CATEGORIZE -> categorizeExcludedFields(mode, group);
            case SIXDEGREES -> connections;
            default -> LiteralPaths.leaves(ViewConfigDesugar.preparedSelection(answer, shape), shape)
                    .stream().map(PathInfo::path).toList();
        };
        var prompt = LiteralPaths.leaves(ViewConfigDesugar.preparedSelection(query, shape), shape)
                .stream().map(PathInfo::path);
        if (QuizHints.overlaps(path, Stream.concat(prompt, blocked.stream()).toList())) {
            throw new IllegalArgumentException("Choose a hint field that is separate from the question, answer and connection fields.");
        }
        config.setAddListener(false);
        config.instanceTextLinksVisible(query.showsInstanceTextLinks());
        return new HintSelection(path, config);
    }

    private void showQuizCreationFailure(Throwable failure) {
        JOptionPane.showMessageDialog(quizFrame,
                "Could not create quiz:\n" + failure.getMessage(),
                "Create quiz failed", JOptionPane.ERROR_MESSAGE);
    }

    private Quiz createQuiz(ViewConfig queryConfig,
                            ViewConfig answerConfig,
                            QuizAnswerType answerType,
                            ViewableGroup<?> selectedGroup,
                            Map<String, ? extends Viewable> viewables,
                            List<ConnectionRule> connections,
                            MoveMode moveMode) {
        Quiz quiz = switch (answerType) {
            case ABCD, LIST ->
                    new QuizListABCD(queryConfig, answerConfig, answerType,
                                     selectedGroup, viewables, true);
            case PAIRING ->
                    new QuizPairs(queryConfig, answerConfig, selectedGroup,
                                  viewables, true);
            case CATEGORIZE -> new QuizCategorize(queryConfig, selectedGroup,
                                                  viewables, true);
            case SIXDEGREES -> new QuizSixDegrees(queryConfig, selectedGroup, viewables, instances, connections, moveMode);
            default -> throw new IllegalArgumentException();
        };
        quiz.setSchemas(this::fieldSchemaFor, domain::fieldSchema);
        quiz.setReferenceOpener(links);
        return quiz;
    }
}

enum QuizAnswerType {
    LIST(true),
    ABCD(true),
    PAIRING(true),
    CATEGORIZE(false),
    SIXDEGREES(false);

    private final boolean disjointQuestionAndAnswerFields;

    QuizAnswerType(boolean disjointQuestionAndAnswerFields) {
        this.disjointQuestionAndAnswerFields = disjointQuestionAndAnswerFields;
    }

    boolean requiresDisjointQuestionAndAnswerFields() {
        return disjointQuestionAndAnswerFields;
    }
}
