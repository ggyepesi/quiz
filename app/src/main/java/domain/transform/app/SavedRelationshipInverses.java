package domain.transform.app;

import dataset.DomainStorage;
import domain.build.ProjectLoad;
import domain.compile.transform.ModelInverts;
import domain.config.DomainReference;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.StatementMapFields;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSchema;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Projects the configured incoming links from the owning snapshots into the inspection pool only. */
final class SavedRelationshipInverses {
    private SavedRelationshipInverses() { }

    static void apply(GeneratedProjectModel project, DomainStorage storage, List<WikidataDynamicObject> pool,
            Function<String, FieldSchema> schemas) {
        if (storage == null) return;
        var inverts = ModelInverts.derive(project).stream()
                .filter(invert -> project.findClass(invert.sourceType()).isReferenced()).toList();
        var maps = new ArrayList<SavedMap>();
        for (var owner : project.classes()) {
            if (owner.isReferenced()) continue;
            for (var field : owner.fields()) {
                var source = StatementMapFields.savedSubject(project, owner, field);
                if (source != null) maps.add(new SavedMap(owner, field, source));
            }
        }
        if (inverts.isEmpty() && maps.isEmpty()) return;
        Map<String, List<WikidataDynamicObject>> localById = new HashMap<>();
        pool.forEach(instance -> localById.computeIfAbsent(instance.getIdentifier(), key -> new ArrayList<>())
                .add(instance));
        var records = new ArrayList<>(pool);
        Map<String, List<WikidataDynamicObject>> foreign = new HashMap<>();
        for (String type : inverts.stream().map(invert -> invert.sourceType()).distinct().toList()) {
            var declaration = project.findClass(type);
            var address = DomainReference.ofReferencedClass(declaration);
            for (var original : foreign.computeIfAbsent(address.domainName(), name -> load(storage, name))) {
                if (!original.directClassNames().contains(address.className())) continue;
                records.add(projectRecord(original, declaration, project, localById, schemas));
            }
        }
        // The inverse rows are embedded in local cards. Only their endpoints can
        // navigate to another domain, and the rows never enter the product population.
        ModelInverts.applyReferencedSources(project, inverts, records);
        for (var invert : inverts) {
            for (var instance : pool) {
                if (instance.directClassNames().stream()
                        .noneMatch(type -> project.isSameOrSubclass(type, invert.targetType()))) continue;
                var value = instance.get(invert.backRefField());
                if (value == null) continue;
                instance.remove(invert.backRefField());
                instance.runtimeFieldValue(invert.backRefField(), value);
            }
        }
        for (var map : maps) {
            var source = DomainReference.ofReferencedClass(map.source().owner());
            applyMap(project, map, source, foreign.computeIfAbsent(source.domainName(), name -> load(storage, name)),
                    pool, localById, schemas);
        }
    }

    private record SavedMap(GeneratedClassModel owner, GeneratedFieldModel field, StatementMapFields.SavedSubject source) { }

    private static void applyMap(GeneratedProjectModel project, SavedMap map, DomainReference address,
                                 List<WikidataDynamicObject> originals, List<WikidataDynamicObject> pool,
                                 Map<String, List<WikidataDynamicObject>> localById, Function<String, FieldSchema> schemas) {
        var detailsType = project.resolveClass(map.field().entityDeclarationId(), map.field().entityClassName());
        Map<WikidataDynamicObject, Map<WikidataDynamicObject, WikidataDynamicObject>> reverse = new IdentityHashMap<>();
        for (var original : originals) {
            if (!original.directClassNames().contains(address.className())
                    || !(original.get(map.source().field().name()) instanceof Map<?, ?> entries)) continue;
            var key = WikidataDynamicObject.domainReference(original.getIdentifier(), original.getDisplayName(), address);
            for (var entry : entries.entrySet()) {
                if (!(entry.getKey() instanceof WikidataDynamicObject foreignKey)
                        || !(entry.getValue() instanceof WikidataDynamicObject details)
                        || !isLinkTo(foreignKey, project.name(), map.owner().className())) continue;
                var local = localTarget(foreignKey.getIdentifier(), map.owner().className(), project, localById);
                if (local == null) continue;
                reverse.computeIfAbsent(local, ignored -> new LinkedHashMap<>()).put(key,
                        projectRecord(details, detailsType, project, localById, schemas));
            }
        }
        for (var instance : pool) {
            if (!isInstanceOf(instance, map.owner().className(), project)) continue;
            instance.remove(map.field().name());
            instance.runtimeFieldValue(map.field().name(), reverse.get(instance));
        }
    }

    private static boolean isLinkTo(WikidataDynamicObject key, String domain, String type) {
        var reference = key.domainReference();
        return reference != null && reference.domainName().equalsIgnoreCase(domain) && reference.className().equals(type);
    }

    private static WikidataDynamicObject projectRecord(WikidataDynamicObject original,
            GeneratedClassModel declaration, GeneratedProjectModel project,
            Map<String, List<WikidataDynamicObject>> localById, Function<String, FieldSchema> schemas) {
        String type = declaration.className();
        var projection = new WikidataDynamicObject(original.getIdentifier(), original.getDisplayName());
        projection.type(type);
        projection.dynamicFieldSchema(schemas.apply(type));
        projection.wikidataStatementSources(original.wikidataStatementSources());
        projection.addPopulationSources(original.populationSources());
        for (var field : declaration.effectiveFields(project)) {
            Object raw = original.get(field.name());
            if (raw == null) continue;
            var target = field.type() == FieldType.ENTITY ? project.findClass(field.entityClassName()) : null;
            Object value = target == null ? raw : rebind(raw, target.className(), project, localById);
            if (value != null) projection.put(field.name(), value);
        }
        return projection;
    }

    private static Object rebind(Object raw, String type, GeneratedProjectModel project,
            Map<String, List<WikidataDynamicObject>> localById) {
        if (raw instanceof List<?> values) {
            return values.stream().map(value -> rebind(value, type, project, localById))
                    .filter(java.util.Objects::nonNull).toList();
        }
        if (!(raw instanceof WikidataDynamicObject value)) return null;
        var target = project.findClass(type);
        if (target.isReferenced()) {
            return WikidataDynamicObject.domainReference(value.getIdentifier(), value.getDisplayName(),
                    DomainReference.ofReferencedClass(target));
        }
        return localTarget(value.getIdentifier(), type, project, localById);
    }

    private static WikidataDynamicObject localTarget(String id, String type, GeneratedProjectModel project,
                                                     Map<String, List<WikidataDynamicObject>> localById) {
        return localById.getOrDefault(id, List.of()).stream()
                .filter(candidate -> isInstanceOf(candidate, type, project)).findFirst().orElse(null);
    }

    private static boolean isInstanceOf(WikidataDynamicObject instance, String type, GeneratedProjectModel project) {
        return instance.directClassNames().stream().anyMatch(actual -> project.isSameOrSubclass(actual, type));
    }

    private static List<WikidataDynamicObject> load(DomainStorage storage, String name) {
        var model = storage.modelFileOf(name);
        var entry = storage.find(name);
        var snapshot = entry == null || entry.snapshotPath().isBlank()
                ? storage.snapshotFile(name) : storage.registeredFile(entry.snapshotPath());
        if (!model.isFile() || !snapshot.isFile()) return List.of();
        try {
            var configuration = new GeneratedProjectModelStore().load(model);
            return ProjectLoad.project(configuration, storage, snapshot).objects();
        } catch (java.io.IOException failure) {
            throw new UncheckedIOException("Could not read the saved relationships from " + name, failure);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not read the saved relationships from " + name, failure);
        }
    }
}
