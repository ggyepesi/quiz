package domain.config;

import dataset.DomainStorage;
import domain.build.DomainSave;
import domain.compile.ProjectModelCompiler;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.FieldValueRestrictions;
import domain.compile.transform.ReferentClassStamp;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A field may link to a class of another domain, named {@code Domain.Class}. Unlike a model
 * import, the referenced configuration is not this project's: loading shows it read-only so
 * the class can be seen and typed, and saving never writes it here. Two domains may reference
 * each other; each one's configuration is read once and the cycle ends at the loading
 * project's own classes.
 */
class DomainReferenceTest {
    @TempDir Path root;

    @Test void loadingShowsTheReferencedClassReadOnlyUnderItsQualifiedName() throws Exception {
        var storage = saveBoth();
        var countries = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));

        var language = countries.findClass("Languages:Language");
        assertNotNull(language);
        assertTrue(language.isReferenced());
        assertTrue(language.isImported(), "a referenced class is not edited here");
        assertEquals("Languages:Language", language.qualifiedClassName());
        assertEquals("Languages:LanguageFamily", field(language, "families").entityClassName());
        assertNotNull(countries.findClass("Languages:LanguageFamily"));
        assertEquals("Country", field(language, "countries").entityClassName(),
                "the cycle back to Countries ends at its own class");
        assertNull(countries.findClass("Countries:Country"));
        assertTrue(language.membership().kind() == EntityBound.Kind.UNBOUNDED
                && language.seedQids().isEmpty() && language.populationSource() == null,
                "a referenced class has no population of its own");
    }

    @Test void buildNeverAcquiresTheFieldsOfAReferencedClass() throws Exception {
        var storage = saveBoth();
        var countries = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        assertTrue(GeneratedProjectModelValidator.validate(countries).problems().isEmpty(),
                () -> GeneratedProjectModelValidator.validate(countries).problems().toString());
        assertTrue(domain.compile.transform.ReferentFieldLoad.factDemands(countries).stream()
                .noneMatch(demand -> demand.targetClass().startsWith("Languages.")),
                () -> domain.compile.transform.ReferentFieldLoad.factDemands(countries).toString());
        assertTrue(FieldSourceBindings.collect(countries).stream()
                .noneMatch(binding -> binding.target().className().startsWith("Languages.")));
        assertTrue(ClassSourceBindings.collect(countries).stream()
                .noneMatch(binding -> binding.target().className().startsWith("Languages.")));
        assertFalse(ReferenceCycles.of(countries).onCycle("Country",
                field(countries.rootClass(), "officialLanguage")));
    }

    @Test void foreignSchemasKeepInheritedFieldsWithoutRunningForeignRules() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        var countries = countries();
        var languageField = field(countries.rootClass(), "officialLanguage");
        languageField.mapping().propertyPid("P37");
        languageField.mapping().productionKind(FieldProductionKind.CHILD_OBJECTS);
        var languages = languages();
        var base = new GeneratedClassModel("NamedLanguage");
        base.addField("otherName", FieldType.STRING, FieldCardinality.SINGLE)
                .mapping().propertyPid("P1705");
        languages.rootClass().baseClassName("NamedLanguage");
        languages.addClass(base);
        var family = languages.findClass("LanguageFamily");
        family.membership(EntityBound.explicit(List.of("Q19860")));
        var families = field(languages.rootClass(), "families");
        families.mapping().propertyPid("P279");
        families.mapping().productionKind(FieldProductionKind.INLINE_VALUE);
        families.edgeMembership(EdgeMembershipMode.SELECTED_POPULATION);

        store.save(countries, storage.modelFile("Countries"));
        store.save(languages, storage.modelFile("Languages"));
        var resolved = store.load(storage.modelFile("Countries"));
        var language = resolved.findClass("Languages:Language");
        assertEquals("Languages:NamedLanguage", language.baseClassName());
        assertTrue(language.effectiveFields(resolved).stream().anyMatch(f -> f.name().equals("otherName")));

        var compiled = ProjectModelCompiler.compile(resolved);
        FieldValueRestrictions.apply(compiled, List.of());
        var edge = RuleTreeCompiler.compileProject(compiled).edges().getFirst();
        assertTrue(edge.childNode().includedFields().isEmpty(), "foreign field mappings are schema only");
    }

    @Test void anImportedClassAndTheSameClassInAnotherDomainHaveDistinctDeclarations() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        var people = new GeneratedProjectModel();
        people.name("People");
        people.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        people.rootClass().className("Person");
        store.save(people, storage.modelFile("People"));

        var countries = countries();
        var languages = languages();
        countries.addImport(new ModelImport("People", List.of("Person")));
        languages.addImport(new ModelImport("People", List.of("Person")));
        countries.rootClass().addField("speaker", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Languages:Person");
        store.save(countries, storage.modelFile("Countries"));
        store.save(languages, storage.modelFile("Languages"));

        var first = store.load(storage.modelFile("Countries"));
        var second = store.load(storage.modelFile("Countries"));
        var person = first.findClass("Person");
        var speaker = first.findClass("Languages:Person");
        assertNotNull(person);
        assertNotNull(speaker);
        assertFalse(person.declarationId().equals(speaker.declarationId()));
        assertEquals(speaker.declarationId(), second.findClass("Languages:Person").declarationId());
        assertEquals(speaker, first.resolveClass(field(first.rootClass(), "speaker").entityDeclarationId(),
                field(first.rootClass(), "speaker").entityClassName()));
        assertTrue(GeneratedProjectModelValidator.validate(first).valid());
    }

    @Test void aForeignLinkDoesNotChangeTheLocalCardWithTheSameIdentity() throws Exception {
        var storage = saveBoth();
        var country = new WikidataDynamicObject("Q30", "United States");
        country.type("Country");
        var local = new WikidataDynamicObject("Q1860", "English in Countries");
        local.type("Country");
        country.put("officialLanguage", List.of(local));
        var project = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));

        assertEquals(0, ReferentClassStamp.apply(project, List.of(country, local)));
        assertEquals(0, EntityFieldTypeConstraints.apply(project, List.of(country, local), null));
        var link = (WikidataDynamicObject) ((List<?>) country.get("officialLanguage")).getFirst();
        assertNotSame(local, link);
        assertEquals(local.qid(), link.qid());
        assertEquals("Country", local.typeName());
        assertEquals("Languages:Language", link.identityTypeName());
        assertFalse(link.hasTypeStamp());
        EntityFieldTypeConstraints.resolveReferences(project, List.of(country, local));
        assertSame(link, ((List<?>) country.get("officialLanguage")).getFirst());
    }

    @Test void eachDomainSeesTheOtherWhenTheyReferenceEachOther() throws Exception {
        var storage = saveBoth();
        var languages = new GeneratedProjectModelStore().load(storage.modelFile("Languages"));
        var country = languages.findClass("Countries:Country");
        assertNotNull(country);
        assertEquals("Language", field(country, "officialLanguage").entityClassName());
    }

    @Test void savingWritesOnlyTheProjectsOwnConfiguration() throws Exception {
        var storage = saveBoth();
        var store = new GeneratedProjectModelStore();
        var file = storage.modelFile("Countries");
        store.save(store.load(file), file);
        String before = Files.readString(file.toPath());
        assertTrue(before.contains("\"entityClassName\" : \"Languages:Language\""), before);
        store.save(store.load(file), file);
        String after = Files.readString(file.toPath());
        assertEquals(before, after);
        assertFalse(after.contains("LanguageFamily"), after);
    }

    @Test void schemaChangesInTheTargetDomainDoNotMakeTheLinkingSnapshotStale() throws Exception {
        var storage = saveBoth();
        var store = new GeneratedProjectModelStore();
        var countriesFile = storage.modelFile("Countries");
        var languagesFile = storage.modelFile("Languages");
        String signature = DomainSave.signature(store.load(countriesFile));
        assertFalse(signature.isBlank());

        var languages = store.load(languagesFile);
        languages.rootClass().addField("description", FieldType.STRING, FieldCardinality.SINGLE);
        store.save(languages, languagesFile);
        var reloaded = store.load(countriesFile);
        assertNotNull(field(reloaded.findClass("Languages:Language"), "description"));
        assertEquals(signature, DomainSave.signature(reloaded));

        field(reloaded.rootClass(), "officialLanguage").entityClassName("Languages:LanguageFamily");
        field(reloaded.rootClass(), "officialLanguage").entityDeclarationId(
                reloaded.findClass("Languages:LanguageFamily").declarationId());
        String retargeted = DomainSave.signature(reloaded);
        assertFalse(retargeted.isBlank());
        assertNotEquals(signature, retargeted, "changing the stored link still changes the signature");
    }

    @Test void aMissingDomainLeavesTheFieldNamingAnUnknownClass() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        store.save(countries(), storage.modelFile("Countries"));
        var loaded = store.load(storage.modelFile("Countries"));
        assertNull(loaded.findClass("Languages:Language"));
    }

    @Test void aClassNameWithoutADotIsTheProjectsOwn() {
        assertTrue(DomainReference.of("Language").isEmpty());
        assertEquals(new DomainReference("Languages", "Language"), DomainReference.of("Languages:Language").orElseThrow());
        assertEquals("Country", DomainReference.qualify("Countries:Country", "Languages", "Countries"));
        assertEquals("Languages:LanguageFamily", DomainReference.qualify("LanguageFamily", "Languages", "Countries"));
        assertEquals("Movies:Film", DomainReference.qualify("Movies:Film", "Languages", "Countries"));
        assertTrue(DomainReference.of("BirthName@Person.birthName").isEmpty(),
                "an owned part's site is not a reference to another domain");
    }

    private DomainStorage saveBoth() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var store = new GeneratedProjectModelStore();
        store.save(countries(), storage.modelFile("Countries"));
        store.save(languages(), storage.modelFile("Languages"));
        return storage;
    }

    private static GeneratedProjectModel countries() {
        var model = new GeneratedProjectModel();
        model.name("Countries");
        model.rootClass().className("Country");
        model.rootClass().seedQids().add("Q30");
        model.rootClass().addField("officialLanguage", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Languages:Language");
        return model;
    }

    private static GeneratedProjectModel languages() {
        var model = new GeneratedProjectModel();
        model.name("Languages");
        model.rootClass().className("Language");
        model.rootClass().seedQids().add("Q1860");
        model.rootClass().addField("countries", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Countries:Country");
        model.rootClass().addField("families", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("LanguageFamily");
        model.rootClass().addField("isoCode", FieldType.STRING, FieldCardinality.SINGLE).mapping().propertyPid("P218");
        var family = new GeneratedClassModel("LanguageFamily");
        family.seedQids().add("Q19860");
        model.addClass(family);
        return model;
    }

    private static GeneratedFieldModel field(GeneratedClassModel clazz, String name) {
        return clazz.fields().stream().filter(field -> field.name().equals(name)).findFirst().orElseThrow();
    }

    /** A ModelBuilder group template is identified by a declaration id such as
     *  "decl:22784cf5-…". Its groups are navigation-only, and reading their type name as an
     *  address made every child-group link in Countries and Languages "(not available)".
     *  Only a value that stores an address links to another domain. */
    @org.junit.jupiter.api.Test void aNavigationOnlyValueWhoseTypeContainsTheSeparatorIsNotADomainLink() {
        var group = new objectview.ViewableAdapter() {
            @Override public String getIdentifier() { return "decl:class/Q1"; }
            @Override public String getDisplayName() { return "Indo-European"; }
            @Override public String identityTypeName() { return "decl:22784cf5-9a21-5f6f-b068-0c61d6ed4714"; }
            @Override public boolean navigationOnly() { return true; }
        };
        org.junit.jupiter.api.Assertions.assertTrue(DomainReference.targetOf(group).isEmpty());

        var link = domain.runtime.WikidataDynamicObject.domainReference("Q1860", "English",
                new DomainReference("Languages", "Language"));
        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Optional.of(new DomainReference("Languages", "Language")), DomainReference.targetOf(link));
        org.junit.jupiter.api.Assertions.assertTrue(DomainReference.targetOf(
                domain.runtime.WikidataDynamicObject.typedReference("Q1", "Local", "Language")).isEmpty(),
                "a local typed reference stays local");
    }
}
