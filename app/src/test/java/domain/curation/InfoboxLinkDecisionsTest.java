package domain.curation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Build saves its rendered-infobox review choices in the curation sidecar (#587). An editor
 * may have that sidecar open from before the Build, and its later save rewrites the file from
 * its working copy; without carrying the decisions forward it would erase every choice the
 * Build just saved. Forgetting one is the explicit way to have the next Build ask again.
 */
class InfoboxLinkDecisionsTest {
    @TempDir File directory;

    @Test void anEditorOpenedBeforeBuildKeepsTheDecisionsBuildSavedWhenItSaves() throws Exception {
        File snapshot = new File(directory, "groups.snapshot.json");
        var editor = ManualCuration.forSnapshot(snapshot);
        editor.save();

        var decision = decision("Q29409");
        ManualCuration.forSnapshot(snapshot).saveInfoboxLinkDecision(decision);

        editor.put("Q233458", "description", "the nine gods");
        editor.save();

        var reopened = ManualCuration.forSnapshot(snapshot);
        assertEquals(List.of(decision), reopened.infoboxLinkDecisions());
        assertEquals(1, reopened.corrections().size(), "the editor's own edit is saved too");
    }

    @Test void forgettingADecisionRemovesOnlyThatLink() throws Exception {
        File snapshot = new File(directory, "groups.snapshot.json");
        var curation = ManualCuration.forSnapshot(snapshot);
        var kept = decision("Q29409");
        var forgotten = decision("Q170569");
        curation.saveInfoboxLinkDecision(kept);
        curation.saveInfoboxLinkDecision(forgotten);

        assertTrue(curation.forgetInfoboxLinkDecision(forgotten.site()));
        assertEquals(List.of(kept), curation.infoboxLinkDecisions());
        assertFalse(curation.forgetInfoboxLinkDecision(forgotten.site()), "already gone");
    }

    private static InfoboxLinkDecision decision(String target) {
        var owner = new InfoboxLinkDecision.Instance("group-class", "Q233458");
        var member = new InfoboxLinkDecision.Instance("deity-class", target);
        return new InfoboxLinkDecision(
                new InfoboxLinkDecision.Site(owner, "members", "Rendered.Members", "Link " + target),
                new InfoboxLinkDecision.Evidence("wikipedia:enwiki:Ennead", "digest",
                        List.of(member), List.of(member)),
                "https://en.wikipedia.org/wiki/Ennead", InfoboxLinkDecision.Action.USE_TARGET, member);
    }
}
