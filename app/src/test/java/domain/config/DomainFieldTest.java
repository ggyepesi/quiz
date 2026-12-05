package domain.config;

import domain.build.DomainSave;
import domain.compile.ProjectModelCompiler;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DomainFieldTest {
    @TempDir Path data;
    private final GeneratedProjectModelStore store = new GeneratedProjectModelStore();

    @Test void savesFieldsLocallyAndRebindsThemToTheImportedDeclaration() throws Exception {
        var personModel = new GeneratedProjectModel();
        personModel.name("People");
        personModel.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        var originalPerson = personModel.getOrCreateClass("Person");
        personModel.rootClass(originalPerson);
        personModel.getOrCreateClass("Organization");
        originalPerson.addField("birthName", FieldType.TEXT, FieldCardinality.SINGLE);
        store.save(personModel, data.resolve("people/people.model.json").toFile());

        var authored = new GeneratedProjectModel();
        authored.name("One");
        authored.addImport(new ModelImport("People", List.of("Person", "Organization")));
        var domain = ModelImportResolver.resolve(authored, ignored -> personModel);
        var person = domain.findClass("Person");
        assertThrows(IllegalArgumentException.class,
                () -> domain.addField(person, "birthName", FieldType.TEXT, FieldCardinality.SINGLE));
        var field = domain.addField(person, "contribution", FieldType.NUMBER, FieldCardinality.COLLECTION);
        assertTrue(domain.ownsField(person, field));
        assertFalse(domain.ownsField(person, person.fields().getFirst()));
        assertEquals(List.of("birthName"), originalPerson.fields().stream().map(GeneratedFieldModel::name).toList());
        assertNotSame(field, domain.copy().domainFields().getFirst().field());

        var file = data.resolve("one/one.model.json");
        store.save(domain, file.toFile());
        String json = Files.readString(file);
        assertFalse(json.contains("\"birthName\""));
        assertTrue(json.contains("\"contribution\""));

        var reopened = store.load(file.toFile());
        var reopenedPerson = reopened.findClass("Person");
        assertEquals(person.declarationId(), reopenedPerson.declarationId());
        var compiled = ProjectModelCompiler.compile(reopened).findClass("Person").orElseThrow();
        assertTrue(compiled.ownFields().stream().anyMatch(value -> value.name().equals("contribution")));

        var other = ModelImportResolver.resolve(authored, ignored -> personModel);
        assertEquals(List.of("birthName"), other.findClass("Person").fields().stream()
                .map(GeneratedFieldModel::name).toList());
        other.addField(other.findClass("Person"), "contribution", FieldType.TEXT, FieldCardinality.SINGLE);
        assertEquals(FieldType.TEXT, other.domainFields().getFirst().field().type());
        assertEquals(FieldType.NUMBER, reopened.domainFields().getFirst().field().type());

        var differentOwner = ModelImportResolver.resolve(authored, ignored -> personModel);
        differentOwner.addField(differentOwner.findClass("Organization"), "contribution",
                FieldType.NUMBER, FieldCardinality.COLLECTION);
        assertFalse(DomainSave.signature(reopened).isBlank());
        assertFalse(DomainSave.signature(differentOwner).isBlank());
        assertNotEquals(DomainSave.signature(reopened), DomainSave.signature(differentOwner));

        assertTrue(reopened.removeField(reopenedPerson, reopened.domainFields().getFirst().field()));
        assertTrue(reopened.domainFields().isEmpty());
        assertEquals(List.of("birthName"), reopenedPerson.fields().stream().map(GeneratedFieldModel::name).toList());
    }
}
