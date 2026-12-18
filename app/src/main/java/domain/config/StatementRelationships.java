package domain.config;

import domain.datasource.schema.FieldType;
import wikidata.WikidataIds;

import java.util.List;

/** Projects one configured statement onto both of its entity classes through ordinary inverse fields. */
public final class StatementRelationships {
    private StatementRelationships() { }

    public record End(GeneratedClassModel type, GeneratedFieldModel statementField) { }

    public record Ends(End subject, End object) { }

    public record Endpoint(String className, String reciprocalField) { }

    public record Qualifier(FieldDefinition definition, String property, boolean separatesRecords) { }

    public record Definition(String statementName, Endpoint subject, Endpoint object,
            String property, String propertyLabel, List<StatementClassSource.PropertyRole> roles,
            List<Qualifier> qualifiers, boolean maps) {
        public Definition(String statementName, Endpoint subject, Endpoint object, String property,
                String propertyLabel, List<StatementClassSource.PropertyRole> roles, List<Qualifier> qualifiers) {
            this(statementName, subject, object, property, propertyLabel, roles, qualifiers, false);
        }
    }

    /** Create the ordinary statement and both reciprocal fields as one declaration edit. */
    public static GeneratedFieldModel create(GeneratedProjectModel project, Definition definition) {
        String name = definition.statementName().trim();
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*")
                || project.findClass(name) != null || project.findSelection(name) != null) {
            throw new IllegalArgumentException("Enter an unused name for the relationship class.");
        }
        var subjectClass = localClass(project, definition.subject());
        var objectClass = localClass(project, definition.object());
        if (!WikidataIds.isPid(definition.property())) {
            throw new IllegalArgumentException("Enter a Wikidata property for the relationship.");
        }
        var statement = new GeneratedClassModel(name);
        statement.groupMembersOnly(true);
        var source = new StatementClassSource(subjectClass.className(), definition.property());
        source.sourceClassId(subjectClass.declarationId());
        source.propertyLabel(definition.propertyLabel());
        source.propertyRoles().addAll(definition.roles());
        if (!source.propertyRoles().isEmpty()) source.propertyRoleField("roles");
        statement.statementSource(source);
        if (definition.maps() && definition.qualifiers().stream().anyMatch(Qualifier::separatesRecords)) {
            throw new IllegalArgumentException("A map keeps one entry per opposite instance. Leave Separates records off.");
        }
        var subject = new End(subjectClass, definition.maps() ? null : addEnd(statement, "subject", subjectClass,
                FieldProductionKind.STATEMENT_SUBJECT));
        var object = new End(objectClass, definition.maps() ? null : addEnd(statement, "object", objectClass,
                FieldProductionKind.STATEMENT_OBJECT));
        if (!source.propertyRoles().isEmpty()) {
            statement.addField(source.propertyRoleField(), FieldType.STRING, FieldCardinality.COLLECTION);
        }

        var canonical = statement.canonical();
        if (!definition.maps()) {
            canonical.keyFields().addAll(StatementIdentity.structuralKey(statement));
            canonical.displayNameMode(CanonicalSpec.DisplayNameMode.FIELD);
            canonical.displayNameField(object.statementField().name());
        }
        for (var qualifier : definition.qualifiers()) {
            var field = addQualifier(statement, qualifier);
            if (qualifier.separatesRecords()) canonical.keyFields().add(field.name());
        }

        var fields = reciprocalFields(project, statement, new Ends(subject, object),
                definition.subject().reciprocalField(), definition.object().reciprocalField(), definition.maps());
        project.addClass(statement);
        subjectClass.fields().add(fields.subject());
        objectClass.fields().add(fields.object());
        return fields.subject();
    }

    private static GeneratedClassModel localClass(GeneratedProjectModel project, Endpoint endpoint) {
        var type = project.findClass(endpoint.className());
        if (type == null || !editable(project, type)) {
            throw new IllegalArgumentException("Choose two classes owned by this project.");
        }
        return type;
    }

    private static GeneratedFieldModel addEnd(GeneratedClassModel statement, String name,
            GeneratedClassModel type, FieldProductionKind kind) {
        var field = statement.addField(name, FieldType.ENTITY, FieldCardinality.SINGLE);
        field.entityClassName(type.className());
        field.entityDeclarationId(type.declarationId());
        field.renderMode(FieldRenderMode.REFERENCE);
        field.mapping().productionKind(kind);
        return field;
    }

    private static GeneratedFieldModel addQualifier(GeneratedClassModel statement, Qualifier qualifier) {
        var definition = qualifier.definition();
        String name = definition.name();
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*")
                || GeneratedClassModel.isReservedFieldName(name)
                || statement.fields().stream().anyMatch(field -> field.name().equals(name))) {
            throw new IllegalArgumentException("Enter an unused field name for qualifier " + qualifier.property() + ".");
        }
        if (!WikidataIds.isPid(qualifier.property())) {
            throw new IllegalArgumentException("Enter a Wikidata qualifier property for " + name + ".");
        }
        var field = statement.addField(name, definition.type(), definition.cardinality());
        field.definition(definition);
        field.mapping().qualifierPid(qualifier.property());
        if (StatementFieldSemantics.supportsMissingQualifierPolicy(statement, field)) {
            field.mapping().missingQualifierPolicy(MissingQualifierPolicy.MISSING);
        }
        if (qualifier.separatesRecords() && !StatementFieldSemantics.isCanonicalKeyCandidate(field)) {
            throw new IllegalArgumentException("A qualifier that separates records must have a single value.");
        }
        return field;
    }

    public static Ends ends(GeneratedProjectModel project, GeneratedClassModel statement) {
        if (statement == null || !statement.reifiesStatements() || !editable(project, statement)) {
            throw new IllegalArgumentException("Choose a configured statement in this project.");
        }
        return new Ends(end(project, statement, StatementFieldSemantics.statementSubjectFieldName(statement)),
                end(project, statement, StatementFieldSemantics.statementValueFieldName(statement)));
    }

    /** Both names are checked before either class is changed. The statement remains the sole source. */
    public static void addFields(GeneratedProjectModel project, GeneratedClassModel statement,
            String subjectField, String objectField) {
        var ends = ends(project, statement);
        var fields = reciprocalFields(project, statement, ends, subjectField, objectField, false);
        ends.subject().type().fields().add(fields.subject());
        ends.object().type().fields().add(fields.object());
    }

    private record ReciprocalFields(GeneratedFieldModel subject, GeneratedFieldModel object) { }

    private static ReciprocalFields reciprocalFields(GeneratedProjectModel project, GeneratedClassModel statement,
            Ends ends, String subjectField, String objectField, boolean maps) {
        var subject = newField(project, ends.subject(), ends.object(), statement, subjectField,
                maps ? FieldProductionKind.STATEMENT_SUBJECT_MAP : FieldProductionKind.INVERT);
        var object = newField(project, ends.object(), ends.subject(), statement, objectField,
                maps ? FieldProductionKind.STATEMENT_OBJECT_MAP : FieldProductionKind.INVERT);
        if (ends.subject().type() == ends.object().type() && subject.name().equals(object.name())) {
            throw new IllegalArgumentException("Give the two fields different names when they are on the same class.");
        }
        return new ReciprocalFields(subject, object);
    }

    private static End end(GeneratedProjectModel project, GeneratedClassModel statement, String fieldName) {
        var field = statement.fields().stream().filter(candidate -> candidate.name().equals(fieldName))
                .findFirst().orElse(null);
        var type = field == null ? null : project.resolveClass(field.entityDeclarationId(), field.entityClassName());
        if (type == null || !editable(project, type) || type == statement || field.type() != FieldType.ENTITY
                || field.collection()) {
            throw new IllegalArgumentException("Give the statement a subject and an object that each link "
                    + "to one instance of a class owned by this project.");
        }
        return new End(type, field);
    }

    private static boolean editable(GeneratedProjectModel project, GeneratedClassModel type) {
        return !type.isImported() && project.declaredClasses().contains(type);
    }

    private static GeneratedFieldModel newField(GeneratedProjectModel project, End end, End opposite,
            GeneratedClassModel statement, String name, FieldProductionKind production) {
        String fieldName = name == null ? "" : name.trim();
        if (!fieldName.matches("[A-Za-z_$][A-Za-z0-9_$]*") || GeneratedClassModel.isReservedFieldName(fieldName)) {
            throw new IllegalArgumentException("Enter a field name for " + end.type().className() + ".");
        }
        if (end.type().effectiveFields(project).stream().anyMatch(field -> field.name().equals(fieldName))) {
            throw new IllegalArgumentException(end.type().className() + " already has a field named " + fieldName + ".");
        }
        if (production == FieldProductionKind.INVERT) {
            return inverseField(statement, end.statementField().name(), fieldName);
        }
        var field = new GeneratedFieldModel(fieldName, FieldType.ENTITY, FieldCardinality.MAP);
        field.entityClassName(statement.className());
        field.entityDeclarationId(statement.declarationId());
        field.mapKeyClassName(opposite.type().className());
        field.renderMode(FieldRenderMode.INLINE_DETAILS);
        field.mapping().productionKind(production);
        return field;
    }

    /** The same inverse declaration can point into a statement schema from another project. */
    public static GeneratedFieldModel inverseField(GeneratedClassModel statement, String endpoint, String name) {
        var field = new GeneratedFieldModel(name, FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName(statement.className());
        field.entityDeclarationId(statement.declarationId());
        field.renderMode(FieldRenderMode.INLINE_DETAILS);
        field.mapping().productionKind(FieldProductionKind.INVERT);
        field.mapping().inverseField(endpoint);
        return field;
    }
}
