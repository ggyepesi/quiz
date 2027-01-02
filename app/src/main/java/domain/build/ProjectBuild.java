package domain.build;

import domain.persistence.ProjectSaveGuard;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dataset.DomainStorage;
import domain.datasource.graph.GraphDiscoveryState;
import domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation;
import process.ProcessContext;
import process.ProcessOutcome;
import process.ProcessStatus;
import domain.build.CompiledPipelineRun;
import domain.build.DomainSave;
import domain.build.GenerateDomainProcess;
import domain.build.GenerationExecutionSettings;
import domain.build.GenerationRun;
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
import domain.runtime.BuiltGroupMembership;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.GenerationLog;
import domain.runtime.RankedLookupRecovery;
import wikidata.explore.query.logical.StepGenerationLog;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.PopulationSelection;
import domain.config.LinkPopulationBound;
import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.MaterializedPopulationStore;
import domain.compile.transform.ReferencedClassMembers;
import domain.compile.transform.TransformationExecution;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import work.CancellationToken;
import objectview.Viewable;
import work.QueryContext;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Runs a project's saved build without a window (directive 23): the thin coordinator over
 * the elementary operations. It holds no generation, graph or persistence semantics of its
 * own; each step is the same operation the desktop runs.
 *
 * <p>Every build executes the configured steps in order, including configured dependency
 * builds. Previous snapshots remain available as explicit inputs to builds without an
 * earlier Generate, and as saved evidence for reviews and save guards.
 */
public final class ProjectBuild {

    private ProjectBuild() { }

    static final String RANK_LINKED_CANDIDATES = "Rank linked candidates";

    /** One output's state, as the design names them. RUNNING is never stored. */
    public enum State { READY, CURRENT, AWAITING_DECISION, FAILED, INCOMPLETE }

    /** What became of a step in a run. */
    public enum Action { RAN, STOPPED, NOT_REACHED }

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

        public boolean runs() { return state == State.READY; }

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
    public record Done(Step planned, Action action, String detail,
                       List<ProjectSave.Warning> saveWarnings) {
        public Done {
            saveWarnings = List.copyOf(saveWarnings);
        }

        public Done(Step planned, Action action, String detail) {
            this(planned, action, detail, List.of());
        }
    }

    /** What a build did: each step, the build's outcome, the files written, and where its
     *  manifest is. */
    public record Report(List<Done> steps, State outcome, List<String> files, File manifest) { }

    @FunctionalInterface
    public interface SaveReview {
        boolean saveResult(String projectName, List<ProjectSave.Warning> warnings) throws Exception;
    }

    /** Structured build progress shared by the desktop pipeline and any later headless
     * observer. The coordinator emits these events from the same steps it records in the
     * manifest; observers never reconstruct build state from log text. */
    public interface Observer {
        Observer NONE = new Observer() { };

        default void planned(String projectName, List<Step> steps) { }
        default void started(String projectName, Step step, String progress) { }
        default void finished(String projectName, Done step, State projectState) { }
        default void rankingStarted(String projectName, BuildOperation next) { }
        default void rankingFinished(String projectName, BuildOperation next, String incompleteReason) { }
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

    /** Inspect retained evidence in the saved project. A fresh Build evaluates its own inputs. */
    public static List<MembershipBuild.Inspection> inspectMembership(GeneratedProjectModel model,
            DomainStorage storage, ManualCuration curation, QueryContext context) throws Exception {
        return membershipReview(model, storage, curation, context).claims();
    }

    public record MembershipReview(List<MembershipBuild.Inspection> claims,
                                   List<TemplateGroupSnapshot> groupLists, List<ReviewChoice> choices,
                                   Map<String, Map<Identity, Viewable>> loadedMembers,
                                   List<RelationChoices.Choice> relationChoices) {
        public Map<Identity, Viewable> members(String templateId) {
            return loadedMembers.getOrDefault(templateId, Map.of());
        }
    }

    public static MembershipReview membershipReview(GeneratedProjectModel model, DomainStorage storage,
            ManualCuration curation, QueryContext context) throws Exception {
        File snapshot = storage.snapshotFile(model.name());
        if (!snapshot.isFile()) return new MembershipReview(List.of(), List.of(), List.of(), Map.of(), List.of());
        var saved = ProjectLoad.read(snapshot);
        var projection = ProjectLoad.project(model, storage, snapshot, saved);
        curation.projectClasses(domain.config.ConstructInventory.of(model), storage.savedInventory(model.name()));
        var groups = projection.templateGroups();
        var reviews = groups == null ? List.<TemplateGroupSnapshot>of() : groups.stream()
                .filter(group -> !group.reviewEntries().isEmpty() && model.findGroupTemplate(group.templateId()) != null)
                .toList();
        var objects = projection.objects();
        Map<String, Map<Identity, Viewable>> loadedMembers = new LinkedHashMap<>();
        for (var group : reviews) {
            var template = model.findGroupTemplate(group.templateId());
            loadedMembers.put(group.templateId(), TemplateGroupSnapshot.reviewMembers(model, template, saved.memberRoots()));
        }
        return new MembershipReview(MembershipBuild.inspect(model, objects, objects, curation, context), reviews,
                curation.membershipReviewChoices(), loadedMembers,
                RelationChoices.awaiting(model, saved.objects(), curation));
    }

    public static boolean hasMembershipReview(GeneratedProjectModel model) {
        return MembershipBuild.configured(model)
                || model.groupTemplates().stream().anyMatch(template -> template.groupSource() != null)
                || RelationChoices.possible(model);
    }

    public record TableReviewRow(domain.provenance.TableRowEvidence evidence,
            List<WikidataDynamicObject> endpoints, domain.curation.TableRecordCuration.Decision decision) { }

    public static boolean hasTableRowReview(GeneratedProjectModel model) {
        return domain.config.FieldSourceBindings.collect(model).stream().anyMatch(binding ->
                domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.readsReferences(binding)
                        && !binding.recipe().parameter(
                                domain.datasource.wikipedia.WikipediaTableReferenceFieldOperation.RECORD_TABLES).isBlank());
    }

    /** Inspect acquired row evidence and resolve the choices against the saved cards, offline. */
    public static List<TableReviewRow> tableRowReview(GeneratedProjectModel model, DomainStorage storage,
            ManualCuration curation) throws Exception {
        File snapshot = storage.snapshotFile(model.name());
        if (!snapshot.isFile()) return List.of();
        var pool = ProjectLoad.project(model, storage, snapshot).objects();
        var context = TableRowDecisions.context(model, pool);
        var decisions = curation.tableRecords().decisions().stream().collect(java.util.stream.Collectors.toMap(
                domain.curation.TableRecordCuration.Decision::site, java.util.function.Function.identity()));
        var rows = new ArrayList<TableReviewRow>();
        for (var declaration : TableRowDecisions.declarations(context)) {
            var endpoints = List.copyOf(WikipediaTableReferenceFieldAcquisition.loadedCards(
                    context, declaration.map().linkedClass()).values());
            for (var evidence : TableRowDecisions.rows(declaration)) {
                var decision = decisions.get(evidence.site());
                rows.add(new TableReviewRow(evidence, endpoints,
                        decision != null && decision.matches(evidence) ? decision : null));
            }
        }
        return List.copyOf(rows);
    }

    /** The saved state a build starts from: the snapshot read onto the current model, and
     *  the graph results restored beside it. */
    private record Saved(ProjectLoad.Projection projection, GraphResults results,
                         String finalGenerateId, List<ReviewedInput> admissions) {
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
            return new Saved(projection, results, finalGenerateId, admissions);
        }

        List<ReviewedInput> admissionsFor(BuildOperation operation) {
            return operation.declarationId().equals(finalGenerateId) ? admissions : List.of();
        }

        List<domain.runtime.WikidataDynamicObject> objects() {
            return projection == null ? List.of() : projection.objects();
        }
    }

    /** The ordered phases for both progress display and execution, without reading saved instances. */
    static List<BuildOperation> plannedOperations(GeneratedProjectModel model) {
        if (!GeneratedGroups.configured(model)) return model.buildOperations();
        List<BuildOperation> operations = new ArrayList<>();
        for (BuildOperation operation : model.buildOperations()) {
            if (operation.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT) {
                operations.add(BuildOperation.fillGeneratedGroupsBefore(operation));
            }
            operations.add(operation);
        }
        return List.copyOf(operations);
    }

    static String describeOperation(GeneratedProjectModel model, BuildOperation operation) {
        String description = operation.describe(model);
        if (operation.kind() != BuildOperation.Kind.FILL_GENERATED_GROUPS) return description;
        var lists = model.groupTemplates().stream().filter(template -> template.groupSource() != null)
                .map(template -> template.name() + " from Wikipedia").toList();
        return lists.isEmpty() ? description : description + " — " + String.join(", ", lists);
    }

    private static List<Step> plan(GeneratedProjectModel model, DomainStorage storage,
                                   Saved saved) {
        return plan(model, storage, saved, new java.util.LinkedHashSet<>());
    }

    private static List<Step> plan(GeneratedProjectModel model, DomainStorage storage,
                                   Saved saved, java.util.Set<String> planning) {
        Objects.requireNonNull(model, "model");
        planning.add(model.name());
        try {
            List<Step> steps = new ArrayList<>();
            var graphsRun = new java.util.HashSet<String>();
            var graphsApplied = new java.util.HashSet<String>();
            Map<String, String> misordered = orderProblems(model);
            boolean hasInstances = saved.projection() != null;
            boolean generated = false;
            for (BuildOperation operation : plannedOperations(model)) {
                String description = describeOperation(model, operation);
                String problem = misordered.get(operation.declarationId());
                Step step = problem == null
                        ? planStep(operation, description, model, storage, saved, planning,
                                graphsRun, hasInstances, generated, graphsApplied)
                        : new Step(operation, description, State.FAILED, List.of(problem));
                steps.add(new Step(operation, description, step.state(), step.because(),
                        saved.admissionsFor(operation)));
                if (operation.kind() == BuildOperation.Kind.GENERATE_PROJECT) {
                    hasInstances = true;
                    generated = true;
                    graphsApplied.clear();
                } else if (operation.kind() == BuildOperation.Kind.RUN_GRAPH_CONSTRAINT) {
                    graphsRun.add(operation.targetDeclarationId());
                    graphsApplied.remove(operation.targetDeclarationId());
                } else if (operation.kind() == BuildOperation.Kind.APPLY_GRAPH_DECISIONS) {
                    graphsApplied.add(operation.targetDeclarationId());
                }
            }
            if (!steps.isEmpty()) {
                var problems = new ArrayList<>(LinkPopulationBound.unavailable(model));
                problems.addAll(WikipediaBuildLinks.unboundFields(model));
                if (!problems.isEmpty()) {
                    var first = steps.getFirst();
                    steps.set(0, new Step(first.operation(), first.description(), State.INCOMPLETE, problems));
                }
            }
            return List.copyOf(steps);
        } finally {
            planning.remove(model.name());
        }
    }

    private static boolean mutatesRun(BuildOperation operation) {
        return operation.kind() == BuildOperation.Kind.APPLY_GRAPH_DECISIONS
                || operation.kind() == BuildOperation.Kind.LOAD_GRAPH_ADDITIONS
                || operation.kind() == BuildOperation.Kind.RUN_TRANSFORMATION
                || operation.kind() == BuildOperation.Kind.FILL_GENERATED_GROUPS;
    }

    /** Place link work before the first Save or Publish of each working run. */
    static List<Step> wikipediaLinkSteps(GeneratedProjectModel model, List<Step> plan) {
        if (!orderProblems(model).isEmpty()) return List.of();
        var ready = plan.stream().takeWhile(Step::runs).toList();
        var placements = linkPreparationOperations(ready.stream().map(Step::operation).toList());
        return ready.stream().filter(step -> placements.contains(step.operation())).toList();
    }

    static List<BuildOperation> linkPreparationOperations(List<BuildOperation> operations) {
        var placements = new ArrayList<BuildOperation>();
        boolean pending = true;
        for (BuildOperation operation : operations) {
            if (operation.kind() == BuildOperation.Kind.GENERATE_PROJECT || mutatesRun(operation)) {
                pending = true;
            } else if (pending && (operation.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT
                    || operation.kind() == BuildOperation.Kind.PUBLISH_POPULATION)) {
                placements.add(operation);
                pending = false;
            }
        }
        return List.copyOf(placements);
    }

    static String rankingPhaseId(BuildOperation operation) {
        return operation.declarationId() + ":rank-linked";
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
                case BUILD_DEPENDENCY, FILL_GENERATED_GROUPS -> { }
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

    /** Checks inputs and declarations. A previous output never makes a step optional. */
    private static Step planStep(BuildOperation operation, String description,
            GeneratedProjectModel model, DomainStorage storage, Saved saved,
            java.util.Set<String> planning, java.util.Set<String> graphsRun, boolean hasInstances,
            boolean generated, java.util.Set<String> graphsApplied) {
        GeneratedClassModel target = operation.target(model);
        String problem = switch (operation.kind()) {
            case BUILD_DEPENDENCY -> dependencyProblem(operation.targetProjectName(), storage, planning);
            case RUN_TRANSFORMATION -> target == null || !target.materializedByTransformation()
                    || target.transformationSource() == null
                    ? "the project no longer declares that materialized class"
                    : requiresInstances(hasInstances);
            case PUBLISH_POPULATION -> !(operation.selectionTarget(model) instanceof PopulationSelection population)
                    || population.isImported() || !population.publishesInstances(model)
                    ? "the population is not configured for publication" : requiresInstances(hasInstances);
            case RUN_GRAPH_CONSTRAINT -> target == null || target.graphSource() == null
                    ? "the project no longer declares that graph" : requiresInstances(hasInstances);
            case LOAD_GRAPH_ADDITIONS -> {
                if (target == null || GraphResults.populationOperation(target.graphSource()) != PopulationOperation.ADD) {
                    yield "choose a graph configured to add instances";
                }
                if (!generated || !graphsApplied.contains(target.declarationId())) {
                    yield "put Generate project and Apply graph decisions for " + target.className()
                            + " before this step";
                }
                yield null;
            }
            case APPLY_GRAPH_DECISIONS -> {
                if (target == null || target.graphSource() == null) yield "the project no longer declares that graph";
                if (!hasInstances) yield requiresInstances(false);
                if (graphsRun.contains(target.declarationId())) yield null;
                var result = saved.results().of(target);
                yield result != null && GraphResults.matchesConfiguration(model, target, result)
                        ? null : "no matching saved result of " + target.className() + "; run that graph first";
            }
            case FILL_GENERATED_GROUPS -> requiresInstances(hasInstances);
            case GENERATE_PROJECT, SAVE_PROJECT_RESULT -> null;
        };
        return problem == null ? new Step(operation, description, State.READY, List.of())
                : new Step(operation, description, State.FAILED, List.of(problem));
    }

    private static String requiresInstances(boolean hasInstances) {
        return hasInstances ? null : "no saved instances are available; put Generate project before this step";
    }

    private static String dependencyProblem(String name, DomainStorage storage, java.util.Set<String> planning) {
        File file = storage.modelFileOf(name);
        if (!file.isFile()) return "model file is missing: " + file.getPath();
        try {
            var model = new GeneratedProjectModelStore().load(file);
            if (planning.contains(model.name())) {
                return "build dependency cycle: " + String.join(" -> ", planning) + " -> " + model.name();
            }
            return plan(model, storage, Saved.read(model, storage, ignored -> { }), planning).stream()
                    .filter(step -> step.state() == State.FAILED)
                    .findFirst().map(step -> model.name() + ": " + step.explain()).orElse(null);
        } catch (Exception unreadable) {
            return "cannot inspect " + name + ": " + unreadable.getMessage();
        }
    }

    /**
     * Builds {@code model}: plans, then runs each configured step in order.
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
        return run(model, storage, context, log, observer, guard, false);
    }

    static Report run(GeneratedProjectModel model, DomainStorage storage,
                      QueryContext context, Consumer<String> log,
                      Observer observer, ProjectSaveGuard guard, boolean retryLookups) throws Exception {
        return run(model, storage, context, log, new java.util.LinkedHashSet<>(),
                observer == null ? Observer.NONE : observer,
                guard == null ? ProjectSaveGuard.capture(storage, model.name()) : guard, retryLookups);
    }

    public static boolean canRetryLookups(GeneratedProjectModel model, DomainStorage storage) {
        return retryLookupCounts(model, storage).isPresent();
    }

    public static Optional<RankedLookupRecovery.RetryCounts> retryLookupCounts(
            GeneratedProjectModel model, DomainStorage storage) {
        File file = storage.buildLookupRecoveryFile(model.name());
        if (!file.isFile()) return Optional.empty();
        try {
            return RankedLookupRecovery.retryCounts(file, lookupFingerprint(model));
        } catch (Exception invalidModel) {
            return Optional.empty();
        }
    }

    public static boolean hasRankedLookupRecovery(GeneratedProjectModel model) {
        return model.classes().stream()
                .flatMap(clazz -> clazz.fields().stream())
                .anyMatch(field -> field.mapping().includeRelatedSubclasses()
                        && !field.mapping().relatedRanking().isEmpty());
    }

    static String lookupFingerprint(GeneratedProjectModel model) throws Exception {
        String configuration = new GeneratedProjectModelStore().toJson(model.copy());
        byte[] bytes = (DomainSave.signature(model) + "\n" + configuration).getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Report run(GeneratedProjectModel model, DomainStorage storage,
                             QueryContext context, Consumer<String> log,
                             java.util.Set<String> building, Observer observer,
                             ProjectSaveGuard guard, boolean retryLookups) throws Exception {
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
        List<Step> plan = plan(model, storage, saved);
        File checkpoint = storage.buildLookupRecoveryFile(model.name());
        var recovery = (retryLookups || hasRankedLookupRecovery(model) && plan.stream().allMatch(Step::runs))
                ? ProjectSaveGuard.exclusive(storage, () -> {
                    guard.check();
                    return RankedLookupRecovery.start(checkpoint, lookupFingerprint(model), retryLookups);
                }) : null;
        boolean current = false;
        try {
            Report report = runPlan(model, storage, context, say, building, observer, guard,
                    snapshot, saved, plan, recovery);
            current = report.outcome() == State.CURRENT;
            return report;
        } finally {
            building.remove(model.name());
            if (recovery != null) {
                String summary = recovery.summary();
                if (!summary.isEmpty()) say.accept(summary);
                boolean complete = current;
                boolean interrupted = Thread.interrupted();
                try {
                    ProjectSaveGuard.exclusive(storage, () -> {
                        recovery.finish(complete);
                        return null;
                    });
                } catch (IOException | ProjectSaveGuard.Conflict cannotSave) {
                    say.accept("Could not save lookup recovery in " + checkpoint.getPath() + ": " + cannotSave.getMessage());
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static QueryContext lookupStep(QueryContext context, RankedLookupRecovery recovery, String id) {
        return recovery == null ? context : context.with(RankedLookupRecovery.Step.class, recovery.step(id));
    }

    private static Report runPlan(GeneratedProjectModel model, DomainStorage storage, QueryContext context,
            Consumer<String> say, java.util.Set<String> building, Observer observer, ProjectSaveGuard guard,
            File snapshot, Saved saved, List<Step> plan, RankedLookupRecovery recovery) throws Exception {
        GraphResults results = saved.results();
        GraphDiscoveryState ledger = saved.projection() == null ? GraphDiscoveryState.EMPTY
                : saved.projection().graphDiscovery();

        observer.planned(model.name(), plan);
        plan.forEach(step -> say.accept("Plan: " + step.explain()));
        List<Done> done = new ArrayList<>();
        List<String> files = new ArrayList<>();
        Map<String, ProjectSave.Publication> publications = new LinkedHashMap<>();
        var wikipediaLinks = WikipediaBuildLinks.configured(model);
        boolean membership = MembershipBuild.configured(model);
        boolean linkBounds = LinkPopulationBound.configured(model);
        boolean rankedLinks = RankedRelatedFields.configured(model);
        var linkSteps = wikipediaLinks.isEmpty() && !membership && !linkBounds && !rankedLinks
                ? List.<Step>of() : wikipediaLinkSteps(model, plan);
        GenerationRun run = null;
        var buildCandidates = new PopulationSourceExecution.BuildCandidates();
        var groupMembership = new BuiltGroupMembership(model, say);
        // A plan with a missing input or invalid order must not start any acquisition.
        State outcome = plan.stream().filter(step -> !step.runs())
                .map(Step::state).findFirst().orElse(State.CURRENT);
        for (int index = 0; index < plan.size(); index++) {
            Step step = plan.get(index);
            if (step.state() == outcome && !step.runs()) {
                record(done, new Done(step, Action.STOPPED,
                        String.join("; ", step.because())), outcome, observer, model.name());
                continue;
            }
            if (outcome != State.CURRENT) {
                record(done, new Done(step, Action.NOT_REACHED,
                        "the build stopped before it"), outcome, observer, model.name());
                continue;
            }
            BuildOperation operation = step.operation();
            String progress = "Step " + (index + 1) + " of " + plan.size() + " — " + step.description();
            boolean prepareLinks = linkSteps.contains(step);
            boolean rankBeforeStep = prepareLinks && rankedLinks;
            if (rankBeforeStep) {
                say.accept("Prepare links before " + step.description());
            } else {
                say.accept(progress);
                observer.started(model.name(), step, progress);
            }
            if (prepareLinks) {
                run = run != null ? run : loaded(model, storage, snapshot, say);
                var curation = domain.curation.ManualCuration.forSnapshot(snapshot, guard);
                curation.projectClasses(domain.config.ConstructInventory.of(model),
                        storage.savedInventory(model.name()));
                if (linkBounds) {
                    int removed = EntityFieldTypeConstraints.applyLinkPopulationBounds(model, run.dynamicObjects());
                    if (removed > 0) say.accept("Set aside " + removed + " links outside their published populations.");
                }
                if (!wikipediaLinks.isEmpty()) {
                    WikipediaBuildLinks.Result linked;
                    var records = new ArrayList<>(run.dynamicObjects());
                    try {
                        linked = WikipediaBuildLinks.apply(model, wikipediaLinks,
                            records, curation, context.with(DomainStorage.class, storage), say,
                            file -> { if (!files.contains(file)) files.add(file); }, groupMembership);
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
                    run = run.withDynamicObjects(records);
                }
                if (rankedLinks) {
                    var records = run.dynamicObjects();
                    observer.rankingStarted(model.name(), operation);
                    try {
                        var lookupContext = lookupStep(context, recovery, rankingPhaseId(operation));
                        lookupContext.step(RANK_LINKED_CANDIDATES, "Wikidata SPARQL", "", Map.of(), logStep -> {
                            RankedRelatedFields.apply(model, records, lookupContext, StepGenerationLog.of(lookupContext, logStep));
                            return null;
                        });
                    } catch (batch.BatchExecutor.BatchFailedException failure) {
                        context.cancellation().throwIfCancelled();
                        outcome = State.INCOMPLETE;
                        String detail = "Could not finish ranking linked candidates. " + failure.getMessage();
                        say.accept(detail);
                        observer.rankingFinished(model.name(), operation, detail);
                        record(done, new Done(step, Action.STOPPED, detail), outcome, observer, model.name());
                        continue;
                    }
                    observer.rankingFinished(model.name(), operation, "");
                }
                if (membership) {
                    var decided = MembershipBuild.apply(model, run.dynamicObjects(), saved.objects(), curation, context, say,
                            file -> { if (!files.contains(file)) files.add(file); }, groupMembership);
                    say.accept(decided.message());
                    if (decided.state() != State.CURRENT) {
                        outcome = decided.state();
                        record(done, new Done(step, Action.STOPPED, decided.message()), outcome, observer, model.name());
                        continue;
                    }
                }
                // The link steps above can remove the only link that made an instance a
                // member of a referenced-only class; it then leaves with that link.
                var records = new ArrayList<>(run.dynamicObjects());
                Map<String, Set<String>> admitted = new LinkedHashMap<>();
                results.pendingPopulationAdditions(List.of()).forEach(
                        (type, qids) -> admitted.put(type, new LinkedHashSet<>(qids)));
                acquisitionIdentities(saved.admissions()).forEach(
                        (type, qids) -> admitted.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).addAll(qids));
                // A template group's members are linked from the group, not from a field.
                var groupMembers = groupMembership.members();
                for (var record : records) {
                    if (record == null || !groupMembers.contains(TemplateGroupSnapshot.InstanceRef.of(model, record))) continue;
                    record.directClassNames().forEach(type ->
                            admitted.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).add(record.qid()));
                }
                // A curated reference is a link the next load replays onto these instances.
                for (var correction : curation.corrections()) {
                    if (correction.referenceType() == null || correction.referenceType().isBlank()
                            || correction.effectivePolicy() == domain.curation.CorrectionPolicy.REMOVE_FROM_COLLECTION) continue;
                    var curated = admitted.computeIfAbsent(correction.referenceType(), ignored -> new LinkedHashSet<>());
                    if (correction.value() instanceof java.util.Collection<?> values) {
                        values.forEach(id -> { if (id instanceof String qid) curated.add(qid); });
                    } else if (!correction.referenceIdentifier().isBlank()) {
                        curated.add(correction.referenceIdentifier());
                    }
                }
                var unreached = ReferencedClassMembers.retainReachable(model, records, admitted);
                if (!unreached.isEmpty()) {
                    say.accept("Removed " + unreached.size() + " referenced-only instance(s) that no link reaches any more: "
                            + unreached.stream().map(value -> value.getDisplayName() + " (" + value.qid() + ")")
                                    .collect(Collectors.joining(", ")) + ".");
                    run = run.withDynamicObjects(records);
                }
            }
            if (rankBeforeStep) {
                say.accept(progress);
                observer.started(model.name(), step, progress);
            }
            switch (operation.kind()) {
                case BUILD_DEPENDENCY -> {
                    File dependency = storage.modelFileOf(operation.targetProjectName());
                    var upstreamGuard = ProjectSaveGuard.capture(
                            storage, operation.targetProjectName(), dependency);
                    GeneratedProjectModel upstream =
                            new GeneratedProjectModelStore().load(dependency);
                    Report built = run(upstream, storage, context, say, building, observer,
                            upstreamGuard, false);
                    files.addAll(built.files());
                    if (built.outcome() != State.CURRENT) {
                        outcome = built.outcome();
                        record(done, new Done(step, Action.STOPPED, upstream.name()
                                + " build ended " + built.outcome()), outcome,
                                observer, model.name());
                        continue;
                    }
                    record(done, new Done(step, Action.RAN, upstream.name()
                            + " completed; manifest " + built.manifest().getPath()), outcome,
                            observer, model.name());
                }
                case GENERATE_PROJECT -> {
                    var additions = orderedIdentities(acquisitionsOf(model, results, operation));
                    var reviewed = step.reviewedAdmissions();
                    var publicationsRead = ImportedMaterializedPopulationInputs.fingerprints(model, storage);
                    String lookupKey = operation.declarationId() + ":" + publicationsRead + ":" + additions;
                    if (!reviewed.isEmpty()) lookupKey += ":reviewed=" + reviewed;
                    var lookupContext = lookupStep(context, recovery, lookupKey);
                    var generated = generate(PipelineRequest.generateDomain(model.copy(), additions, reviewed),
                            lookupContext.with(DomainStorage.class, storage)
                                    .with(PopulationSourceExecution.BuildCandidates.class, buildCandidates));
                    if (generated.status() != ProcessStatus.SUCCEEDED
                            || generated.result() == null) {
                        GenerationRuns.handOver(generated.result(), null);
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
                            reviewed, generated.result().dynamicObjects());
                    if (!missingAdmissions.isEmpty()) {
                        generated.result().runtime().close();
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED, "Generate did not acquire these "
                                + "reviewed admissions: " + String.join(", ", missingAdmissions)
                                + ". The last complete output was not replaced."), outcome, observer, model.name());
                        continue;
                    }
                    attachCitations(step.reviewedInputs(), generated.result().dynamicObjects());
                    run = replace(run, generated.result());
                    groupMembership.clear();
                    ledger = GenerationRuns.ledgerAfter(ledger, run);
                    String awaitingChoice = RelationChoices.summary(model, run.dynamicObjects(),
                            domain.curation.ManualCuration.forSnapshot(snapshot, guard));
                    record(done, new Done(step, Action.RAN,
                            run.dynamicObjects().size() + " objects generated"
                                    + (awaitingChoice.isEmpty() ? "" : ". " + awaitingChoice)), outcome,
                            observer, model.name());
                }
                case RUN_TRANSFORMATION -> {
                    run = run != null ? run : loaded(model, storage, snapshot, say);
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
                    run = run != null ? run : loaded(model, storage, snapshot, say);
                    List<domain.runtime.WikidataDynamicObject> published =
                            PublishedPopulationMembers.select(population, run.dynamicObjects(),
                                    GenerationLog.of(say));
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
                    run = run != null ? run : loaded(model, storage, snapshot, say);
                    GeneratedClassModel graph = operation.target(model);
                    GeneratedProjectModel copy = model.copy();
                    ConfiguredGraphDiscoveryQuery.Result result = new ConfiguredGraphDiscoveryQuery(
                            copy, copy.findClass(graph.className()), run.graphInputs(graph))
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
                    run = run != null ? run : loaded(model, storage, snapshot, say);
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
                            && !laterStepAcquires(model, results, operation, graph)) {
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED,
                                success.message(model.isModel())
                                        + " Build stopped INCOMPLETE: no later Generate project or "
                                        + "Load missing graph instances step will acquire the " + success.ungenerated()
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
                case LOAD_GRAPH_ADDITIONS -> {
                    GeneratedClassModel graph = operation.target(model);
                    var applied = results.of(graph);
                    Map<String, List<String>> missing = GraphResults.pendingPopulationAcquisitions(
                            model, List.of(applied), run.dynamicObjects());
                    if (missing.isEmpty()) {
                        record(done, new Done(step, Action.RAN,
                                "All accepted instances are already loaded"), outcome, observer, model.name());
                        continue;
                    }
                    var lookupContext = lookupStep(context, recovery, operation.declarationId() + ":" + missing);
                    var acquired = loadIdentities(model, missing, lookupContext.with(DomainStorage.class, storage));
                    try {
                        if (acquired.status() != ProcessStatus.SUCCEEDED || acquired.result() == null) {
                            outcome = acquired.status() == ProcessStatus.PARTIAL
                                    ? State.INCOMPLETE : State.FAILED;
                            String detail = acquired.error() == null
                                    ? acquired.summary() : acquired.error().getMessage();
                            record(done, new Done(step, Action.STOPPED, detail),
                                    outcome, observer, model.name());
                            continue;
                        }
                        var finished = (GraphApplication.Applied) GraphApplication.apply(
                                applied, model, run, acquired.result(), GenerationLog.of(say));
                        if (finished.ungenerated() > 0) {
                            finished.run().runtime().close();
                            outcome = State.INCOMPLETE;
                            record(done, new Done(step, Action.STOPPED, finished.ungenerated()
                                    + " accepted instances could not be loaded. Build stopped before saving."),
                                    outcome, observer, model.name());
                            continue;
                        }
                        run = replace(run, finished.run());
                        ledger = GenerationRuns.ledgerAfter(ledger, run);
                        record(done, new Done(step, Action.RAN,
                                finished.addedMembers() + " missing " + finished.outputClass() + " instances loaded"),
                                outcome, observer, model.name());
                    } finally {
                        if (acquired.result() != null) acquired.result().runtime().close();
                    }
                }
                case FILL_GENERATED_GROUPS -> {
                    run = run != null ? run : loaded(model, storage, snapshot, say);
                    GeneratedGroups.Result filled;
                    try {
                        filled = GeneratedGroups.apply(model, run, context, say, groupMembership,
                                saved.projection() == null ? List.of() : saved.projection().templateGroups(),
                                snapshot, ManualCuration.forSnapshot(snapshot, guard));
                    } catch (java.io.IOException | IllegalStateException
                             | batch.BatchExecutor.BatchFailedException failure) {
                        context.cancellation().throwIfCancelled();
                        outcome = State.INCOMPLETE;
                        record(done, new Done(step, Action.STOPPED,
                                "Could not fill generated groups: " + failure.getMessage()),
                                outcome, observer, model.name());
                        continue;
                    }
                    run = replace(run, filled.run());
                    record(done, new Done(step, Action.RAN, filled.summary()), outcome,
                            observer, model.name());
                }
                case SAVE_PROJECT_RESULT -> {
                    // Rebuild the group graph from this run's inputs and membership decisions.
                    ProjectSave save = ProjectSave.plan(new ProjectSave.Input(model,
                            run == null ? null : new ProjectSave.Run(run.dynamicObjects(),
                                    run.loadedDeclarations(),
                                    run.selfReferenceAudit().ledger(), run.modelSnapshot(),
                                    run.generatedFromSignature(), null),
                            ledger, results.all(), List.copyOf(publications.values()), List.of(), groupMembership),
                            storage, guard);
                    List<ProjectSave.Warning> warnings = save.warnings();
                    String reasons = warnings.stream().map(ProjectSave.Warning::message)
                            .collect(Collectors.joining(" "));
                    if (!warnings.isEmpty()) {
                        boolean stale = warnings.stream().anyMatch(warning ->
                                warning.kind() == ProjectSave.Warning.Kind.STALE_INSTANCES);
                        SaveReview review = context.optional(SaveReview.class);
                        if (stale || review == null || !review.saveResult(model.name(), warnings)) {
                            outcome = stale ? State.FAILED
                                    : review == null ? State.AWAITING_DECISION : State.INCOMPLETE;
                            String detail = switch (outcome) {
                                case FAILED -> "Saving would use instances from an older configuration. ";
                                case AWAITING_DECISION -> "Review which classes would lose their saved instances. ";
                                default -> "Kept the previously saved instances. ";
                            };
                            record(done, new Done(step, Action.STOPPED, detail + reasons, warnings),
                                    outcome, observer, model.name());
                            continue;
                        }
                    }
                    if (context.cancellation() != null) context.cancellation().throwIfCancelled();
                    ProjectSave.Result written = save.write();
                    publications.clear();
                    files.addAll(written.report());
                    record(done, new Done(step, Action.RAN,
                            written.instancesWritten() + " instances saved"
                                    + (reasons.isEmpty() ? "" : ". " + reasons), warnings), outcome,
                            observer, model.name());
                }
                default -> throw new IllegalStateException("Unknown operation " + operation.kind());
            }
        }
        if (run != null && run.runtime() != null) run.runtime().close();
        File manifest = writeManifest(storage, model, done, outcome, files);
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
     * way, and each build's output depended on the build before it (#423, #424).
     *
     * The supplemental identities the Generate {@code generate} requests: every accepted
     * identity of the results it acquires, keyed by the class that acquires them. Nothing
     * is subtracted for an earlier pool: Generate replaces the run, so what it produces
     * depends only on the model and this request.
     */
    static Map<String, List<String>> acquisitionsOf(
            GeneratedProjectModel model, GraphResults results, BuildOperation generate) {
        return GraphResults.pendingPopulationAcquisitions(model,
                resultsAcquiredBy(model, results, generate), List.of());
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
            String origin;
            if (admission.citedOutsideTheModel()) {
                origin = admission.citedPage();
            } else {
                var owner = admission.site().owner();
                var ownerClass = model.findClassById(owner.declaration());
                origin = instanceLabel(objects, ownerClass == null ? "" : ownerClass.className(), owner.id());
            }
            resolved.add(new ReviewedInput(target.className(),
                    instanceLabel(objects, target.className(), member.id()), origin, admission));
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
        return orderedIdentities(ids);
    }

    private static Map<String, List<String>> orderedIdentities(Map<String, List<String>> ids) {
        Map<String, List<String>> ordered = new java.util.TreeMap<>();
        ids.forEach((type, values) -> ordered.put(type, values.stream().distinct().sorted().toList()));
        return ordered;
    }

    /**
     * A member nominated by a cited page outside the model has no group to carry that
     * evidence, so its own card keeps the citation. Admissions from a modelled group keep
     * their evidence on that group's membership instead.
     */
    static void attachCitations(List<ReviewedInput> inputs, List<WikidataDynamicObject> generated) {
        for (var input : inputs) {
            var admission = input.admission();
            if (!admission.citedOutsideTheModel()) continue;
            generated.stream().filter(value -> admission.member().id().equals(value.qid())
                            && value.directClassNames().contains(input.className()))
                    .forEach(value -> value.addPopulationSources(List.of(admission.citation())));
        }
    }

    /** A successful provider response is not enough if it omits an admitted typed entity. */
    static List<String> missingReviewedAdmissions(Map<String, List<String>> admissions,
            List<WikidataDynamicObject> generated) {
        return admissions.entrySet().stream().flatMap(entry -> entry.getValue().stream()
                .filter(id -> generated.stream().noneMatch(value -> id.equals(value.qid())
                        && value.directClassNames().contains(entry.getKey())))
                .map(id -> entry.getKey() + " " + id)).sorted().toList();
    }

    /** Whether a later step will acquire this just-applied graph result. */
    static boolean laterStepAcquires(
            GeneratedProjectModel model, GraphResults results,
            BuildOperation apply, GeneratedClassModel graph) {
        if (model == null || results == null || apply == null || graph == null) return false;
        boolean afterApply = false;
        boolean runsAgain = false;
        for (BuildOperation operation : model.buildOperations()) {
            if (!afterApply) {
                afterApply = operation.declarationId().equals(apply.declarationId());
                continue;
            }
            if (operation.targetDeclarationId().equals(graph.declarationId())) {
                if (operation.kind() == BuildOperation.Kind.RUN_GRAPH_CONSTRAINT) runsAgain = true;
                if (operation.kind() == BuildOperation.Kind.LOAD_GRAPH_ADDITIONS && !runsAgain) return true;
            }
            if (operation.kind() != BuildOperation.Kind.GENERATE_PROJECT) continue;
            boolean acquired = resultsAcquiredBy(model, results, operation).stream()
                    .anyMatch(result -> graph.className().equals(result.type()));
            if (acquired) return true;
        }
        return false;
    }

    static ProcessOutcome<GenerationRun> loadIdentities(GeneratedProjectModel model,
            Map<String, List<String>> identities, QueryContext context) {
        return generate(PipelineRequest.loadIdentities(model.copy(), identities), context);
    }

    private static ProcessOutcome<GenerationRun> generate(PipelineRequest request, QueryContext context) {
        CancellationToken token = context.cancellation() == null ? new CancellationToken() : context.cancellation();
        return new GenerateDomainProcess(CompiledPipelineRun.compile(request),
                null, new GenerationExecutionSettings(), null)
                .execute(new ProcessContext(context, null, null, token, null));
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
                                        File snapshot, Consumer<String> say) throws Exception {
        if (!snapshot.isFile()) {
            throw new IllegalStateException("No instances to run on: " + snapshot.getPath()
                    + " does not exist. Put Generate project before this step.");
        }
        return ProjectLoad.load(model, storage, snapshot, say).run();
    }

    private static File writeManifest(DomainStorage storage, GeneratedProjectModel model,
                                      List<Done> done, State outcome, List<String> files) throws Exception {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("project", model.name());
        manifest.put("builtAt", java.time.LocalDateTime.now().withNano(0).toString());
        manifest.put("outcome", outcome.name());
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Done step : done) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("operation", step.planned().operation().declarationId());
            row.put("step", step.planned().description());
            row.put("state", step.planned().state().name());
            row.put("because", step.planned().because());
            row.put("action", step.action().name());
            row.put("detail", step.detail());
            steps.add(row);
        }
        manifest.put("steps", steps);
        manifest.put("files", files);
        File file = storage.buildManifestFile(model.name());
        if (file.getParentFile() != null) file.getParentFile().mkdirs();
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(file, manifest);
        return file;
    }

}
