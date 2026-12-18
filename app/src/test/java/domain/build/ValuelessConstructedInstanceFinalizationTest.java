package domain.build;

import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import domain.compile.ProjectModelCompiler;
import domain.runtime.WikidataDynamicObject;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.compile.transform.OwnedComponents;
import domain.compile.transform.StatementTransforms;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValuelessConstructedInstanceFinalizationTest {

    @Test void finalizationDropsAnAcquiredOwnedShellWithNoPayload() throws Exception {
        GeneratedProjectModel project = project();
        WikidataDynamicObject star = new WikidataDynamicObject("Q2734961", "Gamma Scuti");
        star.type("Star");
        star.typeKey("Star");
        List<WikidataDynamicObject> pool = new ArrayList<>(List.of(star));
        OwnedComponents.Result composed =
                OwnedComponents.apply(project, pool, null, null);
        composed.addTo(pool);

        DomainFinalization.Result result = DomainFinalization.apply(
                project, ProjectModelCompiler.compile(project), pool,
                List.of(), null, null);

        assertEquals(1, result.valuelessParts());
        assertNull(star.get("discovery"));
        assertEquals(List.of(star), pool);
    }

    @Test void aUnionFollowsTheInverseOfSurvivingOwnedParts() throws Exception {
        var project = project();
        var personClass = project.getOrCreateClass("Person");
        var discoveryClass = project.findClass("Discovery");
        discoveryClass.addField("discoverers", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Person");
        var discoveries = personClass.addField("discoveries", FieldType.ENTITY, FieldCardinality.COLLECTION);
        discoveries.entityClassName("Discovery");
        discoveries.mapping().productionKind(FieldProductionKind.INVERT);
        discoveries.mapping().inverseField("discoverers");
        var union = personClass.addField("allDiscoveries", FieldType.ENTITY, FieldCardinality.COLLECTION);
        union.entityClassName("Discovery");
        union.mapping().productionKind(FieldProductionKind.UNION);
        union.mapping().unionSourcePaths().add("discoveries");

        var person = new WikidataDynamicObject("Q42", "Discoverer");
        person.type("Person");
        var star = new WikidataDynamicObject("Q2734961", "Gamma Scuti");
        star.type("Star");
        var removedStar = new WikidataDynamicObject("Q55", "Removed star");
        removedStar.type("Star");
        var pool = new ArrayList<>(List.of(star, removedStar, person));
        OwnedComponents.apply(project, pool, null, null).addTo(pool);
        var discovery = (WikidataDynamicObject) star.get("discovery");
        var orphan = (WikidataDynamicObject) removedStar.get("discovery");
        discovery.put("discoverers", List.of(person));
        orphan.put("discoverers", List.of(person));
        var compiled = ProjectModelCompiler.compile(project);

        StatementTransforms.applyIdempotent(compiled, pool, null);
        assertEquals(List.of(discovery, orphan), person.get("allDiscoveries"));

        pool.remove(removedStar);
        // A field loader can admit the discoverer without adding it to the root list.
        pool.remove(person);
        var finalization = DomainFinalization.apply(project, compiled, pool, List.of(), null, null);
        assertEquals(1, finalization.ownerlessParts());
        assertTrue(pool.contains(person), "an admitted discoverer is a top-level person");
        assertEquals(List.of(discovery), person.get("discoveries"));
        assertEquals(List.of(discovery), person.get("allDiscoveries"));
    }

    private static GeneratedProjectModel project() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        project.name("constellations-test");
        GeneratedClassModel star = new GeneratedClassModel("Star");
        star.membership(EntityBound.explicit(List.of("Q2734961")));
        GeneratedFieldModel discovery = star.addField(
                "discovery", FieldType.ENTITY, FieldCardinality.SINGLE);
        discovery.entityClassName("Discovery");
        discovery.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);

        GeneratedClassModel component = new GeneratedClassModel("Discovery");
        component.ownedClass(true);
        GeneratedFieldModel date = component.addField(
                "date", FieldType.DATE, FieldCardinality.SINGLE);
        date.mapping().propertyPid("P575");

        project.rootClass(star);
        project.addClass(component);
        return project;
    }
}
