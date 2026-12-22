package domain.build;

import dataset.DomainStorage;
import domain.datasource.graph.GraphDiscoveryState;
import objectview.Viewable;
import domain.persistence.DatasetRegistry;
import domain.compile.codegen.GeneratedViewableRuntime;
import domain.runtime.GenerationLog;
import domain.runtime.LoadedDeclaration;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedSnapshot;
import domain.config.ConstructInventory;
import domain.config.GeneratedProjectModel;
import domain.compile.transform.Canonicalization;
import domain.compile.transform.DescriptiveVocabularyBuild;
import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.PoolCopy;
import domain.compile.transform.SelfReferenceLedger;
import domain.provenance.QualifierSources;
import domain.transform.SavedGroupRoots;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Loading a project's saved instances, as an operation that runs without a window
 * (directive 23). A build that starts from saved instances opens them through this loader.
 *
 * <p>It lived in the ModelBuilder frame's Load instances button, and the first half of it —
 * reading the snapshot onto the current construct inventory — was written a second time in
 * Save, for re-saving a snapshot nobody had loaded. {@link #project} is now that one
 * reading for both: a class renamed since the snapshot's Save is restamped, and one removed
 * since stops being claimed. {@link #load} then does what only loading does: the current
 * model's canonicalization and descriptive vocabularies, and materialization.
 */
public final class ProjectLoad {

    private ProjectLoad() { }

    /** The saved snapshot read onto the current inventory, with what it recorded beside its
     *  instances. */
    public record Projection(File file, List<WikidataDynamicObject> objects,
                             List<LoadedDeclaration> loadedDeclarations,
                             GraphDiscoveryState graphDiscovery,
                             SelfReferenceLedger selfReferences,
                             ConstructInventory savedInventory,
                             List<LoadedGroupRoot> groups, List<TemplateGroupSnapshot> templateGroups) {
        /** The same projected graph, independently owned by another consumer. */
        public Projection detached() {
            return new Projection(file, PoolCopy.deepCopy(objects), loadedDeclarations,
                    graphDiscovery, selfReferences, savedInventory, groups, templateGroups);
        }
    }

    /** A loaded run, the projection it came from, and a warning when the snapshot was
     *  generated from a different model than the one it is mapped through. */
    public record Loaded(GenerationRun run, Projection projection, String staleWarning) {
        public boolean stale() { return staleWarning != null && !staleWarning.isBlank(); }
    }

    /**
     * Reads {@code snapshot} as the current {@code model} names its classes. The file was
     * stamped against the inventory its Save committed, which {@code storage} keeps.
     */
    public static Projection project(GeneratedProjectModel model, DomainStorage storage,
                                     File snapshot) throws Exception {
        var saved = read(snapshot);
        return project(model, storage, snapshot, saved);
    }

    public static LoadedSnapshot read(File snapshot) throws java.io.IOException {
        return new WikidataDynamicObjectJsonStore().loadAllWithFieldGraph(snapshot);
    }

    /** Project the decoded instance records; snapshot-owned presentation records can stay separate. */
    public static Projection project(GeneratedProjectModel model, DomainStorage storage,
                                     File snapshot, LoadedSnapshot saved) throws Exception {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(snapshot, "snapshot");

        ConstructInventory inventory = ConstructInventory.of(model);
        ConstructInventory savedInventory = storage.savedInventory(model.name());
        Map<String, String> renames = inventory.renamesSince(savedInventory);
        List<WikidataDynamicObject> objects = SavedGroupRoots.ordinaryObjects(saved.objects(), saved.groupRoots());
        GenerationRuns.renameClasses(objects, renames);
        objects = inventory.retractRemovedClaims(objects);
        EntityFieldTypeConstraints.resolveReferences(model, objects);
        QualifierSources.projectItemLabels(model, objects);
        return new Projection(snapshot, objects,
                GenerationRuns.renamedDeclarations(saved.loadedDeclarations(), renames),
                saved.graphDiscovery(), saved.selfReferences(), savedInventory,
                SavedGroupRoots.projectClasses(saved.groupRootBindings(), renames), saved.templateGroups());
    }

    /**
     * Loads {@code snapshot} as a run of {@code model}: projected, canonicalized with the
     * current display-name rules, its descriptive vocabularies derived again (they are not
     * persisted), and materialized. Reaches no network. {@code log} receives each step's
     * report.
     */
    public static Loaded load(GeneratedProjectModel model, DomainStorage storage, File snapshot,
                              Consumer<String> log) throws Exception {
        return materialize(model, storage, project(model, storage, snapshot), log);
    }

    /** Build the editable run from the uncurated projection, without another file read. */
    public static Loaded materialize(GeneratedProjectModel model, DomainStorage storage,
                                     Projection projection, Consumer<String> log) throws Exception {
        Consumer<String> say = log == null ? ignored -> { } : log;
        String stale = staleWarning(model, storage, projection.file());
        List<WikidataDynamicObject> objects = projection.objects();

        GeneratedProjectModel run = model.copy();
        Canonicalization.apply(run, objects, GenerationLog.of(say));
        DescriptiveVocabularyBuild.apply(run, objects, GenerationLog.of(say));

        GenerationPipeline pipeline = new GenerationPipeline();
        GeneratedViewableRuntime runtime = pipeline.buildRuntime(run);
        List<Viewable> instances = pipeline.materialize(runtime, objects, say);
        return new Loaded(new GenerationRun(run, 0, pipeline.plan(run), objects, runtime,
                instances, null, projection.loadedDeclarations(),
                GenerationRun.Quality.completeQuality(), List.of(),
                GenerationRun.SelfReferenceAudit.restored(projection.selfReferences()),
                GenerationRun.OwnedCompositionAudit.notRun(),
                GenerationRun.KindClassificationAudit.notRun(),
                GenerationRun.ProjectionAudit.notRun())
                // The instances came from the model the snapshot's Save recorded, not the
                // one they are mapped through here.
                .generatedFrom(storage.savedSnapshotSignature(model.name()))
                .withTemplateGroups(projection.templateGroups()),
                projection, stale);
    }

    /** The registry records the model a served snapshot was generated from; a different
     *  current model may not match its fields. */
    private static String staleWarning(GeneratedProjectModel model, DomainStorage storage,
                                       File snapshot) {
        try {
            File want = snapshot.getCanonicalFile();
            for (DatasetRegistry.Dataset dataset
                    : DatasetRegistry.load(storage.registryFile()).datasets()) {
                if (dataset.snapshotPath().isBlank()
                        || !new File(dataset.snapshotPath()).getCanonicalFile().equals(want)) {
                    continue;
                }
                return DomainSave.signaturesDisagree(
                        dataset.modelSignature(), DomainSave.signature(model))
                        ? "The instances in " + snapshot.getPath() + " were generated from a "
                                + "different model version than the current model. Fields may "
                                + "not match; generate again to refresh them."
                        : null;
            }
        } catch (Exception unreadableRegistry) {
            return null;
        }
        return null;
    }
}
