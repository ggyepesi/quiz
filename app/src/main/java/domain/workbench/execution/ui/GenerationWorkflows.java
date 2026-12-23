package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.GenerateDomainPipeline;
import domain.build.GenerateDomainProcess;
import domain.build.GenerationExecutionSettings;
import domain.build.GenerationExecutionSettingsPanel;
import domain.build.GenerationOperationProcess;
import domain.build.GenerationRecoveryStore;
import domain.build.GenerationRun;
import domain.build.PipelineRequest;
import domain.build.RemapScope;
import domain.build.RuleEffects;
import domain.build.RunSteps;
import domain.build.WikidataGraphDiscoveryState;
import domain.config.GeneratedClassModel;
import domain.build.PopulationSourceExecution;
import domain.config.MembershipPattern;
import domain.config.EntityBound;
import domain.config.GeneratedProjectModel;
import domain.datasource.graph.GraphDiscoveryState;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.RecordTypes;
import process.Process;
import process.ProcessOutcome;
import process.ProcessStatus;
import process.swing.SwingProcessRunner;
import process.ProcessWorkflowPipeline;
import process.swing.workflow.ProcessWorkflowAction;
import process.swing.workflow.ProcessWorkflowPlan;
import process.swing.workflow.ProcessWorkflowResults;
import wikidata.explore.query.logical.EnrichInstancesQuery;
import wikidata.explore.query.logical.GenerateInstancesQuery;
import wikidata.explore.query.logical.RecoverFinalGraphQuery;
import wikidata.explore.query.logical.RemapInstancesQuery;
import wikidata.ui.WikidataLinks;
import work.Query;

import javax.swing.JComponent;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Plans and presents the actions that produce an accepted generation run. The host
 * supplies the current working configuration and run, settles edits and user choices,
 * and owns installing the result. All four actions use the same Plan → Execute →
 * Results workflow and require an explicit Accept.
 */
public final class GenerationWorkflows {
    public enum RecoveryChoice { RESUME, GENERATE, CANCEL }

    static final String OPERATION = "Domain operation";
    static final String GENERATED_CLASS = "Generated class";
    static final String RULE_EFFECT = "Rule effect";
    static final String RESULT = "Generation result";

    // A runtime record has exactly the fields its producer declares (#363); without
    // these, the plan and result cards show their captions alone.
    static {
        RecordTypes.declare(OPERATION,
                RecordTypes.number("Existing objects"), RecordTypes.number("Classes"),
                RecordTypes.text("Selected class"), RecordTypes.number("Depth"),
                RecordTypes.text("Recovery file"), RecordTypes.text("Self-reference rule"));
        RecordTypes.declare(GENERATED_CLASS,
                RecordTypes.number("Depth"), RecordTypes.number("Fields"),
                RecordTypes.number("Pending QIDs from applied graph results"));
        RecordTypes.declare(RULE_EFFECT,
                RecordTypes.text("Action"), RecordTypes.number("Instances"));
        RecordTypes.declare(RESULT,
                RecordTypes.text("What the rules account for"),
                RecordTypes.text("Self-reference audit"), RecordTypes.text("Owned composition"),
                RecordTypes.text("Kind classification"), RecordTypes.text("Projections"),
                RecordTypes.number("Objects in the pool"));
    }

    private final Consumer<GenerationRun> acceptRun;
    private final Runnable showInstances;

    public GenerationWorkflows(Consumer<GenerationRun> acceptRun, Runnable showInstances) {
        this.acceptRun = acceptRun;
        this.showInstances = showInstances;
    }

    public static String membershipProblem(GeneratedProjectModel projectModel, GeneratedClassModel c) {
        if (c == null) {
            return "No class selected.";
        }
        if (c.isImported()) {
            var input = PopulationSourceExecution.resolve(
                    projectModel, c, null);
            if (input.available()) return null;
            return "Class \"" + c.className() + "\" is imported from model \""
                    + c.importedFrom() + "\" and contributes configuration only. "
                    + "Generate it in that model; Generate domain here materializes "
                    + "only the exact members of a saved population referenced by "
                    + "this project.";
        }
        // A statement class is populated by reification (its subjects come from a
        // source class or are discovered), not by a membership query — so it needs
        // no membership target. GenerateDomainQuery reifies it regardless.
        if (c.reifiesStatements()) {
            return null;
        }
        if (MembershipPattern.of(c, projectModel)
                == MembershipPattern.OWNED_COMPONENT) {
            return "Class \"" + c.className() + "\" is produced through "
                    + MembershipPattern.describe(c, projectModel)
                    + ". Use Generate domain; it has no independent query.";
        }
        EntityBound membership = c.effectiveMembership(projectModel);
        if (!membership.qids().isEmpty() || membership.qualifierCondition() != null
                || !c.seedQids().isEmpty()) {
            return null;
        }
        String rel = membership.relationPid();
        if (MembershipPattern.relational(rel)) {
            return "Class \"" + c.className() + "\" has relation property " + rel
                    + " but no objects. Set the objects the relation points at "
                    + "(e.g. the award), or add Seed QIDs.";
        }
        return "Class \"" + c.className() + "\" has no membership objects and no Seed "
                + "QIDs — nothing to generate. Set the objects its property points at, "
                + "or add Seed QIDs.";
    }

    public static RecoveryChoice chooseRecovery(java.awt.Component owner, File file) {
        Object[] choices = {"Resume materialization", "Run full generation", "Cancel"};
        int choice = javax.swing.JOptionPane.showOptionDialog(owner, process.swing.Dialogs.wrapped(
                "A finalized graph from the interrupted run is saved at:\n"
                        + file.getPath()
                        + "\n\nResume materialization loads that file and maps its "
                        + "objects. It makes no Wikidata or DBpedia requests.\n"
                        + "Run full generation repeats discovery, requests, "
                        + "construction, finalization and materialization."),
                "Resume generation", javax.swing.JOptionPane.DEFAULT_OPTION,
                javax.swing.JOptionPane.QUESTION_MESSAGE, null, choices, choices[0]);
        return switch (choice) {
            case 0 -> RecoveryChoice.RESUME;
            case 1 -> RecoveryChoice.GENERATE;
            default -> RecoveryChoice.CANCEL;
        };
    }

    /** Reopens the durable result account without pretending to execute or apply a run. */
    public static void showReport(java.awt.Component owner, SwingProcessRunner runner,
            String projectName, String reportSubject, GenerationRun report) {
        if (report == null) return;
        process.ProcessOutcome<GenerationRun> outcome = process.ProcessOutcome.succeeded(
                report, report.selfReferenceAudit().description());
        process.swing.workflow.PreparedProcessWorkflowAction<GenerationRun, GenerationRun>
                action = new process.swing.workflow.PreparedProcessWorkflowAction<>() {
            @Override public String id() { return "run-report"; }
            @Override public String subject() { return reportSubject; }
            @Override public process.swing.workflow.ProcessWorkflowPlan plan() {
                return new process.swing.workflow.ProcessWorkflowPlan(
                        "Run report", "Inspect the decisions retained with this run.",
                        java.util.List.of());
            }
            @Override public process.ProcessOutcome<GenerationRun> preparedOutcome() {
                return outcome;
            }
            @Override public boolean applyAllowed(process.ProcessStatus status) {
                return false;
            }
            @Override public process.swing.workflow.ProcessWorkflowResults<GenerationRun>
                    results(process.ProcessOutcome<GenerationRun> ignored) {
                return runResults("Run report", "run-report", projectName,
                        report, outcome, null, false);
            }
            @Override public void apply(java.util.List<GenerationRun> decisions) { }
        };
        process.swing.workflow.SwingProcessWorkflow.start(owner, runner, action);
    }

    /** Generates {@code selected} from a detached copy of {@code model} rooted at that class. */
    public Action generateClass(GeneratedProjectModel model, GeneratedClassModel selected, int depth,
            GenerationRun previous) {
        return generateClass(model, selected, depth, previous, false);
    }

    public Action generateClass(GeneratedProjectModel model, GeneratedClassModel selected, int depth,
            GenerationRun previous, boolean append) {
        if (append && previous == null) throw new IllegalArgumentException("Load instances before adding a class.");
        GeneratedProjectModel rooted = model.copyWithRoot(selected);
        String className = rooted.rootClass().className();
        String phase = append ? "generate-class-to-add" : "generate-class";
        var settings = new GenerationExecutionSettings();
        var compiled = CompiledPipelineRun.compile(
                PipelineRequest.generateClassPreview(rooted, className, depth));
        var pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase(phase, "Generate selected class",
                        append ? "Generate the selected class and prepare it for addition to the loaded instances."
                               : "Discover and materialize the selected class with its configured depth and fields.",
                        List.of(className, "Depth " + depth))));
        return operation((append ? "Generate class to add — " : "Generate class — ") + className,
                append ? "Generate the selected class only. Add to loaded instances keeps the loaded "
                        + "instances, including any with the same type and identity. Nothing is saved."
                       : "Generate the selected class. Accept replaces the loaded instances with this result. "
                        + "Nothing is saved.",
                phase, new GenerateInstancesQuery(compiled, settings, depth,
                        append ? model.copy() : null, append ? previous : null),
                pipeline, rooted, previous, settings, true, false, scope -> {
                    scope.put("Selected class", className);
                    scope.put("Depth", depth);
                }, append ? "Add to loaded instances" : null);
    }

    /** Returns no action when the reader cancels the recovery choice. */
    public Action generateDomain(GeneratedProjectModel model,
            GraphDiscoveryState ledger, Map<String, List<String>> graphAdditions,
            DomainStorage storage, String generationReason, GenerationRun previous,
            Function<File, RecoveryChoice> chooseRecovery) {
        GeneratedProjectModel snapshot = model.copy();
        WikidataGraphDiscoveryState.applyExpansionLedger(snapshot, ledger);
        var compiled = CompiledPipelineRun.compile(
                PipelineRequest.generateDomain(snapshot, graphAdditions));
        var recovery = GenerationRecoveryStore.in(storage, snapshot.name());
        // A recovery graph predates these newly applied population inputs. Resuming
        // would materialize the old graph and silently omit them.
        if (graphAdditions.isEmpty() && recovery.canResume(snapshot)) {
            switch (chooseRecovery.apply(recovery.snapshotFile())) {
                case RESUME -> { return resume(compiled, recovery, snapshot, previous); }
                case CANCEL -> { return null; }
                case GENERATE -> { /* Plan a full generation below. */ }
            }
        }

        var pipeline = GenerateDomainPipeline.configured(compiled);
        var settings = new GenerationExecutionSettings();
        var process = new GenerateDomainProcess(compiled, pipeline, settings, recovery);
        List<Viewable> classCards = snapshot.classes().stream().<Viewable>map(clazz -> {
            var card = new DynamicViewable(clazz.className(), clazz.className());
            card.type(GENERATED_CLASS);
            card.put("Depth", clazz.generationDepth());
            card.put("Fields", clazz.fields().size());
            List<String> pending = graphAdditions.get(clazz.className());
            if (pending != null && !pending.isEmpty()) {
                card.put("Pending QIDs from applied graph results", pending.size());
            }
            return card;
        }).toList();
        String title = generationReason.isBlank()
                ? "Generate domain" : "Generate domain — " + generationReason;
        String description = generationReason.isBlank()
                ? "Generate every configured class into one shared domain snapshot."
                : "Regenerate every configured class after "
                        + generationReason.toLowerCase(Locale.ROOT)
                        + ". The selected frontier nodes are now population seeds.";
        return new Action("generate-domain", "Generate domain", "generation", snapshot.name(),
                pipeline, settings, true, null, process, () -> new ProcessWorkflowPlan(
                        title, description, List.of(new ProcessWorkflowPlan.Tab("Classes", classCards))));
    }

    private Action resume(CompiledPipelineRun compiled, GenerationRecoveryStore recovery,
            GeneratedProjectModel snapshot, GenerationRun previous) {
        String file = recovery.snapshotFile().getPath();
        String phase = GenerateDomainPipeline.MATERIALIZE;
        var pipeline = new ProcessWorkflowPipeline(List.of(new ProcessWorkflowPipeline.Phase(
                phase, "Resume materialization",
                "Load the finalized recovery graph from " + file + " and map it into instances.",
                List.of(file))));
        return operation("Resume materialization",
                "Load " + file + " and materialize its finalized objects without repeating remote generation.",
                phase, new RecoverFinalGraphQuery(compiled, recovery), pipeline, snapshot, previous,
                new GenerationExecutionSettings(), false, false,
                scope -> scope.put("Recovery file", file));
    }

    /** Reuses the last download and re-materializes it with the current model, so
     * canonicalization and display-name edits apply without a re-fetch. */
    public Action remap(GeneratedProjectModel model, GenerationRun previous, GraphDiscoveryState ledger) {
        GeneratedProjectModel snapshot = model.copy();
        var replayable = RemapScope.of(previous);
        var compiled = CompiledPipelineRun.compile(
                PipelineRequest.remap(snapshot, previous.remapCheckpoint(ledger)));
        var pipeline = GenerateDomainPipeline.configuredRemap(compiled,
                List.of(previous.dynamicObjects().size() + " existing objects",
                        snapshot.classes().size() + " configured classes"),
                replayable.retransform());
        // The remap knows what it can replay; it says so rather than leaving the
        // plan to guess from the operation's name.
        return operation("Remap domain", "Preview local model changes without downloading data.",
                "remap", new RemapInstancesQuery(previous, compiled, RunSteps.of(pipeline)),
                pipeline, snapshot, previous, new GenerationExecutionSettings(), false, true,
                scope -> scope.put("Self-reference rule", replayable.retransform()
                        ? "Will run during reification; its keep/drop decisions are shown in the results"
                        : "Will not run — this run has no pre-reification pool to replay from"));
    }

    /** Additive: a field declared since the download needs its property fetched for the
     * entities already here, not a new extraction. */
    public Action enrich(GeneratedProjectModel model, GenerationRun previous, GraphDiscoveryState ledger) {
        return enrich(model, previous, ledger, null);
    }

    public Action enrich(GeneratedProjectModel model, GenerationRun previous, GraphDiscoveryState ledger,
                         DomainStorage storage) {
        GeneratedProjectModel snapshot = model.copy();
        var settings = new GenerationExecutionSettings();
        var compiled = CompiledPipelineRun.compile(
                PipelineRequest.enrich(snapshot, previous.checkpoint(ledger)));
        if (compiled.blocked()) throw new IllegalArgumentException(compiled.explain());
        var pipeline = GenerateDomainPipeline.configuredEnrich(compiled,
                List.of(previous.size() + " existing instances"));
        var scope = new EnrichScopePanel(snapshot, compiled.model(), compiled.domainSources(), storage);
        scope.onChange(() -> {
            pipeline.describePendingPhase(GenerateDomainPipeline.enrichExternalPhase(scope.effectiveSources()));
            pipeline.describePendingPhase(GenerateDomainPipeline.enrichConstructPhase(scope.relationshipPlan()));
        });
        String title = "Enrich domain";
        String description = "Fill configured fields or refresh selected relationships on the loaded instances.";
        var query = new EnrichInstancesQuery(previous, compiled, settings, RunSteps.of(pipeline),
                scope::selection, scope::relationshipFields, storage);
        var process = new GenerationOperationProcess(title, description, "enrich", query, pipeline, settings);
        return new Action("enrich", title, "enrich", snapshot.name(), pipeline, settings, true,
                WikidataLinks.valueLinker(), process, () -> new ProcessWorkflowPlan(title, description,
                        List.of(ProcessWorkflowPlan.Tab.component("Scope", () -> scope, true)),
                        scope.executable(), "Select fields to enrich"), null, scope);
    }

    private Action operation(String title, String description, String phase, Query<GenerationRun> query,
            ProcessWorkflowPipeline pipeline, GeneratedProjectModel snapshot, GenerationRun previous,
            GenerationExecutionSettings settings, boolean networked, boolean showExistingRuleEffects,
            Consumer<DynamicViewable> describeScope) {
        return operation(title, description, phase, query, pipeline, snapshot, previous, settings,
                networked, showExistingRuleEffects, describeScope, null);
    }

    private Action operation(String title, String description, String phase, Query<GenerationRun> query,
            ProcessWorkflowPipeline pipeline, GeneratedProjectModel snapshot, GenerationRun previous,
            GenerationExecutionSettings settings, boolean networked, boolean showExistingRuleEffects,
            Consumer<DynamicViewable> describeScope, String wholeResultVerb) {
        var process = new GenerationOperationProcess(title, description, phase, query, pipeline, settings, networked);
        var summary = new DynamicViewable(title.toLowerCase(Locale.ROOT).replace(' ', '-'), snapshot.name());
        summary.type(OPERATION);
        summary.put("Existing objects", previous == null ? 0 : previous.size());
        summary.put("Classes", snapshot.classes().size());
        // Whether reification runs is a property of the operation, and the caller that
        // builds it knows. Deciding it here from the phase id would infer behaviour from
        // a name, and a rename would silently drop the warning.
        describeScope.accept(summary);

        return new Action(phase, title, phase, snapshot.name(), pipeline, settings, networked,
                WikidataLinks.valueLinker(), process, () -> {
                    List<ProcessWorkflowPlan.Tab> tabs = new ArrayList<>();
                    tabs.add(new ProcessWorkflowPlan.Tab("Scope", List.of(summary)));
                    // A rule that can say WHICH instances it accounts for gets its own tab,
                    // so the plan states what this run is about. Evaluated on the existing
                    // pool, not executed or applied by preview.
                    if (showExistingRuleEffects && previous != null && previous.dynamicObjects() != null) {
                        for (RuleEffects.Effect effect : RuleEffects.of(snapshot, previous.dynamicObjects())) {
                            List<Viewable> contents = new ArrayList<>();
                            contents.add(ruleEffectSummary(effect, phase + "-plan"));
                            contents.addAll(effect.instances());
                            tabs.add(new ProcessWorkflowPlan.Tab(effect.title(), contents));
                        }
                    }
                    return new ProcessWorkflowPlan(title, description, tabs);
                }, wholeResultVerb);
    }

    private static DynamicViewable ruleEffectSummary(RuleEffects.Effect effect, String phase) {
        var summary = new DynamicViewable(
                phase + "-rule-" + Integer.toHexString(effect.rule().hashCode()), effect.rule());
        summary.type(RULE_EFFECT);
        summary.put("Action", effect.detail());
        summary.put("Instances", effect.size());
        return summary;
    }

    /** The common workflow adapter for both query-backed operations and full generation. */
    public final class Action implements ProcessWorkflowAction<GenerationRun, GenerationRun> {
        private final String id;
        private final String title;
        private final String resultPhase;
        private final String projectName;
        private final ProcessWorkflowPipeline pipeline;
        private final GenerationExecutionSettings settings;
        private final boolean networked;
        private final Function<Object, String> valueLinker;
        private final Process<GenerationRun> process;
        private final Supplier<ProcessWorkflowPlan> plan;
        private final String wholeResultVerb;
        private final EnrichScopePanel enrichScope;

        private Action(String id, String title, String resultPhase, String projectName,
                ProcessWorkflowPipeline pipeline, GenerationExecutionSettings settings,
                boolean networked, Function<Object, String> valueLinker,
                Process<GenerationRun> process, Supplier<ProcessWorkflowPlan> plan) {
            this(id, title, resultPhase, projectName, pipeline, settings, networked, valueLinker,
                    process, plan, null);
        }

        private Action(String id, String title, String resultPhase, String projectName,
                ProcessWorkflowPipeline pipeline, GenerationExecutionSettings settings,
                boolean networked, Function<Object, String> valueLinker,
                Process<GenerationRun> process, Supplier<ProcessWorkflowPlan> plan, String wholeResultVerb) {
            this(id, title, resultPhase, projectName, pipeline, settings, networked, valueLinker,
                    process, plan, wholeResultVerb, null);
        }

        private Action(String id, String title, String resultPhase, String projectName,
                ProcessWorkflowPipeline pipeline, GenerationExecutionSettings settings,
                boolean networked, Function<Object, String> valueLinker,
                Process<GenerationRun> process, Supplier<ProcessWorkflowPlan> plan,
                String wholeResultVerb, EnrichScopePanel enrichScope) {
            this.id = id;
            this.title = title;
            this.resultPhase = resultPhase;
            this.projectName = projectName;
            this.pipeline = pipeline;
            this.settings = settings;
            this.networked = networked;
            this.valueLinker = valueLinker;
            this.process = process;
            this.plan = plan;
            this.wholeResultVerb = wholeResultVerb;
            this.enrichScope = enrichScope;
        }

        public String projectName() { return projectName; }
        public String logTitle() { return title + " — " + projectName; }
        @Override public String id() { return id; }
        @Override public ProcessWorkflowPipeline pipeline() { return pipeline; }
        @Override public Function<Object, String> valueLinker() { return valueLinker; }
        @Override public ProcessWorkflowPlan plan() { return plan.get(); }
        @Override public void onPlanChanged(Runnable listener) {
            if (enrichScope != null) enrichScope.onChange(listener);
        }
        @Override public Process<GenerationRun> process() { return process; }
        @Override public JComponent executionSettings() {
            return new GenerationExecutionSettingsPanel(settings, networked);
        }
        @Override public boolean applyAllowed(ProcessStatus status) {
            return status != ProcessStatus.PARTIAL || !settings.requireComplete();
        }
        @Override public ProcessWorkflowResults<GenerationRun> results(ProcessOutcome<GenerationRun> outcome) {
            var run = outcome.result();
            String summary = outcome.summary();
            if (enrichScope != null && applyAllowed(outcome.status())) {
                String save = run.modelSnapshot().isModel() ? "Save model" : "Save domain";
                summary = (summary.isBlank() ? "" : summary + "\n")
                        + "Accept updates the loaded instances. Choose " + save + " to write the snapshot.";
            }
            return runResults(title, resultPhase, projectName, run, summary, pipeline, true,
                    wholeResultVerb);
        }
        @Override public void apply(List<GenerationRun> decisions) {
            if (!decisions.isEmpty()) acceptRun.accept(decisions.getFirst());
        }
        @Override public void afterApply() {
            // Reveal only after the workflow closes, so macOS does not steal focus back.
            showInstances.run();
        }
    }

    /**
     * The same result account for every generation operation and the read-only Run report:
     * a summary, the instances each rule accounts for, then the whole pool as context.
     *
     * <p>Shared because Generate once had its own copy. Two operations presenting their
     * outcome differently is how a reader learns to distrust both; it is how the rule tabs
     * reached Remap while the run that actually drops records, a generation, kept showing
     * 47036 cards and a number.
     */
    public static ProcessWorkflowResults<GenerationRun> runResults(
            String title, String phase, String projectName, GenerationRun run,
            ProcessOutcome<GenerationRun> outcome, ProcessWorkflowPipeline pipeline, boolean acceptRun) {
        return runResults(title, phase, projectName, run, outcome.summary(), pipeline, acceptRun, null);
    }

    private static ProcessWorkflowResults<GenerationRun> runResults(
            String title, String phase, String projectName, GenerationRun run,
            String outcomeSummary, ProcessWorkflowPipeline pipeline, boolean acceptRun,
            String wholeResultVerb) {
        var effects = RuleEffects.inPipelineOrder(RuleEffects.fromRun(
                run.fieldCoverage(), run.selfReferenceAudit(), run.ownedCompositionAudit(),
                run.kindClassificationAudit(), run.projectionAudit()), pipeline);
        var summary = new DynamicViewable(phase + "-summary", projectName);
        summary.type(RESULT);
        // The pool size is context, not a result: for a Remap it barely moves, so leading
        // with it says nothing about what the run did.
        summary.put("What the rules account for", RuleEffects.describe(effects));
        summary.put("Self-reference audit", run.selfReferenceAudit().description());
        summary.put("Owned composition", run.ownedCompositionAudit().description());
        summary.put("Kind classification", run.kindClassificationAudit().description());
        summary.put("Projections", run.projectionAudit().description());
        summary.put("Objects in the pool", run.size());

        List<ProcessWorkflowResults.Tab<GenerationRun>> tabs = new ArrayList<>();
        boolean cardDecides = acceptRun && wholeResultVerb == null;
        tabs.add(new ProcessWorkflowResults.Tab<>("Summary", List.of(
                new ProcessWorkflowResults.Card<>(summary, () -> cardDecides ? run : null, cardDecides))));
        for (RuleEffects.Effect effect : effects) {
            tabs.add(new ProcessWorkflowResults.Tab<>(
                    effect.phase().label() + " · " + effect.title(), instanceCards(effect.instances())));
        }
        tabs.add(new ProcessWorkflowResults.Tab<>("All objects (" + run.size() + ")", instanceCards(run.instances())));
        return wholeResultVerb == null
                ? new ProcessWorkflowResults<>(title + " — results", outcomeSummary, "Accept", tabs)
                : new ProcessWorkflowResults<>(title + " — results", outcomeSummary, wholeResultVerb,
                        tabs, () -> run, "Close without adding");
    }

    static List<ProcessWorkflowResults.Card<GenerationRun>> instanceCards(List<? extends Viewable> instances) {
        return instances.stream().map(instance ->
                new ProcessWorkflowResults.Card<GenerationRun>(instance, () -> null, false, () -> null)).toList();
    }
}
