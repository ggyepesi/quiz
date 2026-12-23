package domain.transform.app;

import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import objectview.field.FieldSet;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfiguredGroupEvidenceConcurrencyTest {
    @Test void concurrentFirstReadsAlwaysGetCompleteGroupEvidence() throws Exception {
        var group = new WikidataDynamicObject("Q1", "Group");
        var memberField = new GeneratedClassModel("Group").addField("members",
                FieldType.ENTITY, FieldCardinality.COLLECTION);
        var evidence = new ConfiguredGroups.EvidenceFields(group, "Group", memberField, "");
        var fields = FieldSet.of(group);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> evidence.overlay(fields, List.of(), List.of(), List.of(),
                    ignored -> {
                        started.countDown();
                        await(finish);
                        return null;
                    }).has("@membership-evidence"));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var second = executor.submit(() ->
                        evidence.overlay(fields, List.of(), List.of(), List.of(), ignored -> null)
                                .has("@membership-evidence"));
                assertFalse(second.get(5, TimeUnit.SECONDS));
            } finally {
                finish.countDown();
            }
            assertFalse(first.get(5, TimeUnit.SECONDS));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
