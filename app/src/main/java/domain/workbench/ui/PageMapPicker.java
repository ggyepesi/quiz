package domain.workbench.ui;

import domain.datasource.text.PageLinkMap;
import domain.datasource.text.PageLinks;
import domain.datasource.text.PageLinks.Link;
import domain.workbench.execution.ui.SwingQueryRunner;
import process.swing.Dialogs;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Reviews repeated entry links, then a link rule on one of those entries' pages. */
public final class PageMapPicker extends JPanel {
    private final PageLinks listing;
    private final Predicate<Link> profileLinks;
    private final SwingQueryRunner runner;
    private final PageLinkPicker entries;
    private final JTextArea instructions = new JTextArea(2, 55);
    private final JPanel content = new JPanel(new BorderLayout());
    private final JButton back = new JButton("Back to list");
    private final JButton next = new JButton("Review sample profile");
    private final JButton close = new JButton("Cancel");
    private final Consumer<PageLinkMap> completed;
    private PageLinkPicker profile;
    private boolean loading;
    private boolean closed;

    public static void open(Component parent, PageLinks listing, Predicate<Link> profileLinks,
            int maximumEntries, SwingQueryRunner runner, Consumer<PageLinkMap> accept) {
        JDialog dialog = Dialogs.reviewDialog(parent, "Map page links");
        var done = Dialogs.<PageLinkMap>completion(dialog, map -> {
            if (map != null) accept.accept(map);
        });
        var picker = new PageMapPicker(listing, profileLinks, maximumEntries, runner, done);
        Dialogs.completeOnClose(dialog, ignored -> picker.cancel(), () -> null);
        dialog.setContentPane(picker);
        dialog.setMinimumSize(new Dimension(560, 420));
        dialog.setSize(930, 715);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    PageMapPicker(PageLinks listing, Predicate<Link> profileLinks, int maximumEntries,
            SwingQueryRunner runner, Consumer<PageLinkMap> complete) {
        super(new BorderLayout(6, 6));
        this.listing = listing;
        this.profileLinks = profileLinks;
        this.runner = runner;
        completed = complete;
        entries = new PageLinkPicker(listing, ignored -> true, maximumEntries, this::updateActions);
        instructions.setEditable(false);
        instructions.setOpaque(false);
        instructions.setLineWrap(true);
        instructions.setWrapStyleWord(true);
        add(instructions, BorderLayout.NORTH);
        add(content, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        actions.add(back);
        actions.add(next);
        actions.add(close);
        add(actions, BorderLayout.SOUTH);
        back.addActionListener(event -> showEntries());
        next.addActionListener(event -> {
            if (profile == null) readProfile();
            else complete();
        });
        close.addActionListener(event -> cancel());
        showEntries();
    }

    private void showEntries() {
        profile = null;
        showPage(entries, "Click an entry. Review the highlighted links, then open a sample profile.");
    }

    private void readProfile() {
        var example = entries.example();
        if (entries.selection() == null || example == null || runner.isRunning()) return;
        loading = true;
        content.removeAll();
        content.revalidate();
        content.repaint();
        updateActions();
        instructions.setText("Reading the profile for " + example.name() + "…");
        runner.runOnCompletion(PageLinks.read(example.url()), page -> {
            if (closed) return;
            loading = false;
            profile = new PageLinkPicker(page, profileLinks, 1, this::updateActions);
            showPage(profile, "Click the link to use on this profile. Back to list lets you choose another sample.");
        }, error -> {
            if (closed) return;
            loading = false;
            showPage(entries, "Could not read " + example.name() + ". " + error.getMessage());
        }, () -> {
            if (closed) return;
            loading = false;
            showPage(entries, "Profile loading cancelled.");
        });
    }

    private void showPage(PageLinkPicker picker, String message) {
        content.removeAll();
        content.add(picker, BorderLayout.CENTER);
        instructions.setText(message);
        updateActions();
        content.revalidate();
        content.repaint();
    }

    private void updateActions() {
        back.setEnabled(profile != null && !loading);
        next.setText(profile == null ? "Review sample profile" : "Use page map");
        next.setEnabled(!loading && entries != null && (profile == null ? entries.selection() != null
                : profile.selection() != null));
    }

    private void complete() {
        if (loading || entries.selection() == null || profile.selection() == null) return;
        closed = true;
        completed.accept(new PageLinkMap(listing.url(), entries.selection().rule(), profile.selection().rule()));
    }

    private void cancel() {
        closed = true;
        if (loading) runner.cancel();
        completed.accept(null);
    }
}
