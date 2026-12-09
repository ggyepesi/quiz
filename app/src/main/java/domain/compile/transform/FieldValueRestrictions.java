package domain.compile.transform;

import wikidata.WikidataIds;

import domain.compile.CompiledClass;
import domain.compile.CompiledField;
import domain.compile.CompiledProjectModel;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.EdgeMembershipMode;
import domain.config.EntityBound;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Enforces a field's {@code allowedQids} restriction on the extracted pool: a field
 * whose value(s) must come from a fixed QID set (e.g. the auto-injected {@code
 * target} field, restricted to the membership's Academy-Award categories) keeps only
 * values in that set. The query layer doesn't yet apply {@code allowedQids}, so a
 * generic relation like P1411 ("nominated for", shared by the Grammys) would
 * otherwise leak non-membership targets (e.g. Grammy categories) into the field. A
 * cheap in-memory prune after extraction; the values are already loaded.
 */
public final class FieldValueRestrictions {

    private FieldValueRestrictions() {}

    public static void apply(GeneratedProjectModel project,
                             Collection<WikidataDynamicObject> pool) {
        if (project == null || pool == null) {
            return;
        }
        for (GeneratedClassModel clazz : project.classes()) {
            for (GeneratedFieldModel f : clazz.fields()) {
                Set<String> allowed = allowedQids(project, f);
                if (allowed.isEmpty()) {
                    continue;
                }
                for (WikidataDynamicObject o : pool) {
                    if (o != null && clazz.className().equals(o.typeName())) {
                        prune(o, f.name(), allowed);
                    }
                }
            }
        }
    }

    /** Compiled-model overload — reuses the same {@code prune} logic, so pruning
     *  is identical; only the model read differs. */
    public static void apply(CompiledProjectModel project,
                             Collection<WikidataDynamicObject> pool) {
        if (project == null || pool == null) {
            return;
        }
        for (CompiledClass clazz : project.classes()) {
            for (CompiledField f : clazz.ownFields()) {
                Set<String> allowed;
                if (f.edgeMembership() == EdgeMembershipMode.SELECTED_POPULATION) {
                    var target = project.findClass(f.configuredEntityClassName()).orElseThrow();
                    var bound = target.membership();
                    allowed = exactQids(bound.resolved(project.findSelection(bound.selectionName()).orElse(null)),
                            clazz.className() + "." + f.name(), target.className());
                } else {
                    allowed = clean(f.source().allowedQids());
                }
                if (allowed.isEmpty()) {
                    continue;
                }
                for (WikidataDynamicObject o : pool) {
                    if (o != null && clazz.className().equals(o.typeName())) {
                        prune(o, f.name(), allowed);
                    }
                }
            }
        }
    }

    private static void prune(WikidataDynamicObject o, String field, Set<String> allowed) {
        Object v = o.get(field);
        if (v instanceof Collection<?> col) {
            List<Object> kept = new ArrayList<>();
            for (Object item : col) {
                if (allowedValue(item, allowed)) {
                    kept.add(item);
                }
            }
            if (kept.isEmpty()) {
                o.remove(field);
            } else if (kept.size() == 1) {
                o.put(field, kept.get(0));
            } else {
                o.put(field, kept);
            }
        } else if (v != null && !allowedValue(v, allowed)) {
            o.remove(field);
        }
    }

    private static boolean allowedValue(Object v, Set<String> allowed) {
        // Only entity-valued items carry a QID; non-entity values aren't restricted.
        return !(v instanceof WikidataDynamicObject w) || allowed.contains(w.qid());
    }

    /**
     * The normalized authored vocabulary for one field. Package-visible so every
     * acquisition path applies the same restriction before publishing a value; a
     * semantic reload must not restore values that this transform already removed.
     */
    static Set<String> allowedQids(GeneratedProjectModel project, GeneratedFieldModel field) {
        if (field != null && field.edgeMembership() == EdgeMembershipMode.SELECTED_POPULATION) {
            return exactQids(EdgeMembershipMode.exactPopulation(project, field.entityClassName()),
                    field.name(), field.entityClassName());
        }
        return field == null || field.mapping() == null
                ? Set.of() : clean(field.mapping().allowedQids());
    }

    /** The validator refuses this configuration before Build; the message still names
     *  the field and class in case an unvalidated model gets here. */
    private static Set<String> exactQids(EntityBound bound, String field, String className) {
        if (bound.kind() != EntityBound.Kind.EXPLICIT) {
            throw new IllegalStateException(field + " accepts only the selected population of "
                    + className + ", but " + className + " has no exact selected population.");
        }
        return Set.copyOf(bound.qids());
    }

    private static Set<String> clean(Set<String> qids) {
        Set<String> out = new LinkedHashSet<>();
        if (qids != null) {
            for (String q : qids) {
                if (q == null) {
                    continue;
                }
                q = q.trim();
                int slash = q.lastIndexOf('/');
                if (slash >= 0) {
                    q = q.substring(slash + 1);
                }
                if (WikidataIds.isQid(q)) {
                    out.add(q);
                }
            }
        }
        return out;
    }
}
