package domain.config;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;

/** Resolves live model references into the effective configuration used by a project. */
public final class ModelImportResolver {
    @FunctionalInterface
    public interface Repository {
        GeneratedProjectModel load(String modelName) throws Exception;
    }

    private ModelImportResolver() { }

    public static GeneratedProjectModel resolve(
            GeneratedProjectModel authored, Repository repository) {
        return resolve(authored, repository, null);
    }

    /**
     * Resolves imports and adds the system datasource classes declared by {@code system},
     * which every project has without an import. A project's own or imported declaration of
     * the same class or provider takes precedence.
     */
    public static GeneratedProjectModel resolve(
            GeneratedProjectModel authored, Repository repository, GeneratedProjectModel system) {
        return resolveImports(authored, repository, new ArrayDeque<>(), systemDatasourceClasses(system));
    }

    static void addSystemDatasourceClasses(GeneratedProjectModel target, GeneratedProjectModel system) {
        if (!DatasourceClass.SYSTEM_MODEL.equalsIgnoreCase(target.name())) {
            target.systemDatasourceClasses(systemDatasourceClasses(system));
        }
    }

    private static List<DatasourceClass> systemDatasourceClasses(GeneratedProjectModel system) {
        return system == null ? GeneratedProjectModelStore.packagedDatasourceClasses()
                : system.datasourceClasses().stream()
                        .filter(declaration -> !declaration.isImported())
                        .map(declaration -> declaration.importedFrom(system.name())).toList();
    }

    private static void importDatasourceClass(GeneratedProjectModel target,
            DatasourceClass declaration, String modelName) {
        var imported = declaration.importedFrom(modelName);
        if (!imported.equals(target.findDatasourceClass(declaration.name()))) {
            target.replaceDatasourceClass(null, imported);
        }
        target.addImport(new ModelImport(modelName, java.util.List.of(declaration.name())));
    }

    private static GeneratedProjectModel resolveImports(GeneratedProjectModel authored,
            Repository repository, ArrayDeque<String> stack, List<DatasourceClass> system) {
        if (authored == null) throw new IllegalArgumentException("Project model is required");
        GeneratedProjectModel effective = authored.copy();
        effective.systemDatasourceClasses(system);
        if (authored.imports().isEmpty()) return effective;
        if (repository == null) throw new IllegalStateException(
                "A model repository is required for imports");

        for (ModelImport reference : authored.imports()) {
            if (reference == null || !reference.complete()) {
                throw new IllegalStateException("Incomplete model import");
            }
            String key = reference.modelName().toLowerCase(java.util.Locale.ROOT);
            if (stack.contains(key)) {
                throw new IllegalStateException("Cyclic model import: "
                        + String.join(" -> ", stack) + " -> " + reference.modelName());
            }
            GeneratedProjectModel source;
            try {
                stack.addLast(key);
                source = resolveImports(repository.load(reference.modelName()), repository, stack, system);
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot resolve model '"
                        + reference.modelName() + "': " + failure.getMessage(), failure);
            } finally {
                if (!stack.isEmpty() && stack.getLast().equals(key)) stack.removeLast();
            }
            if (!source.isModel()) {
                throw new IllegalStateException("Imported project '" + source.name()
                        + "' is not a model");
            }
            if (!source.name().equalsIgnoreCase(reference.modelName())) {
                throw new IllegalStateException("Import names model '"
                        + reference.modelName() + "' but the resolved file contains '"
                        + source.name() + "'");
            }
            for (String className : reference.classNames()) {
                try {
                    DatasourceClass declaration = source.findDatasourceClass(className);
                    if (declaration != null && !declaration.isSystem()) {
                        importDatasourceClass(effective, declaration, reference.modelName());
                        continue;
                    }
                    ClassImportPlan plan = ClassImportPlan.of(source, effective, className);
                    LinkedHashSet<String> closure = new LinkedHashSet<>();
                    closure.add(className);
                    closure.addAll(plan.dependencyClassNames());
                    plan.apply(closure, ClassImportPlan.Ownership.IMPORT);
                } catch (IllegalStateException alreadyExplained) {
                    throw alreadyExplained;
                } catch (RuntimeException failure) {
                    // A class the import names but the model no longer has arrives here
                    // as an IllegalArgumentException from deep in the import plan. Only
                    // IllegalStateException is turned into an IOException by the loader,
                    // so unwrapped it escapes load() as a stack trace. What to DO about
                    // a model that moved under its importers is deliberately open; that
                    // is no reason for the failure to be illegible in the meantime.
                    throw new IllegalStateException("Cannot import "
                            + reference.modelName() + "." + className + ": "
                            + failure.getMessage(), failure);
                }
            }
        }
        return effective;
    }
}
