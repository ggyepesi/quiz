package wikidata.explore.query.logical;

import org.junit.jupiter.api.Test;
import domain.runtime.GenerationLog;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;
import work.LogKind;
import work.LogNode;
import work.LogStatus;
import work.WorkflowRecorder;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StepGenerationLogStatusTest {

    @Test void nestedWorkKeepsItsProgressMessagesAndFailuresWithItsGroup() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        QueryContext context = new QueryContext().withRecorder(new WorkflowRecorder(root));

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            try (var related = log.group("Cities for 2 Country instances");
                    var fields = related.group("Read fields for 53 cities")) {
                related.progress("2 of 2 lookups finished");
                fields.progress("1 of 2 batches finished");
                fields.message("Read up to 50 cities per batch");
                fields.subquery("Batch 1 of 2", "https://example/1", "ok");
                fields.subqueryFailed("Batch 2 of 2", "https://example/2", "Connection reset");

                LogNode parent = step.node().steps().iterator().next();
                LogNode child = parent.steps().iterator().next();
                assertTrue(parent.getDisplayName().endsWith("2 of 2 lookups finished"));
                assertTrue(child.getDisplayName().endsWith("1 of 2 batches finished"));
                assertTrue(parent.messages().isEmpty());
                assertEquals(java.util.List.of("Read up to 50 cities per batch"), child.messages());
            }
            return null;
        });

        LogNode parent = root.steps().iterator().next().steps().iterator().next();
        LogNode child = parent.steps().iterator().next();
        assertEquals(LogStatus.PARTIAL, parent.status());
        assertEquals(LogStatus.PARTIAL, child.status());
        assertTrue(parent.summary().contains("2 request(s); 1 failed"));
        assertTrue(child.summary().contains("1 of 2 batches finished"));
    }

    @Test void aGroupWithAFailedChildCannotCloseAsOk() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            try (GenerationLog.Group group = log.group("Load Nominee.type (P31)")) {
                group.subquery("batch 1", "https://example/1", "ok");
                group.subqueryFailed("batch 2", "https://example/2",
                        "FATAL: Connection reset | URL: https://example/2");
            }
            return null;
        });

        LogNode query = root.steps().iterator().next();
        LogNode group = query.steps().iterator().next();
        assertEquals(LogStatus.PARTIAL, group.status());
        assertTrue(group.summary().contains("1 failed"), group.summary());
        assertTrue(group.summary().contains("Connection reset"), group.summary());
        assertTrue(!group.summary().contains("https://example/2"), group.summary());
    }

    @Test void batchProgressAppearsOnTheGroupCaptionAndSurvivesItsCompletion() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            try (GenerationLog.Group group = log.group("Load synonym relationships")) {
                LogNode groupNode = step.node().steps().iterator().next();
                group.batchProgress().progress("0 of 41 batches finished");
                assertTrue(groupNode.getDisplayName().endsWith("0 of 41 batches finished"));
                assertFalse(step.node().getDisplayName().contains("batches finished"));
                group.batchSink().progress("41 of 41 batches finished");
                assertTrue(groupNode.getDisplayName().endsWith("41 of 41 batches finished"));
            }
            return null;
        });

        LogNode completed = root.steps().iterator().next().steps().iterator().next();
        assertEquals(LogStatus.OK, completed.status());
        assertTrue(completed.summary().contains("41 of 41 batches finished"));
    }

    @Test void aNormallyReturningQueryCanExplicitlyFinishPartial() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            step.partial("26058 objects; Nominee.type (P31) unresolved");
            return null;
        });

        LogNode query = root.steps().iterator().next();
        assertEquals(LogStatus.PARTIAL, query.status());
        assertTrue(query.summary().contains("Nominee.type"), query.summary());
    }

    @Test void endpointAttemptsStayUnderTheLogicalWorkThatIssuedThem() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            GenerationLog.Running work = log.subqueryStarted(
                    "Unit of Star.apparentMagnitude", "SELECT ?sym WHERE { }");
            java.util.function.Consumer<String> transport =
                    WikidataAccess.structuredRequestLog(Datasource.WIKIDATA, log);
            java.util.function.Consumer<String> captured =
                    ((wikidata.WikidataSparqlClient.CapturableRequestLog) transport)
                            .capture();
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                captured.accept("[SPARQL 1] START GET\nSELECT ?sym WHERE { }");
                captured.accept("[SPARQL 1] ERROR timeout");
            }).join();
            work.failed("unit not checked");
            return null;
        });

        LogNode query = root.steps().iterator().next();
        LogNode work = query.steps().iterator().next();
        LogNode request = work.steps().iterator().next();
        assertEquals("Unit of Star.apparentMagnitude", work.title());
        assertEquals(LogKind.REQUEST, request.kind());
        assertEquals(LogStatus.FAILED, request.status());
        assertTrue(request.ownedByWork(), "issued by the unit lookup, which owns its outcome");
        assertEquals("WIKIDATA:SPARQL:1", request.retryChain());
    }

    /** The batch executor starts a unit on a worker and finishes it on its coordinator.
     *  Finished work must leave the worker's owner stack, or a later request on that
     *  worker is filed under — and recovered by — a batch that has already ended. */
    @Test void workFinishedOnAnotherThreadNoLongerOwnsRequests() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            java.util.concurrent.ExecutorService worker =
                    java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                GenerationLog.Running batch = worker.submit(() -> log.subqueryStarted(
                        "wbgetentities 50 entities", "ids=Q1|Q2")).get();
                batch.done("50 entities");   // on this thread, as the coordinator does
                worker.submit(() -> log.requestStarted("[WIKIDATA] SPARQL 9 GET",
                        "SELECT ?x WHERE { }").failed("timeout")).get();
            } finally {
                worker.shutdownNow();
            }
            return null;
        });

        LogNode query = root.steps().iterator().next();
        LogNode batch = query.steps().iterator().next();
        assertEquals("wbgetentities 50 entities", batch.title());
        assertTrue(batch.steps().isEmpty(), "the finished batch owns no later request");
        assertEquals(2, query.steps().size(), "the request is the step's own");
        LogNode unowned = new java.util.ArrayList<>(query.steps()).get(1);
        assertFalse(unowned.ownedByWork(),
                "filed under the step, which does not own its outcome (#397)");
    }

    @Test void anAdaptiveBatchKeepsItsTerminalOutcome() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            log.batchProgress().started("wbgetentities 50 entities", "ids=Q1|Q2")
                    .adapted("Adapted into 2 smaller batches");
            log.batchSink().started("wbgetentities 50 entities", "ids=Q3|Q4")
                    .adapted("Adapted into 2 smaller batches");
            return null;
        });

        LogNode query = root.steps().iterator().next();
        assertEquals(java.util.List.of(LogStatus.ADAPTED, LogStatus.ADAPTED),
                query.steps().stream().map(LogNode::status).toList());
    }

    @Test void aCancelledBatchAndItsEndpointRequestAreNotFailures() throws Exception {
        LogNode root = new LogNode(LogKind.WORKFLOW, "Generate domain");
        WorkflowRecorder recorder = new WorkflowRecorder(root);
        recorder.start();
        QueryContext context = new QueryContext().withRecorder(recorder);

        context.step("Generate", "Domain", null, Map.of(), step -> {
            GenerationLog log = StepGenerationLog.of(context, step);
            try (GenerationLog.Group group = log.group("Fetch fields")) {
                var batch = group.batchProgress().started("First batch", "SELECT ?s WHERE { }");
                var transport = WikidataAccess.structuredRequestLog(Datasource.WIKIDATA, group);
                transport.accept("[SPARQL 1] START GET\nSELECT ?s WHERE { }");
                transport.accept("[SPARQL 1] CANCELLED timeMs=12");
                batch.cancelled("Process cancelled");
            }
            return null;
        });

        LogNode group = root.steps().iterator().next().steps().iterator().next();
        LogNode batch = group.steps().iterator().next();
        assertEquals(LogStatus.CANCELLED, group.status());
        assertEquals(LogStatus.CANCELLED, batch.status());
        assertEquals(LogStatus.CANCELLED, batch.steps().iterator().next().status());
        assertTrue(group.summary().contains("1 cancelled"), group.summary());
        assertFalse(group.summary().contains("failed"), group.summary());
    }
}
