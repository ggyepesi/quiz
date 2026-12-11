package domain.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.schema.FieldType;
import domain.curation.ManualCuration;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.membership.CorroboratedMembership;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.RuleTreeExtractor;
import domain.build.CompiledPipelineRun;
import domain.build.PipelineRequest;
import domain.compile.rule.RuleTreeCompiler;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Forces the first Egyptian-deity configuration to stay bounded and source-authored. */
class EgyptianGodsSavedModelTest {

    @Test void theSavedModelHidesHelperClassesButKeepsRealQuizInputs() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/egyptiangods/egyptiangods.model.json"));

        assertFalse(model.findClass("DeityGroupMember").quizInput());
        assertFalse(model.findClass("CavernDeityEntry").quizInput());
        assertFalse(model.findClass("OgdoadMemberAdmission").quizInput());
        assertTrue(model.findClass("EgyptianDeity").quizInput());
        assertTrue(model.findClass("MaatAssessorRecord").groupMembersOnly());
        assertFalse(model.findClass("MaatAssessorRecord").quizInput());
        assertNull(model.findClass("DeityGroupDescription"));
        var template = model.groupTemplates().getFirst();
        assertNull(template.description(model));
        assertEquals("DeityGroupMember", template.memberClass(model).className());
        assertTrue(template.acquisition().corroboratedMembership());
        assertTrue(model.declaredClasses().stream().noneMatch(value -> "EgyptianDeityGroup".equals(value.className())));
        var records = template.source(model);
        assertSame(records, model.findClass("EgyptianDeityGroup"));
        assertSame(records, model.findClassById(records.declarationId()));
        assertTrue(model.classes().contains(records));
        assertSame(records, model.declaringClass(records.fields().getFirst()));
        assertFalse(records.quizInput());
    }

    @Test void aTemplateMemberRenameRefreshesTheSameClassInventoryWithoutPersistingItsRecord(
            @TempDir Path folder) throws Exception {
        var store = new GeneratedProjectModelStore();
        var model = store.load(new java.io.File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var original = model.findClass("EgyptianDeityGroup");
        var copy = model.copy();
        assertSame(copy.findClass("EgyptianDeityGroup"), copy.findClassById(original.declarationId()));
        assertNotSame(original, copy.findClassById(original.declarationId()));

        assertTrue(copy.renameClass("DeityGroupMember", "ReviewedMember"));
        var current = copy.findClass("EgyptianDeityGroup");
        assertSame(current, copy.groupTemplates().getFirst().source(copy));
        assertEquals("ReviewedMember", current.fields().getFirst().entityClassName());
        assertEquals("DeityGroupMember", original.fields().getFirst().entityClassName());
        var saved = folder.resolve("egyptiangods.model.json");
        Files.writeString(saved, store.toJson(copy));
        var json = new ObjectMapper().readTree(saved.toFile());
        assertFalse(json.has("groupRecords"));
        assertFalse(json.get("classes").findValuesAsText("className").contains("EgyptianDeityGroup"));

        var reopened = store.load(saved.toFile());
        var reopenedRecord = reopened.findClassById(original.declarationId());
        assertSame(reopenedRecord, reopened.groupTemplates().getFirst().source(reopened));
        assertEquals("ReviewedMember", reopenedRecord.fields().getFirst().entityClassName());
    }

    @Test void theClassWidePolicyReusesTheReviewedEnneadListAndStillAdmitsNephthys()
            throws Exception {
        File folder = new File("../data/wikidata/egyptiangods");
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File(folder, "egyptiangods.model.json"));
        assertNull(model.findClass("EnneadMemberAdmission"));
        assertNull(model.findSelection("Ennead only"));
        assertNull(model.findSelection("Nephthys"));
        var curation = new ManualCuration(new File(folder, "egyptiangods.curation.json")).load();
        var approval = curation.reviewedAdmissions().getFirst();
        assertEquals(1, curation.reviewedAdmissions().size());
        assertEquals(new CorroboratedMembership.Site(new CorroboratedMembership.Identity(
                model.findClass("EgyptianDeityGroup").declarationId(), "Q233458"), "members"), approval.site());
        assertEquals(new CorroboratedMembership.Identity(
                model.findClass("EgyptianDeity").declarationId(), "Q169040"), approval.member());
        assertTrue(approval.source().recordUrl().startsWith("https://en.wikipedia.org/wiki/Special:PermanentLink/"));
        var storage = dataset.DomainStorage.in(folder.getParentFile());
        var plan = domain.build.ProjectBuild.plan(model, storage);
        var generations = plan.stream().filter(step ->
                step.operation().kind() == BuildOperation.Kind.GENERATE_PROJECT).toList();
        assertEquals(2, generations.size());
        assertTrue(generations.getFirst().reviewedAdmissions().isEmpty());
        assertEquals(Map.of("EgyptianDeity", List.of("Q169040")), generations.getLast().reviewedAdmissions());

        var corrections = curation.corrections();
        assertTrue(corrections.stream().noneMatch(c -> "Q233458".equals(c.qid())
                && "members".equals(c.field())), "Ennead's list must not be frozen in curation");
        assertTrue(corrections.stream().noneMatch(c -> "Q265177".equals(c.qid())
                && "members".equals(c.field())), "Ogdoad keeps its generated membership");
        var group = model.findClass("EgyptianDeityGroup");
        var members = group.fields().stream()
                .filter(field -> "members".equals(field.name())).findFirst().orElseThrow();
        assertTrue(members.corroboratedMembership());
        var inputs = CorroboratedMembershipInputs.resolve(model, group, members);
        assertEquals(List.of(CorroboratedMembership.Kind.GROUP_LIST,
                CorroboratedMembership.Kind.MEMBER_CLAIM, CorroboratedMembership.Kind.MEMBER_CLAIM),
                inputs.routes().stream().map(route -> route.membershipClaimKind()).toList());
        var row = inputs.rows().getFirst();
        assertEquals("Rendered.Members", WikipediaDatasourceProvider.infoboxRowLinks(row));
        assertFalse(WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(row));
        assertEquals("", WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(row));
        var choice = curation.membershipReviewChoices().getFirst();
        assertEquals(new CorroboratedMembership.Site(
                new CorroboratedMembership.Identity(group.declarationId(), "Q233458"), "members"), choice.site());
        var memberIds = choice.members().stream().map(CorroboratedMembership.Identity::id).toList();
        assertEquals(9, memberIds.size());
        assertTrue(memberIds.contains("Q169040"));
        assertFalse(memberIds.contains("Q29409"));
    }

    @Test void thebanTriadUsesADurableSentenceSelectionInsteadOfAnOwnerSpecificBuildRecipe() throws Exception {
        var folder = new File("../data/wikidata/egyptiangods");
        var model = new GeneratedProjectModelStore().load(new File(folder, "egyptiangods.model.json"));
        var group = model.findClass("EgyptianDeityGroup");
        var members = group.fields().stream()
                .filter(field -> "members".equals(field.name())).findFirst().orElseThrow();
        assertTrue(FieldSourceBindings.bindings(members, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .stream().noneMatch(binding -> WikipediaDatasourceProvider.articleSentenceLinks(binding) != null));
        var curation = new ManualCuration(new File(folder, "egyptiangods.curation.json")).load();
        var sentence = curation.membershipSentenceLists().getFirst();
        assertEquals(new CorroboratedMembership.Site(
                new CorroboratedMembership.Identity(group.declarationId(), "Q2984900"), "members"), sentence.site());
        assertEquals("Wikipedia (English):Theban Triad", sentence.documentId());
        assertTrue(sentence.contentKey().startsWith("sha256:"));
    }

    @Test void cavernEntriesUseBothSourceTablesAndAreScopedToTheCavernGroup() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var members = model.findClass("EgyptianDeityGroup").fields().stream()
                .filter(field -> "members".equals(field.name())).findFirst().orElseThrow();
        var specs = FieldSourceBindings.bindings(members, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .stream().map(WikipediaDatasourceProvider::articleTableRowInstances)
                .filter(java.util.Objects::nonNull)
                .filter(WikipediaDatasourceProvider.ArticleTableRowInstanceSpec::pairedEntries)
                .toList();
        assertEquals(List.of("Cavern", "Beneficent deeds"), specs.stream()
                .map(WikipediaDatasourceProvider.ArticleTableRowInstanceSpec::contextColumn).toList());
        assertTrue(specs.stream().allMatch(spec -> spec.ownerQid().equals("Q48803719")
                && spec.displayColumn().equals("Deities") && spec.targetClass().equals("CavernDeityEntry")));
        assertEquals("DeityGroupMember", model.findClass("CavernDeityEntry").baseClassName());
    }

    @Test void savedAssessorsReuseLoadedDeitiesInsteadOfCreatingDuplicateRows()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        File snapshot = new File("../data/wikidata/egyptiangods/egyptiangods.snapshot.json");
        org.junit.jupiter.api.Assumptions.assumeTrue(snapshot.isFile(),
                "Run the local Egyptian Gods Build to check this snapshot");
        var loaded = new domain.runtime.WikidataDynamicObjectJsonStore()
                .loadAllWithFieldGraph(snapshot);
        var curation = new domain.curation.ManualCuration(new File(
                "../data/wikidata/egyptiangods/egyptiangods.curation.json")).load();
        var pool = new ArrayList<>(loaded.objects());
        domain.curation.CuratedInstances.apply(pool, curation.instances());
        domain.curation.Corrections.apply(pool, java.util.List.of(curation));

        domain.DomainModel compiled =
                domain.compile.transform.ProductCompiler.compile(model, pool);
        domain.runtime.WikidataDynamicObject group = compiled.instances().stream()
                .map(domain.runtime.WikidataDynamicObject.class::cast)
                .filter(value -> "Q9133532".equals(value.getIdentifier()))
                .findFirst().orElseThrow();
        java.util.List<?> members = (java.util.List<?>) group.get("members");
        objectview.Viewable nehebkau = compiled.instances().stream()
                .filter(value -> "Q2044276".equals(value.getIdentifier()))
                .findFirst().orElseThrow();

        assertEquals(42, members.size());
        assertEquals(42, members.stream().map(value ->
                        ((objectview.Viewable) value).typeName() + '\0'
                                + ((objectview.Viewable) value).getIdentifier())
                .distinct().count());
        assertSame(nehebkau, members.stream()
                .filter(value -> "Q2044276".equals(
                        ((objectview.Viewable) value).getIdentifier()))
                .findFirst().orElseThrow(),
                "Nehebkau must be the loaded EgyptianDeity, not a row-shaped duplicate");
        assertEquals(1, compiled.instances().stream()
                .filter(value -> "Nehebkau".equals(value.getDisplayName())).count());
    }

    @Test void savedDomainLoadsWithItsPopulationRelationsAndWikipediaSource()
            throws Exception {
        File file = new File("../data/wikidata/egyptiangods/egyptiangods.model.json");
        GeneratedProjectModel model = new GeneratedProjectModelStore().load(file);
        GeneratedClassModel deity = model.findClass("EgyptianDeity");

        assertEquals("Egyptian Gods", model.name());
        assertEquals(GeneratedProjectModel.ProjectKind.DOMAIN, model.projectKind());
        assertEquals(EntityBound.Kind.RELATION, deity.membership().kind());
        assertEquals("P31", deity.membership().relationPid());
        assertEquals(java.util.List.of("Q146083"), deity.membership().qids());
        assertTrue(deity.membership().includeDescendants());
        assertTrue(deity.instanceMapping().requireSitelink());
        assertEquals(1000, deity.instanceMapping().limit());

        Map<String, GeneratedFieldModel> fields = deity.fields().stream()
                .collect(Collectors.toMap(GeneratedFieldModel::name, value -> value));
        assertEquals(FieldType.IMAGE, fields.get("image").type());
        assertEquals("P2925", fields.get("domain").mapping().propertyPid());
        assertEquals("P4185", fields.get("iconographicSymbol").mapping().propertyPid());
        assertNull(fields.get("iconographicSymbol").wikipediaCategoryRule(),
                "animal-category evidence is not an iconographic symbol");
        GeneratedFieldModel associatedAnimal = fields.get("associatedAnimal");
        assertEquals(FieldType.ENTITY, associatedAnimal.type());
        assertTrue(associatedAnimal.collection());
        assertTrue(associatedAnimal.unclassedEntity());
        assertTrue(associatedAnimal.mapping().propertyPid().isBlank(),
                "the association comes from the authored Wikipedia category source");
        WikipediaCategoryRule animalAssociations =
                associatedAnimal.wikipediaCategoryRule();
        assertEquals(23, animalAssociations.mappings().size());
        assertTrue(animalAssociations.mappings().contains(
                new WikipediaCategoryMapping("Falcon deities", "Q43489")));
        assertTrue(animalAssociations.mappings().contains(
                new WikipediaCategoryMapping("Cattle deities", "Q830")));
        assertTrue(animalAssociations.mappings().contains(
                new WikipediaCategoryMapping("Scorpions in culture", "Q19125")));
        var categorySource = FieldSourceBindings.binding(
                associatedAnimal, SourceBindingSlot.CATEGORY_EVIDENCE);
        assertEquals("wikipedia", categorySource.recipe().providerId());
        assertEquals("category", categorySource.recipe().operationId());
        GeneratedFieldModel symbolizedBy = fields.get("symbolizedBy");
        assertEquals(FieldType.ENTITY, symbolizedBy.type());
        assertTrue(symbolizedBy.collection());
        assertTrue(symbolizedBy.unclassedEntity());
        assertEquals("P4878", symbolizedBy.mapping().propertyPid());
        assertEquals("symbolizes", symbolizedBy.mapping().propertyLabel());
        assertEquals(RuleDirection.ITEM_TO_ROOT, symbolizedBy.mapping().direction());
        var symbolizesSource = FieldSourceBindings.binding(
                symbolizedBy, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        assertEquals("wikidata", symbolizesSource.recipe().providerId());
        assertEquals("property-value", symbolizesSource.recipe().operationId());
        assertEquals("P1049", fields.get("worshippedBy").mapping().propertyPid());
        assertEquals(FieldType.TEXT, fields.get("summary").type());
        assertEquals(FieldSourceType.WIKIPEDIA_ARTICLE_LEAD_SENTENCE,
                fields.get("summary").mapping().sourceType());
        var summarySource = FieldSourceBindings.binding(
                fields.get("summary"), SourceBindingSlot.PRIMARY_FIELD_VALUE);
        assertEquals("wikipedia", summarySource.recipe().providerId());
        assertEquals("article-introduction", summarySource.recipe().operationId());
        assertEquals("LEAD_SENTENCE", summarySource.recipe().parameter("projection"));
        GeneratedFieldModel symbol = fields.get("symbol");
        assertEquals(FieldType.TEXT, symbol.type());
        assertEquals(FieldSourceType.WIKIPEDIA_INFOBOX, symbol.mapping().sourceType());
        assertEquals("Rendered.Symbol", symbol.mapping().propertyPid());
        var symbolSource = FieldSourceBindings.binding(
                symbol, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        assertEquals("wikipedia", symbolSource.recipe().providerId());
        assertEquals("infobox-parameter", symbolSource.recipe().operationId());
        assertEquals("Rendered.Symbol", symbolSource.recipe().parameter("property"));
        for (String relation : java.util.List.of("domain", "iconographicSymbol",
                "associatedAnimal", "symbolizedBy",
                "father", "mother", "spouse", "child", "sibling", "partOf",
                "equivalent", "worshippedBy")) {
            assertTrue(fields.get(relation).unclassedEntity(), relation);
        }

        var article = deity.sourceBindings().stream()
                .filter(binding -> binding.target().slot()
                        == SourceBindingSlot.ARTICLE_CORRESPONDENCE)
                .findFirst().orElseThrow();
        assertEquals("wikidata", article.recipe().providerId());
        assertEquals("sitelink", article.recipe().operationId());
        assertEquals("enwiki", article.recipe().parameter("wiki"));
        assertTrue(GeneratedProjectModelValidator.validateForAcquisition(model).valid(),
                GeneratedProjectModelValidator.validateForAcquisition(model).format());
        assertFalse(CompiledPipelineRun.compile(
                PipelineRequest.generateDomain(model)).blocked());
        String preview = String.join("\n", new RuleTreeExtractor(null).previewQueries(
                RuleTreeCompiler.compileClass(deity, model), deity.generationDepth()));
        assertTrue(preview.contains("wdt:P31"), preview);
        assertTrue(preview.contains("wdt:P279*"), preview);
        assertTrue(preview.contains("wd:Q146083"), preview);
        assertTrue(preview.contains("Member field \"symbolizedBy\"")
                && preview.contains("wdt:P4878"), preview);
        assertTrue(preview.contains("schema:about"), preview);

        GeneratedClassModel deityGroup = model.findClass("EgyptianDeityGroup");
        assertEquals("DeityGroupMember", deity.baseClassName());
        assertEquals("DeityGroupMember",
                model.findClass("MaatAssessorRecord").baseClassName());
        GeneratedFieldModel members = deityGroup.fields().stream()
                .filter(value -> value.name().equals("members"))
                .findFirst().orElseThrow();
        var evidenceRecipes = FieldSourceBindings.bindings(
                members, SourceBindingSlot.CANDIDATE_EVIDENCE);
        assertEquals(4, evidenceRecipes.size());
        var tableEvidence = evidenceRecipes.stream()
                .filter(domain.datasource.wikipedia.WikipediaDatasourceProvider
                        ::articleTableRowInstanceOperation)
                .findFirst().orElseThrow();
        var tableSpec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articleTableRowInstances(tableEvidence);
        assertEquals("Description > List of names, provenances and tasks (Wilkinson et al)",
                tableSpec.sectionPath());
        assertEquals("", tableSpec.table());
        assertEquals("Name of the deity", tableSpec.displayColumn());
        assertEquals("MaatAssessorRecord", tableSpec.targetClass());
        assertEquals("rowDetails", tableSpec.detailsField());
        assertEquals("", tableSpec.sourceField());
        assertEquals("deities", tableSpec.referencesField());
        var infoboxEvidence = evidenceRecipes.stream()
                .filter(domain.datasource.wikipedia.WikipediaDatasourceProvider
                        ::infoboxRowLinkOperation)
                .findFirst().orElseThrow();
        assertEquals("Rendered.Members",
                domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .infoboxRowLinks(infoboxEvidence));
    }
}
