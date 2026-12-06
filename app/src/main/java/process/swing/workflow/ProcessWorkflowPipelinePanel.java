package process.swing.workflow;

import process.ProcessWorkflowPipeline;
import process.PhaseExplanation;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Interactive, compact block view of a {@link ProcessWorkflowPipeline}. */
public final class ProcessWorkflowPipelinePanel extends JPanel {
    private static final int PHASE_BLOCK_WIDTH = 190;
    private static final int PHASE_BLOCK_HEIGHT = 108;

    /** Display consecutive phases as one block while retaining their separate run states. */
    public record PhaseGroup(String title, List<Pass> passes) {
        public PhaseGroup {
            passes = List.copyOf(passes);
            if (passes.size() < 2) throw new IllegalArgumentException("A phase group needs multiple passes");
        }

        public record Pass(String phaseId, String title) { }

        public String firstPhaseId() { return passes.getFirst().phaseId(); }
    }

    private final ProcessWorkflowPipeline pipeline;
    private final Map<String, PhaseGroup> groups = new LinkedHashMap<>();
    private final JPanel graph = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 10));
    private final JPanel details = new JPanel();
    private final Map<String, JButton> blocks = new LinkedHashMap<>();
    private final Timer elapsedClock = new Timer(1_000, e -> refresh());
    private String selectedId;
    private boolean selectedByReader;
    private java.util.function.Consumer<PhaseExplanation.ModelReference> navigateReference =
            reference -> { };

    public ProcessWorkflowPipelinePanel(ProcessWorkflowPipeline pipeline) {
        this(pipeline, List.of());
    }

    public ProcessWorkflowPipelinePanel(ProcessWorkflowPipeline pipeline, List<PhaseGroup> groups) {
        super(new BorderLayout(8, 8));
        this.pipeline = pipeline;
        groups.forEach(group -> this.groups.put(group.firstPhaseId(), group));
        details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
        details.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                new JScrollPane(graph), new JScrollPane(details));
        split.setResizeWeight(0.68);
        split.setDividerLocation(0.68);
        add(split, BorderLayout.CENTER);
        setPreferredSize(new Dimension(900, 500));

        pipeline.addListener(() -> SwingUtilities.invokeLater(this::refresh));
        refresh();
    }

    /** Routes a class/field/property chip into the host application's Explorer. */
    public void onNavigateReference(
            java.util.function.Consumer<PhaseExplanation.ModelReference> handler) {
        navigateReference = handler == null ? reference -> { } : handler;
    }

    @Override public void addNotify() {
        super.addNotify();
        elapsedClock.start();
    }

    @Override public void removeNotify() {
        elapsedClock.stop();
        super.removeNotify();
    }

    private void refresh() {
        var phases = pipeline.snapshot();
        var snapshot = visiblePhases(phases);
        if (blocks.isEmpty()) {
            for (int i = 0; i < snapshot.size(); i++) {
                ProcessWorkflowPipeline.Phase phase = snapshot.get(i).phase();
                JButton block = new JButton();
                // A phase shows its title, status/elapsed time, and current summary. Titles and
                // summaries may each wrap, so the old 72-pixel block clipped Generate/Build steps.
                block.setPreferredSize(new Dimension(PHASE_BLOCK_WIDTH, PHASE_BLOCK_HEIGHT));
                block.addActionListener(e -> select(phase.id()));
                blocks.put(phase.id(), block);
                graph.add(block);
                if (i + 1 < snapshot.size()) graph.add(new JLabel("→"));
            }
        }
        var active = runningPhase(snapshot);
        String previousSelection = selectedId;
        if (!selectedByReader && active != null) {
            selectedId = active.phase().id();
        } else if (selectedId == null && !snapshot.isEmpty()) {
            selectedId = snapshot.get(0).phase().id();
        }
        for (ProcessWorkflowPipeline.PhaseState state : snapshot) {
            JButton block = blocks.get(state.phase().id());
            block.setText(html(state));
            block.setBackground(color(state.status()));
            block.setOpaque(true);
            block.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(state.phase().id().equals(selectedId)
                            ? new Color(35, 90, 170) : color(state.status()).darker(),
                            state.phase().id().equals(selectedId) ? 3 : 1),
                    BorderFactory.createEmptyBorder(5, 7, 5, 7)));
        }
        ProcessWorkflowPipeline.PhaseState selected = snapshot.stream()
                .filter(s -> s.phase().id().equals(selectedId)).findFirst().orElse(null);
        if (selected != null) showExplanation(selected, phases);
        if (!selectedByReader && active != null && !active.phase().id().equals(previousSelection)) {
            graph.scrollRectToVisible(blocks.get(active.phase().id()).getBounds());
        }
        graph.revalidate();
        graph.repaint();
    }

    String runningPhaseTitle() {
        var running = runningPhase(visiblePhases(pipeline.snapshot()));
        return running == null ? "" : running.phase().title();
    }

    private static ProcessWorkflowPipeline.PhaseState runningPhase(
            List<ProcessWorkflowPipeline.PhaseState> phases) {
        return phases.stream().filter(state -> state.status() == ProcessWorkflowPipeline.Status.RUNNING)
                .findFirst().orElse(null);
    }

    private List<ProcessWorkflowPipeline.PhaseState> visiblePhases(
            List<ProcessWorkflowPipeline.PhaseState> phases) {
        var grouped = groupPhases(phases);
        if (grouped.stream().noneMatch(state -> pipeline.numberDisplayedPhase(state.phase()))) return grouped;
        var numbered = new ArrayList<ProcessWorkflowPipeline.PhaseState>();
        int ordinal = 0;
        for (var state : grouped) {
            var phase = state.phase();
            if (!pipeline.numberDisplayedPhase(phase)) {
                numbered.add(state);
                continue;
            }
            var displayed = new ProcessWorkflowPipeline.Phase(phase.id(),
                    ++ordinal + " · " + phase.title(), phase.description(),
                    phase.details(), phase.explanation());
            numbered.add(new ProcessWorkflowPipeline.PhaseState(displayed, state.status(),
                    state.summary(), state.startedAtNanos(), state.elapsedMillis()));
        }
        return numbered;
    }

    private List<ProcessWorkflowPipeline.PhaseState> groupPhases(
            List<ProcessWorkflowPipeline.PhaseState> phases) {
        if (groups.isEmpty()) return phases;
        var visible = new ArrayList<ProcessWorkflowPipeline.PhaseState>();
        for (int i = 0; i < phases.size(); i++) {
            var phase = phases.get(i);
            var group = groups.get(phase.phase().id());
            int end = group == null ? i + 1 : i + group.passes().size();
            if (group == null || end > phases.size()
                    || !phases.subList(i, end).stream().map(member -> member.phase().id()).toList()
                            .equals(group.passes().stream().map(PhaseGroup.Pass::phaseId).toList())) {
                visible.add(phase);
                continue;
            }
            visible.add(groupState(group, phases.subList(i, end)));
            i = end - 1;
        }
        return visible;
    }

    private static ProcessWorkflowPipeline.PhaseState groupState(
            PhaseGroup group, List<ProcessWorkflowPipeline.PhaseState> members) {
        var statuses = members.stream().map(ProcessWorkflowPipeline.PhaseState::status).toList();
        var status = List.of(ProcessWorkflowPipeline.Status.FAILED, ProcessWorkflowPipeline.Status.PARTIAL,
                        ProcessWorkflowPipeline.Status.CANCELLED, ProcessWorkflowPipeline.Status.RUNNING)
                .stream().filter(statuses::contains).findFirst().orElseGet(() -> {
                    if (statuses.stream().allMatch(s -> s == ProcessWorkflowPipeline.Status.COMPLETED)) {
                        return ProcessWorkflowPipeline.Status.COMPLETED;
                    }
                    return statuses.contains(ProcessWorkflowPipeline.Status.COMPLETED)
                            ? ProcessWorkflowPipeline.Status.RUNNING : ProcessWorkflowPipeline.Status.PENDING;
                });
        String summary = "";
        for (int i = 0; i < members.size(); i++) {
            var member = members.get(i);
            String title = group.passes().get(i).title();
            if (summary.isEmpty() && member.status() == status && status != ProcessWorkflowPipeline.Status.PENDING
                    && status != ProcessWorkflowPipeline.Status.COMPLETED) summary = title;
        }
        var phase = new ProcessWorkflowPipeline.Phase(group.firstPhaseId(), group.title(), "", List.of());
        return new ProcessWorkflowPipeline.PhaseState(phase, status, summary,
                members.stream().mapToLong(ProcessWorkflowPipeline.PhaseState::startedAtNanos)
                        .filter(start -> start > 0).min().orElse(0),
                members.stream().mapToLong(ProcessWorkflowPipeline.PhaseState::elapsedMillis).sum());
    }

    private void select(String id) {
        selectedId = id;
        selectedByReader = true;
        refresh();
    }

    /** The phase whose explanation is visible; package-private for the UI contract test. */
    String selectedPhaseId() { return selectedId; }

    private String html(ProcessWorkflowPipeline.PhaseState state) {
        String elapsed = isTimed(state) ? " · " + formatElapsed(state.elapsedMillis()) : "";
        String summary = state.summary().isBlank() || !waiting(state).isBlank() ? "" : "<br><small>"
                + escape(shorten(state.summary(), 55)) + "</small>";
        return "<html><center><b>" + escape(state.phase().title()) + "</b><br>"
                + escape(statusText(state)) + elapsed + summary + "</center></html>";
    }

    private String statusText(ProcessWorkflowPipeline.PhaseState state) {
        String wait = waiting(state);
        return wait.isBlank() ? state.status().toString() : wait;
    }

    private String waiting(ProcessWorkflowPipeline.PhaseState state) {
        return state.status() == ProcessWorkflowPipeline.Status.RUNNING ? pipeline.decisionWait() : "";
    }

    private void addStatusBox(String title, ProcessWorkflowPipeline.PhaseState state) {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setAlignmentX(LEFT_ALIGNMENT);
        box.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(color(state.status()).darker()),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        box.setBackground(color(state.status()));
        if (!title.isBlank()) box.add(wrapped(title));
        box.add(new JLabel("Status: " + statusText(state)
                + (isTimed(state) ? " · " + formatElapsed(state.elapsedMillis()) : "")));
        if (waiting(state).isBlank() && !state.summary().isBlank()) {
            box.add(wrapped("Run: " + state.summary()));
        }
        box.setMaximumSize(new Dimension(Integer.MAX_VALUE, box.getPreferredSize().height));
        details.add(box);
        details.add(Box.createVerticalStrut(8));
    }

    private void showExplanation(ProcessWorkflowPipeline.PhaseState state,
                                 List<ProcessWorkflowPipeline.PhaseState> phases) {
        details.removeAll();
        JLabel title = new JLabel("<html><h2>" + escape(state.phase().title())
                + "</h2></html>");
        title.setAlignmentX(LEFT_ALIGNMENT);
        details.add(title);

        var group = groups.get(state.phase().id());
        if (group == null) {
            addStatusBox("", state);
            PhaseExplanation explanation = state.phase().explanation();
            String purpose = explanation.isEmpty()
                    ? state.phase().description() : explanation.purpose();
            addTextSection("Why", purpose);
            addListSection("Consumes", explanation.inputs());
            addListSection("What happens", explanation.operations().isEmpty()
                    ? state.phase().details() : explanation.operations());
            addListSection("Produces", explanation.outputs());
            addReferences(explanation.references());
            addExamples(explanation.examples());
        } else {
            for (var pass : group.passes()) {
                phases.stream().filter(phase -> phase.phase().id().equals(pass.phaseId()))
                        .findFirst().ifPresent(phase -> addStatusBox(pass.title(), phase));
            }
        }

        details.add(Box.createVerticalGlue());
        details.revalidate();
        details.repaint();
    }

    private void addTextSection(String heading, String text) {
        if (text == null || text.isBlank()) return;
        addHeading(heading);
        JLabel label = wrapped(text);
        label.setAlignmentX(LEFT_ALIGNMENT);
        details.add(label);
        details.add(Box.createVerticalStrut(7));
    }

    private void addListSection(String heading, java.util.List<String> values) {
        if (values == null || values.isEmpty()) return;
        addHeading(heading);
        for (String value : values) {
            JLabel label = wrapped("• " + value);
            label.setAlignmentX(LEFT_ALIGNMENT);
            details.add(label);
            details.add(Box.createVerticalStrut(2));
        }
        details.add(Box.createVerticalStrut(5));
    }

    private void addReferences(java.util.List<PhaseExplanation.ModelReference> refs) {
        if (refs == null || refs.isEmpty()) return;
        addHeading("Configuration");
        JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
        chips.setAlignmentX(LEFT_ALIGNMENT);
        for (PhaseExplanation.ModelReference reference : refs) {
            JButton chip = new JButton(reference.label());
            chip.setMargin(new java.awt.Insets(2, 6, 2, 6));
            chip.setToolTipText(reference.kind() + " — open in Explorer");
            chip.addActionListener(e -> navigateReference.accept(reference));
            chips.add(chip);
        }
        details.add(chips);
        details.add(Box.createVerticalStrut(5));
    }

    private void addExamples(java.util.List<PhaseExplanation.PhaseExample> examples) {
        if (examples == null || examples.isEmpty()) return;
        addHeading("Examples");
        for (PhaseExplanation.PhaseExample example : examples) {
            JPanel card = new JPanel();
            card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
            card.setAlignmentX(LEFT_ALIGNMENT);
            card.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(190, 195, 202)),
                    BorderFactory.createEmptyBorder(6, 8, 6, 8)));
            JLabel name = new JLabel("<html><b>" + escape(example.title())
                    + "</b> <font color='#666666'>" + example.kind() + "</font></html>");
            name.setAlignmentX(LEFT_ALIGNMENT);
            card.add(name);
            addExamplePart(card, "Input", example.input());
            addExamplePart(card, "Evidence", example.evidence());
            addExamplePart(card, "Result", example.output());
            if (!example.references().isEmpty()) {
                JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 2));
                chips.setAlignmentX(LEFT_ALIGNMENT);
                for (PhaseExplanation.ModelReference reference : example.references()) {
                    JButton chip = new JButton(reference.label());
                    chip.setMargin(new java.awt.Insets(1, 5, 1, 5));
                    chip.addActionListener(e -> navigateReference.accept(reference));
                    chips.add(chip);
                }
                card.add(chips);
            }
            details.add(card);
            details.add(Box.createVerticalStrut(6));
        }
    }

    private static void addExamplePart(JPanel card, String title, java.util.List<String> rows) {
        if (rows == null || rows.isEmpty()) return;
        card.add(Box.createVerticalStrut(4));
        JLabel heading = new JLabel("<html><b>" + escape(title) + "</b></html>");
        heading.setAlignmentX(LEFT_ALIGNMENT);
        card.add(heading);
        for (String row : rows) {
            JLabel label = wrapped("• " + row);
            label.setAlignmentX(LEFT_ALIGNMENT);
            card.add(label);
        }
    }

    private void addHeading(String text) {
        JLabel heading = new JLabel("<html><b>" + escape(text) + "</b></html>");
        heading.setAlignmentX(LEFT_ALIGNMENT);
        details.add(heading);
        details.add(Box.createVerticalStrut(3));
    }

    private static JLabel wrapped(String text) {
        JLabel label = new JLabel("<html><div style='width:310px'>"
                + escape(text) + "</div></html>");
        label.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        return label;
    }

    private static boolean isTimed(ProcessWorkflowPipeline.PhaseState state) {
        return state.status() != ProcessWorkflowPipeline.Status.PENDING
                && state.startedAtNanos() > 0;
    }

    static String formatElapsed(long elapsedMillis) {
        if (elapsedMillis < 1_000) return "<1s";
        long seconds = elapsedMillis / 1_000;
        long hours = seconds / 3_600;
        long minutes = seconds % 3_600 / 60;
        long remainder = seconds % 60;
        if (hours > 0) return "%dh %02dm %02ds".formatted(hours, minutes, remainder);
        if (minutes > 0) return "%dm %02ds".formatted(minutes, remainder);
        return seconds + "s";
    }

    private static Color color(ProcessWorkflowPipeline.Status status) {
        return switch (status) {
            case PENDING -> new Color(225, 228, 232);
            case RUNNING -> new Color(130, 185, 245);
            case COMPLETED -> new Color(145, 210, 155);
            case PARTIAL -> new Color(245, 190, 105);
            case FAILED -> new Color(235, 125, 125);
            case CANCELLED -> new Color(185, 180, 195);
        };
    }

    private static String shorten(String value, int max) {
        String oneLine = value.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max - 1) + "…";
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }
}
