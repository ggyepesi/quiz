package wikidata.explore.query.logical;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Set;

import domain.build.GenerationPipeline;
import domain.build.PopulationSourceExecution;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.ModelSourceExecutionPlan;
import domain.config.PopulationSelection;
import domain.datasource.Datasources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerateDomainKindQualityTest {

    /** The old summary called this a served-type count and promised that it matched
     * reload, although it omits statement records and extra class memberships that Save
     * domain writes. The label must state the narrower fact it actually computes. */
    @Test void generationSummaryNamesExactlyWhatItCounts() {
        WikidataDynamicObject person = new WikidataDynamicObject("Q1", "One");
        person.type("Person");
        person.assignClass("Politician");
        WikidataDynamicObject duplicate = new WikidataDynamicObject("Q1", "One again");
        duplicate.type("Person");
        WikidataDynamicObject position = new WikidataDynamicObject("Q2", "Position");
        position.type("Position");
        WikidataDynamicObject statement = new WikidataDynamicObject("Q1$P39$1", "Holding");
        statement.type("OfficeHolding");

        assertEquals("""
                Generated QID entities by primary class (statement records and additional class memberships are not included):
                Person\t1
                Position\t1
                TOTAL\t2 QID entities across 2 primary class(es); 1 root class query(ies)
                This is not the saved snapshot census. Save domain writes the complete referenced object graph and reports its class-membership counts in the domain's .counts.tsv file.""",
                GenerateDomainQuery.generatedQidSummary(
                        List.of(person, duplicate, position, statement), 1));
    }

    @Test void reconcilesUnavailableKindEvidenceByIdentityNotPopulationCounts() {
        Set<String> unresolved = GenerateDomainQuery.unresolvedKindEvidenceQids(
                List.of("Q1", "Q2", "Q3"),
                Set.of("Q2", "Q3", "Q9"));

        assertEquals(Set.of("Q2", "Q3"), unresolved,
                "Q1 recovered; unrelated Q9 must not offset an unavailable identity");
    }

    @Test void allUnavailableEvidenceCanBeRepaired() {
        assertEquals(Set.of(), GenerateDomainQuery.unresolvedKindEvidenceQids(
                List.of("Q1", "Q2"), Set.of("Q9")));
    }

    @Test void supplementalQidsAreUnionedWithRatherThanReplacingConfiguredPopulation() {
        GeneratedProjectModel model = GeneratedProjectModel.constellationDemo();
        var configured = new PopulationSourceExecution.Resolution(
                PopulationSourceExecution.Resolution.Kind.LOCAL_SOURCE,
                List.of(), List.of(), null, "");

        GenerationPipeline pipeline = new GenerationPipeline();
        var plans = GenerateDomainQuery.populationPlans(
                pipeline.plan(model), pipeline.plan(model),
                configured, List.of("Q42", "Q1"));

        assertEquals(2, plans.size());
        assertEquals(model.rootClass().membership().relationPid(),
                plans.getFirst().propertyPid(),
                "the configured population remains its own query");
        assertEquals(Set.of("Q42", "Q1"), plans.getLast().includedQids(),
                "the applied graph identities use a second exact-QID query");
        assertEquals("", plans.getLast().propertyPid());
    }

    @Test void taxonomyAcquiresItsNamedStartingTaxaAlongsideGraphResults() throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(new File("../data/wikidata/taxonomy/taxonomy.model.json"));
        var taxon = model.rootClass();
        var selection = (PopulationSelection) model.resolveSelection(
                taxon.membership().selectionId(), taxon.membership().selectionName());
        var sourcePlan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var configured = PopulationSourceExecution.resolve(model, taxon, sourcePlan);
        assertTrue(configured.requiresRootQuery());

        var pipeline = new GenerationPipeline();
        var graphQids = List.of("Q2896244", "Q2898113", "Q20907554");
        var plans = GenerateDomainQuery.populationPlans(pipeline.plan(model), pipeline.plan(model),
                configured, graphQids);

        assertEquals(2, plans.size());
        assertEquals(Set.copyOf(selection.instanceQids()), plans.getFirst().includedQids());
        assertEquals(Set.of("Q25265", "Q25324"), plans.getFirst().includedQids(),
                "Generate fetches the two family roots directly");
        assertEquals(Set.copyOf(graphQids), plans.getLast().includedQids());
        assertTrue(plans.stream().allMatch(plan -> plan.sourceQid().isEmpty()
                && plan.additionalSourceQids().isEmpty()));
        assertTrue(plans.getFirst().includedFields().stream()
                .anyMatch(field -> "P171".equals(field.propertyPid())),
                "the named-population query must acquire the parent field");
        assertFalse(store.toJson(model.copy()).contains("seed-list"),
                "the class saves its selection reference without a duplicate QID list");

        selection.instanceQids(List.of());
        assertFalse(PopulationSourceExecution.resolve(model, taxon,
                ModelSourceExecutionPlan.compileStored(model, Datasources.standard())).requiresRootQuery(),
                "an empty selection must never turn into an unrestricted query");
    }

    @Test void treesAcquiresSubspeciesAsTreeAlongsideItsSpeciesQuery() throws Exception {
        var model = new GeneratedProjectModelStore().load(new File("../data/wikidata/trees/trees.model.json"));
        var tree = model.rootClass();
        var sourcePlan = ModelSourceExecutionPlan.compileStored(model, Datasources.standard());
        var configured = PopulationSourceExecution.resolve(model, tree, sourcePlan);
        assertTrue(configured.requiresRootQuery());

        var pipeline = new GenerationPipeline();
        var plans = GenerateDomainQuery.populationPlans(pipeline.plan(model), pipeline.plan(model),
                configured, List.of("Q101"));

        assertEquals(2, plans.size());
        var species = plans.getFirst();
        assertEquals("P279", species.propertyPid());
        assertEquals("Q10884", species.sourceQid());
        assertEquals("P105", species.membershipPid());
        assertEquals("Q7432", species.membershipQid());

        var subspecies = plans.getLast();
        assertEquals("Tree", subspecies.name());
        assertEquals(Set.of("Q101"), subspecies.includedQids());
        assertTrue(subspecies.propertyPid().isEmpty());
        assertTrue(subspecies.membershipPid().isEmpty(), "the species filter must not reject graph admissions");
        assertTrue(subspecies.includedFields().stream()
                .anyMatch(field -> "P171".equals(field.propertyPid())),
                "the admitted subspecies keeps its parent taxon");
    }
}
