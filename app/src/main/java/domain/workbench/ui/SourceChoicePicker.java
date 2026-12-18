package domain.workbench.ui;

import process.swing.Dialogs;

import javax.swing.DefaultListModel;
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
import java.awt.FlowLayout;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

/** One read-only chooser for what a configured datasource operation will read. */
public class SourceChoicePicker<T> extends JPanel {
    public static final String CHOOSE = "Choose…";

    public record Choice<T>(T value, String label, String coverage, String example) {
        public Choice(T value, String label) { this(value, label, "", ""); }

        @Override public String toString() {
            return coverage.isBlank() ? label : label + "  (" + coverage + ")";
        }
    }

    public record Manual<T>(String prompt, Function<String, T> parse) { }

    private final JLabel status = new JLabel();
    private final JTextField search = new JTextField();
    private final JLabel matches = new JLabel();
    private final JList<Choice<T>> options = new JList<>();
    private final JTextArea preview = new JTextArea(8, 48);
    private final JScrollPane previewScroll = new JScrollPane(preview);
    private final JButton use = new JButton("Use selected");
    private final JButton manual = new JButton("Enter manually…");
    private final JButton close = new JButton("Close");
    private List<Choice<T>> choices = List.of();

    protected SourceChoicePicker(String searchLabel) {
        super(new BorderLayout(6, 6));
        options.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        options.setVisibleRowCount(8);
        options.addListSelectionListener(event -> showPreview());
        preview.setEditable(false);
        preview.setLineWrap(true);
        preview.setWrapStyleWord(true);

        JLabel label = new JLabel(searchLabel);
        label.setLabelFor(search);
        search.getDocument().addDocumentListener(SimpleDocumentListener.of(this::filter));
        JPanel searchRow = new JPanel(new BorderLayout(6, 0));
        searchRow.add(label, BorderLayout.WEST);
        searchRow.add(search, BorderLayout.CENTER);
        searchRow.add(matches, BorderLayout.EAST);
        JPanel articles = new JPanel(new BorderLayout(6, 6));
        articles.add(searchRow, BorderLayout.NORTH);
        articles.add(new JScrollPane(options), BorderLayout.CENTER);
        articles.add(previewScroll, BorderLayout.SOUTH);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(manual);
        actions.add(use);
        actions.add(close);
        add(status, BorderLayout.NORTH);
        add(articles, BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        showPreview();
    }

    public static <T> void choose(Component parent, String title, String searchLabel,
            List<Choice<T>> choices, String description, T current, Manual<T> entry, Consumer<T> accept) {
        var picker = new SourceChoicePicker<T>(searchLabel);
        picker.showChoices(choices, description);
        picker.showDialog(parent, title, current, entry, accept);
    }

    protected final void showChoices(List<Choice<T>> choices, String description) {
        this.choices = List.copyOf(choices);
        status.setText(description);
        previewScroll.setVisible(choices.stream().anyMatch(choice -> !choice.example().isBlank()));
        filter();
    }

    protected final void showDialog(Component parent, String title, T current,
            Manual<T> entry, Consumer<T> accept) {
        JDialog dialog = Dialogs.reviewDialog(parent, title);
        var complete = Dialogs.<T>completion(dialog, value -> {
            if (value != null) accept.accept(value);
        });
        close.addActionListener(event -> complete.accept(null));
        Dialogs.completeOnClose(dialog, complete, () -> null);
        use.addActionListener(event -> complete.accept(options.getSelectedValue().value()));
        manual.setVisible(entry != null);
        if (entry != null) {
            manual.addActionListener(event -> {
                String entered = JOptionPane.showInputDialog(dialog, entry.prompt());
                if (entered == null || entered.isBlank()) return;
                T value;
                try {
                    value = entry.parse().apply(entered);
                } catch (IllegalArgumentException invalid) {
                    JOptionPane.showMessageDialog(dialog, invalid.getMessage(), title, JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                complete.accept(value);
            });
        }
        select(current);
        dialog.getRootPane().setDefaultButton(use);
        dialog.setContentPane(this);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private void filter() {
        String query = headingPath(search.getText()).toLowerCase(Locale.ROOT);
        Choice<T> selected = options.getSelectedValue();
        List<Choice<T>> visible = query.isEmpty() ? choices : choices.stream()
                .filter(choice -> choice.label().toLowerCase(Locale.ROOT).contains(query)).toList();
        var model = new DefaultListModel<Choice<T>>();
        model.addAll(visible);
        options.setModel(model);
        select(selected == null ? null : selected.value());
        matches.setText(query.isEmpty() ? "" : visible.isEmpty() ? "No matches"
                : visible.size() + " of " + choices.size());
        showPreview();
    }

    private void select(T current) {
        for (int i = 0; current != null && i < options.getModel().getSize(); i++) {
            if (current.equals(options.getModel().getElementAt(i).value())) {
                options.setSelectedIndex(i);
                options.ensureIndexIsVisible(i);
                return;
            }
        }
        if (options.getModel().getSize() > 0) options.setSelectedIndex(0);
    }

    static String headingPath(String text) {
        return text.strip().replaceAll("\\s*>\\s*", " > ");
    }

    private void showPreview() {
        Choice<T> choice = options.getSelectedValue();
        use.setEnabled(choice != null);
        preview.setText(choice == null ? "" : choice.example());
        preview.setCaretPosition(0);
    }
}
