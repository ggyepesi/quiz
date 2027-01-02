package domain.build;

import domain.datasource.Datasources;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import wikidata.FakeWikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Preview must interpret configured sources through the same semantic stages as a run. */
class PreviewRelationRouteReplayTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void previewSettlesEntityReferencesBeforeMaterialization(boolean fromSavedClass) throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("preview-routes");
        GeneratedClassModel character = new GeneratedClassModel("Character");
        character.membership(EntityBound.explicit(List.of("Q101")));
        GeneratedClassModel figure = new GeneratedClassModel("Figure");
        GeneratedFieldModel children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Figure");
        model.rootClass(character);
        model.addClass(figure);
        SourceBinding route = new SourceBinding(
                SourceBindingTarget.fieldValue("Character", "children",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes", Map.of(
                        "existingMembersOnly", Boolean.toString(fromSavedClass), "routes", """
                        [{"id":"direct","label":"Direct child","steps":[
                          {"relation":"P40","direction":"OUTGOING"}]}]
                        """)));
        domain.config.FieldSourceBindings.put(children, route);
        SourceBinding population = new SourceBinding(
                SourceBindingTarget.classPopulation("Character"),
                new SourceRecipe("wikidata", "seed-list", Map.of("ids", "Q101")));
        SourceExecutionPlan plan = SourceExecutionPlan.compile(
                List.of(population, route), Datasources.standard());
        FakeWikidataApiClient api = new FakeWikidataApiClient()
                .entity("Q101", "Laocoon")
                .entity("Q201", "Antiphantes")
                .statement("Q101", "P40", "Q101$P40-child", "Q201", Map.of());

        var savedFigure = new WikidataDynamicObject("Q201", "Antiphantes");
        savedFigure.type("Figure");
        var context = new work.QueryContext().with(GenerationPipeline.SavedClassMembers.class,
                new GenerationPipeline.SavedClassMembers(fromSavedClass ? List.of(savedFigure) : List.of()));
        var compiled = CompiledPipelineRun.compile(PipelineRequest.generateClassPreview(model, "Character", 1));
        try (var sparql = characterSource()) {
            GenerationRun preview = new GenerationPipeline().fullRun(compiled, 1, sparql, GenerationLog.NOOP,
                    api, context.cancellation(), plan, null, null, context);

            assertEquals(List.of("Q101"), preview.dynamicObjects().stream().map(WikidataDynamicObject::qid).toList(),
                    "Only the selected class feeds the result roots");
            WikidataDynamicObject child = one(preview.dynamicObjects().getFirst().get("children"));
            assertEquals(java.util.Set.of("Figure"), child.directClassNames());
            assertEquals("Q201", child.qid());
            assertTrue(preview.kindClassificationAudit().executed(),
                    "Preview reports the same semantic stage it executed");
        }
    }

    /** Without an entity-valued source the preview still skips semantic convergence, so
     *  it must still say that owned parts were not made; when a route's references were
     *  settled, convergence made them and the note would be false. */
    @Test void thePreviewSaysWhenOwnedPartsWereNotMade() throws Exception {
        assertTrue(previewLog(false).contains("1 owned-component field(s) NOT materialized"));
        assertTrue(!previewLog(true).contains("NOT materialized"));
    }

    private static String previewLog(boolean withRoute) throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("preview-owned");
        GeneratedClassModel character = new GeneratedClassModel("Character");
        character.membership(EntityBound.explicit(List.of("Q101")));
        GeneratedClassModel figure = new GeneratedClassModel("Figure");
        GeneratedClassModel name = new GeneratedClassModel("BirthName");
        GeneratedFieldModel birthName = character.addField(
                "birthName", FieldType.ENTITY, FieldCardinality.SINGLE);
        birthName.entityClassName("BirthName");
        birthName.mapping().productionKind(
                domain.config.FieldProductionKind.OWNED_COMPONENT);
        GeneratedFieldModel children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Figure");
        model.rootClass(character);
        name.ownedClass(true);
        name.addField("givenName", FieldType.STRING, FieldCardinality.SINGLE)
                .mapping().propertyPid("P735");
        model.addClass(figure);
        model.addClass(name);
        domain.config.OwnedClassSemantics.synchronizeOwnerReferences(model);
        List<SourceBinding> bindings = new java.util.ArrayList<>(List.of(new SourceBinding(
                SourceBindingTarget.classPopulation("Character"),
                new SourceRecipe("wikidata", "seed-list", Map.of("ids", "Q101")))));
        if (withRoute) {
            SourceBinding route = new SourceBinding(
                    SourceBindingTarget.fieldValue("Character", "children",
                            SourceBindingSlot.PRIMARY_FIELD_VALUE),
                    new SourceRecipe("wikidata", "relation-routes", Map.of("routes", """
                            [{"id":"direct","label":"Direct child","steps":[
                              {"relation":"P40","direction":"OUTGOING"}]}]
                            """)));
            domain.config.FieldSourceBindings.put(children, route);
            bindings.add(route);
        }
        SourceExecutionPlan plan = SourceExecutionPlan.compile(bindings,
                Datasources.standard());
        FakeWikidataApiClient api = new FakeWikidataApiClient()
                .entity("Q101", "Laocoon")
                .entity("Q201", "Antiphantes")
                .statement("Q101", "P40", "Q101$P40-child", "Q201", Map.of());
        StringBuilder log = new StringBuilder();
        try (var sparql = characterSource()) {
            var preview = new GenerationPipeline().fullRun(model, 1, sparql, GenerationLog.of(log::append), api,
                    new work.CancellationToken(), plan, null);
            if (withRoute) {
                assertTrue(preview.ownedCompositionAudit().executed());
                var owner = preview.dynamicObjects().getFirst();
                assertEquals("Q101", owner.qid());
                assertNull(owner.get("birthName"), "an owner link alone does not populate the component");
                assertTrue(preview.dynamicObjects().stream().noneMatch(WikidataDynamicObject::isPart));
            }
        }
        return log.toString();
    }

    private static FakeWikidataSparqlClient characterSource() {
        return new FakeWikidataSparqlClient().row(Map.of(
                "value", "http://www.wikidata.org/entity/Q101", "valueLabel", "Laocoon"));
    }

    private static WikidataDynamicObject one(Object value) {
        if (value instanceof WikidataDynamicObject object) return object;
        if (value instanceof List<?> values && values.size() == 1
                && values.getFirst() instanceof WikidataDynamicObject object) return object;
        throw new AssertionError("Expected one entity value, got " + value);
    }
}
