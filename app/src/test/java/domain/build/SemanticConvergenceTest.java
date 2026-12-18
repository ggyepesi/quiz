package domain.build;

import org.junit.jupiter.api.Test;
import wikidata.api.FakeWikidataApiClient;
import domain.runtime.WikidataDynamicObject;
import domain.config.FieldCardinality;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.RuleDirection;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticConvergenceTest {

    @Test void aSelfReferenceIsLoadedButDoesNotDriveAnImplicitPopulationClosure() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        var spouse = person.addField(
                "spouse", FieldType.ENTITY, FieldCardinality.COLLECTION);
        spouse.entityClassName("Person");
        spouse.mapping().propertyPid("P26");
        spouse.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        model.rootClass(person);
        model.addEntityKindRule(new domain.config.EntityKindRule(
                "Person", List.of("Q5")));

        WikidataDynamicObject existingPerson =
                new WikidataDynamicObject("Q1", "an existing person");
        existingPerson.type("Person");
        var api = new FakeWikidataApiClient()
                .entity("Q1", "an existing person", java.util.Map.of(
                        "P31", List.of("Q5"), "P26", List.of("Q2")))
                .entity("Q2", "their spouse", java.util.Map.of(
                        "P31", List.of("Q5"), "P26", List.of("Q3")))
                .entity("Q3", "the next spouse", java.util.Map.of(
                        "P31", List.of("Q5")));

        SemanticConvergence.Result result = SemanticConvergence.apply(
                model, new java.util.ArrayList<>(List.of(existingPerson)),
                api, null, List.of(), new GenerationQualityTracker());

        assertEquals(1, result.iterations(),
                "loading the configured edge takes one productive pass; its target "
                        + "must not start another population wave");
        Object loaded = ((java.util.List<?>) existingPerson.get("spouse")).getFirst();
        assertTrue(loaded instanceof WikidataDynamicObject);
        assertFalse(((WikidataDynamicObject) loaded).directClassNames().contains("Person"),
                "the spouse remains a reference unless another population construct "
                        + "already supplied it as Person");
    }

    @Test void reportsProductivePassesRatherThanTheFinalNoOpProbe() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel recordClass = new GeneratedClassModel("Record");
        var subject = recordClass.addField(
                "subject", FieldType.ENTITY, FieldCardinality.SINGLE);
        subject.entityClassName("Subject");
        model.rootClass(recordClass);
        model.addClass(new GeneratedClassModel("Subject"));

        WikidataDynamicObject subjectValue = new WikidataDynamicObject("Q1", "Subject");
        WikidataDynamicObject record = new WikidataDynamicObject("R1", "Record");
        record.type("Record");
        record.put("subject", subjectValue);

        SemanticConvergence.Result result = SemanticConvergence.apply(
                model, new java.util.ArrayList<>(List.of(record)),
                new FakeWikidataApiClient(), null,
                List.of(), new GenerationQualityTracker());

        assertEquals(1, result.iterations(),
                "the following no-op fixed-point probe is not productive work");
    }

    /**
     * The loop terminates because its steps are idempotent over their own output, and
     * the fragile one is role stamping: classification RETRACTS a role when it assigns a
     * kind, so a stamp pass that put the role back would make stamping and classifying
     * undo each other for ever. The loop would then never see an unproductive pass and
     * every generation would run MAX_ITERATIONS full passes with network work in each.
     * Guarded here, where the cost lands, as well as in ReferentClassStampTest.
     */
    @Test void anEntityThatAlreadyHasItsKindDoesNotKeepTheLoopGoing() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        var nominee = nomination.addField(
                "nominee", FieldType.ENTITY, FieldCardinality.SINGLE);
        nominee.entityClassName("Nominee");
        model.rootClass(nomination);
        model.addClass(new GeneratedClassModel("Nominee"));
        model.addClass(new GeneratedClassModel("Person"));

        WikidataDynamicObject record = new WikidataDynamicObject("N1", "a nomination");
        record.type("Nomination");
        WikidataDynamicObject classified =
                new WikidataDynamicObject("Q42", "Meryl Streep");
        classified.type("Person");            // a kind was already settled for her
        record.put("nominee", classified);

        SemanticConvergence.Result result = SemanticConvergence.apply(
                model, new java.util.ArrayList<>(List.of(record)),
                new FakeWikidataApiClient(), null,
                List.of(), new GenerationQualityTracker());

        assertEquals(0, result.iterations(),
                "an already typed incompatible referent is no semantic work at all");
        assertEquals("Person", classified.typeName());
        assertEquals(java.util.Set.of("Person"), classified.directClassNames(),
                "the field declaration must not add an unrelated class membership");
    }

    /**
     * A holder that is also a predecessor becomes Person by its evidence, once, and stays
     * settled. The predecessor field targets Person directly, and it used to stamp Person
     * outright; that is how the office "Taoiseach", given as a qualifier's predecessor,
     * became a person in History. The field now makes its value a kind candidate, and
     * evidence decides — fetched, as for any candidate whose evidence is not stored.
     */
    @Test void aRepresentationAlsoUsedDirectlyByAStatementFieldSettles() {
        GeneratedProjectModel model = holdingModel();
        WikidataDynamicObject human = new WikidataDynamicObject("Q1", "a holder");
        WikidataDynamicObject record = new WikidataDynamicObject("Q1$stmt", "a holding");
        record.type("OfficeHolding");
        record.put("source", human);
        record.put("predecessor", human);
        java.util.ArrayList<WikidataDynamicObject> pool =
                new java.util.ArrayList<>(List.of(record, human));
        var api = new FakeWikidataApiClient().entity("Q1", "a holder",
                java.util.Map.of("P31", List.of("Q5")));

        assertTrue(domain.compile.transform.ReferentClassStamp.apply(model, pool) > 0);
        assertFalse(human.directClassNames().contains("Person"),
                "the predecessor field does not make its value a person by declaring one");
        assertEquals(1, domain.compile.transform.ReferentKindClassifier.apply(
                model, pool, api, null).classified());

        assertEquals(java.util.Set.of("Person"), human.directClassNames(),
                "the final Person kind stays settled instead of alternating with "
                        + "PositionHolder on every pass");
        assertEquals(0, domain.compile.transform.ReferentClassStamp.apply(model, pool),
                "the next convergence pass must not restore PositionHolder");
        assertEquals(0, domain.compile.transform.SnapshotEntityKindClassifier.apply(
                model, pool, pool, null).classified(),
                "the next convergence pass must find no kind work left");
    }

    /** The other side: an office given as a predecessor stays an office. */
    @Test void anOfficeGivenAsAPredecessorDoesNotBecomeAPerson() {
        GeneratedProjectModel model = holdingModel();
        WikidataDynamicObject office = new WikidataDynamicObject("Q191827", "Taoiseach");
        WikidataDynamicObject record = new WikidataDynamicObject("Q2$stmt", "a holding");
        record.type("OfficeHolding");
        record.put("predecessor", office);
        java.util.ArrayList<WikidataDynamicObject> pool =
                new java.util.ArrayList<>(List.of(record));
        var api = new FakeWikidataApiClient().entity("Q191827", "Taoiseach",
                java.util.Map.of("P31", List.of("Q4164871")));

        domain.compile.transform.ReferentClassStamp.apply(model, pool);
        domain.compile.transform.ReferentKindClassifier.apply(model, pool, api, null);

        assertFalse(office.directClassNames().contains("Person"), office.directClassNames().toString());
    }

    private static GeneratedProjectModel holdingModel() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.statementSource(new domain.config.StatementClassSource("P39"));
        holding.addField("source", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("PositionHolder");
        holding.addField("predecessor", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Person");
        model.rootClass(holding);
        model.addClass(new GeneratedClassModel("PositionHolder"));
        GeneratedClassModel person = new GeneratedClassModel("Person");
        var personType = person.addField(
                "type", FieldType.ENTITY, FieldCardinality.COLLECTION);
        personType.mapping().propertyPid("P31");
        personType.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        model.addClass(person);
        model.addEntityKindRule(new domain.config.EntityKindRule(
                "Person", List.of("Q5")));
        model.representationClasses(model.findClass("PositionHolder"), List.of("Person"));
        return model;
    }

    @Test void anEarlierFieldFetchPlansTheP31ConsumedByFinalization() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        person.addField("deathDate", FieldType.DATE, FieldCardinality.SINGLE)
                .mapping().propertyPid("P570");
        model.rootClass(person);
        model.addEntityKindRule(new domain.config.EntityKindRule(
                "Person", List.of("Q5")));

        var manifest = domain.compile.transform.ReferentFieldLoad.compileManifest(
                model, GenerationFactDemandPlan.compile(model).all());

        assertEquals(java.util.Set.of("P570", "P31"),
                manifest.propertiesFor("Person"),
                "P570 acquisition must also bank P31 for disambiguation pruning");
    }

    /** Local reconstruction distinguishes retained evidence from evidence it lacks. */
    @Test void localConvergenceUsesPriorEvidenceAndReportsWhatIsStillMissing() {
        GeneratedProjectModel model = kindModel();
        WikidataDynamicObject target = new WikidataDynamicObject("Q1", "a nominee");
        target.type("Nominee");
        WikidataDynamicObject record = new WikidataDynamicObject("N1", "a nomination");
        record.type("Nomination");
        record.put("nominee", target);
        WikidataDynamicObject evidence = new WikidataDynamicObject("Q1", "a nominee");
        evidence.type("Nominee");
        evidence.put("type", new WikidataDynamicObject("Q5", "human"));

        SemanticConvergence.Result resolved = SemanticConvergence.apply(
                model, new java.util.ArrayList<>(List.of(record, target)), List.of(evidence),
                null, null, List.of(), new GenerationQualityTracker(), null);

        assertEquals("Person", target.typeName());
        assertTrue(resolved.unresolvedKindQids().isEmpty());

        WikidataDynamicObject missing = new WikidataDynamicObject("Q2", "another nominee");
        missing.type("Nominee");
        WikidataDynamicObject otherRecord =
                new WikidataDynamicObject("N2", "another nomination");
        otherRecord.type("Nomination");
        otherRecord.put("nominee", missing);
        GenerationQualityTracker quality = new GenerationQualityTracker();

        SemanticConvergence.Result unresolved = SemanticConvergence.apply(
                model, new java.util.ArrayList<>(List.of(otherRecord, missing)), List.of(),
                null, null, List.of(), quality, null);

        assertEquals(java.util.Set.of("Q2"), unresolved.unresolvedKindQids());
        assertTrue(quality.quality().complete(),
                "not acquiring is a run policy, not a new acquisition failure");
    }

    /**
     * A QID already in the graph as an untyped value can still become a new kind
     * candidate. Existing candidates do not need another remote check.
     */
    @Test void aFieldScopedRunSettlesOnlyTheKindsOfEntitiesItReached() {
        GeneratedProjectModel model = kindModel();
        WikidataDynamicObject earlier = new WikidataDynamicObject("Q1", "an earlier nominee");
        earlier.type("Nominee");
        WikidataDynamicObject reached = new WikidataDynamicObject("Q2", "a newly reached nominee");
        WikidataDynamicObject unknown = new WikidataDynamicObject("Q3", "an unavailable nominee");
        unknown.type("Nominee");
        var previousRecord = new WikidataDynamicObject("N1", "previous nomination");
        previousRecord.type("Nomination");
        previousRecord.put("nominee", earlier);
        previousRecord.put("untypedTag", reached);
        var previousCandidates = domain.compile.transform.SnapshotEntityKindClassifier
                .candidatesByKind(model, List.of(previousRecord));
        assertEquals(java.util.Map.of("Person", java.util.Set.of("Q1")), previousCandidates);
        var records = new java.util.ArrayList<WikidataDynamicObject>(List.of(previousRecord));
        for (var nominee : List.of(reached, unknown)) {
            WikidataDynamicObject record = new WikidataDynamicObject("N" + nominee.qid(), "a nomination");
            record.type("Nomination");
            record.put("nominee", nominee);
            records.add(record);
        }
        var asked = new java.util.ArrayList<String>();
        var api = new FakeWikidataApiClient() {
            @Override public PartialEntities getEntityClaimsPartial(
                    List<String> qids, List<String> claimPids, BatchLog batchLog) {
                asked.addAll(qids);
                var answer = super.getEntityClaimsPartial(qids, claimPids, batchLog);
                return new PartialEntities(answer.entities(), qids.contains("Q3") ? 1 : 0,
                        qids.contains("Q3") ? List.of("Q3") : List.of());
            }
        }.entity("Q1", "an earlier nominee", java.util.Map.of("P31", List.of("Q5")))
                .entity("Q2", "a newly reached nominee", java.util.Map.of("P31", List.of("Q5")));
        var pool = new java.util.ArrayList<WikidataDynamicObject>(records);
        pool.addAll(List.of(earlier, reached, unknown));
        var plan = domain.datasource.api.SourceExecutionPlan.compile(List.of(),
                domain.datasource.Datasources.standard());
        GenerationQualityTracker quality = new GenerationQualityTracker();

        SemanticConvergence.apply(model, pool, pool, api, null, List.of(), quality, plan,
                previousCandidates);

        assertEquals("Person", reached.typeName());
        assertTrue(asked.contains("Q2"), "the previously untyped value needs kind evidence");
        assertEquals("Nominee", earlier.typeName(), "the previous run already settled it");
        assertFalse(asked.contains("Q1"), "the previous run already settled " + asked);
        assertFalse(quality.quality().complete(), "an entity whose kind could not be read is reported");
        assertTrue(quality.quality().toString().contains("Q3"), quality.quality().toString());
    }

    private static GeneratedProjectModel kindModel() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        var nominee = nomination.addField(
                "nominee", FieldType.ENTITY, FieldCardinality.SINGLE);
        nominee.entityClassName("Nominee");
        model.rootClass(nomination);
        GeneratedClassModel nomineeClass = new GeneratedClassModel("Nominee");
        var type = nomineeClass.addField(
                "type", FieldType.ENTITY, FieldCardinality.SINGLE);
        type.entityClassName("NomineeType");
        type.mapping().propertyPid("P31");
        type.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        model.addClass(nomineeClass);
        model.addClass(new GeneratedClassModel("Person"));
        model.addEntityKindRule(new domain.config.EntityKindRule(
                "Person", List.of("Q5")));
        model.representationClasses(nomineeClass, List.of("Person"));
        return model;
    }
}
