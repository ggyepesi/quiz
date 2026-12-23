package domain.workbench.modelbuilder.ui;

import domain.config.ConfigurationReferenceProjection;
import domain.config.GeneratedProjectModel;
import domain.config.TextSource;
import domain.datasource.evidence.TextPassages;
import domain.datasource.perseus.PerseusChapterUrn;
import domain.datasource.text.TextDatasourceProvider;
import domain.workbench.ui.ConfigurationTreePanel;
import objectview.utils.swing.GridBagUtils;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Edits one text source: the work it is the text of, the site, its pages in reading
 * order and where its author divided it. Its name is renamed from the project tree, like
 * every declaration there.
 *
 * <p>Like the other configuration editors, controls hold a draft that {@link #applyEdits()}
 * writes when the reader leaves the text source or saves; an imported text source is
 * shown and never written.</p>
 */
final class TextSourceEditorPanel extends JPanel {

    private final JTextField workField = new JTextField(12);
    private final JComboBox<TextSource.Site> siteBox =
            new JComboBox<>(Arrays.stream(TextSource.Site.values())
                    .filter(site -> site != TextSource.Site.CITED_PASSAGE).toArray(TextSource.Site[]::new));
    private final JComboBox<TextPassages.Division> divisionBox =
            new JComboBox<>(TextPassages.Division.values());
    private final CardLayout divisionLayout = new CardLayout();
    private final JPanel divisionControl = new JPanel(divisionLayout);
    private final JTextArea pagesArea = new JTextArea(6, 48);
    private final JButton browseChapters = new JButton("Browse Perseus chapters…");
    private final JLabel locatorsLabel = new JLabel();
    private final JLabel title = new JLabel(" ");
    private final ConfigurationTreePanel configuration =
            new ConfigurationTreePanel("text-source-configuration", "Text source settings");
    private final JPanel definition = new JPanel(new BorderLayout(4, 4));
    private final JPanel retainedDetail = new JPanel(new BorderLayout(4, 4));
    private final JTextPane overview = new JTextPane();
    private final JScrollPane overviewDetail = ConfigurationTreePanel.scrollDetail(overview);
    private TextSource shown;
    private Runnable browse;

    TextSourceEditorPanel() {
        super(new BorderLayout(4, 4));
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
        workField.setName("textSource.work");
        siteBox.setName("textSource.site");
        divisionBox.setName("textSource.division");
        pagesArea.setName("textSource.pages");
        overview.setName("textSource.overview");
        EditableComponents.keepReadOnly(overview);
        overview.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        workField.setToolTipText("The Wikidata item of the work this is the text of, e.g. Q205882");
        siteBox.addActionListener(e -> updateLocatorControls());
        siteBox.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index, boolean selected,
                    boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof TextSource.Site site) setText(site.label());
                return this;
            }
        });
        divisionBox.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index, boolean selected,
                    boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof TextPassages.Division division) setText(division.label());
                return this;
            }
        });

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.NORTHWEST;
        c.insets = new Insets(2, 0, 2, 6);
        int y = 0;
        GridBagUtils.labeledRow(form, c, y++, "Work (Wikidata item):", WikidataIdLines.qid(workField));
        GridBagUtils.labeledRow(form, c, y++, "Site:", siteBox);
        JPanel locations = new JPanel(new BorderLayout(2, 2));
        locations.add(new JScrollPane(pagesArea), BorderLayout.CENTER);
        JPanel browsing = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        browseChapters.setVisible(false);
        browseChapters.addActionListener(event -> { if (browse != null) browse.run(); });
        browsing.add(browseChapters);
        locations.add(browsing, BorderLayout.SOUTH);
        GridBagUtils.labeledRow(form, c, y++, locatorsLabel, locations);
        divisionControl.add(divisionBox, "configurable");
        divisionControl.add(new JLabel("Numbered sections (from the edition)"), "edition");
        GridBagUtils.labeledRow(form, c, y++, "Divided by:", divisionControl);
        add(title, BorderLayout.NORTH);
        definition.add(form, BorderLayout.CENTER);
        definition.add(new JLabel("<html>A story recipe reads the text sources it names; each work reads "
                + "those that name it.</html>"), BorderLayout.SOUTH);
        add(configuration, BorderLayout.CENTER);
    }

    /** Shows {@code text}; null shows nothing selected. */
    void edit(GeneratedProjectModel project, TextSource text) {
        shown = text;
        if (text != null && text.retainedPassage() != null) {
            var passage = text.retainedPassage();
            retainedDetail.removeAll();
            var quote = new JTextArea(passage.excerpt());
            quote.setEditable(false);
            quote.setLineWrap(true);
            quote.setWrapStyleWord(true);
            retainedDetail.add(new JScrollPane(quote), BorderLayout.CENTER);
            retainedDetail.add(new objectview.render.TextRow("Citation", objectview.field.FieldPath.ROOT,
                    objectview.field.LinkedTextSequence.of(objectview.field.LinkedTextSequence.link(
                            text.description(), passage.document().url()))), BorderLayout.NORTH);
            refreshDeclaration(project);
            return;
        }
        workField.setText(text == null ? "" : text.workQid());
        siteBox.setSelectedItem(text == null ? TextSource.Site.WIKISOURCE : text.site());
        pagesArea.setText(text == null ? "" : String.join("\n", text.pages()));
        divisionBox.setSelectedItem(text == null ? TextSource.DEFAULT_DIVISION
                : Objects.requireNonNullElse(text.division(), TextSource.DEFAULT_DIVISION));
        updateLocatorControls();
        refreshDeclaration(project);
    }

    private void updateLocatorControls() {
        boolean perseus = site() == TextSource.Site.PERSEUS;
        browseChapters.setVisible(perseus && browse != null);
        browseChapters.setEnabled(shown != null && !shown.isImported());
        locatorsLabel.setText(perseus ? "CTS chapter URNs, one per line:" : "Pages, one per line:");
        pagesArea.setToolTipText(perseus
                ? "Use a versioned English CTS URN, e.g. urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5"
                : "One exact page title per line in reading order (subpages keep their /)");
        divisionLayout.show(divisionControl, site().hasConfigurableDivision() ? "configurable" : "edition");
        divisionBox.setEnabled(shown != null && !shown.isImported());
    }

    /** Updates the declaration name and references without touching the draft controls. */
    void refreshDeclaration(GeneratedProjectModel project) {
        title.setText(shown == null ? "Select a text source."
                : "<html><b>" + escape(shown.name()) + "</b></html>");
        refreshOverview();
        configuration.setVisible(shown != null);
        configuration.show(shown == null ? null
                : ConfigurationReferenceProjection.forTextSource(project, shown),
                node -> ConfigurationReferenceProjection.TEXT_SOURCE_OVERVIEW.equals(node.detailKey())
                        ? overviewDetail : shown.retainedPassage() == null ? definition : retainedDetail);
    }

    private void refreshOverview() {
        overview.setText(shown == null ? "" : String.join("\n\n", TextDatasourceProvider.documentOverview(shown)));
        overview.setCaretPosition(0);
    }

    ConfigurationTreePanel configurationTree() { return configuration; }

    void browseChapters(Runnable action) {
        browse = action;
        updateLocatorControls();
    }

    /** Adds only the selected citation to the applied source. Any draft is resolved by the host first. */
    boolean addPerseusChapter(String citation) {
        var chapter = PerseusChapterUrn.parse(citation);
        if (shown == null || shown.isImported() || differs() || shown.site() != TextSource.Site.PERSEUS
                || chapter == null || shown.pages().contains(citation)
                || shown.pages().stream().map(PerseusChapterUrn::parse).filter(Objects::nonNull)
                        .noneMatch(configured -> configured.edition().equals(chapter.edition()))) return false;
        var locations = new ArrayList<>(shown.pages());
        locations.add(citation);
        shown.pages(locations);
        pagesArea.setText(String.join("\n", locations));
        refreshOverview();
        return true;
    }

    /** Whether the draft differs from the shown text source. */
    boolean differs() {
        return shown != null && !shown.isImported() && shown.retainedPassage() == null
                && !(work().equals(shown.workQid()) && Objects.equals(site(), shown.site())
                        && Objects.equals(division(), shown.division())
                        && pages().equals(shown.pages()));
    }

    /** Writes the draft to the shown text source; true when that changed it. */
    boolean applyEdits() {
        if (!differs()) return false;
        writeDraft(shown);
        refreshOverview();
        return true;
    }

    void writeDraft(TextSource target) {
        target.workQid(work());
        target.site(site());
        target.division(division());
        target.pages(pages());
    }

    private String work() {
        return workField.getText().trim().toUpperCase(java.util.Locale.ROOT);
    }

    private TextSource.Site site() {
        return (TextSource.Site) siteBox.getSelectedItem();
    }

    private TextPassages.Division division() {
        return site().hasConfigurableDivision() ? (TextPassages.Division) divisionBox.getSelectedItem() : null;
    }

    private List<String> pages() {
        return Arrays.stream(pagesArea.getText().split("\\R"))
                .map(String::trim).filter(line -> !line.isEmpty()).distinct().toList();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
