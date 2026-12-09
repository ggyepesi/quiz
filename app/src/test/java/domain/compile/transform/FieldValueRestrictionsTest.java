package domain.compile.transform;

import org.junit.jupiter.api.Test;
import domain.runtime.WikidataDynamicObject;
import domain.config.FieldCardinality;
import domain.config.EdgeMembershipMode;
import domain.config.EntityBound;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelValidator;
import domain.config.FieldProductionKind;
import domain.config.PopulationSelection;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FieldValueRestrictionsTest {

    private static WikidataDynamicObject ent(String qid, String name, String type) {
        WikidataDynamicObject o = new WikidataDynamicObject(qid, name);
        o.type(type);
        return o;
    }

    @Test void dropsValuesOutsideTheAllowedSet() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel c = new GeneratedClassModel("OscarNominations");
        GeneratedFieldModel target =
                c.addField("target", FieldType.ENTITY, FieldCardinality.COLLECTION);
        target.mapping().allowedQids().add("Q112243");   // Best Original Song (Oscar)
        project.addClass(c);

        WikidataDynamicObject song = ent("Q158549", "the song", "OscarNominations");
        WikidataDynamicObject oscar = ent("Q112243", "Best Original Song", "x");
        WikidataDynamicObject grammy = ent("Q1027904", "Grammy Song of the Year", "x");
        song.merge("target", oscar);
        song.merge("target", grammy);

        FieldValueRestrictions.apply(project, List.of(song));

        // Only the allowed Oscar category survives (one left → stored as a scalar).
        assertSame(oscar, song.get("target"), "Grammy category pruned, Oscar kept");
    }

    @Test void clearsFieldWhenNothingAllowed() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel c = new GeneratedClassModel("OscarNominations");
        c.addField("target", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .mapping().allowedQids().add("Q112243");
        project.addClass(c);

        WikidataDynamicObject e = ent("Q9", "e", "OscarNominations");
        e.merge("target", ent("Q1027904", "Grammy", "x"));   // only a non-allowed value

        FieldValueRestrictions.apply(project, List.of(e));

        assertNull(e.get("target"), "field removed when no value is allowed");
    }

    @Test void buildValidationNamesTheFieldAndItsTargetWithoutAnExactPopulation() {
        var project = new GeneratedProjectModel();
        project.rootClass().className("Language");
        project.addClass(new GeneratedClassModel("Family"));
        var field = project.rootClass().addField("families", FieldType.ENTITY, FieldCardinality.COLLECTION);
        field.entityClassName("Family");
        field.mapping().propertyPid("P279");
        field.edgeMembership(EdgeMembershipMode.SELECTED_POPULATION);

        var validation = GeneratedProjectModelValidator.validate(project);
        assertTrue(validation.format().contains("Language.families: The selected target class Family"),
                validation::format);
    }

    @Test void theSelectedPopulationBoundsForwardLinksBeforeTheyAreInverted() {
        var project = new GeneratedProjectModel();
        var language = new GeneratedClassModel("Language");
        var family = new GeneratedClassModel("Family");
        project.rootClass(language);
        project.addClass(family);
        var selected = new PopulationSelection("Reviewed families");
        selected.className("Family");
        selected.instanceQids(List.of("Q2"));
        project.addSelection(selected);
        family.membership(EntityBound.vocabulary(selected.name(), selected.declarationId()));

        var forward = language.addField("families", FieldType.ENTITY, FieldCardinality.COLLECTION);
        forward.entityClassName("Family");
        forward.edgeMembership(EdgeMembershipMode.SELECTED_POPULATION);
        forward.mapping().propertyPid("P279");
        var inverse = family.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        inverse.entityClassName("Language");
        inverse.mapping().productionKind(FieldProductionKind.INVERT);
        inverse.mapping().inverseField("families");

        var finnish = ent("Q1", "Language", "Language");
        var finnic = ent("Q2", "Family", "Family");
        var other = ent("Q3", "Other concept", "Other");
        finnish.put("families", List.of(finnic, other));
        var pool = List.of(finnish, finnic, other);

        var plan = domain.compile.ProjectModelCompiler.compile(project);
        StatementTransforms.applyIdempotent(plan, pool, null);
        assertSame(finnic, finnish.get("families"));
        assertEquals("Other", other.typeName());
        assertNull(other.get("members"));
    }
}
