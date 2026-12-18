package domain.transform.ui;

import domain.DomainModel;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.curation.IdentityLink;
import domain.curation.IdentityLinks;
import domain.curation.IdentitySubjects;
import domain.curation.ManualCuration;
import domain.enrichment.IdentityResolutionPlan;
import domain.enrichment.ResolveIdentitiesDecision.Resolved;
import domain.enrichment.ResolveIdentitiesProcess;
import domain.enrichment.ui.IdentityResultCards;
import domain.provenance.WikidataSource;
import objectview.Viewable;
import process.ProcessOutcome;
import process.swing.Dialogs;
import process.swing.SwingProcessRunner;
import process.swing.workflow.ProcessWorkflowAction;
import process.swing.workflow.ProcessWorkflowPlan;
import process.swing.workflow.ProcessWorkflowResults;
import process.swing.workflow.SwingProcessWorkflow;
import wikidata.ui.IdentityChip;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Search and review Wikidata identities for a scope supplied by either workbench. */
public final class IdentityResolutionWorkflow {
    private IdentityResolutionWorkflow() { }

    public static void open(Component owner, DomainModel domain, List<Viewable> members,
            String type, SwingProcessRunner runner, BooleanSupplier current, Runnable onStaged) {
        var curatable = domain.capability(Curatable.class);
        var curation = curatable == null ? null : curatable.curation();
        if (curation == null || runner.isRunning()) {
            Dialogs.showMessage(owner, curation == null ? "This project has no curation store."
                    : "An identity search is already running.", "Wikidata identities",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        var subjects = IdentitySubjects.of(members, member -> domain.entityIdentity(member.typeName()));
        if (subjects.hasNothingToResolve()) {
            Dialogs.showMessage(owner, subjects.excludedSummary()
                    + " There is no identity to resolve in this scope.", "Nothing to resolve",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        var plan = IdentityResolutionPlan.inspect(type, subjects.resolvable(),
                member -> currentQid(curation, member));
        var search = new ResolveIdentitiesProcess(subjects.resolvable().stream()
                .map(member -> new ResolveIdentitiesProcess.Subject(IdentityLinks.stableType(member),
                        member.getIdentifier(), member.getDisplayName(), currentQid(curation, member)))
                .toList(), 12);
        var action = new ProcessWorkflowAction<ResolveIdentitiesProcess.Result, Resolved>() {
            @Override public String id() { return "resolve-identities"; }
            @Override public String subject() { return plan.scope(); }
            @Override public ProcessWorkflowPlan plan() {
                return new ProcessWorkflowPlan("Wikidata identities — " + plan.scope(),
                        plan.identified().size() + " instance(s) already have a Wikidata identity and will "
                                + "not be searched or changed. " + plan.unresolved().size()
                                + " unresolved instance(s) will be searched, one request each. "
                                + "Accepted identities are kept for Save; nothing is written before it."
                                + (subjects.statements().isEmpty() ? "" : " " + subjects.statements().size()
                                        + " statement(s) are identified by their statement and are not searched.")
                                + (subjects.nonEntities().isEmpty() ? "" : " " + subjects.nonEntities().size()
                                        + " derived or owned instance(s) have no identity of their own.")
                                + (subjects.untyped().isEmpty() ? "" : " " + subjects.untyped().size()
                                        + " untyped instance(s) need a class before they can be searched."),
                        List.of(new ProcessWorkflowPlan.Tab("Already identified", entries(plan.identified()),
                                        member -> IdentityChip.of(currentQid(curation, member))),
                                new ProcessWorkflowPlan.Tab("Will search", entries(plan.unresolved())),
                                new ProcessWorkflowPlan.Tab("Statements (nothing to resolve)", subjects.statements()),
                                new ProcessWorkflowPlan.Tab("Derived/owned (no entity identity)", subjects.nonEntities()),
                                new ProcessWorkflowPlan.Tab("Untyped (needs a kind)", subjects.untyped())),
                        !plan.unresolved().isEmpty(), "All instances are already identified");
            }
            @Override public ResolveIdentitiesProcess process() { return search; }
            @Override public ProcessWorkflowResults<Resolved> results(
                    ProcessOutcome<ResolveIdentitiesProcess.Result> outcome) {
                return IdentityResultCards.of(outcome.result(), outcome.summary());
            }
            @Override public void apply(List<Resolved> decisions) {
                if (!current.getAsBoolean()) {
                    throw new IllegalStateException("The project or its instances changed. Open a new identity search.");
                }
                boolean changed = false;
                for (Resolved decision : decisions) {
                    if (IdentityLinks.alreadyLinked(curation, decision.targetId(), decision.qid())) continue;
                    CurationStaging.forCuration(curation).stage(new IdentityLink(decision.type(),
                            decision.targetId(), IdentityLinks.WIKIDATA, decision.qid(),
                            "https://www.wikidata.org/wiki/" + decision.qid(), decision.label(), "wikidata"));
                    changed = true;
                }
                if (changed) onStaged.run();
            }
        };
        SwingProcessWorkflow.start(owner, runner, action, null, () -> {
            if (current.getAsBoolean()) return true;
            Dialogs.showMessage(owner, "The project or its instances changed. Open a new identity search.",
                    "Identity search", JOptionPane.INFORMATION_MESSAGE);
            return false;
        });
    }

    static String currentQid(ManualCuration curation, Viewable member) {
        String id = member.getIdentifier();
        return WikidataSource.isQid(id) ? id : IdentityLinks.wikidataQid(curation, member);
    }

    private static List<Viewable> entries(List<IdentityResolutionPlan.Entry> entries) {
        return entries.stream().map(IdentityResolutionPlan.Entry::member).toList();
    }
}
