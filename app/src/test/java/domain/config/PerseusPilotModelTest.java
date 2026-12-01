package domain.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.build.BuildSources;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.build.PopulationSourceExecution;
import domain.compile.rule.RuleTreeCompiler;
import domain.datasource.Datasources;
import domain.datasource.api.SourceEffect;
import domain.datasource.text.TextDatasourceProvider;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.query.template.rule.RuleNodeQueryBuilder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerseusPilotModelTest {
    @TempDir Path temp;

    @Test void mythologyUsesOneExplicitWorkAndTheSharedPassageReviewRecipe() throws Exception {
        var store = new GeneratedProjectModelStore();
        var modelFile = new File("../data/wikidata/mythology/mythology.model.json");
        assertFalse(textSourceJson(modelFile).has("division"), "Perseus needs no saved division");
        var mythology = store.load(modelFile);
        var saved = temp.resolve("mythology.model.json").toFile();
        store.save(mythology, saved);
        var reopened = store.load(saved);
        assertTrue(GeneratedProjectModelValidator.validate(reopened).valid());

        var source = reopened.textSources().getFirst();
        assertEquals(1, reopened.textSources().size());
        assertEquals(TextSource.Site.PERSEUS, source.site());
        assertEquals("Q817383", source.workQid());
        assertNull(source.division());
        assertFalse(textSourceJson(saved).has("division"));
        assertEquals(List.of("urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5"), source.pages());
        assertTrue(source.isConfigured());

        var work = reopened.findClass("ClassicalWork");
        assertEquals(EntityBound.explicit(List.of(source.workQid())), work.membership());
        var passages = work.fields().stream().filter(f -> f.name().equals("passages"))
                .findFirst().orElseThrow();
        assertEquals("ClassicalPassage", passages.entityClassName());
        var binding = FieldSourceBindings.bindings(passages, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .getFirst();
        var spec = TextDatasourceProvider.textPassageInstances(binding);
        assertEquals(List.of(source.declarationId()), List.copyOf(spec.textSources()));
        var passage = reopened.findClass(passages.entityClassName());
        assertEquals(EntityBound.unbounded(), passage.membership(),
                "the review—not a population query—creates passage instances");
        assertEquals("Character", passage.fields().stream()
                .filter(f -> f.name().equals(spec.referencesField()))
                .findFirst().orElseThrow().entityClassName());
    }

    @Test void mythologyGenerationQueriesExactlyTheExplicitClassicalWorkQid() throws Exception {
        var mythology = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        var run = CompiledPipelineRun.compile(PipelineRequest.generateDomain(mythology));
        assertFalse(run.blocked(), run.explain());
        var project = run.request().model();
        var work = project.findClass("ClassicalWork");
        assertTrue(work.seedQids().isEmpty(), "the explicit membership must suffice on its own");

        var input = PopulationSourceExecution.resolve(project, work, run.domainSources());
        assertTrue(input.available(), input.reason());
        assertTrue(input.requiresRootQuery());
        var rule = input.apply(RuleTreeCompiler.compileClass(work, project));
        assertEquals(List.of("Q817383"), List.copyOf(rule.includedQids()));
        assertTrue(rule.allSourceQids().isEmpty(), "Q817383 is a member, not a type");
        String query = RuleNodeQueryBuilder.fieldOptimizedValuesQuery(rule);
        assertTrue(query.contains("VALUES ?value { wd:Q817383 }"), query);
    }

    @Test void generatingOnlyClassicalWorkKeepsTheCharacterDeclarationThatTheProjectReferences()
            throws Exception {
        var mythology = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        var work = mythology.findClass("ClassicalWork");
        var scoped = mythology.copyWithRoot(work);

        // The class-generation query compiles its detached project before any acquisition.
        // Changing the extraction root used to remove Character and invalidate DeityGroupDiscovery.
        var run = CompiledPipelineRun.compile(
                PipelineRequest.generateClassPreview(scoped, work.className(), work.generationDepth()));
        assertFalse(run.blocked(), run.explain());
        assertEquals("ClassicalWork", run.model().rootClass().className());
        assertEquals("Character", run.request().model().findClass("Character").className());
        assertEquals(mythology.classes().stream().map(GeneratedClassModel::declarationId).toList(),
                run.request().model().classes().stream().map(GeneratedClassModel::declarationId).toList());
        assertEquals("Character", mythology.rootClass().className(), "the live project is unchanged");
    }

    @Test void anOldDivisionIsIgnoredAndNotSavedAgainRegardlessOfPropertyOrder() throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = Files.readString(Path.of("../data/wikidata/mythology/mythology.model.json"));
        String site = "\"site\" : \"PERSEUS\"";
        String division = "\"division\" : \"NUMBERED_CHAPTERS\"";
        assertTrue(model.contains(site));
        for (String old : List.of(division + ", " + site, site + ", " + division)) {
            var file = temp.resolve("old.model.json");
            Files.writeString(file, model.replace(site, old));
            var loaded = store.load(file.toFile());
            assertTrue(GeneratedProjectModelValidator.validate(loaded).valid());
            assertNull(loaded.textSources().getFirst().division());
            store.save(loaded, file.toFile());
            assertFalse(textSourceJson(file.toFile()).has("division"));
        }
    }

    private static JsonNode textSourceJson(File file) throws Exception {
        return new ObjectMapper().readTree(file).path("textSources").path(1).path(0);
    }

    @Test void bothModelsNameTheRealSourceInTheirTreeAndBuildReviewSection() throws Exception {
        var registry = Datasources.standard();
        assertTrue(registry.provider(WikipediaDatasourceProvider.ID).orElseThrow()
                .operation(TextDatasourceProvider.TEXT_PASSAGE_INSTANCES).isEmpty());

        assertReviewSource("mythology", "ClassicalWork", "passages", "Perseus Digital Library",
                "urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5");
        assertReviewSource("norsemythology", "NorseLiteraryWork", "stories", "Wikisource (English)",
                "Gylfaginning");
    }

    private static void assertReviewSource(String id, String type, String fieldName,
            String site, String location) throws Exception {
        var registry = Datasources.standard();
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/" + id + "/" + id + ".model.json"));
        var owner = model.findClass(type);
        var field = owner.fields().stream().filter(f -> f.name().equals(fieldName))
                .findFirst().orElseThrow();
        var binding = FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .getFirst();
        assertEquals(TextDatasourceProvider.ID, binding.recipe().providerId());
        var operation = binding.resolve(registry);
        assertEquals("text-passage-instances", operation.prepare(binding).familyId());
        var step = ModelSourceExecutionPlan.compileStored(model, registry).step(binding.target());
        assertEquals(List.of(SourceEffect.Stage.FIND_DATA), step.effect().runsDuring());
        assertTrue(step.effect().reads().contains(site), step.effect().reads());
        assertTrue(step.effect().reads().contains(location), step.effect().reads());
        var review = BuildSources.of(model, List.of()).stream()
                .flatMap(source -> source.contributions().stream()).flatMap(contribution -> contribution.mappings().stream())
                .filter(mapping -> mapping.source() != null && mapping.source().binding().equals(binding))
                .findFirst().orElseThrow();
        assertEquals("Find data review only", review.buildPlacement());
        assertEquals(step.effect(), review.effect(), "Build uses the compiled effect");
        assertTrue(review.effect().reads().contains(site), review.effect().reads());
        assertTrue(review.effect().reads().contains(location), review.effect().reads());
        assertFalse(review.effect().reads().contains("Wikipedia"), review.effect().reads());

        var tree = FieldConfigurationProjection.project(model, owner, field, registry);
        var captions = flatten(tree).map(ConfigurationNode::caption).toList();
        assertTrue(captions.contains("Configured text sources — Text passages as instances"), captions.toString());
        assertTrue(captions.contains("Reads: " + review.effect().reads()), captions.toString());
    }

    private static Stream<ConfigurationNode> flatten(ConfigurationNode node) {
        return Stream.concat(Stream.of(node), node.children().stream().flatMap(PerseusPilotModelTest::flatten));
    }

    @Test void theReviewRecipeIsInvalidAsAPrimaryOrFallbackValueSource() throws Exception {
        for (var slot : List.of(SourceBindingSlot.PRIMARY_FIELD_VALUE, SourceBindingSlot.FALLBACK_FIELD_VALUE)) {
            var registry = Datasources.standard();
            var model = new GeneratedProjectModelStore().load(
                    new File("../data/wikidata/mythology/mythology.model.json"));
            var field = model.findClass("ClassicalWork").fields().stream()
                    .filter(value -> value.name().equals("passages")).findFirst().orElseThrow();
            var review = FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
            FieldSourceBindings.put(field, new SourceBinding(
                    SourceBindingTarget.fieldValue("ClassicalWork", field.name(), slot), review.recipe()));
            if (slot == SourceBindingSlot.PRIMARY_FIELD_VALUE) {
                field.mapping().sourceType(FieldSourceType.DATASOURCE);
            }
            var validation = GeneratedProjectModelValidator.validate(model);
            assertFalse(validation.valid(), slot.toString());
            assertTrue(validation.format().contains("does not supply field values during Generate or Enrich"),
                    validation.format());
            var error = assertThrows(IllegalArgumentException.class,
                    () -> ModelSourceExecutionPlan.compileStored(model, registry));
            assertTrue(error.getMessage().contains("does not supply field values during Generate or Enrich"),
                    error.getMessage());
        }
    }

    @Test void aCompiledStepKeepsItsDescriptionUntilTheModelIsRecompiled() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        var registry = Datasources.standard();
        var source = model.textSources().getFirst();
        var recipe = FieldSourceBindings.bindings(model.findClass("ClassicalWork").fields().stream()
                .filter(field -> field.name().equals("passages")).findFirst().orElseThrow(),
                SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        var step = ModelSourceExecutionPlan.compileStored(model, registry).step(recipe.target());
        String before = step.effect().reads();

        source.pages(List.of("urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.6"));
        assertEquals(before, step.effect().reads(), "the compiled plan does not consult the mutable editor");
        var recompiled = ModelSourceExecutionPlan.compileStored(model, registry).step(recipe.target());
        assertTrue(recompiled.effect().reads().contains("perseus-eng2:2.6"), recompiled.effect().reads());
    }

    @Test void perseusDoesNotAcceptArbitraryUrlsOrSectionUrnsAsChapterLocators() {
        var source = new TextSource("Apollodorus");
        source.workQid("Q817383");
        source.site(TextSource.Site.PERSEUS);
        for (String bad : List.of("https://example.test",
                "urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5.5")) {
            source.pages(List.of(bad));
            assertTrue(source.locatorProblem().contains("book.chapter"), bad);
        }
    }
}
