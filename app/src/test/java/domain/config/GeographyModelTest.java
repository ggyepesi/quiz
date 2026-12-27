package domain.config;

import dataset.DomainStorage;
import domain.build.CompiledPipelineRun;
import domain.build.DomainFinalization;
import domain.build.DomainSave;
import domain.build.FinalLabelHydration;
import domain.build.GenerationPipeline;
import domain.build.GenerationRun;
import domain.build.PipelineRequest;
import domain.build.PopulationSourceExecution;
import domain.build.ProjectBuild;
import domain.build.ProjectSave;
import domain.build.RunSteps;
import domain.build.SemanticConvergence;
import domain.compile.rule.RuleTreeCompiler;
import domain.compile.ProjectModelCompiler;
import domain.compile.transform.EntityFieldTypeConstraints;
import domain.compile.transform.ReferencedClassMembers;
import domain.curation.ManualCuration;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.schema.FieldType;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.provenance.InstanceSources;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.runtime.WikidataObjectGraph;
import domain.transform.app.DomainCatalog;
import domain.transform.app.ConfiguredGroups;
import domain.workbench.execution.ui.ProjectInstancesPresentation;
import domain.workbench.execution.ui.QueryObjectResultPanel;
import objectview.Viewable;
import objectview.field.FieldProperties;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.field.NumericValues;
import objectview.field.ValueText;
import objectview.group.ViewableGroup;
import objectview.plan.RenderExecutor;
import objectview.plan.RenderSink;
import objectview.plan.ViewDefaults;
import objectview.render.Card;
import objectview.render.CollectionHeader;
import objectview.render.RenderContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.web.ViewableJson;
import quiz.web.GroupNode;
import wikidata.api.FakeWikidataApiClient;
import work.CancellationToken;
import work.QueryContext;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.event.MouseEvent;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeographyModelTest {

    @Test void everyCountryFieldNamesTheCountriesPublication() throws Exception {
        var model = load();
        var countries = new GeneratedProjectModelStore().load(STORAGE.modelFile("Countries"));
        var publication = (PopulationSelection) countries.findSelection("All countries");
        assertTrue(publication.publishesInstances(countries));
        var target = model.findClass("Countries:Country");
        assertEquals(Set.of("countries", "basinCountries", "country"),
                model.classes().stream().filter(type -> !type.isReferenced())
                        .flatMap(type -> type.fields().stream())
                        .filter(field -> field.entityClassName().equals(target.className()))
                        .peek(field -> assertEquals(publication.declarationId(),
                                field.linkPopulationBound().resolve(target).bound().selectionId()))
                        .map(GeneratedFieldModel::name).collect(Collectors.toSet()));
        assertTrue(ImportedPopulationInputs.of(model).qidsFor(target.className()).isEmpty());
    }

    private GeneratedProjectModel loadWithCountries(String... qids) throws Exception {
        var storage = DomainStorage.in(directory);
        var store = new GeneratedProjectModelStore();
        var countries = store.load(STORAGE.modelFile("Countries"));
        DatasourceModelFixture.copyTo(storage);
        ((PopulationSelection) countries.findSelection("All countries")).instanceQids(List.of(qids));
        var settlements = (PopulationSelection) countries.findSelection("All settlements");
        var budapest = item("Q178", "Budapest", "Settlement");
        settlements.instanceQids(List.of(budapest.qid()));
        var run = new ProjectSave.Run(List.of(budapest), List.of(), null, countries);
        var published = new ProjectSave.Publication(settlements.declarationId(),
                countries.findClass(settlements.className()).declarationId(), List.of(budapest), run.generatedFrom());
        ProjectSave.plan(new ProjectSave.Input(countries, run, null, List.of(), List.of(published)), storage).write();
        var geography = storage.modelFile("Geography").toPath();
        Files.createDirectories(geography.getParent());
        Files.copy(STORAGE.modelFile("Geography").toPath(), geography);
        return store.load(geography.toFile());
    }

    private static final DomainStorage STORAGE = DomainStorage.in(new File("../data/wikidata"));

    @TempDir File directory;

    @Test void savedWaterTypesGroupTheSameCardsAndPutUnmatchedTypesUnderReview() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(STORAGE.snapshotFile("Geography").isFile(),
                "The local saved project is not checked in");
        var geography = DomainCatalog.openProject(
                STORAGE.snapshotFile("Geography"), STORAGE.modelFile("Geography"), STORAGE);
        var root = ConfiguredGroups.bindingForGroupClass(geography.groupRootBindings(), "By water type").root();
        var groups = root.getChildren().stream().collect(Collectors.toMap(ViewableGroup::getName, group -> group));
        var waters = geography.memberRoots().stream()
                .filter(card -> geography.directClasses(card).contains("BodyOfWater")).toList();
        var groupedCards = groups.values().stream().flatMap(group -> group.getMembers().stream()).distinct().toList();
        assertEquals(Set.copyOf(waters), Set.copyOf(groupedCards),
                "all and only top-level BodyOfWater cards occur in the groups");

        var model = load();
        var template = model.groupTemplates().stream()
                .filter(value -> value.name().equals("By water type")).findFirst().orElseThrow();
        assertFalse(template.storedReferenceGroups().includeSubclasses());
        var typeIds = template.storedReferenceGroups().groups().stream()
                .flatMap(group -> group.values().stream()).map(value -> value.id()).collect(Collectors.toSet());
        var expectedReview = waters.stream().filter(card -> {
            Object stored = FieldSet.of(card).readStored("waterBodyType");
            var types = stored instanceof List<?> values ? values : List.of();
            return types.stream().filter(Viewable.class::isInstance).map(Viewable.class::cast)
                    .map(Viewable::getIdentifier).noneMatch(typeIds::contains);
        }).collect(Collectors.toSet());
        assertEquals(expectedReview, Set.copyOf(groups.get("Needs review").getMembers()));
        assertTrue(ConfiguredGroups.snapshotTemplates(model, geography).stream()
                .noneMatch(snapshot -> snapshot.templateId().equals(template.id())));

        var channel = waters.stream().filter(card -> card.getIdentifier().equals("Q34640")).findFirst().orElseThrow();
        for (String kind : List.of("Seas", "Straits")) {
            var grouped = groups.get(kind).getMembers().stream()
                    .filter(card -> card.getIdentifier().equals("Q34640")).findFirst().orElseThrow();
            assertSame(channel, grouped);
        }
        var web = GroupNode.of(root);
        assertEquals(waters.size(), web.count());
        assertEquals(expectedReview.size(), web.children().stream().filter(child -> child.name().equals("Needs review"))
                .findFirst().orElseThrow().count());
    }

    @Test void buildSelectsRiversAndOtherWatersIndependentlyAndKeepsOutletLinks() throws Exception {
        var model = load();
        assertTrue(STORAGE.domainKindNames().contains(model.name()));
        var build = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(build.blocked());
        assertEquals(Set.of("River", "BodyOfWater", "Peak", "MountainRange", "Desert", "Harbour"),
                build.domainSources().steps().stream()
                .map(step -> step.binding().target())
                .filter(target -> target.scope() == BindingScope.CLASS_POPULATION)
                .map(target -> target.className()).collect(Collectors.toSet()));
        assertEquals(List.of("Generate project", "Save project"),
                ProjectBuild.plan(model, STORAGE).stream().map(ProjectBuild.Step::description).toList());
        var river = model.findClass("River");
        var rule = RuleTreeCompiler.compileClass(river, model);
        assertEquals("P31", rule.propertyPid());
        assertEquals(Set.of("Q4022", "Q4366834", "Q47521", "Q355304"), Set.copyOf(rule.allSourceQids()));
        assertEquals(1000, rule.limit());
        assertTrue(rule.rankBySitelinks());
        assertTrue(rule.rankDescending());
        var bodyOfWater = model.findClass("BodyOfWater");
        var source = build.domainSources().steps(BindingScope.CLASS_POPULATION).stream()
                .filter(step -> step.target().className().equals("BodyOfWater")).findFirst().orElseThrow();
        var waterLookup = assertInstanceOf(WikidataTypeLookup.class, source.operation());
        assertEquals("Waters by Wikidata type", waterLookup.displayName());
        assertFalse(bodyOfWater.membership().bounded());
        assertEquals(Set.of(WikidataTypeLookup.TYPES), source.recipe().parameters().keySet());
        var waterRule = RuleTreeCompiler.compileClass(bodyOfWater, model);
        PopulationSourceExecution.apply(waterRule, source);
        assertEquals("P31", waterRule.propertyPid());
        assertEquals(800, waterRule.limit());
        assertTrue(waterRule.rankBySitelinks());
        assertTrue(waterRule.rankDescending());
        assertTrue(waterRule.allSourceQids().containsAll(List.of("Q23397", "Q165", "Q37901",
                "Q39594", "Q1322134", "Q129558", "Q1973404", "Q491713", "Q31615", "Q558116")));
        assertTrue(waterRule.allSourceQids().stream().noneMatch(rule.allSourceQids()::contains));
        var countries = bodyOfWater.fields().stream().filter(field -> field.name().equals("countries"))
                .findFirst().orElseThrow();
        assertEquals("P17", countries.mapping().propertyPid());
        assertTrue(river.effectiveFields(model).contains(countries));
        assertTrue(rule.includedFields().stream().anyMatch(field -> field.propertyPid().equals("P17")));
        var infobox = FieldSourceBindings.bindings(countries, SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertEquals("Rendered.Countries", WikipediaDatasourceProvider.infoboxRowLinks(infobox));
        assertTrue(WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(infobox));
        var outlet = rule.includedFields().stream()
                .filter(field -> field.fieldName().equals("flowsInto")).findFirst().orElseThrow();
        assertEquals("P403", outlet.propertyPid());
        assertTrue(outlet.membershipPid().isEmpty());
        assertTrue(waterRule.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("continents") && field.propertyPid().equals("P30")));
        assertTrue(waterRule.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("basinCountries") && field.propertyPid().equals("P205")));
        assertTrue(waterRule.includedFields().stream().anyMatch(field ->
                field.fieldName().equals("locatorMap") && field.propertyPid().equals("P242")));
    }

    @Test void theWaterCallerControlsTheCompiledOrderAndSaveSignature() throws Exception {
        var model = load();
        var water = model.findClass("BodyOfWater");
        var originalSignature = DomainSave.signature(model);
        assertFalse(originalSignature.isBlank());
        water.instanceMapping().limit(31);
        var smallerLimit = DomainSave.signature(model);
        assertNotEquals(originalSignature, smallerLimit);
        water.instanceMapping().rankDescending(false);
        assertNotEquals(smallerLimit, DomainSave.signature(model));

        var run = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(run.blocked(), run.explain());
        var compiled = run.model();
        var rule = RuleTreeCompiler.compileClass(compiled.findClass("BodyOfWater").orElseThrow(), compiled);
        assertEquals(31, rule.limit());
        assertTrue(rule.rankBySitelinks());
        assertFalse(rule.rankDescending());
        assertTrue(rule.allSourceQids().containsAll(List.of("Q39594", "Q1322134")));
    }

    @Test void geographyAcquiresTheThreeLandformsAndOpensTheirMapsOnDemand() throws Exception {
        var model = load();
        for (var entry : Map.of("Peak", "peak", "MountainRange", "mountainRange", "Desert", "desert").entrySet()) {
            var type = model.findClass(entry.getKey());
            var naturalEarth = "MountainRange".equals(entry.getKey())
                    ? ClassSourceBindings.additionalPopulationSources(type).getFirst()
                    : type.populationSource();
            assertEquals("natural-earth", naturalEarth.providerId());
            assertEquals("landformPopulation", naturalEarth.operationId());
            assertEquals(entry.getValue(), naturalEarth.parameter("feature"));
            var calls = OpenMapBinding.calls(model, type);
            assertEquals(List.of("openMap"), calls.stream().map(OpenMapBinding.Call::name).toList());
            var declaration = OpenMapBinding.declaration(model, calls.getFirst().binding());
            assertEquals("Datasources", declaration.owner().importedFrom());
        }
    }

    @Test void mountainRangeGenerationSelectsWikidataRangesAndKeepsNaturalEarthCandidates() throws Exception {
        var model = load();
        var range = model.findClass("MountainRange");
        var compiled = CompiledPipelineRun.compile(PipelineRequest.generateDomain(model));
        assertFalse(compiled.blocked(), compiled.explain());
        var primary = PopulationSourceExecution.resolve(model, range, compiled.domainSources());
        var rule = primary.apply(RuleTreeCompiler.compileClass(
                compiled.model().findClass("MountainRange").orElseThrow(), compiled.model()));
        assertEquals("P31", rule.propertyPid());
        assertEquals(List.of("Q46831"), rule.allSourceQids());
        assertFalse(range.membership().includeDescendants());
        assertFalse(rule.labelConfig().requireLabel());
        assertEquals(1_000_000, rule.limit());
        var secondary = compiled.domainSources().steps(SourceBindingTarget.additionalClassPopulation("MountainRange"));
        assertEquals(1, secondary.size());
        assertEquals("natural-earth", secondary.getFirst().recipe().providerId());
        assertEquals("mountainRange", secondary.getFirst().recipe().parameter("feature"));
        var routes = compiled.domainSources().fieldValues("Peak", "mountainRanges").steps().getFirst()
                .prepared().configuration(WikidataRelationRouteSpec.class);
        assertTrue(routes.existingMembersOnly());
    }

    @Test void landformsAdmittedByTheirDatasourceStayAsRootCardsWithoutIncomingLinks() throws Exception {
        var model = load();
        var landforms = List.of(item("Q20155858", "Hamada du Draa", "Desert"),
                item("Q513", "Mount Everest", "Peak"), item("Q5451", "Himalayas", "MountainRange"));
        var pool = new ArrayList<>(landforms);

        var removed = ReferencedClassMembers.retainReachable(model, pool);

        assertTrue(removed.isEmpty(), () -> "Removed acquired landforms: "
                + removed.stream().map(WikidataDynamicObject::getDisplayName).toList());
        assertEquals(landforms, ConstructInventory.of(model).memberRoots(pool));
    }

    @Test void selectedMountainFieldsLinkEverestAndTheHimalayasAfterReopen() throws Exception {
        var mountainCountries = Map.of("Q837", "Nepal", "Q148", "China", "Q836", "Myanmar",
                "Q843", "Pakistan", "Q668", "India", "Q889", "Afghanistan", "Q917", "Bhutan");
        var model = loadWithCountries(mountainCountries.keySet().toArray(String[]::new));
        var everest = item("Q513", "Mount Everest", "Peak");
        var himalayas = item("Q5451", "Himalayas", "MountainRange");
        var previous = new GenerationRun(model, 1, null, List.of(everest, himalayas), null, List.of());
        var compiled = CompiledPipelineRun.compile(PipelineRequest.enrich(model,
                previous.checkpoint(domain.datasource.graph.GraphDiscoveryState.EMPTY)));
        assertFalse(compiled.blocked(), compiled.explain());
        var fields = List.of(new SourceExecutionPlan.Field("Peak", "countries"),
                new SourceExecutionPlan.Field("Peak", "mountainRanges"),
                new SourceExecutionPlan.Field("MountainRange", "countries"));
        var selected = compiled.domainSources().fieldValues(fields);
        assertEquals(3, selected.steps().size());

        var api = new FakeWikidataApiClient()
                .entity("Q513", "Mount Everest")
                .entity("Q5451", "Himalayas")
                .entity("Q924257", "Mahalangur Himal")
                .statement("Q513", "P17", "Q513$nepal", "Q837", Map.of())
                .statement("Q513", "P17", "Q513$china", "Q148", Map.of())
                .statement("Q513", "P17", "Q513$unpublished", "Q9999999", Map.of())
                .statement("Q513", "P4552", "Q513$range", "Q924257", Map.of())
                .statement("Q924257", "P4552", "Q924257$range", "Q5451", Map.of());
        mountainCountries.forEach((qid, label) -> {
            api.entity(qid, label);
            api.statement("Q5451", "P17", "Q5451$" + qid, qid, Map.of());
        });
        var result = new GenerationPipeline().enrich(previous, compiled, api, GenerationLog.NOOP,
                new CancellationToken(), RunSteps.SILENT, selected, null, null, true);
        try (var runtime = result.runtime()) {
            assertTrue(result.quality().complete(), result.quality().toString());
            assertNull(everest.get("mountainRanges"), "execution stages the new values before acceptance");
            var stagedPeak = result.dynamicObjects().stream().filter(card -> card.qid().equals("Q513"))
                    .findFirst().orElseThrow();
            assertTrue(stagedPeak.wikidataRelationRouteMatches("Peak", "mountainRanges").stream()
                    .anyMatch(match -> match.terminal().qid().equals("Q5451")
                            && match.statements().equals(List.of("Q513$range", "Q924257$range"))));
            assertTrue(stagedPeak.wikidataRelationRouteMatches("Peak", "mountainRanges").stream()
                    .anyMatch(match -> match.terminal().qid().equals("Q924257")
                            && match.status() == domain.provenance.WikidataRelationRouteMatch.Status.NOT_RETAINED),
                    "the unresolved link stays in the evidence without creating a range");
            var storage = DomainStorage.in(directory);
            ProjectSave.plan(new ProjectSave.Input(model,
                    new ProjectSave.Run(result.dynamicObjects(), result.loadedDeclarations(), null, model),
                    null, List.of()), storage).write();
            var reopened = DomainCatalog.openProject(storage.snapshotFile("Geography"),
                    storage.modelFile("Geography"), storage);
            assertEquals(1, reopened.instancesOf("Peak").size());
            assertEquals(1, reopened.instancesOf("MountainRange").size(),
                    "the intermediate subrange does not enter the configured population");
            var peak = reopened.instancesOf("Peak").getFirst();
            var range = reopened.instancesOf("MountainRange").getFirst();
            assertEquals(List.of(range), FieldSet.of(peak).read("mountainRanges"));
            assertEquals(List.of(peak), FieldSet.of(range).read("peaks"));
            assertEquals(Set.of("Q837", "Q148"), countryLinkIds(peak));
            assertEquals(mountainCountries.keySet(), countryLinkIds(range));
        }
    }

    private static Set<String> countryLinkIds(Viewable card) {
        var address = new DomainReference("Countries", "Country");
        return ((List<?>) FieldSet.of(card).read("countries")).stream()
                .map(WikidataDynamicObject.class::cast)
                .peek(country -> assertEquals(Optional.of(address), DomainReference.targetOf(country)))
                .map(WikidataDynamicObject::getIdentifier).collect(Collectors.toSet());
    }

    @Test void reachedRiverOutletsReuseTheRiverTypesAfterAcquisition() throws Exception {
        var model = load();
        var leitha = item("Q659817", "Leitha", "River");
        var mosonDanube = new WikidataDynamicObject("Q763066", "Moson-Danube");
        var danube = item("Q1653", "Danube", "River");
        var blackSea = new WikidataDynamicObject("Q166", "Black Sea");
        leitha.put("flowsInto", List.of(mosonDanube));
        danube.put("flowsInto", List.of(blackSea));
        var rivers = new java.util.ArrayList<>(List.of(leitha, danube));
        var api = new FakeWikidataApiClient()
                .entity("Q763066", "Moson-Danube", Map.of("P31", List.of("Q4022"), "P403", List.of("Q1653")))
                .entity("Q166", "Black Sea", Map.of("P31", List.of("Q1973404")))
                .entity("Q4022", "river")
                .entity("Q1973404", "adjacent sea");

        SemanticConvergence.apply(model, rivers, api, null, List.of(), null);
        assertEquals("BodyOfWater", mosonDanube.typeName());
        assertNull(mosonDanube.get("flowsInto"));

        DomainFinalization.apply(model, ProjectModelCompiler.compile(model), rivers, List.of(), null, null);

        assertEquals(Set.of("River"), mosonDanube.directClassNames());
        assertEquals("River", mosonDanube.typeKey());
        assertSame(mosonDanube, ((List<?>) leitha.get("flowsInto")).getFirst());
        assertNull(mosonDanube.get("flowsInto"), "typing an outlet does not start another downstream lookup");
        assertEquals(Set.of("BodyOfWater"), blackSea.directClassNames());
        assertSame(blackSea, ((List<?>) danube.get("flowsInto")).getFirst());
    }

    @Test void severnMouthIsAddedAtSaveAndTheEstuaryOutletStaysReviewOnly() throws Exception {
        var model = loadWithCountries("Q219");
        var storage = DomainStorage.in(directory);
        model.buildOperations(List.of(new BuildOperation(BuildOperation.Kind.SAVE_PROJECT_RESULT, "")));
        var severn = item("Q19682", "River Severn", "River");
        var estuary = item("Q12068771", "Severn Estuary", "BodyOfWater");
        var channel = item("Q188203", "Bristol Channel", "BodyOfWater");
        estuary.infoboxEvidence(null, true, true);
        channel.infoboxEvidence(null, true, true);
        estuary.enwikiTitle("Severn Estuary");
        channel.enwikiTitle("Bristol Channel");
        severn.put("flowsInto", List.of(channel));
        var mouth = new WikipediaFragment("Severn Estuary", List.of(
                new WikipediaArticle.ArticleLink("Severn Estuary", "Severn Estuary", 0, 14)), List.of());
        severn.infoboxEvidence(InfoboxParameters.fromEnglishWikipediaStructured(
                "Infobox river", Map.of(), Map.of("Mouth", mouth), "River Severn", "1391198772"),
                true, true);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(severn, estuary, channel), List.of(), null, model),
                null, List.of()), storage).write();
        var report = ProjectBuild.run(model, storage, new QueryContext(), null);
        assertEquals(ProjectBuild.State.CURRENT, report.outcome(), report::toString);
        var reopened = DomainCatalog.openProject(storage.snapshotFile(model.name()),
                storage.modelFile(model.name()), storage);
        var savedRiver = (WikidataDynamicObject) reopened.memberRoots().stream()
                .filter(row -> row.getIdentifier().equals(severn.qid())).findFirst().orElseThrow();
        var savedEstuary = (WikidataDynamicObject) reopened.memberRoots().stream()
                .filter(row -> row.getIdentifier().equals(estuary.qid())).findFirst().orElseThrow();
        assertEquals("Q12068771", ((Viewable) ((List<?>) savedRiver.get("mouth")).getFirst()).getIdentifier());
        assertEquals("Q188203", ((Viewable) ((List<?>) savedRiver.get("flowsInto")).getFirst()).getIdentifier());
        assertNull(savedEstuary.get("opensInto"));
        var field = model.findClass("BodyOfWater").fields().stream()
                .filter(value -> value.name().equals("opensInto")).findFirst().orElseThrow();
        var recipe = FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertEquals("flowing into the", WikipediaDatasourceProvider.introductionLinkAfter(recipe));
    }

    @Test void reopeningDanubeShowsTheCitedNavigableBankLengthsAsCountryLinks() throws Exception {
        var storage = DomainStorage.in(directory);
        var snapshot = storage.snapshotFile("Geography");
        var model = storage.modelFile("Geography");
        var countriesModel = storage.modelFile("Countries");
        Files.createDirectories(model.toPath().getParent());
        Files.createDirectories(countriesModel.toPath().getParent());
        Files.copy(STORAGE.modelFile("Geography").toPath(), model.toPath());
        Files.copy(STORAGE.modelFile("Countries").toPath(), countriesModel.toPath());
        DatasourceModelFixture.copyTo(storage);
        var sidecar = ManualCuration.fileForSnapshot(snapshot);
        Files.copy(ManualCuration.fileForSnapshot(STORAGE.snapshotFile("Geography")).toPath(),
                sidecar.toPath());

        var danube = item("Q1653", "Danube", "River");
        var countryClass = new DomainReference("Countries", "Country");
        var countryNames = Map.of("Q183", "Germany", "Q40", "Austria", "Q214", "Slovakia", "Q28", "Hungary",
                "Q224", "Croatia", "Q403", "Serbia", "Q219", "Bulgaria", "Q218", "Romania", "Q217", "Moldova",
                "Q212", "Ukraine");
        danube.put("countries", countryNames.entrySet().stream()
                .map(country -> WikidataDynamicObject.domainReference(country.getKey(), country.getValue(), countryClass))
                .toList());
        var otherRiver = item("Q659817", "Leitha", "River");
        new WikidataDynamicObjectJsonStore().save(List.of(danube, otherRiver), snapshot);

        var reopened = DomainCatalog.openProject(snapshot, model, storage);
        var card = (WikidataDynamicObject) reopened.memberRoots().stream()
                .filter(item -> item.getIdentifier().equals(danube.qid())).findFirst().orElseThrow();
        var rows = ((List<?>) card.get("navigableBankLengthsByCountry")).stream()
                .map(WikidataDynamicObject.class::cast).toList();
        assertEquals(10, rows.size());
        assertFalse(reopened.servedTypes().contains("RiverBankLengths"));
        for (var row : rows) {
            var link = (WikidataDynamicObject) row.get("country");
            assertEquals(row.getDisplayName(), countryNames.get(link.qid()));
            assertEquals(Optional.of(countryClass), DomainReference.targetOf(link));
            var sources = (List<?>) FieldSet.of(row).read(InstanceSources.FIELD);
            var source = (InstanceSources.Entry) sources.getFirst();
            assertEquals("Danube Commission", source.provenance());
            var sourceFields = FieldSet.of(source);
            var citation = (LinkedTextSequence) sourceFields.read(sourceFields.displayField().name());
            assertEquals(List.of("https://www.danubecommission.org/uploads/doc/2025/Stat_2022/en_stat_2022.pdf#page=7"),
                    citation.urls());
        }
        var hungary = rows.stream().filter(row -> row.getDisplayName().equals("Hungary")).findFirst().orElseThrow();
        assertEquals("275 km", FieldSet.of(hungary).read("leftBank").toString());
        assertEquals("378 km", FieldSet.of(hungary).read("rightBank").toString());
        var context = new RenderContext();
        context.setSchemas(reopened::fieldSchema);
        var renderer = context.executor();
        var root = renderer.level(card, ViewDefaults.newView(context.shape(card)));
        var collection = root.plan().body().stream()
                .filter(field -> field.name().equals("navigableBankLengthsByCountry")).findFirst().orElseThrow();
        var path = RenderSink.Occurrence.root().field(collection.name(), collection.label()).member(0);
        var member = renderer.member(collection, hungary, path, Set.of(card));
        assertTrue(member.object().hasBody(), "the bank row must have a disclosure for its details");
        var fields = member.object().plan().body().stream().collect(Collectors.toMap(
                field -> field.name(), field -> renderer.field(field, member.object().fields().read(field.name()),
                        path.field(field.name(), field.label()), Set.of(card, hungary), false)));
        assertEquals("275 km", fields.get("leftBank").value().toString());
        assertEquals("378 km", fields.get("rightBank").value().toString());
        assertEquals(RenderExecutor.Kind.NAVIGATION, fields.get("country").kind());
        assertEquals("Q28", ((Viewable) fields.get("country").value()).getIdentifier());
        var moldova = rows.stream().filter(row -> row.getDisplayName().equals("Moldova")).findFirst().orElseThrow();
        assertEquals("0.34 km", FieldSet.of(moldova).read("leftBank").toString());
        assertNull(FieldSet.of(moldova).read("rightBank"));

        var projectModel = load();
        SwingUtilities.invokeAndWait(() -> {
            var viewer = new QueryObjectResultPanel();
            ProjectInstancesPresentation.showSaved(viewer, projectModel, reopened, List.of());
            var cardContext = viewer.activeRenderContext();
            cardContext.setRootsStartFolded(false);
            var danubeCard = new Card(card, null, cardContext, false);
            JComponent bankLengths = cardField(danubeCard, "navigableBankLengthsByCountry");
            assertNotNull(bankLengths);
            var header = (CollectionHeader) bankLengths.getComponent(0);
            var chart = (JComponent) bankLengths.getComponent(1);
            assertEquals("collection.comparisonChart", chart.getName());
            String description = chart.getAccessibleContext().getAccessibleDescription();
            assertTrue(description.contains("Both axes run from 0 to 1,000 km."));
            assertTrue(description.contains("Hungary, left 275 km, right 378 km"));
            assertTrue(description.contains("Moldova, left 0.34 km, right no value reported"));

            header.dispatchEvent(new MouseEvent(header, MouseEvent.MOUSE_CLICKED, 1, 0,
                    5, 5, 1, false, MouseEvent.BUTTON1));
            assertSame(chart, bankLengths.getComponent(1));
            assertEquals(4, bankLengths.getComponentCount(),
                    "the original members open below the chart alongside the field's window action");

            var view = ViewDefaults.newView(cardContext.shape(card));
            view.getFields().remove("navigableBankLengthsByCountry");
            assertNull(cardField(new Card(card, view, cardContext, false), "navigableBankLengthsByCountry"));
            assertNull(cardField(new Card(otherRiver, null, cardContext, false), "navigableBankLengthsByCountry"));
        });
    }

    private static JComponent cardField(Card card, String name) {
        return Arrays.stream(card.getComponents()).filter(JComponent.class::isInstance)
                .map(JComponent.class::cast)
                .filter(row -> name.equals(row.getClientProperty(FieldProperties.FIELD_NAME_PROPERTY)))
                .findFirst().orElse(null);
    }

    @Test void riversLinkToSavedCountryCardsAndCanFlowIntoRiversOrSeas() throws Exception {
        var model = loadWithCountries("Q28", "Q219");
        var tisza = item("Q131572", "Tisza", "River");
        var danube = item("Q1653", "Danube", "River");
        var blackSea = new WikidataDynamicObject("Q166", "Black Sea");
        var hungary = new WikidataDynamicObject("Q28", "Hungary");
        tisza.put("flowsInto", List.of(danube));
        danube.put("flowsInto", List.of(blackSea));
        danube.put("countries", List.of(hungary, new WikidataDynamicObject("Q403", "Serbia")));
        danube.put("length", "2850");
        var rivers = List.of(tisza, danube);
        var api = new FakeWikidataApiClient()
                .entity("Q166", "Black Sea",
                        Map.of("P17", List.of("Q219"), "P31", List.of("Q1973404")))
                .entity("Q219", "Bulgaria")
                .entity("Q1973404", "adjacent sea");
        SemanticConvergence.apply(model, rivers, api, null, List.of(), null);
        FinalLabelHydration.apply(rivers, api, null, null);
        EntityFieldTypeConstraints.apply(model, rivers, null);
        EntityFieldTypeConstraints.applyLinkPopulationBounds(model, rivers);

        assertSame(danube, ((List<?>) tisza.get("flowsInto")).getFirst());
        assertEquals("River", danube.typeName());
        assertEquals("BodyOfWater", blackSea.typeName());
        assertSame(blackSea, ((List<?>) danube.get("flowsInto")).getFirst());
        var riverCountries = (List<?>) danube.get("countries");
        assertEquals(1, riverCountries.size(), "Wikidata links must respect the same population as Wikipedia links");
        var country = (WikidataDynamicObject) riverCountries.getFirst();
        assertEquals("Q28", country.getIdentifier());
        assertEquals(Optional.of(new DomainReference("Countries", "Country")), DomainReference.targetOf(country));

        var storage = DomainStorage.in(directory);
        var snapshot = storage.snapshotFile("Geography");
        var savedModel = storage.modelFile("Geography");
        var store = new WikidataDynamicObjectJsonStore();
        store.save(ConstructInventory.of(model).memberRoots(WikidataObjectGraph.reachable(rivers)),
                snapshot);
        var reopened = DomainCatalog.openProject(snapshot, savedModel, storage);
        assertTrue(reopened.servedTypes().contains("BodyOfWater"));
        var reopenedDanube = (WikidataDynamicObject) reopened.memberRoots().stream()
                .filter(river -> river.getIdentifier().equals("Q1653")).findFirst().orElseThrow();
        var reopenedTisza = (WikidataDynamicObject) reopened.memberRoots().stream()
                .filter(river -> river.getIdentifier().equals(tisza.qid())).findFirst().orElseThrow();
        assertSame(reopenedDanube, ((List<?>) reopenedTisza.get("flowsInto")).getFirst());
        var outlet = (WikidataDynamicObject) ((List<?>) reopenedDanube.get("flowsInto")).getFirst();
        assertEquals("Q166", outlet.qid());
        assertEquals("Black Sea", outlet.getDisplayName());
        assertEquals("BodyOfWater", outlet.typeName());
        assertTrue(reopened.memberRoots().stream().anyMatch(member -> member == outlet));
        var webOutlet = ViewableJson.of(reopenedDanube).fields().stream()
                .filter(field -> field.name().equals("flowsInto")).findFirst().orElseThrow().ref();
        assertEquals("Q166", webOutlet.id());
        assertEquals("BodyOfWater", webOutlet.type());
        var coastalCountry = (WikidataDynamicObject) ((List<?>) outlet.get("countries")).getFirst();
        assertEquals("Q219", coastalCountry.getIdentifier());
        assertEquals(Optional.of(new DomainReference("Countries", "Country")),
                DomainReference.targetOf(coastalCountry));
        assertEquals(List.of("adjacent sea"), ValueText.identity(FieldSet.of(outlet).read("waterBodyType")));
        assertEquals("2850", reopenedDanube.get("length"));
        Object length = FieldSet.of(reopenedDanube).read("length");
        assertEquals("2850 km", length.toString());
        assertEquals(2850d, NumericValues.parse(length).orElseThrow());
    }

    @Test void riverLengthIsANumericWikidataValueInKilometres() throws Exception {
        var model = load();
        var length = model.findClass("River").fields().stream()
                .filter(field -> field.name().equals("length")).findFirst().orElseThrow();
        assertEquals("P2043", length.mapping().propertyPid());
        assertEquals(FieldType.NUMBER, length.type());
        assertEquals(FieldCardinality.SINGLE, length.cardinality());
        assertEquals("km", length.unit());
        assertTrue(RuleTreeCompiler.compileClass(model.findClass("River"), model)
                .includedFields().stream().anyMatch(field -> field.propertyPid().equals("P2043")));
    }

    private static GeneratedProjectModel load() throws Exception {
        return new GeneratedProjectModelStore().load(STORAGE.modelFile("Geography"));
    }

    private static WikidataDynamicObject item(String id, String label, String type) {
        var item = new WikidataDynamicObject(id, label);
        item.type(type);
        return item;
    }
}
