package domain.config;

import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.build.DomainSave;
import domain.datasource.schema.FieldType;
import domain.datasource.Datasources;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.regionmap.OpenMap;
import domain.datasource.regionmap.RegionMapDatasourceProvider;
import wikidata.query.template.rule.RuleNodeQueryBuilder;

import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConstellationsSavedModelTest {
    private static final File MODEL =
            new File("../data/wikidata/constellations/constellations.model.json");

    @Test void theClassMapUsesTheSavedCodeAlongsideTheIndependentImageRecipe() throws Exception {
        var model = new GeneratedProjectModelStore().load(MODEL);
        var constellation = model.findClass("Constellation");
        var binding = OpenMapBinding.of(constellation);
        var expected = new SourceRecipe(OpenMap.ID, OpenMap.CONSTELLATION, Map.of(OpenMap.IAU_ABBREVIATION, "abbreviation"));
        assertEquals(expected, binding.recipe());
        assertEquals(binding, OpenMapBinding.of(model.copy().findClass("Constellation")));
        var method = OpenMapBinding.resolve(model, binding, Datasources.standard());
        assertEquals("OpenMap.constellation", method.displayName());
        assertEquals(SourceValueKind.MAP_VIEW, method.outputSchema().kind());
        assertEquals(List.of(SourceEffect.Stage.OPEN_MAP), method.effect(binding).runsDuring());
        assertEquals(0, SourceExecutionPlan.compile(List.of(binding), Datasources.standard()).selfAcquiring());
        var withoutMap = model.copy();
        OpenMapBinding.replace(withoutMap.findClass("Constellation"), null);
        String generationSignature = DomainSave.signature(model);
        assertTrue(!generationSignature.isBlank());
        assertEquals(generationSignature, DomainSave.signature(withoutMap));
        assertTrue(ConfigurationReferenceInventory.of(model).referencesToField(constellation.fields().stream()
                .filter(field -> field.name().equals("abbreviation")).findFirst().orElseThrow()).stream()
                .anyMatch(reference -> reference.relation() == ConfigurationReferenceInventory.Relation.DATASOURCE_RECIPE_FIELD));
        var image = constellation.fields().stream().filter(field -> field.name().equals("skyLocation"))
                .findFirst().orElseThrow();
        assertEquals(FieldType.IMAGE, image.type());
        assertTrue(image.sourceBindings().stream().anyMatch(imageBinding ->
                RegionMapDatasourceProvider.HIGHLIGHT_REGION.equals(imageBinding.recipe().operationId())));
    }

    @Test void theDeclarationIsRequiredAndItsImportDoesNotChangeTheSnapshotSignature() throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(MODEL);
        var binding = OpenMapBinding.of(model.findClass("Constellation"));
        var declaration = OpenMapBinding.declaration(model, binding);
        assertEquals("Datasources", declaration.owner().importedFrom());

        var withoutImport = model.withoutResolvedImports();
        withoutImport.imports(withoutImport.imports().stream()
                .filter(reference -> !reference.modelName().equals("Datasources")).toList());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> OpenMapBinding.resolve(withoutImport, binding, Datasources.standard()));
        var baseline = ModelImportResolver.resolve(withoutImport, name -> store.loadRaw(
                dataset.DomainStorage.in(new File("../data/wikidata")).modelFile(name)));
        OpenMapBinding.replace(baseline.findClass("Constellation"), null);
        assertEquals(DomainSave.signature(baseline), DomainSave.signature(model));
    }

    @Test void constellationUsesReusableDiscoveryAndArticleCorrespondence()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(MODEL);
        GeneratedFieldModel discovery = model.findClass("Constellation").fields().stream()
                .filter(field -> field.name().equals("discovery"))
                .findFirst().orElseThrow();
        GeneratedClassModel constellation = model.findClass("Constellation");

        assertEquals("Discovery", discovery.entityClassName());
        assertEquals(FieldProductionKind.OWNED_COMPONENT,
                discovery.mapping().productionKind());
        org.junit.jupiter.api.Assertions.assertNull(
                model.findClass("ConstellationDiscovery"));
        assertEquals("Discovery", model.findClass("Discovery").importedFrom());
        assertEquals("Astronomy", model.findClass("CelestialBody").importedFrom());
        assertEquals("Astronomy", model.findClass("Star").importedFrom());
        assertEquals("Astronomy", model.findClass("BrightStar").importedFrom());
        assertEquals("Astronomy", model.findClass("NamedGalaxyStar").importedFrom());
        assertEquals("Astronomy", model.findClass("Galaxy").importedFrom());
        assertEquals("CelestialBody", model.findClass("Star").baseClassName());
        assertEquals(2, model.generationDepth());
        assertEquals(2, constellation.generationDepth());
        assertEquals(java.util.List.of("Q8928", "Q4193029"),
                constellation.membership().qids());
        assertTrue(constellation.instanceMapping().excludedQids().contains("Q4158896"));
        assertTrue(constellation.fields().stream()
                .filter(field -> field.name().equals("abbreviation"))
                .findFirst().orElseThrow().required(),
                "the IAU abbreviation is the positive boundary of the 88-constellation set");
        assertTrue(model.entityRepresentationRules().stream().anyMatch(rule ->
                rule.roleClassName().equals("Owner")
                        && rule.representationClassName().equals("Constellation")));
        assertTrue(model.entityRepresentationRules().stream().anyMatch(rule ->
                rule.roleClassName().equals("Owner")
                        && rule.representationClassName().equals("CelestialBody")));
        assertNotNull(ClassSourceBindings.articleCorrespondence(
                model.findClass("Constellation")));
        assertTrue(ArticleCorrespondencePlan.classes(model,
                ModelSourceExecutionPlan.compile(model, domain.datasource.Datasources.standard()))
                .contains("Star"));
        assertTrue(GeneratedProjectModelValidator.validate(model).valid());
        assertEquals(java.util.List.of(BuildOperation.Kind.GENERATE_PROJECT,
                        BuildOperation.Kind.SAVE_PROJECT_RESULT),
                model.buildOperations().stream().map(BuildOperation::kind).toList(),
                "the saved configuration is executable without the desktop UI");

        domain.compile.rule.RuleNode rule =
                domain.compile.rule.RuleTreeCompiler.compileProject(model);
        String rootQuery = wikidata.query.template.rule.RuleNodeQueryBuilder
                .valuesQuery(rule);
        assertTrue(rule.excludedQids().contains("Q4158896"));
        assertTrue(rootQuery.contains("FILTER(?value NOT IN (wd:Q4158896))"), rootQuery);
        GeneratedFieldModel locatorMap = constellation.fields().stream()
                .filter(field -> field.name().equals("locatorMap")).findFirst().orElseThrow();
        assertEquals(FieldType.IMAGE, locatorMap.type());
        assertEquals(FieldCardinality.SINGLE, locatorMap.cardinality());
        assertTrue(rule.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("locatorMap") && field.propertyPid().equals("P242")));
        assertTrue(rule.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("chart") && field.propertyPid().equals("P18")));

        domain.compile.rule.RuleNode stars = rule.edges().stream()
                .filter(edge -> edge.fieldName().equals("stars"))
                .findFirst().orElseThrow().childNode();
        assertEquals(new wikidata.QualifierCondition(
                        "P972", java.util.List.of("Q499138")),
                stars.membershipFilterQualifierCondition(),
                "the imported BrightStar boundary reaches the Constellation.stars query");

        domain.compile.rule.RuleNode galaxies = rule.edges().stream()
                .filter(edge -> edge.fieldName().equals("galaxies"))
                .findFirst().orElseThrow().childNode();
        assertEquals("P59", galaxies.propertyPid());
        assertEquals(RuleDirection.ITEM_TO_ROOT,
                galaxies.direction());
        assertEquals("P31", galaxies.membershipPid());
        assertEquals("Q318", galaxies.membershipQid());
        assertTrue(galaxies.membershipFilterIncludesDescendants());
        assertTrue(galaxies.requireSitelink());
        assertEquals(6, galaxies.limit());
        assertEquals(java.util.List.of(RelatedRankCriterion.value("apparentMagnitude", false)),
                galaxies.relatedRanking());

        domain.compile.rule.RuleNode galaxyStars = galaxies.edges().stream()
                .filter(edge -> edge.fieldName().equals("stars"))
                .findFirst().orElseThrow().childNode();
        assertEquals("P361", galaxyStars.propertyPid());
        assertEquals(RuleDirection.ITEM_TO_ROOT,
                galaxyStars.direction());
        assertEquals("P31", galaxyStars.membershipPid());
        assertEquals("Q523", galaxyStars.membershipQid());
        assertTrue(galaxyStars.membershipFilterIncludesDescendants());
        assertTrue(galaxyStars.requireSitelink());
        assertEquals(6, galaxyStars.limit());
        assertEquals(java.util.List.of(RelatedRankCriterion.value("apparentMagnitude", false)),
                galaxyStars.relatedRanking());

        var savedRule = new ObjectMapper().readTree(new File(MODEL.getParentFile(), "constellations.ruletree.json"));
        assertTrue(savedRule.findValuesAsText("propertyPid").contains("P242"));
        assertEquals(3, savedRule.findValues("relatedRanking").size());
        for (var ranking : savedRule.findValues("relatedRanking")) {
            assertEquals("FIELD", ranking.at("/1/0/kind").asText());
            assertEquals("apparentMagnitude", ranking.at("/1/0/field").asText());
            assertTrue(!ranking.at("/1/0/descending").asBoolean());
        }
        String brightest = RuleNodeQueryBuilder.childQueryForParent(stars, "Q10578", stars.limit());
        assertTrue(brightest.matches("(?s).*ORDER BY ASC\\(\\?apparentMagnitude_\\d+\\).*LIMIT 6.*"), brightest);
    }
}
