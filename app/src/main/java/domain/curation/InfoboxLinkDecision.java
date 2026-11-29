package domain.curation;

import java.util.List;
import java.util.Objects;

/** An explicit Build review choice. It is not a correction to the owner field. */
public record InfoboxLinkDecision(Site site, Evidence evidence, String sourceUrl,
                                  Action action, Instance target) {
    public enum Action { USE_TARGET, SKIP_LINK }

    public InfoboxLinkDecision {
        Objects.requireNonNull(site);
        Objects.requireNonNull(evidence);
        Objects.requireNonNull(action);
        if ((action == Action.USE_TARGET) != (target != null)
                || target != null && !evidence.eligible().contains(target)) {
            throw new IllegalArgumentException("Infobox decision must choose an eligible target or skip");
        }
    }

    /** Type is the configured class declaration identity, not a display name. */
    public record Instance(String type, String id) { }

    public record Site(Instance owner, String field, String row, String link) { }

    /** Matches by row content and typed targets, independently of review/display order. */
    public record Evidence(String document, String rowDigest, List<Instance> candidates,
                           List<Instance> eligible) {
        public Evidence {
            candidates = List.copyOf(candidates);
            eligible = List.copyOf(eligible);
        }
    }
}
