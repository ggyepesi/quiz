package domain.transform.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.DomainCapability;
import domain.DelegatingDomainModel;
import domain.build.GenerationRun;
import domain.curation.CorrectionsSidecar;
import domain.curation.Corrections;
import domain.curation.Merges;
import domain.build.ProjectLoad;
import domain.compile.transform.PoolCopy;
import domain.compile.transform.ProductCompiler;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.SnapshotDomain;

import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import domain.runtime.TemplateGroupSnapshot;

import domain.persistence.DatasetRegistry;
import domain.persistence.ProjectSaveGuard;
import domain.provenance.InstanceSources;
import domain.config.ConstructInventory;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GeneratedClassModel;
import domain.curation.CuratedInstances;
import domain.curation.ManualCuration;
import dataset.DomainStorage;
import objectview.Viewable;
import domain.transform.ui.DomainEntry;
import domain.transform.ui.ProjectBacking;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedSnapshot;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import objectview.field.FieldSchema;
import domain.DomainModel;

/**
 * Assembles the {@link DomainEntry} catalog for the navigator from the saved Wikidata
 * datasets ({@link DatasetRegistry}). Product consumers call {@link #configured()}
 * for the saved snapshots registered for serving.
 */
public final class DomainCatalog {

    private static final ObjectMapper JSON = new ObjectMapper();

    private DomainCatalog() {}

    /** Saved product domains available to QuizFactory and the web-facing tools. */
    public static List<DomainEntry> configured() {
        return configured(DomainStorage.inDefaultLocation());
    }

    public static List<DomainEntry> configured(DomainStorage storage) {
        var registry = DatasetRegistry.load(storage.registryFile());
        var entries = new ArrayList<>(registered(registry, true, false, storage, DomainCatalog::open));
        var known = registry.datasets().stream().map(DatasetRegistry.Dataset::name)
                .collect(Collectors.toSet());
        for (String name : storage.modelBackedNames()) {
            if (known.contains(name)) continue;
            var model = storage.modelFile(name);
            var snapshot = storage.snapshotFile(name);
            if (snapshot.isFile() && isStaticDatasource(model)) {
                entries.add(new DomainEntry(name, "static datasource", savedProjectDescription(name, snapshot, model),
                        () -> open(snapshot, model, storage)));
            }
        }
        return List.copyOf(entries);
    }

    private static boolean isStaticDatasource(File model) {
        if (model == null || !model.isFile()) return false;
        try {
            return GeneratedProjectModel.ProjectKind.STATIC_DATASOURCE.name().equals(
                    JSON.readTree(model).path("projectKind").asText());
        } catch (IOException unreadableModel) {
            return false;
        }
    }

    public static List<DomainEntry> all() {
        return savedProjects(DomainStorage.inDefaultLocation(), false);
    }

    /** Saved model-backed projects with an instance snapshot. */
    public static List<DomainEntry> modelBacked() {
        return modelBacked(DomainStorage.inDefaultLocation());
    }

    public static List<DomainEntry> modelBacked(DomainStorage storage) {
        return savedProjects(storage, true);
    }

    /** Uses the same catalog and exact saved paths with a caller-provided opener. */
    static List<DomainEntry> modelBacked(DomainStorage storage, ProjectOpener opener) {
        return savedProjects(storage, true, opener, null);
    }

    /** Every saved project an execution workbench can build, with its saved run when present. */
    public static List<DomainEntry> runBacked() {
        return runBacked(DomainStorage.inDefaultLocation());
    }

    public static List<DomainEntry> runBacked(DomainStorage storage) {
        return savedProjects(storage, true, (snapshot, model, location) -> {
            var opened = openRun(snapshot, model, location, ignored -> { });
            var run = new SavedRun(opened.loaded());
            return new DelegatingDomainModel(opened.domain()) {
                @Override public <T extends DomainCapability> T capability(Class<T> type) {
                    return type == SavedRun.class ? type.cast(run) : super.capability(type);
                }
            };
        }, DomainCatalog::openModelOnly);
    }

    public record SavedRun(ProjectLoad.Loaded loaded) implements DomainCapability { }

    @FunctionalInterface
    interface ProjectOpener {
        DomainModel open(File snapshot, File model, DomainStorage storage) throws Exception;
    }

    private static List<DomainEntry> savedProjects(DomainStorage storage, boolean modelBackedOnly) {
        return savedProjects(storage, modelBackedOnly, DomainCatalog::open, null);
    }

    private static List<DomainEntry> savedProjects(DomainStorage storage, boolean modelBackedOnly,
            ProjectOpener opener, ProjectOpener modelOnlyOpener) {
        DatasetRegistry registry = DatasetRegistry.load(storage.registryFile());
        List<DomainEntry> out = new ArrayList<>(
                registered(registry, false, modelBackedOnly, storage, opener));
        java.util.Set<String> registeredNames = out.stream().map(DomainEntry::name)
                .collect(java.util.stream.Collectors.toSet());
        out.addAll(unregisteredProjects(storage, registeredNames,
                name -> DomainSaver.destination(storage, name), opener, modelOnlyOpener, registry));
        return out;
    }

    /** Registry-backed entries. Package-visible overload lets the catalogue rule be
     * forced without replacing the user's real datasets.json. */
    static List<DomainEntry> registered(
            DatasetRegistry registry, boolean servedOnly) {
        return registered(registry, servedOnly, false, DomainStorage.inDefaultLocation(), DomainCatalog::open);
    }

    private static List<DomainEntry> registered(
            DatasetRegistry registry, boolean servedOnly, boolean modelBackedOnly,
            DomainStorage storage, ProjectOpener opener) {
        List<DomainEntry> out = new ArrayList<>();
        List<DatasetRegistry.Dataset> saved = registry == null
                ? List.of() : registry.datasets().stream()
                        .sorted(java.util.Comparator.comparing(
                                DatasetRegistry.Dataset::isModelBacked).reversed())
                        .toList();
        java.util.Set<DatasetRegistry.Dataset> consumed =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        for (DatasetRegistry.Dataset d : saved) {
            if (consumed.contains(d)) continue;
            if (modelBackedOnly && !d.isModelBacked()) continue;
            if (servedOnly && !d.served()) {
                if (d.isModelBacked()) {
                    saved.stream()
                            .filter(candidate -> candidate != d
                                    && !candidate.isModelBacked())
                            .filter(candidate -> java.util.Objects.equals(
                                    d.name(), candidate.name()))
                            .forEach(consumed::add);
                }
                consumed.add(d);
                continue;
            }
            DatasetRegistry.Dataset snapshotOwner = d;
            DatasetRegistry.Dataset modelOwner = d.isModelBacked() ? d : null;
            if (modelOwner != null) {
                // Repair the old Save-as-domain split at read time: one same-named,
                // detached transform snapshot is the latest working result of this
                // project, not a second project. Saving it with the corrected writer
                // consolidates the registry permanently.
                DatasetRegistry.Dataset transformed = saved.stream()
                        .filter(candidate -> candidate != d && !candidate.isModelBacked())
                        .filter(candidate -> java.util.Objects.equals(
                                d.name(), candidate.name()))
                        .max(java.util.Comparator.comparing(
                                DatasetRegistry.Dataset::savedAt)).orElse(null);
                if (transformed != null && exportMatchesModel(
                        storage.registeredFile(modelOwner.modelPath()), transformed)) {
                    snapshotOwner = transformed;
                    consumed.add(transformed);
                }
            }
            File snap = storage.registeredFile(snapshotOwner.snapshotPath());
            if (snap != null && snap.isFile()) {
                File model = modelOwner == null ? null : storage.registeredFile(modelOwner.modelPath());
                if (modelBackedOnly && (model == null || !model.isFile())) continue;
                File selectedSnapshot = snap;
                File selectedModel = model;
                out.add(new DomainEntry(d.name(), isStaticDatasource(model) ? "static datasource" : "generated",
                        savedProjectDescription(d.name(), snap, model),
                        () -> opener.open(selectedSnapshot, selectedModel, storage)));
            }
            consumed.add(d);
        }
        return out;
    }

    /** Opens an editable project and requires its saved model alongside the snapshot. */
    public static DomainModel openProject(File snapshot, File model, DomainStorage storage)
            throws Exception {
        return openProject(snapshot, model, storage, null);
    }

    /** A linked tab can read incoming relationships from its owning window's accepted run. */
    static DomainModel openProject(File snapshot, File model, DomainStorage storage, GenerationRun accepted)
            throws Exception {
        if (!model.isFile()) throw new IOException("No saved model at " + model.getPath());
        DomainModel loaded = openSaved(snapshot, model, storage, null, accepted).domain();
        if (loaded.capability(ProjectBacking.class) == null) {
            throw new IOException("No saved model at " + model.getPath());
        }
        return loaded;
    }

    /**
     * Opens a generated dataset: when model.json exists, compile it with the pool
     * into a typed {@link ProductDomain} (model-authoritative schema); a dataset
     * without a model uses the snapshot's persisted field graph.
     */
    public static DomainModel open(File snap, File model, DomainStorage storage)
            throws Exception {
        return openSaved(snap, model, storage, null, null).domain();
    }

    /** Read both presentations of one snapshot: the raw execution run and the curated
     * working domain. Curation never owns the graph later saved or enriched by the run. */
    public record OpenedRun(DomainModel domain, ProjectLoad.Loaded loaded) { }

    private record SavedModel(GeneratedProjectModel project, ProjectSaveGuard guard) { }

    private static SavedModel readSavedModel(File snapshot, File model, DomainStorage storage)
            throws IOException {
        String key = model.getName().replaceFirst("\\.model\\.json$", "");
        var guard = ProjectSaveGuard.capture(storage, key, model, snapshot,
                CuratableDomain.snapshotBeside(model), ManualCuration.fileForSnapshot(snapshot));
        return new SavedModel(new GeneratedProjectModelStore().load(model), guard);
    }

    /** Opens the initial configuration in memory. The first Save creates its project files. */
    public static DomainModel newWorkingProject(GeneratedProjectModel model, DomainStorage storage) {
        try {
            new GeneratedProjectModelStore().addSystemDatasourceClasses(model, storage);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read the shared Datasources model. " + failure.getMessage(), failure);
        }
        var guard = ProjectSaveGuard.newProject(storage, model.name());
        var modelFile = storage.modelFile(model.name());
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()), guard);
        var base = ProductCompiler.compileForWorkingProject(model, List.of(), java.util.Map.of(),
                ProductCompiler.classSchemas(model));
        var domain = new CuratableDomain(base, curation, List.of(), List.of(), modelFile, model, guard);
        domain.recordModelChange("New project");
        return domain;
    }

    /** Open configuration without fabricating an empty saved run or replaying curation onto it. */
    private static DomainModel openModelOnly(File snapshot, File model, DomainStorage storage)
            throws Exception {
        var saved = readSavedModel(snapshot, model, storage);
        var curation = ManualCuration.forSnapshot(snapshot, saved.guard());
        curation.projectClasses(ConstructInventory.of(saved.project()),
                storage.savedInventory(saved.project().name()));
        var base = ProductCompiler.compileForWorkingProject(saved.project(), List.of(),
                java.util.Map.of(), ProductCompiler.classSchemas(saved.project()));
        var domain = new CuratableDomain(base, curation, List.of(), List.of(),
                model, saved.project(), saved.guard());
        saved.guard().check();
        return domain;
    }

    public static OpenedRun openRun(File snapshot, File model, DomainStorage storage,
            java.util.function.Consumer<String> log) throws Exception {
        Objects.requireNonNull(log);
        return openSaved(snapshot, model, storage, log, null);
    }

    private static OpenedRun openSaved(File snap, File model, DomainStorage storage,
            java.util.function.Consumer<String> runLog, GenerationRun accepted) throws Exception {
        ProjectSaveGuard guard = null;
        GeneratedProjectModel project = null;
        if (model != null && model.isFile()) {
            var savedModel = readSavedModel(snap, model, storage);
            guard = savedModel.guard();
            project = savedModel.project();
        }
        if (runLog != null && project == null) {
            throw new IOException("No saved model at " + model);
        }
        var saved = ProjectLoad.read(snap);
        var effective = project == null ? null : project.copy();
        if (effective != null) DomainSaver.addSnapshotSubclasses(effective, saved.fieldGraph());
        var projected = effective == null ? null : ProjectLoad.project(effective, storage, snap, saved);
        var loaded = runLog == null ? null
                : ProjectLoad.materialize(effective, storage, projected.detached(), runLog);
        var curation = ManualCuration.forSnapshot(snap, guard);
        if (projected != null) {
            curation.projectClasses(ConstructInventory.of(effective), projected.savedInventory());
        }
        // Both views start with the same class claims. Only the inspection copy gets curation.
        var domain = materialize(snap, model, project, effective, guard, storage,
                new ArrayList<>(saved.objects()), saved,
                projected == null ? saved.groupRootBindings() : projected.groups(), saved.templateGroups(), curation, accepted);
        if (guard != null) guard.check();
        return new OpenedRun(domain, loaded);
    }

    public static boolean hasCuration(File snapshot) {
        return ManualCuration.fileForSnapshot(snapshot).isFile()
                || CorrectionsSidecar.beside(snapshot, ".autofix.json").isFile();
    }

    /** Apply the same presentation overlay to a newly accepted run, not its raw pool. */
    public static DomainModel inspectRun(File snapshot, GeneratedProjectModel model,
            GenerationRun run, DomainStorage storage) {
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.projectClasses(ConstructInventory.of(model), storage.savedInventory(model.name()));
        return materialize(snapshot, null, null, model, null, storage,
                PoolCopy.deepCopy(run.dynamicObjects()), null, List.of(), run.templateGroups(), curation, null);
    }

    /** The accepted run takes over the workbench's data but not its working configuration. */
    public static DomainModel inspectWorkingRun(ProjectBacking project, GenerationRun run) {
        var snapshot = project.snapshotFile();
        var guard = project.saveGuard();
        var curation = ManualCuration.forSnapshot(snapshot, guard);
        curation.projectClasses(ConstructInventory.of(run.modelSnapshot()),
                guard == null ? null : guard.storage().savedInventory(project.projectName()));
        var view = materialize(snapshot, project.modelFile(), project.projectModel(),
                run.modelSnapshot(), guard, guard == null ? null : guard.storage(),
                PoolCopy.deepCopy(run.dynamicObjects()), null,
                List.of(), run.templateGroups(), curation, null);
        if (project instanceof CuratableDomain previous) view.carryWorkingChanges(previous);
        else project.unsavedModelChanges().forEach(view::recordModelChange);
        return view;
    }

    private static CuratableDomain materialize(File snap, File model, GeneratedProjectModel project,
            GeneratedProjectModel effectiveProject, ProjectSaveGuard guard, DomainStorage storage,
            List<WikidataDynamicObject> pool, LoadedSnapshot loaded, List<LoadedGroupRoot> groups,
            List<TemplateGroupSnapshot> templateGroups, ManualCuration curation, GenerationRun accepted) {
        var fieldGraph = loaded == null ? null : loaded.fieldGraph();
        var roleSelections = loaded == null ? java.util.Map.<String, List<WikidataDynamicObject>>of()
                : loaded.roleSelections();
        java.util.function.Function<String, String> baseType = effectiveProject == null
                ? fieldGraph::baseType
                : type -> {
                    GeneratedClassModel declared = effectiveProject.findClass(type);
                    return declared == null ? null : declared.baseClassName();
                };
        var groupedMaps = new GroupedMaps(effectiveProject, storage, templateGroups);
        ProductSchema compiled = effectiveProject == null
                ? null : groupedMaps.schema(ProductCompiler.classSchemas(effectiveProject));
        Function<String, FieldSchema> schemas = compiled == null
                ? type -> fieldGraph.fieldSchema(type, Set.of()) : compiled::fieldSchema;
        List<WikidataDynamicObject> curatedInstances = applyCuration(snap, pool, curation, baseType, schemas);
        var reviewedRecords = effectiveProject == null ? List.<WikidataDynamicObject>of()
                : domain.build.TableRowDecisions.replay(effectiveProject, pool, curation);

        Collection<? extends Viewable> reviewMembers = loaded == null ? pool : loaded.memberRoots();
        var memberRoots = new ArrayList<Viewable>();
        if (loaded != null) {
            var admitted = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<WikidataDynamicObject, Boolean>());
            admitted.addAll(pool);
            loaded.memberRoots().stream().filter(admitted::contains)
                    .filter(WikidataDynamicObject::hasTypeStamp).forEach(memberRoots::add);
        }
        DomainModel base;
        if (effectiveProject == null) {
            base = new SnapshotDomain(pool, fieldGraph, Set.of(), roleSelections);
        } else {
            base = ProductCompiler.compileSaved(effectiveProject, pool, roleSelections, compiled,
                    project != null, reviewedGroups(effectiveProject, templateGroups, reviewMembers, curation),
                    loaded == null ? pool : memberRoots);
            SavedRelationshipInverses.apply(effectiveProject, storage, pool, schemas, accepted);
            groupedMaps.apply(pool, compiled);
            ConfiguredGroups.replayMembershipCuration(base, curation.corrections());
        }
        // Carry the curation store so the workbench can offer a "Curate…" action.
        java.util.List<objectview.viewconfig.DomainGroupRoot> savedGroupRoots =
                new java.util.ArrayList<>();
        groups.forEach(binding -> {
            objectview.group.ViewableGroup<?> root =
                    DynamicViewableGroup.adapt(binding.root());
            if (root != null) savedGroupRoots.add(
                    new objectview.viewconfig.DomainGroupRoot(binding.memberType(), root));
        });
        // A saved TransformApp root holds its authored groups alongside the template groups.
        java.util.List<objectview.viewconfig.DomainGroupRoot> groupRoots =
                ConfiguredGroups.combine(
                        base.groupRootBindings(), savedGroupRoots);
        if (loaded == null) memberRoots.addAll(base.memberRoots());
        for (WikidataDynamicObject value : curatedInstances) {
            if (!memberRoots.contains(value)) memberRoots.add(value);
        }
        for (WikidataDynamicObject record : reviewedRecords) {
            if (!memberRoots.contains(record)) memberRoots.add(record);
        }
        var domain = new CuratableDomain(
                base, curation, memberRoots, groupRoots,
                project == null ? null : model, project, guard);
        CuratedInstances.attachSchemas(curatedInstances, domain::fieldSchema);
        InstanceSources.prepareWikidataEvidence(pool, effectiveProject);
        domain.retainGroupReview(effectiveProject, templateGroups, reviewMembers, savedGroupRoots);
        return domain;
    }

    /** Reapply a saved membership review to the open domain's ordinary group graph. */
    public static boolean refreshListMembership(DomainModel domain) {
        return domain instanceof CuratableDomain curated && curated.refreshListMembership();
    }

    static List<TemplateGroupSnapshot> reviewedGroups(GeneratedProjectModel model, List<TemplateGroupSnapshot> groups,
            Collection<? extends Viewable> members, ManualCuration curation) {
        if (groups == null || groups.stream().noneMatch(group -> !group.reviewEntries().isEmpty())) return groups;
        try {
            var choices = curation.membershipReviewChoices();
            if (choices.isEmpty()) return groups;
            return groups.stream().map(group -> {
                var template = model.findGroupTemplate(group.templateId());
                if (template == null || group.reviewEntries().isEmpty()) return group;
                var available = TemplateGroupSnapshot.reviewMembers(model, template, members);
                return group.withNodes(group.reviewedNodes(choices, available.keySet()));
            }).toList();
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** Capture Build membership using the loaded records, including curated descriptions. */
    public static List<TemplateGroupSnapshot> captureBuiltGroups(GeneratedProjectModel model,
            List<WikidataDynamicObject> roots, File snapshot, ManualCuration curation, BuiltGroupMembership membership) {
        var pool = WikidataObjectGraph.reachable(PoolCopy.deepCopy(roots));
        var schema = ProductCompiler.classSchemas(model);
        applyInputCuration(model, snapshot, pool, curation, schema);
        var domain = ProductCompiler.compileBuiltGroups(model, pool, schema, membership);
        return ConfiguredGroups.snapshotTemplates(model, domain);
    }

    /** Read the same effective card values as the preview on a detached instance pool. */
    public static List<WikidataDynamicObject> curatedInputs(GeneratedProjectModel model,
            List<WikidataDynamicObject> roots, File snapshot, ManualCuration curation) {
        var copies = PoolCopy.deepCopy(roots);
        var pool = WikidataObjectGraph.reachable(copies);
        var curated = applyInputCuration(model, snapshot, pool, curation, ProductCompiler.classSchemas(model));
        Set<WikidataDynamicObject> candidates = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        candidates.addAll(copies);
        candidates.addAll(curated);
        return pool.stream().filter(candidates::contains).toList();
    }

    private static List<WikidataDynamicObject> applyInputCuration(GeneratedProjectModel model,
            File snapshot, List<WikidataDynamicObject> pool, ManualCuration curation, ProductSchema schema) {
        return applyCuration(snapshot, pool, curation, type -> {
            var declared = model.findClass(type);
            return declared == null ? null : declared.baseClassName();
        }, schema::fieldSchema);
    }

    private static List<WikidataDynamicObject> applyCuration(File snapshot, List<WikidataDynamicObject> pool,
            ManualCuration curation, Function<String, String> baseType, Function<String, FieldSchema> schemas) {
        var instances = CuratedInstances.apply(pool, curation.instances(), baseType,
                type -> CuratableDomain.fieldSchemaWithCuration(type, schemas.apply(type), curation)).instances();
        var autofix = CorrectionsSidecar.source(CorrectionsSidecar.beside(snapshot, ".autofix.json"));
        Corrections.apply(pool, List.of(curation, autofix), schemas);
        Merges.apply(pool, curation.merges(), baseType);
        return instances;
    }

    /**
     * Saved projects not already listed with a usable snapshot above.
     *
     * <p>A project is model-backed because its files say so, not because a registry row
     * was written. {@link dataset.DomainStorage#modelBackedNames()} already answers that
     * from the registry AND the models on disk; this catalog was asking the registry
     * alone. Historical Positions was therefore invisible here while sitting in
     * {@code data/wikidata/historicalpositions/}, so the only way to open it was through
     * a detached snapshot — and a working set opened that way has no owning project, so
     * saving it wrote another detached export instead of the project's own files.
     *
     * <p>A same-named transform export remains usable as a fallback when compatible. Execution
     * workbenches also list configuration-only projects so their first Build can
     * be planned without an instance snapshot.
     */
    static List<DomainEntry> unregisteredProjects(
            dataset.DomainStorage storage, java.util.Set<String> already,
            java.util.function.Function<String, File> exportFor) {
        return unregisteredProjects(storage, already, exportFor, DomainCatalog::open, null,
                DatasetRegistry.load(storage.registryFile()));
    }

    private static List<DomainEntry> unregisteredProjects(DomainStorage storage,
            Set<String> already, Function<String, File> exportFor, ProjectOpener opener,
            ProjectOpener modelOnlyOpener, DatasetRegistry registry) {
        List<DomainEntry> out = new ArrayList<>();
        for (String name : storage.modelBackedNames()) {
            if (already.contains(name)) continue;
            File model = storage.modelFileOf(name);
            if (model == null || !model.isFile()) continue;
            File own = storage.snapshotFile(name);
            File snapshot = own.isFile() ? own : detachedExport(storage, registry, model, exportFor.apply(name));
            if (snapshot == null || !snapshot.isFile()) {
                if (modelOnlyOpener != null) {
                    File destination = CuratableDomain.snapshotBeside(model);
                    out.add(new DomainEntry(name, "configuration only",
                            "Load " + model.getPath() + ". No saved instances at "
                                    + destination.getPath() + "; use Build project to generate them.",
                            () -> modelOnlyOpener.open(destination, model, storage)));
                }
                continue;
            }
            out.add(new DomainEntry(name, isStaticDatasource(model) ? "static datasource" : "generated",
                    savedProjectDescription(name, snapshot, model),
                    () -> opener.open(snapshot, model, storage)));
        }
        return out;
    }

    private static File detachedExport(DomainStorage storage, DatasetRegistry registry, File model, File export) {
        if (export == null || !export.isFile() || registry == null) return export;
        var exportPath = export.toPath().toAbsolutePath().normalize();
        for (DatasetRegistry.Dataset dataset : registry.datasets()) {
            File recorded = storage.registeredFile(dataset.snapshotPath());
            if (recorded != null && exportPath.equals(recorded.toPath().toAbsolutePath().normalize())
                    && !exportMatchesModel(model, dataset)) return null;
        }
        return export;
    }

    private static boolean exportMatchesModel(File model, DatasetRegistry.Dataset export) {
        if (export.rootClass().isBlank()) return true;
        if (model == null || !model.isFile()) return false;
        try {
            return new GeneratedProjectModelStore().load(model).findClass(export.rootClass()) != null;
        } catch (IOException unreadableModel) {
            // Opening the configuration directly will report the model error.
            return false;
        }
    }

    private static String savedProjectDescription(String name, File snapshot, File model) {
        return "Open \"" + name + "\" with its saved instances at " + snapshot.getPath()
                + (model != null && model.isFile() ? " and configuration at " + model.getPath() : "") + ".";
    }
}
