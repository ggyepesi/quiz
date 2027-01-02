package domain.build;

import domain.config.ConfiguredLookup;
import domain.config.GeneratedFieldModel;
import domain.config.ClassSourceBindings;

import domain.runtime
        .WikidataDynamicObject;
import domain.config.GeneratedProjectModel;
import domain.config.OnDemandFields;
import domain.config.PopulationRankField;
import domain.config.ModelImport;
import domain.config.EntityBound;
import domain.config.GeneratedProjectModelStore;
import domain.config.PopulationSelection;
import domain.config.VocabularySelection;
import domain.compile.transform.DescriptiveVocabularyBuild;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What saving a domain would write, and what it would cost — the questions the save dialogs
 * ask before anything is written.
 *
 * <p>Each answer is a rule with a reason, and all of them lived inside a Swing method between
 * the confirmations they feed: which model actually goes to disk (not the one on screen), when
 * a snapshot no longer matches the model beside it, and which classes a narrow run would
 * silently erase from a wider one. None could be run.
 */
public final class DomainSave {

    private static final String SIGNATURE_VERSION = "model-v2:";

    private DomainSave() { }

    /**
     * The model as it is PERSISTED. A descriptive vocabulary (NomineeType, WorkGenre) is
     * derived from the data rather than authored, so it is written as an empty shell — still
     * declared, so a field targeting it still resolves and the tree still shows it, but with
     * no values, because values saved today are wrong tomorrow. Load re-derives them from the
     * snapshot, which is why stripping them cannot lose anything.
     *
     * <p>The argument is not modified: an editor is still showing it.
     */
    public static GeneratedProjectModel persistedModel(GeneratedProjectModel model) {
        if (model == null) return null;
        GeneratedProjectModel copy = model.copy();
        for (String name : DescriptiveVocabularyBuild.targets(copy)) {
            if (copy.findSelection(name) instanceof VocabularySelection vocabulary) {
                vocabulary.valueQids(new ArrayList<>());
            }
        }
        return copy;
    }

    /**
     * A fingerprint of everything in the model that can affect generated instances. This is
     * deliberately broader than the compiled Wikidata rule tree: post-extraction sources,
     * entity-kind rules and later semantic transforms are model configuration too, although
     * the rule compiler must omit them. Derived vocabulary VALUES are excluded through the
     * same persistence projection used on disk, so refreshing observed values does not make
     * the model appear to have changed.
     *
     * <p>Best effort: a model that cannot be compiled has no signature, and an empty
     * signature means no drift claim rather than a claim of drift.
     *
     * <p>Declaration identities are stable names for a declaration, minted per declaration and
     * carried on disk so a reference survives a rename. They say nothing about what a
     * model would GENERATE, and they are unique per constructed object, so hashing them
     * would make two structurally identical models sign differently and every run report
     * its own instances as stale.
     *
     * <p>Named explicitly rather than matched by shape: {@code operationId} and
     * {@code providerId} also end in "Id" and decide which provider runs which operation,
     * so a rule over the spelling would drop exactly the fields the fingerprint is for.
     */
    private static final java.util.Set<String> DECLARATION_IDENTITY_FIELDS = java.util.Set.of(
            "declarationId", "classDeclarationId", "contextClassDeclarationId",
            "entityDeclarationId",
            "baseClassId", "classId", "ownerClassId", "sourceClassId", "memberClassId",
            // "selectionId" is where a vocabulary reference's identity now lives: the
            // object's bound stopped being a pair of valueSelection fields and became
            // an EntityBound, which the subject carries too. The name followed the
            // field; the guard test is what noticed it had.
            "selectionId", "roleClassId", "representationClassId",
            // A graph keeps its start population and each node's admission population
            // by id beside the name, for the same reason a statement bound does.
            "populationSelectionId", "admissionPopulationSelectionId", "startClassId", "outputClassId",
            // A build step names the graph class it acts on. Build operations are left
            // out of the fingerprint whole (see signature); the name is listed so the
            // guard holds the list complete.
            "targetDeclarationId", "inputClassId",
            // A hierarchy scope names the class that declares its parent field.
            "parentClassId");

    /**
     * Configuration that never changes what generation produces, so editing it must not
     * report the instances stale. A graph's configuration decides which entities its
     * result accepts; that reaches generation only through an applied result's pending
     * identities, which a build tracks on its own. The build says how the project is run. Page maps are Discovery's link rules.
     * Before these were left out, editing a graph reported every instance stale, and a
     * build would have regenerated the whole project from Wikidata to answer it.
     */
    private static final java.util.Set<String> OUTSIDE_GENERATION =
            java.util.Set.of("graphSource", "importedGraphInputs", "transformationSource", "buildOperations",
                    "excludeFromQuiz", "groupMembersOnly", "publishInstances", "populationInputIds",
                    "collectionChart", "groupedMapTemplates", "groupedMapUses", "datasourceClasses", "recordAsCard",
                    "pageMaps", "webPageSources");

    /**
     * Values used while mapping raw snapshot data, but not while acquiring or storing it.
     * Normalize instead of removing them so models whose persisted value is already the
     * default keep their existing v2 signature.
     */
    private static final java.util.Set<String> MAPPING_ONLY_VALUES =
            java.util.Set.of("unit");

    /** The excluded names, so a guard test can hold this list complete. */
    public static java.util.Set<String> declarationIdentityFields() {
        return DECLARATION_IDENTITY_FIELDS;
    }

    public static String signature(GeneratedProjectModel model) {
        try {
            var generationModel = persistedModel(model);
            for (var clazz : generationModel.classes()) {
                var membership = ConfiguredLookup.acquisitionMembership(model, clazz);
                if (membership != null) {
                    ClassSourceBindings.alternativePopulationSource(clazz, null);
                    clazz.membership(membership);
                }
                clazz.fields().removeIf(field -> OnDemandFields.isOnDemand(field) || PopulationRankField.isRank(field));
                resolveLookupFields(model, clazz.fields());
            }
            // Imports that supply runtime datasource methods do not affect saved instances.
            generationModel.imports(generationModel.imports().stream().map(reference ->
                    new ModelImport(reference.modelName(), reference.classNames().stream()
                            .filter(name -> {
                                var declaration = generationModel.findDatasourceClass(name);
                                return declaration == null
                                        || !declaration.importedFrom().equalsIgnoreCase(reference.modelName());
                            }).toList())).filter(ModelImport::complete).toList());
            String json = withoutDeclarationIdentities(
                    new GeneratedProjectModelStore().generationJson(generationModel));
            if (!model.populationInputIds().isEmpty()) {
                // A selection's declaration ID is bookkeeping. Its resolved name
                // identifies the publication the project chose to acquire.
                json += "\nPublished population inputs " + model.populationInputIds().stream()
                        .map(model::findSelectionById)
                        .map(PopulationSelection.class::cast)
                        .map(PopulationSelection::name)
                        .distinct().sorted().toList();
            }
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(json.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : hash) out.append(String.format("%02x", b));
            return SIGNATURE_VERSION + out;
        } catch (Exception uncompilable) {
            return "";
        }
    }

    private static void resolveLookupFields(GeneratedProjectModel model, List<GeneratedFieldModel> fields) {
        fields.replaceAll(field -> ConfiguredLookup.acquisitionField(model, field));
        fields.forEach(field -> resolveLookupFields(model, field.fields()));
    }

    /** The same JSON with every declaration identity removed, at any depth. */
    private static String withoutDeclarationIdentities(String json) throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode tree = mapper.readTree(json);
        java.util.Set<String> materializedClasses = new java.util.LinkedHashSet<>();
        collectMaterializedClasses(tree, materializedClasses);
        strip(tree, materializedClasses);
        return mapper.writeValueAsString(tree);
    }

    private static void collectMaterializedClasses(
            com.fasterxml.jackson.databind.JsonNode node, java.util.Set<String> names) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object
                && "MATERIALIZED_TRANSFORM".equals(
                        object.path("populationMode").asText(""))) {
            String className = object.path("className").asText("").trim();
            if (!className.isBlank()) names.add(className);
        }
        node.forEach(child -> collectMaterializedClasses(child, names));
    }

    private static void strip(com.fasterxml.jackson.databind.JsonNode node,
                              java.util.Set<String> materializedClasses) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            if (object.get("mapping") instanceof com.fasterxml.jackson.databind.node.ObjectNode source
                    && source.path("qualifierItemLabel").asBoolean()) {
                // The same qualifier item is acquired. Saved items can supply text and evidence offline.
                object.put("type", "ENTITY");
                object.put("unclassedEntity", true);
                source.remove("qualifierItemLabel");
            }
            // A generated population is an OUTPUT of this project's build. Its rule and
            // producer affect generation; the QIDs it publishes do not feed the owner
            // back into its own upstream generation and must not make it stale forever.
            if (object.has("instanceQids") && (object.path("publishInstances").asBoolean()
                    || materializedClasses.contains(object.path("className").asText("")))) {
                object.remove("instanceQids");
            }
            object.remove(DECLARATION_IDENTITY_FIELDS);
            object.remove(OUTSIDE_GENERATION);
            for (String field : MAPPING_ONLY_VALUES) {
                if (object.has(field)) object.put(field, "");
            }
        }
        node.forEach(child -> strip(child, materializedClasses));
    }

    /**
     * Whether instances generated under {@code runSignature} would be saved stale beside
     * {@code modelToSave} — the model was edited after the run, so the snapshot no longer
     * matches the model written next to it. Unknown signatures make no claim.
     */
    public static boolean instancesWouldBeStale(
            String runSignature, GeneratedProjectModel modelToSave) {
        if (runSignature == null || runSignature.isBlank()) return false;
        String saving = signature(modelToSave);
        return signaturesDisagree(runSignature, saving);
    }

    /**
     * Whether two comparable, current-generation fingerprints disagree. Unversioned hashes
     * were produced by the former rule-tree-only algorithm and cannot be compared honestly
     * with a complete-model fingerprint; they become current the next time the domain is saved.
     */
    public static boolean signaturesDisagree(String first, String second) {
        return isCurrentSignature(first)
                && isCurrentSignature(second)
                && !first.equals(second);
    }

    private static boolean isCurrentSignature(String signature) {
        return signature != null && signature.startsWith(SIGNATURE_VERSION);
    }

    /**
     * The pool's direct class memberships, in the order they first appear.
     */
    public static Set<String> stampedTypes(Collection<WikidataDynamicObject> objects) {
        Set<String> types = new LinkedHashSet<>();
        if (objects == null) return types;
        for (WikidataDynamicObject object : objects) {
            if (object == null) continue;
            object.directClassNames().stream()
                    .filter(name -> !WikidataDynamicObject.isInternalClassName(name))
                    .forEach(types::add);
        }
        return types;
    }

    /**
     * Classes present in {@code onDisk} that {@code run} does not produce, and would
     * therefore be erased by overwriting the snapshot with it. A single-class run must not
     * silently replace a multi-class domain — that is what "Generate domain" is for.
     */
    public static List<String> typesDropped(
            Collection<WikidataDynamicObject> run, Collection<WikidataDynamicObject> onDisk) {
        return droppedClasses(stampedTypes(run), stampedTypes(onDisk));
    }

    static List<String> droppedClasses(Set<String> newTypes, Set<String> savedTypes) {
        Set<String> dropped = new LinkedHashSet<>(savedTypes);
        dropped.removeAll(newTypes);
        return List.copyOf(dropped);
    }
}
