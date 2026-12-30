package domain.workbench.execution.ui;

import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.render.CardListView;
import objectview.render.RenderContext;
import objectview.search.SearchPanel;
import objectview.viewconfig.ViewConfig;
import work.QueryStatus;
import work.LogKind;
import work.LogListener;
import work.LogNode;
import work.LogStatus;
import work.LogText;
import work.WorkflowRecorder;
import process.SavedRunArtifact;
import wikidata.ui.WikidataLinks;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class WorkflowLogWindow implements LogListener {

    private static final List<FieldRef> LOG_FIELDS = FieldSet.of(new LogNode()).fields().stream()
            .map(field -> field.kind() == FieldKind.TEXT && !field.link() && !field.role().renderedInHeader()
                    ? FieldRef.withValueText(field, (owner, value) -> value instanceof String text
                            ? WikidataLinks.linksOnly(text) : null)
                    : field).toList();
    static final FieldSchema LOG_TEXT = () -> LOG_FIELDS;

    private final List<LogNode> workflows =
            new ArrayList<>();
    private final Map<LogNode, String> displayedSummaries = new IdentityHashMap<>();
    private final List<RegisteredPipeline> pipelines = new ArrayList<>();
    /** The project currently open in the owning application. Ad-hoc Explorer queries
     *  have no generation pipeline, but their saved log still belongs here. */
    private RegisteredPipeline saveContext;

    private CardListView view;
    private JFrame frame;
    private RenderContext context;
    private final RunningStepFollower follower = new RunningStepFollower();
    private boolean followRunning;

    /** The log window's own disclosure setting (#398): opening a run shows its step
     *  list, so the steps are one click away rather than two. Deeper lists still open
     *  one level per click. */
    public static void applyLogDisclosure(RenderContext context) {
        context.setCollapsibleCards(true);
        context.setOpensWithOwner(List.of(objectview.field.FieldPath.of("steps")));
    }

    /**
     * Worker-side log events can arrive much faster than a card can be rebuilt. Queue
     * one latest update per workflow and deliver them in short UI batches; otherwise
     * thousands of invokeLater/upsert calls sit ahead of a reader's click while a
     * generation is running.
     */
    private final Map<LogNode, PendingUpdate> pendingUpdates =
            new ConcurrentHashMap<>();
    private final AtomicBoolean deliveryScheduled = new AtomicBoolean();
    private final AtomicInteger deliveryPasses = new AtomicInteger();
    private static final int LIVE_REFRESH_MILLIS = 200;

    // Set when an update was skipped because the user had scrolled up (so their
    // selection wasn't destroyed); replayed when they return to the bottom.
    private boolean deferredUpdates;

    @Override
    public void logChanged(
            LogNode root,
            boolean added,
            boolean terminalUpdate) {
        logNodeChanged(root, root, added, terminalUpdate);
    }

    @Override
    public void logNodeChanged(
            LogNode root, LogNode changed,
            boolean added, boolean ignoredTerminalUpdate) {
        if (root == null) return;
        pendingUpdates.merge(root, new PendingUpdate(added,
                        changed == null ? List.of() : List.of(changed)),
                PendingUpdate::merge);
        scheduleDelivery();
    }

    private void scheduleDelivery() {
        if (!deliveryScheduled.compareAndSet(false, true)) return;
        SwingUtilities.invokeLater(() -> {
            Timer timer = new Timer(LIVE_REFRESH_MILLIS,
                    event -> deliverPendingUpdates());
            timer.setRepeats(false);
            timer.start();
        });
    }

    private void deliverPendingUpdates() {
        Map<LogNode, PendingUpdate> batch = new java.util.LinkedHashMap<>(pendingUpdates);
        for (LogNode root : batch.keySet()) pendingUpdates.remove(root, batch.get(root));
        deliveryScheduled.set(false);
        deliveryPasses.incrementAndGet();

        for (Map.Entry<LogNode, PendingUpdate> entry : batch.entrySet()) {
            applyUpdate(entry.getKey(), entry.getValue());
        }
        // Covers an event that arrived during the drain, including the narrow race
        // between clearing the scheduled flag and checking the map.
        if (!pendingUpdates.isEmpty()) scheduleDelivery();
    }

    private void applyUpdate(LogNode root, PendingUpdate update) {
        if (update.added() && !workflows.contains(root)) workflows.add(root);
        if (view == null) return;

        // Tail behaviour: follow the newest entry during generation, but only when
        // already at the bottom — so scrolling up to read isn't yanked back.
        JScrollBar bar = verticalBar();
        boolean atBottom = bar == null
                || bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 48;

        // Following the running step changes what is open, so the card is rebuilt
        // once for it, and only when the running path actually moved.
        boolean followed = followRunning && context != null
                && follower.follow(root, context);

        // A step change updates the root's summary, outside the inline request list.
        String summary = root.summary();
        boolean summaryChanged = !Objects.equals(displayedSummaries.put(root, summary), summary);
        if (update.added() || followed || summaryChanged || refreshFully(root.status())) {
            view.upsertViewable(root);
            if (atBottom && bar != null) {
                deferredUpdates = false;
                SwingUtilities.invokeLater(() -> bar.setValue(bar.getMaximum()));
            } else if (!atBottom) {
                deferredUpdates = true;
            }
        } else {
            view.updateNestedViewables(root, update.changed());
            if (atBottom && bar != null) {
                SwingUtilities.invokeLater(() -> bar.setValue(bar.getMaximum()));
            }
        }
    }

    private record PendingUpdate(boolean added, List<LogNode> changed) {
        PendingUpdate {
            changed = changed == null ? List.of() : List.copyOf(changed);
        }

        PendingUpdate merge(PendingUpdate newer) {
            java.util.IdentityHashMap<LogNode, Boolean> seen =
                    new java.util.IdentityHashMap<>();
            List<LogNode> combined = new ArrayList<>();
            for (LogNode node : changed) {
                if (seen.put(node, Boolean.TRUE) == null) combined.add(node);
            }
            for (LogNode node : newer.changed) {
                if (seen.put(node, Boolean.TRUE) == null) combined.add(node);
            }
            return new PendingUpdate(added || newer.added, combined);
        }
    }

    // Concurrency-test observations; they do not expose or duplicate log state.
    int pendingRootCount() { return pendingUpdates.size(); }
    int deliveryPassCount() { return deliveryPasses.get(); }
    int workflowCount() { return workflows.size(); }

    static boolean refreshFully(LogStatus rootStatus) {
        // Completing one child query while the workflow still runs must not rebuild
        // every chip accumulated so far. The root's final state is the one point at
        // which a complete redraw is both bounded and necessary.
        return rootStatus != null && rootStatus.isTerminal();
    }

    private JScrollBar verticalBar() {
        if (view == null) {
            return null;
        }
        Component sp = view.getCardsScrollPane();
        return sp instanceof JScrollPane jsp ? jsp.getVerticalScrollBar() : null;
    }

    public void show(Component owner) {
        if (frame != null) {
            if ((frame.getExtendedState() & Frame.ICONIFIED) != 0) {
                frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
            }
            frame.setVisible(true);
            frame.toFront();
            frame.requestFocus();
            return;
        }

        CardListView v =
                new CardListView();

        // Birdseye: each query-log entry renders collapsed (title + toggle) and
        // expands on demand, so a long history (and long entries like the name-
        // collision list) stays scannable. Context must be set before the cards
        // build so they pick it up; shared, so streamed new entries collapse too.
        RenderContext ctx = new RenderContext();
        applyLogDisclosure(ctx);
        ctx.setFieldSchemaResolver(value -> value instanceof LogNode ? LOG_TEXT : null);
        v.setRenderContext(ctx);

        for (LogNode workflow : workflows) {
            v.addViewable(workflow);
            displayedSummaries.put(workflow, workflow.summary());
        }

        v.createCardsPanel(1);

        // Search every field of the entry, not just its title: what a reader looks for
        // in a log — a QID, a PID, a property in a request — is on the steps BELOW the
        // card, and the default search config is the display name alone. The card
        // itself is the whole tree, so its search config is the whole entry too.
        SearchPanel search = queryLogSearch(v, ctx);

        JFrame f =
                new JFrame("Query Logs");

        f.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        f.setLayout(new BorderLayout(6, 6));

        // Save the whole log, fully expanded, to a text file — for diffing two runs
        // offline regardless of what's collapsed in the UI.
        JButton saveButton = new JButton("Save query log + run…");
        saveButton.setToolTipText("Save the readable query log and its restorable pipeline run");
        saveButton.addActionListener(e -> saveLog(f));
        JCheckBox follow = new JCheckBox("Follow running step", followRunning);
        follow.setToolTipText("Keep the path to every running step open while a run "
                + "goes on; what this opened folds again when the step finishes");
        follow.addActionListener(e -> setFollowRunning(follow.isSelected()));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.add(follow);
        actions.add(saveButton);
        JPanel north = new JPanel(new BorderLayout(6, 6));
        north.add(search, BorderLayout.CENTER);
        north.add(actions, BorderLayout.EAST);
        f.add(north, BorderLayout.NORTH);
        f.add(v.getCardsScrollPane(), BorderLayout.CENTER);
        f.setSize(1000, 700);
        f.setLocationRelativeTo(owner);

        frame = f;
        view = v;
        context = ctx;

        // Catch up on updates deferred while scrolled up, once the user returns to
        // the bottom (e.g. a run that finished while they were reading/selecting).
        JScrollBar catchUpBar = verticalBar();
        if (catchUpBar != null) {
            catchUpBar.addAdjustmentListener(e -> {
                boolean atBottom = catchUpBar.getValue() + catchUpBar.getVisibleAmount()
                        >= catchUpBar.getMaximum() - 48;
                if (atBottom && deferredUpdates && view != null
                        && workflows.stream().noneMatch(workflow ->
                                workflow.status() != null
                                        && !workflow.status().isTerminal())) {
                    deferredUpdates = false;
                    for (LogNode w : new ArrayList<>(workflows)) {
                        view.upsertViewable(w);
                    }
                }
            });
        }

        f.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                frame = null;
                view = null;
                context = null;
            }
        });

        f.setVisible(true);
    }

    /**
     * Closes this project's log window and forgets every log/save destination owned by
     * it. A project switch is a context boundary: leaving the frame closed but retaining
     * its rows would make the next project's "Query Logs" reopen the previous project.
     */
    public void resetForProjectSwitch() {
        if (!SwingUtilities.isEventDispatchThread()) {
            try {
                SwingUtilities.invokeAndWait(this::resetForProjectSwitch);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while closing query logs",
                        interrupted);
            } catch (java.lang.reflect.InvocationTargetException failed) {
                throw new IllegalStateException("Could not close query logs",
                        failed.getCause());
            }
            return;
        }

        // Clear queued old-project roots before the already-scheduled delivery timer
        // gets its turn on the EDT. A later log entry can share that timer safely: it
        // sees only the new project's pending roots.
        pendingUpdates.clear();
        workflows.clear();
        displayedSummaries.clear();
        synchronized (this) {
            pipelines.clear();
            saveContext = null;
        }
        deferredUpdates = false;

        CardListView oldView = view;
        JFrame oldFrame = frame;
        view = null;
        frame = null;
        context = null;
        follower.forget();
        if (oldView != null) oldView.dispose();
        if (oldFrame != null) oldFrame.dispose();
    }

    /** Switches "Follow running step"; switching it off folds what it opened. */
    private void setFollowRunning(boolean on) {
        followRunning = on;
        if (view == null || context == null) return;
        boolean changed = false;
        if (on) {
            for (LogNode workflow : new ArrayList<>(workflows)) {
                changed |= follower.follow(workflow, context);
            }
        } else {
            changed = follower.stop(context);
        }
        if (changed) {
            for (LogNode workflow : new ArrayList<>(workflows)) view.upsertViewable(workflow);
        }
    }

    /** The query log's search owns the same disclosure state as its cards. Without
     *  this wiring the index could find a request under steps.steps.steps, but the
     *  navigator could neither open that route before rendering nor highlight its
     *  exact request row. */
    static SearchPanel queryLogSearch(CardListView view, RenderContext context) {
        SearchPanel search = new SearchPanel(LogNode.class, null,
                new SearchPanel.ConfigState(
                        queryLogSearchConfig(), null, null));
        search.setRenderContext(context);
        search.setFieldHighlight(true);
        search.setTarget(view.getCardsPanel(), view.getCardsScrollPane());
        view.addTargetListener(search);
        return search;
    }

    /**
     * A log is an inline recursive tree, so searching the whole log is an explicit
     * recursive selection rather than the unrelated meaning "select this object-field
     * caption". The final level remains all-fields: ObjectView's bounded inline-value
     * search can find a still-deeper entry there and retain its identity route for
     * disclosure.
     */
    private static ViewConfig queryLogSearchConfig() {
        ViewConfig level = ViewConfig.of(LogNode.class);
        for (int depth = 0;
             depth < objectview.field.ValueText.NESTED_DEPTH;
             depth++) {
            ViewConfig parent = ViewConfig.of(LogNode.class);
            parent.addField("steps", level);
            level = parent;
        }
        return level;
    }

    /** Associates a live executable pipeline with the log history saved afterwards. */
    public synchronized void registerPipeline(
            String title, process.ProcessWorkflowPipeline pipeline) {
        registerPipeline(title, pipeline, null, null);
    }

    /** Names where an ad-hoc query log should be saved. A project is broader than a
     *  domain: models run Explorer and sampling queries too. */
    public synchronized void saveContext(String project, Path directory) {
        saveContext = project == null || project.isBlank() ? null
                : new RegisteredPipeline("Project", null, project.trim(),
                        directory == null ? null : directory.toAbsolutePath().normalize());
    }

    /** Associates the run with the domain it belongs to and the directory containing
     *  its eventual snapshot. The domain is stated, not recovered from {@code title}:
     *  a title is a display string, and a domain whose own name contains the separator
     *  cannot be split back out of one. */
    public synchronized void registerPipeline(
            String title, process.ProcessWorkflowPipeline pipeline,
            String domain, Path snapshotDirectory) {
        if (pipeline == null) return;
        pipelines.add(new RegisteredPipeline(
                title == null || title.isBlank() ? "Pipeline" : title, pipeline,
                domain == null ? "" : domain.trim(),
                snapshotDirectory == null ? null
                        : snapshotDirectory.toAbsolutePath().normalize()));
    }

    private void saveLog(Component parent) {
        if (workflows.isEmpty()) {
            JOptionPane.showMessageDialog(parent, "The log is empty — nothing to save.");
            return;
        }
        RegisteredPipeline destination = destination();
        Path directory = preferredDirectory(destination);
        JFileChooser chooser = new JFileChooser(directory.toFile());
        chooser.setDialogTitle("Save query log");
        chooser.setSelectedFile(suggestedLogPath(
                directory, destination == null ? "" : destination.domain()).toFile());
        if (chooser.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        java.io.File file = chooser.getSelectedFile();
        try {
            String text = LogText.toText(workflows);
            java.nio.file.Files.writeString(file.toPath(), text);
            List<SavedRunArtifact.PipelineRun> snapshots;
            synchronized (this) {
                snapshots = pipelines.stream().map(p ->
                        new SavedRunArtifact.PipelineRun(
                                p.title(), p.pipeline().snapshot())).toList();
            }
            SavedRunArtifact.capture(text, snapshots)
                    .write(SavedRunArtifact.companionPath(file.toPath()));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(parent,
                    "Could not save the log: " + ex.getMessage(),
                    "Save failed", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** The run the save dialog follows: the most recently registered one that says
     *  where it belongs. Name and folder are read from the SAME run — taken from
     *  different ones, a log could be named after one domain inside another's folder. */
    synchronized RegisteredPipeline destination() {
        if (saveContext != null) return saveContext;
        for (int i = pipelines.size() - 1; i >= 0; i--) {
            RegisteredPipeline candidate = pipelines.get(i);
            if (!candidate.domain().isBlank()) {
                return candidate;
            }
        }
        return null;
    }

    private static Path preferredDirectory(RegisteredPipeline destination) {
        Path directory = destination == null ? null : destination.snapshotDirectory();
        return directory != null && java.nio.file.Files.isDirectory(directory)
                ? directory
                : Path.of(aux.Constants.dataDirectory).toAbsolutePath().normalize();
    }

    static Path suggestedLogPath(Path directory, String domain) {
        Path folder = directory == null ? Path.of(".") : directory;
        String slug = filenamePart(domain);
        java.util.regex.Pattern occupied = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote("query-log-" + slug + "-")
                        + "(\\d+)(?:\\.txt|\\.run\\.json)",
                java.util.regex.Pattern.CASE_INSENSITIVE);
        int highest = 0;
        if (java.nio.file.Files.isDirectory(folder)) {
            try (var files = java.nio.file.Files.list(folder)) {
                highest = files.map(path -> path.getFileName().toString())
                        .map(occupied::matcher)
                        .filter(java.util.regex.Matcher::matches)
                        .mapToInt(matcher -> {
                            try { return Integer.parseInt(matcher.group(1)); }
                            catch (NumberFormatException ignored) { return 0; }
                        }).max().orElse(0);
            } catch (java.io.IOException ignored) {
                // A suggestion must never prevent the save dialog from opening.
            }
        }
        return folder.resolve("query-log-" + slug + "-" + (highest + 1) + ".txt");
    }

    private static String filenamePart(String value) {
        String slug = value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", "-")
                .replaceAll("^-+|-+$", "");
        return slug.isBlank() ? "domain" : slug;
    }

    record RegisteredPipeline(
            String title, process.ProcessWorkflowPipeline pipeline,
            String domain, Path snapshotDirectory) {}

    public void info(String text) {
        if (text == null || text.isBlank()) {
            return;
        }

        WorkflowRecorder recorder =
                new WorkflowRecorder(
                        new LogNode(LogKind.MESSAGE, "Log message"));

        recorder.setListener(this);
        recorder.added();
        recorder.start();
        recorder.message(text);
        recorder.finish(QueryStatus.OK, null, null);
    }

    /** One collapsible row of a {@link #structuredEntry}. */
    public record Row(String title, String summary, String detail) {}

    /**
     * Adds a single structured entry: a titled root with a short {@code summary}
     * and one collapsible child {@link Row} per item — instead of one giant text
     * blob. Keeps long lists (e.g. every colliding QID) off the top level so a
     * specific entry stays reachable.
     */
    public void structuredEntry(String title, String summary, List<Row> rows) {
        WorkflowRecorder recorder =
                new WorkflowRecorder(
                        new LogNode(LogKind.MESSAGE, title == null ? "" : title));

        recorder.setListener(this);
        recorder.added();
        recorder.start();
        LogNode root = recorder.root();
        if (rows != null) {
            for (Row r : rows) {
                if (r == null) {
                    continue;
                }
                recorder.addSubquery(
                        root, r.title(), "",
                        r.detail() == null ? "" : r.detail(),
                        r.summary());
            }
        }
        recorder.finish(QueryStatus.OK, summary, null);
    }
}
