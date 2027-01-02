package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.GenerateDomainPipeline;
import domain.build.GenerateDomainProcess;
import domain.build.GenerationChanges;
import domain.build.GenerationExecutionSettings;
import domain.build.GenerationExecutionSettingsPanel;
import domain.build.GenerationOperationProcess;
import domain.build.GenerationPipeline;
import domain.build.GenerationRecoveryStore;
import domain.build.GenerationRun;
import domain.build.GenerationRuns;
import domain.build.GraphDiscoveryResultStore;
import domain.build.PipelineRequest;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.build.RemapScope;
import domain.build.RuleEffects;
import domain.build.RunSteps;
import domain.build.WikidataGraphDiscoveryState;
import domain.config.ClassSourceBindings;
import domain.config.ConstructInventory;
import domain.config.GeneratedClassModel;
import domain.build.PopulationSourceExecution;
import domain.config.MembershipPattern;
import domain.config.EntityBound;
import domain.config.GeneratedProjectModel;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.api.acquisition.PopulationSource;
import domain.curation.ReviewedAdmission;
import domain.compile.transform.PoolCopy;
import domain.persistence.ProjectSaveGuard;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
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
import wikidata.explore.query.logical.GenerateDomainQuery;
import wikidata.explore.query.logical.GenerateInstancesQuery;
import wikidata.explore.query.logical.RecoverFinalGraphQuery;
import wikidata.explore.query.logical.RemapInstancesQuery;
import wikidata.ui.WikidataLinks;
import work.Query;
import work.QueryContext;

import javax.swing.JComponent;
import javax.swing.SwingWorker;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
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

    /** The owning project's save inputs and its continuation after a successful write. */
    public record ResultSave(ProjectSaveGuard guard, GraphDiscoveryState ledger,
                            List<GraphDiscoveryResultStore.Artifact> annotations,
                            List<LoadedGroupRoot> groups, Runnable validate,
                            BiConsumer<GenerationRun, ProjectSave.Result> installed) { }

    static final String OPERATION = "Domain operation";
    static final String GENERATED_CLASS = "Generated class";
    static final String RULE_EFFECT = "Rule effect";
    static final String RESULT = "Generation result";
    private static final String VALUE_CHANGE = "Field change";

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
        RecordTypes.declare(VALUE_CHANGE, RecordTypes.text("Class"), RecordTypes.text("Instance ID"),
                RecordTypes.text("Field"), RecordTypes.text("Before"), RecordTypes.text("After"));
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
        if (ClassSourceBindings.alternativePopulationSource(c) != null
                || !ClassSourceBindings.additionalPopulationSources(c).isEmpty()) return null;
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
            GenerationRun previous, boolean append, ResultSave save) {
        GeneratedProjectModel rooted = model.copyWithRoot(selected);
        String className = rooted.rootClass().className();
        String phase = append ? "generate-class-to-add" : "generate-class";
        var settings = new GenerationExecutionSettings();
        var compiled = CompiledPipelineRun.compile(
                PipelineRequest.generateClassPreview(rooted, className, depth));
        var pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase(phase, "Generate " + className,
                        append ? "Generate the selected class and prepare it for addition to the loaded instances."
                               : "Discover and materialize the selected class with its configured depth and fields.",
                        List.of(className, "Depth " + depth))));
        var generate = new GenerateInstancesQuery(compiled, settings, depth);
        var classUpdate = new ClassUpdateQuery(generate, model.copy(), className, previous, append, save);
        var action = operation((append ? "Generate class to add — " : "Generate class — ") + className,
                (append ? "Add new instances and keep existing instances."
                        : "Replace the selected class's instances and preserve the other classes.")
                        + " Review the changes before Accept and save.",
                phase, classUpdate,
                pipeline, rooted, previous, settings, true, false, scope -> {
                    scope.put("Selected class", className);
                    scope.put("Depth", depth);
                });
        action.classUpdate = classUpdate;
        action.resultSave = classUpdate.resultSave;
        return action;
    }

    /**
     * Acquires the reviewed identities for review. Accept and save writes the new cards and
     * the reviewed admissions together, so every later Build acquires the same members.
     */
    public Action generateReviewedMembers(GeneratedProjectModel model, GeneratedClassModel selected,
            List<ReviewedAdmission> admissions, GenerationRun previous, ResultSave save) {
        String type = selected.className();
        var citations = new java.util.LinkedHashMap<String, List<PopulationSource>>();
        for (var admission : admissions) {
            citations.computeIfAbsent(admission.member().id(), ignored -> new java.util.ArrayList<>())
                    .add(admission.citation());
        }
        var ids = List.copyOf(citations.keySet());
        if (ids.isEmpty()) throw new IllegalArgumentException("Select at least one missing " + type + " card.");
        var settings = new GenerationExecutionSettings();
        var compiled = CompiledPipelineRun.compile(
                PipelineRequest.loadIdentities(model.copy(), Map.of(type, ids)));
        String phase = "generate-reviewed-members";
        String title = "Generate " + ids.size() + " reviewed " + type + " cards";
        String description = "Acquire these reviewed identities and keep their citations: " + String.join(", ", ids)
                + ". Accept and save adds the new cards to the saved domain.";
        var pipeline = new ProcessWorkflowPipeline(List.of(
                new ProcessWorkflowPipeline.Phase(phase, title, description, ids)));
        var query = new GenerateDomainQuery(compiled, null, settings, null, save.guard().storage());
        var classUpdate = new ClassUpdateQuery(query, model.copy(), type, previous, true, save, citations, admissions);
        var action = operation(title, description, phase, classUpdate, pipeline, model, previous, settings,
                true, false, scope -> scope.put("Selected class", type));
        action.classUpdate = classUpdate;
        action.resultSave = classUpdate.resultSave;
        return action;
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
        var process = new GenerateDomainProcess(compiled, pipeline, settings, recovery, storage);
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
        return operation("Remap domain", "Recompute derived values using loaded data. Review the instance changes before accepting.",
                "remap", new RemapInstancesQuery(previous, compiled, RunSteps.of(pipeline)),
                pipeline, snapshot, previous, new GenerationExecutionSettings(), false, true,
                scope -> scope.put("Self-reference rule", replayable.retransform()
                        ? "Will run during reification; its keep/drop decisions are shown in the results"
                        : "Will not run — this run has no pre-reification pool to replay from"), previous);
    }

    /** Additive: a field declared since the download needs its property fetched for the
     * entities already here, not a new extraction. */
    public Action enrich(GeneratedProjectModel model, GenerationRun previous, ResultSave save) {
        var ledger = save.ledger();
        var storage = save.guard().storage();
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
            pipeline.describePendingPhase(GenerateDomainPipeline.enrichConstructPhase(scope.relationshipPlan(), compiled.model()));
        });
        String title = "Enrich domain";
        String description = "Whole domain fills configured fields on the loaded instances. "
                + "Use Selected fields to narrow the reads or refresh relationship maps and their backlinks. "
                + "Review the instance changes before accepting and saving.";
        var resultSave = new PreparedSave(snapshot, save);
        var query = new EnrichInstancesQuery(previous, compiled, settings, RunSteps.of(pipeline),
                scope::selection, scope::relationshipFields, storage) {
            @Override public GenerationRun execute(QueryContext context) throws Exception {
                var run = super.execute(context);
                resultSave.prepare(run, ledger);
                return run;
            }
        };
        var process = new GenerationOperationProcess(title, description, "enrich", query, pipeline,
                settings, true, previous);
        var action = new Action("enrich", title, "enrich", snapshot.name(), pipeline, settings, true,
                WikidataLinks.valueLinker(), process, () -> new ProcessWorkflowPlan(title, description,
                        List.of(ProcessWorkflowPlan.Tab.component("Scope", () -> scope, true)),
                        scope.executable(), "Select fields to enrich"), scope);
        action.resultSave = resultSave;
        return action;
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
            Consumer<DynamicViewable> describeScope, GenerationRun comparedWith) {
        var process = new GenerationOperationProcess(title, description, phase, query, pipeline, settings,
                networked, comparedWith);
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
                });
    }

    private static DynamicViewable ruleEffectSummary(RuleEffects.Effect effect, String phase) {
        var summary = new DynamicViewable(
                phase + "-rule-" + Integer.toHexString(effect.rule().hashCode()), effect.rule());
        summary.type(RULE_EFFECT);
        summary.put("Action", effect.detail());
        summary.put("Instances", effect.size());
        return summary;
    }

    static final class ClassUpdateQuery implements Query<GenerationRun> {
        private final Query<GenerationRun> generation;
        private final GeneratedProjectModel model;
        private final String selected;
        private final GenerationRun previous;
        private final boolean append;
        private final Map<String, List<PopulationSource>> citations;
        final PreparedSave resultSave;
        private GenerationChanges changes;
        private boolean complete;

        ClassUpdateQuery(Query<GenerationRun> generation, GeneratedProjectModel model, String selected,
                GenerationRun previous, boolean append, ResultSave save) {
            this(generation, model, selected, previous, append, save, Map.of(), List.of());
        }

        ClassUpdateQuery(Query<GenerationRun> generation, GeneratedProjectModel model, String selected,
                GenerationRun previous, boolean append, ResultSave save, Map<String, List<PopulationSource>> citations,
                List<ReviewedAdmission> admissions) {
            this.generation = generation;
            this.model = model;
            this.selected = selected;
            this.previous = previous;
            this.append = append;
            this.citations = Map.copyOf(citations);
            resultSave = new PreparedSave(model, save, admissions);
        }

        @Override public String purpose() { return generation.purpose(); }
        @Override public String skeleton() { return generation.skeleton(); }
        @Override public Map<String, String> parameters() { return generation.parameters(); }

        @Override public GenerationRun execute(QueryContext context) throws Exception {
            var guard = resultSave.guard;
            guard.check();
            var storage = guard.storage();
            var snapshot = storage.snapshotFile(model.name());
            var loaded = snapshot.isFile() ? ProjectLoad.load(model, storage, snapshot, context::message) : null;
            GenerationRun saved = loaded == null
                    ? new GenerationRun(model, 1, null, List.of(), null, List.of()) : loaded.run();
            var ledger = loaded != null && previous == null
                    ? loaded.projection().graphDiscovery() : resultSave.save.ledger();
            try {
                var otherMembers = saved.dynamicObjects().stream()
                        .filter(object -> object.directClassNames().stream().anyMatch(type -> !type.equals(selected)))
                        .map(WikidataDynamicObject::copyWithoutFields)
                        .toList();
                var generated = generation.execute(context.with(DomainStorage.class, storage)
                        .with(GenerationPipeline.SavedClassMembers.class,
                                new GenerationPipeline.SavedClassMembers(otherMembers)));
                try {
                    var combined = !citations.isEmpty()
                            ? GenerationRuns.appendReviewedMembers(model, selected, saved, generated, citations)
                            : append ? GenerationRuns.appendClass(model, saved, generated)
                            : GenerationRuns.replaceClass(model, selected, saved, generated);
                    var inventory = ConstructInventory.of(model);
                    changes = GenerationChanges.between(inventory.visibleInstances(saved.instances()),
                            inventory.visibleInstances(combined.instances()));
                    complete = combined.quality().complete();
                    resultSave.prepare(combined, ledger);
                    return combined;
                } finally {
                    GenerationRuns.handOver(generated, null);
                }
            } finally {
                GenerationRuns.handOver(saved, null);
            }
        }

        @Override public int rowCount(GenerationRun run) { return run.size(); }
        @Override public String summary(GenerationRun run) { return changes.summary(); }
    }

    /** Plans a guarded write on the worker, then retains the reviewed result for a retry. */
    static final class PreparedSave {
        private final GeneratedProjectModel model;
        private final ResultSave save;
        private final ProjectSaveGuard guard;
        private GenerationRun staged;
        private GraphDiscoveryState ledger;
        private ProjectSave plan;
        private String problem = "";
        private final List<ReviewedAdmission> admissions;

        PreparedSave(GeneratedProjectModel model, ResultSave save) {
            this(model, save, List.of());
        }

        PreparedSave(GeneratedProjectModel model, ResultSave save, List<ReviewedAdmission> admissions) {
            this.model = model;
            this.save = save;
            this.admissions = List.copyOf(admissions);
            guard = save.guard().copy();
        }

        void prepare(GenerationRun run, GraphDiscoveryState ledger) {
            if (!run.quality().complete()) return;
            staged = run;
            this.ledger = ledger;
            try {
                plan = plan(run);
            } catch (Exception failure) {
                problem = Objects.toString(failure.getMessage(), failure.getClass().getSimpleName());
            }
        }

        private ProjectSave plan(GenerationRun run) throws Exception {
            var raw = new ProjectSave.Run(PoolCopy.deepCopy(run.dynamicObjects()),
                    run.loadedDeclarations(), run.selfReferenceAudit().ledger(), run.modelSnapshot(),
                    run.generatedFromSignature(), run.templateGroups());
            var input = new ProjectSave.Input(model.copy(), raw, ledger, save.annotations(), List.of(), save.groups());
            return ProjectSave.planReviewedRun(input, guard.storage(), guard).admitting(admissions);
        }

        ProjectSave.Result write(GenerationRun run) throws Exception {
            if (run != staged) throw new IllegalStateException("Review a complete result before saving.");
            if (plan == null) plan = plan(run);
            var result = plan.write();
            save.guard().acceptWritesFrom(guard);
            return result;
        }

        String confirmation(String projectName) {
            return plan == null ? "Save the accepted instances to " + guard.storage().snapshotFile(projectName)
                    : String.join("\n", plan.planLines()) + plan.warnings().stream()
                            .map(warning -> "\n\n" + warning.message())
                            .collect(java.util.stream.Collectors.joining());
        }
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
        private final EnrichScopePanel enrichScope;
        private ClassUpdateQuery classUpdate;
        PreparedSave resultSave;
        private boolean saveOnApply;
        private GenerationRun savedRun;
        private ProjectSave.Result saveResult;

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
                Process<GenerationRun> process, Supplier<ProcessWorkflowPlan> plan,
                EnrichScopePanel enrichScope) {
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
            this.enrichScope = enrichScope;
        }

        public String projectName() { return projectName; }
        public String logTitle() { return title + " — " + projectName; }
        @Override public String id() { return id; }
        @Override public String subject() {
            return classUpdate == null ? "" : classUpdate.model.findClass(classUpdate.selected).declarationId();
        }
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
            if (classUpdate != null) return status == ProcessStatus.SUCCEEDED && classUpdate.complete;
            return status != ProcessStatus.PARTIAL || !settings.requireComplete();
        }
        @Override public ProcessWorkflowResults<GenerationRun> results(ProcessOutcome<GenerationRun> outcome) {
            var run = outcome.result();
            String summary = outcome.summary();
            if (classUpdate != null) return comparisonResults(outcome, classUpdate.changes);
            if (process instanceof GenerationOperationProcess operation) {
                var changes = operation.changesTo(run);
                if (changes != null) return comparisonResults(outcome, changes);
            }
            return runResults(title, resultPhase, projectName, run, summary, pipeline, true);
        }

        private ProcessWorkflowResults<GenerationRun> comparisonResults(
                ProcessOutcome<GenerationRun> outcome, GenerationChanges changes) {
            var run = outcome.result();
            var summary = new StringBuilder(changes.summary());
            if (!outcome.summary().isBlank() && !outcome.summary().equals(changes.summary())) {
                String detail = outcome.summary().startsWith(changes.summary())
                        ? outcome.summary().substring(changes.summary().length()) : "\n" + outcome.summary();
                summary.append(detail);
            }
            if (enrichScope != null) {
                summary.append("\nScope: ").append(process.plan().parameters().get("Scope"));
            }
            boolean completeSave = resultSave != null && outcome.status() == ProcessStatus.SUCCEEDED
                    && run.quality().complete();
            saveOnApply = completeSave;
            if (completeSave && !resultSave.problem.isEmpty()) {
                summary.append("\nCould not prepare the save. ").append(resultSave.problem);
            }
            if (classUpdate != null && !classUpdate.complete) {
                summary.append("\nAccept and save requires a complete class result.");
            }
            if (classUpdate != null) changes.byClass().forEach(line -> summary.append('\n').append(line));
            if (classUpdate == null && completeSave) {
                summary.append("\nAccept and save writes the result after you confirm the file changes.");
            } else if (classUpdate == null && applyAllowed(outcome.status())) {
                String save = run.modelSnapshot().isModel() ? "Save model" : "Save domain";
                summary.append("\nAccept applies the entire result to the loaded instances. Choose ")
                        .append(save).append(" to write the snapshot.");
            }
            var tabs = new ArrayList<ProcessWorkflowResults.Tab<GenerationRun>>();
            if (!changes.changed().isEmpty()) {
                var cards = changes.changed().stream().map(GenerationWorkflows::changeCard).toList();
                tabs.add(new ProcessWorkflowResults.Tab<>("Field changes", instanceCards(cards)));
            }
            if (!changes.added().isEmpty()) {
                tabs.add(new ProcessWorkflowResults.Tab<>("Added instances", instanceCards(changes.added())));
            }
            if (!changes.removed().isEmpty()) {
                tabs.add(new ProcessWorkflowResults.Tab<>("Removed instances", instanceCards(changes.removed())));
            }
            if (classUpdate == null) {
                tabs.addAll(effectTabs(run, pipeline));
                tabs.add(new ProcessWorkflowResults.Tab<>("All objects", instanceCards(run.instances())));
            } else if (tabs.isEmpty()) {
                var selectedCards = run.instances().stream()
                        .filter(card -> card.directClassNames().contains(classUpdate.selected)).toList();
                tabs.add(new ProcessWorkflowResults.Tab<>(classUpdate.selected, instanceCards(selectedCards)));
            }
            if (classUpdate == null && !completeSave) {
                return new ProcessWorkflowResults<>(title + " — results", summary.toString(), "Accept", tabs,
                        () -> run, "Close without applying");
            }
            String confirmation = changes.summary() + "\n" + String.join("\n", changes.byClass())
                    + "\n\n" + resultSave.confirmation(projectName);
            return new ProcessWorkflowResults<>(title + " — results", summary.toString(), "Accept and save", tabs,
                    () -> completeSave ? run : null, "Close without saving", confirmation);
        }

        @Override public boolean appliesInBackground() { return saveOnApply; }
        @Override public void apply(List<GenerationRun> decisions) {
            if (decisions.isEmpty()) return;
            if (saveOnApply || classUpdate != null) {
                throw new IllegalStateException("Use Accept and save for a complete result.");
            }
            acceptRun.accept(decisions.getFirst());
        }

        @Override public void apply(List<GenerationRun> decisions, Consumer<Exception> complete) {
            if (!saveOnApply) {
                ProcessWorkflowAction.super.apply(decisions, complete);
                return;
            }
            try {
                resultSave.save.validate().run();
            } catch (RuntimeException failure) {
                complete.accept(failure);
                return;
            }
            new SwingWorker<Void, Void>() {
                @Override protected Void doInBackground() throws Exception {
                    var run = decisions.getFirst();
                    saveResult = resultSave.write(run);
                    savedRun = run;
                    return null;
                }
                @Override protected void done() {
                    try {
                        get();
                    } catch (ExecutionException failure) {
                        complete.accept(failure.getCause() instanceof Exception cause ? cause : failure);
                        return;
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        complete.accept(stopped);
                        return;
                    }
                    complete.accept(null);
                }
            }.execute();
        }
        @Override public void afterApply() {
            if (saveOnApply && savedRun != null) {
                resultSave.save.installed().accept(savedRun, saveResult);
                return;
            }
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
        return runResults(title, phase, projectName, run, outcome.summary(), pipeline, acceptRun);
    }

    private static ProcessWorkflowResults<GenerationRun> runResults(
            String title, String phase, String projectName, GenerationRun run,
            String outcomeSummary, ProcessWorkflowPipeline pipeline, boolean acceptRun) {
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
        tabs.add(new ProcessWorkflowResults.Tab<>("Summary", List.of(
                new ProcessWorkflowResults.Card<>(summary, () -> acceptRun ? run : null, acceptRun))));
        tabs.addAll(effectTabs(effects));
        tabs.add(new ProcessWorkflowResults.Tab<>("All objects", instanceCards(run.instances())));
        return new ProcessWorkflowResults<>(title + " — results", outcomeSummary, "Accept", tabs);
    }

    private static List<ProcessWorkflowResults.Tab<GenerationRun>> effectTabs(
            GenerationRun run, ProcessWorkflowPipeline pipeline) {
        return effectTabs(RuleEffects.inPipelineOrder(RuleEffects.fromRun(
                run.fieldCoverage(), run.selfReferenceAudit(), run.ownedCompositionAudit(),
                run.kindClassificationAudit(), run.projectionAudit()), pipeline));
    }

    private static List<ProcessWorkflowResults.Tab<GenerationRun>> effectTabs(List<RuleEffects.Effect> effects) {
        return effects.stream().map(effect -> new ProcessWorkflowResults.Tab<>(
                effect.phase().label() + " · " + effect.rule(), instanceCards(effect.instances()))).toList();
    }

    private static Viewable changeCard(GenerationChanges.Values change) {
        var instance = change.instance();
        var card = new DynamicViewable(instance.identityTypeName() + "/" + instance.getIdentifier() + "/" + change.field(),
                instance.getDisplayName() + " · " + change.field());
        card.type(VALUE_CHANGE);
        card.put("Class", instance.typeName());
        card.put("Instance ID", instance.getIdentifier());
        card.put("Field", change.field());
        card.put("Before", change.before());
        card.put("After", change.after());
        return card;
    }

    static List<ProcessWorkflowResults.Card<GenerationRun>> instanceCards(List<? extends Viewable> instances) {
        return instances.stream().map(instance ->
                new ProcessWorkflowResults.Card<GenerationRun>(instance, () -> null, false, () -> null)).toList();
    }
}
