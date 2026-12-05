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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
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
                .filter(invert -> !project.findClass(invert.sourceType()).ownedClass()).toList(),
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

    /** Owned sources have acquired their fields and survived owner pruning by this point.
     * Rebuild the inverse from the current pool, after contextual target types have settled. */
    public static void applyOwnedSources(CompiledProjectModel project,
                                         Collection<WikidataDynamicObject> pool,
                                         GenerationLog log) {
        if (project == null) return;
        var inverts = derive(project).stream().filter(invert -> ownedSource(project, invert)).toList();
        if (inverts.isEmpty()) return;
        var members = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        members.addAll(pool);
        BiPredicate<WikidataDynamicObject, String> matches = (object, expected) -> members.contains(object)
                && hasClass(object, expected, project::isSameOrSubclass);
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

    private static boolean ownedSource(CompiledProjectModel project, InvertConstruct invert) {
        return project.findClass(invert.sourceType()).orElseThrow().classKind() == ClassKind.OWNED;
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
                String refField = forwardField(project, src, target.className(),
                        clean(back.mapping().propertyPid()),
                        clean(back.mapping().inverseField()));
                if (refField == null) {
                    continue;
                }
                // Use the RESOLVED class's actual name so the construct matches the
                // pool's stamped typeName (the Of-class label may differ in case).
                out.add(new InvertConstruct(
                        src.className(), refField, target.className(), back.name()));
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
                String refField = forwardField(project, src, target.className(),
                        clean(back.source().propertyPid()),
                        clean(back.source().inverseField()));
                if (refField == null) {
                    continue;
                }
                out.add(new InvertConstruct(
                        src.className(), refField, target.className(), back.name()));
            }
        }
        return out;
    }

    private static String forwardField(CompiledProjectModel project,
                                       CompiledClass src,
                                       String targetClass, String pid,
                                       String explicitField) {
        List<String> byProperty = new ArrayList<>();
        List<String> byClass = new ArrayList<>();
        for (CompiledField f : src.ownFields()) {
            if (!targetClass.equals(f.entityClassName())
                    && !project.mayRepresent(f.entityClassName(), targetClass)) {
                continue;
            }
            byClass.add(f.name());
            if (!pid.isBlank() && pid.equals(clean(f.source().propertyPid()))) {
                byProperty.add(f.name());
            }
        }
        return domain.config.InverseFieldResolution.resolve(
                explicitField, byClass, byProperty);
    }

    /** The forward field on {@code src} that references {@code targetClass} via the
     *  same property — the field whose references we invert. */
    private static String forwardField(GeneratedProjectModel project,
                                       GeneratedClassModel src,
                                       String targetClass, String pid,
                                       String explicitField) {
        List<String> byProperty = new ArrayList<>();
        List<String> byClass = new ArrayList<>();
        for (GeneratedFieldModel f : src.fields()) {
            if (!domain.config.InverseFieldResolution.referencesOwner(
                    project, f, targetClass)) {
                continue;
            }
            byClass.add(f.name());
            if (!pid.isBlank() && pid.equals(clean(f.mapping().propertyPid()))) {
                byProperty.add(f.name());
            }
        }
        return domain.config.InverseFieldResolution.resolve(
                explicitField, byClass, byProperty);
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
