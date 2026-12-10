package domain.compile.transform;

import domain.datasource.schema.FieldType;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import domain.config.DomainReference;
import domain.config.EntityRepresentations;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Resolves and enforces configured entity-field types on the dynamic graph. */
public final class EntityFieldTypeConstraints {
    private EntityFieldTypeConstraints() { }

    /** @return the number of incompatible field values removed. */
    public static int apply(GeneratedProjectModel project,
                            Collection<WikidataDynamicObject> pool,
                            GenerationLog log) {
        int removed = normalize(project, pool, true);
        if (removed > 0 && log != null) {
            log.message("Removed " + removed
                    + " entity-field value(s) whose configured types were incompatible.\n");
        }
        return removed;
    }

    /** Rebind saved bare links in memory. Keep unresolved values for the load diagnostics. */
    public static void resolveReferences(GeneratedProjectModel project,
                                         Collection<WikidataDynamicObject> pool) {
        normalize(project, pool, false);
    }

    private static int normalize(GeneratedProjectModel project,
                                 Collection<WikidataDynamicObject> pool,
                                 boolean prune) {
        if (project == null || pool == null) return 0;
        List<WikidataDynamicObject> graph = WikidataObjectGraph.reachable(pool);
        Map<String, List<WikidataDynamicObject>> targetsByQid = new HashMap<>();
        for (WikidataDynamicObject object : graph) {
            if (object.hasTypeStamp() && !object.isPart() && !object.isValueObject()
                    && WikidataIds.isQid(object.qid())) {
                targetsByQid.computeIfAbsent(object.qid(), ignored -> new ArrayList<>()).add(object);
            }
        }

        Map<GeneratedClassModel, List<GeneratedFieldModel>> fieldsByClass = new HashMap<>();
        int removed = 0;
        for (WikidataDynamicObject owner : graph) {
            var checkedFields = new HashSet<String>();
            for (GeneratedClassModel ownerClass : project.classesOf(
                    owner.directClassNames(), owner.typeName())) {
                var fields = fieldsByClass.computeIfAbsent(ownerClass,
                        type -> type.effectiveFields(project).stream()
                                .filter(field -> field != null && field.type() == FieldType.ENTITY)
                                .toList());
                for (GeneratedFieldModel field : fields) {
                    var target = project.findClass(field.entityClassName());
                    if (!checkedFields.add(field.name()) || target == null) continue;
                    removed += normalizeField(owner, field, target, project, targetsByQid, prune);
                }
            }
        }
        return removed;
    }

    private static int normalizeField(WikidataDynamicObject owner, GeneratedFieldModel field,
                                      GeneratedClassModel target, GeneratedProjectModel project,
                                      Map<String, List<WikidataDynamicObject>> targetsByQid,
                                      boolean prune) {
        String fieldName = field.name();
        Object value = owner.get(fieldName);
        if (value instanceof Collection<?> values) {
            List<Object> kept = new ArrayList<>(values.size());
            int removed = 0;
            boolean rebound = false;
            for (Object item : values) {
                Object normalized = normalizeValue(item, target, project, targetsByQid, prune);
                if (normalized == null && prune) {
                    removed++;
                } else {
                    kept.add(normalized);
                    rebound |= normalized != item;
                }
            }
            // A saved collection can hold both the bare copy and its typed target.
            if (rebound) kept = new ArrayList<>(new LinkedHashSet<>(kept));
            if (removed != 0 || rebound) {
                if (kept.isEmpty()) owner.remove(fieldName);
                else owner.put(fieldName, kept);
            }
            return removed;
        }
        if (value == null) return 0;
        Object normalized = normalizeValue(value, target, project, targetsByQid, prune);
        if (normalized == null) {
            owner.remove(fieldName);
            return 1;
        }
        if (normalized != value) owner.put(fieldName, normalized);
        return 0;
    }

    private static Object normalizeValue(Object value, GeneratedClassModel target,
                                         GeneratedProjectModel project,
                                         Map<String, List<WikidataDynamicObject>> targetsByQid,
                                         boolean prune) {
        if (value instanceof WikidataDynamicObject entity) {
            String expected = target.className();
            if (target.isReferenced()) {
                // A reference carries this field's foreign address. Never stamp or
                // repurpose the source entity, which may have a local card of its own.
                if (entity.navigationOnly()) {
                    return expected.equals(entity.typeKey()) || !prune ? entity : null;
                }
                if (!entity.getIdentifier().isBlank() && !entity.isPart() && !entity.isValueObject()) {
                    return WikidataDynamicObject.domainReference(entity.getIdentifier(),
                            entity.getDisplayName(), DomainReference.ofReferencedClass(target));
                }
                return prune ? null : value;
            }
            if (entity.navigationOnly()) {
                return prune ? null : value;
            }
            if (entity.hasTypeStamp()) {
                return !prune || EntityRepresentations.fieldAccepts(
                        project, expected, entity.directClassNames()) ? entity : null;
            }
            // An unclassified object can still carry an explicit reference identity.
            // Only a bare QID is eligible for resolution through the field's type.
            if (entity.typeKey().equals(entity.typeName()) && !entity.isPart()
                    && !entity.isValueObject()) {
                WikidataDynamicObject match = null;
                for (var candidate : targetsByQid.getOrDefault(entity.qid(), List.of())) {
                    if (!EntityRepresentations.fieldAccepts(
                            project, expected, candidate.directClassNames())) continue;
                    if (match == null) match = candidate;
                    else if (!match.typeKey().equals(candidate.typeKey())) return prune ? null : value;
                }
                if (match != null) return match;
            }
        }
        return prune ? null : value;
    }
}
