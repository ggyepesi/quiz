package domain.curation.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import domain.curation.Curatable;
import domain.curation.ManualCuration;
import domain.curation.TableMembershipReview;
import domain.curation.TableMembershipReview.Group;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.ProjectBacking;
import objectview.field.LinkedTextSequence;
import objectview.view.SearchableView;
import domain.config.GroupTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import wikidata.WikidataIds;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TableMembershipReviewPanelTest {
    private static final String PROJECT = "Egyptian Gods";
    private static final DomainStorage LOCAL = DomainStorage.in(Path.of("../data/wikidata").toFile());

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmingOneCitedIdentityKeepsEveryMemberAndSurvivesReopening(
            boolean savedSnapshot, @TempDir Path temp) throws Exception {
        if (savedSnapshot) assumeTrue(LOCAL.snapshotFile(PROJECT).isFile());
        var storage = DomainStorage.in(temp.toFile());
        var model = storage.modelFile(PROJECT);
        var snapshot = storage.snapshotFile(PROJECT);
        Files.createDirectories(model.toPath().getParent());
        Files.copy(LOCAL.modelFile(PROJECT).toPath(), model.toPath());
        var curationFile = ManualCuration.fileForSnapshot(snapshot).toPath();
        Files.copy(ManualCuration.fileForSnapshot(LOCAL.snapshotFile(PROJECT)).toPath(), curationFile);
        if (savedSnapshot) {
            Files.copy(LOCAL.snapshotFile(PROJECT).toPath(), snapshot.toPath());
            var constructs = LOCAL.directory(PROJECT).toPath().resolve("egyptiangods.constructs.json");
            Files.copy(constructs, storage.directory(PROJECT).toPath().resolve(constructs.getFileName()));
        } else {
            // Review the saved evidence after the last recipe is gone. Also let the
            // membership correction name a base class carried directly by the linked deity.
            var store = new GeneratedProjectModelStore();
            var configuration = store.load(model);
            configuration.declaredClasses().forEach(type -> type.fields().forEach(field ->
                    field.sourceBindings().removeIf(WikipediaDatasourceProvider::articleTableRowInstanceOperation)));
            // The group records' recipes belong to their template; remove them there.
            for (var template : configuration.groupTemplates()) {
                var acquisition = template.acquisition();
                if (acquisition == null) continue;
                configuration.putGroupTemplate(new GroupTemplate(template.id(), template.name(),
                        template.sourceClassId(), template.descriptionField(), template.membersField(),
                        template.childrenField(), template.includeChildGroupMembers(), template.generatedGroups(),
                        template.memberClassId(), template.memberClassName(), template.parentField(),
                        template.populationSelectionId(), template.populationSelectionName(),
                        new GroupTemplate.Acquisition(acquisition.recordName(), acquisition.population(),
                                acquisition.primaryMembers(), acquisition.memberEvidence().stream()
                                .filter(recipe -> !WikipediaDatasourceProvider.ARTICLE_TABLE_ROW_INSTANCES
                                        .equals(recipe.operationId())).toList(),
                                acquisition.corroboratedMembership())));
            }
            store.save(configuration, model);
            var mapper = new ObjectMapper();
            var sidecar = mapper.readTree(curationFile.toFile());
            for (var entry : sidecar.path("corrections")) {
                if (entry.path("referenceType").asText().equals("EgyptianDeity")) {
                    ((ObjectNode) entry).put("referenceType", "DeityGroupMember");
                }
            }
            mapper.writeValue(curationFile.toFile(), sidecar);
            saveAssessorFixture(snapshot, new ManualCuration(curationFile.toFile()).load());
        }
        var originalModel = Files.readAllBytes(model.toPath());
        var originalSnapshot = Files.readAllBytes(snapshot.toPath());
        byte[] beforeReview = Files.readAllBytes(curationFile);
        // The workbench session's guard and the copy the review writes through, as UnifiedWorkbenchPanel does.
        var session = DomainCatalog.openProject(snapshot, model, storage).capability(ProjectBacking.class).saveGuard();
        var copy = session.copy();
        var review = TableMembershipReviewPanel.load(model, snapshot, copy);
        var project = DomainCatalog.openProject(snapshot, model, storage).capability(ProjectBacking.class).projectModel();
        var curation = review.curation();
        assertTrue(TableMembershipReview.hasRetainedEvidence(curation));
        Group assessors = assessors(review.groups());
        assertEquals(0, assessors.notCurrent());
        assertEquals(42, assessors.memberCount());
        assertEquals(38, assessors.rows().stream().filter(TableMembershipReview.Row::tableRecord).count());
        assertEquals(List.of("Q133855986", "Q2044276", "Q3535884", "Q464227"),
                assessors.rows().stream().filter(row -> !row.tableRecord()).map(row -> row.member().getIdentifier())
                        .sorted().toList());
        assertEquals(42, assessors.rows().size());
        var record = assessors.rows().stream().filter(TableMembershipReview.Row::tableRecord).findFirst().orElseThrow();
        var recordCard = TableMembershipReviewPanel.card(record, false);
        assertEquals("MaatAssessorRecord", recordCard.get("Class"));
        assertEquals("Accepted table record", recordCard.get("Identity"));
        assertEquals(List.of("https://en.wikipedia.org/wiki/Special:PermanentLink/1369243883"),
                ((LinkedTextSequence) recordCard.get("Source")).urls());
        assertTrue(recordCard.get("Table row").toString().contains("Sin (Wilkinson)"));
        var deity = assessors.rows().stream().filter(row -> !row.tableRecord()).findFirst().orElseThrow();
        var deityCard = TableMembershipReviewPanel.card(deity, false);
        assertEquals("EgyptianDeity", deityCard.get("Class"));
        assertEquals(project.findClass("EgyptianDeity").declarationId(), deity.decision().member().declaration());
        assertEquals(List.of("https://www.wikidata.org/wiki/" + deity.member().getIdentifier()),
                ((LinkedTextSequence) deityCard.get("Identity")).urls());

        var completed = new CountDownLatch(1);
        boolean[] wrote = {false};
        SwingUtilities.invokeAndWait(() -> {
            var panel = new TableMembershipReviewPanel(List.of(assessors), Set.of(), curation,
                    () -> {
                        session.acceptWritesFrom(copy);
                        wrote[0] = true;
                    }, saving -> {
                        if (!saving) completed.countDown();
                    });
            var confirm = Arrays.stream(panel.getComponents()).filter(javax.swing.JPanel.class::isInstance)
                    .map(javax.swing.JPanel.class::cast).flatMap(container -> Arrays.stream(container.getComponents()))
                    .filter(JButton.class::isInstance).map(JButton.class::cast).findFirst().orElseThrow();
            var view = Arrays.stream(panel.getComponents()).filter(SearchableView.class::isInstance)
                    .map(SearchableView.class::cast).findFirst().orElseThrow();
            assertFalse(confirm.isEnabled());
            view.renderContext().select(recordCard);
            assertTrue(confirm.isEnabled());
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                    assertArrayEquals(beforeReview, Files.readAllBytes(curationFile), "inspection changes nothing"));
            confirm.doClick();
            assertFalse(confirm.isEnabled());
        });
        assertTrue(completed.await(10, TimeUnit.SECONDS));
        assertTrue(wrote[0]);
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(session::check,
                "the session accepts the confirmation it wrote and can still save");

        var reopened = DomainCatalog.openProject(snapshot, model, storage);
        var saved = reopened.capability(Curatable.class).curation();
        var alsoAssessors = assessors(TableMembershipReview.read(project, reopened, saved));
        assertEquals(assessors.rows().stream().map(TableMembershipReview.Row::decision).toList(),
                alsoAssessors.rows().stream().map(TableMembershipReview.Row::decision).toList());
        assertEquals(List.of(record.decision()), saved.membershipIdentityReviews());
        assertEquals(42, alsoAssessors.memberCount());
        assertEquals(38, saved.instances().size());
        assertArrayEquals(originalModel, Files.readAllBytes(model.toPath()));
        assertArrayEquals(originalSnapshot, Files.readAllBytes(snapshot.toPath()));

        var contribution = saved.corrections().stream()
                .filter(entry -> entry.value().equals(record.member().getIdentifier())).findFirst().orElseThrow();
        var previous = contribution.source();
        var claim = previous.evidence().getFirst();
        var fragment = claim.evidence().getFirst();
        var document = fragment.document();
        var newer = new SourceDocument(document.kind(), document.sourceId(), document.title(),
                document.url(), "1369243884", document.contentDigest(), document.retrievedAt());
        previous.evidence = List.of(new ExtractedClaim(claim.subject(), claim.semanticProperty(),
                claim.proposedValue(), claim.proposedEntity(),
                List.of(EvidenceFragment.excerpt(newer, fragment.section(), fragment.excerpt(), fragment.links())),
                claim.extractionMethod(), claim.recipeVersion(), claim.modelFingerprint(), claim.confidence(),
                claim.warnings()));
        saved.save();
        var changed = DomainCatalog.openProject(snapshot, model, storage);
        var changedCuration = changed.capability(Curatable.class).curation();
        var changedGroup = assessors(TableMembershipReview.read(project, changed, changedCuration));
        var changedRow = changedGroup.rows().stream().filter(row -> row.decision().member().equals(record.decision().member()))
                .findFirst().orElseThrow();
        assertFalse(changedCuration.membershipIdentityReviews().contains(changedRow.decision()));
        assertEquals(List.of(record.decision()), changedCuration.membershipIdentityReviews());
        assertEquals(42, changedGroup.memberCount());
    }

    @Test void aProjectWithoutSavedTableEvidenceHasNothingToReview(@TempDir Path temp) {
        var curation = new ManualCuration(temp.resolve("curation.json").toFile()).load();
        assertFalse(TableMembershipReview.hasRetainedEvidence(curation));
    }

    private static Group assessors(List<Group> groups) {
        return groups.stream().filter(group -> group.name().equals("Assessors of Maat")).findFirst().orElseThrow();
    }

    private static void saveAssessorFixture(java.io.File snapshot, ManualCuration curation) throws Exception {
        var owner = new WikidataDynamicObject("Q9133532", "Assessors of Maat");
        owner.type("EgyptianDeityGroup");
        var entities = new ArrayList<WikidataDynamicObject>();
        entities.add(owner);
        curation.corrections().stream().filter(entry -> entry.qid().equals(owner.getIdentifier())
                && entry.value() instanceof String id && WikidataIds.isQid(id)).forEach(entry -> {
            String id = (String) entry.value();
            var deity = new WikidataDynamicObject(id, "Deity " + id);
            deity.type("EgyptianDeity");
            deity.assignClass("DeityGroupMember");
            entities.add(deity);
        });
        new WikidataDynamicObjectJsonStore().save(entities, snapshot);
    }
}
