package domain.config;

import domain.compile.rule.RuleTreeCompiler;
import domain.compile.transform.ModelInverts;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatementRelationshipsTest {
    @Test void creationKeepsOnlySelectedQualifiersInTheKeyAndAddsBothFields() {
        var project = new GeneratedProjectModel();
        var country = new GeneratedClassModel("Country");
        country.membership(EntityBound.explicit(List.of("Q258")));
        project.rootClass(country);
        var city = new GeneratedClassModel("City");
        project.addClass(city);
        var branch = new FieldDefinition("governmentBranch", FieldType.STRING, "",
                FieldCardinality.SINGLE, FieldRenderMode.AUTO);
        var status = new FieldDefinition("status", FieldType.STRING, "",
                FieldCardinality.SINGLE, FieldRenderMode.AUTO);
        var qualifiers = List.of(new StatementRelationships.Qualifier(branch, "P518", true),
                new StatementRelationships.Qualifier(status, "P5102", false));
        var subject = new StatementRelationships.Endpoint("Country", "capitals");
        var invalid = new StatementRelationships.Definition("CapitalDesignation", subject,
                new StatementRelationships.Endpoint("City", ""), "P36", "capital", List.of(), qualifiers);
        assertThrows(IllegalArgumentException.class, () -> StatementRelationships.create(project, invalid));
        assertEquals(List.of(), country.fields());
        assertEquals(List.of(), city.fields());
        assertNull(project.findClass("CapitalDesignation"));

        var valid = new StatementRelationships.Definition("CapitalDesignation", subject,
                new StatementRelationships.Endpoint("City", "capitalOfCountries"),
                "P36", "capital", List.of(), qualifiers);
        assertEquals("capitals", StatementRelationships.create(project, valid).name());
        var statement = project.findClass("CapitalDesignation");
        assertEquals(ClassKind.STATEMENT, statement.classKind());
        assertEquals(List.of("subject", "object", "governmentBranch"), statement.canonical().keyFields());
        assertEquals("P5102", statement.fields().getLast().mapping().qualifierPid());
        assertEquals("subject", country.fields().getFirst().mapping().inverseField());
        assertEquals("object", city.fields().getFirst().mapping().inverseField());
        assertEquals(List.of(), GeneratedProjectModelValidator.introducedErrors(new GeneratedProjectModel(), project));
    }

    @Test void authoredMapsRoundTripWithTheOppositeClassesAsKeys(@TempDir File directory) throws Exception {
        var project = new GeneratedProjectModel();
        var person = new GeneratedClassModel("Person");
        person.membership(EntityBound.explicit(List.of("Q35171")));
        project.rootClass(person);
        project.addClass(new GeneratedClassModel("Office"));
        var status = new FieldDefinition("status", FieldType.STRING, "",
                FieldCardinality.COLLECTION, FieldRenderMode.AUTO);
        StatementRelationships.create(project, new StatementRelationships.Definition("OfficeDetails",
                new StatementRelationships.Endpoint("Person", "offices"),
                new StatementRelationships.Endpoint("Office", "holders"),
                "P39", "position held", List.of(),
                List.of(new StatementRelationships.Qualifier(status, "P5102", false)), true));

        var store = new GeneratedProjectModelStore();
        var file = new File(directory, "office.model.json");
        store.save(project, file);
        var reopened = store.load(file);
        var details = reopened.findClass("OfficeDetails");
        assertEquals(List.of("status"), details.fields().stream().map(GeneratedFieldModel::name).toList());
        assertEquals(List.of(), details.canonical().keyFields());
        assertEquals(FieldCardinality.MAP, reopened.rootClass().fields().getFirst().cardinality());
        var maps = StatementMapFields.resolve(reopened, details);
        assertEquals(new StatementMapFields.End("Person", "offices", "Office"), maps.subject());
        assertEquals(new StatementMapFields.End("Office", "holders", "Person"), maps.localObjectMap().orElseThrow());
        assertTrue(reopened.renameClass("Office", "Position"));
        assertEquals("Position", reopened.rootClass().fields().getFirst().mapKeyClassName());
        assertEquals("Position", StatementMapFields.resolve(reopened, details).localObjectMap().orElseThrow().className());
    }

    @Test void propertyRolesShareOneRelationshipKey() {
        var project = new GeneratedProjectModel();
        var country = new GeneratedClassModel("Country");
        country.membership(EntityBound.explicit(List.of("Q28")));
        project.rootClass(country);
        var language = new GeneratedClassModel("Language");
        project.addClass(language);
        var roles = List.of(new StatementClassSource.PropertyRole("P37", "official language", "Official"),
                new StatementClassSource.PropertyRole("P2936", "language used", "Spoken"));
        StatementRelationships.create(project, new StatementRelationships.Definition("LanguageUse",
                new StatementRelationships.Endpoint("Country", "languages"),
                new StatementRelationships.Endpoint("Language", "languageOfCountries"),
                "P37", "official language", roles, List.of()));

        var statement = project.findClass("LanguageUse");
        assertEquals(List.of("subject", "object"), statement.canonical().keyFields());
        assertEquals("roles", statement.statementSource().propertyRoleField());
        assertEquals(roles, statement.statementSource().propertyRoles());
        assertTrue(statement.fields().getLast().collection());
    }

    @Test void bothFieldsPersistAsInversesOfOneStatementWithoutSourcesOfTheirOwn(@TempDir File directory)
            throws Exception {
        var project = new GeneratedProjectModel();
        var person = new GeneratedClassModel("Person");
        person.membership(EntityBound.explicit(List.of("Q35171")));
        project.rootClass(person);
        project.addClass(new GeneratedClassModel("Office"));
        var term = new GeneratedClassModel("Term");
        term.statementSource(new StatementClassSource("Person", "P39"));
        var holder = term.addField("holder", FieldType.ENTITY, FieldCardinality.SINGLE);
        holder.entityClassName("Person");
        holder.mapping().productionKind(FieldProductionKind.STATEMENT_SUBJECT);
        var office = term.addField("office", FieldType.ENTITY, FieldCardinality.SINGLE);
        office.entityClassName("Office");
        office.mapping().productionKind(FieldProductionKind.STATEMENT_OBJECT);
        var start = term.addField("startDate", FieldType.DATE, FieldCardinality.SINGLE);
        start.mapping().qualifierPid("P580");
        term.canonical().keyFields().addAll(List.of("holder", "office", "startDate"));
        project.addClass(term);

        var invalid = assertThrows(IllegalArgumentException.class,
                () -> StatementRelationships.addFields(project, term, "offices", ""));
        assertTrue(invalid.getMessage().contains("Office"));
        assertTrue(person.fields().isEmpty(), "a refused inverse must leave both classes untouched");

        StatementRelationships.addFields(project, term, "offices", "holders");
        var store = new GeneratedProjectModelStore();
        var file = new File(directory, "example.model.json");
        store.save(project, file);
        var reopened = store.load(file);
        assertEquals(List.of("holder", "office"), ModelInverts.derive(reopened).stream()
                .filter(inverse -> inverse.sourceType().equals("Term"))
                .map(inverse -> inverse.refField()).toList());
        assertTrue(RuleTreeCompiler.compileClass(reopened.rootClass(), reopened).includedFields().stream()
                .noneMatch(field -> field.fieldName().equals("offices")));
        assertTrue(reopened.rootClass().fields().getFirst().sourceBindings().isEmpty());
    }
}
