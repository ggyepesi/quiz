package domain.transform.app;

import domain.curation.CurationStaging;
import domain.curation.Corrections;
import domain.curation.CuratedInstances;
import domain.curation.ManualCuration;
import domain.datasource.EntityRef;
import domain.datasource.SourceRef;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.ExtractedClaim;
import domain.datasource.evidence.SourceDocument;
import domain.enrichment.EnrichmentDecision;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.enrichment.EnrichmentProposal;
import domain.runtime.WikidataDynamicObject;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The review button's complete transaction: stage, materialize, and update live data. */
class ReviewedEnrichmentStagingTest {

    @Test void acceptingAnExistingCompatibleMemberKeepsOneCanonicalInstance(
            @TempDir Path directory) throws Exception {
        WikidataDynamicObject group =
                new WikidataDynamicObject("Q9133532", "Assessors of Maat");
        group.type("EgyptianDeity");
        group.assignClass("DeityGroup");
        group.put("members", List.of());
        WikidataDynamicObject nehebkau =
                new WikidataDynamicObject("Q2044276", "Nehebkau");
        nehebkau.type("EgyptianDeity");
        List<WikidataDynamicObject> pool = new ArrayList<>(List.of(group, nehebkau));
        ProductDomain product = new ProductDomain(new ProductSchema(List.of(
                new ProductClass("DeityGroup", "DeityGroup", List.of(
                        new ProductField("members", "List<DeityGroupMember>",
                                true, true, "DeityGroupMember", false))),
                new ProductClass("DeityGroupMember", "DeityGroupMember", List.of()),
                new ProductClass("EgyptianDeity", "EgyptianDeity",
                        "DeityGroupMember", List.of())),
                List.of("DeityGroup", "EgyptianDeity")), pool, Viewable.class, null);
        ManualCuration curation = new ManualCuration(
                directory.resolve("egyptiangods.curation.json").toFile());
        CuratableDomain domain = new CuratableDomain(product, curation);
        SourceRef source = new SourceRef("Wikipedia (English)", "Assessors of Maat",
                "https://en.wikipedia.org/wiki/Assessors_of_Maat", "field:members");
        EnrichmentDecision decision = new EnrichmentDecision(
                new EnrichmentProposal.Subject("DeityGroup", group.getIdentifier(),
                        group.getIdentifier(), group.getDisplayName()),
                List.of(), List.of(field(group, nehebkau, source)), null, List.of());

        EnrichmentDecisionApplier.acceptAndSave(domain,
                CurationStaging.forCuration(curation), List.of(decision));

        assertEquals(2, domain.instances().size(),
                "accepting the linked deity must not create a row-shaped duplicate");
        assertSame(nehebkau, ((List<?>) group.get("members")).getFirst());
        ManualCuration saved = new ManualCuration(curation.file()).load();
        assertEquals(0, saved.instances().size());
        assertEquals("Q2044276", saved.corrections().getFirst().value());
        assertEquals("EgyptianDeity", saved.corrections().getFirst().referenceType());

        WikidataDynamicObject reloadedGroup =
                new WikidataDynamicObject("Q9133532", "Assessors of Maat");
        reloadedGroup.type("EgyptianDeity");
        reloadedGroup.assignClass("DeityGroup");
        reloadedGroup.put("members", List.of());
        WikidataDynamicObject reloadedNehebkau =
                new WikidataDynamicObject("Q2044276", "Nehebkau");
        reloadedNehebkau.type("EgyptianDeity");
        List<WikidataDynamicObject> reloadedPool =
                new ArrayList<>(List.of(reloadedGroup, reloadedNehebkau));
        Corrections.apply(reloadedPool, List.of(saved));

        assertSame(reloadedNehebkau,
                ((List<?>) reloadedGroup.get("members")).getFirst(),
                "reload must resolve the saved member reference to the existing deity");
    }

    @Test void acceptingAGroupedTableResultUpdatesTheLiveGroupAndSavesIt(
            @TempDir Path directory) throws Exception {
        WikidataDynamicObject group =
                new WikidataDynamicObject("Q9133532", "Assessors of Maat");
        group.type("EgyptianDeity");
        group.assignClass("DeityGroup");
        group.put("members", List.of());
        List<WikidataDynamicObject> pool = new ArrayList<>(List.of(group));
        ProductDomain product = new ProductDomain(new ProductSchema(List.of(
                new ProductClass("DeityGroup", "DeityGroup", List.of(
                        new ProductField("members", "List<DeityGroupMember>",
                                true, true, "DeityGroupMember", false))),
                new ProductClass("DeityGroupMember", "DeityGroupMember", List.of()),
                new ProductClass("AssessorOfMaat", "AssessorOfMaat",
                        "DeityGroupMember", List.of())),
                List.of("DeityGroup", "AssessorOfMaat")),
                pool, Viewable.class, null);
        ManualCuration curation = new ManualCuration(
                directory.resolve("egyptiangods.curation.json").toFile());
        CuratableDomain domain = new CuratableDomain(product, curation);
        CurationStaging staging = CurationStaging.forCuration(curation);
        SourceRef source = new SourceRef("Wikipedia (English)", "Assessors of Maat",
                "https://en.wikipedia.org/wiki/Assessors_of_Maat", "field:members");

        DynamicViewable first = member("row-1", "First assessor");
        DynamicViewable second = member("row-2", "Second assessor");
        EnrichmentDecision decision = new EnrichmentDecision(
                new EnrichmentProposal.Subject("DeityGroup", group.getIdentifier(),
                        group.getIdentifier(), group.getDisplayName()),
                List.of(), List.of(field(group, first, source), field(group, second, source)),
                null, List.of(instance(first, source), instance(second, source)));

        EnrichmentDecisionApplier.StagedPreview preview =
                EnrichmentDecisionApplier.acceptAndSave(
                        domain, staging, List.of(decision));

        assertEquals(4, preview.stagedRecords());
        assertEquals(2, preview.appliedValues());
        assertEquals(List.of(), preview.unresolvedReferences());
        assertEquals(0, staging.size(), "acceptance leaves no second save to perform");
        assertEquals(2, new ManualCuration(curation.file()).load().instances().size(),
                "the explicit acceptance is also the durable curation action");
        assertEquals(3, domain.instances().size(),
                "the two accepted row instances must enter the live instance pool");
        List<?> members = (List<?>) group.get("members");
        assertEquals(2, members.size(),
                "Stage selected card must update the displayed group immediately");
        assertSame(pool.get(1), members.get(0),
                "the group must refer to the canonical materialized instance");
        assertSame(pool.get(2), members.get(1),
                "the group must refer to the canonical materialized instance");

        ManualCuration reloaded = new ManualCuration(curation.file()).load();
        WikidataDynamicObject reloadedGroup =
                new WikidataDynamicObject("Q9133532", "Assessors of Maat");
        reloadedGroup.type("EgyptianDeity");
        reloadedGroup.assignClass("DeityGroup");
        reloadedGroup.put("members", List.of());
        List<WikidataDynamicObject> reloadedPool =
                new ArrayList<>(List.of(reloadedGroup));
        CuratedInstances.apply(reloadedPool, reloaded.instances());
        Corrections.apply(reloadedPool, List.of(reloaded));
        assertEquals(2, ((List<?>) reloadedGroup.get("members")).size(),
                "reloading the saved curation must restore the same group members");
    }

    @Test void selectedPassageKeepsItsExactCitationAndLoadedCharacterAfterSave(
            @TempDir Path directory) throws Exception {
        var work = new WikidataDynamicObject("Q817383", "Library");
        work.type("ClassicalWork");
        work.put("passages", List.of());
        var character = new WikidataDynamicObject("Q122248", "Heracles");
        character.type("Character");
        var pool = new ArrayList<>(List.of(work, character));
        var product = new ProductDomain(new ProductSchema(List.of(
                new ProductClass("ClassicalWork", "ClassicalWork", List.of(
                        new ProductField("passages", "List<ClassicalPassage>",
                                true, true, "ClassicalPassage", false))),
                new ProductClass("ClassicalPassage", "ClassicalPassage", List.of(
                        new ProductField("characters", "List<Character>",
                                true, true, "Character", false))),
                new ProductClass("Character", "Character", List.of())),
                List.of("ClassicalWork", "ClassicalPassage", "Character")),
                pool, Viewable.class, null);
        var curation = new ManualCuration(directory.resolve("mythology.curation.json").toFile());
        var domain = new CuratableDomain(product, curation);

        String cts = "urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5.5";
        String url = "https://scaife.perseus.org/reader/" + cts + "/";
        var source = new SourceRef("Perseus Digital Library", cts, url, "field:passages");
        var document = new SourceDocument(source.kind(), cts, "Frazer’s Library", url, "",
                ContentDigest.sha256("edition"), "2026-01-01T00:00:00Z");
        var fragment = EvidenceFragment.excerpt(document, cts, "Hercules went to Augeas.");
        var claim = new ExtractedClaim(EntityRef.wikidata("Q817383"), "field:passages",
                fragment.excerpt(), null, List.of(fragment), "authored passage",
                "text-passage-instances-v1", "", 0.5, List.of());
        var passage = DynamicViewable.reference("text-passage:5", "Library 2.5.5", "ClassicalPassage");
        var linkClaim = new ExtractedClaim(EntityRef.wikidata("Q817383"), "field:passages",
                null, new EntityRef("text-passage", passage.getIdentifier()), List.of(fragment),
                "reviewed passage", "text-passage-instances-v1", "", 0.5, List.of());
        var field = new EnrichmentProposal.FieldCandidate("passage-link", "", "passages",
                List.of(), passage, source, EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION,
                null, true, List.of(linkClaim));
        var instance = new EnrichmentProposal.InstanceCandidate("passage-5", passage.typeName(),
                passage.getIdentifier(), passage.getDisplayName(),
                List.of(EnrichmentProposal.InstanceField.references("characters",
                        List.of(EnrichmentProposal.TypedReference.to(character)))),
                source, List.of(claim));
        var proposal = new EnrichmentProposal(new EnrichmentProposal.Subject(work.typeName(),
                work.getIdentifier(), work.qid(), work.getDisplayName()),
                List.of(), List.of(field), List.of(), List.of(instance));

        EnrichmentDecisionApplier.acceptAndSave(domain, CurationStaging.forCuration(curation),
                List.of(EnrichmentDecision.acceptDefault(proposal)));

        var live = (WikidataDynamicObject) ((List<?>) work.get("passages")).getFirst();
        assertSame(character, ((List<?>) live.get("characters")).getFirst());
        var saved = new ManualCuration(curation.file()).load().instances().getFirst();
        assertEquals(cts, saved.source().entityId());
        assertEquals(url, saved.source().recordUrl());
        assertEquals(fragment, saved.source().evidence().getFirst().evidence().getFirst());
    }

    private static DynamicViewable member(String id, String label) {
        DynamicViewable value = new DynamicViewable(id, label);
        value.type("AssessorOfMaat");
        return value;
    }

    private static EnrichmentDecision.FieldDecision field(
            WikidataDynamicObject group, Viewable member, SourceRef source) {
        EnrichmentProposal.FieldCandidate candidate =
                new EnrichmentProposal.FieldCandidate(
                        "member:" + member.getIdentifier(), "", "members",
                        group.get("members"), member, source,
                        EnrichmentProposal.ReviewAction.ADD_TO_COLLECTION,
                        null, true, List.of());
        return new EnrichmentDecision.FieldDecision(
                candidate, candidate.suggestedAction());
    }

    private static EnrichmentProposal.InstanceCandidate instance(
            DynamicViewable member, SourceRef source) {
        return new EnrichmentProposal.InstanceCandidate(
                "table-row-instance:" + member.getIdentifier(), member.typeName(),
                member.getIdentifier(), member.getDisplayName(), List.of(), source,
                List.of(), true);
    }
}
