package domain.transform.app;

import dataset.DomainStorage;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.FieldRenderMode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SavedRelationshipInversesTest {
    @TempDir Path root;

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
