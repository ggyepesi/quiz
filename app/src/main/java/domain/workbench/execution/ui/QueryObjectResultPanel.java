package domain.workbench.execution.ui;

import domain.curation.Curatable;
import domain.transform.ui.GroupEditingActions;
import java.util.function.BooleanSupplier;
import domain.DomainModel;
import domain.DomainSchemas;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import domain.workbench.ui.InstanceMultiView;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.LinkedDomains.CardIndex;
import wikidata.ui.WikidataLinks;

import objectview.demo.MultiView;
import objectview.render.GroupView;
import objectview.render.RenderContext;
import objectview.Viewable;
import objectview.search.CoordinatedSearchSection;
import objectview.search.SearchPanel;
import objectview.search.SearchTabMarker;
import objectview.view.SearchableView;
import process.swing.DetachablePanel;
import work.QueryResultSink;
import wikidata.explore.query.result.ObjectQueryResult;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.prefs.Preferences;

public class QueryObjectResultPanel
        extends JPanel
        implements QueryResultSink<ObjectQueryResult> {

    public enum ViewMode {
        SEARCH_PANEL,
        TYPE_PANEL_DEMO
    }

    private static final int MAX_CARDS = Integer.MAX_VALUE;

    private ViewMode viewMode = ViewMode.SEARCH_PANEL;
    private final Component detachedSectionOwner;

    private final JPanel holder =
            new JPanel(new BorderLayout());

    private RenderContext activeContext;
    private Action sourceFieldsAction;
    private RenderContext.ReferenceOpener referenceOpener;
    private boolean indexReferenceTargets;
    private CardIndex referenceTargets;
    private final List<JButton> resultActions = new ArrayList<>();
    private boolean resultActionsEnabled = true;
    /** The sections this panel currently shows, not a selection owned by its caller. */
    private Map<String, List<Viewable>> displayedObjectsByType = Map.of();
    private int classesPerTab = MultiView.DEFAULT_SECTIONS_PER_TAB;
    /** Presentation state for this result window. It is deliberately neither project
     * data nor instance data. Storing the exceptions means a new class starts visible. */
    private final Set<String> hiddenClassSections = new LinkedHashSet<>();
    private java.util.function.Consumer<Set<String>> hiddenClassSectionsListener =
            ignored -> { };
    private Runnable displayedObjectsListener = () -> { };
    private java.util.function.Function<Viewable, JComponent> cardDecorator =
            ignored -> null;
    private RenderContext.CollectionPreview collectionPreview;
    private Map<String, ConfiguredGroups.Binding> configuredGroups = Map.of();
    private Function<String, Preferences> groupFocusPreferences;
    private BooleanSupplier mayEditGroupMembership;
    private Runnable groupMembershipChanged;
    /** The domain whose class schemas type the shown sections; when set, each section's
     *  fields are enumerated from its class schema, never from an instance or the Java
     *  carrier class (WikidataDynamicObject). */
    private DomainModel schemaDomain;
    private GeneratedProjectModel mapModel;
    private Supplier<SourceRuntimeServices> mapServices;
    private Function<Viewable, MapViewOperation.LinkedCard> mapContextTarget = ignored -> null;
    private final Map<String, objectview.field.FieldSchema> cardSchemas = new LinkedHashMap<>();
    private Map<String, Set<String>> unusedSourceFields = Map.of();

    public QueryObjectResultPanel() {
        this(null);
    }

    QueryObjectResultPanel(Component detachedSectionOwner) {
        super(new BorderLayout());
        this.detachedSectionOwner = detachedSectionOwner;
        add(holder, BorderLayout.CENTER);
    }

    Component detachedSectionOwner() { return detachedSectionOwner; }

    void referenceOpener(RenderContext.ReferenceOpener opener) {
        referenceOpener = opener;
        if (activeContext != null) activeContext.setReferenceOpener(opener);
    }

    /** The owning project's targets include cards in hidden class sections. */
    void indexReferenceTargets() { indexReferenceTargets = true; }

    Optional<Viewable> referenceTarget(String type, String id) {
        return referenceTargets == null ? Optional.empty() : referenceTargets.find(type, id);
    }

    public RenderContext activeRenderContext() {
        return activeContext;
    }

    void sourceFieldsAction(Action action) {
        sourceFieldsAction = action;
        refreshSourceFieldVisibility();
    }

    void refreshSourceFieldVisibility() {
        if (activeContext != null) activeContext.showSourceFields(showsSourceFields());
    }

    private boolean showsSourceFields() {
        return sourceFieldsAction == null
                || Boolean.TRUE.equals(sourceFieldsAction.getValue(Action.SELECTED_KEY));
    }

    /**
     * The exact class sections and roots currently displayed in this panel.
     *
     * <p>Actions placed beside this view must use this rather than an unrelated
     * configuration-tree selection. The lists are the section roots, not objects
     * rediscovered by walking their references.
     */
    public Map<String, List<Viewable>> displayedObjectsByType() {
        return displayedObjectsByType;
    }

    public void onDisplayedObjectsChanged(Runnable listener) {
        displayedObjectsListener = listener == null ? () -> { } : listener;
    }

    /** Restores presentation preferences without reporting a user action. */
    public void hiddenClassSections(Collection<String> hidden) {
        hiddenClassSections.clear();
        if (hidden != null) hidden.stream()
                .filter(name -> name != null && !name.isBlank())
                .forEach(hiddenClassSections::add);
    }

    public Set<String> hiddenClassSections() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(hiddenClassSections));
    }

    public void onHiddenClassSectionsChanged(
            java.util.function.Consumer<Set<String>> listener) {
        hiddenClassSectionsListener = listener == null ? ignored -> { } : listener;
    }

    /** Optional presentation-only title decoration. Datasource provenance is a field. */
    public void cardDecorator(
            java.util.function.Function<Viewable, JComponent> decorator) {
        cardDecorator = decorator == null ? ignored -> null : decorator;
    }

    void collectionCharts(GeneratedProjectModel model, DomainModel domain) {
        collectionPreview = PairedCollectionChart.previews(model, domain);
    }

    public void viewMode(ViewMode viewMode) {
        this.viewMode =
                viewMode == null ? ViewMode.SEARCH_PANEL : viewMode;
    }

    public void clear() {
        resultActions.clear();
        activeContext = null;
        referenceTargets = null;
        displayedObjectsByType = Map.of();
        hiddenClassSections.clear();
        holder.removeAll();
        holder.repaint();
        displayedObjectsListener.run();
    }

    public void setResultActionsEnabled(boolean enabled) {
        resultActionsEnabled = enabled;
        resultActions.forEach(button -> button.setEnabled(enabled));
    }

    private JButton resultAction(String label) {
        JButton button = new JButton(label);
        button.setEnabled(resultActionsEnabled);
        resultActions.add(button);
        return button;
    }

    /** The domain whose class schemas the shown instances are rendered with, or
     *  {@code null} to use each object's own. */
    public void schemaDomain(domain.DomainModel domain) {
        schemaDomain = domain;
        cardSchemas.clear();
        unusedSourceFields = domain == null ? Map.of() : UnusedSourceFields.byClass(domain);
    }

    DomainModel schemaDomain() { return schemaDomain; }

    void mapServices(Supplier<SourceRuntimeServices> services) {
        mapServices = services;
        cardSchemas.clear();
    }

    void mapContextTargets(Function<Viewable, MapViewOperation.LinkedCard> resolver) {
        mapContextTarget = resolver;
        cardSchemas.clear();
    }

    MapViewOperation.LinkedCard mapCard(String type, Viewable card) {
        return mapModel == null || schemaDomain == null ? null
                : OpenMapFields.linkedCard(mapModel, schemaDomain, type, card);
    }

    void mapConfiguration(GeneratedProjectModel model) {
        mapModel = model;
        cardSchemas.clear();
    }

    private objectview.field.FieldSchema cardSchema(String type) {
        if (mapServices == null || mapModel == null) return schemaDomain.fieldSchema(type);
        return cardSchemas.computeIfAbsent(type,
                key -> OpenMapFields.schema(mapModel, schemaDomain, key, mapServices, mapContextTarget));
    }

    private objectview.viewconfig.FieldTypeSource cardFieldTypes(String type) {
        return DomainSchemas.fieldTypes(this::cardSchema, type);
    }

    /** Opts a project instances window into the shared group focus controls. */
    /** Only the owning project exposes edits, while linked tabs remain inspectors. */
    public void editGroupMembership(BooleanSupplier mayEdit, Runnable changed) {
        mayEditGroupMembership = mayEdit;
        groupMembershipChanged = changed;
    }

    void groupFocusPreferences(Function<String, Preferences> preferences) {
        groupFocusPreferences = preferences;
    }

    private Set<String> hiddenFields(String type) {
        Set<String> hidden = new LinkedHashSet<>(schemaDomain.structuralFields(type));
        hidden.addAll(unusedSourceFields.getOrDefault(type, Set.of()));
        return hidden;
    }

    /** The explicit group-class presentations for the result currently being shown. */
    public void configuredGroups(
            Collection<ConfiguredGroups.Binding> bindings) {
        Map<String, ConfiguredGroups.Binding> byClass = new LinkedHashMap<>();
        if (bindings != null) {
            for (ConfiguredGroups.Binding binding : bindings) {
                if (binding != null && binding.root() != null) {
                    byClass.put(groupSectionKey(binding.memberClass()), binding);
                }
            }
        }
        configuredGroups = Collections.unmodifiableMap(byClass);
    }

    static String groupSectionKey(String memberClass) { return "groups:" + memberClass; }

    /**
     * A result on its own, with no peer sections beside it.
     *
     * <p>The peers are NOT remembered from the last call. They belong to the caller that
     * knows what is currently true — for graph annotations, the window that reads the
     * panel's results at the moment it opens. Held here instead, a run accepted after a
     * graph result was shown redrew the new instances beside the previous run's
     * annotation tabs, and a result discarded by a configuration change came back the
     * next time anything arrived.
     */
    @Override
    public void accept(ObjectQueryResult result) {
        acceptGrouped(result, Map.of());
    }

    /** Saved roots are already classified; unlike query results, they need no reference walk. */
    public void acceptSavedRoots(Map<String, List<Viewable>> roots, Map<String, GroupedSection> peers) {
        acceptGrouped(null, roots, peers);
    }

    /**
     * One peer section: a class shown beside the result's own types, optionally
     * partitioned into subtabs. Peers are roots in their own right — unlike references
     * reached while walking a generated instance, they must not pull their private
     * object graph into another class's section. Graph-constraint annotations use this.
     */
    public record GroupAction(String label, Runnable apply) {
        public GroupAction {
            label = label == null || label.isBlank() ? "Apply" : label;
            java.util.Objects.requireNonNull(apply, "apply");
        }
    }

    public record GroupedSection(
            List<Viewable> all, Map<String, List<Viewable>> partitions,
            List<GroupAction> actions,
            List<process.swing.workflow.ProcessWorkflowResults.SelectionAction> selectionActions,
            Viewable shapeSample,
            java.util.function.Function<Viewable, JComponent> decoration) {
        public GroupedSection {
            selectionActions = selectionActions == null ? List.of() : List.copyOf(selectionActions);
            all = all == null ? List.of() : List.copyOf(all);
            Map<String, List<Viewable>> copied = new LinkedHashMap<>();
            if (partitions != null) partitions.forEach((name, values) ->
                    copied.put(name, values == null ? List.of() : List.copyOf(values)));
            partitions = Collections.unmodifiableMap(copied);
            actions = actions == null ? List.of() : List.copyOf(actions);
            decoration = decoration == null ? ignored -> null : decoration;
        }

        public GroupedSection(
                List<Viewable> all, Map<String, List<Viewable>> partitions) {
            this(all, partitions, List.of(), List.of(), null, null);
        }

        public GroupedSection(List<Viewable> all, Map<String, List<Viewable>> partitions,
                              List<GroupAction> actions) {
            this(all, partitions, actions, List.of(), null, null);
        }

        public GroupedSection(List<Viewable> all, Map<String, List<Viewable>> partitions,
                              List<GroupAction> actions,
                              List<process.swing.workflow.ProcessWorkflowResults.SelectionAction>
                                      selectionActions) {
            this(all, partitions, actions, selectionActions, null, null);
        }

        public static GroupedSection of(
                List<? extends Viewable> all,
                Map<String, ? extends List<? extends Viewable>> partitions) {
            return new GroupedSection(all == null ? List.of() : List.copyOf(all),
                    copyPartitions(partitions), List.of(), List.of(), null, null);
        }

        public static GroupedSection of(
                List<? extends Viewable> all,
                Map<String, ? extends List<? extends Viewable>> partitions,
                List<GroupAction> actions) {
            return new GroupedSection(all == null ? List.of() : List.copyOf(all),
                    copyPartitions(partitions), actions, List.of(), null, null);
        }

        /** As {@link #of(List, Map, List)}, with edits that act on the selected members —
         *  the same construct a workflow's result tabs use. */
        public static GroupedSection of(
                List<? extends Viewable> all,
                Map<String, ? extends List<? extends Viewable>> partitions,
                List<GroupAction> actions,
                List<process.swing.workflow.ProcessWorkflowResults.SelectionAction> selectionActions) {
            return new GroupedSection(all == null ? List.of() : List.copyOf(all),
                    copyPartitions(partitions), actions, selectionActions, null, null);
        }

        /** A peer section whose rows keep their own model shape and decoration while
         * sharing the ordinary ObjectView navigation and search machinery. */
        public static GroupedSection presented(
                List<? extends Viewable> all,
                Map<String, ? extends List<? extends Viewable>> partitions,
                List<GroupAction> actions,
                List<process.swing.workflow.ProcessWorkflowResults.SelectionAction>
                        selectionActions,
                Viewable shapeSample,
                java.util.function.Function<Viewable, JComponent> decoration) {
            return new GroupedSection(all == null ? List.of() : List.copyOf(all),
                    copyPartitions(partitions), actions, selectionActions,
                    shapeSample, decoration);
        }

        private static Map<String, List<Viewable>> copyPartitions(
                Map<String, ? extends List<? extends Viewable>> values) {
            Map<String, List<Viewable>> copied = new LinkedHashMap<>();
            if (values != null) values.forEach((name, members) -> copied.put(name,
                    members == null ? List.of() : List.copyOf(members)));
            return copied;
        }
    }

    public void acceptGrouped(ObjectQueryResult result,
                              Map<String, GroupedSection> sections) {
        acceptGrouped(result, null, sections);
    }

    private void acceptGrouped(ObjectQueryResult result, Map<String, List<Viewable>> savedRoots,
                               Map<String, GroupedSection> sections) {
        // A peer holding nothing is not a peer: it draws no tab, so counting it as one
        // would move the ordinary classes out of their side-by-side layout and into
        // tabs to make room for a section that is never added.
        Map<String, GroupedSection> copied = new LinkedHashMap<>();
        if (sections != null) {
            sections.forEach((name, values) -> {
                if (values != null && !values.all().isEmpty()) copied.put(name, values);
            });
        }
        Map<String, GroupedSection> shownSections = Collections.unmodifiableMap(copied);
        Runnable installView = () -> {
            holder.setVisible(false);
            holder.removeAll();
            activeContext = null;
            referenceTargets = null;
            resultActions.clear();

            if ((savedRoots == null ? result == null || result.objects() == null || result.objects().isEmpty()
                    : savedRoots.isEmpty())
                    && shownSections.isEmpty() && configuredGroups.isEmpty()) {
                displayedObjectsByType = Map.of();
                holder.add(new JLabel("No objects."), BorderLayout.CENTER);
            } else {
                ObjectQueryResult shown = result == null
                        ? new ObjectQueryResult(List.of(), null, "") : result;
                holder.add(buildView(shown, savedRoots, shownSections), BorderLayout.CENTER);
            }

            holder.setVisible(true);

            // One layout pass after the full replacement.
            holder.validate();
            holder.repaint();
            displayedObjectsListener.run();
        };
        // A workbench loading on the EDT can open the window as soon as its cards are installed.
        if (SwingUtilities.isEventDispatchThread()) installView.run();
        else SwingUtilities.invokeLater(installView);
    }

    private JComponent buildView(ObjectQueryResult result, Map<String, List<Viewable>> savedRoots,
                                 Map<String, GroupedSection> peerSections) {
        // The result answers what it holds, by type. The panel used to walk the object
        // graph itself, so the headings it drew and the count the sample reported were
        // two rules for one question and disagreed the moment a result carried more
        // than the class that was asked for.
        // Owned components are instances too. Their ownership controls production and
        // identity, not visibility: showing Name here is the same class/instance view
        // TransformApp uses, and lets Person.structuredName navigate to the full card.
        var peers = peerSections.entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
                        entry -> entry.getValue().all(), (left, right) -> left,
                        LinkedHashMap::new));
        Map<String, List<Viewable>> byType = savedRoots == null
                ? sections(result, peers) : new LinkedHashMap<>(savedRoots);
        if (savedRoots != null) byType.putAll(peers);
        if (indexReferenceTargets) {
            referenceTargets = new CardIndex(schemaDomain,
                    byType.values().stream().flatMap(List::stream).toList());
        }
        if (savedRoots == null && peerSections.isEmpty() && byType.size() <= 1 && configuredGroups.isEmpty()) {
            showAllInDisplayedObjects(byType);
            return searchPanelView(result);
        }
        return multiView(byType, peerSections);
    }

    private JComponent multiView(Map<String, List<Viewable>> byType,
                                 Map<String, GroupedSection> peerSections) {
        Map<String, List<Viewable>> outlineTargets = new LinkedHashMap<>();
        Set<Viewable> groupCards = Collections.newSetFromMap(new IdentityHashMap<>());
        configuredGroups.forEach((key, group) -> {
            var targets = group.outlineTargets();
            outlineTargets.put(key, List.copyOf(targets.keySet()));
            targets.forEach((target, node) -> {
                if (node.recordCard() == target) groupCards.add(target);
            });
        });
        if (!groupCards.isEmpty()) {
            byType.replaceAll((type, values) -> peerSections.containsKey(type) ? values
                    : values.stream().filter(value -> !type.equals(value.typeName()) || !groupCards.contains(value))
                            .toList());
            byType.values().removeIf(List::isEmpty);
        }
        Set<String> sections = new LinkedHashSet<>(byType.keySet());
        sections.addAll(configuredGroups.keySet());
        Set<String> shownClasses = visibleClassesFor(sections);
        showInDisplayedObjects(byType, shownClasses);
        MultiView multi = new InstanceMultiView(detachedSectionOwner, sourceFieldsAction);
        multi.context().setReferenceOpener(referenceOpener);
        multi.context().setCollectionPreview(collectionPreview);
        if (schemaDomain != null) multi.context().setSchemas(this::cardSchema);
        Map<Viewable, java.util.function.Function<Viewable, JComponent>> peerDecorations =
                new IdentityHashMap<>();
        peerSections.values().forEach(group -> group.all().forEach(value ->
                peerDecorations.put(value, group.decoration())));
        multi.context().setCardDecorator(value -> {
            var decoration = peerDecorations.get(value);
            return decoration == null ? cardDecorator.apply(value) : decoration.apply(value);
        });
        multi.context().showSourceFields(showsSourceFields());
        multi.context().setValueLinker(WikidataLinks.valueLinker());
        multi.sectionNoun(configuredGroups.isEmpty() ? "Classes" : "Panels");
        multi.sectionsPerTab(classesPerTab);
        multi.onSectionsPerTabChanged(count -> classesPerTab = count);
        multi.visibleSections(shownClasses);
        multi.onVisibleSectionsChanged(selected -> {
            hiddenClassSections.removeAll(sections);
            sections.stream().filter(name -> !selected.contains(name))
                    .forEach(hiddenClassSections::add);
            showInDisplayedObjects(byType, selected);
            hiddenClassSectionsListener.accept(hiddenClassSections());
            displayedObjectsListener.run();
        });
        for (Map.Entry<String, List<Viewable>> entry : byType.entrySet()) {
            List<Viewable> values = entry.getValue();
            if (values.isEmpty()) continue;
            GroupedSection peer = peerSections.get(entry.getKey());
            if (peer != null) {
                multi.addDedicatedTab(entry.getKey(), sectionTitle(entry.getKey(), values.size()),
                        () -> groupedBrowser(peer, multi.context()), capped(values));
            } else if (schemaDomain != null) {
                String type = entry.getKey();
                multi.addSection(type, sectionTitle(type, values.size()),
                        values.getFirst().getClass(), capped(values),
                        schemaDomain.configSample(type), hiddenFields(type),
                        cardFieldTypes(type), null, null);
            } else {
                Viewable sample = values.getFirst();
                multi.addSection(entry.getKey(), sectionTitle(entry.getKey(), values.size()),
                        sample.getClass(), capped(values), sample, null, null, null, null);
            }
        }
        configuredGroups.forEach((key, group) -> multi.addWideSection(key,
                group.groupClass().isBlank() ? group.memberClass() + " groups"
                        : group.root().getDisplayName(),
                () -> groupView(group, multi.context()), outlineTargets.get(key)));
        multi.build(1);
        activeContext = multi.context();
        return multi;
    }

    private GroupView groupView(ConfiguredGroups.Binding group, RenderContext context) {
        String memberClass = group.memberClass();
        GroupView.GroupTabs tabs = null;
        if (group.usesDirectChildGroups()) {
            // A homogeneous member pane uses that logical type's declared fields.
            // Mixed member types use the field's declared base and subtype settings.
            var memberTypes = group.root().getMembers().stream().map(Viewable::typeName)
                    .distinct().limit(2).toList();
            boolean singleType = memberTypes.size() == 1;
            if (singleType) memberClass = memberTypes.getFirst();
            tabs = new GroupView.GroupTabs(group.outlineField(),
                    singleType ? memberClass + " members" : "Members",
                    schemaDomain == null ? null : schemaDomain.configSample(group.groupClass()),
                    schemaDomain == null ? null : cardFieldTypes(group.groupClass()));
        }
        var view = GroupView.forest(group.root(), context, memberClass,
                schemaDomain == null ? null : schemaDomain.configSample(memberClass),
                schemaDomain == null ? null : cardFieldTypes(memberClass),
                schemaDomain == null ? List.of() : DomainSchemas.subtypeConfigs(schemaDomain, memberClass),
                tabs);
        if (groupFocusPreferences != null) {
            view.enableFocus(groupFocusPreferences.apply(group.groupClass().isBlank()
                    ? group.memberClass() : group.groupClass()));
        }
        var viewed = schemaDomain;
        if (mayEditGroupMembership != null && viewed != null && viewed.capability(Curatable.class) != null) {
            var actions = new GroupEditingActions.MembershipActions(view, viewed, view::addControl,
                    () -> schemaDomain == viewed && mayEditGroupMembership.getAsBoolean(), () -> {
                        view.showSelectedGroup();
                        view.getTree().repaint();
                        groupMembershipChanged.run();
                    });
            view.setSelectionHandler(actions::selectionChanged);
            actions.selectionChanged(view.selectedGroup());
        }
        return view;
    }

    private Set<String> visibleClassesFor(Collection<String> currentClasses) {
        Set<String> current = new LinkedHashSet<>(currentClasses);
        if (current.size() <= 1) return current;
        current.removeAll(hiddenClassSections);
        return current;
    }

    private void showAllInDisplayedObjects(Map<String, List<Viewable>> byType) {
        showInDisplayedObjects(byType, byType.keySet());
    }

    private void showInDisplayedObjects(
            Map<String, List<Viewable>> byType, Collection<String> shownClasses) {
        Set<String> shown = shownClasses == null
                ? Set.of() : new LinkedHashSet<>(shownClasses);
        Map<String, List<Viewable>> displayed = new LinkedHashMap<>();
        byType.forEach((name, values) -> {
            if (shown.contains(name)) displayed.put(name, List.copyOf(values));
        });
        displayedObjectsByType = Collections.unmodifiableMap(displayed);
    }

    private JComponent groupedBrowser(
            GroupedSection group, RenderContext context) {
        var browser = new DecisionBrowser();
        JTabbedPane decisions = browser.decisions;
        List<SearchableView> shown = new ArrayList<>();
        List<Map.Entry<String, List<Viewable>>> views = new ArrayList<>();
        views.add(Map.entry("All", group.all()));
        views.addAll(group.partitions().entrySet());
        if (!group.selectionActions().isEmpty()) {
            // Edits act on what is selected, so several must be selectable.
            context.setSelectionEnabled(true);
            context.setMultipleSelectionEnabled(true);
        }
        var sample = group.shapeSample() == null ? group.all().getFirst() : group.shapeSample();
        for (Map.Entry<String, List<Viewable>> entry : views) {
            SearchableView view = decisionBrowser(entry.getValue(), context, sample);
            shown.add(view);
            decisions.addTab(entry.getKey() + " (" + entry.getValue().size() + ")", view);
            if (view.search() != null) SearchTabMarker.follow(decisions, view, view.search());
        }
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        if (!group.actions().isEmpty()) {
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
            for (GroupAction action : group.actions()) {
                JButton button = resultAction(action.label());
                button.addActionListener(ignored -> action.apply().run());
                actions.add(button);
            }
            header.add(actions);
        }
        if (!group.selectionActions().isEmpty()) {
            header.add(selectionActions(group, context, shown));
        }
        if (header.getComponentCount() > 0) browser.add(header, BorderLayout.NORTH);
        // "All" is the canonical card owner for navigation. The decision subtabs are
        // filtered views of those same records, not distinct instances.
        group.all().forEach(value -> context.registerTopLevelRevealer(value,
                () -> decisions.setSelectedIndex(0)));
        return browser;
    }

    private static final class DecisionBrowser extends JPanel implements CoordinatedSearchSection {
        private final JTabbedPane decisions = new JTabbedPane();

        private DecisionBrowser() {
            super(new BorderLayout(0, 4));
            add(decisions, BorderLayout.CENTER);
        }

        @Override public void coordinateSearch(String sectionName, Consumer<SearchPanel> changed) {
            for (var tab : decisions.getComponents()) {
                if (tab instanceof SearchableView view) view.search().sectionName(sectionName);
            }
            Runnable publish = () -> {
                var selected = (SearchableView) decisions.getSelectedComponent();
                changed.accept(selected == null ? null : selected.search());
            };
            decisions.addChangeListener(ignored -> publish.run());
            publish.run();
        }
    }

    /**
     * Buttons that edit the selected members of {@code group}, and a line saying what the
     * last one did. Only this group's members are edited, whatever else the shared
     * selection holds, and the edited cards are redrawn in every tab that shows them.
     */
    private JComponent selectionActions(GroupedSection group, RenderContext context,
                                               List<SearchableView> shown) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        JLabel status = new JLabel("Ctrl/Cmd-click selects several.");
        java.util.Set<Viewable> members = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        members.addAll(group.all());
        for (process.swing.workflow.ProcessWorkflowResults.SelectionAction edit
                : group.selectionActions()) {
            JButton button = resultAction(edit.label());
            button.addActionListener(ignored -> {
                List<Viewable> chosen = context.selectedObjects().stream()
                        .filter(Viewable.class::isInstance).map(Viewable.class::cast)
                        .filter(members::contains).toList();
                if (chosen.isEmpty()) {
                    status.setText("Select entries of this graph first.");
                    return;
                }
                edit.apply().accept(chosen);
                shown.forEach(view -> view.refreshViewables(chosen));
                status.setText(edit.label() + ": " + chosen.size() + " entr"
                        + (chosen.size() == 1 ? "y" : "ies") + ".");
            });
            row.add(button);
        }
        row.add(status);
        return row;
    }

    private SearchableView decisionBrowser(
            List<Viewable> values, RenderContext context, Viewable shapeSample) {
        List<Viewable> shown = capped(values);
        return SearchableView.builder(shown)
                .sample(shapeSample)
                .renderContext(context)
                .coordinated(true)
                .inlineControls(false)
                .columns(1)
                .emptyMessage("(none)")
                .build();
    }

    static Map<String, List<Viewable>> sections(
            ObjectQueryResult result, Map<String, List<Viewable>> peerSections) {
        Map<String, List<Viewable>> byType =
                ordered(result.byType(), result.typeOrder());

        // A named graph constraint is a class of annotations beside the classes it
        // annotates.  Keep its records as an explicit section rather than walking the
        // candidate shells referenced by each annotation and mistaking those shells
        // for another copy of the generated output population.
        (peerSections == null ? Map.<String, List<Viewable>>of() : peerSections)
                .forEach((name, values) -> {
            if (name != null && !name.isBlank() && values != null && !values.isEmpty()) {
                byType.put(name, values);
            }
        });
        return byType;
    }

    /**
     * The producer's order first, then whatever it did not name.
     *
     * <p>Grouping discovers types by walking references, so without this the sections
     * come out in the order the walk happened to reach them — which for a sample of a
     * derived class puts its production chain in no particular order.
     */
    private static Map<String, List<Viewable>> ordered(
            Map<String, List<Viewable>> byType, List<String> typeOrder) {
        if (typeOrder == null || typeOrder.isEmpty()) return byType;
        Map<String, List<Viewable>> sorted = new LinkedHashMap<>();
        for (String type : typeOrder) {
            List<Viewable> objects = byType.get(type);
            if (objects != null) sorted.put(type, objects);
        }
        byType.forEach(sorted::putIfAbsent);
        return sorted;
    }




    private JComponent searchPanelView(ObjectQueryResult result) {
        List<Viewable> typed =
                new ArrayList<>();

        for (Viewable q : result.objects()) {
            if (!(q instanceof domain.runtime.WikidataDynamicObject)) {
                typed.add(q);
            }
        }

        List<Viewable> full =
                typed.isEmpty() ? result.objects() : typed;

        List<Viewable> shown =
                capped(full);

        if (shown.isEmpty()) {
            activeContext = null;
            return new JLabel("No typed objects.");
        }

        Viewable first = shown.getFirst();
        var context = new RenderContext();
        context.setReferenceOpener(referenceOpener);
        if (detachedSectionOwner != null) {
            context.setCardWindowOpener(DetachablePanel::openCard);
        }
        context.showSourceFields(showsSourceFields());
        context.setCollectionPreview(collectionPreview);
        var builder = SearchableView.builder(shown)
                .renderContext(context)
                .cardDecorator(cardDecorator)
                .valueLinker(WikidataLinks.valueLinker());
        var domain = schemaDomain;
        if (domain == null || domain.fieldSchema(first.typeName()) == null) {
            builder.sample(first);
        } else {
            String type = first.typeName();
            builder.sample(domain.configSample(type))
                    .fieldTypes(cardFieldTypes(type))
                    .typeSchemas(this::cardSchema)
                    .fieldSchemas(value -> cardSchema(value.typeName()))
                    .hiddenFields(hiddenFields(type));
        }
        SearchableView browser = builder.build();
        activeContext = browser.renderContext();

        JPanel wrapped = new JPanel(new BorderLayout());

        if (full.size() > MAX_CARDS) {
            wrapped.add(new JLabel(cappedNote(full.size())), BorderLayout.NORTH);
        }
        wrapped.add(browser, BorderLayout.CENTER);

        return wrapped;
    }

    private static List<Viewable> capped(List<Viewable> objects) {
        return objects.size() <= MAX_CARDS
                ? objects
                : new ArrayList<>(objects.subList(0, MAX_CARDS));
    }

    private static String sectionTitle(
            String type,
            int total) {

        return total <= MAX_CARDS
                ? type
                : type + "  (showing " + MAX_CARDS + " of " + total + ")";
    }

    private static String cappedNote(int total) {
        return "Showing first " + MAX_CARDS + " of " + total
                + " — full set is saved + served in the web.";
    }
}
