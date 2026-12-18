package domain.config;

import domain.compile.transform.ProductCompiler;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.schema.FieldType;
import domain.provenance.InstanceSources;
import domain.provenance.WikidataSource;
import domain.provenance.WikidataStatementSource;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Mythology's narrative text is an authored generic Wikipedia source, not Java logic. */
class MythologySavedModelTest {

    @Test void episodesReadTheirSummaryFromTheWikipediaArticleIntroduction()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        GeneratedClassModel episode = model.findClass("Episode");
        GeneratedFieldModel summary = episode.fields().stream()
                .filter(field -> "summary".equals(field.name())).findFirst().orElseThrow();

        assertEquals(FieldType.TEXT, summary.type());
        assertEquals(FieldSourceType.WIKIPEDIA_ARTICLE_INTRODUCTION,
                summary.mapping().sourceType());
        var binding = summary.sourceBindings().stream()
                .filter(value -> value.target().slot()
                        == SourceBindingSlot.PRIMARY_FIELD_VALUE)
                .findFirst().orElseThrow();
        assertEquals("wikipedia", binding.recipe().providerId());
        assertEquals("article-introduction", binding.recipe().operationId());

        var plan = ModelSourceExecutionPlan.synchronizeAndCompile(
                model, domain.datasource.Datasources.standard());
        assertTrue(plan.acquires(domain.datasource.wikipedia.WikipediaDatasourceProvider
                .FAMILY_ARTICLE_INTRODUCTION_FIELD));
        assertNotNull(model.findClass("Character"));
    }

    @Test void episodeCharactersReviewTypedMentionsFromTheRetainedIntroduction()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        GeneratedFieldModel characters = model.findClass("Episode").fields().stream()
                .filter(field -> "characters".equals(field.name()))
                .findFirst().orElseThrow();

        var binding = characters.sourceBindings().stream()
                .filter(value -> value.target().slot()
                        == SourceBindingSlot.CANDIDATE_EVIDENCE)
                .findFirst().orElseThrow();
        assertTrue(domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articleIntroductionMentions(binding));
        assertEquals("Character", characters.entityClassName());
        assertEquals(FieldCardinality.COLLECTION, characters.cardinality());

        var prepared = domain.datasource.Datasources.standard().require(
                binding.recipe().providerId(), binding.recipe().operationId(),
                domain.datasource.api.DatasourceOperation.class).prepare(binding);
        assertEquals(domain.datasource.api.PreparedSourceOperation.Execution.RETAIN,
                prepared.execution(), "mentions remain review work, not generation admission");
    }

    @Test void charactersProposeEpisodesFromBoundedArticlePassages()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        GeneratedClassModel character = model.findClass("Character");
        GeneratedFieldModel narrativeText = character.fields().stream()
                .filter(field -> "narrativeText".equals(field.name()))
                .findFirst().orElseThrow();
        GeneratedFieldModel episodes = character.fields().stream()
                .filter(field -> "episodes".equals(field.name()))
                .findFirst().orElseThrow();
        var narrativeBinding = narrativeText.sourceBindings().stream()
                .filter(value -> value.target().slot()
                        == SourceBindingSlot.CANDIDATE_EVIDENCE)
                .findFirst().orElseThrow();
        var binding = episodes.sourceBindings().stream()
                .filter(value -> value.target().slot()
                        == SourceBindingSlot.CANDIDATE_EVIDENCE)
                .findFirst().orElseThrow();

        assertEquals(FieldType.TEXT, narrativeText.type());
        assertTrue(domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articlePassages(narrativeBinding));
        assertEquals(FieldType.ENTITY, episodes.type());
        assertEquals(FieldCardinality.COLLECTION, episodes.cardinality());
        assertEquals("Episode", episodes.entityClassName());
        var spec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articlePassageInstances(binding);
        assertNotNull(spec);
        assertEquals("summary", spec.textField());
        assertEquals("characters", spec.sourceField());
        assertNull(model.findClass("NarrativeWork"));
        assertNull(model.findClass("NarrativeWorkDiscovery"));
        assertTrue(model.entityKindRules().isEmpty());
        assertTrue(GeneratedProjectModelValidator.validate(model).valid(),
                GeneratedProjectModelValidator.validate(model).format());
    }

    @Test void characterChildrenUnionDirectAndQualifiedGroupMembers()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        assertFalse(model.findClass("Character").instanceMapping().requireSitelink(),
                "child routes can retain valid mythological characters without articles");
        assertEquals(6000, model.findClass("Character").instanceMapping().limit(),
                "the wider Character population must remain explicitly bounded");
        GeneratedFieldModel children = model.findClass("Character").fields().stream()
                .filter(field -> "child".equals(field.name()))
                .findFirst().orElseThrow();
        var binding = children.sourceBindings().stream()
                .filter(value -> value.target().slot()
                        == SourceBindingSlot.PRIMARY_FIELD_VALUE)
                .findFirst().orElseThrow();

        assertEquals("wikidata", binding.recipe().providerId());
        assertEquals("relation-routes", binding.recipe().operationId());
        var spec = domain.datasource.wikidata.WikidataRelationRouteSpec.parse(
                binding.recipe().parameter("routes"));
        assertEquals(java.util.List.of(
                        "Direct child: OUTGOING P40",
                        "Child by father: INCOMING P22",
                        "Members of qualified child group: OUTGOING statement:P40, "
                                + "OUTGOING qualifier:P3831, OUTGOING P527"),
                spec.routes().stream().map(route -> route.label() + ": "
                        + route.steps().stream().map(step -> step.direction() + " "
                                + step.relation().relationId())
                        .collect(java.util.stream.Collectors.joining(", "))).toList());
    }

    @Test void savedRouteEvidenceDoesNotReplaceACharactersEntitySource(@TempDir File directory)
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        var laocoon = character("Q22878", "Laocoön");
        laocoon.wikidataStatementSources(List.of(
                statement("Q22878", "P40", "Q12748409"),
                statement("Q12748409", "P22", "Q22878"),
                statement("Q22878", "P40", ""),
                statement("Q37737651", "P527", "Q12748409"),
                statement("Q37737651", "P527", "Q3991395")));
        var routedAcoetes = character("Q27921410", "Acoetes");
        routedAcoetes.wikidataStatementSources(List.of(
                statement("Q27921410", "P40", "Q22878"),
                statement("Q22878", "P22", "Q27921410")));
        var store = new WikidataDynamicObjectJsonStore();
        var snapshot = new File(directory, "mythology.snapshot.json");
        store.saveWithFieldGraph(List.of(laocoon, routedAcoetes,
                character("Q2666563", "Acoetes"), character("Q21547808", "Acoetes")), snapshot, model);
        var selected = new ArrayList<>(store.loadAllWithFieldGraph(snapshot).objects());
        assertEquals(4, selected.size(), "the fixture contains Laocoön and three Acoetes");

        ProductCompiler.compile(model, selected);

        for (var character : selected) {
            var fields = FieldSet.of(character);
            assertEquals(List.of(new WikidataSource(character.getIdentifier())),
                    InstanceSources.backing(fields).read("wikidataSource"),
                    character.getDisplayName() + " keeps its one QID source");
        }
        var reloadedLaocoon = selected.stream()
                .filter(value -> "Q22878".equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        assertEquals(5, ((List<?>) FieldSet.of(reloadedLaocoon)
                .read("wikidataStatements")).size(),
                "route evidence remains separately inspectable");
        var reloadedAcoetes = selected.stream()
                .filter(value -> "Q27921410".equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        assertEquals(2, ((List<?>) FieldSet.of(reloadedAcoetes)
                .read("wikidataStatements")).size());
    }

    private static WikidataDynamicObject character(String qid, String name) {
        var character = new WikidataDynamicObject(qid, name);
        character.type("Character");
        return character;
    }

    private static WikidataStatementSource statement(String subject, String property, String object) {
        return new WikidataStatementSource(subject + "$" + property + "-" + object,
                subject, property, object, "");
    }
}
