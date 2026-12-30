package domain.transform.app;

import dataset.DomainStorage;
import domain.build.ProjectLoad;
import domain.build.ProjectSave;
import domain.config.CitedPassageSave;
import domain.config.TextSource;
import domain.curation.Curatable;
import domain.curation.CurationStaging;
import domain.curation.ManualCuration;
import domain.datasource.evidence.CategoryMembership;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.schema.FieldType;
import domain.datasource.text.TextSourceReader;
import domain.enrichment.CitedMembership;
import domain.enrichment.EnrichmentDecision;
import domain.enrichment.EnrichmentDecisionApplier;
import domain.transform.ui.ProjectBacking;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.transform.ProductCompiler;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.config.FieldCardinality;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GroupTemplate;
import objectview.Viewable;
import objectview.group.ViewableGroup;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A configured group keeps ordinary entity rendering; it is not a second card type. */
class ConfiguredGroupsTest {

    @Test void savedReferenceGroupsMatchTypedLocalCardsAndRespectTheSubclassOption(@TempDir Path dir)
            throws Exception {
        var model = new GeneratedProjectModel();
        model.name("Art groups");
        var painter = new GeneratedClassModel("Painter");
        model.rootClass(painter);
        var portraitPainter = new GeneratedClassModel("PortraitPainter");
        portraitPainter.baseClassName("Painter");
        model.addClass(portraitPainter);
        var movement = new GeneratedClassModel("Movement");
        model.addClass(movement);
        var school = new GeneratedClassModel("School");
        school.baseClassName("Movement");
        model.addClass(school);
        painter.addField("movements", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Movement");
        model.ensureDeclarationIdentities();

        var chosen = new WikidataDynamicObject("local-style", "The movement");
        chosen.type("Movement");
        var sameId = new WikidataDynamicObject("local-style", "The school");
        sameId.type("School");
        var first = new WikidataDynamicObject("first-painter", "First painter");
        first.type("Painter");
        first.put("movements", List.of(chosen));
        var portrait = new WikidataDynamicObject("portrait-painter", "Portrait painter");
        portrait.type("PortraitPainter");
        portrait.put("movements", List.of(chosen));
        var other = new WikidataDynamicObject("other-painter", "Other painter");
        other.type("Painter");
        other.put("movements", List.of(sameId));

        var rule = new GroupTemplate.ReferenceValueGroup("decl:local-style", "Movement members",
                List.of(InstanceRef.of(model, chosen)));
        var direct = GroupTemplate.fromStoredReferences("decl:direct", "Direct painters", painter,
                new GroupTemplate.StoredReferenceGroups("movements", List.of(rule), false), "Needs review");
        var inclusive = GroupTemplate.fromStoredReferences("decl:inclusive", "Painters with subclasses", painter,
                new GroupTemplate.StoredReferenceGroups("movements", List.of(rule), true), "Needs review");
        assertEquals(List.of(), direct.problems(model));
        assertEquals(List.of(), inclusive.problems(model));
        model.putGroupTemplate(direct);
        model.putGroupTemplate(inclusive);

        var storage = DomainStorage.in(dir.toFile());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(first, portrait, other, chosen, sameId), List.of(), null, model),
                null, List.of()), storage).write();
        var reopened = DomainCatalog.openProject(storage.snapshotFile(model.name()), storage.modelFile(model.name()), storage);
        var savedModel = reopened.capability(ProjectBacking.class).projectModel();
        assertEquals(direct, savedModel.findGroupTemplate(direct.id()));
        assertEquals(inclusive, savedModel.findGroupTemplate(inclusive.id()));

        for (var template : List.of(direct, inclusive)) {
            var root = ConfiguredGroups.bindingForGroupClass(reopened.groupRootBindings(), template.name()).root();
            var members = root.getChildren().stream().collect(Collectors.toMap(ViewableGroup::getName,
                    group -> group.getMembers().stream().map(Viewable::getIdentifier).collect(Collectors.toSet())));
            assertEquals(template == direct ? Set.of("first-painter") : Set.of("first-painter", "portrait-painter"),
                    members.get("Movement members"));
            assertEquals(Set.of("other-painter"), members.get("Needs review"));
        }
    }

    @Test void parentLinksProjectOverFlatSavedGroupsAndKeepMultipleParents(@TempDir Path dir) throws Exception {
        var fixture = fixture();
        var model = fixture.model();
        model.name("Parent links");
        var type = model.findClass("DeityGroup");
        type.addField("partOf", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName(type.className());
        var child = fixture.group();
        var first = new WikidataDynamicObject("Q3", "First parent");
        var second = new WikidataDynamicObject("Q4", "Second parent");
        var unclear = new WikidataDynamicObject("Q5", "Unclear parent");
        for (var parent : List.of(first, second, unclear)) parent.type(type.className());
        child.put("partOf", List.of(first, second, unclear));
        var flat = model.groupTemplates().getFirst().withRecordAsCard(true);
        model.putGroupTemplate(flat);
        var pool = List.of(fixture.member(), child, first, second, unclear);
        var storage = DomainStorage.in(dir.toFile());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var saved = ProjectLoad.read(snapshot).templateGroups().getFirst();
        assertTrue(saved.nodes().stream().allMatch(node -> node.children().isEmpty()));

        var review = new GroupTemplate.ParentLinkReview(InstanceRef.of(model, child),
                InstanceRef.of(model, unclear), "Verify this parent");
        var hierarchy = new GroupTemplate(flat.id(), flat.name(), type.declarationId(), "", "members", "",
                false, List.of(), "", "", "partOf", "", "")
                .withRecordAsCard(true).withParentLinksForReview(List.of(review));
        model.putGroupTemplate(hierarchy);
        assertEquals(List.of(), hierarchy.problems(model));
        new GeneratedProjectModelStore().save(model, modelFile);

        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(List.of(review), reopened.capability(ProjectBacking.class).projectModel()
                .findGroupTemplate(flat.id()).parentLinksForReview());
        var binding = ConfiguredGroups.bindingForGroupClass(reopened.groupRootBindings(), type.className());
        var roots = binding.root().getChildren().stream()
                .collect(Collectors.toMap(ViewableGroup::getName, group -> group));
        var firstChild = roots.get("First parent").getChildren().iterator().next();
        var secondChild = roots.get("Second parent").getChildren().iterator().next();
        assertSame(firstChild, secondChild);
        assertEquals(child.getIdentifier(), firstChild.getIdentifier());
        assertTrue(roots.get("Unclear parent").getChildren().isEmpty());
        assertEquals(List.of(fixture.member().getIdentifier()),
                firstChild.getMembers().stream().map(Viewable::getIdentifier).toList());
        var savedChild = reopened.memberRoots().stream()
                .filter(card -> child.getIdentifier().equals(card.getIdentifier())).findFirst().orElseThrow();
        var parents = (List<?>) FieldSet.of(savedChild).read("partOf");
        assertEquals(List.of("Q3", "Q4", "Q5"),
                parents.stream().map(parent -> ((Viewable) parent).getIdentifier()).toList());
    }

    @Test void aCustomSubgroupNameKeepsTheSameMembershipAndLinkIdentity() {
        var model = new GeneratedProjectModel();
        var place = model.rootClass();
        place.className("Place");
        place.addField("dependencies", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Place");
        var roster = new GeneratedClassModel("PlaceGroup");
        roster.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Place");
        model.addClass(roster);
        model.ensureDeclarationIdentities();

        var owner = new WikidataDynamicObject("Q1", "Example Country");
        owner.type("Place");
        var member = new WikidataDynamicObject("Q2", "Example Territory");
        member.type("Place");
        owner.put("dependencies", List.of(member));
        var parent = new WikidataDynamicObject("Q3", "All territories");
        parent.type("PlaceGroup");
        parent.put("members", List.of(member));
        var rule = new GroupTemplate.ReferenceSubgroups(
                roster.declarationId() + "/" + parent.qid(), "dependencies", "Regions of");
        var template = new GroupTemplate("Political status", roster, "", "members", "")
                .withReferenceSubgroups(rule);
        model.putGroupTemplate(template);
        place.fields().add(GeneratedFieldModel.groupMembership("status", template));
        var instances = List.of(owner, member, parent);

        ConfiguredGroups.materialize(model, instances);
        var original = (Viewable) ((List<?>) FieldSet.of(member).read("status")).getFirst();
        assertEquals("Regions of Example Country", original.getDisplayName());

        var custom = new GroupTemplate.SubgroupName(place.declarationId(), owner.qid(), "Outer Islands");
        model.putGroupTemplate(template.withReferenceSubgroups(new GroupTemplate.ReferenceSubgroups(
                rule.parentGroupId(), rule.membersField(), rule.namePrefix(), List.of(custom))));
        ConfiguredGroups.materialize(model, instances);
        var renamed = (ViewableGroup<?>) ((List<?>) FieldSet.of(member).read("status")).getFirst();
        assertEquals("Outer Islands", renamed.getDisplayName());
        assertEquals(original.getIdentifier(), renamed.getIdentifier());
        assertEquals(original.identityTypeName(), renamed.identityTypeName());
        assertEquals(List.of(member), renamed.getMembers());
    }

    @Test void treesAreMembersOfTheirParentTaxonGroups() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                Path.of("../data/wikidata/trees/trees.model.json").toFile());
        var tree = RuleTreeCompiler.compileProject(model);
        assertEquals("P279", tree.propertyPid());
        assertEquals("Q10884", tree.sourceQid());

        var abies = new WikidataDynamicObject("Q25350", "Abies");
        abies.type("Taxon");
        abies.put("taxonomicRanks", List.of("genus"));
        var grandFir = new WikidataDynamicObject("Q147434", "Abies grandis");
        grandFir.type("Tree");
        grandFir.put("taxonomicRanks", List.of("species"));
        grandFir.put("parentTaxa", List.of(abies));
        abies.put("childTaxa", List.of(grandFir));
        var subfamily = new WikidataDynamicObject("Q2821616", "Abietoideae");
        subfamily.type("Taxon");
        subfamily.put("childTaxa", List.of(abies));
        abies.put("parentTaxa", List.of(subfamily));

        var binding = ConfiguredGroups.materialize(model, List.of(abies, grandFir, subfamily)).getFirst();
        assertEquals("Taxon", binding.groupClass());
        assertEquals(List.of("Abietoideae"), names(binding.root()));
        var parent = binding.root().getChildren().iterator().next();
        assertEquals(List.of("Abies"), names(parent));
        assertTrue(parent.getMembers().isEmpty(), "Child groups are separate from direct members");
        var group = parent.getChildren().iterator().next();
        assertEquals(parent, group.getParent());
        assertEquals(List.of("genus"), FieldSet.of(group.description()).read("taxonomicRanks"));
        assertEquals(List.of(grandFir), List.copyOf(group.getMembers()));
        assertEquals(List.of("species"), FieldSet.of(grandFir).read("taxonomicRanks"));
    }

    /** Whether a parent taxon's members include its descendants' trees is the group
     *  class's stored decision: off keeps each group's own list, on rolls members up. */
    @Test void aGroupClassDecidesWhetherParentGroupsIncludeTheirChildGroupsMembers() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                Path.of("../data/wikidata/trees/trees.model.json").toFile());
        var abies = new WikidataDynamicObject("Q25350", "Abies");
        abies.type("Taxon");
        var grandFir = new WikidataDynamicObject("Q147434", "Abies grandis");
        grandFir.type("Tree");
        var subfamily = new WikidataDynamicObject("Q2821616", "Abietoideae");
        subfamily.type("Taxon");
        var noble = new WikidataDynamicObject("Q1056553", "Abies procera");
        noble.type("Tree");
        abies.put("childTaxa", List.of(grandFir));
        subfamily.put("childTaxa", List.of(abies, noble));
        var template = model.groupTemplates().getFirst();
        var instances = List.<Viewable>of(abies, grandFir, subfamily, noble);

        var direct = ConfiguredGroups.materialize(model, instances).getFirst().root()
                .getChildren().iterator().next();
        assertEquals(List.of(noble), List.copyOf(direct.getMembers()));

        model.putGroupTemplate(new domain.config.GroupTemplate(template.id(), template.name(), template.sourceClassId(),
                template.descriptionField(), template.membersField(), template.childrenField(), true,
                template.generatedGroups(), template.memberClassId(), template.memberClassName(),
                template.parentField(), template.populationSelectionId(), template.populationSelectionName()));
        var rolledUp = ConfiguredGroups.materialize(model, instances).getFirst().root()
                .getChildren().iterator().next();
        assertEquals(List.of(noble, grandFir), List.copyOf(rolledUp.getMembers()));
        assertEquals(List.of(grandFir), List.copyOf(
                rolledUp.getChildren().iterator().next().getMembers()));
    }

    @Test void theChildMemberChoiceIsSavedOnlyWhenOn() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var off = new domain.config.GroupTemplate("decl:t", "Taxa", "decl:s", "", "childTaxa", "");
        assertFalse(mapper.writeValueAsString(off).contains("includeChildGroupMembers"));
        var on = new domain.config.GroupTemplate("decl:t", "Taxa", "decl:s", "", "childTaxa", "", true, List.of());
        assertEquals(on, mapper.readValue(mapper.writeValueAsString(on), domain.config.GroupTemplate.class));
    }

    @Test void childGroupsAndMembersCanBeDifferentDeclaredClasses() throws Exception {
        var model = new GeneratedProjectModel();
        model.rootClass(new GeneratedClassModel("Language"));
        var family = new GeneratedClassModel("LanguageFamily");
        model.addClass(family);
        family.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Language");
        family.addField("subfamilies", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("LanguageFamily");
        model.putGroupTemplate(new domain.config.GroupTemplate(domain.config.DeclarationIds.create(),
                "LanguageFamily groups", family.declarationId(), "", "members", "subfamilies", true, List.of()));

        var finnish = new WikidataDynamicObject("Q1412", "Finnish");
        finnish.type("Language");
        var finnic = new WikidataDynamicObject("Q33328", "Finnic");
        finnic.type("LanguageFamily");
        finnic.put("members", List.of(finnish));
        var uralic = new WikidataDynamicObject("Q34113", "Uralic");
        uralic.type("LanguageFamily");
        uralic.put("subfamilies", List.of(finnic));

        var instances = List.of(uralic, finnic, finnish);
        var binding = ConfiguredGroups.presentationBindings(model, instances).getFirst();
        assertEquals("LanguageFamily", binding.groupClass());
        assertEquals("Language", binding.memberClass());
        assertEquals("subfamilies", binding.outlineField());
        var parent = binding.root().getChildren().iterator().next();
        assertEquals(List.of("Finnic"), names(parent));
        assertEquals(List.of(finnish), List.copyOf(parent.getMembers()));
        assertEquals(List.of(finnish), List.copyOf(parent.getChildren().iterator().next().getMembers()));
    }

    @Test void declaredInheritanceDoesNotProduceGroupsForAnyConsumer() {
        var model = new GeneratedProjectModel();
        model.rootClass().className("NorseCharacter");
        var giant = new GeneratedClassModel("NorseGiant");
        giant.baseClassName("NorseCharacter");
        model.addClass(giant);
        var jotunn = new GeneratedClassModel("Jotunn");
        jotunn.baseClassName("NorseGiant");
        model.addClass(jotunn);

        var ymir = new WikidataDynamicObject("Q1", "Ymir");
        ymir.type("NorseGiant");
        var thrym = new WikidataDynamicObject("Q2", "Thrym");
        thrym.type("Jotunn");
        var instances = List.of(ymir, thrym);
        var compiled = domain.compile.transform.ProductCompiler.compile(model, instances);

        assertTrue(ConfiguredGroups.presentationBindings(model, instances).isEmpty());
        assertTrue(compiled.groupRootBindings().isEmpty());
        assertEquals(List.of("Ymir", "Thrym"), compiled.instancesOf("NorseGiant").stream()
                .map(Viewable::getDisplayName).toList());
        assertEquals(List.of("Thrym"), compiled.instancesOf("Jotunn").stream()
                .map(Viewable::getDisplayName).toList());
    }

    @Test void aConfiguredMemberFieldProducesAGroupWithThoseInstances() {
        Fixture fixture = fixture();

        ConfiguredGroups.Binding binding = ConfiguredGroups.materialize(
                fixture.model(), List.of(fixture.group(), fixture.member())).getFirst();

        assertEquals("DeityGroup", binding.groupClass());
        assertEquals("Deity", binding.memberClass());
        assertEquals("members", binding.membersField());
        assertEquals(List.of(fixture.member()), List.copyOf(binding.root().getMembers()));
    }

    @Test void compilationKeepsMembersWhenTheGroupHasAnotherPrimaryClass() {
        Fixture fixture = fixture();
        fixture.group().type("Deity");
        fixture.group().assignClass("DeityGroup");
        java.util.List<WikidataDynamicObject> pool = new java.util.ArrayList<>(
                List.of(fixture.group(), fixture.member()));

        domain.DomainModel compiled =
                domain.compile.transform.ProductCompiler.compile(fixture.model(), pool);
        ConfiguredGroups.Binding binding = ConfiguredGroups.bindingForGroupClass(
                compiled.groupRootBindings(), "DeityGroup");
        objectview.group.ViewableGroup<?> group = binding.root().getChildren()
                .iterator().next();

        assertEquals(List.of(fixture.member()), List.copyOf(group.getMembers()),
                "group fields belong to every configured class the object carries, "
                        + "not only its primary type");
    }

    /** The template's authored name names its one root group; it is no longer read off
     *  the group class's population category. */
    @Test void theTemplateNamesTheOneRootGroup() {
        Fixture fixture = fixture();
        var template = fixture.model().groupTemplates().getFirst();
        fixture.model().putGroupTemplate(new domain.config.GroupTemplate(template.id(), "Groups of Egyptian deities",
                template.sourceClassId(), "", "members", ""));

        ConfiguredGroups.Binding binding = ConfiguredGroups.materialize(
                fixture.model(), List.of(fixture.group(), fixture.member())).getFirst();

        assertEquals("Groups of Egyptian deities", binding.root().getDisplayName());
        assertEquals(1, binding.root().getChildren().size());
    }

    @Test void aGroupSourceRequiresSavedEvidenceForTheConfiguredPopulationCategory() {
        Fixture fixture = fixture();
        fixture.model().findClass("DeityGroup").populationSource(
                new domain.datasource.api.SourceRecipe("wikipedia", "category-members",
                        java.util.Map.of("category", "Category:Groups of Egyptian deities", "limit", "100")));
        var owner = fixture.group();
        owner.put("members", List.of());
        var document = new SourceDocument("Wikipedia (English)", "Test group", "Test group",
                "https://en.wikipedia.org/wiki/Test_group", "123", null, "2026-11-28T12:00:00Z");
        owner.categoryMemberships(List.of(new CategoryMembership("Egyptian deities", document)));
        assertTrue(!FieldSet.of(onlyGroup(fixture)).has("@group-source"),
                "another category is not evidence for this population");

        owner.categoryMemberships(List.of(new CategoryMembership(
                "Groups of Egyptian deities", document)));
        var emptyGroup = onlyGroup(fixture);
        var fields = FieldSet.of(emptyGroup);
        var source = (LinkedTextSequence) fields.read("@group-source");
        assertEquals("Included as a group from Wikipedia category: Groups of Egyptian deities", source.text());
        assertEquals(List.of("https://en.wikipedia.org/wiki/Category%3AGroups_of_Egyptian_deities"),
                source.urls());
        assertTrue(emptyGroup.getMembers().isEmpty());
        assertTrue(!fields.has("@membership-evidence"));
    }

    private static objectview.group.ViewableGroup<?> onlyGroup(Fixture fixture) {
        return ConfiguredGroups.materialize(
                fixture.model(), List.of(fixture.group(), fixture.member())).getFirst()
                .root().getChildren().iterator().next();
    }

    @Test void rootBindingsAssociateConfiguredGroupsWithTheirMemberClass() {
        Fixture fixture = fixture();

        objectview.viewconfig.DomainGroupRoot binding = ConfiguredGroups.rootBindings(
                fixture.model(), List.of(fixture.group(), fixture.member())).getFirst();

        assertEquals("Deity", binding.memberType());
        assertEquals(List.of(fixture.member()), List.copyOf(binding.root().getMembers()));
    }

    @Test void aLoadedDomainCanFindTheExistingGroupClassAdapter() {
        Fixture fixture = fixture();
        List<objectview.viewconfig.DomainGroupRoot> roots = ConfiguredGroups.rootBindings(
                fixture.model(), List.of(fixture.group(), fixture.member()));

        ConfiguredGroups.Binding binding = ConfiguredGroups.bindingForGroupClass(
                roots, "DeityGroup");

        assertNotNull(binding);
        assertEquals("Deity", binding.memberClass());
        objectview.group.ViewableGroup<?> ennead =
                binding.root().getChildren().iterator().next();
        assertEquals(fixture.group(), ennead.getKeyRef(),
                "selecting a group node selects its configured group entity");
        assertEquals(List.of(fixture.member()), List.copyOf(ennead.getMembers()));
    }

    @Test void equallyNamedConfiguredClassNodesKeepTheirModelIdentity() {
        Fixture fixture = fixture();
        GeneratedClassModel second = new GeneratedClassModel("OtherDeityGroup");
        second.alias("DeityGroup");
        fixture.model().addClass(second);
        second.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Deity");
        fixture.model().putGroupTemplate(new domain.config.GroupTemplate("DeityGroup groups", second, "", "members", ""));
        WikidataDynamicObject other = new WikidataDynamicObject("Q3", "Other group");
        other.type("OtherDeityGroup");
        other.directClasses(java.util.Set.of("OtherDeityGroup"));
        other.put("members", List.of(fixture.member()));

        objectview.group.ViewableGroup<?> root = ConfiguredGroups.rootBindings(
                fixture.model(), List.of(
                        fixture.group(), other, fixture.member())).getFirst().root();
        List<? extends objectview.group.ViewableGroup<?>> classes =
                List.copyOf(root.getChildren());

        assertEquals(List.of("DeityGroup groups", "DeityGroup groups"),
                classes.stream().map(objectview.Viewable::getDisplayName).toList());
        assertNotEquals(classes.get(0).getIdentifier(), classes.get(1).getIdentifier());
        assertEquals(2, root.getChildrenMap().size(),
                "same display labels must not collapse two configured group classes");
    }

    @Test void oneOutlineKeepsTheNamedParentOfEachConfiguredTemplate() {
        Fixture fixture = fixture();
        var festival = new GeneratedClassModel("FestivalGroup");
        fixture.model().addClass(festival);
        festival.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Deity");
        fixture.model().putGroupTemplate(new domain.config.GroupTemplate(
                "By festival", festival, "", "members", ""));
        var group = new WikidataDynamicObject("Q3", "Spring festival");
        group.type("FestivalGroup");
        group.put("members", List.of(fixture.member()));
        var pool = List.of(fixture.group(), fixture.member(), group);
        var saved = GroupTemplates.snapshotBindings(fixture.model(),
                ConfiguredGroups.materialize(fixture.model(), pool));

        var fresh = ConfiguredGroups.presentationBindings(fixture.model(), pool);
        var loaded = ProductCompiler.compileSaved(fixture.model(), pool, java.util.Map.of(),
                ProductCompiler.classSchemas(fixture.model()), false, saved, pool);
        var reopened = ConfiguredGroups.presentationBindings(loaded);
        for (var outlines : List.of(fresh, reopened)) {
            assertEquals(1, outlines.size());
            var root = outlines.getFirst().root();
            assertEquals(List.of(fixture.model().groupTemplates().getFirst().name(), "By festival"), names(root));
            var branch = root.getChildren().stream()
                    .filter(child -> child.getDisplayName().equals("By festival")).findFirst().orElseThrow();
            assertEquals(List.of("Spring festival"), names(branch));
            assertEquals(List.of(fixture.member()), List.copyOf(branch.getMembers()));
        }
    }

    /**
     * The reported shape: TransformApp copied the configured groups into its editable
     * tree as manual groups, Save wrote them, and the saved copy then replaced the
     * configured root on every load, so a regenerated Ennead never reached TransformApp,
     * the quiz or the web. Configured groups now stay live in the working tree, Save
     * skips them, and each load adds the rebuilt ones beside the authored groups.
     */
    @Test void aSavedTreeKeepsItsAuthoredGroupsWhileConfiguredGroupsAreRebuiltNotSaved(
            @TempDir Path dir) throws Exception {
        Fixture fixture = fixture();
        List<objectview.viewconfig.DomainGroupRoot> configured =
                ConfiguredGroups.rootBindings(
                        fixture.model(), List.of(fixture.group(), fixture.member()));
        String classGroup = ConfiguredGroups.materialize(fixture.model(),
                List.of(fixture.group(), fixture.member())).getFirst().root().getDisplayName();

        domain.transform.EditableGroup working =
                domain.transform.EditableGroup.copyOf(configured.getFirst().root());
        working.addGroup(new domain.transform.EditableGroup("Favourites"));
        assertEquals(List.of(classGroup, "Favourites"), names(working));
        assertTrue(working.getChildren().stream()
                        .anyMatch(domain.transform.ConfiguredGroup.class::isInstance),
                "the working copy keeps the configured group itself, not a manual copy");

        objectview.group.ViewableGroup<?> saved = saveAndLoad(
                working, fixture, List.of(fixture.group(), fixture.member()),
                dir.resolve("first.snapshot.json"));
        assertEquals(List.of("Favourites"), names(saved), "Save writes only authored groups");

        // Regenerated: the Ennead gained a member.
        WikidataDynamicObject added = new WikidataDynamicObject("Q2", "Another deity");
        added.type("Deity");
        added.directClasses(java.util.Set.of("Deity"));
        fixture.group().put("members", List.of(fixture.member(), added));
        List<objectview.viewconfig.DomainGroupRoot> reloaded = ConfiguredGroups.combine(
                ConfiguredGroups.rootBindings(fixture.model(),
                        List.of(fixture.group(), fixture.member(), added)),
                List.of(new objectview.viewconfig.DomainGroupRoot("Deity", saved)));

        assertEquals(1, reloaded.size(), "one root per member type");
        objectview.group.ViewableGroup<?> root = reloaded.getFirst().root();
        assertEquals(List.of("Favourites", classGroup), names(root));
        assertEquals(List.of("Q1", "Q2"), root.getMembers().stream()
                        .map(objectview.Viewable::getIdentifier).toList(),
                "the All root follows the current regenerated class population");
        objectview.group.ViewableGroup<?> ennead = root.getChildren().stream()
                .filter(child -> classGroup.equals(child.getDisplayName()))
                .findFirst().orElseThrow().getChildren().iterator().next();
        assertEquals(List.of("Q1", "Q2"), ennead.getMembers().stream()
                .map(value -> ((objectview.Viewable) value).getIdentifier()).toList());

        assertEquals(List.of("Favourites"), names(saveAndLoad(
                        domain.transform.EditableGroup.copyOf(root), fixture,
                        List.of(fixture.group(), fixture.member(), added),
                        dir.resolve("second.snapshot.json"))),
                "saving again still writes no configured group, so nothing duplicates");
    }

    @Test void savingAnOpenDomainKeepsTheGroupCurationInItsSidecar(@TempDir Path dir) throws Exception {
        var fixture = fixture();
        var model = fixture.model();
        model.name("Egyptian Gods");
        var storage = DomainStorage.in(dir.toFile());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(fixture.member(), fixture.group()), List.of(), null, model),
                null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var domain = DomainCatalog.openProject(snapshot, modelFile, storage);
        var target = ConfiguredGroups.membershipTarget(domain, "DeityGroup", "Q233458", "members");
        ConfiguredGroups.editMembership(domain, target.group(), target.directMembers().getFirst(), false);

        new DomainSaver(storage).save(model.name(), domain.memberRoots(), domain);
        var saved = ProjectLoad.read(snapshot).templateGroups().getFirst().nodes().getFirst();
        assertEquals(List.of("Q1"), saved.members().stream().map(ref -> ref.id()).toList());
        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertTrue(ConfiguredGroups.membershipTarget(reopened, "DeityGroup", "Q233458", "members")
                .directMembers().isEmpty());

        var curation = ManualCuration.forSnapshot(snapshot);
        curation.remove(target.group().identityTypeName(), target.group().getIdentifier(), "members");
        curation.save();
        var restored = DomainCatalog.openProject(snapshot, modelFile, storage);
        assertEquals(List.of("Q1"), ConfiguredGroups.membershipTarget(restored, "DeityGroup", "Q233458", "members")
                .directMembers().stream().map(Viewable::getIdentifier).toList());
    }

    @Test void savedPassageAndItsReviewedGroupLinksReopenWithoutChangingTheSnapshot(@TempDir Path dir)
            throws Exception {
        var fixture = fixture();
        var model = fixture.model();
        model.name("Cited groups");
        var newMember = new WikidataDynamicObject("Q2", "Another deity");
        newMember.type("Deity");
        newMember.directClasses(java.util.Set.of("Deity"));
        var storage = DomainStorage.in(dir.toFile());
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(fixture.member(), fixture.group(), newMember), List.of(), null, model),
                null, List.of()), storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        byte[] before = Files.readAllBytes(snapshot.toPath());
        var domain = DomainCatalog.openProject(snapshot, modelFile, storage);
        var backing = domain.capability(ProjectBacking.class);
        var target = ConfiguredGroups.membershipTargets(domain, "Deity").getFirst();
        var evidence = EvidenceFragment.positioned(new SourceDocument("publication", "test-study",
                "Test study", "https://example.org/study.pdf#page=5", "edition", null,
                "2026-01-01T00:00:00Z"), "PDF page 5", 40, "A deity and another deity belong to the group.");
        var source = TextSource.citedPassage("Test study excerpt", evidence);
        CitedPassageSave.save(source, modelFile, backing.saveGuard());

        var curation = domain.capability(Curatable.class).curation();
        var staging = CurationStaging.forCuration(curation);
        var candidates = domain.instancesOf("Deity");
        EnrichmentDecisionApplier.acceptAndSave(domain, staging,
                CitedMembership.propose(domain, target, evidence, candidates).stream()
                        .map(EnrichmentDecision::acceptDefault).toList());
        // A second passage about the existing member keeps both citations.
        var pageSix = EvidenceFragment.excerpt(new SourceDocument("publication", "test-study",
                "Test study", "https://example.org/study.pdf#page=6", "edition", null,
                "2026-01-01T00:00:00Z"), "PDF page 6", "A deity was named again.");
        var current = ConfiguredGroups.membershipTarget(domain, target.group());
        EnrichmentDecisionApplier.acceptAndSave(domain, staging,
                CitedMembership.propose(domain, current, pageSix, List.of(candidates.getFirst())).stream()
                        .map(EnrichmentDecision::acceptDefault).toList());
        assertEquals(2, target.group().getMembers().size());

        var reopened = DomainCatalog.openProject(snapshot, modelFile, storage);
        var saved = reopened.capability(ProjectBacking.class).projectModel().findTextSource(source.name());
        assertEquals(source.declarationId(), saved.declarationId());
        assertEquals(evidence, saved.retainedPassage());
        assertEquals(evidence, TextSourceReader.read(saved, saved.pages().getFirst(),
                new work.QueryContext()).getFirst().fragment());
        var group = ConfiguredGroups.membershipTargets(reopened, "Deity").getFirst().group();
        assertEquals(List.of("Q1", "Q2"), group.getMembers().stream().map(Viewable::getIdentifier).toList());
        var cited = reopened.capability(Curatable.class).curation().corrections();
        assertEquals(3, cited.size());
        assertTrue(cited.stream().anyMatch(c -> c.source().evidence().getFirst().evidence().contains(pageSix)));
        assertArrayEquals(before, Files.readAllBytes(snapshot.toPath()));
    }

    @Test void aMemberTypeWithoutASavedTreeGetsAnAllRootOverItsInstances() {
        Fixture fixture = fixture();

        objectview.viewconfig.DomainGroupRoot binding = ConfiguredGroups.combine(
                ConfiguredGroups.rootBindings(
                        fixture.model(), List.of(fixture.group(), fixture.member())),
                List.of()).getFirst();

        assertEquals("All Deity", binding.root().getDisplayName());
        assertEquals(List.of(fixture.member()), List.copyOf(binding.root().getMembers()));
    }

    private static objectview.group.ViewableGroup<?> saveAndLoad(
            domain.transform.EditableGroup working, Fixture fixture,
            List<WikidataDynamicObject> memberRoots, Path file) throws Exception {
        ViewableToWdo.ConvertedDomain converted = ViewableToWdo.convertDomain(
                memberRoots,
                List.of(new objectview.viewconfig.DomainGroupRoot("Deity", working)), null);
        List<WikidataDynamicObjectJsonStore.GroupRootBinding> bindings =
                converted.groupRootBindings().stream()
                        .map(binding -> new WikidataDynamicObjectJsonStore.GroupRootBinding(
                                binding.memberType(), binding.root())).toList();
        WikidataDynamicObjectJsonStore store = new WikidataDynamicObjectJsonStore();
        store.saveWithGroupRootBindings(
                converted.memberRoots(), bindings, file.toFile(), null);
        WikidataDynamicObjectJsonStore.LoadedSnapshot loaded =
                store.loadAllWithFieldGraph(file.toFile());
        return DynamicViewableGroup.adapt(
                loaded.groupRootBindings().getFirst().root());
    }

    private static List<String> names(objectview.group.ViewableGroup<?> group) {
        return group.getChildren().stream()
                .map(objectview.group.ViewableGroup::getDisplayName).toList();
    }

    @Test void aLinkedDisplayCaptionHasNoEmptyDisclosure() throws Exception {
        Fixture fixture = fixture();
        // A group's own fields are its description and membership evidence; the record
        // that describes it carries the sources link.
        Viewable group = fixture.group();
        Object sources = FieldSet.of(group).read(domain.provenance.InstanceSources.FIELD);
        RenderContext context = new RenderContext();
        context.setCollectionExpanded(sources, true);
        Card[] rendered = new Card[1];

        SwingUtilities.invokeAndWait(() -> rendered[0] =
                new Card(group, null, context, false, true));

        assertTrue(hasLinkedCaption(rendered[0], "https://www.wikidata.org/wiki/Q233458"));
        assertNull(find(rendered[0], ReferenceRow.class),
                "a display-only linked object is a link, not an empty expander");
    }

    private static boolean hasLinkedCaption(java.awt.Component component, String url) {
        if (component instanceof objectview.render.TextRow row && row.linkedUrls().contains(url)) {
            return true;
        }
        if (component instanceof java.awt.Container container) {
            for (var child : container.getComponents()) {
                if (hasLinkedCaption(child, url)) return true;
            }
        }
        return false;
    }

    private static Fixture fixture() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name("Groups");
        GeneratedClassModel deity = model.rootClass();
        deity.className("Deity");
        GeneratedClassModel groups = new GeneratedClassModel("DeityGroup");
        model.addClass(groups);
        GeneratedFieldModel members = groups.addField(
                "members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        members.entityClassName("Deity");
        model.putGroupTemplate(new domain.config.GroupTemplate(groups.className() + " groups", groups, "", "members", ""));

        WikidataDynamicObject member = new WikidataDynamicObject("Q1", "A deity");
        member.type("Deity");
        member.directClasses(java.util.Set.of("Deity"));
        WikidataDynamicObject group = new WikidataDynamicObject("Q233458", "Ennead");
        group.type("DeityGroup");
        group.directClasses(java.util.Set.of("DeityGroup"));
        group.put("members", List.of(member));
        return new Fixture(model, group, member);
    }

    private static <T> T find(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = find(child, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private record Fixture(
            GeneratedProjectModel model,
            WikidataDynamicObject group,
            WikidataDynamicObject member) { }
}
