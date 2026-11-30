package domain.workbench.modelbuilder.ui;

import domain.config.TextSource;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.perseus.PerseusChapterUrn;
import domain.datasource.perseus.PerseusTextClient;
import domain.transform.DynamicViewable;
import domain.workbench.execution.ui.SwingQueryRunner;
import objectview.field.LinkedTextSequence;
import objectview.view.SearchableView;
import process.swing.Dialogs;
import process.swing.SwingCancellationConfirmation;
import work.Query;
import work.QueryContext;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Browse one of a text source's configured editions, then return only an explicitly added citation. */
final class PerseusChapterBrowser extends JPanel {
    private static final String CHAPTER = "Perseus chapter";
    private static final String SECTION = "Perseus section";

    static {
        objectview.field.RecordTypes.declare(CHAPTER, objectview.field.RecordTypes.display("Chapter"),
                objectview.field.RecordTypes.text("Citation"), objectview.field.RecordTypes.text("Status"));
        objectview.field.RecordTypes.declare(SECTION, objectview.field.RecordTypes.text("Text"),
                objectview.field.RecordTypes.value("Citation"));
    }

    private final TextSource source;
    private final SwingQueryRunner runner;
    private final Map<String, PerseusTextClient.Edition> editions = new LinkedHashMap<>();
    private final Map<String, String> configuredEditions = new LinkedHashMap<>();
    private final JComboBox<String> editionBox = new JComboBox<>();
    private final JPanel chapterPanel = new JPanel(new BorderLayout());
    private SearchableView chapterView;
    private String selectedChapter;
    private final JButton load = new JButton("Load chapters");
    private final JButton preview = new JButton("Preview chapter");
    private final JButton add = new JButton("Add chapter citation");
    private final JButton cancel = new JButton("Cancel request");
    private final JButton close = new JButton("Close");
    private final JTextArea status = new JTextArea(2, 25);
    private final JPanel previewPanel = new JPanel(new BorderLayout());
    private SearchableView previewView;
    private String previewed;
    private boolean busy;
    private boolean closed;

    static String show(Component parent, TextSource source, SwingQueryRunner runner) {
        var dialog = Dialogs.reviewDialog(parent, "Perseus chapters — " + source.name());
        var result = new AtomicReference<String>();
        Consumer<String> finish = Dialogs.completion(dialog, result::set);
        var browser = new PerseusChapterBrowser(source, runner, finish);
        Runnable requestClose = () -> {
            if (!browser.busy || SwingCancellationConfirmation.requestForVisibleRun(browser, runner::cancel)) {
                finish.accept(null);
            }
        };
        browser.close.addActionListener(event -> requestClose.run());
        Dialogs.completeOnClose(dialog, ignored -> requestClose.run(), () -> null);
        dialog.setContentPane(browser);
        dialog.setSize(new Dimension(960, 605));
        dialog.setMinimumSize(new Dimension(640, 410));
        dialog.setLocationRelativeTo(dialog.getOwner());
        try {
            dialog.setVisible(true);
        } finally {
            browser.closed = true;
            browser.clearPreview();
            browser.showChapters(List.of());
            dialog.dispose();
        }
        return result.get();
    }

    PerseusChapterBrowser(TextSource source, SwingQueryRunner runner, Consumer<String> added) {
        super(new BorderLayout(6, 6));
        this.source = source;
        this.runner = runner;
        for (String citation : source.pages()) {
            var parsed = PerseusChapterUrn.parse(citation);
            if (parsed != null) configuredEditions.putIfAbsent(parsed.edition(), citation);
        }
        configuredEditions.keySet().forEach(editionBox::addItem);
        editionBox.addActionListener(event -> showEdition());
        status.setEditable(false);
        status.setLineWrap(true);
        status.setWrapStyleWord(true);

        JPanel inputs = new JPanel(new FlowLayout(FlowLayout.LEADING));
        inputs.add(editionBox);
        inputs.add(load);
        add(inputs, BorderLayout.NORTH);
        chapterPanel.setPreferredSize(new Dimension(260, 320));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, chapterPanel, previewPanel);
        split.setDividerLocation(260);
        add(split, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        actions.add(preview);
        actions.add(add);
        actions.add(cancel);
        actions.add(close);
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(status, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);

        load.addActionListener(event -> loadEdition());
        preview.addActionListener(event -> previewChapter());
        SwingCancellationConfirmation.wire(cancel, this, () -> busy, runner::cancel);
        add.addActionListener(event -> {
            if (canAdd()) added.accept(previewed);
        });
        showEdition();
    }

    private void showEdition() {
        clearPreview();
        String edition = (String) editionBox.getSelectedItem();
        var loaded = editions.get(edition);
        showChapters(loaded == null ? List.of() : loaded.chapterCitations());
        status.setText(edition == null ? "Configure a valid Perseus chapter citation in Definition first."
                : loaded == null ? "Load the numbered chapters of " + edition + "."
                : loaded.chapterCitations().size() + " chapters. Select one, then click Preview chapter.");
        updateButtons();
    }

    private void loadEdition() {
        String edition = (String) editionBox.getSelectedItem();
        if (edition == null || editions.containsKey(edition) || busy || runner.isRunning()) return;
        String configured = configuredEditions.get(edition);
        run("Load Perseus chapters", edition, "Read the configured edition’s TEI and list its numbered chapters.",
                context -> new PerseusTextClient().edition(configured, context),
                result -> result.chapterCitations().size(), result -> {
                    editions.put(edition, result);
                    showEdition();
                });
    }

    /** The edition's chapters as searchable cards; selecting one only says what Preview would read. */
    private void showChapters(List<String> citations) {
        selectedChapter = null;
        if (chapterView != null) chapterView.dispose();
        chapterView = null;
        chapterPanel.removeAll();
        if (!citations.isEmpty()) {
            List<DynamicViewable> cards = citations.stream().map(citation -> {
                var card = new DynamicViewable(citation, citation.substring(citation.lastIndexOf(':') + 1));
                card.type(CHAPTER);
                card.put("Chapter", card.getDisplayName());
                card.put("Citation", citation);
                card.put("Status", source.pages().contains(citation) ? "Configured" : "");
                return card;
            }).toList();
            chapterView = SearchableView.builder(cards).sample(cards.getFirst()).columns(1)
                    .selectionListener(value -> {
                        clearPreview();
                        selectedChapter = value instanceof DynamicViewable card ? card.getIdentifier() : null;
                        if (selectedChapter != null) status.setText("Selected: " + selectedChapter);
                        updateButtons();
                    }).build();
            chapterView.setName("perseus.chapters");
            chapterPanel.add(chapterView, BorderLayout.CENTER);
        }
        chapterPanel.revalidate();
        chapterPanel.repaint();
    }

    private void previewChapter() {
        String citation = selectedChapter;
        var loaded = editions.get(editionBox.getSelectedItem());
        if (citation == null || loaded == null || busy || runner.isRunning()) return;
        clearPreview();
        run("Preview Perseus chapter", citation, "Read the selected chapter from the edition already loaded.",
                context -> loaded.chapter(citation, source.name()), List::size, passages -> {
                    if (!citation.equals(selectedChapter)) return;
                    showPreview(passages);
                    previewed = citation;
                    status.setText(citation + " — " + passages.size() + " numbered sections. "
                            + (source.pages().contains(citation) ? "Already configured." : "Add the chapter citation to use it."));
                });
    }

    private void showPreview(List<EvidenceFragment> passages) {
        List<DynamicViewable> cards = passages.stream().map(passage -> {
            var card = new DynamicViewable(passage.section(), passage.section());
            card.type(SECTION);
            card.put("Text", passage.excerpt());
            card.put("Citation", LinkedTextSequence.of(
                    LinkedTextSequence.link(passage.section(), passage.document().url())));
            return card;
        }).toList();
        previewView = SearchableView.builder(cards).sample(cards.getFirst()).columns(1).build();
        previewView.setName("perseus.sections");
        previewPanel.add(previewView, BorderLayout.CENTER);
        previewPanel.revalidate();
        previewPanel.repaint();
    }

    private void clearPreview() {
        previewed = null;
        if (previewView == null) return;
        previewView.dispose();
        previewView = null;
        previewPanel.removeAll();
        previewPanel.revalidate();
        previewPanel.repaint();
    }

    private boolean canAdd() {
        return !busy && previewed != null && previewed.equals(selectedChapter)
                && !source.pages().contains(previewed);
    }

    private void updateButtons() {
        Object edition = editionBox.getSelectedItem();
        editionBox.setEnabled(!busy && editionBox.getItemCount() > 1);
        if (chapterView != null) chapterView.setEnabled(!busy);
        load.setEnabled(!busy && edition != null && !editions.containsKey(edition));
        preview.setEnabled(!busy && selectedChapter != null);
        add.setEnabled(canAdd());
        cancel.setEnabled(busy);
    }

    @FunctionalInterface
    private interface Read<R> { R read(QueryContext context) throws Exception; }

    private <R> void run(String action, String citation, String description, Read<R> read,
            ToIntFunction<R> count, Consumer<R> success) {
        busy = true;
        status.setText(action + ": " + citation + "…");
        updateButtons();
        runner.runOnCompletion(new Query<R>() {
            @Override public String purpose() { return action; }
            @Override public String skeleton() { return description; }
            @Override public Map<String, String> parameters() { return Map.of("CTS citation", citation); }
            @Override public R execute(QueryContext context) throws Exception { return read.read(context); }
            @Override public int rowCount(R result) { return count.applyAsInt(result); }
        }, result -> finishRun(() -> success.accept(result)),
                error -> finishRun(() -> status.setText(action + " failed for " + citation + ": " + error.getMessage())),
                () -> finishRun(() -> status.setText(action + " cancelled: " + citation)));
    }

    private void finishRun(Runnable finished) {
        busy = false;
        if (closed) return;
        try {
            finished.run();
        } finally {
            updateButtons();
        }
    }
}
