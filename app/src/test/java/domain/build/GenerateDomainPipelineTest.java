package domain.build;

import domain.config.EntityBound;
import org.junit.jupiter.api.Test;
import process.ProcessWorkflowPipeline;
import domain.config.EntityKindRule;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.FieldSourceType;
import domain.config.OwnedFieldSources;

import java.io.File;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import wikidata.api.FactDemandPlan;

class GenerateDomainPipelineTest {

    @Test void anInvalidModelProducesAnExplainedBlockedPlan() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel broken = new GeneratedClassModel("Broken");
        broken.baseClassName("Broken");
        model.rootClass(broken);
        CompiledPipelineRun run = CompiledPipelineRun.compile(
                PipelineRequest.generateDomain(model));

        ProcessWorkflowPipeline pipeline = GenerateDomainPipeline.configured(run);

        assertEquals(1, pipeline.snapshot().size());
        assertEquals(GenerateDomainPipeline.PLAN,
                pipeline.snapshot().get(0).phase().id());
        assertTrue(String.join("\n", pipeline.snapshot().get(0).phase().details())
                .contains("BLOCKED"));
    }

    /** A legacy editor can have an applied change not yet banked as a binding. Generate
     *  must describe the same resolved recipe the runner will consume, not the old one. */
    @Test void thePlanTabShowsTheInfoboxParameterThatWillActuallyBeRead() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel movie = new GeneratedClassModel("Movie");
        var country = movie.addField("country", FieldType.STRING, FieldCardinality.SINGLE);
        domain.config.FieldSourceBindings.put(country, new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue("Movie", "country",
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new domain.datasource.api.SourceRecipe("wikipedia", "infobox-parameter",
                        java.util.Map.of("property", "Infobox film.old"))));
        country.mapping().propertyPid("Infobox film.country");
        model.rootClass(movie);

        String evidence = details(
                GenerateDomainPipeline.configured(model),
                GenerateDomainPipeline.EXTERNAL_EVIDENCE);

        assertTrue(evidence.contains(
                "Movie.country — English Wikipedia infobox value Infobox film.country — fills the field"),
                evidence);
        assertFalse(evidence.contains("Infobox film.old"), evidence);
        assertEquals("Infobox film.old", country.sourceBindings().getFirst().recipe().parameters().get("property"),
                "planning a run does not bank edits in the editor's model");
    }

    @Test void generateRetainsEnneadEvidenceWithoutListingBuildOrReviewWork() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));

        var phase = GenerateDomainPipeline.configured(model).snapshot().stream()
                .filter(state -> state.phase().id().equals(GenerateDomainPipeline.EXTERNAL_EVIDENCE))
                .findFirst().orElseThrow().phase();

        var retained = phase.details().stream()
                .filter(line -> line.contains("Rendered.Members")).findFirst().orElseThrow();
        assertEquals("EgyptianDeityGroup.members — English Wikipedia infobox row Rendered.Members"
                + " — group-side membership list — retains source evidence", retained);
        var examples = phase.explanation().examples().toString();
        assertTrue(examples.contains("Rendered.Members"), examples);
        assertTrue(examples.contains("retains source evidence"), examples);
        var text = phase.details() + " " + examples;
        assertFalse(text.contains("replaces the list"), text);
        assertFalse(text.contains("adds links"), text);
        assertFalse(text.contains("proposes changes"), text);
        assertFalse(text.contains("English Wikipedia article sentence:"), text);
    }

    @Test void generateAndBuildNameEachOwnedFieldProductionSite() {
        var model = new GeneratedProjectModel();
        var owner = new GeneratedClassModel("CelestialBody");
        owner.membership(EntityBound.explicit(List.of("Q2")));
        model.rootClass(owner);
        var part = new GeneratedClassModel("Discovery");
        part.ownedClass(true);
        part.addField("date", FieldType.DATE, FieldCardinality.SINGLE);
        model.addClass(part);
        for (String name : List.of("firstDiscovery", "rediscovery")) {
            var site = owner.addField(name, FieldType.ENTITY, FieldCardinality.SINGLE);
            site.entityClassName(part.className());
            site.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
            var override = OwnedFieldSources.ensureOverride(site, "date");
            override.mapping().sourceType(FieldSourceType.WIKIPEDIA_INFOBOX);
            override.mapping().propertyPid("Infobox body." + name);
        }

        var compiled = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(compiled.blocked(), compiled.explain());
        String generate = details(GenerateDomainPipeline.configured(compiled),
                GenerateDomainPipeline.EXTERNAL_EVIDENCE);
        var step = new domain.config.BuildOperation(
                domain.config.BuildOperation.Kind.GENERATE_PROJECT, "");
        var build = BuildSources.of(compiled.request().model(), List.of(
                new ProjectBuild.Step(step, "Generate project", ProjectBuild.State.READY, List.of())));
        assertEquals(2, BuildSourcesTest.mappings(build)
                .filter(entry -> entry.target().startsWith("Discovery.date")).count());

        for (String name : List.of("firstDiscovery", "rediscovery")) {
            String target = "Discovery.date (when produced by CelestialBody." + name + ")";
            assertTrue(generate.contains(target + " — English Wikipedia infobox value Infobox body."
                    + name + " — fills the field"), generate);
            assertTrue(BuildSourcesTest.mappings(build).anyMatch(entry -> entry.target().equals(target)
                    && entry.effect().reads().endsWith("Infobox body." + name)), build.toString());
        }
    }

    @Test void statementAcquisitionShowsItsSourcePropertyQualifiersAndConstruction() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        var statementSource = new domain.config.StatementClassSource("P1411");
        statementSource.objectBound(EntityBound.explicit(List.of("Q19020")));
        nomination.statementSource(statementSource);
        var category = nomination.addField(
                "category", FieldType.ENTITY, FieldCardinality.SINGLE);
        category.mapping().productionKind(FieldProductionKind.STATEMENT_OBJECT);
        var nominee = nomination.addField(
                "nominee", FieldType.ENTITY, FieldCardinality.COLLECTION);
        nominee.mapping().qualifierPid("P2453");
        // Declared, not implied: reification used to invent a "source" field for
        // the subject, so fixtures inherited one they never wrote down. A
        // statement must now say where its subject goes.
        nomination.addField("source", FieldType.ENTITY, FieldCardinality.SINGLE)
                .mapping().productionKind(
                        domain.config.FieldProductionKind.STATEMENT_SUBJECT);
        // A statement class states its key; nothing chooses one for it.
        nomination.canonical().keyFields().addAll(
                domain.config.StatementIdentity.structuralKey(nomination));
        model.rootClass(nomination);

        ProcessWorkflowPipeline pipeline = GenerateDomainPipeline.configured(model);
        String acquisition = details(pipeline, GenerateDomainPipeline.ACQUIRE_STATEMENTS);
        assertTrue(acquisition.contains("discover subjects"), acquisition);
        assertTrue(acquisition.contains("P1411 statements"), acquisition);
        assertTrue(acquisition.contains("nominee ← P2453 (ENTITY, list)"), acquisition);
        String construction = details(pipeline, GenerateDomainPipeline.CONSTRUCT);
        assertTrue(construction.contains("promote __Nomination records"), construction);
        assertTrue(construction.contains("value → category"), construction);
        FactDemandPlan demands = GenerationFactDemandPlan.compile(model);
        assertTrue(demands.all().stream().anyMatch(d ->
                        d.consumer().equals("statement acquisition")
                                && d.propertyPids().contains("P1411")),
                demands.all().toString());
    }

    @Test void derivesFieldPropertyKindAndOwnedDetailsFromTheConfiguredModel() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        nomination.membership(EntityBound.relation("P31", List.of("Q1"), false));
        var nominee = nomination.addField(
                "nominee", FieldType.ENTITY, FieldCardinality.SINGLE);
        nominee.entityClassName("Nominee");
        nominee.mapping().propertyPid("P2453");
        model.rootClass(nomination);

        GeneratedClassModel nomineeClass = new GeneratedClassModel("Nominee");
        var type = nomineeClass.addField(
                "type", FieldType.ENTITY, FieldCardinality.COLLECTION);
        type.entityClassName("NomineeType");
        type.mapping().propertyPid("P31");
        model.addClass(nomineeClass);
        model.addClass(new GeneratedClassModel("NomineeType"));

        GeneratedClassModel person = new GeneratedClassModel("Person");
        var name = person.addField(
                "name", FieldType.ENTITY, FieldCardinality.SINGLE);
        name.entityClassName("Name");
        name.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
        model.addClass(person);
        GeneratedClassModel nameClass = new GeneratedClassModel("Name");
        nameClass.ownedClass(true);
        model.addClass(nameClass);
        model.addEntityKindRule(new EntityKindRule("Person", List.of("Q5")));

        ProcessWorkflowPipeline pipeline = GenerateDomainPipeline.configured(model);

        assertEquals(9, pipeline.snapshot().size());
        String roleDetails = details(pipeline, GenerateDomainPipeline.ROLE_EVIDENCE);
        assertTrue(roleDetails.contains("Nominee.type")
                && roleDetails.contains("NomineeType") && roleDetails.contains("P31"),
                roleDetails);
        assertTrue(details(pipeline, GenerateDomainPipeline.CLASSIFY)
                .contains("Person ← P31 in Q5 — candidates from Nominee.type"));
        String ownedDetails = details(pipeline, GenerateDomainPipeline.OWNED);
        assertTrue(ownedDetails.contains("Person.name")
                && ownedDetails.contains("Name") && ownedDetails.contains("owner QID"),
                ownedDetails);

        var semantic = pipeline.snapshot().stream()
                .filter(state -> state.phase().id().equals(GenerateDomainPipeline.SEMANTIC))
                .findFirst().orElseThrow().phase().explanation();
        assertTrue(semantic.operations().stream().anyMatch(s -> s.startsWith("Repeat")),
                semantic.operations().toString());
        assertTrue(semantic.operations().stream().anyMatch(s ->
                        s.contains("⟨entity QID, property⟩")
                                && s.contains("before acquisition")),
                semantic.operations().toString());
        assertTrue(semantic.examples().stream().anyMatch(e ->
                        e.title().startsWith("Plan facts before loading ")
                                && e.evidence().stream().anyMatch(value ->
                                value.contains("P31"))
                                && e.output().stream().anyMatch(value ->
                                value.contains("retention plans"))),
                semantic.examples().toString());
        assertTrue(semantic.references().stream().anyMatch(r ->
                r.kind() == process.PhaseExplanation.ReferenceKind.KIND_RULE
                        && r.owner().equals("Person")));
        assertTrue(semantic.examples().stream().anyMatch(e ->
                e.title().contains("Classify") && e.evidence().stream()
                        .anyMatch(value -> value.contains("Q5"))),
                semantic.examples().toString());
        assertTrue(semantic.examples().stream().anyMatch(e ->
                e.title().contains("owned Name")), semantic.examples().toString());

        var discovery = pipeline.snapshot().stream()
                .filter(state -> state.phase().id().equals(GenerateDomainPipeline.DISCOVER))
                .findFirst().orElseThrow().phase().explanation();
        assertTrue(discovery.examples().stream().anyMatch(e ->
                e.title().equals("Discover Nomination")), discovery.examples().toString());
        assertTrue(discovery.operations().stream().anyMatch(e ->
                        e.contains("downstream fact needs")), discovery.operations().toString());
        assertTrue(discovery.examples().stream().anyMatch(e ->
                        e.title().equals("Carry facts forward for Nomination")
                                && e.evidence().stream().anyMatch(v -> v.contains("P31"))
                                && e.output().stream().anyMatch(v -> v.contains("instead of refetching"))),
                discovery.examples().toString());
        assertTrue(GenerationFactDemandPlan.compile(model).all().stream().anyMatch(d ->
                        d.consumer().equals("semantic convergence")
                                && d.targetClass().equals("Nominee")
                                && d.propertyPids().contains("P31")),
                GenerationFactDemandPlan.compile(model).all().toString());
    }

    private static String details(ProcessWorkflowPipeline pipeline, String id) {
        return String.join("\n", pipeline.snapshot().stream()
                .filter(state -> state.phase().id().equals(id)).findFirst().orElseThrow()
                .phase().details());
    }
}
