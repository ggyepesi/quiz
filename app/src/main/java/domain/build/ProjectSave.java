package domain.build;

import dataset.DomainStorage;
import domain.datasource.graph.GraphDiscoveryState;
import domain.persistence.DatasetRegistry;
import domain.persistence.ProjectSaveGuard;
import domain.curation.ManualCuration;
import domain.curation.ReviewedAdmission;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.LoadedDeclaration;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataDynamicObjectJsonStore.GroupRootBinding;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
import domain.config.ConstructInventory;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.MembershipPattern;
import domain.config.PopulationSelection;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.rule.RuleTreeSerializer;
import domain.compile.transform.MaterializedPopulationStore;
import domain.compile.transform.SelfReferenceLedger;
import domain.transform.SavedGroupRoots;
import domain.transform.app.DomainCatalog;

import java.io.File;
import java.io.FileWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Saving a project, as an operation that runs without a UI (directive 23, the design's
 * SAVE_PROJECT_RESULT).
 *
 * <p>It lived inside the ModelBuilder frame's Save button, between the dialogs it fed:
 * which instances go to disk, which files are written, which are removed, and what each
 * write reports. None of it could run without the window. Now {@link #plan} answers every
 * question before anything is written — the exact files, the files removed, and the
 * warnings a caller must accept — and {@link #write} performs exactly that plan. A
 * desktop Save shows the plan and asks about the warnings; a headless build decides by
 * policy. Both write the same files the same way.
 *
 * <p>The construct manifest is written last, so it never claims a save that did not
 * finish.
 */
public final class ProjectSave {

    /**
     * Instances generated or loaded in this session, as held: the whole pool, the
     * fetched-declaration records, the self-reference ledger, and the model they were
     * stamped against. Absent when there are none, in which case the saved snapshot, if
     * any, is projected onto the current inventory and written again.
     */
    public record Run(List<WikidataDynamicObject> pool, List<LoadedDeclaration> loadedDeclarations,
                      SelfReferenceLedger selfReferences, GeneratedProjectModel producedBy,
                      String generatedFrom, List<TemplateGroupSnapshot> templateGroups) {
        public Run {
            pool = pool == null ? List.of() : List.copyOf(pool);
            loadedDeclarations = loadedDeclarations == null ? List.of() : loadedDeclarations;
            selfReferences = selfReferences == null ? SelfReferenceLedger.EMPTY : selfReferences;
            generatedFrom = generatedFrom == null ? "" : generatedFrom;
            templateGroups = templateGroups == null ? null : List.copyOf(templateGroups);
        }

        /** A run freshly generated from {@code producedBy}. */
        public Run(List<WikidataDynamicObject> pool, List<LoadedDeclaration> loadedDeclarations,
                   SelfReferenceLedger selfReferences, GeneratedProjectModel producedBy) {
            this(pool, loadedDeclarations, selfReferences, producedBy,
                    producedBy == null ? "" : DomainSave.signature(producedBy), null);
        }

        public Run(List<WikidataDynamicObject> pool, List<LoadedDeclaration> loadedDeclarations,
                   SelfReferenceLedger selfReferences, GeneratedProjectModel producedBy, String generatedFrom) {
            this(pool, loadedDeclarations, selfReferences, producedBy, generatedFrom, null);
        }

        /** The signature of the model the instances were generated from; blank when not
         *  known. {@code producedBy} is the model they are stamped against, which after a
         *  Load or an Enrich is not the same thing (#315). */
        String modelSignature() {
            return generatedFrom;
        }
    }

    /** A population publication prepared by the build and committed by this Save. */
    public record Publication(String selectionDeclarationId, String classDeclarationId,
                              List<WikidataDynamicObject> members,
                              String inputSnapshotSignature) {
        public Publication {
            selectionDeclarationId = selectionDeclarationId == null
                    ? "" : selectionDeclarationId.trim();
            classDeclarationId = classDeclarationId == null
                    ? "" : classDeclarationId.trim();
            members = members == null ? List.of() : List.copyOf(members);
            inputSnapshotSignature = inputSnapshotSignature == null
                    ? "" : inputSnapshotSignature;
        }
    }

    /** What to save: the model, this session's run (nullable), the graph ledger, every
     *  graph annotation set the project holds, and publications staged by this build. */
    public record Input(GeneratedProjectModel model, Run run, GraphDiscoveryState graphDiscovery,
                        List<GraphDiscoveryResultStore.Artifact> annotationSets,
                        List<Publication> publications, List<LoadedGroupRoot> editedGroups,
                        BuiltGroupMembership builtMembership) {
        public Input(GeneratedProjectModel model, Run run,
                     GraphDiscoveryState graphDiscovery,
                     List<GraphDiscoveryResultStore.Artifact> annotationSets) {
            this(model, run, graphDiscovery, annotationSets, List.of());
        }

        public Input(GeneratedProjectModel model, Run run, GraphDiscoveryState graphDiscovery,
                     List<GraphDiscoveryResultStore.Artifact> annotationSets,
                     List<Publication> publications) {
            this(model, run, graphDiscovery, annotationSets, publications, List.of());
        }

        public Input(GeneratedProjectModel model, Run run, GraphDiscoveryState graphDiscovery,
                     List<GraphDiscoveryResultStore.Artifact> annotationSets,
                     List<Publication> publications, List<LoadedGroupRoot> editedGroups) {
            this(model, run, graphDiscovery, annotationSets, publications, editedGroups, null);
        }

        public Input {
            Objects.requireNonNull(model, "A save needs the model it saves");
            graphDiscovery = graphDiscovery == null ? GraphDiscoveryState.EMPTY : graphDiscovery;
            annotationSets = annotationSets == null ? List.of() : List.copyOf(annotationSets);
            publications = publications == null ? List.of() : List.copyOf(publications);
            editedGroups = editedGroups == null ? List.of() : List.copyOf(editedGroups);
        }
    }

    /** Something the caller must accept before the plan is written. */
    public record Warning(Kind kind, String message) {
        public enum Kind { STALE_INSTANCES, TYPES_DROPPED }
    }

    /** What a completed write did, one line per file, and how many members it saved. */
    public record Result(List<String> report, int instancesWritten) { }

    private final Input input;
    private final ProjectSaveGuard guard;
    private final DomainStorage storage;
    private final ConstructInventory inventory;
    private final List<WikidataDynamicObject> roots;
    private final List<GroupRootBinding> groups;
    private final List<TemplateGroupSnapshot> templateGroups;
    private final ManualCuration renamedCuration;
    private final List<LoadedDeclaration> loadedDeclarations;
    private final GraphDiscoveryState graphDiscovery;
    private final SelfReferenceLedger selfReferences;
    private final List<Warning> warnings;
    private final List<File> removals;
    private final boolean writeSnapshot;
    private final boolean reviewedRun;
    private List<ReviewedAdmission> admissions = List.of();

    private ProjectSave(Input input, DomainStorage storage, ProjectSaveGuard guard,
                        List<WikidataDynamicObject> roots,
                        List<LoadedDeclaration> loadedDeclarations,
                        GraphDiscoveryState graphDiscovery, SelfReferenceLedger selfReferences,
                        Set<String> savedRootTypes, List<LoadedGroupRoot> savedGroups,
                        List<TemplateGroupSnapshot> savedTemplates, boolean reviewedRun) {
        this.input = input;
        this.guard = guard;
        this.storage = storage;
        this.inventory = ConstructInventory.of(input.model());
        this.roots = List.copyOf(roots);
        this.reviewedRun = reviewedRun;
        writeSnapshot = reviewedRun || !roots.isEmpty();
        if (!input.editedGroups().isEmpty() && !writeSnapshot) {
            throw new IllegalStateException("Load instances before saving groups.");
        }
        var previous = storage.savedInventory(name());
        var renames = inventory.renamesSince(previous);
        var editedGroups = SavedGroupRoots.projectClasses(input.editedGroups(), renames);
        if (!editedGroups.isEmpty() && !renames.isEmpty()) {
            GenerationRuns.renameClasses(WikidataObjectGraph.reachable(
                    editedGroups.stream().map(LoadedGroupRoot::root).toList()), renames);
        }
        var editedTypes = editedGroups.stream().map(LoadedGroupRoot::memberType)
                .collect(java.util.stream.Collectors.toSet());
        var survivingGroups = java.util.stream.Stream.concat(
                savedGroups.stream().filter(group -> !editedTypes.contains(group.memberType())),
                editedGroups.stream())
                .filter(group -> inventory.classNames().contains(group.memberType())).toList();
        var snapshot = storage.snapshotFile(name());
        boolean renaming = !renames.isEmpty();
        boolean captureTemplates = input.run() != null && input.run().templateGroups() == null
                && !roots.isEmpty() && !input.model().groupTemplates().isEmpty();
        var curation = (renaming || !survivingGroups.isEmpty() || captureTemplates)
                && ManualCuration.fileForSnapshot(snapshot).isFile()
                ? ManualCuration.forSnapshot(snapshot) : null;
        this.renamedCuration = curation != null && renaming && curation.projectClasses(inventory, previous)
                ? curation : null;
        SavedGroupRoots.rebindMembers(survivingGroups, this.roots,
                curation == null ? List.of() : curation.instances());
        this.groups = survivingGroups.stream()
                .map(group -> new GroupRootBinding(group.memberType(), group.root())).toList();
        var groupsToSave = new LinkedHashMap<String, TemplateGroupSnapshot>();
        if (savedTemplates != null) {
            for (var group : savedTemplates) {
                var template = input.model().findGroupTemplate(group.templateId());
                if (template != null && (!captureTemplates || template.groupSource() != null)) {
                    groupsToSave.put(group.templateId(), group);
                }
            }
        }
        if (captureTemplates) {
            DomainCatalog.captureBuiltGroups(input.model(), this.roots, snapshot,
                    curation == null ? ManualCuration.forSnapshot(snapshot) : curation, input.builtMembership())
                    .forEach(group -> groupsToSave.put(group.templateId(), group));
        }
        if (input.builtMembership() != null) {
            input.builtMembership().readGroups().forEach(group -> groupsToSave.put(group.templateId(), group));
        }
        this.templateGroups = groupsToSave.isEmpty() && savedTemplates == null && !captureTemplates
                ? null : List.copyOf(groupsToSave.values());
        this.loadedDeclarations = loadedDeclarations;
        this.graphDiscovery = graphDiscovery;
        this.selfReferences = selfReferences;
        List<Warning> warnings = new ArrayList<>();
        if (!roots.isEmpty() && input.run() != null
                && DomainSave.instancesWouldBeStale(input.run().modelSignature(), input.model())) {
            warnings.add(new Warning(Warning.Kind.STALE_INSTANCES,
                    "The model has changed since these instances were generated, so the "
                            + "saved snapshot " + snapshot.getPath()
                            + " will not match the saved model."));
        }
        if (!savedRootTypes.isEmpty()) {
            Set<String> writtenTypes = WikidataDynamicObjectJsonStore
                    .rootClassNames(this.roots, this.groups, input.model());
            List<String> dropped = DomainSave.droppedClasses(writtenTypes, savedRootTypes).stream()
                    .filter(type -> writtenTypes.stream()
                            .noneMatch(written -> input.model().isSameOrSubclass(written, type)))
                    .filter(type -> !MembershipPattern.schemaOnlyBase(input.model().findClass(type), input.model()))
                    .toList();
            if (!dropped.isEmpty()) {
                warnings.add(new Warning(Warning.Kind.TYPES_DROPPED,
                        "The new result for " + snapshot.getPath()
                                + " has no top-level instances of " + String.join(", ", dropped)
                                + ". The previous snapshot included those classes."));
            }
        }
        this.warnings = List.copyOf(warnings);
        this.removals = storage.obsoleteConstructSnapshots(name(), inventory);
    }

    /**
     * Everything this save would do, decided before anything is written. Reads the saved
     * snapshot when there is no run (to write it again under the current inventory) and
     * when a run would replace it (to say which classes the run would drop).
     */
    public static ProjectSave plan(Input input, DomainStorage storage) throws Exception {
        return plan(input, storage, ProjectSaveGuard.capture(storage, input.model().name()));
    }

    public static ProjectSave plan(Input input, DomainStorage storage, ProjectSaveGuard guard)
            throws Exception {
        return plan(input, storage, guard, false);
    }

    /**
     * Saves these reviewed admissions with the run, so the members they name are acquired
     * by every later Build. They are written inside the same project save.
     */
    public ProjectSave admitting(List<ReviewedAdmission> reviewed) {
        admissions = List.copyOf(reviewed);
        return this;
    }

    /** A confirmed result can deliberately leave an empty snapshot and keeps other recovery runs. */
    public static ProjectSave planReviewedRun(Input input, DomainStorage storage, ProjectSaveGuard guard)
            throws Exception {
        Objects.requireNonNull(input.run(), "Saving a reviewed run needs a prepared result");
        return plan(input, storage, guard, true);
    }

    private static ProjectSave plan(Input input, DomainStorage storage, ProjectSaveGuard guard,
            boolean reviewedRun) throws Exception {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(storage, "storage");
        GeneratedProjectModel model = input.model();
        guard.requireDestination(storage, model.name());
        guard.check();
        ConstructInventory inventory = ConstructInventory.of(model);
        File snapshot = storage.snapshotFile(model.name());
        Run run = input.run();
        if (run == null && !snapshot.isFile()) {
            return new ProjectSave(input, storage, guard, List.of(), List.of(),
                    input.graphDiscovery(), SelfReferenceLedger.EMPTY, Set.of(), List.of(), null, false);
        }
        if (run == null) {
            // Read the way Load reads it, so a class renamed since that Save keeps its
            // members and one removed since stops being claimed.
            ProjectLoad.Projection saved = ProjectLoad.project(model, storage, snapshot);
            return new ProjectSave(input, storage, guard, inventory.memberRoots(saved.objects()),
                    saved.loadedDeclarations(), saved.graphDiscovery(), saved.selfReferences(),
                    Set.of(), saved.groups(), saved.templateGroups(), false);
        }
        // A class renamed since the run is the same class under its new name; one removed
        // since stops being claimed by the objects it produced.
        Map<String, String> renames = run.producedBy() == null ? Map.of()
                : inventory.renamesSince(ConstructInventory.of(run.producedBy()));
        GenerationRuns.renameClasses(run.pool(), renames);
        List<WikidataDynamicObject> roots =
                inventory.memberRoots(inventory.retractRemovedClaims(run.pool()));
        List<LoadedGroupRoot> groups = List.of();
        Set<String> savedRootTypes = new LinkedHashSet<>();
        var savedTemplates = run.templateGroups();
        if ((reviewedRun || !roots.isEmpty()) && snapshot.isFile()) {
            try {
                var saved = ProjectLoad.read(snapshot);
                if (savedTemplates == null) savedTemplates = saved.templateGroups();
                var savedClassRenames = inventory.renamesSince(storage.savedInventory(model.name()));
                for (String type : DomainSave.stampedTypes(saved.memberRoots())) {
                    savedRootTypes.add(savedClassRenames.getOrDefault(type, type));
                }
                if (!saved.groupRootBindings().isEmpty()) {
                    groups = ProjectLoad.project(model, storage, snapshot, saved).groups();
                }
            } catch (java.io.IOException unreadable) {
                // An unreadable previous snapshot has no counts or group rules to keep.
            }
        }
        return new ProjectSave(input, storage, guard, roots,
                GenerationRuns.renamedDeclarations(run.loadedDeclarations(), renames),
                input.graphDiscovery(), run.selfReferences(), savedRootTypes, groups, savedTemplates, reviewedRun);
    }

    public List<Warning> warnings() { return warnings; }

    /** How many members the snapshot will hold. */
    public int instances() { return roots.size(); }

    /**
     * Every file this save writes or removes, one line each — the same paths
     * {@link #write} uses, so a dialog can never promise one file while the save produces
     * another.
     */
    public List<String> planLines() {
        List<String> lines = new ArrayList<>();
        lines.add("Config:    " + storage.modelFile(name()).getPath());
        lines.add("Rule tree: " + storage.ruleTreeFile(name()).getPath());
        if (!writeSnapshot) {
            lines.add("Instances: (none generated yet — will be skipped)");
        } else {
            lines.add("Instances: " + roots.size() + " -> " + storage.snapshotFile(name()).getPath());
            lines.add("Registry:  " + storage.registryFile().getPath()
                    + (servesDataset() ? "" : " (model working data, not served)"));
            lines.add("Counts:    " + storage.countsFile(name()).getPath());
        }
        for (GraphDiscoveryResultStore.Artifact set : input.annotationSets()) {
            lines.add("Graph annotations \"" + set.type() + "\": " + set.instances().size()
                    + " -> " + GraphDiscoveryResultStore.destination(
                            storage, set.projectName(), set.type()).getPath());
        }
        for (Publication publication : input.publications()) {
            PopulationSelection selection = population(publication);
            lines.add("Published population \"" + selection.name() + "\": "
                    + publication.members().size() + " -> "
                    + storage.publishedPopulationFile(
                            name(), selection.declarationId()).getPath());
            lines.add("Publication metadata: "
                    + storage.publishedPopulationMetadataFile(
                            name(), selection.declarationId()).getPath());
        }
        lines.add("Construct inventory: " + storage.constructManifestFile(name()).getPath());
        addCurationLines(lines);
        for (File obsolete : removals) lines.add("Remove obsolete snapshot: " + obsolete.getPath());
        return List.copyOf(lines);
    }

    /** Writes the plan: model, rule tree, instances (and for a domain its registry row),
     *  counts, graph annotations, then the construct manifest. */
    public Result write() throws Exception {
        guard.requireDestination(storage, name());
        Result result = guard.write(this::writeFiles);
        // Keep the finalized generation graph until a save publishes its generated run.
        Run run = input.run();
        if (!reviewedRun && run != null && result.instancesWritten() > 0) {
            GenerationRecoveryStore recovery = GenerationRecoveryStore.in(storage, name());
            if (recovery.matches(run.modelSignature())) recovery.clear();
        }
        return result;
    }

    private Result writeFiles() throws Exception {
        GeneratedProjectModel model = input.model();
        List<String> report = new ArrayList<>();
        if (!admissions.isEmpty()) {
            // Write the complete decision batch before changing any other guarded file.
            // A failed curation write then leaves the prepared result valid for a retry.
            if (renamedCuration != null) {
                renamedCuration.saveWithReviewedAdmissions(admissions);
            } else {
                var sidecar = ManualCuration.fileForSnapshot(storage.snapshotFile(name()));
                new ManualCuration(sidecar).saveReviewedAdmissions(admissions);
            }
            addCurationLines(report);
        }
        File modelFile = storage.modelFile(name());
        if (modelFile.getParentFile() != null) modelFile.getParentFile().mkdirs();
        new GeneratedProjectModelStore().save(DomainSave.persistedModel(model), modelFile);
        report.add("Config:    " + modelFile.getPath());

        File ruleTree = storage.ruleTreeFile(name());
        new RuleTreeSerializer().save(RuleTreeCompiler.compileProject(model), ruleTree);
        report.add("Rule tree: " + ruleTree.getPath());

        if (!writeSnapshot) {
            report.add("Instances: (none generated yet — run \"Generate class instances\" "
                    + "first; not registered until model + snapshot are saved together)");
        } else {
            File snapshot = storage.snapshotFile(name());
            WikidataDynamicObjectJsonStore instanceStore = new WikidataDynamicObjectJsonStore();
            instanceStore.saveWithFieldGraph(roots, snapshot, model, loadedDeclarations,
                    graphDiscovery, selfReferences, groups, templateGroups);
            report.add("Instances: " + roots.size() + " -> " + snapshot.getPath());
            // Domains are served. A model's snapshot is local working data for curation
            // and graph inputs: it is registered, so TransformApp can load it and Load
            // instances can check it, but not served — the one registry state TransformApp's
            // DomainSaver writes for a model too. Importing the model never imports it.
            report.add(register());
            report.add(appendCounts(instanceStore.persistedMembers()));
        }


        for (GraphDiscoveryResultStore.Artifact set : input.annotationSets()) {
            report.add(GraphDiscoveryResultStore.save(set, storage));
        }

        // A build prepares publications before Save, but they cross the import boundary
        // only here. Any warning or failure in the model/snapshot/annotation writes above
        // therefore leaves the previous complete publication untouched. Reconciliation
        // records the newly written artifact in the construct manifest immediately after it.
        for (Publication publication : input.publications()) {
            PopulationSelection selection = population(publication);
            GeneratedClassModel outputClass = outputClass(publication);
            List<String> written = MaterializedPopulationStore.publish(
                    model, selection, outputClass, publication.members(), storage,
                    publication.inputSnapshotSignature());
            report.add("Published population \"" + selection.name() + "\": "
                    + publication.members().size() + " -> " + written.getFirst());
            report.add("Publication metadata: " + written.get(1));
        }

        if (admissions.isEmpty() && renamedCuration != null) {
            renamedCuration.save();  // already inside the project save guard
            addCurationLines(report);
        }
        for (File removed : storage.reconcileConstructs(name(), inventory, snapshotSignature())) {
            report.add("Removed obsolete snapshot: " + removed.getPath());
        }
        report.add("Construct inventory: " + storage.constructManifestFile(name()).getPath());
        return new Result(List.copyOf(report), roots.size());
    }

    private void addCurationLines(List<String> lines) {
        if (renamedCuration != null) lines.add("Update class names in: " + renamedCuration.file().getPath());
        if (!admissions.isEmpty()) {
            lines.add("Reviewed admissions: " + admissions.size() + " -> "
                    + ManualCuration.fileForSnapshot(storage.snapshotFile(name())).getPath());
        }
    }

    private String name() { return input.model().name(); }

    private PopulationSelection population(Publication publication) {
        if (!(input.model().findSelectionById(publication.selectionDeclarationId())
                instanceof PopulationSelection selection)) {
            throw new IllegalStateException("The population selected for publication no longer "
                    + "exists: " + publication.selectionDeclarationId());
        }
        return selection;
    }

    private GeneratedClassModel outputClass(Publication publication) {
        GeneratedClassModel output = input.model().findClassById(
                publication.classDeclarationId());
        if (output == null || !population(publication).publishesInstances(input.model())) {
            throw new IllegalStateException("The class selected for typed publication "
                    + "no longer exists: " + publication.classDeclarationId());
        }
        return output;
    }

    /** Which model produced the snapshot this save leaves on disk: the run's, when it
     *  writes one from a run; the previous record, when it re-saves the saved snapshot;
     *  none, when it writes no snapshot. */
    private String snapshotSignature() {
        if (!writeSnapshot) return "";
        if (input.run() == null) return storage.savedSnapshotSignature(name());
        return input.run().modelSignature();
    }

    private boolean servesDataset() { return !input.model().isModel(); }

    private String register() {
        File file = storage.registryFile();
        try {
            GeneratedProjectModel model = input.model();
            DatasetRegistry registry = DatasetRegistry.load(file);
            DatasetRegistry.Dataset dataset = new DatasetRegistry.Dataset();
            dataset.name(model.name());
            dataset.key(DomainStorage.key(model.name()));
            dataset.rootClass(model.rootClass() == null ? "" : model.rootClass().className());
            dataset.modelPath(storage.modelFile(name()).getPath());
            dataset.ruletreePath(storage.ruleTreeFile(name()).getPath());
            dataset.snapshotPath(storage.snapshotFile(name()).getPath());
            dataset.modelSignature(snapshotSignature());
            dataset.savedAt(java.time.LocalDateTime.now().toString());
            List<String> types = new ArrayList<>();
            for (GeneratedClassModel c : model.classes()) {
                if (c != null && c.className() != null) types.add(c.className());
            }
            dataset.types(types);
            dataset.served(servesDataset());
            registry.upsert(dataset);
            registry.save(file);
            return "Registry:  " + file.getPath()
                    + (servesDataset() ? "" : " (model working data, not served)");
        } catch (Exception error) {
            return "Registry:  could not update " + file.getPath() + ": " + error.getMessage();
        }
    }

    private String appendCounts(List<WikidataDynamicObjectJsonStore.PersistedMember> persisted) {
        File file = storage.countsFile(name());
        String row = java.time.LocalDateTime.now().withNano(0)
                + "\t" + DomainCounts.row(persisted) + "\n";
        try {
            boolean fresh = !file.isFile();
            boolean noted = !fresh
                    && Files.readString(file.toPath()).contains(DomainCounts.FORMAT_NOTE);
            try (FileWriter writer = new FileWriter(file, true)) {
                if (fresh) writer.write("# " + name() + " — per-class counts, one row per save\n");
                if (!noted) writer.write(DomainCounts.FORMAT_NOTE + "\n");
                writer.write(row);
            }
            return "Counts:    " + file.getPath();
        } catch (Exception error) {
            return "Counts:    could not write " + file.getPath() + ": " + error.getMessage();
        }
    }
}
