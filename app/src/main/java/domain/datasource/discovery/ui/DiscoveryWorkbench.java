package domain.datasource.discovery.ui;

import domain.datasource.commons.discovery.ui.CommonsDiscoveryPanel;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.DatasourceRegistry;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.discovery.RelatedRecordDiscoveryOperation;
import domain.DomainModel;
import domain.workbench.ui.WorkbenchActionResultNavigator;
import domain.workbench.execution.ui.SwingQuerySession;
import objectview.utils.swing.WrapLayout;
import domain.datasource.pageviews.discovery.ui.PageviewsDiscoveryPanel;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.TransformController;
import wikidata.WikidataIds;
import domain.runtime.WikidataDynamicObject;
import domain.datasource.wikipedia.discovery.ui.WikipediaDiscoveryPanel;
import process.swing.Dialogs;

import javax.swing.*;
import java.awt.*;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * One workbench for every discovery source. The instance selection is supplied once —
 * by this standalone workbench or its embedding application — and instance-led actions
 * read exactly that selection. Citation-led actions name their own source scope. The reusable action/result
 * navigator shows source → explicit action → latest result views; navigating never runs
 * an action and moving between sources never asks for the instances again.
 *
 * <p>The selection admits instances with a Wikidata QID, the identity every source
 * starts from. A source that needs more — an English Wikipedia article — counts the
 * selected instances it cannot read and says so; each keeps its own run bound.
 */
public final class DiscoveryWorkbench extends JPanel implements AutoCloseable {
    private static final int DEFAULT_SAMPLE = 12;
    /** The largest per-run bound of any source; a source with a smaller one says so. */
    private static final int MAXIMUM = 50;
    static final String NOT_AVAILABLE = "Configured datasources — not available";

    /** Built-in sources in the order they are shown. */
    public enum Source {
        WIKIPEDIA("wikipedia", "Wikipedia"),
        COMMONS("commons", "Commons"),
        PAGEVIEWS("pageviews", "Wikipedia pageviews"),
        WIKIDATA("wikidata", "Wikidata"),
        MANTO("manto", "MANTO"),
        PUBLICATIONS("publications", "Publications");

        private final String id;
        private final String title;
        Source(String id, String title) {
            this.id = id;
            this.title = title;
        }
        public String id() { return id; }
        public String title() { return title; }
    }

    private final BoundedInstanceSelection selection;
    private final WikipediaDiscoveryPanel wikipedia;
    private final WikipediaCategoryMatchPanel categoryMatches;
    private final WikipediaMembershipDiscoveryPanel wikipediaMembership;
    private final LinkedListGroupDiscoveryPanel linkedListGroups;
    private final CommonsDiscoveryPanel commons;
    private final PageviewsDiscoveryPanel pageviews;
    private final WikidataStatementDiscoveryPanel wikidata;
    private final FindGapsPanel findGaps;
    private final MembershipSourceDiscoveryPanel membershipSources;
    private final MantoDiscoveryPanel manto;
    private final PublicationDiscoveryPanel publications;
    private final WebSourcesPanel webSources;
    private final java.util.List<RelatedRecordDiscoveryPanel> relatedRecords =
            new java.util.ArrayList<>();
    private final List<String> catalogProblems;
    private final List<String> unavailableOperations;
    private final WorkbenchActionResultNavigator navigator;
    private final Map<Source, WorkbenchActionResultNavigator.Source> sourceNodes =
            new EnumMap<>(Source.class);
    private final Map<Source, WorkbenchActionResultNavigator.Action> defaultActions =
            new EnumMap<>(Source.class);
    private final Map<String, WorkbenchActionResultNavigator.Action> actionNodes =
            new LinkedHashMap<>();
    private final JLabel selectionStatus = new JLabel(" ");
    private boolean closed;

    public DiscoveryWorkbench(DomainModel model, InitialSelection initialSelection) {
        this(model, initialSelection, Datasources.standard(),
                Datasources.configured().problems());
    }

    /**
     * @param configurationProblems why configured providers are missing from
     *                              {@code datasources}; kept separate from installed
     *                              operations this workbench cannot offer
     */
    DiscoveryWorkbench(DomainModel model, InitialSelection initialSelection,
            DatasourceRegistry datasources,
            List<String> configurationProblems) {
        this(new TransformController(model, new domain.transform.app.DomainSaver()),
                initialSelection, datasources, configurationProblems, null, null);
    }

    /** Mount the same sources and bounded selection in a host's action navigator. */
    public DiscoveryWorkbench(TransformController domain, WorkbenchActionResultNavigator navigator,
            SwingQuerySession queries) {
        this(domain, null, Datasources.standard(), Datasources.configured().problems(), navigator, queries);
    }

    private DiscoveryWorkbench(TransformController domain, InitialSelection initialSelection,
            DatasourceRegistry datasources, List<String> configurationProblems,
            WorkbenchActionResultNavigator hostNavigator, SwingQuerySession queries) {
        super(new BorderLayout(6, 6));
        navigator = hostNavigator == null ? new WorkbenchActionResultNavigator() : hostNavigator;
        this.catalogProblems = List.copyOf(configurationProblems);
        List<String> unavailable = new java.util.ArrayList<>();
        selection = new BoundedInstanceSelection(domain,
                new BoundedInstanceSelection.Host() {
                    @Override public void selectionChanged(String reason) { }
                    @Override public void status(String text) {
                        selectionStatus.setText(text);
                    }
                    @Override public void updateActions() { }
                }, MAXIMUM, DEFAULT_SAMPLE, "entities",
                value -> WikidataIds.isQid(value.qid()), "have Wikidata QIDs");
        wikipedia = new WikipediaDiscoveryPanel(domain, selection);
        categoryMatches = new WikipediaCategoryMatchPanel(domain::domain, selection, queries);
        wikipediaMembership = new WikipediaMembershipDiscoveryPanel(domain::domain, selection, queries);
        linkedListGroups = new LinkedListGroupDiscoveryPanel(domain::domain, selection, queries);
        commons = new CommonsDiscoveryPanel(domain, selection);
        pageviews = new PageviewsDiscoveryPanel(selection);
        wikidata = new WikidataStatementDiscoveryPanel(domain, selection, queries);
        findGaps = new FindGapsPanel(domain::domain, selection, queries);
        membershipSources = new MembershipSourceDiscoveryPanel(domain::domain);
        manto = new MantoDiscoveryPanel(domain::domain, selection, queries);
        publications = new PublicationDiscoveryPanel(domain::domain, queries);
        webSources = hostNavigator == null ? null : new WebSourcesPanel(domain::domain, queries, selection);
        installRelatedRecordActions(domain, datasources, unavailable);
        this.unavailableOperations = List.copyOf(unavailable);
        build(true, hostNavigator != null);
        if (hostNavigator != null) wikipedia.useHostProjectSave();
        populate(initialSelection);
    }

    /**
     * Embed the source/action/result workbench beside an application's existing instance
     * selection. The supplied selection remains the one input every source reads; this
     * panel contributes no second chooser and navigation is available immediately.
     */
    public DiscoveryWorkbench(TransformController domain,
            BoundedInstanceSelection selection) {
        this(domain, selection, null);
    }

    public DiscoveryWorkbench(TransformController domain,
            BoundedInstanceSelection selection, SwingQuerySession queries) {
        super(new BorderLayout(6, 6));
        navigator = new WorkbenchActionResultNavigator();
        this.catalogProblems = List.copyOf(Datasources.configured().problems());
        this.selection = java.util.Objects.requireNonNull(selection);
        List<String> unavailable = new java.util.ArrayList<>();
        wikipedia = new WikipediaDiscoveryPanel(domain, selection);
        categoryMatches = new WikipediaCategoryMatchPanel(domain::domain, selection, queries);
        wikipediaMembership = new WikipediaMembershipDiscoveryPanel(domain::domain, selection, queries);
        linkedListGroups = new LinkedListGroupDiscoveryPanel(domain::domain, selection, queries);
        commons = new CommonsDiscoveryPanel(domain, selection);
        pageviews = new PageviewsDiscoveryPanel(selection);
        wikidata = new WikidataStatementDiscoveryPanel(domain, selection, queries);
        findGaps = new FindGapsPanel(domain::domain, selection, queries);
        membershipSources = new MembershipSourceDiscoveryPanel(domain::domain);
        manto = new MantoDiscoveryPanel(domain::domain, selection, queries);
        publications = new PublicationDiscoveryPanel(domain::domain, queries);
        webSources = null;
        installRelatedRecordActions(domain, Datasources.standard(), unavailable);
        this.unavailableOperations = List.copyOf(unavailable);
        build(false, false);
    }

    private void installRelatedRecordActions(TransformController domain,
            DatasourceRegistry datasources, List<String> unavailable) {
        for (DatasourceProvider provider : datasources.providers()) {
            for (DatasourceOperation operation : provider.operations()) {
                if (!(operation instanceof RelatedRecordDiscoveryOperation related)) continue;
                // The selection admits instances by Wikidata QID; an operation that needs
                // another namespace could only fail at Fetch, so it is not offered.
                List<String> namespaces = related.inputReferences().stream()
                        .map(SourceReferenceSchema::namespace).toList();
                if (!namespaces.contains(EntityRef.WIKIDATA)) {
                    unavailable.add(provider.displayName() + " — " + related.displayName()
                            + " is not offered: it needs " + String.join(", ", namespaces)
                            + " entities, and this workbench selects instances by Wikidata "
                            + "QID.");
                    continue;
                }
                relatedRecords.add(new RelatedRecordDiscoveryPanel(
                        domain, selection, provider, related));
            }
        }
    }

    private void build(boolean showSelection, boolean mounted) {

        if (webSources != null) {
            var sources = navigator.addSource("web-sources", "Sources", null);
            actionNodes.put(WebSourcesPanel.ACTION, navigator.addAction(sources,
                    WebSourcesPanel.ACTION, "Web page sources", webSources, null));
        }
        addBuiltInActions();
        if (membershipSources.modelBacked()) {
            var membership = navigator.addSource("membership-evidence", "Membership evidence", null);
            actionNodes.put(MembershipSourceDiscoveryPanel.ACTION, navigator.addAction(membership,
                    MembershipSourceDiscoveryPanel.ACTION, "Inspect membership sources",
                    membershipSources, membershipSources::reveal));
        }
        addConfiguredActions();
        if (!catalogProblems.isEmpty() || !unavailableOperations.isEmpty()) {
            List<String> sections = new java.util.ArrayList<>();
            if (!catalogProblems.isEmpty()) {
                sections.add("Not installed:\n\n" + String.join("\n\n", catalogProblems)
                        + "\n\nCorrect the listed installation problem and restart the "
                        + "application to install it.");
            }
            if (!unavailableOperations.isEmpty()) {
                sections.add("Installed, but not offered by this workbench:\n\n"
                        + String.join("\n\n", unavailableOperations)
                        + "\n\nThey are installed, but this workbench cannot supply their "
                        + "input. No file correction or restart is required.");
            }
            JTextArea problems = new JTextArea(String.join("\n\n", sections)
                    + "\n\nThe other sources are unaffected.");
            problems.setEditable(false);
            problems.setLineWrap(true);
            problems.setWrapStyleWord(true);
            navigator.addSource("unavailable", NOT_AVAILABLE,
                    new JScrollPane(problems));
        }
        wireResultNavigation();
        navigator.expandSources();

        if (showSelection) {
            JPanel controls = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 2));
            selection.addControls(controls);
            JPanel north = new JPanel(new BorderLayout(4, 3));
            north.add(controls, BorderLayout.NORTH);
            north.add(selectionStatus, BorderLayout.SOUTH);
            north.setBorder(BorderFactory.createEmptyBorder(4, 4, 0, 4));
            if (mounted) {
                JPanel scope = new JPanel(new BorderLayout());
                scope.add(north, BorderLayout.NORTH);
                scope.add(selection.tabs(), BorderLayout.CENTER);
                JPanel home = new JPanel(new BorderLayout());
                home.add(scope, BorderLayout.CENTER);
                navigator.addSource("discovery-scope", "Datasource instance selection", home);
                wikipediaMembership.offerSelection(() -> chooseInstances(wikipediaMembership, scope, home,
                        WikipediaMembershipDiscoveryPanel.TITLE));
                findGaps.offerSelection(() -> chooseInstances(findGaps, scope, home, FindGapsPanel.TITLE));
                return;
            }
            JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                    selection.tabs(), navigator);
            split.setResizeWeight(0.30);
            split.setContinuousLayout(true);
            split.setBorder(BorderFactory.createEmptyBorder(0, 4, 4, 4));
            add(north, BorderLayout.NORTH);
            add(split, BorderLayout.CENTER);
        } else {
            add(navigator, BorderLayout.CENTER);
        }
    }

    /** Open the same selection control from an action and return it to its original place. */
    private static void chooseInstances(Component owner, JPanel scope, JPanel home, String returnTo) {
        var dialog = Dialogs.reviewDialog(owner, "Select instances");
        var back = new JButton("Back to " + returnTo);
        back.addActionListener(event -> dialog.dispose());
        var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        buttons.add(back);
        var contents = new JPanel(new BorderLayout(6, 6));
        contents.add(scope, BorderLayout.CENTER);
        contents.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(contents);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setSize(850, 580);
        dialog.setLocationRelativeTo(owner);
        try {
            dialog.setVisible(true);
        } finally {
            home.add(scope, BorderLayout.CENTER);
            home.revalidate();
            home.repaint();
            dialog.dispose();
        }
    }

    /** Invalidate the old scope and results after the host replaces the loaded data. */
    public void refreshInstances() {
        wikipedia.refreshProject();
        categoryMatches.refresh();
        membershipSources.refresh();
        manto.refresh();
        publications.refresh();
        String previousClass = selection.className();
        wikipediaMembership.beginRefresh();
        selection.resetInstances();
        if (!selection.populate(previousClass)) populate(null);
        wikipediaMembership.refresh();
        linkedListGroups.refreshProject();
        if (webSources != null) webSources.refresh();
    }

    /** Show the project's current declarations, such as page maps edited in Configuration. */
    public void declarationsChanged() {
        linkedListGroups.refreshProject();
        findGaps.refresh();
        if (webSources != null) webSources.refresh();
    }

    public void webSourceProjectEdits(java.util.function.BooleanSupplier mayWrite, Runnable edited) {
        if (webSources != null) webSources.projectEdits(mayWrite, edited);
    }

    public void publicationProjectEdits(java.util.function.BooleanSupplier mayWrite,
            java.util.function.Consumer<domain.config.TextSource> sourceSaved, Runnable linksAccepted,
            Runnable pageMapAdded, BiConsumer<String, List<domain.curation.ReviewedAdmission>> generateMembers) {
        wikipediaMembership.projectEdits(mayWrite, linksAccepted, generateMembers);
        linkedListGroups.projectEdits(mayWrite, linksAccepted, pageMapAdded, generateMembers);
        publications.projectEdits(mayWrite, sourceSaved, linksAccepted,
                saving -> selection.setRunning(publications, saving), generateMembers);
    }

    private void addBuiltInActions() {
        var wikipediaSource = addSource(Source.WIKIPEDIA);
        addAction(Source.WIKIPEDIA, wikipediaSource,
                WikipediaDiscoveryPanel.ANALYZE_RETAINED,
                "Analyze retained articles", wikipedia,
                () -> wikipedia.selectAction(WikipediaDiscoveryPanel.ANALYZE_RETAINED));
        addAction(Source.WIKIPEDIA, wikipediaSource,
                WikipediaDiscoveryPanel.FETCH_ARTICLES,
                "Fetch selected articles", wikipedia,
                () -> wikipedia.selectAction(WikipediaDiscoveryPanel.FETCH_ARTICLES));
        addAction(Source.WIKIPEDIA, wikipediaSource, WikipediaCategoryMatchPanel.ACTION,
                WikipediaCategoryMatchPanel.TITLE, categoryMatches, null);
        addAction(Source.WIKIPEDIA, wikipediaSource, WikipediaMembershipDiscoveryPanel.ACTION,
                WikipediaMembershipDiscoveryPanel.TITLE, wikipediaMembership, null);
        addAction(Source.WIKIPEDIA, wikipediaSource, LinkedListGroupDiscoveryPanel.ACTION,
                LinkedListGroupDiscoveryPanel.TITLE, linkedListGroups, null);

        var commonsSource = addSource(Source.COMMONS);
        addAction(Source.COMMONS, commonsSource,
                CommonsDiscoveryPanel.FETCH_DEPICTIONS,
                "Fetch structured depictions", commons, null);

        var pageviewsSource = addSource(Source.PAGEVIEWS);
        addAction(Source.PAGEVIEWS, pageviewsSource,
                PageviewsDiscoveryPanel.READ_VIEWS,
                "Read article views", pageviews, null);

        var wikidataSource = addSource(Source.WIKIDATA);
        addAction(Source.WIKIDATA, wikidataSource,
                WikidataStatementDiscoveryPanel.FETCH_STATEMENTS,
                "Fetch statements and qualifiers", wikidata, null);
        addAction(Source.WIKIDATA, wikidataSource, FindGapsPanel.ACTION, FindGapsPanel.TITLE, findGaps, null);
        var mantoSource = addSource(Source.MANTO);
        addAction(Source.MANTO, mantoSource, MantoDiscoveryPanel.ACTION,
                "Read Argonauts assertions", manto, null);
        var publicationSource = addSource(Source.PUBLICATIONS);
        addAction(Source.PUBLICATIONS, publicationSource, PublicationDiscoveryPanel.ACTION,
                PublicationDiscoveryPanel.TITLE, publications, null);
    }

    private WorkbenchActionResultNavigator.Source addSource(Source source) {
        WorkbenchActionResultNavigator.Source node = navigator.addSource(
                source.id(), source.title(), null);
        sourceNodes.put(source, node);
        return node;
    }

    private void addAction(Source source,
            WorkbenchActionResultNavigator.Source parent, String id, String label,
            JComponent detail, Runnable reveal) {
        WorkbenchActionResultNavigator.Action action = navigator.addAction(
                parent, id, label, detail, reveal);
        actionNodes.put(id, action);
        defaultActions.putIfAbsent(source, action);
    }

    private void addConfiguredActions() {
        Map<String, WorkbenchActionResultNavigator.Source> configuredSources =
                new LinkedHashMap<>();
        for (RelatedRecordDiscoveryPanel panel : relatedRecords) {
            WorkbenchActionResultNavigator.Source source = configuredSources.computeIfAbsent(
                    panel.sourceId(), id -> navigator.addSource(
                            id, panel.sourceTitle(), null));
            WorkbenchActionResultNavigator.Action action = navigator.addAction(
                    source, panel.actionId(), panel.actionTitle(), panel, null);
            actionNodes.put(panel.actionId(), action);
        }
    }

    private void wireResultNavigation() {
        DiscoveryResultListener listener = new DiscoveryResultListener() {
            @Override public void published(String actionId, JTabbedPane tabs,
                    int primaryTab) {
                WorkbenchActionResultNavigator.Action action = actionNodes.get(actionId);
                if (action == null) {
                    throw new IllegalArgumentException(
                            "No action navigator node for " + actionId);
                }
                navigator.publishResults(action, tabs, primaryTab);
            }

            @Override public void invalidated(String... actionIds) {
                for (String actionId : actionIds) {
                    navigator.clearResults(actionNodes.get(actionId));
                }
            }
        };
        wikipedia.setResultListener(listener);
        categoryMatches.setResultListener(listener);
        wikipediaMembership.setResultListener(listener);
        linkedListGroups.setResultListener(listener);
        membershipSources.setResultListener(listener);
        commons.setResultListener(listener);
        pageviews.setResultListener(listener);
        wikidata.setResultListener(listener);
        findGaps.setResultListener(listener);
        manto.setResultListener(listener);
        publications.setResultListener(listener);
        if (webSources != null) webSources.setResultListener(listener);
        relatedRecords.forEach(panel -> panel.setResultListener(listener));
    }

    private void populate(InitialSelection initial) {
        String requested = initial == null ? null : initial.className();
        boolean populated = initial != null && !initial.availableInstances().isEmpty()
                ? selection.populateScoped(requested, initial.availableInstances())
                : selection.populate(requested);
        if (!populated) {
            selectionStatus.setText("This project has no class instances with Wikidata "
                    + "QIDs. Instance-led discovery is unavailable; MANTO uses citations instead.");
            return;
        }
        if (initial == null || !initial.className().equals(selection.className())) return;
        if (initial.instances().isEmpty()) {
            selectionStatus.setText("Showing exactly " + initial.availableInstances().size()
                    + " " + initial.className() + " instance(s) from " + initial.origin()
                    + ". Select cards and press Add selection, or start a random sample. "
                    + "0 are selected; nothing has been requested.");
            return;
        }
        int omitted = selection.seed(initial.instances(), "The selected instances came "
                + "from " + initial.origin() + ". Run a source to produce results.");
        selectionStatus.setText("Received exactly " + selection.size() + " selected "
                + initial.className() + " instance(s) from " + initial.origin()
                + ". Nothing has been requested."
                + (omitted == 0 ? "" : " " + omitted + " selected instance(s) had no "
                        + "Wikidata QID in this class and were not added.")
                + (selection.size() <= MAXIMUM ? "" : " Instance-led sources are disabled until "
                        + "you remove at least " + (selection.size() - MAXIMUM)
                        + " selection(s)."));
    }

    public void showSource(Source source) {
        WorkbenchActionResultNavigator.Action action = defaultActions.get(source);
        if (action != null) navigator.selectAction(action);
        else navigator.selectSource(sourceNodes.get(source));
    }

    /** Add one application-context action beneath an existing datasource source. */
    public WorkbenchActionResultNavigator.Action addContextAction(
            Source source, String id, String label, JComponent detail, Runnable reveal) {
        WorkbenchActionResultNavigator.Source parent = sourceNodes.get(source);
        if (parent == null) throw new IllegalArgumentException("Unknown source " + source);
        WorkbenchActionResultNavigator.Action action = navigator.addAction(
                parent, id, label, detail, reveal);
        actionNodes.put(id, action);
        navigator.expandSources();
        return action;
    }

    public WorkbenchActionResultNavigator.Source contextSource(Source source) {
        return sourceNodes.get(source);
    }

    public BoundedInstanceSelection selection() { return selection; }
    public WikipediaDiscoveryPanel wikipedia() { return wikipedia; }
    public CommonsDiscoveryPanel commons() { return commons; }
    public PageviewsDiscoveryPanel pageviews() { return pageviews; }
    public WikidataStatementDiscoveryPanel wikidata() { return wikidata; }
    public WorkbenchActionResultNavigator navigator() { return navigator; }
    List<RelatedRecordDiscoveryPanel> relatedRecords() {
        return List.copyOf(relatedRecords);
    }

    /** Whether every running source may stop; keeping each is the default. */
    public boolean requestStopRun(Component owner) {
        if (webSources != null && !webSources.requestStopRun(owner)) return false;
        if (!(wikipedia.requestStopRun(owner) && categoryMatches.requestStopRun(owner) && wikipediaMembership.requestStopRun(owner)
                && linkedListGroups.requestStopRun(owner)
                && commons.requestStopRun(owner)
                && pageviews.requestStopRun(owner)
                && wikidata.requestStopRun(owner) && findGaps.requestStopRun(owner) && manto.requestStopRun(owner)
                && publications.requestStopRun(owner))) return false;
        for (RelatedRecordDiscoveryPanel panel : relatedRecords) {
            if (!panel.requestStopRun(owner)) return false;
        }
        return true;
    }

    /** Stops running sources, then asks about configuration this window owns. */
    public boolean requestClose(Component owner) {
        if (webSources != null && !webSources.requestStopRun(owner)) return false;
        if (!(categoryMatches.requestStopRun(owner) && wikipediaMembership.requestStopRun(owner)
                && linkedListGroups.requestStopRun(owner)
                && commons.requestStopRun(owner) && pageviews.requestStopRun(owner)
                && wikidata.requestStopRun(owner) && findGaps.requestStopRun(owner) && manto.requestStopRun(owner)
                && publications.requestStopRun(owner))) return false;
        for (RelatedRecordDiscoveryPanel panel : relatedRecords) {
            if (!panel.requestStopRun(owner)) return false;
        }
        return wikipedia.requestClose(owner);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        wikipedia.close();
        categoryMatches.close();
        wikipediaMembership.close();
        linkedListGroups.close();
        membershipSources.close();
        commons.close();
        pageviews.close();
        wikidata.close();
        findGaps.close();
        manto.close();
        publications.close();
        if (webSources != null) webSources.close();
        relatedRecords.forEach(RelatedRecordDiscoveryPanel::close);
    }

    /** Explicit handoff from another view. The source view supplies the logical class
     *  and instances; discovery never reconstructs that selection from names. */
    public record InitialSelection(
            String className,
            List<WikidataDynamicObject> availableInstances,
            List<WikidataDynamicObject> instances,
            String origin) {
        public InitialSelection(String className,
                List<WikidataDynamicObject> instances, String origin) {
            this(className, List.of(), instances, origin);
        }

        public InitialSelection {
            className = className == null ? "" : className.trim();
            availableInstances = availableInstances == null ? List.of()
                    : availableInstances.stream().filter(java.util.Objects::nonNull)
                    .distinct().toList();
            instances = instances == null ? List.of()
                    : instances.stream().filter(java.util.Objects::nonNull)
                    .distinct().toList();
            origin = origin == null || origin.isBlank() ? "the originating view"
                    : origin.trim();
        }
    }

    public static JFrame openFrame(DomainModel domain, String title) {
        return openWindow(domain, title, null, null, Source.WIKIPEDIA).window();
    }

    /** One window lifecycle for the standalone navigator and contextual callers.
     *  {@code owner} is the workbench that owns the working model, or null when this
     *  window owns it. An owned window's model edits stay pending in its owner, which
     *  guards them, so closing it asks only about running work: offering to "discard"
     *  them here would name a loss that does not happen. */
    public static OpenedWindow openWindow(DomainModel domain, String title,
            InitialSelection initialSelection, Component owner, Source source) {
        JFrame frame = new JFrame("Discovery — " + title);
        DiscoveryWorkbench workbench = forStandaloneWindow(domain, initialSelection);
        workbench.showSource(source);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.add(workbench);
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent event) {
                boolean close = owner == null ? workbench.requestClose(frame)
                        : workbench.requestStopRun(frame);
                if (close) frame.dispose();
            }
            @Override public void windowClosed(java.awt.event.WindowEvent event) {
                workbench.close();
            }
        });
        frame.setSize(1650, 950);
        frame.setLocationRelativeTo(owner);
        frame.setVisible(true);
        return new OpenedWindow(frame, workbench);
    }

    static DiscoveryWorkbench forStandaloneWindow(
            DomainModel domain, InitialSelection initialSelection) {
        DiscoveryWorkbench workbench = new DiscoveryWorkbench(domain, initialSelection);
        workbench.wikidata.installLabelLookup();
        return workbench;
    }

    public record OpenedWindow(JFrame window, DiscoveryWorkbench workbench) { }
}
