package domain.build;

import domain.persistence.ProjectSaveGuard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import dataset.DomainStorage;
import domain.datasource.graph.GraphDiscoveryState;
import process.ProcessContext;
import process.ProcessOutcome;
import process.ProcessStatus;
import domain.build.CompiledPipelineRun;
import domain.build.DomainSave;
import domain.build.GenerateDomainProcess;
import domain.build.GenerationExecutionSettings;
import domain.build.GenerationRun;
import domain.build.GenerationStepOutputStore;
import domain.build.GenerationRuns;
import domain.build.GraphApplication;
import domain.build.GraphDiscoveryResultStore;
import domain.build.GraphResults;
import domain.build.PipelineRequest;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.config.BuildOperation;
import domain.config.ClassKind;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.PopulationSelection;
import domain.compile.transform.MaterializedPopulationStore;
import domain.compile.transform.TransformationExecution;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import work.CancellationToken;
import work.QueryContext;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs a project's saved build without a window (directive 23): the thin coordinator over
 * the elementary operations. It holds no generation, graph or persistence semantics of its
 * own; each step is the same operation the desktop runs.
 *
 * <p>{@link #plan} says, before anything runs, what each step will do and why — a step is
 * reused when its saved output is current, and otherwise runs, and the build's steps are an
 * ordered list, so every step after one that runs runs too, because its input changed.
 * {@link #run} carries the plan out. It stops without saving at a graph result awaiting a
 * decision, at an incomplete or failed generation, and at any warning a save raises: an
 * unattended build never replaces the last complete output on doubt. A graph run's
 * annotations are saved as soon as they exist, beside the snapshot, so a stop leaves them
 * to be decided. Every build writes a manifest naming each step's state, what was done,
 * and every file written.
 */
public final class ProjectBuild {

    private ProjectBuild() { }

    /** One output's state, as the design names them. RUNNING is never stored. */
    public enum State { MISSING, CURRENT, STALE, AWAITING_DECISION, FAILED, INCOMPLETE }

    /** What became of a step in a run. */
    public enum Action { RAN, REUSED, STOPPED, NOT_REACHED }

    /** A saved admission resolved against the class it will populate in this Build. */
    public record ReviewedInput(String className, String memberName, String ownerName, ReviewedAdmission admission) { }

    /** A step of the plan: the operation, its state, and the reasons, outermost first. */
    public record Step(BuildOperation operation, String description, State state,
                       List<String> because, List<ReviewedInput> reviewedInputs) {
        public Step(BuildOperation operation, String description, State state, List<String> because) {
            this(operation, description, state, because, List.of());
        }

        public Step {
            because = List.copyOf(because);
            reviewedInputs = List.copyOf(reviewedInputs);
        }

        public Map<String, List<String>> reviewedAdmissions() {
            return acquisitionIdentities(reviewedInputs);
        }

        public boolean runs() { return state == State.MISSING || state == State.STALE; }

        public String explain() {
            var reviewedAdmissions = reviewedAdmissions();
            return description + ": " + state + (because.isEmpty()
                    ? "" : " — because " + String.join(", because ", because))
                    + (reviewedAdmissions.isEmpty() ? "" : "; Reviewed admissions: "
                            + reviewedAdmissions.entrySet().stream().sorted(Map.Entry.comparingByKey())
                                    .map(entry -> entry.getValue().size() + " " + entry.getKey())
                                    .collect(Collectors.joining(", ")));
        }
    }

    /** A step as a run left it. */
    public record Done(Step planned, Action action, String detail) { }

    /** What a build did: each step, the build's outcome, the files written, and where its
     *  manifest is. */
    public record Report(List<Done> steps, State outcome, List<String> files, File manifest) { }

    /** Structured build progress shared by the desktop pipeline and any later headless
     * observer. The coordinator emits these events from the same steps it records in the
     * manifest; observers never reconstruct build state from log text. */
    public interface Observer {
        Observer NONE = new Observer() { };

        default void planned(String projectName, List<Step> steps) { }
        default void started(String projectName, Step step) { }
        default void finished(String projectName, Done step, State projectState) { }
    }

    /**
     * What a build of {@code model} would do now. Reads the saved snapshot's record, the
     * saved graph results and the model; reaches no network and writes nothing.
     */
    public static List<Step> plan(GeneratedProjectModel model, DomainStorage storage)
            throws Exception {
        Saved saved = Saved.read(model, storage, ignored -> { });
        return plan(model, storage, saved);
    }

    /** Inspect precisely the retained input a pending membership step can reuse. */
    public static List<MembershipBuild.Inspection> inspectMembership(GeneratedProjectModel model,
            DomainStorage storage, domain.curation.ManualCuration curation, QueryContext context)
            throws Exception {
        Saved saved = Saved.read(model, storage, ignored -> { });
        var planned = plan(model, storage, saved);
        var placements = wikipediaLinkSteps(model, planned);
        var objects = saved.objects();
        if (!placements.isEmpty()) {
            Step checkpoint = null;
            boolean needsWork = false;
            for (Step step : planned) {
                if (step.equals(placements.getFirst())) break;
                var op = step.operation();
                if (op.kind() == BuildOperation.Kind.GENERATE_PROJECT) {
                    checkpoint = step;
                    needsWork = step.runs();
                } else if (step.runs() && mutatesRun(op)) {
                    needsWork = true;
                }
            }
            if (needsWork) throw new java.io.IOException(
                    "Build must prepare the input first. It will stop for review if the new evidence conflicts.");
            if (checkpoint != null) {
                var artifact = GenerationStepOutputStore.of(storage, model.name(),
                        checkpoint.operation().declarationId());
                objects = ProjectLoad.project(model, storage, artifact.snapshotFile()).objects();
            }
        }
        curation.projectClasses(domain.config.ConstructInventory.of(model), storage.savedInventory(model.name()));
        return MembershipBuild.inspect(model, objects, saved.objects(), curation, context);
    }

    /** The saved state a build starts from: the snapshot read onto the current model, and
     *  the graph results restored beside it. */
    private record Saved(ProjectLoad.Projection projection, GraphResults results,
                         String finalGenerateId, List<ReviewedInput> admissions, JsonNode manifest) {
        static Saved read(GeneratedProjectModel model, DomainStorage storage,
                          Consumer<String> say) throws Exception {
            File snapshot = storage.snapshotFile(model.name());
            ProjectLoad.Projection projection = snapshot.isFile()
                    ? ProjectLoad.project(model, storage, snapshot) : null;
            GraphResults results = new GraphResults(model, storage);
            results.restore(projection == null ? List.of() : projection.objects(), say);
            String finalGenerateId = model.buildOperations().reversed().stream()
                    .filter(operation -> operation.kind() == BuildOperation.Kind.GENERATE_PROJECT)
                    .map(BuildOperation::declarationId).findFirst().orElse("");
            var admissions = reviewedPopulation(model,
                    ManualCuration.forSnapshot(snapshot).reviewedAdmissions(),
                    projection == null ? List.of() : projection.objects());
            if (!admissions.isEmpty() && finalGenerateId.isBlank()) {
                throw new IllegalArgumentException("Reviewed admissions need a Generate project step in Build.");
            }
            JsonNode manifest = MissingNode.getInstance();
            File manifestFile = storage.buildManifestFile(model.name());
            if (manifestFile.isFile()) {
                try {
                    manifest = new ObjectMapper().readTree(manifestFile);
                } catch (java.io.IOException unreadable) {
                    // Without a report, no checkpoint has a recorded Save.
                }
            }
            return new Saved(projection, results, finalGenerateId, admissions, manifest);
        }

        List<ReviewedInput> admissionsFor(BuildOperation operation) {
            return operation.declarationId().equals(finalGenerateId) ? admissions : List.of();
        }

        JsonNode step(BuildOperation operation) {
            for (JsonNode step : manifest.path("steps")) {
                if (operation.declarationId().equals(step.path("operation").asText())) return step;
            }
            return MissingNode.getInstance();
        }

        Map<String, String> savedCheckpoints() {
            Map<String, String> revisions = new LinkedHashMap<>();
            for (JsonNode step : manifest.path("steps")) {
                String revision = step.path("savedCheckpoint").asText();
                if (!revision.isEmpty()) revisions.put(step.path("operation").asText(), revision);
            }
            return revisions;
        }

        List<domain.runtime.WikidataDynamicObject> objects() {
            return projection == null ? List.of() : projection.objects();
        }
    }

    private static List<Step> plan(GeneratedProjectModel model, DomainStorage storage,
                                   Saved saved) {
        return plan(model, storage, saved, new java.util.LinkedHashSet<>());
    }

    private static List<Step> plan(GeneratedProjectModel model, DomainStorage storage,
                                   Saved saved, java.util.Set<String> planning) {
        Objects.requireNonNull(model, "model");
        planning.add(model.name());
        List<Step> steps = new ArrayList<>();
        String upstream = null;
        Map<String, String> misordered = orderProblems(model);
        for (BuildOperation operation : model.buildOperations()) {
            String description = operation.describe(model);
            String problem = misordered.get(operation.declarationId());
            Step step = problem != null
                    ? new Step(operation, description, State.FAILED, List.of(problem))
                    : upstream == null
                    ? own(operation, description, model, storage, saved, planning)
                    : new Step(operation, description, State.STALE,
                            List.of(upstream + " runs"));
            if (upstream == null && step.runs()) upstream = description;
            steps.add(step);
        }
        replayCurrentMutations(model, storage, steps, misordered);
        planning.remove(model.name());
        return steps.stream().map(step -> new Step(step.operation(), step.description(), step.state(),
                step.because(), saved.admissionsFor(step.operation()))).toList();
    }

    /**
     * A current Generate artifact is a checkpoint, but a current Apply or transformation
     * after it is not: those operations changed the in-memory run and their separate
     * artifacts do not replace that run. If a later operation has to run, replay every
     * intervening mutation from the Generate output before it. Skipping those mutations
     * made Historical Positions load its second Generate output, bypass a narrowing and a
     * 953-member transformation, then save only the final graph's 71 members (#432).
     */
    private static void replayCurrentMutations(
            GeneratedProjectModel model, DomainStorage storage, List<Step> steps,
            Map<String, String> misordered) {
        int firstRun = firstRunnable(steps);
        if (firstRun < 0) return;
        // A Generate replaces the run; no state before it contributes to its input.
        if (steps.get(firstRun).operation().kind()
                == BuildOperation.Kind.GENERATE_PROJECT) return;

        int checkpoint = -1;
        for (int i = firstRun - 1; i >= 0; i--) {
            if (steps.get(i).operation().kind() == BuildOperation.Kind.GENERATE_PROJECT) {
                checkpoint = i;
                break;
            }
        }
        if (checkpoint < 0 || steps.get(checkpoint).state() != State.CURRENT) return;

        String neededBy = steps.get(firstRun).description();
        File checkpointFile = GenerationStepOutputStore.of(
                storage, model.name(), steps.get(checkpoint).operation().declarationId())
                .snapshotFile();
        for (int i = checkpoint + 1; i < firstRun; i++) {
            Step current = steps.get(i);
            if (current.state() != State.CURRENT || !mutatesRun(current.operation())) continue;
            steps.set(i, new Step(current.operation(), current.description(), State.STALE,
                    List.of("this state change must be replayed after loading "
                            + checkpointFile.getPath() + " before " + neededBy)));
        }

        int replay = firstRunnable(steps);
        if (replay < 0 || replay == firstRun) return;
        String upstream = steps.get(replay).description();
        for (int i = replay + 1; i < steps.size(); i++) {
            Step step = steps.get(i);
            String problem = misordered.get(step.operation().declarationId());
            if (problem != null) {
                steps.set(i, new Step(step.operation(), step.description(), State.FAILED,
                        List.of(problem)));
                continue;
            }
            List<String> reasons = new ArrayList<>();
            reasons.add(upstream + " runs");
            if (i == firstRun) reasons.addAll(step.because());
            steps.set(i, new Step(step.operation(), step.description(), State.STALE, reasons));
        }
    }

    private static int firstRunnable(List<Step> steps) {
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).runs()) return i;
        return -1;
    }

    private static boolean mutatesRun(BuildOperation operation) {
        return operation.kind() == BuildOperation.Kind.APPLY_GRAPH_DECISIONS
                || operation.kind() == BuildOperation.Kind.RUN_TRANSFORMATION;
    }

    /** Place link work before the first running Save or Publish of each working run.
     *  Reused steps do not change that run. Known stops make later work unreachable. */
    static List<Step> wikipediaLinkSteps(GeneratedProjectModel model, List<Step> plan) {
        if (!orderProblems(model).isEmpty()) return List.of();
        var placements = new ArrayList<Step>();
        boolean pending = true;
        for (Step step : plan) {
            if (step.state() != State.CURRENT && !step.runs()) break;
            if (!step.runs()) continue;
            BuildOperation operation = step.operation();
            if (operation.kind() == BuildOperation.Kind.GENERATE_PROJECT || mutatesRun(operation)) {
                pending = true;
            } else if (pending && (operation.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT
                    || operation.kind() == BuildOperation.Kind.PUBLISH_POPULATION)) {
                placements.add(step);
                pending = false;
            }
        }
        return List.copyOf(placements);
    }

    /**
     * Steps that would read a membership an earlier step has silently discarded, keyed by
     * operation declaration id. Generate replaces the whole run and carries forward only
     * graph results that ADD members (as pending generation input), so it discards every
     * narrowing applied before it; a transformation rebuilds its output class from its
     * input, so it discards every graph application to that class. Until the discarded
     * application is applied again, a later transformation, graph run, publication or save
     * reads the wrong population — Historical Positions once filtered the whole Position
     * population because its second Generate undid GraphConstraint's narrowing.
     */
    static Map<String, String> orderProblems(GeneratedProjectModel model) {
        Map<String, String> problems = new LinkedHashMap<>();
        Map<String, String> applied = new LinkedHashMap<>();   // graph id -> its Apply step
        Map<String, String> discarded = new LinkedHashMap<>(); // graph id -> why
        java.util.Set<String> transformed = new java.util.HashSet<>(); // class ids run since Generate
        for (BuildOperation operation : model.buildOperations()) {
            String description = operation.describe(model);
            GeneratedClassModel target = operation.target(model);
            if (operation.kind() == BuildOperation.Kind.GENERATE_PROJECT) transformed.clear();
            if (operation.kind() == BuildOperation.Kind.PUBLISH_POPULATION
                    && operation.selectionTarget(model) instanceof PopulationSelection population
                    && model.findClass(population.className()) instanceof GeneratedClassModel output
                    && output.materializedByTransformation()
                    && !transformed.contains(output.declarationId())) {
                // The publication records the class's current transformation signature, so
                // its members must come from that transformation in this build — not from a
                // snapshot an earlier transformation, or a Generate since, left behind.
                problems.merge(operation.declarationId(), description + " publishes "
                        + output.className() + " without running its transformation since the "
                        + "last Generate; put Run transformation " + output.className()
                        + " before this step", (first, second) -> first + "; " + second);
            }
            switch (operation.kind()) {
                case GENERATE_PROJECT -> applied.entrySet().removeIf(entry -> {
                    GeneratedClassModel graph = model.findClassById(entry.getKey());
                    if (graph == null || GraphResults.populationOperation(graph.graphSource())
                            != domain.datasource.graph.GraphDiscoveryConfiguration
                                    .PopulationOperation.NARROW) {
                        return false;
                    }
                    discarded.put(entry.getKey(), description + " discards the narrowing "
                            + "applied by " + entry.getValue());
                    return true;
                });
                case APPLY_GRAPH_DECISIONS -> {
                    if (target == null) break;
                    applied.put(target.declarationId(), description);
                    discarded.remove(target.declarationId());
                }
                case RUN_TRANSFORMATION, RUN_GRAPH_CONSTRAINT, PUBLISH_POPULATION,
                     SAVE_PROJECT_RESULT -> {
                    java.util.List<String> reasons = discarded.entrySet().stream()
                            .filter(entry -> operation.kind()
                                    != BuildOperation.Kind.RUN_GRAPH_CONSTRAINT
                                    || target == null
                                    || !entry.getKey().equals(target.declarationId()))
                            .map(entry -> entry.getValue() + "; apply "
                                    + model.findClassById(entry.getKey()).className()
                                    + " again before this step")
                            .toList();
                    if (!reasons.isEmpty()) {
                        problems.merge(operation.declarationId(), String.join("; ", reasons),
                                (first, second) -> first + "; " + second);
                    }
                    if (operation.kind() == BuildOperation.Kind.RUN_TRANSFORMATION
                            && target != null) {
                        transformed.add(target.declarationId());
                        applied.entrySet().removeIf(entry -> {
                            GeneratedClassModel graph = model.findClassById(entry.getKey());
                            if (graph == null || graph.graphSource() == null
                                    || !target.className().equalsIgnoreCase(
                                            graph.graphSource().outputClassName())) {
                                return false;
                            }
                            discarded.put(entry.getKey(), description + " rebuilds "
                                    + target.className() + " and discards " + entry.getValue());
                            return true;
                        });
                    }
                }
                case BUILD_DEPENDENCY -> { }
            }
        }
        boolean savedAfter = false;
        List<BuildOperation> operations = model.buildOperations();
        for (int index = operations.size() - 1; index >= 0; index--) {
            BuildOperation operation = operations.get(index);
            if (operation.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT) {
                savedAfter = true;
            } else if (operation.kind() == BuildOperation.Kind.PUBLISH_POPULATION
                    && !savedAfter) {
                problems.merge(operation.declarationId(),
                        "Publish population must be followed by Save project; publication "
                                + "becomes importer-visible only at that save",
                        (first, second) -> first + "; " + second);
            }
        }
        return problems;
    }

    /** A step's state from its own saved output, as if nothing before it ran. */
    private static Step own(BuildOperation operation, String description,
                            GeneratedProjectModel model, DomainStorage storage, Saved saved,
                            java.util.Set<String> planning) {
        GraphResults results = saved.results();
        List<String> because = new ArrayList<>();
        State state;
        switch (operation.kind()) {
            case BUILD_DEPENDENCY -> {
                if (planning.contains(operation.targetProjectName())) {
                    state = State.FAILED;
                    because.add("build dependency cycle: " + String.join(" -> ", planning)
                            + " -> " + operation.targetProjectName());
                    break;
                }
                File dependency = storage.modelFileOf(operation.targetProjectName());
                if (!dependency.isFile()) {
                    state = State.FAILED;
                    because.add("model file is missing: " + dependency.getPath());
                    break;
                }
                try {
                    GeneratedProjectModel upstream =
                            new GeneratedProjectModelStore().load(dependency);
                    Saved upstreamSaved = Saved.read(upstream, storage, ignored -> { });
                    List<Step> upstreamPlan = plan(
                            upstream, storage, upstreamSaved, planning);
                    Step blocked = upstreamPlan.stream()
                            .filter(item -> item.state() == State.FAILED
                                    || item.state() == State.INCOMPLETE
                                    || item.state() == State.AWAITING_DECISION)
                            .findFirst().orElse(null);
                    if (blocked != null) {
                        state = blocked.state();
                        because.add(upstream.name() + ": " + blocked.explain());
                    } else if (upstreamPlan.stream().anyMatch(Step::runs)) {
                        state = State.STALE;
                        because.add(upstream.name() + " has missing or stale outputs");
                    } else {
                        state = State.CURRENT;
                    }
                } catch (Exception unreadable) {
                    state = State.FAILED;
                    because.add("cannot inspect " + operation.targetProjectName()
                            + ": " + unreadable.getMessage());
                }
            }
            case GENERATE_PROJECT -> {
                // A Generate's output is its own artifact, never the project snapshot: the
                // snapshot is what Save project wrote after every later step reshaped it.
                GenerationStepOutputStore output = GenerationStepOutputStore.of(
                        storage, model.name(), operation.declarationId());
                GenerationStepOutputStore.Metadata recorded = output.metadata();
                Map<String, List<String>> requested =
                        acquisitionsOf(model, results, operation, acquisitionIdentities(saved.admissionsFor(operation)));
                int asked = requested.values().stream().mapToInt(List::size).sum();
                if (recorded == null) {
                    state = State.MISSING;
                    because.add("no saved output of this step at "
                            + output.snapshotFile().getPath());
                } else if (!recorded.modelSignature.equals(DomainSave.signature(model))) {
                    state = State.STALE;
                    because.add("the model changed since this step generated");
                } else if (!java.util.Objects.equals(recorded.publications,
                        ImportedMaterializedPopulationInputs.fingerprints(model, storage))) {
                    state = State.STALE;
                    because.add("a published population changed since this step generated");
                } else if (!recorded.acquired(requested)) {
                    state = State.STALE;
                    because.add("the accepted population input changed: it now requests " + asked
                            + " supplemental identities, its output acquired " + recorded.acquiredCount());
                } else {
                    state = State.CURRENT;
                }
            }
            case RUN_TRANSFORMATION -> {
                GeneratedClassModel outputClass = operation.target(model);
                if (outputClass == null || !outputClass.materializedByTransformation()
                        || outputClass.transformationSource() == null) {
                    state = State.FAILED;
                    because.add("the project no longer declares that materialized class");
                    break;
                }
                File output = storage.materializedPopulationFile(
                        model.name(), outputClass.declarationId());
                MaterializedPopulationStore.Metadata metadata;
                try {
                    metadata = MaterializedPopulationStore.metadata(model, outputClass, storage);
                } catch (IllegalStateException unreadable) {
                    state = State.FAILED;
                    because.add(unreadable.getMessage());
                    break;
                }
                if (!output.isFile() || metadata == null) {
                    state = State.MISSING;
                    because.add("no materialized population at " + output.getPath());
                } else if (!MaterializedPopulationStore.signature(outputClass)
                        .equals(metadata.transformationSignature())) {
                    state = State.STALE;
                    because.add("the saved transformation changed");
                } else if (!storage.savedSnapshotSignature(model.name())
                        .equals(metadata.inputSnapshotSignature())) {
                    state = State.STALE;
                    because.add("the generated input snapshot changed");
                } else if (lastTransformationOf(model, operation)) {
                    try {
                        java.util.Set<String> finalMembers = saved.objects().stream()
                                .filter(value -> value.directClassNames().contains(
                                        outputClass.className()))
                                .map(domain.runtime.WikidataDynamicObject::getIdentifier)
                                .filter(java.util.Objects::nonNull)
                                .collect(java.util.stream.Collectors.toSet());
                        List<String> missing = MaterializedPopulationStore
                                .load(model, outputClass, storage).stream()
                                .map(domain.runtime.WikidataDynamicObject::getIdentifier)
                                .filter(java.util.Objects::nonNull)
                                .distinct()
                                .filter(id -> !finalMembers.contains(id))
                                .toList();
                        if (missing.isEmpty()) {
                            state = State.CURRENT;
                        } else {
                            state = State.STALE;
                            because.add(missing.size() + " materialized "
                                    + outputClass.className() + " "
                                    + (missing.size() == 1
                                            ? "identity is not a member"
                                            : "identities are not members")
                                    + " of " + outputClass.className() + " in "
                                    + storage.snapshotFile(model.name()).getPath());
                        }
                    } catch (Exception unreadable) {
                        state = State.FAILED;
                        because.add("the materialized population cannot be read: "
                                + unreadable.getMessage());
                    }
                } else {
                    state = State.CURRENT;
                }
            }
            case PUBLISH_POPULATION -> {
                if (!(operation.selectionTarget(model) instanceof PopulationSelection population)) {
                    state = State.FAILED;
                    because.add("the project no longer declares that population selection");
                    break;
                }
                GeneratedClassModel outputClass = model.findClass(population.className());
                if (outputClass == null || population.isImported() || !population.publishesInstances(model)) {
                    state = State.FAILED;
                    because.add("the population is not configured for publication");
                    break;
                }
                if (hasMembershipWork(model)
                        && !wikipediaLinksAreCurrent(model, storage)) {
                    state = State.STALE;
                    because.add("configured membership links must be applied before publication");
                    break;
                }
                File output = storage.publishedPopulationFile(
                        model.name(), population.declarationId());
                MaterializedPopulationStore.Metadata metadata;
                try {
                    metadata = MaterializedPopulationStore.publication(model, population, storage);
                } catch (IllegalStateException unreadable) {
                    state = State.FAILED;
                    because.add(unreadable.getMessage());
                    break;
                }
                if (!output.isFile() || metadata == null) {
                    state = State.MISSING;
                    because.add("no published population at " + output.getPath());
                } else if (!MaterializedPopulationStore.signature(outputClass)
                        .equals(metadata.transformationSignature())) {
                    state = State.STALE;
                    because.add("the saved transformation changed");
                } else if (!storage.savedSnapshotSignature(model.name())
                        .equals(metadata.inputSnapshotSignature())) {
                    state = State.STALE;
                    because.add("the generated input snapshot changed");
                } else {
                    try {
                        List<String> qids = MaterializedPopulationStore
                                .loadPublished(model, population, storage).stream()
                                .map(domain.runtime.WikidataDynamicObject::getIdentifier)
                                .filter(java.util.Objects::nonNull).distinct().toList();
                        if (!population.instanceQids().equals(qids)) {
                            state = State.STALE;
                            because.add("the selection's QID list differs from its publication");
                        } else {
                            state = State.CURRENT;
                        }
                    } catch (Exception unreadable) {
                        state = State.FAILED;
                        because.add("the published population cannot be read: "
                                + unreadable.getMessage());
                    }
                }
            }
            case RUN_GRAPH_CONSTRAINT -> {
                GeneratedClassModel graph = operation.target(model);
                GraphDiscoveryResultStore.Artifact result = results.of(graph);
                if (graph == null) {
                    state = State.FAILED;
                    because.add("the project no longer declares that graph");
                } else if (result == null) {
                    state = State.MISSING;
                    because.add("no saved result for " + graph.className());
                } else if (!GraphResults.matchesConfiguration(model, graph, result)) {
                    state = State.STALE;
                    because.add(result.configurationSignature().isBlank()
                            ? "the saved result does not record its configuration"
                            : "the configuration of " + graph.className() + " changed");
                } else {
                    state = State.CURRENT;
                }
            }
            case APPLY_GRAPH_DECISIONS -> {
                GeneratedClassModel graph = operation.target(model);
                GraphDiscoveryResultStore.Artifact result = results.of(graph);
                if (graph == null) {
                    state = State.FAILED;
                    because.add("the project no longer declares that graph");
                } else if (result == null) {
                    state = State.MISSING;
                    because.add("no result of " + graph.className() + " to apply");
                } else if (!result.awaitingDecision().isEmpty()) {
                    state = State.AWAITING_DECISION;
                    because.add(result.awaitingDecision().size()
                            + " Review entries of " + graph.className()
                            + " have no manual decision");
                } else if (!result.applied()) {
                    state = State.MISSING;
                    because.add("the result of " + graph.className() + " is not applied");
                } else {
                    List<String> pending = GraphResults.pendingPopulationAdditions(
                                    List.of(result), saved.objects())
                            .getOrDefault(result.outputClass(), List.of());
                    if (pending.isEmpty()
                            || laterGenerateAcquires(model, results, operation, graph)) {
                        state = State.CURRENT;
                    } else {
                        state = State.STALE;
                        because.add(pending.size() + " accepted " + graph.className() + " "
                                + (pending.size() == 1 ? "identity is not a member" :
                                        "identities are not members")
                                + " of " + result.outputClass());
                    }
                }
            }
            case SAVE_PROJECT_RESULT -> {
                JsonNode lastSave = saved.step(operation);
                BuildOperation generate = model.buildOperations().stream()
                        .takeWhile(step -> !step.declarationId().equals(operation.declarationId()))
                        .filter(step -> step.kind() == BuildOperation.Kind.GENERATE_PROJECT)
                        .reduce((earlier, later) -> later).orElse(null);
                if (Action.STOPPED.name().equals(lastSave.path("action").asText())) {
                    state = State.STALE;
                    because.add("the previous build stopped at this save");
                } else if (generate != null && (saved.projection() == null || DomainSave.instancesWouldBeStale(
                                storage.savedSnapshotSignature(model.name()), model))) {
                    state = State.STALE;
                    because.add("the generated instances have yet to be saved for this configuration");
                } else if (generate != null && !savedCheckpointIsCurrent(
                        storage, model, generate, lastSave.path("savedCheckpoint").asText())) {
                    state = State.STALE;
                    because.add("the latest Generate result has yet to be saved");
                } else if (hasMembershipWork(model)
                        && !wikipediaLinksAreCurrent(model, storage)) {
                    state = State.STALE;
                    because.add("configured membership links have not been applied "
                            + "to the saved instances for this configuration and curation");
                } else {
                    state = State.CURRENT;
                }
            }
            default -> throw new IllegalStateException("Unknown operation " + operation.kind());
        }
        return new Step(operation, description, state, because);
    }

    /** Only the last transformation of a class contributes that class to the final saved
     * run. An earlier occurrence is deliberately superseded by a later Generate and replay. */
    private static boolean lastTransformationOf(
            GeneratedProjectModel model, BuildOperation operation) {
        boolean after = false;
        for (BuildOperation candidate : model.buildOperations()) {
            if (!after) {
                after = candidate.declarationId().equals(operation.declarationId());
                continue;
            }
            if (candidate.kind() == BuildOperation.Kind.RUN_TRANSFORMATION
                    && candidate.targetDeclarationId().equals(
                            operation.targetDeclarationId())) return false;
        }
        return true;
    }

    /**
     * Builds {@code model}: plans, then runs each step that is not current, in order.
     * {@code context} must carry the Wikidata access generation and graph runs use;
     * {@code log} receives every step's report.
     */
    public static Report run(GeneratedProjectModel model, DomainStorage storage,
                             QueryContext context, Consumer<String> log) throws Exception {
        return run(model, storage, context, log, Observer.NONE);
    }

    public static Report run(GeneratedProjectModel model, DomainStorage storage,
                             QueryContext context, Consumer<String> log,
                             Observer observer) throws Exception {
        return run(model, storage, context, log, observer, null);
    }

    public static Report run(GeneratedProjectModel model, DomainStorage storage,
                             QueryContext context, Consumer<String> log,
                             Observer observer, ProjectSaveGuard guard) throws Exception {
        return run(model, storage, context, log, new java.util.LinkedHashSet<>(),
                observer == null ? Observer.NONE : observer,
                guard == null ? ProjectSaveGuard.capture(storage, model.name()) : guard);
    }

    private static Report run(GeneratedProjectModel model, DomainStorage storage,
                             QueryContext context, Consumer<String> log,
                             java.util.Set<String> building, Observer observer,
                             ProjectSaveGuard guard) throws Exception {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(storage, "storage");
        if (!building.add(model.name())) {
            throw new IllegalStateException("Build dependency cycle: "
                    + String.join(" -> ", building) + " -> " + model.name());
        }
        Consumer<String> say = log == null ? ignored -> { } : log;
        File snapshot = storage.snapshotFile(model.name());
        guard.requireDestination(storage, model.name());
        guard.check();
        Saved saved = Saved.read(model, storage, say);
        GraphResults results = saved.results();
        GraphDiscoveryState ledger = saved.projection() == null ? GraphDiscoveryState.EMPTY
                : saved.projection().graphDiscovery();

        List<Step> plan = plan(model, storage, saved);
        observer.planned(model.name(), plan);
        plan.forEach(step -> say.accept("Plan: " + step.explain()));
        List<Done> done = new ArrayList<>();
        List<String> files = new ArrayList<>();
        Map<String, ProjectSave.Publication> publications = new LinkedHashMap<>();
        var wikipediaLinks = WikipediaBuildLinks.configured(model);
        boolean membership = MembershipBuild.configured(model);
        var linkSteps = wikipediaLinks.isEmpty() && !membership ? List.<Step>of() : wikipediaLinkSteps(model, plan);
        GenerationRun run = null;
        // The last reused Generate: a later step that runs starts from its output.
        GenerationStepOutputStore reusedGeneration = null;
        String generationRevision = "";
        Map<String, String> savedCheckpoints = saved.savedCheckpoints();
        // A misordered build is refused before any step runs: running the steps before the
        // misordered one would spend a Wikidata generation on a result it cannot use.
        State outcome = orderProblems(model).isEmpty() ? State.CURRENT : State.FAILED;
        if (outcome == State.FAILED) {
            say.accept("Refused: the build order discards an applied graph result; "
                    + "nothing was run.");
        }
        for (Step step : plan) {
            if (step.state() == State.FAILED) {
                outcome = State.FAILED;
                record(done, new Done(step, Action.STOPPED,
                        String.join("; ", step.because())), outcome, observer, model.name());
                continue;
            }
            if (outcome != State.CURRENT) {
                record(done, new Done(step, Action.NOT_REACHED,
                        "the build stopped before it"), outcome, observer, model.name());
                continue;
            }
            if (step.state() == State.CURRENT) {
                if (step.operation().kind() == BuildOperation.Kind.GENERATE_PROJECT) {
                    reusedGeneration = GenerationStepOutputStore.of(
                            storage, model.name(), step.operation().declarationId());
                    generationRevision = reusedGeneration.revision();
                }
                record(done, new Done(step, Action.REUSED, "current"), outcome,
                        observer, model.name());
                continue;
            }
            BuildOperation operation = step.operation();
            say.accept("Run: " + step.description());
            observer.started(model.name(), step);
            if (linkSteps.contains(step)) {
                run = run != null ? run : loaded(model, storage, snapshot, reusedGeneration, say);
                var curation = domain.curation.ManualCuration.forSnapshot(snapshot, guard);
                curation.projectClasses(domain.config.ConstructInventory.of(model),
                        storage.savedInventory(model.name()));
                if (!wikipediaLinks.isEmpty()) {
                    WikipediaBuildLinks.Result linked;
                    try {
                        linked = WikipediaBuildLinks.apply(model, wikipediaLinks,
                            run.dynamicObjects(), saved.objects(), curation, context, say,
                            file -> { if (!files.contains(file)) files.add(file); });
                    } catch (java.io.IOException | batch.BatchExecutor.BatchFailedException failure) {
                        context.cancellation().throwIfCancelled();
                        linked = new WikipediaBuildLinks.Result(State.INCOMPLETE,
                                "Wikipedia member links could not be completed: " + failure.getMessage());
                    }
                    say.accept(linked.summary());
                    if (linked.state() != State.CURRENT) {
                        outcome = linked.state();
                        record(done, new Done(step, Action.STOPPED, linked.summary()), outcome, observer, model.name());
                        continue;
                    }
                }
                if (membership) {
                    var decided = MembershipBuild.apply(model, run.dynamicObjects(), saved.objects(), curation, context, say,
                            file -> { if (!files.contains(file)) files.add(file); });
                    say.accept(decided.message());
                    if (decided.state() != State.CURRENT) {
                        outcome = decided.state();
                        record(done, new Done(step, Action.STOPPED, decided.message()), outcome, observer, model.name());
                        continue;
                    }
                }
            }
            switch (operation.kind()) {
                case BUILD_DEPENDENCY -> {
                    File dependency = storage.modelFileOf(operation.targetProjectName());
                    var upstreamGuard = ProjectSaveGuard.capture(
                            storage, operation.targetProjectName(), dependency);
                    GeneratedProjectModel upstream =
                            new GeneratedProjectModelStore().load(dependency);
                    Report built = run(upstream, storage, context, say, building, observer,
                            upstreamGuard);
                    files.addAll(built.files());
                    if (built.outcome() != State.CURRENT) {
                        outcome = built.outcome();
                        record(done, new Done(step, Action.STOPPED, upstream.name()
                                + " build ended " + built.outcome()), outcome,
                                observer, model.name());
                        continue;
                    }
                    record(done, new Done(step, Action.RAN, upstream.name()
                            + " is current; manifest " + built.manifest().getPath()), outcome,
                            observer, model.name());
                }
                case GENERATE_PROJECT -> {
                    Map<String, List<String>> additions =
                            acquisitionsOf(model, results, operation, step.reviewedAdmissions());
                    var publicationsRead = ImportedMaterializedPopulationInputs.fingerprints(model, storage);
                    ProcessOutcome<GenerationRun> generated = new GenerateDomainProcess(
                            CompiledPipelineRun.compile(PipelineRequest.generateDomain(
                                    model.copy(), additions)),
                            null, new GenerationExecutionSettings(), null)
                            .execute(new ProcessContext(
                                    context.with(DomainStorage.class, storage), null, null,
                                    context.cancellation() == null
                                            ? new CancellationToken() : context.cancellation(),
                                    null));
                    if (generated.status() != ProcessStatus.SUCCEEDED
                            || generated.result() == null) {
                        outcome = generated.status() == ProcessStatus.PARTIAL
                                ? State.INCOMPLETE : State.FAILED;
                        record(done, new Done(step, Action.STOPPED, generated.status() + ": "
                                + (generated.error() == null
                                        ? generated.summary() : generated.error().getMessage())),
                                outcome, observer, model.name());
                        continue;
                    }
                    if (!publicationsRead.equals(ImportedMaterializedPopulationInputs.fingerprints(model, storage))) {
                        generated.result().runtime().close();
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED,
                                "A published population changed during generation. Run the build again."),
                                outcome, observer, model.name());
                        continue;
                    }
                    List<String> missingAdmissions = missingReviewedAdmissions(
                            step.reviewedAdmissions(), generated.result().dynamicObjects());
                    if (!missingAdmissions.isEmpty()) {
                        generated.result().runtime().close();
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED, "Generate did not acquire these "
                                + "reviewed admissions: " + String.join(", ", missingAdmissions)
                                + ". The last complete output was not replaced."), outcome, observer, model.name());
                        continue;
                    }
                    run = replace(run, generated.result());
                    ledger = GenerationRuns.ledgerAfter(ledger, run);
                    GenerationStepOutputStore output = GenerationStepOutputStore.of(
                            storage, model.name(), operation.declarationId());
                    say.accept("Saving this step's output to "
                            + output.snapshotFile().getPath());
                    var written = output.save(model, run, ledger, additions, publicationsRead);
                    generationRevision = written.revision();
                    files.addAll(written.files());
                    record(done, new Done(step, Action.RAN,
                            run.dynamicObjects().size() + " objects -> "
                                    + output.snapshotFile().getPath()), outcome,
                            observer, model.name());
                }
                case RUN_TRANSFORMATION -> {
                    run = run != null ? run : loaded(model, storage, snapshot, reusedGeneration, say);
                    GeneratedClassModel outputClass = operation.target(model);
                    TransformationExecution.Result transformed =
                            TransformationExecution.apply(model, outputClass, run);
                    run = replace(run, transformed.run());
                    String generatedFrom = run.generatedFromSignature();
                    List<String> written = guard.write(() -> MaterializedPopulationStore.save(
                            model, outputClass, transformed.population(), storage,
                            generatedFrom));
                    files.addAll(written);
                    record(done, new Done(step, Action.RAN, transformed.population().size()
                            + " " + outputClass.className()
                            + " instances -> " + written.getFirst()), outcome,
                            observer, model.name());
                }
                case PUBLISH_POPULATION -> {
                    PopulationSelection population =
                            (PopulationSelection) operation.selectionTarget(model);
                    GeneratedClassModel outputClass = model.findClass(population.className());
                    run = run != null ? run : loaded(model, storage, snapshot, reusedGeneration, say);
                    List<domain.runtime.WikidataDynamicObject> published =
                            run.dynamicObjects().stream()
                                    .filter(object -> object.directClassNames().contains(
                                            population.className()))
                                    .toList();
                    List<String> qids = published.stream()
                            .map(domain.runtime.WikidataDynamicObject::getIdentifier)
                            .filter(java.util.Objects::nonNull).distinct().toList();
                    population.instanceQids(qids);
                    publications.put(population.declarationId(), new ProjectSave.Publication(
                            population.declarationId(), outputClass.declarationId(), published,
                            run.generatedFromSignature()));
                    record(done, new Done(step, Action.RAN, qids.size() + " "
                            + population.className() + " QIDs prepared for "
                            + population.name() + "; Save project will publish them"), outcome,
                            observer, model.name());
                }
                case RUN_GRAPH_CONSTRAINT -> {
                    run = run != null ? run : loaded(model, storage, snapshot, reusedGeneration, say);
                    GeneratedClassModel graph = operation.target(model);
                    GeneratedProjectModel copy = model.copy();
                    ConfiguredGraphDiscoveryQuery.Result result = new ConfiguredGraphDiscoveryQuery(
                            copy, copy.findClass(graph.className()), run.instances())
                            .execute(context);
                    String incomplete = result.incompletePopulationMessage();
                    if (!incomplete.isEmpty()) {
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED,
                                "Could not finish " + graph.className() + ". " + incomplete),
                                outcome, observer, model.name());
                        continue;
                    }
                    GraphDiscoveryResultStore.Artifact artifact = GraphDiscoveryResultStore
                            .artifact(model.name(), graph.className(), result);
                    results.record(graph, artifact);
                    // A graph run's annotations are an output of their own, saved beside
                    // the snapshot rather than in it. Saved now, a build that then stops
                    // awaiting a decision leaves them on disk to be decided, while the
                    // snapshot — the last complete output — is untouched.
                    files.add(guard.write(() ->
                            GraphDiscoveryResultStore.save(results.of(graph), storage)));
                    record(done, new Done(step, Action.RAN, artifact.instances().size()
                            + " annotations, " + artifact.acceptedIdentities().size()
                            + " accepted"), outcome, observer, model.name());
                }
                case APPLY_GRAPH_DECISIONS -> {
                    run = run != null ? run : loaded(model, storage, snapshot, reusedGeneration, say);
                    GeneratedClassModel graph = operation.target(model);
                    GraphDiscoveryResultStore.Artifact result = results.of(graph);
                    if (result == null) {
                        outcome = State.FAILED;
                        record(done, new Done(step, Action.STOPPED,
                                "no result of " + graph.className() + " to apply"), outcome,
                                observer, model.name());
                        continue;
                    }
                    GraphApplication.Outcome applied = GraphApplication.apply(result, model, run);
                    if (applied instanceof GraphApplication.AwaitingDecision waiting) {
                        outcome = State.AWAITING_DECISION;
                        record(done, new Done(step, Action.STOPPED, waiting.message()), outcome,
                                observer, model.name());
                        continue;
                    }
                    var success = (GraphApplication.Applied) applied;
                    run = replace(run, success.run());
                    results.markApplied(graph, success.result());
                    if (success.operation()
                                    == domain.datasource.graph.GraphDiscoveryConfiguration
                                            .PopulationOperation.ADD
                            && success.ungenerated() > 0
                            && !laterGenerateAcquires(model, results, operation, graph)) {
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED,
                                success.message(model.isModel())
                                        + " Build stopped INCOMPLETE: no later Generate project "
                                        + "step will acquire the " + success.ungenerated()
                                        + " missing accepted "
                                        + (success.ungenerated() == 1 ? "identity" : "identities")
                                        + "; Publish population and Save "
                                        + "project were not run."), outcome,
                                observer, model.name());
                        continue;
                    }
                    record(done, new Done(step, Action.RAN,
                            success.message(model.isModel())), outcome,
                            observer, model.name());
                }
                case SAVE_PROJECT_RESULT -> {
                    if (run == null && reusedGeneration != null) {
                        run = loaded(model, storage, snapshot, reusedGeneration, say);
                    }
                    ProjectSave save = ProjectSave.plan(new ProjectSave.Input(model,
                            run == null ? null : new ProjectSave.Run(run.dynamicObjects(),
                                    run.loadedDeclarations(),
                                    run.selfReferenceAudit().ledger(), run.modelSnapshot(),
                                    run.generatedFromSignature()),
                            ledger, results.all(), List.copyOf(publications.values())), storage, guard);
                    if (!save.warnings().isEmpty()) {
                        outcome = State.FAILED;
                        record(done, new Done(step, Action.STOPPED, "save refused: "
                                + save.warnings().stream().map(ProjectSave.Warning::message)
                                        .reduce((a, b) -> a + " " + b).orElse("")), outcome,
                                observer, model.name());
                        continue;
                    }
                    ProjectSave.Result written = save.write();
                    if (written.instancesWritten() > 0 && !generationRevision.isEmpty()) {
                        savedCheckpoints.put(operation.declarationId(), generationRevision);
                    }
                    publications.clear();
                    files.addAll(written.report());
                    record(done, new Done(step, Action.RAN,
                            written.instancesWritten() + " instances saved"), outcome,
                            observer, model.name());
                }
                default -> throw new IllegalStateException("Unknown operation " + operation.kind());
            }
        }
        if (run != null && run.runtime() != null) run.runtime().close();
        building.remove(model.name());
        File manifest = writeManifest(storage, model, done, outcome, files, savedCheckpoints);
        done.forEach(step -> say.accept(step.action() + ": " + step.planned().description()
                + (step.detail().isBlank() ? "" : " — " + step.detail())));
        say.accept("Build " + outcome + "; manifest " + manifest.getPath());
        return new Report(List.copyOf(done), outcome, List.copyOf(files), manifest);
    }

    /**
     * The graph results whose accepted, ungenerated identities the Generate {@code generate}
     * acquires: those of graphs that do not run again later in this build. A graph that
     * runs later has not given this build's answer yet. Acquiring its saved identities would
     * put the previous build's reach into that rule's input, and it would then no longer
     * reach them. Historical Positions' replacement chain reached 17 instead of 73 that
     * way, and each build's output depended on the build before it (#423, #424). Planning
     * and running both ask this, so a Generate is stale for exactly what it will acquire.
     */
    /**
     * The supplemental identities the Generate {@code generate} requests: every accepted
     * identity of the results it acquires, keyed by the class that acquires them. Nothing
     * is subtracted for an earlier pool: Generate replaces the run, so what it produces
     * depends only on the model and this request, which is also its output's key.
     */
    static Map<String, List<String>> acquisitionsOf(
            GeneratedProjectModel model, GraphResults results, BuildOperation generate) {
        return GraphResults.pendingPopulationAcquisitions(model,
                resultsAcquiredBy(model, results, generate), List.of());
    }

    private static Map<String, List<String>> acquisitionsOf(GeneratedProjectModel model,
            GraphResults results, BuildOperation generate, Map<String, List<String>> reviewed) {
        Map<String, List<String>> combined = new LinkedHashMap<>(acquisitionsOf(model, results, generate));
        reviewed.forEach((type, ids) -> combined.merge(type, ids, (graph, curated) ->
                Stream.concat(graph.stream(), curated.stream()).distinct().toList()));
        return GenerationStepOutputStore.normalized(combined);
    }

    private static List<ReviewedInput> reviewedPopulation(GeneratedProjectModel model,
            List<ReviewedAdmission> admissions, List<WikidataDynamicObject> objects) {
        List<ReviewedInput> resolved = new ArrayList<>();
        for (var admission : admissions) {
            var member = admission.member();
            var target = model.findClassById(member.declaration());
            if (target == null) {
                throw new IllegalArgumentException("A reviewed admission of " + member.id()
                        + " refers to a class no longer in the project.");
            }
            if (target.isImported() || target.classKind() != ClassKind.SOURCE
                    || target.materializedByTransformation()) {
                throw new IllegalArgumentException("Build cannot acquire a reviewed admission for "
                        + target.className() + ": choose a local source class.");
            }
            var owner = admission.site().owner();
            var ownerClass = model.findClassById(owner.declaration());
            resolved.add(new ReviewedInput(target.className(),
                    instanceLabel(objects, target.className(), member.id()),
                    instanceLabel(objects, ownerClass == null ? "" : ownerClass.className(), owner.id()),
                    admission));
        }
        return List.copyOf(resolved);
    }

    private static String instanceLabel(List<WikidataDynamicObject> objects, String type, String id) {
        return objects.stream().filter(value -> id.equals(value.qid()) && value.directClassNames().contains(type))
                .map(WikidataDynamicObject::getDisplayName).filter(label -> !label.isBlank())
                .findFirst().orElse(id);
    }

    private static Map<String, List<String>> acquisitionIdentities(List<ReviewedInput> inputs) {
        Map<String, List<String>> ids = new LinkedHashMap<>();
        inputs.forEach(input -> ids.computeIfAbsent(input.className(), ignored -> new ArrayList<>())
                .add(input.admission().member().id()));
        return GenerationStepOutputStore.normalized(ids);
    }

    /** A successful provider response is not enough if it omits an admitted typed entity. */
    static List<String> missingReviewedAdmissions(Map<String, List<String>> admissions,
            List<WikidataDynamicObject> generated) {
        return admissions.entrySet().stream().flatMap(entry -> entry.getValue().stream()
                .filter(id -> generated.stream().noneMatch(value -> id.equals(value.qid())
                        && value.directClassNames().contains(entry.getKey())))
                .map(id -> entry.getKey() + " " + id)).sorted().toList();
    }

    /** Whether a later Generate step will acquire this just-applied graph result under the
     * same rule {@link #acquisitionsOf} uses. A graph that runs again after that Generate is
     * deliberately excluded: the later run, not its old result, owns those identities. */
    static boolean laterGenerateAcquires(
            GeneratedProjectModel model, GraphResults results,
            BuildOperation apply, GeneratedClassModel graph) {
        if (model == null || results == null || apply == null || graph == null) return false;
        boolean afterApply = false;
        for (BuildOperation operation : model.buildOperations()) {
            if (!afterApply) {
                afterApply = operation.declarationId().equals(apply.declarationId());
                continue;
            }
            if (operation.kind() != BuildOperation.Kind.GENERATE_PROJECT) continue;
            boolean acquired = resultsAcquiredBy(model, results, operation).stream()
                    .anyMatch(result -> graph.className().equals(result.type()));
            if (acquired) return true;
        }
        return false;
    }

    static List<GraphDiscoveryResultStore.Artifact> resultsAcquiredBy(
            GeneratedProjectModel model, GraphResults results, BuildOperation generate) {
        List<BuildOperation> operations = model.buildOperations();
        java.util.Set<String> runLater = new java.util.HashSet<>();
        boolean after = false;
        for (BuildOperation operation : operations) {
            if (after && operation.kind() == BuildOperation.Kind.RUN_GRAPH_CONSTRAINT
                    && operation.target(model) instanceof GeneratedClassModel graph) {
                runLater.add(graph.declarationId());
            }
            if (operation.declarationId().equals(generate.declarationId())) after = true;
        }
        return results.current().stream().filter(result -> {
            GeneratedClassModel graph = model.findClass(result.type());
            return graph == null || !runLater.contains(graph.declarationId());
        }).toList();
    }

    private static void record(List<Done> done, Done step, State state,
                               Observer observer, String projectName) {
        done.add(step);
        observer.finished(projectName, step, state);
    }

    /** Hands over to {@code next}, closing the compiled runtime nothing will use again. */
    private static GenerationRun replace(GenerationRun previous, GenerationRun next) {
        return GenerationRuns.handOver(previous, next);
    }

    private static GenerationRun loaded(GeneratedProjectModel model, DomainStorage storage,
                                        File snapshot, GenerationStepOutputStore reusedGeneration,
                                        Consumer<String> say) throws Exception {
        if (reusedGeneration != null) {
            say.accept("Reading the reused Generate output "
                    + reusedGeneration.snapshotFile().getPath());
            return reusedGeneration.load(model, storage, say);
        }
        if (!snapshot.isFile()) {
            throw new IllegalStateException("No instances to run on: " + snapshot.getPath()
                    + " does not exist. Put Generate project before this step.");
        }
        return ProjectLoad.load(model, storage, snapshot, say).run();
    }

    private static File writeManifest(DomainStorage storage, GeneratedProjectModel model,
                                      List<Done> done, State outcome, List<String> files,
                                      Map<String, String> savedCheckpoints) throws Exception {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("project", model.name());
        manifest.put("builtAt", java.time.LocalDateTime.now().withNano(0).toString());
        manifest.put("outcome", outcome.name());
        if (outcome == State.CURRENT && hasMembershipWork(model)) {
            manifest.put("wikipediaLinkInputs", wikipediaLinkInputs(model, storage));
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Done step : done) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("operation", step.planned().operation().declarationId());
            row.put("step", step.planned().description());
            row.put("state", step.planned().state().name());
            row.put("because", step.planned().because());
            row.put("action", step.action().name());
            row.put("detail", step.detail());
            String revision = savedCheckpoints.get(step.planned().operation().declarationId());
            if (revision != null) row.put("savedCheckpoint", revision);
            steps.add(row);
        }
        manifest.put("steps", steps);
        manifest.put("files", files);
        File file = storage.buildManifestFile(model.name());
        if (file.getParentFile() != null) file.getParentFile().mkdirs();
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(file, manifest);
        return file;
    }

    private static boolean wikipediaLinksAreCurrent(GeneratedProjectModel model, DomainStorage storage) {
        if (!storage.snapshotFile(model.name()).isFile()) return false;
        try {
            var saved = new ObjectMapper().readTree(storage.buildManifestFile(model.name()));
            return State.CURRENT.name().equals(saved.path("outcome").asText())
                    && wikipediaLinkInputs(model, storage).equals(saved.path("wikipediaLinkInputs").asText());
        } catch (java.io.IOException unreadable) {
            return false;
        }
    }

    private static boolean savedCheckpointIsCurrent(DomainStorage storage,
            GeneratedProjectModel model, BuildOperation generate, String savedRevision) {
        if (savedRevision.isEmpty()) return false;
        try {
            return savedRevision.equals(GenerationStepOutputStore.of(storage, model.name(),
                    generate.declarationId()).revision());
        } catch (java.io.IOException unreadable) {
            return false;
        }
    }

    private static boolean hasMembershipWork(GeneratedProjectModel model) {
        return MembershipBuild.configured(model) || !WikipediaBuildLinks.configured(model).isEmpty();
    }

    private static String wikipediaLinkInputs(GeneratedProjectModel model, DomainStorage storage)
            throws java.io.IOException {
        var snapshot = storage.snapshotFile(model.name());
        var attributes = java.nio.file.Files.readAttributes(snapshot.toPath(),
                java.nio.file.attribute.BasicFileAttributes.class);
        var retained = new StringBuilder();
        if (MembershipBuild.configured(model)) {
            for (var operation : model.buildOperations()) {
                if (operation.kind() != BuildOperation.Kind.GENERATE_PROJECT) continue;
                var checkpoint = GenerationStepOutputStore.of(storage, model.name(),
                        operation.declarationId()).snapshotFile();
                if (!checkpoint.isFile()) continue;
                var input = java.nio.file.Files.readAttributes(checkpoint.toPath(),
                        java.nio.file.attribute.BasicFileAttributes.class);
                retained.append(':').append(operation.declarationId()).append(':')
                        .append(input.size()).append(':').append(input.lastModifiedTime());
            }
        }
        return DomainSave.signature(model) + ":" + attributes.size() + ":"
                + attributes.lastModifiedTime() + ":" + ManualCuration.buildInputsDigest(snapshot) + retained;
    }
}
