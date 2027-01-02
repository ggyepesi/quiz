package domain.build;

import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.RuleDirection;
import domain.curation.Correction;
import domain.curation.CorrectionSource;
import domain.curation.Corrections;
import domain.curation.ManualCuration;
import domain.datasource.schema.FieldType;
import domain.provenance.WikidataStatementSource;
import domain.runtime.FieldStatus;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A single related object whose best-ranked statements name several targets used to leave
 * only a "Needs review" log line: nothing a reader could act on, and nothing saved (#198).
 * Build now marks the field as answered with several targets; the saved snapshot is the
 * review list, and a reviewer's choice is an authoritative reference correction that later
 * Builds replay and that takes the owner off the list.
 */
class RelationChoicesTest {
    @Test void aTiedSummitIsListedUntilTheReviewerChoosesALoadedPeak(@TempDir File directory) throws Exception {
        var model = model();
        var range = new WikidataDynamicObject("Q101", "Range");
        range.type("MountainRange");
        range.fieldStatus("highestPeak", FieldStatus.ASSERTED_SEVERAL);
        range.addWikidataStatementSource(statement("Q101$a", "Q201"));
        range.addWikidataStatementSource(statement("Q101$b", "Q202"));
        var loaded = new WikidataDynamicObject("Q201", "Loaded summit");
        loaded.type("Peak");
        var settled = new WikidataDynamicObject("Q102", "Settled range");
        settled.type("MountainRange");

        var snapshot = new File(directory, "ranges.snapshot.json");
        new WikidataDynamicObjectJsonStore().save(List.of(range, loaded, settled), snapshot);
        var saved = new WikidataDynamicObjectJsonStore().load(snapshot);
        var curation = ManualCuration.forSnapshot(snapshot);

        assertTrue(RelationChoices.possible(model));
        var awaiting = RelationChoices.awaiting(model, saved, curation);
        assertEquals(1, awaiting.size(), "the saved snapshot keeps the tie; the settled range is not listed");
        var choice = awaiting.getFirst();
        assertEquals("Q101", choice.owner().qid());
        assertEquals(List.of("Q201", "Q202"), choice.candidates().stream()
                .map(candidate -> candidate.statement().object()).toList());
        assertTrue(choice.candidates().get(0).choosable());
        assertFalse(choice.candidates().get(0).needsAdmission());
        assertTrue(choice.candidates().get(1).needsAdmission(), "Q202 is not loaded but Peak can admit it");
        assertEquals("1 related object needs a choice in Membership review: MountainRange.highestPeak (1)",
                RelationChoices.summary(model, saved, curation));

        Correction correction = RelationChoices.choose(curation, choice, choice.candidates().getFirst());
        assertTrue(correction.authoritative());
        assertEquals("Peak", correction.referenceType());
        assertEquals("Q201", correction.referenceIdentifier());
        assertEquals(choice.candidates().getFirst().statement().statementUrl(), correction.source().recordUrl(),
                "the correction cites the chosen statement");

        var reopened = ManualCuration.forSnapshot(snapshot);
        assertEquals(List.of(), RelationChoices.awaiting(model, saved, reopened), "a curated field leaves the list");
        assertEquals("", RelationChoices.summary(model, saved, reopened));

        var rebuilt = new WikidataDynamicObjectJsonStore().load(snapshot);
        Corrections.apply(rebuilt, List.<CorrectionSource>of(reopened));
        var owner = rebuilt.stream().filter(object -> object.qid().equals("Q101")).findFirst().orElseThrow();
        var peak = rebuilt.stream().filter(object -> object.qid().equals("Q201")).findFirst().orElseThrow();
        assertSame(peak, owner.get("highestPeak"), "a later Build replays the chosen loaded Peak");
    }

    /** An unloaded candidate is admitted to the target class, citing the owner's statement. */
    @Test void choosingAnUnloadedPeakAdmitsItForTheNextBuild(@TempDir File directory) throws Exception {
        var model = model();
        var range = new WikidataDynamicObject("Q101", "Range");
        range.type("MountainRange");
        range.fieldStatus("highestPeak", FieldStatus.ASSERTED_SEVERAL);
        range.addWikidataStatementSource(statement("Q101$a", "Q201"));
        range.addWikidataStatementSource(statement("Q101$b", "Q202"));
        var curation = ManualCuration.forSnapshot(new File(directory, "ranges.snapshot.json"));

        var choice = RelationChoices.awaiting(model, List.of(range), curation).getFirst();
        var unloaded = choice.candidates().get(1);
        var correction = RelationChoices.choose(curation, choice, unloaded);

        assertEquals("Q202", correction.referenceIdentifier());
        var admissions = ManualCuration.forSnapshot(new File(directory, "ranges.snapshot.json")).reviewedAdmissions();
        assertEquals(1, admissions.size(), "the admission survives the correction's save");
        var admission = admissions.getFirst();
        assertEquals(model.findClass("Peak").declarationId(), admission.member().declaration());
        assertEquals("Q202", admission.member().id());
        assertEquals(model.findClass("MountainRange").declarationId(), admission.site().owner().declaration());
        assertEquals("Q101", admission.site().owner().id());
        assertEquals("highestPeak", admission.site().field());
        assertEquals(unloaded.statement().statementUrl(), admission.source().recordUrl());
        assertEquals(List.of(), RelationChoices.awaiting(model, List.of(range), curation));
    }

    /** A target Build cannot acquire, such as an owned class, offers only loaded instances. */
    @Test void anOwnedTargetCannotAdmitAnUnloadedCandidate(@TempDir File directory) throws Exception {
        var model = model();
        model.findClass("Peak").classKind(domain.config.ClassKind.OWNED);
        var range = new WikidataDynamicObject("Q101", "Range");
        range.type("MountainRange");
        range.fieldStatus("highestPeak", FieldStatus.ASSERTED_SEVERAL);
        range.addWikidataStatementSource(statement("Q101$a", "Q201"));
        range.addWikidataStatementSource(statement("Q101$b", "Q202"));
        var curation = ManualCuration.forSnapshot(new File(directory, "ranges.snapshot.json"));

        var choice = RelationChoices.awaiting(model, List.of(range), curation).getFirst();
        assertFalse(choice.candidates().get(1).choosable());
        assertThrows(IllegalArgumentException.class,
                () -> RelationChoices.choose(curation, choice, choice.candidates().get(1)));
    }

    @Test void choosingNoneKeepsTheFieldEmptyAndTakesTheOwnerOffTheList(@TempDir File directory) throws Exception {
        var model = model();
        var range = new WikidataDynamicObject("Q101", "Range");
        range.type("MountainRange");
        range.fieldStatus("highestPeak", FieldStatus.ASSERTED_SEVERAL);
        range.addWikidataStatementSource(statement("Q101$a", "Q201"));
        range.addWikidataStatementSource(statement("Q101$b", "Q202"));
        var curation = ManualCuration.forSnapshot(new File(directory, "ranges.snapshot.json"));

        var choice = RelationChoices.awaiting(model, List.of(range), curation).getFirst();
        var correction = RelationChoices.choose(curation, choice, null);
        assertNull(correction.value());
        assertTrue(correction.authoritative());
        assertEquals(List.of(), RelationChoices.awaiting(model, List.of(range), curation));
        Corrections.apply(List.of(range), List.<CorrectionSource>of(curation));
        assertNull(range.get("highestPeak"));
    }

    private static GeneratedProjectModel model() {
        var model = new GeneratedProjectModel();
        model.name("Ranges");
        var range = new GeneratedClassModel("MountainRange");
        model.rootClass(range);
        model.addClass(new GeneratedClassModel("Peak"));
        var highest = range.addField("highestPeak", FieldType.ENTITY, FieldCardinality.SINGLE);
        highest.entityClassName("Peak");
        highest.mapping().productionKind(FieldProductionKind.CHILD_OBJECTS);
        highest.mapping().propertyPid("P610");
        highest.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        return model;
    }

    private static WikidataStatementSource statement(String id, String target) {
        return new WikidataStatementSource(id, "Q101", "P610", target, "", "preferred", Map.of(), List.of());
    }
}
