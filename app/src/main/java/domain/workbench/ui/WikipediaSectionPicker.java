package domain.workbench.ui;

import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleSectionSpec;
import domain.datasource.wikipedia.discovery.WikipediaDiscoveryQuery;
import domain.datasource.wikipedia.discovery.WikipediaDiscoveryQuery.Article;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import domain.workbench.execution.ui.SwingQueryRunner;
import process.swing.Dialogs;
import wikidata.WikidataIds;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Browses the same section text that field acquisition can read. */
final class WikipediaSectionPicker extends JPanel {
    private static final int FETCH_LIMIT = 8;
    private static final int PREVIEW_LENGTH = 1800;

    private final List<String> configured;
    private final JLabel status = new JLabel();
    private final JTextField search = new JTextField();
    private final JLabel matches = new JLabel();
    private final JList<SectionChoice> headings = new JList<>();
    private final JTextArea preview = new JTextArea(8, 48);
    private final JButton use = new JButton("Use section");
    private final JButton manual = new JButton("Enter heading…");
    private final JButton fetch = new JButton();
    private final JButton close = new JButton("Close");
    private List<SectionChoice> allHeadings = List.of();
    private boolean fetching;
    private String fetchCaption = "";

    WikipediaSectionPicker(List<String> configured) {
        super(new BorderLayout(6, 6));
        this.configured = List.copyOf(configured);
        headings.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        headings.setVisibleRowCount(8);
        headings.addListSelectionListener(event -> showPreview());
        preview.setEditable(false);
        preview.setLineWrap(true);
        preview.setWrapStyleWord(true);
        JLabel searchLabel = new JLabel("Search headings");
        searchLabel.setLabelFor(search);
        search.setToolTipText("Search by the full heading path, such as Description > Bark.");
        search.getDocument().addDocumentListener(SimpleDocumentListener.of(this::filterHeadings));
        JPanel searchRow = new JPanel(new BorderLayout(6, 0));
        searchRow.add(searchLabel, BorderLayout.WEST);
        searchRow.add(search, BorderLayout.CENTER);
        searchRow.add(matches, BorderLayout.EAST);

        JPanel articles = new JPanel(new BorderLayout(6, 6));
        articles.add(searchRow, BorderLayout.NORTH);
        articles.add(new JScrollPane(headings), BorderLayout.CENTER);
        articles.add(new JScrollPane(preview), BorderLayout.SOUTH);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(fetch);
        actions.add(manual);
        actions.add(use);
        actions.add(close);
        add(status, BorderLayout.NORTH);
        add(articles, BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        showPreview();
    }

    static void choose(Component parent, List<WikidataDynamicObject> members,
            SwingQueryRunner runner, List<String> configured, Consumer<String> add) {
        var dialog = Dialogs.reviewDialog(parent, "Choose a Wikipedia section");
        var picker = new WikipediaSectionPicker(configured);
        var retained = retainedArticles(members);
        var pending = unreadMembers(members);
        picker.showArticles(retained, "");
        picker.wire(dialog, add, retained, pending, runner);
        dialog.setContentPane(picker);
        dialog.pack();
        dialog.setMinimumSize(new Dimension(560, 410));
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private void wire(JDialog dialog, Consumer<String> add, List<Article> retained,
            List<WikidataDynamicObject> pending, SwingQueryRunner runner) {
        var complete = Dialogs.<String>completion(dialog, path -> {
            if (path != null) add.accept(path);
        });
        close.addActionListener(event -> complete.accept(null));
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (!fetching) complete.accept(null);
            }
        });
        use.addActionListener(event -> complete.accept(headings.getSelectedValue().path()));
        manual.addActionListener(event -> {
            String entered = JOptionPane.showInputDialog(dialog,
                    "Enter a heading, or a subsection path such as Description > Bark.");
            if (entered == null || entered.isBlank()) return;
            String path = normalizePath(entered);
            if (path.contains("|")) {
                JOptionPane.showMessageDialog(dialog, "Enter one section path at a time.",
                        "Enter heading", JOptionPane.INFORMATION_MESSAGE);
            } else if (configured.stream().anyMatch(path::equalsIgnoreCase)) {
                JOptionPane.showMessageDialog(dialog, "That section is already in the list.",
                        "Enter heading", JOptionPane.INFORMATION_MESSAGE);
            } else {
                complete.accept(path);
            }
        });
        fetchCaption = "Fetch " + pending.size() + " sample article" + (pending.size() == 1 ? "" : "s");
        fetch.setText(fetchCaption);
        fetch.setVisible(runner != null && !pending.isEmpty());
        fetch.setEnabled(runner != null && !runner.isRunning());
        fetch.addActionListener(event -> {
            if (fetching) {
                runner.cancel();
                return;
            }
            if (runner.isRunning()) return;
            fetching = true;
            fetch.setText("Cancel fetch");
            close.setEnabled(false);
            manual.setEnabled(false);
            use.setEnabled(false);
            status.setText("Fetching sample articles…");
            runner.runOnCompletion(WikipediaDiscoveryQuery.sample(pending), result -> {
                finishFetch();
                fetch.setVisible(false);
                var articles = new ArrayList<>(retained);
                articles.addAll(result);
                long unavailable = result.stream().filter(article -> !article.available()).count();
                showArticles(articles, unavailable == 0 ? "" : unavailable + (unavailable == 1 ? " sample article" : " sample articles") + " unavailable. ");
            }, problem -> {
                finishFetch();
                showArticles(retained, "Could not fetch the sample. ");
                status.setToolTipText(problem.getMessage());
            }, () -> {
                finishFetch();
                showArticles(retained, "Sample fetch cancelled. ");
            });
        });
        dialog.getRootPane().setDefaultButton(use);
    }

    private void finishFetch() {
        fetching = false;
        fetch.setText(fetchCaption);
        manual.setEnabled(true);
        close.setEnabled(true);
    }

    void showArticles(List<Article> articles, String prefix) {
        allHeadings = choices(articles, configured);
        long available = availableArticles(articles).size();
        String message = available == 0 ? "No articles available. You can enter a heading."
                : (allHeadings.isEmpty() ? "No additional headings with text in " : "Sections from ")
                        + available + (available == 1 ? " article" : " articles");
        status.setText(prefix + message);
        filterHeadings();
    }

    private void filterHeadings() {
        String query = normalizePath(search.getText()).toLowerCase(Locale.ROOT);
        SectionChoice selected = headings.getSelectedValue();
        List<SectionChoice> visible = query.isEmpty() ? allHeadings : allHeadings.stream()
                .filter(choice -> choice.path().toLowerCase(Locale.ROOT).contains(query)).toList();
        headings.setListData(visible.toArray(SectionChoice[]::new));
        if (!visible.isEmpty()) {
            int selectedIndex = selected == null ? 0 : Math.max(0, visible.indexOf(selected));
            headings.setSelectedIndex(selectedIndex);
            headings.ensureIndexIsVisible(selectedIndex);
        }
        matches.setText(query.isEmpty() ? "" : visible.isEmpty() ? "No matching headings"
                : visible.size() + " of " + allHeadings.size() + " headings");
        showPreview();
    }

    private static String normalizePath(String text) {
        return text.strip().replaceAll("\\s*>\\s*", " > ");
    }

    private void showPreview() {
        SectionChoice choice = headings.getSelectedValue();
        use.setEnabled(choice != null && !fetching);
        preview.setText(choice == null ? "" : choice.exampleArticle() + "\n\n" + choice.exampleText());
        preview.setCaretPosition(0);
    }

    static List<Article> retainedArticles(List<WikidataDynamicObject> members) {
        return WikipediaDiscoveryQuery.retained(
                members.stream().filter(value -> value.wikipediaArticle() != null).toList());
    }

    static List<WikidataDynamicObject> unreadMembers(List<WikidataDynamicObject> members) {
        Set<String> seen = new HashSet<>();
        members.stream().filter(value -> value.wikipediaArticle() != null)
                .map(WikipediaSectionPicker::articleKey).forEach(seen::add);
        return members.stream()
                .filter(value -> value.wikipediaArticle() == null)
                .filter(value -> !WikipediaCorrespondence.title(value).isBlank() || WikidataIds.isQid(value.qid()))
                .filter(value -> seen.add(articleKey(value))).limit(FETCH_LIMIT).toList();
    }

    private static String articleKey(WikidataDynamicObject value) {
        String title = WikipediaCorrespondence.title(value);
        return title.isBlank() ? value.qid() : title.replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    private static List<Article> availableArticles(List<Article> articles) {
        Set<String> seen = new HashSet<>();
        return articles.stream().filter(Article::available)
                .filter(article -> seen.add(article.article().document().documentId())).toList();
    }

    static List<SectionChoice> choices(List<Article> articles, List<String> configured) {
        var available = availableArticles(articles);
        Map<String, SectionChoice> byPath = new LinkedHashMap<>();
        Set<String> excluded = new HashSet<>();
        configured.forEach(path -> excluded.add(path.toLowerCase(Locale.ROOT)));
        for (var article : available) {
            var inArticle = new HashSet<String>();
            for (var passage : ArticleSectionSpec.passages(article.article())) {
                String path = passage.label();
                String key = path.toLowerCase(Locale.ROOT);
                if (path.isBlank() || path.contains("|") || excluded.contains(key) || !inArticle.add(key)) continue;
                byPath.compute(key, (ignored, choice) -> choice == null
                        ? new SectionChoice(path, 1, available.size(),
                                article.article().document().title(), excerpt(passage.text()))
                        : choice.anotherArticle());
            }
        }
        return byPath.values().stream().sorted(Comparator.comparingInt(SectionChoice::articles)
                .reversed().thenComparing(SectionChoice::path, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    private static String excerpt(String text) {
        return text.length() <= PREVIEW_LENGTH ? text : text.substring(0, PREVIEW_LENGTH) + "…";
    }

    record SectionChoice(String path, int articles, int total, String exampleArticle, String exampleText) {
        SectionChoice anotherArticle() {
            return new SectionChoice(path, articles + 1, total, exampleArticle, exampleText);
        }

        @Override public String toString() { return path + "  (" + articles + " of " + total + " articles)"; }
    }
}
