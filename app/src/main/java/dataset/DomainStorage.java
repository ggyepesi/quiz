package dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import domain.persistence.DatasetRegistry;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import domain.config.ConstructInventory;

/**
 * Where a named domain's files live, and how the registry records them.
 *
 * <p>All of this was private to {@code ModelBuilderFrame}: the rule turning a domain's name
 * into a folder key, the four paths derived from that key, which registered datasets can be
 * opened at all, what renaming a domain does to the files on disk, and what deleting one
 * leaves behind. None of it is about Swing, and none of it could be tested without a frame —
 * so the rename collision, the re-keying of a registry entry and the fallback after a delete
 * were all reasoned about by reading them.
 *
 * <p>The root directory is a parameter rather than a constant, which is the only reason this
 * can be exercised at all. {@link #inDefaultLocation()} supplies the real one.
 */
public final class DomainStorage {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final File root;

    private DomainStorage(File root) {
        this.root = Objects.requireNonNull(root, "A domain store needs a directory");
    }

    public static DomainStorage inDefaultLocation() {
        return new DomainStorage(new File(aux.Constants.wikidataDataDirectory));
    }

    public static DomainStorage in(File root) {
        return new DomainStorage(root);
    }

    /**
     * The folder key for a domain name: lowercase, letters and digits only. Two names that
     * differ only in punctuation or case therefore share a folder, which is why renaming
     * checks whether the destination already exists rather than assuming a new name is free.
     */
    public static String key(String name) {
        if (name == null || name.isBlank()) return "generated";
        String key = name.toLowerCase().replaceAll("[^a-z0-9]+", "");
        return key.isBlank() ? "generated" : key;
    }

    public File directory(String name) {
        return new File(root, key(name));
    }

    public File modelFile(String name) {
        return file(name, ".model.json");
    }

    public File ruleTreeFile(String name) {
        return file(name, ".ruletree.json");
    }

    public File snapshotFile(String name) {
        return file(name, ".snapshot.json");
    }

    /** One row of per-class member counts per save: the artifact that says whether the
     *  numbers moved. */
    public File countsFile(String name) {
        return file(name, ".counts.tsv");
    }

    public File constructManifestFile(String name) {
        return file(name, ".constructs.json");
    }

    /** Finalized graph kept only while generation still has to materialize it. */
    public File generationRecoveryFile(String name) {
        return file(name, ".generation-recovery.snapshot.json");
    }

    /** Model fingerprint and completeness carried beside the recovery graph. */
    public File generationRecoveryMetadataFile(String name) {
        return file(name, ".generation-recovery.json");
    }

    public File registryFile() {
        return new File(root, "datasets.json");
    }

    private File file(String name, String extension) {
        return new File(directory(name), key(name) + extension);
    }

    /**
     * The domains ModelBuilder can offer to open: every saved MODEL, whether or not it has
     * generated a snapshot yet. The dataset registry intentionally contains only complete
     * model/rule-tree/snapshot triples suitable for serving; using it as the editor's sole
     * catalogue made a newly configured domain disappear on restart until its first
     * generation. Model files are therefore the draft catalogue, while registry entries
     * retain their authored display names and order.
     *
     * <p>A dataset saved from a TransformApp working set has no model file, so it remains
     * excluded.
     */
    public List<String> modelBackedNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>(registry().datasets().stream()
                .filter(d -> d.isModelBacked())
                .map(DatasetRegistry.Dataset::name)
                .filter(n -> n != null && !n.isBlank())
                .toList());
        for (File model : modelFilesOnDisk()) {
            String name = modelName(model);
            if (!name.isBlank()) names.add(name);
        }
        return List.copyOf(names);
    }

    /** By name or by the folder key that name resolves to — a renamed entry answers to both. */
    public DatasetRegistry.Dataset find(String name) {
        if (name == null) return null;
        String key = key(name);
        for (DatasetRegistry.Dataset dataset : registry().datasets()) {
            if (name.equals(dataset.name()) || key.equals(dataset.key())) return dataset;
        }
        return null;
    }

    /** The model file the registry recorded, or the one the layout says it would be. */
    public File modelFileOf(String name) {
        DatasetRegistry.Dataset dataset = find(name);
        if (dataset != null && !dataset.modelPath().isBlank()) {
            return registeredFile(dataset.modelPath());
        }
        // A draft has no registry entry. Locate it by the name stored in the model
        // rather than assuming the display name and folder key have never diverged.
        List<File> claiming = new ArrayList<>();
        for (File candidate : modelFilesOnDisk()) {
            if (name != null && name.equals(modelName(candidate))) claiming.add(candidate);
        }
        if (claiming.size() == 1) {
            return claiming.get(0);
        }
        // Several models claim one name — a stale copy left beside its successor is
        // the usual reason. Taking whichever sorted first would open one of them and
        // then SAVE over it, silently making the arbitrary choice authoritative. The
        // model living where the layout says it should is the one this name means;
        // failing that, name nothing that exists, so the caller reports a missing
        // file instead of editing the wrong domain.
        File conventional = modelFile(name);
        for (File candidate : claiming) {
            if (candidate.equals(conventional)) return candidate;
        }
        return conventional;
    }

    /** Resolve absolute, workspace-relative and store-relative registry paths. */
    public File registeredFile(String path) {
        if (path == null || path.isBlank()) return null;
        Path recorded = Path.of(path).normalize();
        if (recorded.isAbsolute()) return recorded.toFile();
        Path directory = root.toPath().toAbsolutePath().normalize();
        // Existing saves prefix their file names with the relative store directory
        // (normally data/wikidata). Strip that prefix from the stored path and use
        // this store as the anchor even if the process has another store of its own.
        for (int start = 0; start < directory.getNameCount(); start++) {
            Path prefix = directory.subpath(start, directory.getNameCount());
            if (recorded.startsWith(prefix)) {
                return directory.resolve(prefix.relativize(recorded)).toFile();
            }
        }
        // A workspace-relative path outside this store: the workspace is an ancestor.
        for (Path anchor = directory.getParent(); anchor != null; anchor = anchor.getParent()) {
            File candidate = anchor.resolve(recorded).toFile();
            if (candidate.isFile()) return candidate;
        }
        return directory.resolve(recorded).toFile();
    }

    /**
     * Resolves the model ModelBuilder should open first. A remembered domain is a
     * convenience, never an authority: if it was renamed, deleted or never saved,
     * startup falls back to the ordinary default domain.
     */
    public File preferredModelFile(String rememberedName, String fallbackName) {
        if (rememberedName != null && !rememberedName.isBlank()) {
            File remembered = modelFileOf(rememberedName);
            if (remembered != null && remembered.isFile()) return remembered;
        }
        File fallback = modelFileOf(fallbackName);
        return fallback != null && fallback.isFile() ? fallback : null;
    }

    /** The model files claiming {@code name}, when more than one does — so a caller
     *  can say WHICH files collide rather than only that a name is unresolvable. */
    public List<File> modelFilesClaiming(String name) {
        List<File> claiming = new ArrayList<>();
        for (File candidate : modelFilesOnDisk()) {
            if (name != null && name.equals(modelName(candidate))) claiming.add(candidate);
        }
        return List.copyOf(claiming);
    }

    private List<File> modelFilesOnDisk() {
        File[] directories = root.listFiles(File::isDirectory);
        if (directories == null) return List.of();
        java.util.Arrays.sort(directories, java.util.Comparator.comparing(File::getName));
        List<File> models = new ArrayList<>();
        for (File directory : directories) {
            File[] files = directory.listFiles((dir, fileName) ->
                    fileName.endsWith(".model.json"));
            if (files == null) continue;
            java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
            for (File file : files) if (file.isFile()) models.add(file);
        }
        return models;
    }

    /**
     * Whether the saved project of this name is a model rather than a domain. Read from
     * the file, since the kind is the project's own answer and nothing else records it.
     * An unreadable or missing file is not a model: a copy source has to identify itself.
     */
    public boolean isModelKind(String name) {
        File model = modelFileOf(name);
        if (model == null || !model.isFile()) return false;
        try {
            return "MODEL".equalsIgnoreCase(
                    JSON.readTree(model).path("projectKind").asText("").trim());
        } catch (Exception unreadable) {
            return false;
        }
    }

    /** The saved models, in the order {@link #modelBackedNames()} gives them. */
    public List<String> modelKindNames() {
        return modelBackedNames().stream().filter(this::isModelKind).toList();
    }

    /** The saved domains, complementary to {@link #modelKindNames()}. */
    public List<String> domainKindNames() {
        return modelBackedNames().stream().filter(name -> !isModelKind(name)).toList();
    }

    /**
     * The models {@code projectName} may import a class from. Only models: importing is
     * using a model's class where it stands, and a domain does not own configuration on
     * another project's behalf. A project never imports from itself.
     */
    public List<String> importSourcesFor(String projectName) {
        String own = key(projectName == null ? "" : projectName);
        return modelBackedNames().stream()
                .filter(name -> !key(name).equals(own))
                .filter(this::isModelKind)
                .toList();
    }

    private static String modelName(File model) {
        if (model == null || !model.isFile()) return "";
        try {
            return JSON.readTree(model).path("name").asText("").trim();
        } catch (Exception unreadable) {
            // Do not offer a switch to a model that cannot even identify itself.
            return "";
        }
    }

    /**
     * Something to open after a domain or model is deleted, or null when nothing else is
     * saved. Drawn from {@link #modelBackedNames()} — the list the picker shows — rather
     * than the registry: a model that has never generated is not registered anywhere,
     * so a registry-only answer skips every model on disk and can be empty while the
     * picker plainly lists several.
     */
    public String anySavedNameOtherThan(String name) {
        String key = key(name == null ? "" : name);
        for (String candidate : modelBackedNames()) {
            if (candidate != null && !candidate.isBlank() && !key(candidate).equals(key)) {
                return candidate;
            }
        }
        return null;
    }

    /** What happened, so the caller can say so rather than guess from an exception. */
    public sealed interface Rename {
        /** Files moved (or there were none) and the registry entry, if any, now points here. */
        record Done(String name) implements Rename { }
        /** A different domain already occupies the destination folder. */
        record FolderTaken(File existing) implements Rename { }
        record Failed(Exception cause) implements Rename { }
    }

    /**
     * Moves a domain's folder and re-keys the files inside it, then points its registry entry
     * at the new name, key and paths. Nothing is destructive beyond the move: a domain with no
     * folder yet renames fine, and one with no registry entry simply has nothing to re-key —
     * the next save registers it.
     */
    public Rename rename(String from, String to) {
        String oldKey = key(from);
        String newKey = key(to);
        File oldDirectory = new File(root, oldKey);
        File newDirectory = new File(root, newKey);
        boolean move = !newKey.equals(oldKey);
        Path oldFolder = oldDirectory.toPath();
        Path newFolder = newDirectory.toPath();
        if (move && Files.exists(newFolder, LinkOption.NOFOLLOW_LINKS)) {
            return new Rename.FolderTaken(newDirectory);
        }
        List<String> movedFiles = new ArrayList<>();
        boolean folderMoved = false;
        byte[] originalModel = null;
        Path renamedModel = newFolder.resolve(newKey + ".model.json");
        boolean modelWritten = false;
        try {
            if (!from.equalsIgnoreCase(to)) requireNoProjectDependants(from);
            requireOrdinaryProjectFolder(from);
            Path originalFile = modelFile(from).toPath();
            ObjectNode model = null;
            if (Files.isRegularFile(originalFile)) {
                originalModel = Files.readAllBytes(originalFile);
                if (!(JSON.readTree(originalModel) instanceof ObjectNode saved)) {
                    throw new IOException("Could not read the project definition in " + originalFile);
                }
                model = saved.put("name", to);
            }
            if (move && oldDirectory.isDirectory()) {
                // Every file named after the project key belongs to it, including ones added
                // later; files named by a class or declaration id move with the folder as they are.
                List<String> suffixes = projectFileSuffixes(oldFolder, oldKey);
                for (String suffix : suffixes) {
                    Path existing = oldFolder.resolve(newKey + suffix);
                    if (Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                        return new Rename.FolderTaken(existing.toFile());
                    }
                }
                Files.move(oldFolder, newFolder);
                folderMoved = true;
                for (String suffix : suffixes) {
                    Path was = newFolder.resolve(oldKey + suffix);
                    if (Files.exists(was, LinkOption.NOFOLLOW_LINKS)) {
                        Files.move(was, newFolder.resolve(newKey + suffix));
                        movedFiles.add(suffix);
                    }
                }
            }
            if (model != null) {
                writeRenamedModel(renamedModel,
                        (JSON.writerWithDefaultPrettyPrinter().writeValueAsString(model) + "\n")
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                modelWritten = true;
            }
            reKey(oldKey, to);
            return new Rename.Done(to);
        } catch (Exception failure) {
            try {
                if (modelWritten) writeRenamedModel(renamedModel, originalModel);
                for (String suffix : movedFiles.reversed()) {
                    Files.move(newFolder.resolve(newKey + suffix), newFolder.resolve(oldKey + suffix));
                }
                if (folderMoved) Files.move(newFolder, oldFolder);
            } catch (IOException rollback) {
                failure.addSuppressed(rollback);
            }
            return new Rename.Failed(failure);
        }
    }

    /** The suffixes after {@code key} of the files in {@code folder} named after that key. */
    private static List<String> projectFileSuffixes(Path folder, String key) throws IOException {
        try (var files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.startsWith(key + "."))
                    .map(name -> name.substring(key.length())).sorted().toList();
        }
    }

    private static void writeRenamedModel(Path file, byte[] contents) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), ".project-name-", ".tmp");
        try {
            Files.write(temporary, contents);
            replaceAtomically(temporary.toFile(), file.toFile());
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void requireOrdinaryProjectFolder(String name) throws IOException {
        var conventional = modelFile(name);
        var saved = modelFileOf(name);
        if (Files.isSymbolicLink(directory(name).toPath())
                || !conventional.getCanonicalFile().equals(saved.getCanonicalFile())) {
            throw new IOException("The project files are outside " + directory(name).getPath() + ".");
        }
    }

    private void requireNoProjectDependants(String name) throws IOException {
        String target = key(name);
        List<String> dependants = new ArrayList<>();
        for (File file : modelFilesOnDisk()) {
            if (file.getParentFile().getName().equals(target)) continue;
            var project = JSON.readTree(file);
            if (java.util.stream.Stream.concat(
                    project.path("imports").findValuesAsText("modelName").stream(),
                    project.path("buildOperations").findValuesAsText("targetProjectName").stream())
                    .anyMatch(reference -> !reference.isBlank() && key(reference).equals(target))) {
                dependants.add(project.path("name").asText(file.getName()));
            }
        }
        if (!dependants.isEmpty()) {
            throw new IOException("“" + name + "” is used by " + String.join(", ", dependants)
                    + ". Update those projects' imports or build dependencies first.");
        }
    }

    /** True when an entry was found and updated; false when there was none to update. */
    public boolean reKey(String oldKey, String newName) throws IOException {
        DatasetRegistry registry = registry();
        for (DatasetRegistry.Dataset dataset : registry.datasets()) {
            if (oldKey.equals(dataset.key())) {
                dataset.name(newName);
                dataset.key(key(newName));
                dataset.modelPath(modelFile(newName).getPath());
                dataset.ruletreePath(ruleTreeFile(newName).getPath());
                dataset.snapshotPath(snapshotFile(newName).getPath());
                saveRegistry(registry);
                return true;
            }
        }
        return false;
    }

    /**
     * Every file of generated instances this project owns: the domain snapshot and any
     * graph annotation snapshots beside it. The model and the rule tree are
     * configuration and are never in this list.
     */
    public List<File> snapshotFiles(String name) {
        List<File> files = new ArrayList<>();
        File snapshot = snapshotFile(name);
        if (snapshot.isFile()) files.add(snapshot);
        File[] beside = directory(name).listFiles();
        if (beside != null) {
            List<File> graphs = new ArrayList<>();
            for (File file : beside) {
                if (file.isFile() && file.getName().endsWith(".graph.snapshot.json")) {
                    graphs.add(file);
                }
            }
            graphs.sort(java.util.Comparator.comparing(File::getName));
            files.addAll(graphs);
        }
        return List.copyOf(files);
    }

    /** Authored files and durable instance artifacts protected by a project save. */
    public List<File> savedProjectFiles(String name) {
        List<File> files = new ArrayList<>(List.of(
                modelFile(name), snapshotFile(name), constructManifestFile(name)));
        File[] sidecars = directory(name).listFiles(file -> {
            String filename = file.getName();
            return file.isFile() && (isOwnedSidecar(filename)
                    || filename.endsWith(".curation.json")
                    || filename.endsWith(".population.json")
                    || filename.endsWith(".publication.json"));
        });
        if (sidecars != null) {
            java.util.Arrays.sort(sidecars, java.util.Comparator.comparing(File::getName));
            files.addAll(List.of(sidecars));
        }
        return List.copyOf(files);
    }

    /** One saved inventory entry, regardless of how that construct is materialized. */
    public static final class SavedConstruct {
        public String declarationId = "";
        public String name = "";
        public ConstructInventory.Kind kind = ConstructInventory.Kind.CLASS;
        public String artifact = "";

        public SavedConstruct() { }

        SavedConstruct(ConstructInventory.Entry entry, String artifact) {
            declarationId = entry.declarationId();
            name = entry.name();
            kind = entry.kind();
            this.artifact = artifact == null ? "" : artifact;
        }
    }

    /** The exact construct list committed by the last successful Save domain/model. */
    public static final class ConstructManifest {
        public int version = 1;
        public List<SavedConstruct> constructs = new ArrayList<>();
        /** The signature of the model the saved snapshot's instances were generated from;
         *  blank when there is no snapshot or the save predates this record. */
        public String snapshotSignature = "";
    }

    /** The signature of the model that produced the saved snapshot, as its Save recorded. */
    public String savedSnapshotSignature(String projectName) {
        String signature = constructManifest(projectName).snapshotSignature;
        return signature == null ? "" : signature;
    }

    /** What the last build of a project did: each step, and every file it wrote. */
    public File buildManifestFile(String name) {
        return file(name, ".build.json");
    }

    /**
     * What one Generate step of a build produced, before any later step narrowed,
     * transformed or expanded it. The project snapshot is Save project's output, so a
     * reused Generate reads this file and never the snapshot later steps reshaped (#423).
     */
    public File generationStepFile(String projectName, String operationDeclarationId) {
        return new File(directory(projectName), key(operationDeclarationId)
                + ".generation.snapshot.json");
    }

    /** Model signature and requested identities beside a Generate step's output. */
    public File generationStepMetadataFile(String projectName, String operationDeclarationId) {
        return new File(directory(projectName), key(operationDeclarationId)
                + ".generation.json");
    }

    /** Declared output of one saved transformation, separate from the owner's snapshot. */
    public File materializedPopulationFile(String projectName, String classDeclarationId) {
        return new File(directory(projectName), key(classDeclarationId)
                + ".population.snapshot.json");
    }

    /**
     * Replaces {@code to} with {@code from} in one rename where the file system allows it,
     * so a reader sees the old file or the new one and never a half-written one.
     */
    public static void replaceAtomically(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(from.toPath(), to.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Inputs/signature beside a materialized population, for build staleness. */
    public File materializedPopulationMetadataFile(
            String projectName, String classDeclarationId) {
        return new File(directory(projectName), key(classDeclarationId)
                + ".population.json");
    }

    /**
     * The members a population selection publishes across the import boundary, separate
     * from the transformation output they were drawn from: a publication may also hold
     * memberships a later step added, such as a graph expansion.
     */
    public File publishedPopulationFile(String projectName, String selectionDeclarationId) {
        return new File(directory(projectName), key(selectionDeclarationId)
                + PUBLICATION);
    }

    /** Inputs/signature beside a published population, for import staleness. */
    public File publishedPopulationMetadataFile(
            String projectName, String selectionDeclarationId) {
        return new File(directory(projectName), key(selectionDeclarationId)
                + ".publication.json");
    }

    private static final String PUBLICATION = ".publication.snapshot.json";

    public ConstructManifest constructManifest(String name) {
        File file = constructManifestFile(name);
        if (!file.isFile()) return new ConstructManifest();
        try {
            ConstructManifest loaded = JSON.readValue(file, ConstructManifest.class);
            return loaded == null ? new ConstructManifest() : loaded;
        } catch (Exception unreadable) {
            return new ConstructManifest();
        }
    }

    /**
     * The inventory the last Save committed: what the saved snapshot's instances were
     * stamped against. Empty for a project saved before the manifest existed.
     */
    public ConstructInventory savedInventory(String projectName) {
        List<ConstructInventory.Entry> entries = new ArrayList<>();
        for (SavedConstruct saved : constructManifest(projectName).constructs) {
            if (saved == null || saved.kind == null || saved.declarationId == null
                    || saved.declarationId.isBlank() || saved.name == null
                    || saved.name.isBlank()) continue;
            entries.add(new ConstructInventory.Entry(saved.declarationId, saved.name, saved.kind,
                    saved.artifact != null
                            && saved.artifact.endsWith(".population.snapshot.json"),
                    saved.artifact != null && saved.artifact.endsWith(PUBLICATION)));
        }
        return ConstructInventory.of(entries);
    }

    /**
     * Makes the durable construct inventory exactly the current one and removes only
     * snapshot artifacts no current construct owns. The manifest is written last: it
     * never advertises a reconciliation that did not finish.
     */
    public List<File> reconcileConstructs(
            String projectName, ConstructInventory current) throws IOException {
        return reconcileConstructs(projectName, current, savedSnapshotSignature(projectName));
    }

    /** As {@link #reconcileConstructs(String, ConstructInventory)}, recording which model
     *  produced the snapshot now on disk. */
    public List<File> reconcileConstructs(String projectName, ConstructInventory current,
                                          String snapshotSignature) throws IOException {
        Objects.requireNonNull(current, "A save needs the current construct inventory");
        ConstructManifest next = new ConstructManifest();
        next.snapshotSignature = snapshotSignature == null ? "" : snapshotSignature;
        String mainSnapshot = snapshotFile(projectName).isFile()
                ? snapshotFile(projectName).getName() : "";
        String model = modelFile(projectName).getName();
        for (ConstructInventory.Entry entry : current.entries()) {
            String artifact = switch (entry.kind()) {
                case CLASS -> {
                    File population = materializedPopulationFile(
                            projectName, entry.declarationId());
                    yield entry.materializedPopulation() && population.isFile()
                            ? population.getName() : mainSnapshot;
                }
                case GRAPH -> {
                    File graph = new File(directory(projectName),
                            key(entry.name()) + ".graph.snapshot.json");
                    yield graph.isFile() ? graph.getName() : "";
                }
                case POPULATION -> {
                    File published = publishedPopulationFile(
                            projectName, entry.declarationId());
                    yield entry.publishedPopulation() && published.isFile()
                            ? published.getName() : model;
                }
                case SELECTION -> model;
            };
            SavedConstruct saved = new SavedConstruct(entry, artifact);
            next.constructs.add(saved);
        }

        List<File> obsolete = obsoleteConstructSnapshots(projectName, current);
        List<File> removed = new ArrayList<>();
        for (File file : obsolete) {
            if (Files.deleteIfExists(file.toPath())) removed.add(file);
        }
        File manifest = constructManifestFile(projectName);
        if (manifest.getParentFile() != null) manifest.getParentFile().mkdirs();
        JSON.writerWithDefaultPrettyPrinter().writeValue(manifest, next);
        return List.copyOf(removed);
    }

    /** Exact files Save will remove when the current inventory is committed. */
    public List<File> obsoleteConstructSnapshots(
            String projectName, ConstructInventory current) {
        Objects.requireNonNull(current, "A save needs the current construct inventory");
        ConstructManifest previous = constructManifest(projectName);
        java.util.Map<String, ConstructInventory.Entry> currentById = current.entries().stream()
                .collect(java.util.stream.Collectors.toMap(
                        ConstructInventory.Entry::declarationId,
                        java.util.function.Function.identity()));
        LinkedHashSet<File> obsolete = new LinkedHashSet<>();
        for (SavedConstruct was : previous.constructs) {
            ConstructInventory.Entry now = currentById.get(was.declarationId);
            String currentArtifact = now == null ? "" : switch (now.kind()) {
                case GRAPH -> key(now.name()) + ".graph.snapshot.json";
                case CLASS -> now.materializedPopulation()
                        ? key(now.declarationId()) + ".population.snapshot.json" : "";
                case POPULATION -> now.publishedPopulation()
                        ? key(now.declarationId()) + PUBLICATION : "";
                default -> "";
            };
            if (isOwnedSidecar(was.artifact)
                    && (now == null || !was.artifact.equals(currentArtifact))) {
                File artifact = new File(directory(projectName), was.artifact);
                obsolete.add(artifact);
                if (was.artifact.endsWith(".population.snapshot.json")) {
                    obsolete.add(new File(directory(projectName),
                            was.artifact.replace(".population.snapshot.json",
                                    ".population.json")));
                }
                if (was.artifact.endsWith(PUBLICATION)) {
                    obsolete.add(new File(directory(projectName),
                            was.artifact.replace(PUBLICATION, ".publication.json")));
                }
            }
        }
        // Legacy projects predate the manifest. The current graph declarations still
        // give the complete set of valid sidecar names, so old or renamed files can be
        // reconciled safely without treating every snapshot as disposable.
        Set<String> currentGraphFiles = current.entries().stream()
                .filter(entry -> entry.kind() == ConstructInventory.Kind.GRAPH)
                .map(entry -> key(entry.name()) + ".graph.snapshot.json")
                .collect(java.util.stream.Collectors.toSet());
        File[] sidecars = directory(projectName).listFiles((dir, filename) ->
                filename.endsWith(".graph.snapshot.json"));
        if (sidecars != null) {
            for (File sidecar : sidecars) {
                if (!currentGraphFiles.contains(sidecar.getName())) obsolete.add(sidecar);
            }
        }
        Set<String> currentPopulationFiles = current.entries().stream()
                .filter(entry -> entry.kind() == ConstructInventory.Kind.CLASS
                        && entry.materializedPopulation())
                .map(entry -> key(entry.declarationId()) + ".population.snapshot.json")
                .collect(java.util.stream.Collectors.toSet());
        File[] populations = directory(projectName).listFiles((dir, filename) ->
                filename.endsWith(".population.snapshot.json"));
        if (populations != null) {
            for (File sidecar : populations) {
                if (!currentPopulationFiles.contains(sidecar.getName())) {
                    obsolete.add(sidecar);
                    obsolete.add(new File(directory(projectName), sidecar.getName().replace(
                            ".population.snapshot.json", ".population.json")));
                }
            }
        }
        Set<String> currentPublications = current.entries().stream()
                .filter(entry -> entry.kind() == ConstructInventory.Kind.POPULATION
                        && entry.publishedPopulation())
                .map(entry -> key(entry.declarationId()) + PUBLICATION)
                .collect(java.util.stream.Collectors.toSet());
        File[] publications = directory(projectName).listFiles((dir, filename) ->
                filename.endsWith(PUBLICATION));
        if (publications != null) {
            for (File sidecar : publications) {
                if (!currentPublications.contains(sidecar.getName())) {
                    obsolete.add(sidecar);
                    obsolete.add(new File(directory(projectName), sidecar.getName().replace(
                            PUBLICATION, ".publication.json")));
                }
            }
        }
        return List.copyOf(obsolete);
    }

    private static boolean isOwnedSidecar(String artifact) {
        return artifact != null && (artifact.endsWith(".graph.snapshot.json")
                || artifact.endsWith(".population.snapshot.json")
                || artifact.endsWith(PUBLICATION))
                && !artifact.contains("/") && !artifact.contains("\\");
    }

    /** Removes the registry entry and the domain's folder. */
    public void delete(String name) throws IOException {
        delete(name, null);
    }

    /** Delete the exact files that were shown in the confirmation. */
    public void delete(String name, List<Path> confirmedPaths) throws IOException {
        requireOrdinaryProjectFolder(name);
        requireNoProjectDependants(name);
        var paths = projectPaths(name);
        if (confirmedPaths != null && !confirmedPaths.equals(paths)) {
            throw new IOException("The files for “" + name + "” changed. Review them before deleting.");
        }
        String key = key(name);
        DatasetRegistry registry = registry();
        registry.datasets().removeIf(dataset -> key.equals(dataset.key()));
        for (Path path : paths.reversed()) Files.delete(path);
        saveRegistry(registry);
    }

    /** The directory and every entry that deleting this project removes. */
    public List<Path> projectPaths(String name) throws IOException {
        Path directory = directory(name).toPath().toAbsolutePath().normalize();
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var paths = Files.walk(directory)) {
            return paths.sorted(Comparator.naturalOrder()).toList();
        }
    }

    private void saveRegistry(DatasetRegistry registry) throws IOException {
        Files.createDirectories(root.toPath());
        Path temporary = Files.createTempFile(root.toPath(), ".datasets-", ".tmp");
        try {
            registry.save(temporary.toFile());
            replaceAtomically(temporary.toFile(), registryFile());
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private DatasetRegistry registry() {
        try {
            return DatasetRegistry.load(registryFile());
        } catch (RuntimeException unreadable) {
            // A missing or corrupt registry means "nothing is registered", never a failure to
            // list the domain the reader already has open.
            return new DatasetRegistry();
        }
    }

}
