package domain.config;

import dataset.DomainStorage;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An import is a live reference, not a copy taken once. What the importing project sees
 * is whatever the model says at the moment it is resolved, which is why these tests
 * mutate the model between two resolutions rather than comparing stored bytes.
 */
class ModelImportResolverTest {

    @Test void newAndReopenedProjectsUseTheInstalledCatalogueEvenWhenNamedDatasources(@TempDir Path temp)
            throws Exception {
        var storage = DomainStorage.in(temp.toFile());
        var store = new GeneratedProjectModelStore();
        DatasourceModelFixture.copyTo(storage);
        var catalogueFile = storage.modelFile(DatasourceClass.SYSTEM_MODEL);
        var catalogue = store.load(catalogueFile);
        var naturalEarth = catalogue.findDatasourceClass("NaturalEarth");
        assertFalse(naturalEarth.isImported());
        var renamed = new DatasourceClass("InstalledMaps", naturalEarth.providerId(), naturalEarth.methodIds(),
                "", naturalEarth.instanceFieldIds(), false, naturalEarth.geometryLayers());
        catalogue.replaceDatasourceClass(naturalEarth, renamed);
        store.save(catalogue, catalogueFile);
        assertTrue(store.load(catalogueFile).datasourceClasses().stream().noneMatch(DatasourceClass::isImported));

        var fresh = store.constellationDemo(storage);
        assertEquals("InstalledMaps", fresh.datasourceMethod("natural-earth", "country").owner().name());
        fresh.name(DatasourceClass.SYSTEM_MODEL);
        var otherFile = temp.resolve("other/other.model.json").toFile();
        store.save(fresh, otherFile);
        var reopened = store.load(otherFile);
        assertEquals("InstalledMaps", reopened.datasourceMethod("natural-earth", "country").owner().name());
        assertEquals(naturalEarth.geometryLayers().get("waterBody"),
                reopened.datasourceMethod("natural-earth", "waterBody").geometryLayers());
        assertTrue(reopened.findDatasourceClass("InstalledMaps").isSystem());
    }

    private static GeneratedProjectModel model(String name) {
        GeneratedProjectModel model = new GeneratedProjectModel();
        model.name(name);
        model.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        GeneratedClassModel person = new GeneratedClassModel("Person");
        person.membership(EntityBound.relation("P31", List.of("Q5"), false));
        person.addField("birthName", FieldType.STRING, FieldCardinality.SINGLE);
        model.addClass(person);
        return model;
    }

    private static GeneratedProjectModel domainImporting(String modelName, String... classes) {
        GeneratedProjectModel domain = new GeneratedProjectModel();
        domain.name("Nobel");
        domain.rootClass(new GeneratedClassModel("Prize"));
        domain.addImport(new ModelImport(modelName, List.of(classes)));
        return domain;
    }

    private static ModelImportResolver.Repository repository(GeneratedProjectModel... models) {
        Map<String, GeneratedProjectModel> byName = new HashMap<>();
        for (GeneratedProjectModel model : models) {
            byName.put(model.name().toLowerCase(java.util.Locale.ROOT), model);
        }
        return name -> {
            GeneratedProjectModel found =
                    byName.get(name.toLowerCase(java.util.Locale.ROOT));
            if (found == null) throw new IllegalStateException("Saved model not found: " + name);
            return found;
        };
    }

    /** The whole point: the model moves and every importer moves with it. */
    @Test void whatTheImporterSeesIsWhateverTheModelSaysNow() {
        GeneratedProjectModel people = model("People");
        GeneratedProjectModel domain = domainImporting("People", "Person");

        GeneratedProjectModel before =
                ModelImportResolver.resolve(domain, repository(people));
        assertEquals(1, before.findClass("Person").fields().size());

        people.findClass("Person").addField(
                "deathDate", FieldType.STRING, FieldCardinality.SINGLE);

        GeneratedProjectModel after =
                ModelImportResolver.resolve(domain, repository(people));

        assertEquals(2, after.findClass("Person").fields().size(),
                "a field added to the model reaches the importer with nothing re-imported");
        assertEquals("deathDate", after.findClass("Person").fields().get(1).name());
    }

    /**
     * Only the importer knows about the import; a model is not asked to track who uses
     * it. So a class removed from a model is discovered when an importer next resolves,
     * and this records that it fails legibly — not what the eventual answer should be.
     */
    @Test void aClassRemovedFromTheModelStopsResolving() {
        GeneratedProjectModel people = model("People");
        GeneratedProjectModel domain = domainImporting("People", "Person");
        assertNotNull(ModelImportResolver.resolve(domain, repository(people))
                .findClass("Person"));

        people.removeClass(people.findClass("Person"));

        // What SHOULD happen when a model drops a class its importers still name is
        // deliberately undecided. This pins only that the failure is legible and of the
        // type the loader turns into an IOException, rather than a stack trace escaping
        // load().
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ModelImportResolver.resolve(domain, repository(people)));
        assertTrue(failure.getMessage().contains("People.Person"), failure.getMessage());
    }

    @Test void theAuthoredProjectIsNeverMutatedByResolving() {
        GeneratedProjectModel people = model("People");
        GeneratedProjectModel domain = domainImporting("People", "Person");

        ModelImportResolver.resolve(domain, repository(people));

        assertNull(domain.findClass("Person"),
                "resolution yields an effective model and leaves the authored one alone");
        assertEquals(1, domain.imports().size());
    }

    @Test void aProjectWithoutImportsResolvesToItself() {
        GeneratedProjectModel domain = new GeneratedProjectModel();
        domain.name("Nobel");
        domain.rootClass(new GeneratedClassModel("Prize"));

        GeneratedProjectModel resolved = ModelImportResolver.resolve(domain, null);

        assertNotNull(resolved.findClass("Prize"));
        assertTrue(resolved.imports().isEmpty());
    }

    @Test void aMissingModelIsReportedByName() {
        GeneratedProjectModel domain = domainImporting("People", "Person");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ModelImportResolver.resolve(domain, repository()));

        assertTrue(failure.getMessage().contains("People"), failure.getMessage());
    }

    @Test void aDomainCannotBeImportedFrom() {
        GeneratedProjectModel notAModel = model("People");
        notAModel.projectKind(GeneratedProjectModel.ProjectKind.DOMAIN);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ModelImportResolver.resolve(
                        domainImporting("People", "Person"), repository(notAModel)));

        assertTrue(failure.getMessage().contains("not a model"), failure.getMessage());
    }

    /** A file that no longer holds the model an import names is a mismatch, not a rename. */
    @Test void aResolvedFileMustBeTheModelTheImportNames() {
        GeneratedProjectModel renamed = model("People");
        renamed.name("Humans");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ModelImportResolver.resolve(domainImporting("People", "Person"),
                        name -> renamed));

        assertTrue(failure.getMessage().contains("Humans"), failure.getMessage());
    }

    @Test void aCycleIsRefusedRatherThanFollowedForever() {
        GeneratedProjectModel people = model("People");
        GeneratedProjectModel places = new GeneratedProjectModel();
        places.name("Places");
        places.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        GeneratedClassModel place = new GeneratedClassModel("Place");
        place.membership(EntityBound.relation("P31", List.of("Q2221906"), false));
        places.addClass(place);

        places.addImport(new ModelImport("People", List.of("Person")));
        people.addImport(new ModelImport("Places", List.of("Place")));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> ModelImportResolver.resolve(
                        domainImporting("People", "Person"), repository(people, places)));

        assertTrue(failure.getMessage().toLowerCase(java.util.Locale.ROOT)
                .contains("cyclic"), failure.getMessage());
    }

    @Test void aModelCanPublishALocalSubclassOfAnImportedClass() {
        GeneratedProjectModel people = model("People");
        people.addEntityKindRule(new EntityKindRule("Person", List.of("Q5")));

        GeneratedProjectModel history = new GeneratedProjectModel();
        history.name("HistoryPeople");
        history.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        history.addImport(new ModelImport("People", List.of("Person")));
        GeneratedClassModel historical = new GeneratedClassModel("HistoricalPerson");
        historical.baseClassName("Person");
        historical.addField("offices", FieldType.STRING, FieldCardinality.COLLECTION);
        history.addClass(historical);

        GeneratedProjectModel effectiveHistory = ModelImportResolver.resolve(
                history, repository(people, history));
        assertEquals(List.of("birthName", "offices"), effectiveHistory
                .findClass("HistoricalPerson").effectiveFields(effectiveHistory)
                .stream().map(GeneratedFieldModel::name).toList());
        assertEquals("Person", MembershipPattern.kindRule(
                effectiveHistory.findClass("HistoricalPerson"), effectiveHistory).className());

        GeneratedProjectModel domain = domainImporting(
                "HistoryPeople", "HistoricalPerson");
        GeneratedProjectModel resolved = ModelImportResolver.resolve(
                domain, repository(people, history));

        assertNotNull(resolved.findClass("HistoricalPerson"));
        assertNotNull(resolved.findClass("Person"));
        assertEquals("HistoryPeople",
                resolved.findClass("HistoricalPerson").importedFrom());
        assertEquals("People", resolved.findClass("Person").importedFrom());
        assertEquals(List.of("birthName", "offices"), resolved
                .findClass("HistoricalPerson").effectiveFields(resolved)
                .stream().map(GeneratedFieldModel::name).toList());
    }

    /**
     * Rename propagation runs inside the model that owns a selection; an importer is
     * another file. What still finds the population there is its declaration id, so
     * every importer reference to it — a statement bound, a graph's start and a graph
     * node's admission boundary — must be kept by id and resolve after the rename.
     */
    @Test void aPopulationRenamedInItsModelStillAnswersEveryImporterReference() {
        GeneratedProjectModel positions = new GeneratedProjectModel();
        positions.name("Historical Positions");
        positions.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        positions.rootClass(new GeneratedClassModel("Position"));
        PopulationSelection held = new PopulationSelection("Held");
        held.className("Position");
        held.instanceQids(List.of("Q1"));
        positions.addSelection(held);
        positions.ensureDeclarationIdentities();
        String heldId = held.declarationId();

        GeneratedProjectModel history = new GeneratedProjectModel();
        history.name("History");
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        StatementClassSource statement = new StatementClassSource();
        statement.propertyPid("P39");
        statement.objectBound(EntityBound.vocabulary("Held", heldId));
        holding.statementSource(statement);
        history.rootClass(holding);
        GeneratedClassModel graph = new GeneratedClassModel("Boundary");
        graph.classKind(ClassKind.GRAPH);
        graph.graphSource(new GraphClassSource(
                new domain.datasource.graph.GraphDiscoveryConfiguration.StartNode(
                        "", "Held", domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse
                                .INTERMEDIATE_ONLY, heldId),
                List.of(new domain.datasource.graph.GraphDiscoveryConfiguration.NextNode(
                        new domain.datasource.graph.GraphRelation("wikidata", "P279"),
                        domain.datasource.graph.GraphTraversalDirection.OUTGOING,
                        domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", null, List.of(),
                        domain.datasource.graph.GraphDiscoveryConfiguration.PopulationOperation.ADD,
                        false, "Held", heldId))));
        history.addClass(graph);
        history.addImport(new ModelImport("Historical Positions", List.of("Position")));

        assertTrue(positions.renameSelection("Held", "HeldPositions"));
        GeneratedProjectModel effective =
                ModelImportResolver.resolve(history, repository(positions));

        assertEquals("HeldPositions", effective.findClass("OfficeHolding")
                .statementSource().valueSelectionName());
        var boundary = effective.findClass("Boundary").graphSource();
        assertEquals("HeldPositions", boundary.startNode().populationSelection());
        assertEquals("HeldPositions",
                boundary.nextNodes().getFirst().admissionPopulationSelection());
        assertEquals(List.of(), GeneratedProjectModelValidator.validate(effective).problems()
                .stream().map(Object::toString).filter(p -> p.contains("Held")).toList());
        assertEquals(List.of("Q1"), ImportedPopulationInputs.of(effective).qidsFor("Position"));
    }

    /**
     * Datasource classes are system classes (#159): every project has the Datasources
     * model's declarations without an import entry, read-only. A project's own declaration of
     * the same provider wins, and the Datasources model is not given copies of itself.
     */
    @Test void everyProjectHasTheSystemDatasourceClassesWithoutImportingThem() {
        var system = new GeneratedProjectModel();
        system.name(DatasourceClass.SYSTEM_MODEL);
        system.projectKind(GeneratedProjectModel.ProjectKind.MODEL);
        system.replaceDatasourceClass(null, new DatasourceClass("NaturalEarth", "natural-earth", List.of("country")));
        system.replaceDatasourceClass(null, new DatasourceClass("OpenMap", "OpenMap", List.of("constellation")));
        var project = new GeneratedProjectModel();
        project.name("Countries");
        project.replaceDatasourceClass(null, new DatasourceClass("LocalSky", "OpenMap", List.of("constellation")));

        var effective = ModelImportResolver.resolve(project, name -> { throw new AssertionError(name); }, system);

        assertTrue(effective.imports().isEmpty());
        var naturalEarth = effective.findDatasourceClass("NaturalEarth");
        assertTrue(naturalEarth.isSystem());
        assertEquals(List.of("country"), naturalEarth.methodIds());
        assertNull(effective.findDatasourceClass("OpenMap"), "the project's own OpenMap declaration wins");
        assertFalse(effective.findDatasourceClass("LocalSky").isImported());
        assertTrue(effective.withoutResolvedImports().datasourceClasses().stream().noneMatch(DatasourceClass::isSystem),
                "system classes are never saved into the project");
        assertEquals(List.of("NaturalEarth", "OpenMap"), ModelImportResolver.resolve(system, null, system)
                .datasourceClasses().stream().map(DatasourceClass::name).toList());
        assertTrue(ModelImportResolver.resolve(system, null, system).datasourceClasses().stream()
                .noneMatch(DatasourceClass::isImported));
    }
}
