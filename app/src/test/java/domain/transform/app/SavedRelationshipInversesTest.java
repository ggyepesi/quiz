package domain.transform.app;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.GenerationRun;
import domain.config.ClassKind;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.FieldRenderMode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.curation.ValueSource;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SavedRelationshipInversesTest {
    @TempDir Path root;

    @Test void curatedSingleForeignReferenceReopensWithItsLabelAndSource() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var cities = new GeneratedProjectModel();
        cities.name("Cities");
        cities.rootClass().className("City");
        cities.rootClass().addField("water", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Waters:Water");
        var waters = new GeneratedProjectModel();
        waters.name("Waters");
        waters.rootClass().className("Water");
        DomainReference.resolve(cities, name -> waters);

        var store = new GeneratedProjectModelStore();
        var citiesModel = storage.modelFile("Cities");
        var citiesSnapshot = storage.snapshotFile("Cities");
        var watersModel = storage.modelFile("Waters");
        var watersSnapshot = storage.snapshotFile("Waters");
        store.save(cities, citiesModel);
        store.save(waters, watersModel);
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.save(List.of(item("Q1", "City")), citiesSnapshot);
        var water = item("Q2", "Water");
        water.name("River source");
        snapshots.save(List.of(water), watersSnapshot);

        var source = new ValueSource("Wikidata", "Q1", "P206", "https://www.wikidata.org/wiki/Q1#P206");
        var curation = ManualCuration.forSnapshot(citiesSnapshot);
        curation.put("City", "Q1", "water", Map.of("id", "Q2", "label", "River source"),
                Correction.MANUAL, Correction.REFERENCE, CorrectionPolicy.REPLACE, source, "Waters:Water");
        curation.save();

        var reopened = DomainCatalog.openProject(citiesSnapshot, citiesModel, storage);
        var city = (WikidataDynamicObject) reopened.instancesOf("City").getFirst();
        var link = (WikidataDynamicObject) city.get("water");
        var savedWaters = DomainCatalog.openProject(watersSnapshot, watersModel, storage);
        var cards = new LinkedDomains.CardIndex(savedWaters, savedWaters.memberRoots());
        assertEquals(new DomainReference("Waters", "Water"), link.domainReference());
        assertEquals("River source", link.getDisplayName());
        assertEquals(savedWaters.instancesOf("Water").getFirst(), cards.find("Water", link.qid()).orElseThrow());
        assertEquals(1, reopened.memberRoots().size());
        assertEquals(source.recordUrl(), ManualCuration.forSnapshot(citiesSnapshot).corrections().getFirst().source().recordUrl());
    }

    @Test void aSavedReferenceAndItsSubclassOpenTheActualForeignCard() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var cities = new GeneratedProjectModel();
        cities.name("Cities");
        var city = new GeneratedClassModel("City");
        cities.rootClass(city);
        invert(city, "waters", "Waters:Water", "shore");
        invert(city, "rivers", "Waters:River", "shore");

        var waters = new GeneratedProjectModel();
        waters.name("Waters");
        var water = new GeneratedClassModel("Water");
        waters.rootClass(water);
        var shore = water.addField("shore", FieldType.ENTITY, FieldCardinality.COLLECTION);
        shore.entityClassName("Cities:City");
        var river = new GeneratedClassModel("River");
        river.baseClassName("Water");
        waters.addClass(river);

        var store = new GeneratedProjectModelStore();
        // Both models are available before validating any cross-domain field.
        DomainReference.resolve(cities, name -> waters);
        DomainReference.resolve(waters, name -> cities);
        store.save(cities, storage.modelFile("Cities"));
        store.save(waters, storage.modelFile("Waters"));
        var cityValue = item("Q1", "City");
        var foreignCity = WikidataDynamicObject.domainReference("Q1", "The city",
                new DomainReference("Cities", "City"));
        var riverValue = item("Q2", "River");
        var lakeValue = item("Q3", "Water");
        riverValue.put("shore", List.of(foreignCity));
        lakeValue.put("shore", List.of(foreignCity));
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.save(List.of(cityValue), storage.snapshotFile("Cities"));
        snapshots.save(List.of(riverValue, lakeValue), storage.snapshotFile("Waters"));

        var reopened = DomainCatalog.openProject(storage.snapshotFile("Cities"),
                storage.modelFile("Cities"), storage);
        var instance = (WikidataDynamicObject) reopened.instancesOf("City").getFirst();
        assertEquals(List.of("Waters:River/Q2", "Waters:Water/Q3"), addresses(instance, "waters"));
        assertEquals(List.of("Waters:River/Q2"), addresses(instance, "rivers"));
        assertFalse(instance.dynamicFieldValues().containsKey("waters"),
                "the reverse links are computed from the saved forward field");
    }

    @Test void aSavedInverseFillsAnOwnedPartAndCanExcludeSourceSubclasses() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var cities = new GeneratedProjectModel();
        cities.name("Cities");
        var city = new GeneratedClassModel("City");
        cities.rootClass(city);
        var geography = new GeneratedClassModel("CityGeography");
        geography.classKind(ClassKind.OWNED);
        cities.addClass(geography);
        var part = city.addField("geography", FieldType.ENTITY, FieldCardinality.SINGLE);
        part.entityClassName(geography.className());
        part.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
        invert(geography, "rivers", "Waters:River", "shore");
        invert(geography, "otherWaters", "Waters:Water", "shore");
        geography.fields().stream().filter(field -> field.name().equals("otherWaters")).findFirst()
                .orElseThrow().mapping().exactInverseSourceClass(true);

        var waters = new GeneratedProjectModel();
        waters.name("Waters");
        var water = new GeneratedClassModel("Water");
        waters.rootClass(water);
        water.addField("shore", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Cities:City");
        var river = new GeneratedClassModel("River");
        river.baseClassName("Water");
        waters.addClass(river);
        DomainReference.resolve(cities, name -> waters);
        DomainReference.resolve(waters, name -> cities);

        var store = new GeneratedProjectModelStore();
        store.save(cities, storage.modelFile("Cities"));
        store.save(waters, storage.modelFile("Waters"));
        var foreignCity = WikidataDynamicObject.domainReference("Q1", "City", new DomainReference("Cities", "City"));
        var riverValue = item("Q2", "River");
        var lakeValue = item("Q3", "Water");
        var riverWithWaterCard = item("Q5", "Water");
        riverWithWaterCard.assignClass("River");
        riverValue.put("shore", List.of(foreignCity));
        lakeValue.put("shore", List.of(foreignCity));
        riverWithWaterCard.put("shore", List.of(foreignCity));
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.save(List.of(item("Q1", "City"), item("Q4", "City")), storage.snapshotFile("Cities"));
        snapshots.save(List.of(riverValue, lakeValue, riverWithWaterCard), storage.snapshotFile("Waters"));

        var reopened = DomainCatalog.openProject(storage.snapshotFile("Cities"), storage.modelFile("Cities"), storage);
        var instance = (WikidataDynamicObject) reopened.instancesOf("City").stream()
                .filter(card -> card.getIdentifier().equals("Q1")).findFirst().orElseThrow();
        var section = (WikidataDynamicObject) instance.viewFieldValues().get("geography");
        assertEquals(List.of("Waters:River/Q2", "Waters:River/Q5"), addresses(section, "rivers"));
        assertEquals(List.of("Waters:Water/Q3"), addresses(section, "otherWaters"));
        assertFalse(instance.dynamicFieldValues().containsKey("geography"));
        assertFalse(reopened.instancesOf("City").stream().filter(card -> card.getIdentifier().equals("Q4"))
                .map(WikidataDynamicObject.class::cast).findFirst().orElseThrow()
                .viewFieldValues().containsKey("geography"), "empty sections are omitted");
    }

    @Test void harbourBacklinksReflectCorrectedCountriesBeforeSavingInstancesAndAfterReopen() throws Exception {
        var storage = DomainStorage.in(root.toFile());
        var countries = new GeneratedProjectModel();
        countries.name("Countries");
        countries.rootClass().className("Country");
        var section = new GeneratedClassModel("CountryGeography");
        section.classKind(ClassKind.OWNED);
        countries.addClass(section);
        var part = countries.rootClass().addField("geography", FieldType.ENTITY, FieldCardinality.SINGLE);
        part.entityClassName(section.className());
        part.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
        invert(section, "harbours", "Geography:Harbour", "countries");

        var geography = new GeneratedProjectModel();
        geography.name("Geography");
        geography.rootClass().className("Harbour");
        geography.rootClass().addField("countries", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Countries:Country");
        DomainReference.resolve(countries, name -> geography);
        DomainReference.resolve(geography, name -> countries);

        var store = new GeneratedProjectModelStore();
        var countriesModel = storage.modelFile("Countries");
        var geographyModel = storage.modelFile("Geography");
        store.save(countries, countriesModel);
        store.save(geography, geographyModel);
        var effectiveGeography = store.load(geographyModel);
        var countriesSnapshot = storage.snapshotFile("Countries");
        var geographySnapshot = storage.snapshotFile("Geography");
        var snapshots = new WikidataDynamicObjectJsonStore();
        snapshots.save(List.of(item("Q43", "Country"), item("Q219", "Country")), countriesSnapshot);
        var rawCountry = WikidataDynamicObject.domainReference("Q43", "Turkey",
                new DomainReference("Countries", "Country"));
        var savedHarbour = item("Q1242787", "Harbour");
        savedHarbour.put("countries", List.of(rawCountry));
        snapshots.save(List.of(savedHarbour), geographySnapshot);
        byte[] countriesBefore = Files.readAllBytes(countriesSnapshot.toPath());
        byte[] geographyBefore = Files.readAllBytes(geographySnapshot.toPath());

        var acceptedHarbour = item("Q1242787", "Harbour");
        acceptedHarbour.put("countries", List.of(rawCountry));
        acceptedHarbour.name("Samsunport");
        var accepted = new GenerationRun(effectiveGeography, 1, null, List.of(acceptedHarbour), null, List.of());
        var curation = ManualCuration.forSnapshot(geographySnapshot);
        curation.put("Harbour", "Q1242787", "countries",
                List.of(Map.of("type", "Countries:Country", "id", "Q219", "label", "Bulgaria")),
                Correction.MANUAL, Correction.REFERENCE_COLLECTION, CorrectionPolicy.REPLACE, null, "Countries:Country");
        curation.save();

        var acceptedView = DomainCatalog.inspectRun(geographySnapshot, effectiveGeography, accepted, storage);
        assertEquals(List.of("Countries:Country/Q219"),
                addresses((WikidataDynamicObject) acceptedView.instancesOf("Harbour").getFirst(), "countries"));
        var linked = DomainCatalog.openProject(countriesSnapshot, countriesModel, storage, accepted);
        assertCuratedHarbourBacklink(linked);
        assertEquals("Samsunport", harbourBacklinks(linked, "Q219").getFirst().getDisplayName());
        assertEquals(List.of("Countries:Country/Q43"), addresses(acceptedHarbour, "countries"));
        assertArrayEquals(geographyBefore, Files.readAllBytes(geographySnapshot.toPath()));

        snapshots.save(accepted.dynamicObjects(), geographySnapshot);
        var reopened = DomainCatalog.openProject(countriesSnapshot, countriesModel, storage);
        assertCuratedHarbourBacklink(reopened);
        assertArrayEquals(countriesBefore, Files.readAllBytes(countriesSnapshot.toPath()));
    }

    private static void assertCuratedHarbourBacklink(DomainModel countries) {
        assertEquals(List.of("Geography:Harbour/Q1242787"),
                harbourBacklinks(countries, "Q219").stream()
                        .map(link -> link.domainReference().qualifiedName() + "/" + link.getIdentifier()).toList());
        assertEquals(List.of(), harbourBacklinks(countries, "Q43"));
    }

    private static List<WikidataDynamicObject> harbourBacklinks(DomainModel countries, String qid) {
        var card = (WikidataDynamicObject) countries.instancesOf("Country").stream()
                .filter(country -> country.getIdentifier().equals(qid)).findFirst().orElseThrow();
        if (!(card.viewFieldValues().get("geography") instanceof WikidataDynamicObject section)
                || !(section.viewFieldValues().get("harbours") instanceof List<?> links)) return List.of();
        return links.stream().map(WikidataDynamicObject.class::cast).toList();
    }

    private static void invert(GeneratedClassModel owner, String field, String sourceClass, String inverse) {
        GeneratedFieldModel back = owner.addField(field, FieldType.ENTITY, FieldCardinality.COLLECTION);
        back.entityClassName(sourceClass);
        back.renderMode(FieldRenderMode.REFERENCE);
        back.mapping().productionKind(FieldProductionKind.INVERT);
        back.mapping().inverseField(inverse);
    }

    private static WikidataDynamicObject item(String qid, String type) {
        var object = new WikidataDynamicObject(qid, type);
        object.type(type);
        return object;
    }

    private static List<String> addresses(WikidataDynamicObject instance, String field) {
        return ((List<?>) instance.viewFieldValues().get(field)).stream()
                .map(WikidataDynamicObject.class::cast)
                .map(link -> link.domainReference().qualifiedName() + "/" + link.getIdentifier())
                .sorted().toList();
    }
}
