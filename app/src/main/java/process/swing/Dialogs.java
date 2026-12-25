package process.swing;

import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.JTextArea;
import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Dialog helpers so a blocking (modal) dialog reliably appears on TOP of the window the
 * user is looking at, instead of hiding behind it — a modal dialog that blocks input while
 * buried makes the whole app look frozen.
 */
public final class Dialogs {

    private Dialogs() {}

    /** One point-of-action confirmation for every Save/Load workflow. The producer owns
     * the exact description; this shared UI owns the verb, Cancel behavior and owner. */
    public static boolean confirmPersistence(
            Component parent, String verb, String description) {
        String action = verb == null || verb.isBlank() ? "Continue" : verb;
        int answer = JOptionPane.showOptionDialog(owner(parent), wrapped(description), action,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, new Object[]{action, "Cancel"}, "Cancel");
        return answer == 0;
    }

    /** The matching completion for {@link #confirmPersistence}: name the operation and
     * target first, then show the exact report produced by the writer. A list of paths
     * under a "Saved" title was technically a result but did not actually tell the reader
     * whether the write had completed successfully. */
    public static void showPersistenceSuccess(
            Component parent, String verb, String target, String report) {
        String action = verb == null || verb.isBlank() ? "Save" : verb.trim();
        showRaisedMessage(parent,
                wrapped(persistenceSuccessMessage(action, target, report)),
                action + " succeeded", JOptionPane.INFORMATION_MESSAGE);
    }

    /**
     * Show a modal message through the same explicit lifecycle as the larger workbench
     * dialogs. {@link JOptionPane#showMessageDialog} creates and opens its private dialog
     * in one call, so {@link #raiseOnOpen(JDialog)} cannot be attached first; on macOS a
     * second dialog shown immediately after a confirmation can consequently remain
     * behind its owner while blocking that owner.
     */
    public static void showRaisedMessage(
            Component parent, JComponent content, String title, int messageType) {
        JOptionPane pane = new JOptionPane(content, messageType,
                JOptionPane.DEFAULT_OPTION);
        showRaisedPane(parent, title, pane);
    }

    private static void showRaisedPane(Component parent, String title, JOptionPane pane) {
        Window dialogOwner = owner(parent);
        JDialog dialog = pane.createDialog(dialogOwner, title);
        raiseOnOpen(dialog);
        dialog.setLocationRelativeTo(dialogOwner);
        try {
            dialog.setVisible(true);
        } finally {
            dialog.dispose();
        }
    }

    /** Show a selectable message above the currently active dialog belonging to this
     * workbench. Use this from a review callback: a JOptionPane owned by the main frame
     * sits behind the document-modal review and looks like no action happened. */
    public static void showMessage(
            Component parent, String message, String title, int messageType) {
        JComponent body = messageType == JOptionPane.ERROR_MESSAGE
                ? scrollableMessage(message) : wrapped(message);
        showRaisedMessage(parent, body, title, messageType);
    }

    public static boolean offerErrorAction(Component parent, String message, String title, String action) {
        Object[] options = { "Close", action };
        var pane = new JOptionPane(scrollableMessage(message), JOptionPane.ERROR_MESSAGE,
                JOptionPane.DEFAULT_OPTION, null, options, options[0]);
        showRaisedPane(parent, title, pane);
        return action.equals(pane.getValue());
    }

    public static JScrollPane scrollableMessage(String message) {
        JScrollPane body = new JScrollPane(wrapped(message));
        body.setBorder(null);
        body.setOpaque(false);
        body.getViewport().setOpaque(false);
        return body;
    }

    static String persistenceSuccessMessage(
            String verb, String target, String report) {
        String action = verb == null || verb.isBlank() ? "Save" : verb.trim();
        String subject = target == null || target.isBlank()
                ? "" : " \"" + target.trim() + "\"";
        String details = report == null ? "" : report.trim();
        return action + subject + " completed successfully."
                + (details.isBlank() ? "" : "\n\n" + details);
    }

    /**
     * Show a component-rich OK/Cancel prompt whose workspace can be resized.
     *
     * <p>{@link JOptionPane#showConfirmDialog} makes its generated dialog
     * non-resizable. That is suitable for a short question, but not for an ObjectView
     * browser: its search-hit navigator and its results both need vertical space. This
     * keeps JOptionPane's familiar result values while using the same owner/focus rule as
     * the other workbench dialogs.</p>
     */
    public static int confirmResizable(
            Component parent, JComponent content, String title,
            Dimension initialSize, Dimension minimumSize) {
        JOptionPane pane = new JOptionPane(content, JOptionPane.PLAIN_MESSAGE,
                JOptionPane.OK_CANCEL_OPTION);
        Window dialogOwner = owner(parent);
        JDialog dialog = pane.createDialog(dialogOwner, title);
        raiseOnOpen(dialog);
        dialog.setResizable(true);
        if (minimumSize != null) dialog.setMinimumSize(new Dimension(minimumSize));
        if (initialSize != null) dialog.setSize(dialogSize(initialSize, minimumSize));
        dialog.setLocationRelativeTo(dialogOwner);
        dialog.setVisible(true);
        Object value = pane.getValue();
        dialog.dispose();
        return value instanceof Integer answer ? answer : JOptionPane.CLOSED_OPTION;
    }

    static Dimension dialogSize(Dimension requested, Dimension minimum) {
        int width = requested == null ? 0 : requested.width;
        int height = requested == null ? 0 : requested.height;
        if (minimum != null) {
            width = Math.max(width, minimum.width);
            height = Math.max(height, minimum.height);
        }
        return new Dimension(width, height);
    }

    /** The answer to leaving, saving or closing over unapplied edits (#535). */
    public enum UnappliedEdits { APPLY, DISCARD, STAY }

    /**
     * Asks what to do with an editor's unapplied edits before an action that would
     * otherwise drop them. Stay is the default and the answer when the dialog is closed.
     */
    public static UnappliedEdits unappliedEdits(Component parent, String construct,
            String action) {
        int answer = choose(parent, "Unapplied edits",
                construct + " has edits that are not applied.\n\nApply them before "
                        + action + ", discard them, or stay and keep editing?",
                new String[] {"Apply", "Discard", "Stay"}, 2);
        return answer == 0 ? UnappliedEdits.APPLY
                : answer == 1 ? UnappliedEdits.DISCARD : UnappliedEdits.STAY;
    }

    /** One decision among named, complete actions; closing the dialog chooses the default. */
    public static int choose(Component parent, String title, String message,
            String[] options, int defaultOption) {
        return choose(parent, title, scrollableMessage(message), options, defaultOption);
    }

    public static int choose(Component parent, String title, JComponent content,
            String[] options, int defaultOption) {
        JOptionPane pane = new JOptionPane(content, JOptionPane.WARNING_MESSAGE,
                JOptionPane.DEFAULT_OPTION, null, options,
                options[defaultOption]);
        showRaisedPane(parent, title, pane);
        int answer = Arrays.asList(options).indexOf(pane.getValue());
        return answer < 0 ? defaultOption : answer;
    }

    /** Consistent readable body for dialogs containing explanations or exact file paths. */
    public static JComponent wrapped(String text) {
        JTextArea area = new JTextArea(text == null ? "" : text);
        area.setCaretPosition(0);
        area.setEditable(false);
        area.setOpaque(false);
        area.setFocusable(true); // paths remain selectable/copyable
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setColumns(64);
        area.setBorder(null);
        int visualLines = 0;
        for (String line : area.getText().split("\\R", -1)) {
            visualLines += Math.max(1, (line.length() + 63) / 64);
        }
        area.setRows(Math.min(18, Math.max(2, visualLines)));
        return area;
    }

    /** The best owner for a new dialog, including a visible modeless child of the
     * requested window. A modal prompt owned by the main frame while such a child
     * remains above it is an invisible input blocker on macOS. */
    public static Window owner(Component parent) {
        Window requested = parent instanceof Window window ? window
                : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        Window active = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
        return owner(requested, active, Window::isVisible);
    }

    static Window owner(Window requested, Window active, Predicate<Window> visible) {
        return chooseOwner(requested, active, Dialogs::root,
                window -> Arrays.asList(window.getOwnedWindows()), visible);
    }

    static <T> T chooseOwner(T requested, T active,
                             Function<T, T> root,
                             Function<T, List<T>> children,
                             Predicate<T> visible) {
        if (requested == null) return active;
        T starting = active != null && root.apply(active) == root.apply(requested)
                ? active : requested;
        return frontmostVisibleDescendant(starting, children, visible);
    }

    private static <T> T frontmostVisibleDescendant(
            T owner, Function<T, List<T>> children, Predicate<T> visible) {
        List<T> owned = children.apply(owner);
        // Later-created siblings are the best available z-order approximation when
        // clicking the main frame has just replaced the previously active child.
        for (int i = owned.size() - 1; i >= 0; i--) {
            T child = owned.get(i);
            if (visible.test(child)) {
                return frontmostVisibleDescendant(child, children, visible);
            }
        }
        return owner;
    }

    private static Window root(Window window) {
        Window root = window;
        while (root != null && root.getOwner() != null) root = root.getOwner();
        return root;
    }

    /** Raise {@code dialog} to the front and focus it whenever it opens — the fix for a
     *  dialog that would otherwise hide behind another window. Returns the dialog for
     *  chaining, e.g. {@code Dialogs.raiseOnOpen(dialog).setVisible(true)}. */
    public static JDialog raiseOnOpen(JDialog dialog) {
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) {
                dialog.toFront();
                dialog.requestFocus();
            }
        });
        return dialog;
    }

    /**
     * Create a decision/review dialog owned by one workbench. It blocks mutations in
     * that workbench until the reader closes the review, but leaves unrelated
     * applications usable. Inspection-only windows may remain modeless; a review that
     * can stage changes must use this boundary.
     */
    public static JDialog reviewDialog(Component parent, String title) {
        return ownedDialog(owner(parent), title, reviewModality());
    }

    /** A reusable modeless tool belongs to the project window, not whichever of its
     * transient dialogs happens to have focus when the tool first opens. */
    public static JDialog workbenchToolWindow(Window workbench, String title) {
        JDialog dialog = ownedDialog(workbench, title, Dialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(JDialog.HIDE_ON_CLOSE);
        return dialog;
    }

    /** An inspection-only window opened from {@code parent}: modeless, raised when it
     * opens and disposed when closed. It changes nothing, so its workbench stays usable. */
    public static JDialog inspectionWindow(Component parent, String title) {
        Window owner = parent instanceof Window window ? window
                : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = ownedDialog(owner, title, Dialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        return dialog;
    }

    private static JDialog ownedDialog(Window owner, String title, Dialog.ModalityType modality) {
        return raiseOnOpen(new JDialog(owner, title, modality));
    }

    static Dialog.ModalityType reviewModality() {
        return Dialog.ModalityType.DOCUMENT_MODAL;
    }

    /** A dialog result can be submitted by a button or by closing the window, but its
     * consumer must run exactly once. Centralizing that lifecycle keeps all review
     * dialogs consistent. */
    public static <T> Consumer<T> completion(
            JDialog dialog, Consumer<T> onDone) {
        Consumer<T> handler = onDone == null ? ignored -> { } : onDone;
        AtomicBoolean completed = new AtomicBoolean();
        return result -> {
            if (completed.compareAndSet(false, true)) {
                handler.accept(result);
                dialog.dispose();
            }
        };
    }

    /** Complete a result dialog with {@code closedResult} when its window is closed. */
    public static <T> void completeOnClose(
            JDialog dialog, Consumer<T> completion, Supplier<T> closedResult) {
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                completion.accept(closedResult.get());
            }
        });
    }
}
