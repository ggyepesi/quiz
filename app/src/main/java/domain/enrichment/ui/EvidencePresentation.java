package domain.enrichment.ui;

import domain.datasource.evidence.EvidenceFragment;
import objectview.field.LinkedTextSequence;

import java.util.ArrayList;
import java.util.List;

/** ObjectView values for retained evidence. */
public final class EvidencePresentation {
    private EvidencePresentation() { }

    /** The supporting text with each authored link made clickable where it occurs. */
    public static Object linkedExcerpt(EvidenceFragment fragment) {
        String text = fragment.excerpt();
        if (fragment.links().isEmpty()) return text;
        List<LinkedTextSequence.Part> parts = new ArrayList<>();
        int at = 0;
        for (EvidenceFragment.Link authored : fragment.links()) {
            int found = text.indexOf(authored.text(), at);
            if (found < 0) continue;
            if (found > at) parts.add(LinkedTextSequence.text(text.substring(at, found)));
            parts.add(LinkedTextSequence.link(authored.text(), authored.url()));
            at = found + authored.text().length();
        }
        if (parts.isEmpty()) return text;
        if (at < text.length()) parts.add(LinkedTextSequence.text(text.substring(at)));
        return LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
    }
}
