package domain.curation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CurationStagingTest {

    @Test void pendingEditsAreSharedButDetachedUntilApply(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("sample.curation.json");
        ManualCuration durable = new ManualCuration(file.toFile());
        CurationStaging firstPanel = CurationStaging.forCuration(durable);
        CurationStaging secondPanel = CurationStaging.forCuration(durable);
        assertSame(firstPanel, secondPanel);

        firstPanel.stage(new Correction(
                "Country", "manual-1", "capital", "Example City",
                Correction.MANUAL, null, CorrectionPolicy.REPLACE, null));
        secondPanel.stage(new IdentityLink(
                "Country", "manual-1", "Wikidata", "Q1",
                "https://www.wikidata.org/wiki/Q1", "Universe", "manual"));

        assertEquals(2, firstPanel.size());
        assertTrue(durable.corrections().isEmpty());
        assertTrue(durable.identityLinks().isEmpty());

        // Even an unrelated save cannot leak the detached records onto disk.
        durable.save();
        ManualCuration beforeApply = new ManualCuration(file.toFile()).load();
        assertTrue(beforeApply.corrections().isEmpty());
        assertTrue(beforeApply.identityLinks().isEmpty());

        secondPanel.apply();
        ManualCuration applied = new ManualCuration(file.toFile()).load();
        assertEquals(1, applied.corrections().size());
        assertEquals(1, applied.identityLinks().size());
        assertEquals(0, firstPanel.size());
    }

    @Test void identityApplyLeavesFieldCorrectionsStaged(@TempDir Path dir) throws Exception {
        ManualCuration durable = new ManualCuration(
                dir.resolve("identity-only.curation.json").toFile());
        CurationStaging staging = CurationStaging.forCuration(durable);
        staging.stage(new Correction(
                "Movie", "local-1", "year", "1999", Correction.MANUAL,
                null, CorrectionPolicy.REPLACE, null));
        staging.stage(new IdentityLink(
                "Movie", "local-1", "Wikidata", "Q1",
                "https://www.wikidata.org/wiki/Q1", "Movie", "manual"));

        staging.applyIdentityLinks();

        ManualCuration saved = new ManualCuration(durable.file()).load();
        assertEquals(1, saved.identityLinks().size());
        assertTrue(saved.corrections().isEmpty());
        assertEquals(1, staging.corrections().size());
        assertTrue(staging.identityLinks().isEmpty());
    }

    /** Accepting a review saves that review only. A manual edit being collected in the
     *  same curation session (TransformApp) used to be saved along with it. */
    @Test void anAcceptedBatchSavesOnlyItselfAndLeavesCollectedEditsPending(
            @TempDir Path dir) throws Exception {
        ManualCuration durable = new ManualCuration(
                dir.resolve("batch-only.curation.json").toFile());
        CurationStaging staging = CurationStaging.forCuration(durable);
        Correction collected = new Correction(
                "Movie", "local-1", "year", "1999", Correction.MANUAL,
                null, CorrectionPolicy.REPLACE, null);
        Correction accepted = new Correction(
                "Movie", "local-2", "title", "Brazil", "wikipedia-english",
                null, CorrectionPolicy.FILL_IF_EMPTY, null);
        staging.stage(collected);
        staging.stage(accepted);

        staging.applyBatch(null, null, null);
        assertEquals(java.util.List.of(collected, accepted), staging.corrections());
        staging.applyBatch(java.util.Arrays.asList(null, accepted), null, null);

        ManualCuration saved = new ManualCuration(durable.file()).load();
        assertEquals(java.util.List.of("title"),
                saved.corrections().stream().map(Correction::field).toList(),
                "only the accepted batch reaches the file");
        assertEquals(java.util.List.of(collected), staging.corrections(),
                "the collected manual edit stays pending for its own Save");
    }

    @Test void acceptedSourceDerivedInstancesCrossOnlyTheExplicitSaveBoundary(
            @TempDir Path dir) throws Exception {
        ManualCuration durable = new ManualCuration(
                dir.resolve("episodes.curation.json").toFile());
        CurationStaging staging = CurationStaging.forCuration(durable);
        CuratedInstance episode = new CuratedInstance(
                "Episode", "wikipedia-passage:abc", "Achilles — Myths",
                java.util.List.of(
                        CuratedInstance.FieldValue.literal(
                                "summary", "Achilles was hidden on Skyros."),
                        CuratedInstance.FieldValue.references("characters",
                                java.util.List.of(new CuratedInstance.Reference(
                                        "Character", "Q41746")))),
                null);

        staging.stage(episode);
        durable.save();

        assertTrue(new ManualCuration(durable.file()).load().instances().isEmpty(),
                "an unrelated save must not persist the staged instance");
        staging.apply();
        CuratedInstance saved = new ManualCuration(durable.file()).load()
                .instances().getFirst();
        assertEquals(episode, saved);
    }
}
