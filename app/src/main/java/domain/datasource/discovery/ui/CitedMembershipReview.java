package domain.datasource.discovery.ui;

import domain.DomainModel;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.enrichment.EnrichmentProposal;
import domain.enrichment.ui.FindDataBatchReviewPanel;
import process.swing.Dialogs;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.util.List;
import java.util.function.BooleanSupplier;

/** The shared after-Build confirmation for cited links to an existing group. */
final class CitedMembershipReview {
    private CitedMembershipReview() { }

    static void open(Component owner, DomainModel domain, String groupName, List<EnrichmentProposal> proposals,
                     BooleanSupplier maySave, Runnable saved) {
        var curated = domain.capability(Curatable.class);
        if (curated == null || curated.curation() == null || proposals.isEmpty()) return;
        FindDataBatchReviewPanel.showExplicitReview(owner, "Review cited membership — " + groupName,
                "Select the cards the passage supports as members of “" + groupName + "”. "
                        + "An existing member gains the citation.", proposals, decision -> {
                    if (!maySave.getAsBoolean()) return false;
                    try {
                        EnrichmentDecisionApplier.acceptAndSave(domain, CurationStaging.forCuration(curated.curation()),
                                decision.accepted());
                        saved.run();
                        return true;
                    } catch (Exception failure) {
                        Dialogs.showMessage(owner, failure.getMessage(), "Could not save membership", JOptionPane.ERROR_MESSAGE);
                        return false;
                    }
                });
    }
}
