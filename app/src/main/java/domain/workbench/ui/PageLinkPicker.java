package domain.workbench.ui;

import domain.datasource.text.PageLinks;
import domain.datasource.text.PageLinks.Link;
import domain.datasource.text.PageLinks.Selection;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Picks a link rule from examples clicked in a read-only page preview. */
final class PageLinkPicker extends JPanel {
    private static final DefaultHighlighter.DefaultHighlightPainter MATCH =
            new DefaultHighlighter.DefaultHighlightPainter(new Color(0xffe48b));
    private final PageLinks page;
    private final Predicate<Link> eligible;
    private final int maximum;
    private final Runnable changed;
    private final boolean reviewing;
    private final List<Link> examples = new ArrayList<>();
    private final JComboBox<String> alternatives = new JComboBox<>();
    private final JTextArea matches = new JTextArea(4, 36);
    private final JEditorPane pageView = new JEditorPane("text/html", "");
    private final JScrollPane pageScroll = new JScrollPane(pageView);
    private final JButton clear = new JButton("Clear examples");
    private List<Selection> selections = List.of();
    private Link example;

    PageLinkPicker(PageLinks page, Predicate<Link> eligible, int maximum, Runnable changed) {
        this(page, eligible, maximum, null, changed);
    }

    PageLinkPicker(PageLinks page, Predicate<Link> eligible, int maximum, String rule, Runnable changed) {
        super(new BorderLayout(6, 6));
        this.page = page;
        this.eligible = eligible;
        this.maximum = maximum;
        this.changed = changed;
        reviewing = rule != null;
        pageView.setEditable(false);
        pageView.setName("page-map.preview");
        pageView.addHyperlinkListener(event -> {
            var link = page.clicked(event.getDescription());
            if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                if (link != null && eligible.test(link)) selectExample(link);
            } else if (event.getEventType() == HyperlinkEvent.EventType.ENTERED) {
                pageView.setToolTipText(link == null ? null : link.url());
            } else if (event.getEventType() == HyperlinkEvent.EventType.EXITED) {
                pageView.setToolTipText(null);
            }
        });
        // The page is rendered once; a new selection only moves the highlights.
        pageView.setText(page.preview(eligible));
        pageView.setCaretPosition(0);
        matches.setName("page-map.matches");
        matches.setEditable(false);
        matches.setLineWrap(true);
        matches.setWrapStyleWord(true);
        var label = new JLabel("Matching links");
        label.setLabelFor(alternatives);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        controls.add(label);
        controls.add(alternatives);
        if (!reviewing) controls.add(clear);
        var review = new JPanel(new BorderLayout(0, 4));
        review.add(controls, BorderLayout.NORTH);
        review.add(new JScrollPane(matches), BorderLayout.CENTER);
        add(pageScroll, BorderLayout.CENTER);
        add(review, BorderLayout.SOUTH);
        clear.addActionListener(event -> {
            examples.clear();
            example = null;
            suggest();
        });
        alternatives.addActionListener(event -> showSelection());
        if (reviewing) {
            var found = page.matching(rule, eligible);
            example = found.isEmpty() ? null : found.getFirst();
            showSelections(List.of(new Selection(rule, found)));
        } else {
            showSelection();
        }
    }

    Selection selection() {
        int index = alternatives.getSelectedIndex();
        return index < 0 || index >= selections.size() ? null : selections.get(index);
    }

    Link example() { return example; }

    boolean canUseSelection() {
        var selection = selection();
        return selection != null && !selection.matches().isEmpty() && selection.matches().size() <= maximum;
    }

    private void selectExample(Link link) {
        if (reviewing) {
            var selection = selection();
            if (maximum > 1 && selection != null && selection.matches().stream().anyMatch(
                    match -> match.url().equals(link.url()))) {
                example = link;
                changed.run();
            }
            return;
        }
        if (maximum == 1) examples.clear();
        if (!examples.contains(link)) examples.add(link);
        example = link;
        suggest();
    }

    private void suggest() {
        showSelections(page.suggest(examples, eligible, maximum));
    }

    private void showSelections(List<Selection> choices) {
        selections = choices;
        var options = IntStream.range(0, selections.size())
                .mapToObj(index -> "Match set " + (index + 1) + " (" + selections.get(index).matches().size() + ")")
                .toArray(String[]::new);
        alternatives.setModel(new DefaultComboBoxModel<>(options));
        showSelection();
    }

    private void showSelection() {
        var selection = selection();
        if (selection != null) {
            var found = selection.matches();
            String names = found.stream().map(Link::name).collect(Collectors.joining("\n"));
            if (found.isEmpty()) matches.setText("The saved rule matches no usable links on this page.");
            else if (found.size() > maximum) matches.setText((maximum == 1
                    ? "The saved rule must match one profile link."
                    : "The saved rule exceeds the preview limit of " + maximum + " entries.") + "\n" + names);
            else matches.setText(names);
        } else if (example != null) {
            matches.setText(noRuleExplanation());
        } else {
            matches.setText(page.matching("a[href]", eligible).isEmpty()
                    ? "This page has no links that can be used for this step."
                    : "Click a link on the page to see its matches.");
        }
        matches.setCaretPosition(0);
        alternatives.setEnabled(selections.size() > 1);
        clear.setEnabled(example != null);
        highlight(selection == null ? java.util.Set.of() : page.destinations(selection.rule(), eligible));
        changed.run();
    }

    /** Why no match set is offered: a limit hid the rules, or no rule covers every example. */
    private String noRuleExplanation() {
        if (page.suggest(examples, eligible, Integer.MAX_VALUE).isEmpty()) {
            return "No link rule matches these examples. Clear the examples and try another link.";
        }
        return maximum == 1
                ? "Every rule for this link also matches other links on this page. Click the link where it appears on its own, or go back and choose another sample."
                : "Every rule for these examples matches more than " + maximum + " links, the limit for one preview. Click an entry inside a smaller part of the page.";
    }

    private void highlight(java.util.Set<String> destinations) {
        var highlighter = pageView.getHighlighter();
        highlighter.removeAllHighlights();
        if (destinations.isEmpty()) return;
        var document = (HTMLDocument) pageView.getDocument();
        for (var anchor = document.getIterator(HTML.Tag.A); anchor.isValid(); anchor.next()) {
            var href = anchor.getAttributes().getAttribute(HTML.Attribute.HREF);
            if (href == null || !destinations.contains(href.toString())) continue;
            try {
                highlighter.addHighlight(anchor.getStartOffset(), anchor.getEndOffset(), MATCH);
            } catch (BadLocationException ignored) {
                // The document changed under the iterator; the next selection repaints the highlights.
            }
        }
    }
}
