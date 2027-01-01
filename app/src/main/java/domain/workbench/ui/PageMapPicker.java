package domain.workbench.ui;

import domain.datasource.text.PageLinkMap;
import domain.datasource.text.PageLinks;
import domain.datasource.text.PageLinks.Link;
import domain.workbench.execution.ui.SwingQueryRunner;
import process.swing.Dialogs;
import wikidata.ui.WikidataLinks;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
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
    private final PageLinkMap.Rules savedRules;
    private final JEditorPane instructions = WikidataLinks.pane("");
    private final JPanel content = new JPanel(new BorderLayout());
    private final JButton back = new JButton("Back to list");
    private final JButton next = new JButton("Review sample profile");
    private final JButton close = new JButton("Cancel");
    private final Consumer<PageLinkMap> completed;
    private PageLinkPicker profile;
    private boolean loading;
    private boolean closed;

    public static void open(Component parent, PageLinks listing, Predicate<Link> profileLinks,
            int maximumEntries, PageLinkMap.Rules savedRules, SwingQueryRunner runner, Consumer<PageLinkMap> accept) {
        JDialog dialog = Dialogs.reviewDialog(parent, savedRules == null ? "Map page links" : "Preview page map");
        var done = Dialogs.<PageLinkMap>completion(dialog, map -> {
            if (map != null) accept.accept(map);
        });
        var picker = new PageMapPicker(listing, profileLinks, maximumEntries, savedRules, runner, done);
        Dialogs.completeOnClose(dialog, ignored -> picker.cancel(), () -> null);
        dialog.setContentPane(picker);
        dialog.setMinimumSize(new Dimension(560, 420));
        dialog.setSize(930, 715);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    PageMapPicker(PageLinks listing, Predicate<Link> profileLinks, int maximumEntries,
            PageLinkMap.Rules savedRules, SwingQueryRunner runner, Consumer<PageLinkMap> complete) {
        super(new BorderLayout(6, 6));
        this.listing = listing;
        this.profileLinks = profileLinks;
        this.savedRules = savedRules;
        this.runner = runner;
        completed = complete;
        entries = new PageLinkPicker(listing, ignored -> true, maximumEntries,
                savedRules == null ? null : savedRules.entryLinks(), this::updateActions);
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
        showPage(entries, savedRules == null
                ? "Click an entry. Review the highlighted links, then open a sample profile."
                : "Review the highlighted entries. The first is selected as the sample. Click another match to change it.");
    }

    private void readProfile() {
        var example = entries.example();
        if (!entries.canUseSelection() || example == null || runner.isRunning()) return;
        loading = true;
        content.removeAll();
        content.revalidate();
        content.repaint();
        updateActions();
        WikidataLinks.setLinkedText(instructions, "Reading the profile for " + example.name() + "…");
        runner.runOnCompletion(PageLinks.read(example.url()), page -> {
            if (closed) return;
            loading = false;
            showProfile(example, page);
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

    void showProfile(Link example, PageLinks page) {
        profile = new PageLinkPicker(page, profileLinks, 1,
                savedRules == null ? null : savedRules.profileLinks(), this::updateActions);
        showPage(profile, example.name() + " · " + example.url() + "\n" + (savedRules == null
                ? "Click the link to use on this profile. Back to list lets you choose another sample."
                : "Review the highlighted profile link. Back to list lets you choose another sample."));
    }

    private void showPage(PageLinkPicker picker, String message) {
        content.removeAll();
        content.add(picker, BorderLayout.CENTER);
        WikidataLinks.setLinkedText(instructions, message);
        updateActions();
        content.revalidate();
        content.repaint();
    }

    private void updateActions() {
        back.setEnabled(profile != null && !loading);
        next.setText(profile == null ? "Review sample profile" : "Use page map");
        if (profile == null && savedRules != null && entries != null && entries.example() != null) {
            next.setToolTipText("Sample profile: " + entries.example().name());
        } else {
            next.setToolTipText(null);
        }
        next.setEnabled(!loading && entries != null && entries.canUseSelection()
                && (profile == null || profile.canUseSelection()));
    }

    private void complete() {
        if (loading || !entries.canUseSelection() || !profile.canUseSelection()) return;
        closed = true;
        completed.accept(new PageLinkMap(listing.url(), entries.selection().rule(), profile.selection().rule()));
    }

    private void cancel() {
        closed = true;
        if (loading) runner.cancel();
        completed.accept(null);
    }
}
