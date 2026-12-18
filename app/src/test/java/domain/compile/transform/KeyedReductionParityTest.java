package domain.compile.transform;

import canonical.CanonicalizationPlan;
import canonical.CanonicalizationEngine;
import canonical.KeyComponent;
import canonical.KeyedReduction;
import canonical.StableKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import domain.compile.CanonicalizationPlans;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.testing.SavedDomainSnapshot;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Milestone 2's exit condition: the new engine, run over what the old paths already
 * produced, reaches the same instances.
 *
 * <p>The pattern is {@code CompiledTransformParityTest}'s — run both and assert they
 * agree — because that is what makes a two-path window safe. Without it the new engine's
 * correctness is first established at regeneration, which is also the acceptance test,
 * and one event cannot establish two different things.
 *
 * <p>The input is a SHIPPED snapshot: instances the old paths produced, in the shape they
 * produced them. Re-partitioning them by their class's own key must give one instance per
 * instance, because they have already been reduced. Anything else means the two paths
 * disagree about what the key says.
 */
class KeyedReductionParityTest {

    private record Domain(GeneratedProjectModel model,
                          Map<String, List<WikidataDynamicObject>> byClass) { }

    private static Domain load(SavedDomainSnapshot snapshot, Path workspace) throws Exception {
        Map<String, List<WikidataDynamicObject>> byClass = new LinkedHashMap<>();
        for (WikidataDynamicObject object : snapshot.loadObjects()) {
            if (object == null || object.typeKey() == null) continue;
            byClass.computeIfAbsent(object.typeKey(), ignored -> new ArrayList<>()).add(object);
        }
        return new Domain(snapshot.loadModel(workspace), byClass);
    }

    /**
     * Already-reduced instances survive the engine unchanged.
     *
     * <p>This is the parity claim in its strongest usable form. A saved instance is the
     * old paths' answer; feeding it back through the new key must not merge two of them
     * or split one, because the key is the same key. A merge here would mean the old path
     * kept two records the model says are one; a split cannot happen without the key
     * meaning something different.
     */
    @ParameterizedTest
    @MethodSource("domain.testing.SavedDomainSnapshot#examples")
    void reducingWhatTheSavedPathsProducedChangesNothing(SavedDomainSnapshot snapshot, @TempDir Path workspace)
            throws Exception {
        List<String> disagreements = new ArrayList<>();
        Domain domain = load(snapshot, workspace);
        for (GeneratedClassModel clazz : domain.model().classes()) {
            List<WikidataDynamicObject> instances =
                    domain.byClass().getOrDefault(clazz.className(), List.of());
            if (instances.isEmpty()) continue;

            CanonicalizationPlan plan = CanonicalizationPlans.of(clazz);
            if (!plan.identified()) continue;

            KeyedReduction.Result result = CanonicalizationEngine.canonicalize(
                    plan, WikidataCandidates.of(instances), WikidataCandidates.stableForm());

            // Count produced instances. An unkeyed candidate can be reported and still be dropped.
            if (result.instances().size() != instances.size()) {
                disagreements.add(clazz.className() + ": " + instances.size() + " saved became "
                        + result.instances().size() + " instance(s), "
                        + result.reducedPartitions() + " combined, "
                        + result.unkeyed().size() + " missing a key component");
            }
        }
        assertEquals(List.of(), disagreements,
                "the same key over already-reduced instances must be a no-op");
    }

    /**
     * The candidate contract reads what normalization produced and does not recompute it.
     * An entity's identity is its QID, qualified; a part's is the owner-plus-site key
     * composed when it was produced.
     */
    @Test void identitiesAreReadFromWhatProductionAlreadyDecided() {
        var person = record("Q42", "Person");
        assertEquals("wikidata:Q42", WikidataCandidates.of(person)
                        .structuralIdentity(KeyComponent.Kind.SOURCE_IDENTITY),
                "provider-qualified, so no two datasources collide by accident");

        var name = record("Person:Q42:birthName", "Name");
        name.part(true);
        assertEquals(StableKey.encode(List.of("Name", "Person:Q42:birthName")),
                WikidataCandidates.of(name).structuralIdentity(KeyComponent.Kind.OWNER_SITE_IDENTITY),
                "the part keeps the identity assigned when it was produced");
    }

    @Test void aCatalogueIdentityDoesNotDependOnHavingAWikidataQid() {
        var member = record("catalogue:record-1", "Language");
        assertEquals("", member.qid());
        assertEquals("catalogue:record-1",
                WikidataCandidates.of(member).structuralIdentity(KeyComponent.Kind.SOURCE_IDENTITY));

        var nameOnly = new WikidataDynamicObject("", "catalogue:record-1");
        assertEquals("", WikidataCandidates.of(nameOnly).structuralIdentity(KeyComponent.Kind.SOURCE_IDENTITY));
    }

    /**
     * A reified statement's occurrence identity is supplied, because it was always
     * there: the record's own identifier IS the Wikidata statement id.
     *
     * <p>This asserted the opposite, on a false premise of mine — that acquisition did
     * not store the GUID. Every shipped statement class is identified by one:
     * "q76555$82129A1D-…" for a holding, "Q72717$67ADCA97-…" for a nomination. The gap
     * this was documenting did not exist.
     */
    @Test void aStatementsOccurrenceIdentityIsItsStatementId() {
        String statement = "Q42$82129a1d-4044-4af6-b1a7-032b12574320";
        var holding = record(statement, "OfficeHolding");
        assertEquals("wikidata:" + statement,
                WikidataCandidates.of(holding).structuralIdentity(KeyComponent.Kind.SOURCE_OCCURRENCE));
    }

    /** An entity has no occurrence: it is not one assertion, it is a thing. */
    @Test void anEntityHasNoOccurrenceIdentity() {
        var person = record("Q42", "Person");
        assertEquals("", WikidataCandidates.of(person)
                .structuralIdentity(KeyComponent.Kind.SOURCE_OCCURRENCE));
    }

    /**
     * A missing key component keeps the record, and says so.
     *
     * <p>The shipped data has 99 such records — 56 Oscar nominations with no ceremony,
     * 36 office holdings with no dates, 7 Nobel awards with no motivation. They exist,
     * and the default policy may not be one that removes them: the same rule that lets a
     * reducer default says a default can only be non-destructive. Rejecting stays
     * available for a class where a candidate without a key is not a record, which is a
     * decision rather than a default.
     */
    @Test void recordsMissingAKeyComponentAreKeptAndCounted() throws Exception {
        GeneratedProjectModel oscars = new GeneratedProjectModelStore().load(new File(
                "../data/wikidata/oscarnominations/oscarnominations.model.json"));
        GeneratedClassModel nomination = oscars.findClass("Nomination");
        var complete = record("Q1$67adca97-2ff9-43ad-a4dc-0349086680ac", "Nomination");
        complete.put("category", record("Q2", "Category"));
        complete.put("forWork", record("Q3", "Work"));
        complete.put("nominee", record("Q4", "Nominee"));
        var withoutCeremony = record("Q1$67adca97-2ff9-43ad-a4dc-0349086680ad", "Nomination");
        withoutCeremony.put("category", complete.get("category"));
        withoutCeremony.put("forWork", complete.get("forWork"));
        withoutCeremony.put("nominee", complete.get("nominee"));
        complete.put("ceremony", record("Q5", "Ceremony"));

        KeyedReduction.Result result = CanonicalizationEngine.canonicalize(
                CanonicalizationPlans.of(nomination),
                WikidataCandidates.of(List.of(complete, withoutCeremony)), WikidataCandidates.stableForm());

        assertEquals(2, result.instances().size(), "a missing component does not drop the record");
        assertEquals(1, result.unkeyed().size(), "the configured ceremony is missing on one record");
        assertTrue(result.report().contains("could not be keyed"), result.report());
    }

    private static WikidataDynamicObject record(String id, String type) {
        var record = new WikidataDynamicObject(id, id);
        record.type(type);
        return record;
    }
}
