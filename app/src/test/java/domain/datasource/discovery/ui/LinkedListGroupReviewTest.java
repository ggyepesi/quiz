package domain.datasource.discovery.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.ProjectSave;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.schema.FieldType;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.text.LinkedListGroupDiscovery.Candidate;
import domain.datasource.text.LinkedListGroupDiscovery.Entry;
import domain.datasource.text.LinkedListGroupDiscovery.Member;
import domain.enrichment.EnrichmentDecision;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.runtime.SnapshotDomain;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.BoundedInstanceSelection;
import domain.transform.ui.TransformController;
import objectview.Viewable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

public class LinkedListGroupReviewTest {
    public static void inspectLayout(Consumer<JComponent> inspect) {
        var domain = new SnapshotDomain(List.of());
        var controller = new TransformController(domain, null);
        var scope = new BoundedInstanceSelection(controller, new BoundedInstanceSelection.Host() {
            @Override public void selectionChanged(String reason) { }
            @Override public void updateActions() { }
        }, 20, 5, "cards", ignored -> true, "have saved cards");
        try (var panel = new LinkedListGroupDiscoveryPanel(controller::domain, scope, null)) {
            inspect.accept(panel);
        }
    }

    @Test void theFullCitedRosterCanBeApprovedAndReopensWithoutSavingTheSnapshot(@TempDir Path directory) throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Linked group review fixture");
        model.rootClass().className("Painter");
        var movement = new GeneratedClassModel("Movement");
        model.addClass(movement);
        movement.addField("painters", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Painter");
        model.putGroupTemplate(new GroupTemplate("Movements", movement, "", "painters", "").withRecordAsCard(true));
        var roster = List.of(card("Q718722", "Róbert Berény", "Painter"), card("Q683135", "Dezső Czigány", "Painter"),
                card("Q900177", "Béla Czóbel", "Painter"), card("Q556067", "Károly Kernstok", "Painter"),
                card("Q111827", "Ödön Márffy", "Painter"), card("Q1225201", "Dezső Orbán", "Painter"),
                card("Q933502", "Bertalan Pór", "Painter"), card("Q856707", "Lajos Tihanyi", "Painter"));
        var roots = new ArrayList<>(roster);
        roots.add(card("Q652003", "The Eight", "Movement"));
        roots.add(card("Q167132", "George Bellows", "Painter"));
        var storage = DomainStorage.in(directory.toFile());
        ProjectSave.plan(new ProjectSave.Input(model, new ProjectSave.Run(roots, List.of(), null, model), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        byte[] before = Files.readAllBytes(snapshot.toPath());
        var opened = DomainCatalog.openProject(snapshot, modelFile, storage);
        var destination = GroupReviewDestination.available(opened).getFirst();
        var source = new SourceDocument("Wikipedia (English)", "The Eight (painters)", "The Eight (painters)",
                "https://en.wikipedia.org/wiki/The_Eight_(painters)", "1362193601", null, "2026-12-30T00:00:00Z");
        var evidence = EvidenceFragment.excerpt(source, "Introduction", "The members of The Eight, "
                + String.join(", ", roster.stream().map(Viewable::getDisplayName).toList()) + ".");
        var members = roster.stream().map(painter -> new Member(painter.getDisplayName(), painter.qid(),
                Set.of("Q900177", "Q933502", "Q856707").contains(painter.qid())
                        ? List.of(new Entry(painter.getDisplayName(), "https://example.test/entry/" + painter.qid(),
                        "https://en.wikipedia.org/wiki/" + painter.qid(), painter.qid())) : List.of())).toList();
        var candidate = new Candidate("The Eight", "Q652003", List.of(evidence), List.of(), members);
        var unresolved = new Candidate("American Eight", null, List.of(evidence), List.of(), members);
        assertTrue(destination.groupAdmissions(unresolved.qid(), unresolved.mentions()).isEmpty());
        assertTrue(LinkedListGroupDiscoveryPanel.memberProposals(opened, destination, unresolved).isEmpty());
        assertEquals(3, members.stream().filter(member -> !member.matches().isEmpty()).count());
        var proposals = LinkedListGroupDiscoveryPanel.memberProposals(opened, destination, candidate);
        assertEquals(8, proposals.size());
        var target = ConfiguredGroups.membershipTarget(opened, "Movement", "Q652003", "painters");
        assertTrue(target.directMembers().isEmpty(), "opening review must leave membership untouched");
        var curation = opened.capability(Curatable.class).curation();
        EnrichmentDecisionApplier.acceptAndSave(opened, CurationStaging.forCuration(curation), proposals.stream()
                .map(EnrichmentDecision::acceptDefault).toList());
        assertMembers(opened, roster);
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertMembers(reopened, roster);
        var corrections = reopened.capability(Curatable.class).curation().corrections();
        assertEquals(8, corrections.size());
        for (var correction : corrections) {
            assertEquals("https://en.wikipedia.org/w/index.php?oldid=1362193601", correction.source().recordUrl());
            assertEquals(List.of(evidence), correction.source().evidence().getFirst().evidence());
        }
        assertArrayEquals(before, Files.readAllBytes(snapshot.toPath()));
    }

    private static void assertMembers(DomainModel domain, List<WikidataDynamicObject> roster) {
        var membership = ConfiguredGroups.membershipTarget(domain, "Movement", "Q652003", "painters");
        assertEquals(roster.stream().map(Viewable::getIdentifier).sorted().toList(),
                membership.directMembers().stream().map(Viewable::getIdentifier).sorted().toList());
    }

    private static WikidataDynamicObject card(String qid, String label, String type) {
        var card = new WikidataDynamicObject(qid, label);
        card.type(type);
        card.directClasses(Set.of(type));
        return card;
    }
}
