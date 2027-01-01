package domain.datasource.discovery.ui;

import domain.datasource.text.PageMembershipDiscovery.Mark;
import domain.datasource.text.PageMembershipDiscovery.Marks;
import domain.datasource.text.PageMembershipDiscovery.MemberList;
import domain.datasource.text.PageMembershipDiscovery.Page;
import domain.datasource.text.PageMembershipDiscovery.TextBlock;
import process.swing.Dialogs;
import wikidata.ui.WikidataLinks;

import javax.swing.*;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter.DefaultHighlightPainter;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Displays retained page text and lets the reader assign a role to selected names. */
final class PageMembershipPicker extends JPanel {
    private record Row(int start, TextBlock block) {
        int end() { return start + block.text().length(); }
    }

    private final JTextPane article = new JTextPane();
    private final JTextArea marked = new JTextArea(3, 32);
    private final JButton mark = new JButton("Mark selection…");
    private final JButton clear = new JButton("Clear marks");
    private final JButton preview = new JButton("Preview matches");
    private final List<Row> rows = new ArrayList<>();
    private final List<Mark> members = new ArrayList<>();
    private final List<MemberList> memberLists = new ArrayList<>();
    private Mark group;

    static void open(Component owner, Page page, Marks initial, Consumer<Marks> complete) {
        var dialog = Dialogs.reviewDialog(owner, "Mark group and members");
        var done = Dialogs.<Marks>completion(dialog, marks -> {
            if (marks != null) complete.accept(marks);
        });
        Dialogs.completeOnClose(dialog, done, () -> null);
        dialog.setContentPane(new PageMembershipPicker(page, initial, done));
        dialog.setMinimumSize(new Dimension(560, 420));
        dialog.setSize(840, 675);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    PageMembershipPicker(Page page, Marks initial, Consumer<Marks> complete) {
        super(new BorderLayout(6, 6));
        article.setName("page-membership.article");
        article.setEditable(false);
        var link = new SimpleAttributeSet();
        StyleConstants.setForeground(link, new Color(0x0052a3));
        StyleConstants.setUnderline(link, true);
        var document = article.getStyledDocument();
        try {
            for (var block : page.blocks()) {
                var row = new Row(document.getLength(), block);
                rows.add(row);
                document.insertString(row.start(), block.text() + "\n\n", null);
                block.links().forEach(anchor -> document.setCharacterAttributes(row.start() + anchor.start(),
                        anchor.end() - anchor.start(), link, false));
            }
        } catch (BadLocationException invalid) {
            throw new IllegalStateException("Could not display the source page.", invalid);
        }
        article.setCaretPosition(0);
        article.addCaretListener(event -> mark.setEnabled(!selection().isEmpty()));
        article.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (!SwingUtilities.isLeftMouseButton(event) || article.getSelectionStart() != article.getSelectionEnd()) return;
                int position = article.viewToModel2D(event.getPoint());
                for (var row : rows) {
                    if (position < row.start() || position >= row.end()) continue;
                    int offset = position - row.start();
                    row.block().links().stream().filter(anchor -> offset >= anchor.start() && offset < anchor.end())
                            .findFirst().ifPresent(anchor -> assign(List.of(new Mark(row.block(), anchor.start(), anchor.end()))));
                    return;
                }
            }
        });
        mark.addActionListener(event -> {
            var ranges = selection();
            if (!ranges.isEmpty()) assign(ranges);
        });
        clear.addActionListener(event -> {
            group = null;
            members.clear();
            memberLists.clear();
            showMarks();
        });
        preview.addActionListener(event -> complete.accept(new Marks(group, members, memberLists)));
        var cancel = new JButton("Cancel");
        cancel.addActionListener(event -> complete.accept(null));
        var instructions = WikidataLinks.pane("");
        boolean repeatedLinks = page.blocks().stream().anyMatch(block ->
                block.evidence().links().stream().distinct().count() > block.links().size());
        WikidataLinks.setLinkedText(instructions, "Click a linked name, or highlight names and choose Mark selection. "
                + "Use Members list to mark several names at once. Leave out dates and surrounding text.\n"
                + (repeatedLinks ? "Some repeated linked names appear as text. Highlight them to mark them.\n" : "")
                + domain.datasource.wikipedia.discovery.WikipediaMembershipDiscovery.revisionUrl(
                        page.blocks().getFirst().evidence()));
        add(instructions, BorderLayout.NORTH);
        add(new JScrollPane(article), BorderLayout.CENTER);
        marked.setEditable(false);
        marked.setLineWrap(true);
        marked.setWrapStyleWord(true);
        var actions = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        for (var action : List.of(mark, clear, preview, cancel)) actions.add(action);
        var footer = new JPanel(new BorderLayout(0, 4));
        footer.add(new JScrollPane(marked), BorderLayout.CENTER);
        footer.add(actions, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        if (initial != null) {
            group = initial.group();
            members.addAll(initial.members());
            memberLists.addAll(initial.memberLists());
        }
        mark.setEnabled(false);
        showMarks();
    }

    List<Mark> selection() {
        int start = article.getSelectionStart();
        int end = article.getSelectionEnd();
        if (start >= end) return List.of();
        var ranges = new ArrayList<Mark>();
        for (var row : rows) {
            int from = Math.max(start, row.start()) - row.start();
            int to = Math.min(end, row.end()) - row.start();
            if (from >= to) continue;
            String text = row.block().text().substring(from, to);
            if (text.isBlank()) continue;
            from += text.length() - text.stripLeading().length();
            to -= text.length() - text.stripTrailing().length();
            ranges.add(new Mark(row.block(), from, to));
        }
        return ranges;
    }

    private void assign(List<Mark> ranges) {
        var roles = ranges.size() == 1 ? new String[]{"Group", "Member", "Members list", "Cancel"}
                : new String[]{"Members list", "Cancel"};
        int selected = Dialogs.choose(this, "Mark selection",
                String.join("\n", ranges.stream().map(Mark::name).toList()), roles, roles.length - 1);
        switch (roles[selected]) {
            case "Group" -> setGroup(ranges.getFirst());
            case "Member" -> addMember(ranges.getFirst());
            case "Members list" -> {
                try {
                    addMembersList(ranges);
                } catch (IllegalArgumentException invalid) {
                    Dialogs.showMessage(this, invalid.getMessage(), "Mark members list", JOptionPane.WARNING_MESSAGE);
                }
            }
            default -> { }
        }
    }

    void setGroup(Mark name) {
        group = name;
        members.remove(name);
        showMarks();
    }

    void addMember(Mark name) {
        if (name.equals(group) || members.contains(name)) return;
        members.add(name);
        showMarks();
    }

    void addMembersList(List<Mark> ranges) {
        var list = MemberList.fromSelection(ranges);
        if (memberLists.contains(list)) return;
        memberLists.add(list);
        showMarks();
    }

    private void showMarks() {
        var picked = new ArrayList<>(members);
        memberLists.forEach(list -> picked.addAll(list.names()));
        var shown = picked.stream().filter(name -> !name.equals(group)).distinct().toList();
        marked.setText("Group: " + (group == null ? "Choose a name" : group.name())
                + "\nMembers: " + String.join(", ", shown.stream().map(Mark::name).toList()));
        marked.setCaretPosition(0);
        clear.setEnabled(group != null || !picked.isEmpty());
        preview.setEnabled(group != null);
        var highlights = article.getHighlighter();
        highlights.removeAllHighlights();
        if (group != null) highlight(group, new Color(0xffe48b));
        shown.forEach(member -> highlight(member, new Color(0xcbe9c4)));
    }

    private void highlight(Mark name, Color color) {
        rows.stream().filter(row -> row.block() == name.block()).findFirst().ifPresent(row -> {
            try {
                article.getHighlighter().addHighlight(row.start() + name.start(), row.start() + name.end(),
                        new DefaultHighlightPainter(color));
            } catch (BadLocationException invalid) {
                throw new IllegalStateException("Could not highlight the marked name.", invalid);
            }
        });
    }
}
