package domain.config;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.constraint.GraphNodeCondition;
import domain.datasource.graph.constraint.GraphRelationAbsent;
import domain.datasource.graph.constraint.GraphRelationExists;
import domain.datasource.graph.constraint.GraphRelationReaches;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Persists a {@link GeneratedProjectModel} (the editable class/field config) to
 * JSON, so a model edited in the workbench can be saved alongside its generated
 * instances and rule tree.
 *
 * <p>Field-only visibility mirrors {@code RuleTreeSerializer}, so the model's
 * fluent accessors aren't mistaken for getters and each value is written once.</p>
 */
public final class GeneratedProjectModelStore {

    private final ObjectMapper mapper;

    private static final class PackagedDatasources {
        private static final List<DatasourceClass> CLASSES = load();

        private static List<DatasourceClass> load() {
            try (var json = GeneratedProjectModelStore.class.getResourceAsStream("datasources.model.json")) {
                if (json == null) throw new IOException("Packaged Datasources model is missing.");
                var model = new GeneratedProjectModelStore().mapper.readValue(json, GeneratedProjectModel.class);
                return model.localDatasourceClasses().stream()
                        .map(declaration -> declaration.fromSystemModel(model.name())).toList();
            } catch (IOException failure) {
                throw new IllegalStateException("Could not read the packaged Datasources model.", failure);
            }
        }
    }

    static List<DatasourceClass> packagedDatasourceClasses() {
        return PackagedDatasources.CLASSES;
    }

    public GeneratedProjectModelStore() {
        mapper = new ObjectMapper();
        mapper.setVisibility(
                PropertyAccessor.ALL,
                JsonAutoDetect.Visibility.NONE);
        mapper.setVisibility(
                PropertyAccessor.FIELD,
                JsonAutoDetect.Visibility.ANY);
        mapper.activateDefaultTypingAsProperty(
                BasicPolymorphicTypeValidator.builder()
                                             .allowIfSubType("domain.")
                                             .allowIfSubType("java.util")
                                             .build(),
                ObjectMapper.DefaultTyping.NON_FINAL,
                "@class");
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        // A model must serialize to the same bytes every time it is written. Map.copyOf
        // — which SourceRecipe.parameters is — iterates in an order the JVM randomizes
        // per process, so an untouched model produced a different file, and a different
        // SHA-256, on each restart. DomainSave.signature is that hash, so a domain could
        // report its instances stale purely because the workbench had been reopened.
        // Parameters are read by name and their order means nothing, so fixing it costs
        // nothing and makes the signature answer the question it claims to.
        mapper.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        // Persistence binds to the neutral graph contract here. Jackson annotations
        // must not leak into domain.datasource.graph, whose boundary test deliberately permits
        // only neutral foundations.
        mapper.addMixIn(GraphNodeCondition.class, GraphNodeConditionJson.class);
        mapper.addMixIn(GraphDiscoveryConfiguration.NextNode.class, GraphNextNodeJson.class);
        mapper.addMixIn(GraphDiscoveryConfiguration.LevelCutoff.class, GraphLevelCutoffJson.class);
    }

    private abstract static class GraphLevelCutoffJson {
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        String firstLevelQid;
    }

    private abstract static class GraphNextNodeJson {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        GraphRelationReaches repeatStop;

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        List<EntityRef> repeatValueOrder;

        @JsonInclude(JsonInclude.Include.NON_NULL)
        GraphDiscoveryConfiguration.LevelCutoff levelCutoff;

        @JsonInclude(JsonInclude.Include.NON_NULL)
        GraphDiscoveryConfiguration.MatchExpansion matchExpansion;
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = GraphRelationAbsent.class, name = "relation-absent"),
            @JsonSubTypes.Type(value = GraphRelationExists.class, name = "relation-exists"),
            @JsonSubTypes.Type(value = GraphRelationReaches.class, name = "relation-reaches"),
            @JsonSubTypes.Type(value = domain.datasource.graph.constraint.GraphRelationReachesUnder.class,
                    name = "relation-reaches-under"),
            @JsonSubTypes.Type(value = domain.datasource.graph.constraint.GraphNodeIsUnder.class,
                    name = "node-is-under")
    })
    private abstract static class GraphNodeConditionJson { }

    /**
     * A group template's records are rebuilt from the template on load and on every template
     * edit, and only the template is written. A change made to those records directly would
     * therefore disappear without a word, so a save refuses it and names the template. Both
     * sides pass through the same save normalization first, so only a real difference refuses.
     */
    public void refuseChangedGroupRecords(GeneratedProjectModel model) throws IOException {
        var templates = model.groupTemplates().stream().filter(template -> template.acquisition() != null).toList();
        if (templates.isEmpty()) return;
        var current = model.copy();
        var rebuilt = model.copy();
        rebuilt.restoreGroupRecords();
        normalizeForSave(current);
        normalizeForSave(rebuilt);
        var changed = new java.util.ArrayList<String>();
        for (var template : templates) {
            if (!mapper.writeValueAsString(current.groupRecord(template.id()))
                    .equals(mapper.writeValueAsString(rebuilt.groupRecord(template.id())))) {
                changed.add("“" + template.name() + "”");
            }
        }
        if (!changed.isEmpty()) {
            throw new IOException("Changes to the groups from the group template " + String.join(", ", changed)
                    + " would be lost, because those groups are defined by the template. "
                    + "Make the change in the group template, then save.");
        }
    }

    private static void normalizeForSave(GeneratedProjectModel model) {
        OwnedClassSemantics.synchronizeOwnerReferences(model);
        model.ensureDeclarationIdentities();
        PopulationSourceBindings.synchronize(model);
        ClassSourceBindings.synchronize(model);
        FieldSourceBindings.synchronizeForSave(model);
        // Bindings created above get their declaration identities, as on load.
        model.ensureDeclarationIdentities();
    }

    public void save(
            GeneratedProjectModel model,
            File file) throws IOException {

        if (model == null) {
            throw new IllegalArgumentException(
                    "model must not be null");
        }

        refuseChangedGroupRecords(model);
        OwnedClassSemantics.synchronizeOwnerReferences(model);
        model.ensureDeclarationIdentities();
        // Validate the project as loading will resolve it: with the system datasource classes,
        // which are never written into its file.
        GeneratedProjectModel resolved = model.copy();
        File storageRoot = file.getParentFile() == null ? null : file.getParentFile().getParentFile();
        File systemFile = systemDatasourceFile(storageRoot);
        var system = sameModelFile(file, systemFile) ? resolved : loadSystemDatasources(systemFile);
        try {
            ModelImportResolver.addSystemDatasourceClasses(resolved, system);
        } catch (IllegalStateException conflict) {
            throw new IOException(conflict.getMessage(), conflict);
        }
        normalizeForSave(resolved);
        GeneratedProjectModelValidator.ValidationResult validation =
                GeneratedProjectModelValidator.validate(resolved);

        if (!validation.valid()) {
            throw new IOException(
                    "Cannot save invalid model:"
                            + System.lineSeparator()
                            + validation.format());
        }

        PopulationSourceBindings.synchronize(model);
        ClassSourceBindings.synchronize(model);
        FieldSourceBindings.synchronizeForSave(model);
        model.ensureDeclarationIdentities();

        File parent = file.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }

        // A terminating newline, because these files are checked in: without one git
        // prints "\ No newline at end of file" against any change that touches the last
        // line, and POSIX tools treat the final line as truncated. "\n" rather than the
        // platform separator, so a model saved on Windows is byte-identical to the same
        // model saved here.
        //
        // The newline belongs to the FILE and not to toJson, which feeds
        // DomainSave.signature: changing that string would change the SHA-256 of every
        // model and make every saved domain read as stale.
        java.nio.file.Files.writeString(file.toPath(),
                mapper.writeValueAsString(model.withoutResolvedImports()) + "\n");
    }

    public String toJson(
            GeneratedProjectModel model) throws IOException {

        validateForSerialization(model);
        return mapper.writeValueAsString(model);
    }

    /**
     * The snapshot depends on the configured links, while the other domain supplies
     * the linked cards and their schema. Validate the resolved model before projecting
     * out those schema-only copies. Model imports still contribute to generation.
     */
    public String generationJson(GeneratedProjectModel model) throws IOException {
        validateForSerialization(model);
        var source = model.copy();
        source.declaredClasses().stream().filter(GeneratedClassModel::isReferenced)
                .toList().forEach(source::removeClass);
        return mapper.writeValueAsString(source);
    }

    private static void validateForSerialization(GeneratedProjectModel model) throws IOException {
        if (model == null) {
            throw new IllegalArgumentException(
                    "model must not be null");
        }

        normalizeForSave(model);
        GeneratedProjectModelValidator.ValidationResult validation =
                GeneratedProjectModelValidator.validate(model);

        if (!validation.valid()) {
            throw new IOException(
                    "Cannot serialize invalid model:"
                            + System.lineSeparator()
                            + validation.format());
        }
    }

    /** Compares authored values even while either model is incomplete or invalid. */
    public boolean sameConfiguration(GeneratedProjectModel first, GeneratedProjectModel second) {
        return mapper.valueToTree(first).equals(mapper.valueToTree(second));
    }

    /** Compares authored class settings without requiring a valid or complete declaration. */
    public boolean sameConfiguration(GeneratedClassModel first, GeneratedClassModel second) {
        return mapper.valueToTree(first).equals(mapper.valueToTree(second));
    }

    public GeneratedProjectModel load(
            File file) throws IOException {

        GeneratedProjectModel authored = loadRaw(file);
        File root = file.getParentFile() == null ? null : file.getParentFile().getParentFile();
        File systemFile = systemDatasourceFile(root);
        var system = sameModelFile(file, systemFile) ? authored : loadSystemDatasources(systemFile);
        ModelImportResolver.Repository models = name -> {
            if (root == null) throw new IOException("Model directory is unavailable");
            File source = dataset.DomainStorage.in(root).modelFileOf(name);
            if (source == null || !source.isFile()) {
                throw new IOException("Saved model not found: " + name);
            }
            return sameModelFile(source, systemFile) ? system : loadRaw(source);
        };
        GeneratedProjectModel effective;
        try {
            effective = ModelImportResolver.resolve(authored, models, system);
        } catch (IllegalStateException failure) {
            throw new IOException(failure.getMessage(), failure);
        }
        // A referenced domain's own configuration, with its imports, makes its classes
        // visible here. Its own references are not followed: only the classes reached
        // from this project are copied, so a cycle of references ends here.
        DomainReference.resolve(effective, name -> {
            File source = root == null ? null : dataset.DomainStorage.in(root).modelFileOf(name);
            if (source == null || !source.isFile()) return null;
            return ModelImportResolver.resolve(loadRaw(source), models, system);
        });
        return effective;
    }

    /** Adds the system datasource classes to a project created in memory, as loading it would. */
    public void addSystemDatasourceClasses(GeneratedProjectModel model, dataset.DomainStorage storage)
            throws IOException {
        try {
            ModelImportResolver.addSystemDatasourceClasses(model,
                    loadSystemDatasources(storage.modelFile(DatasourceClass.SYSTEM_MODEL)));
        } catch (IllegalStateException conflict) {
            throw new IOException(conflict.getMessage(), conflict);
        }
    }

    public GeneratedProjectModel constellationDemo(dataset.DomainStorage storage) throws IOException {
        var model = GeneratedProjectModel.constellationDemo();
        addSystemDatasourceClasses(model, storage);
        return model;
    }

    private static File systemDatasourceFile(File root) {
        return root == null ? null : dataset.DomainStorage.in(root).modelFile(DatasourceClass.SYSTEM_MODEL);
    }

    private static boolean sameModelFile(File file, File systemFile) throws IOException {
        return systemFile != null && systemFile.getCanonicalFile().equals(file.getCanonicalFile());
    }

    private GeneratedProjectModel loadSystemDatasources(File source) throws IOException {
        return source == null || !source.isFile() ? null : loadRaw(source);
    }

    GeneratedProjectModel loadRaw(File file) throws IOException {

        JsonNode tree = mapper.readTree(file);
        migrateRemovedCanonicalKind(tree);
        GeneratedProjectModel model = mapper.treeToValue(tree, GeneratedProjectModel.class);
        model.restoreGroupRecords();
        OwnedClassSemantics.migrateLegacy(model);
        model.ensureDeclarationIdentities();
        model.reconcileSourceBindingTargets();
        PopulationSourceBindings.synchronize(model);
        ClassSourceBindings.synchronize(model);
        StatementFieldSemantics.migrateLegacyObjectRoles(model);
        FieldSourceBindings.migrateOnLoad(model);
        model.ensureDeclarationIdentities();
        return model;
    }

    /**
     * One-way file migration for the discriminator removed from CanonicalSpec.
     * Class construction is authoritative now, so the old value carries no state
     * forward; removing it before binding lets old user-saved models load without
     * retaining a dead compatibility property on the Java model.
     */
    private static void migrateRemovedCanonicalKind(JsonNode node) {
        if (node == null) return;
        if (node instanceof ObjectNode object) {
            JsonNode canonical = object.get("canonical");
            if (canonical instanceof ObjectNode canonicalObject) {
                canonicalObject.remove("kind");
            }
        }
        node.forEach(GeneratedProjectModelStore::migrateRemovedCanonicalKind);
    }
}
