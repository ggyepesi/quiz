package domain.workbench.ui;

import javax.swing.text.JTextComponent;

/**
 * Declares text that stays read-only even while the editor around it is unlocked, such as a
 * summary beside the control that edits it. The declaration is shared so a shared control can
 * make it without knowing which host locks and unlocks its editors; each host's locking helper
 * honours it.
 */
public final class ReadOnlyText {
    private ReadOnlyText() { }

    private static final String DECLARED = ReadOnlyText.class.getName() + ".alwaysReadOnly";

    public static void keep(JTextComponent text) {
        if (text == null) return;
        text.putClientProperty(DECLARED, Boolean.TRUE);
        text.setEditable(false);
    }

    public static boolean declared(JTextComponent text) {
        return text != null && Boolean.TRUE.equals(text.getClientProperty(DECLARED));
    }
}
