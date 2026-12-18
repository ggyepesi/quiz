package domain.config;

import domain.datasource.schema.FieldType;

import java.util.ArrayList;
import java.util.Optional;

/** Both fields through which a statement's details are read, keyed by its opposite endpoint. */
public record StatementMapFields(End subject, Optional<End> localObjectMap) {
    public record End(String className, String fieldName, String keyClassName) { }
    public record SavedSubject(GeneratedClassModel owner, GeneratedFieldModel field) { }

    public static boolean isMapProduction(FieldProductionKind production) {
        return production == FieldProductionKind.STATEMENT_SUBJECT_MAP
                || production == FieldProductionKind.STATEMENT_OBJECT_MAP;
    }

    /** Resolves the endpoints from the two field declarations. No endpoint fields are authored
     * on the details class when the endpoints are already declared by the maps. */
    public static StatementMapFields resolve(GeneratedProjectModel project, GeneratedClassModel details) {
        var subjects = new ArrayList<End>();
        var objects = new ArrayList<End>();
        for (var owner : project.classes()) {
            for (var field : owner.fields()) {
                if (field == null || owner.isReferenced()) continue;
                var kind = field.mapping().productionKind();
                if (!isMapProduction(kind)
                        || project.resolveClass(field.entityDeclarationId(), field.entityClassName()) != details) {
                    continue;
                }
                var key = project.findClass(field.mapKeyClassName());
                if (field.cardinality() != FieldCardinality.MAP || field.type() != FieldType.ENTITY || key == null) {
                    throw new IllegalArgumentException("A statement map needs an entity class for its key and its details.");
                }
                var side = kind == FieldProductionKind.STATEMENT_SUBJECT_MAP ? subjects : objects;
                side.add(new End(owner.className(), field.name(), key.className()));
            }
        }
        if (subjects.isEmpty() && objects.isEmpty()) return null;
        if (subjects.size() != 1 || objects.size() > 1) {
            throw new IllegalArgumentException("Configure one map on the statement subject and one on its object.");
        }
        var subject = subjects.getFirst();
        var target = project.findClass(subject.keyClassName());
        var object = objects.stream().findFirst();
        if (target.isReferenced() == object.isPresent()) {
            throw new IllegalArgumentException("Configure the reverse map on the project that owns the object class.");
        }
        var source = details.statementSource();
        if (source == null || !subject.className().equals(source.sourceClassName())
                || object.filter(end -> !subject.keyClassName().equals(end.className())
                        || !end.keyClassName().equals(subject.className())).isPresent()) {
            throw new IllegalArgumentException("Each statement map must key its details by the opposite class.");
        }
        if (!StatementFieldSemantics.statementSubjectFieldName(details).isBlank()
                || !StatementFieldSemantics.statementValueFieldName(details).isBlank()
                || details.canonical().keepIndividualStatements() || !details.canonical().keyFields().isEmpty()) {
            throw new IllegalArgumentException("The two map endpoints identify the details. "
                    + "Remove explicit statement endpoint fields and separate record keys.");
        }
        return new StatementMapFields(subject, object);
    }

    /** The forward map a local field reads from another project's saved instances. */
    public static SavedSubject savedSubject(GeneratedProjectModel project, GeneratedClassModel owner,
                                             GeneratedFieldModel reverse) {
        if (reverse.mapping().productionKind() != FieldProductionKind.STATEMENT_OBJECT_MAP) return null;
        var details = project.resolveClass(reverse.entityDeclarationId(), reverse.entityClassName());
        if (details == null || !details.isReferenced()) return null;
        var subject = project.findClass(reverse.mapKeyClassName());
        if (subject == null || !subject.isReferenced()
                || !subject.importedFrom().equals(details.importedFrom())) {
            throw new IllegalArgumentException("Choose a map key from the project that owns the statement details.");
        }
        var fields = subject.effectiveFields(project).stream()
                .filter(field -> field.type() == FieldType.ENTITY && field.cardinality() == FieldCardinality.MAP
                        && details.className().equals(field.entityClassName())
                        && owner.className().equals(field.mapKeyClassName())).toList();
        if (fields.size() != 1) {
            throw new IllegalArgumentException("The other project must declare exactly one map with these details and this class as its key.");
        }
        return new SavedSubject(subject, fields.getFirst());
    }
}
