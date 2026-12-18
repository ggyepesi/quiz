package domain.compile.transform;

import domain.compile.CompiledClass;
import domain.compile.CompiledField;
import domain.compile.CompiledProjectModel;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.ClassKind;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.InverseFieldResolution;
import domain.datasource.api.SourceExecutionPlan;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Turns a model's {@code production = INVERT} fields into {@link InvertConstruct}s,
 * so an inverse relationship is configured ON THE FIELD (not in a separate
 * Transform file) and applied automatically after generation. A field {@code
 * C.back} with production INVERT, referencing class {@code S} via property {@code
 * P}, is the reverse of the forward field on {@code S} that references {@code C}
 * via the same {@code P} (e.g. {@code Category.nominees} ↔
 * {@code Oscarnominations.categories}, both P1411). The invert then walks the
 * already-generated forward references and fills {@code C.back} in memory.
 */
public final class ModelInverts {

    private ModelInverts() {}

    /** Apply inverses whose source records are available before owned-part finalization. */
    public static void apply(GeneratedProjectModel project,
                             Collection<WikidataDynamicObject> pool,
                             GenerationLog log) {
        if (project != null) apply(derive(project).stream()
                .filter(invert -> !invert.readsOwnedPath() && !project.findClass(invert.sourceType()).ownedClass()).toList(),
                project::isSameOrSubclass, pool, log);
    }

    /** Compiled-model overload — same invert application, compiled derivation. */
    public static void apply(CompiledProjectModel project,
                             Collection<WikidataDynamicObject> pool,
                             GenerationLog log) {
        if (project != null) apply(derive(project).stream()
                .filter(invert -> !ownedSource(project, invert)).toList(),
                project::isSameOrSubclass, pool, log);
    }

    /** Rebuild links from the current owned records to already typed targets.
     * Returns whether owned-source inverses are configured for this project. */
    static boolean applyOwnedSources(CompiledProjectModel project,
                                     Collection<WikidataDynamicObject> pool,
                                     GenerationLog log) {
        if (project == null) return false;
        var inverts = ownedInverts(project);
        if (inverts.isEmpty()) return false;
        rebuild(inverts, project::isSameOrSubclass, pool, log);
        return true;
    }

    /** A late Build edit can remove forward links, so the affected inverses need a fresh read. */
    public static void refreshFrom(GeneratedProjectModel project, Collection<WikidataDynamicObject> pool,
            Set<SourceExecutionPlan.Field> changed) {
        if (changed.isEmpty()) return;
        var inverts = derive(project).stream().filter(invert -> changed.stream().anyMatch(field ->
                (project.isSameOrSubclass(field.className(), invert.sourceType())
                        || project.isSameOrSubclass(invert.sourceType(), field.className()))
                        && (invert.refField().equals(field.path())
                            || invert.refField().startsWith(field.path() + ".")))).toList();
        if (!inverts.isEmpty()) rebuild(inverts, project::isSameOrSubclass, pool, null);
    }

    public static void applyReferencedSources(GeneratedProjectModel project, List<InvertConstruct> inverts,
            Collection<WikidataDynamicObject> pool) {
        rebuild(inverts, project::isSameOrSubclass, pool, null);
    }

    private static void rebuild(List<InvertConstruct> inverts,
            BiPredicate<String, String> isSameOrSubclass,
            Collection<WikidataDynamicObject> pool, GenerationLog log) {
        var members = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        members.addAll(pool);
        BiPredicate<WikidataDynamicObject, String> matches = (object, expected) -> members.contains(object)
                && hasClass(object, expected, isSameOrSubclass);
        var engine = new TransformEngine();
        for (var invert : inverts) {
            for (var object : pool) {
                if (object != null && matches.test(object, invert.targetType())) {
                    object.remove(invert.backRefField());
                }
            }
            engine.applyInvert(pool, invert, matches, false);
            logInvert(invert, log);
        }
    }

    /** Give already typed forward targets the same pruning and materialization as other
     * members. Inverse links and owner references cannot bring a removed source back. */
    public static void includeOwnedTargets(GeneratedProjectModel model, CompiledProjectModel project,
            List<WikidataDynamicObject> pool) {
        var inverts = ownedInverts(project);
        if (inverts.isEmpty()) return;
        Set<WikidataDynamicObject> present = Collections.newSetFromMap(new IdentityHashMap<>());
        present.addAll(pool);
        Set<WikidataDynamicObject> excluded = Collections.newSetFromMap(new IdentityHashMap<>());
        excluded.addAll(OwnedComponents.orphanedParts(model, pool));
        List<WikidataDynamicObject> admitted = new ArrayList<>();
        for (var invert : inverts) {
            for (var source : pool) {
                if (source == null || excluded.contains(source)
                        || !hasClass(source, invert.sourceType(), project::isSameOrSubclass)) continue;
                for (var target : TransformEngine.forwardReferences(source, invert)) {
                    if (!target.isPart()
                            && hasClass(target, invert.targetType(), project::isSameOrSubclass)
                            && present.add(target)) admitted.add(target);
                }
            }
        }
        pool.addAll(admitted);
    }

    private static List<InvertConstruct> ownedInverts(CompiledProjectModel project) {
        return derive(project).stream().filter(invert -> ownedSource(project, invert)).toList();
    }

    private static boolean ownedSource(CompiledProjectModel project, InvertConstruct invert) {
        return invert.readsOwnedPath()
                || project.findClass(invert.sourceType()).orElseThrow().classKind() == ClassKind.OWNED;
    }

    private static void apply(List<InvertConstruct> inverts,
                              BiPredicate<String, String> isSameOrSubclass,
                              Collection<WikidataDynamicObject> pool,
                              GenerationLog log) {
        if (inverts.isEmpty()) {
            return;
        }
        TransformEngine engine = new TransformEngine();
        for (InvertConstruct c : inverts) {
            engine.applyInvert(pool, c, (object, expected) -> hasClass(object, expected, isSameOrSubclass));
            logInvert(c, log);
        }
    }

    private static boolean hasClass(WikidataDynamicObject object, String expected,
                                    BiPredicate<String, String> isSameOrSubclass) {
        return object.directClassNames().stream().anyMatch(actual -> isSameOrSubclass.test(actual, expected));
    }

    private static void logInvert(InvertConstruct invert, GenerationLog log) {
        if (log != null) log.message("Invert " + invert.sourceType() + "." + invert.refField()
                + " -> " + invert.targetType() + "." + invert.backRefField() + "\n");
    }

    public static List<InvertConstruct> derive(GeneratedProjectModel project) {
        List<InvertConstruct> out = new ArrayList<>();
        if (project == null) {
            return out;
        }
        for (GeneratedClassModel target : project.classes()) {
            for (GeneratedFieldModel back : target.fields()) {
                if (back == null
                        || back.mapping().productionKind() != FieldProductionKind.INVERT) {
                    continue;
                }
                String sourceType = back.entityClassName();        // S (referenced class)
                if (sourceType == null || sourceType.isBlank()) {
                    continue;
                }
                GeneratedClassModel src = project.findClass(sourceType);
                if (src == null) {
                    continue;
                }
                String refField = InverseFieldResolution.resolve(clean(back.mapping().inverseField()),
                        clean(back.mapping().propertyPid()),
                        InverseFieldResolution.forwardFields(project, src.className(), target.className()));
                if (refField == null) {
                    continue;
                }
                // Use the RESOLVED class's actual name so the construct matches the
                // pool's stamped typeName (the Of-class label may differ in case).
                out.add(new InvertConstruct(
                        src.className(), refField, target.className(), back.name(), back.collection()));
            }
        }
        return out;
    }

    /** Compiled-model overload of {@link #derive(GeneratedProjectModel)}. The
     *  compiled entityClassName is already resolved to the actual class name, so
     *  the source lookup and forward-field match are on resolved names. */
    public static List<InvertConstruct> derive(CompiledProjectModel project) {
        List<InvertConstruct> out = new ArrayList<>();
        if (project == null) {
            return out;
        }
        for (CompiledClass target : project.classes()) {
            for (CompiledField back : target.ownFields()) {
                if (back.source().productionKind() != FieldProductionKind.INVERT) {
                    continue;
                }
                String sourceType = back.entityClassName();   // resolved class S
                if (sourceType.isBlank()) {
                    continue;
                }
                CompiledClass src = project.findClass(sourceType).orElse(null);
                if (src == null) {
                    continue;
                }
                String refField = InverseFieldResolution.resolve(clean(back.source().inverseField()),
                        clean(back.source().propertyPid()),
                        InverseFieldResolution.forwardFields(project, src.className(), target.className()));
                if (refField == null) {
                    continue;
                }
                out.add(new InvertConstruct(
                        src.className(), refField, target.className(), back.name(), back.collection()));
            }
        }
        return out;
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        s = s.trim();
        int slash = s.lastIndexOf('/');
        return slash >= 0 ? s.substring(slash + 1) : s;
    }
}
