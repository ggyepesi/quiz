package domain.config;

import domain.compile.CompiledProjectModel;
import domain.datasource.schema.FieldType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Which forward field an INVERT reads, decided once.
 *
 * <p>Generation and validation both have to answer this, and answering it twice let
 * them disagree: the resolver preferred a property match and inverted happily, while
 * validation counted only class references and reported the same model ambiguous. A
 * model that generated correctly failed to validate.
 *
 * <p>Validation, the editor, and generation use the same path traversal and selection
 * rules for authored and compiled models.
 */
public final class InverseFieldResolution {

    private InverseFieldResolution() { }

    public record ForwardField(String path, String property) { }

    private record Reference(String name, String target, String property, boolean owned) { }

    public static List<ForwardField> forwardFields(GeneratedProjectModel project,
            String sourceClass, String inverseOwner) {
        var source = project.findClass(sourceClass);
        var destination = project.findClass(inverseOwner);
        var owningTypes = source != null && source.isReferenced() && OwnedClassSemantics.isOwnedClass(destination)
                ? OwnedClassSemantics.ownerClasses(project, destination).stream()
                        .map(GeneratedClassModel::className).toList()
                : List.of(inverseOwner);
        return forwardFields(sourceClass, target -> owningTypes.stream().anyMatch(type ->
                        target.equals(type) || EntityRepresentations.mayRepresent(project, target, type)),
                type -> {
                    var owner = project.findClass(type);
                    if (owner == null) return List.of();
                    return owner.effectiveFields(project).stream()
                            .filter(field -> field.type() == FieldType.ENTITY)
                            .map(field -> new Reference(field.name(), field.entityClassName(),
                                    field.mapping().propertyPid(), field.mapping().productionKind()
                                            == FieldProductionKind.OWNED_COMPONENT)).toList();
                });
    }

    public static List<ForwardField> forwardFields(CompiledProjectModel project,
            String sourceClass, String inverseOwner) {
        return forwardFields(sourceClass, target -> target.equals(inverseOwner)
                        || project.mayRepresent(target, inverseOwner),
                type -> project.findClass(type).stream().flatMap(owner -> owner.effectiveFields().stream())
                        .filter(field -> field.type() == FieldType.ENTITY)
                        .map(field -> new Reference(field.name(), field.entityClassName(),
                                field.source().propertyPid(), field.source().productionKind()
                                        == FieldProductionKind.OWNED_COMPONENT)).toList());
    }

    private static List<ForwardField> forwardFields(String sourceClass, Predicate<String> matches,
            Function<String, List<Reference>> fields) {
        List<ForwardField> paths = new ArrayList<>();
        collect(sourceClass, "", matches, fields, new HashSet<>(), paths);
        return List.copyOf(paths);
    }

    /** A nested forward path stays inside the producing instance's owned fields. */
    private static void collect(String type, String prefix, Predicate<String> matches,
            Function<String, List<Reference>> fields, Set<String> ancestors, List<ForwardField> paths) {
        if (!ancestors.add(type)) return;
        for (var field : fields.apply(type)) {
            if (field.target().isBlank()) continue;
            String path = prefix + field.name();
            if (matches.test(field.target())) paths.add(new ForwardField(path, field.property()));
            if (field.owned()) collect(field.target(), path + ".", matches, fields, ancestors, paths);
        }
        ancestors.remove(type);
    }

    public static String resolve(String explicitField, String property, List<ForwardField> fields) {
        // Nested paths are explicit. Adding an owned field must not change existing
        // inverses that rely on the unique direct reference or property match.
        List<ForwardField> candidates = explicitField.isBlank() ? fields.stream()
                .filter(field -> !field.path().contains(".")).toList() : fields;
        return resolve(explicitField, candidates.stream().map(ForwardField::path).toList(),
                property.isBlank() ? List.of() : candidates.stream()
                        .filter(field -> property.equals(field.property()))
                        .map(ForwardField::path).toList());
    }

    /**
     * @param explicitField    the author's declared inverse field, or blank
     * @param referencingOwner names of the forward fields that reference the inverse's
     *                         owning class, either directly or through a role that may be
     *                         contextually represented as that class. Representation is
     *                         therefore part of "references the owner" and can make a
     *                         blank inverse-field choice ambiguous; authors must then name
     *                         the intended field explicitly.
     * @param alsoMatchingPid  the subset of those that also carry the inverse's property
     * @return the forward field name, or null when the question has no single answer
     */
    private static String resolve(String explicitField,
                                 List<String> referencingOwner,
                                 List<String> alsoMatchingPid) {
        String explicit = explicitField == null ? "" : explicitField.trim();
        if (!explicit.isBlank()) {
            return referencingOwner.contains(explicit) ? explicit : null;
        }
        if (alsoMatchingPid.size() == 1) return alsoMatchingPid.get(0);
        return alsoMatchingPid.isEmpty() && referencingOwner.size() == 1
                ? referencingOwner.get(0) : null;
    }
}
