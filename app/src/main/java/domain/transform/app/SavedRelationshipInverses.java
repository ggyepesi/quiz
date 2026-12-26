package domain.transform.app;

import dataset.DomainStorage;
import domain.build.GenerationRun;
import domain.build.ProjectLoad;
import domain.compile.transform.InvertConstruct;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.OwnedComponents;
import domain.compile.transform.TransformEngine;
import domain.config.ConstructInventory;
import domain.config.DomainReference;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.MembershipPattern;
import domain.config.StatementMapFields;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSchema;

import java.io.File;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Projects the configured incoming links into the inspection pool only. */
final class SavedRelationshipInverses {
    private SavedRelationshipInverses() { }

    static void apply(GeneratedProjectModel project, DomainStorage storage, List<WikidataDynamicObject> pool,
            Function<String, FieldSchema> schemas, GenerationRun accepted) {
        var inverts = ModelInverts.derive(project).stream()
                .filter(invert -> storage != null && project.findClass(invert.sourceType()).isReferenced()).toList();
        var maps = new ArrayList<SavedMap>();
        for (var owner : project.classes()) {
            if (owner.isReferenced()) continue;
            for (var field : owner.fields()) {
                var source = StatementMapFields.savedSubject(project, owner, field);
                if (source != null && storage != null) maps.add(new SavedMap(owner, field, source));
            }
        }
        for (var use : project.groupedMapUses()) {
            var field = use.input(project);
            if (field == null) continue;
            var details = project.resolveClass(field.entityDeclarationId(), field.entityClassName());
            if (details == null || details.isReferenced()) continue;
            var endpoint = StatementMapFields.resolve(project, details).subject();
            var subject = project.findClass(endpoint.className());
            var forward = subject.effectiveFields(project).stream()
                    .filter(candidate -> candidate.name().equals(endpoint.fieldName())).findFirst().orElseThrow();
            maps.add(new SavedMap(use.owner(project), field, new StatementMapFields.SavedSubject(subject, forward)));
        }
        if (inverts.isEmpty() && maps.isEmpty()) return;
        Map<String, List<WikidataDynamicObject>> localById = new HashMap<>();
        pool.forEach(instance -> localById.computeIfAbsent(instance.getIdentifier(), key -> new ArrayList<>())
                .add(instance));
        Map<String, RelationshipSource> sourcesByDomain = new HashMap<>();
        Function<String, RelationshipSource> foreign = name -> sourcesByDomain.computeIfAbsent(
                name.toLowerCase(Locale.ROOT), ignored -> load(storage, name, accepted));
        Map<String, List<SavedSource>> sources = new HashMap<>();
        for (var invert : inverts) {
            var records = sources.computeIfAbsent(invert.sourceType(), type ->
                    inverseSources(project, type, localById, schemas, foreign));
            applyInverse(project, pool, invert, records, schemas);
        }
        for (var map : maps) {
            var source = map.source().owner().isReferenced()
                    ? DomainReference.ofReferencedClass(map.source().owner()) : null;
            var subjects = source == null ? pool
                    : foreign.apply(source.domainName()).objects();
            applyMap(project, map, source, subjects, pool, localById, schemas);
        }
    }

    private record SavedSource(WikidataDynamicObject fields, WikidataDynamicObject link, boolean subclassMember) { }

    private static List<SavedSource> inverseSources(GeneratedProjectModel project, String type,
            Map<String, List<WikidataDynamicObject>> localById, Function<String, FieldSchema> schemas,
            Function<String, RelationshipSource> foreign) {
        var declaration = project.findClass(type);
        var address = DomainReference.ofReferencedClass(declaration);
        var source = foreign.apply(address.domainName());
        var records = new ArrayList<SavedSource>();
        for (var original : source.objects()) {
            if (!isInstanceOf(original, address.className(), source.model())) continue;
            var fields = projectRecord(original, declaration, project, localById, schemas);
            var actual = source.model().isSameOrSubclass(original.typeName(), address.className())
                    ? new DomainReference(address.domainName(), original.typeName()) : address;
            boolean subclassMember = original.directClassNames().stream()
                    .anyMatch(claim -> !address.className().equals(claim)
                            && source.model().isSameOrSubclass(claim, address.className()));
            records.add(new SavedSource(fields, WikidataDynamicObject.domainReference(
                    original.getIdentifier(), original.getDisplayName(), actual), subclassMember));
        }
        return records;
    }

    private static void applyInverse(GeneratedProjectModel project, List<WikidataDynamicObject> pool,
            InvertConstruct invert, List<SavedSource> sources, Function<String, FieldSchema> schemas) {
        var target = project.findClass(invert.targetType());
        var field = target.fields().stream().filter(candidate -> candidate.name().equals(invert.backRefField()))
                .findFirst().orElseThrow();
        var sites = target.ownedClass() ? MembershipPattern.ownedBy(target, project) : List.<MembershipPattern.OwnedBy>of();
        Map<WikidataDynamicObject, LinkedHashSet<WikidataDynamicObject>> matches = new IdentityHashMap<>();
        for (var source : sources) {
            if (field.mapping().exactInverseSourceClass() && source.subclassMember()) continue;
            for (var owner : TransformEngine.forwardReferences(source.fields(), invert)) {
                matches.computeIfAbsent(owner, ignored -> new LinkedHashSet<>()).add(source.link());
            }
        }
        for (var owner : pool) {
            var links = matches.get(owner);
            if (!target.ownedClass() && isInstanceOf(owner, target.className(), project)) {
                showInverse(owner, field, links);
            }
            for (var site : sites) {
                if (!isInstanceOf(owner, site.ownerClass(), project)) continue;
                var component = owner.viewFieldValues().get(site.fieldName());
                if (component == null && links != null) {
                    var production = project.findClass(site.ownerClass()).fields().stream()
                            .filter(candidate -> candidate.name().equals(site.fieldName())).findFirst().orElseThrow();
                    var part = OwnedComponents.newPart(owner, target.className(), site.ownerClass(), production);
                    part.dynamicFieldSchema(schemas.apply(target.className()));
                    owner.runtimeFieldValue(site.fieldName(), part);
                    component = part;
                }
                if (component instanceof WikidataDynamicObject part) showInverse(part, field, links);
            }
        }
    }

    private static void showInverse(WikidataDynamicObject target, GeneratedFieldModel field,
            LinkedHashSet<WikidataDynamicObject> links) {
        if (!field.collection() && links != null && links.size() > 1) {
            throw new IllegalStateException(target.getDisplayName() + " has multiple values for "
                    + target.typeName() + "." + field.name() + ". Configure it as a collection.");
        }
        target.remove(field.name());
        target.runtimeFieldValue(field.name(), links == null ? null
                : field.collection() ? List.copyOf(links) : links.getFirst());
    }

    private record SavedMap(GeneratedClassModel owner, GeneratedFieldModel field, StatementMapFields.SavedSubject source) { }

    private static void applyMap(GeneratedProjectModel project, SavedMap map, DomainReference address,
                                 List<WikidataDynamicObject> originals, List<WikidataDynamicObject> pool,
                                 Map<String, List<WikidataDynamicObject>> localById, Function<String, FieldSchema> schemas) {
        var detailsType = project.resolveClass(map.field().entityDeclarationId(), map.field().entityClassName());
        Map<WikidataDynamicObject, Map<WikidataDynamicObject, WikidataDynamicObject>> reverse = new IdentityHashMap<>();
        for (var original : originals) {
            boolean subject = address == null ? isInstanceOf(original, map.source().owner().className(), project)
                    : original.directClassNames().contains(address.className());
            if (!subject || !(original.get(map.source().field().name()) instanceof Map<?, ?> entries)) continue;
            var key = address == null ? original
                    : WikidataDynamicObject.domainReference(original.getIdentifier(), original.getDisplayName(), address);
            for (var entry : entries.entrySet()) {
                if (!(entry.getKey() instanceof WikidataDynamicObject foreignKey)
                        || !(entry.getValue() instanceof WikidataDynamicObject details)) continue;
                boolean matches = address == null ? isInstanceOf(foreignKey, map.owner().className(), project)
                        : isLinkTo(foreignKey, project.name(), map.owner().className());
                if (!matches) continue;
                var local = localTarget(foreignKey.getIdentifier(), map.owner().className(), project, localById);
                if (local == null) continue;
                reverse.computeIfAbsent(local, ignored -> new LinkedHashMap<>()).put(key,
                        address == null ? details : projectRecord(details, detailsType, project, localById, schemas));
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
        projection.addQualifierSources(original.qualifierSources());
        projection.mergeCitedText(original.citedText());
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

    private record RelationshipSource(GeneratedProjectModel model, List<WikidataDynamicObject> objects) { }

    private static RelationshipSource load(DomainStorage storage, String name, GenerationRun accepted) {
        var snapshot = storage.snapshotFileOf(name);
        if (accepted != null && name.equalsIgnoreCase(accepted.modelSnapshot().name())) {
            return curatedSource(accepted.modelSnapshot(), accepted.dynamicObjects(),
                    snapshot, storage.savedInventory(name));
        }
        var model = storage.modelFileOf(name);
        if (!model.isFile() || !snapshot.isFile()) return new RelationshipSource(null, List.of());
        try {
            var configuration = new GeneratedProjectModelStore().load(model);
            var projection = ProjectLoad.project(configuration, storage, snapshot);
            return curatedSource(configuration, projection.objects(), snapshot, projection.savedInventory());
        } catch (java.io.IOException failure) {
            throw new UncheckedIOException("Could not read the saved relationships from " + name, failure);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not read the saved relationships from " + name, failure);
        }
    }

    private static RelationshipSource curatedSource(GeneratedProjectModel model, List<WikidataDynamicObject> objects,
            File snapshot, ConstructInventory savedInventory) {
        if (!DomainCatalog.hasCuration(snapshot)) return new RelationshipSource(model, objects);
        var curation = ManualCuration.forSnapshot(snapshot);
        curation.projectClasses(ConstructInventory.of(model), savedInventory);
        return new RelationshipSource(model, DomainCatalog.curatedInputs(model, objects, snapshot, curation));
    }
}
