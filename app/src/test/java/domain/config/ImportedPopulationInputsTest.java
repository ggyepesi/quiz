package domain.config;

import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.schema.FieldType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImportedPopulationInputsTest {

    @Test void onlyAPopulationReferencedByALocalConstructCrossesTheImportBoundary() {
        GeneratedProjectModel history = new GeneratedProjectModel();
        history.name("History");
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        StatementClassSource source = new StatementClassSource();
        source.propertyPid("P39");
        source.objectBound(EntityBound.vocabulary("PositionsWithHolders"));
        holding.statementSource(source);
        history.rootClass(holding);

        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.importedFrom("Historical Positions");
        history.addClass(position);

        PopulationSelection all = population(
                "AllPositions", "Position", "Q1", "Q2", "Q3");
        all.importedFrom("Historical Positions");
        history.addSelection(all);
        PopulationSelection selected = population(
                "PositionsWithHolders", "Position", "Q2", "Q4");
        selected.importedFrom("Historical Positions");
        history.addSelection(selected);

        ImportedPopulationInputs inputs = ImportedPopulationInputs.of(history);

        assertEquals(List.of("Q2", "Q4"), inputs.qidsFor("Position"));
        assertEquals(List.of("PositionsWithHolders"),
                inputs.selectionNamesFor("Position"));
    }

    @Test void anImportedPopulationBesideAClassIsNotImplicitlyConsumed() {
        GeneratedProjectModel history = new GeneratedProjectModel();
        history.name("History");
        history.rootClass(new GeneratedClassModel("Person"));
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.importedFrom("Historical Positions");
        history.addClass(position);
        PopulationSelection population = population(
                "PositionsWithHolders", "Position", "Q2", "Q4");
        population.importedFrom("Historical Positions");
        history.addSelection(population);

        assertTrue(ImportedPopulationInputs.of(history).qidsFor("Position").isEmpty());
    }

    @Test void aLocalSubclassCanConsumeAPopulationThroughItsOwnField() {
        var project = new GeneratedProjectModel();
        var person = project.getOrCreateClass("Person");
        person.importedFrom("People");
        var positions = project.getOrCreateClass("Position");
        positions.importedFrom("Historical Positions");
        var used = population("PublishedPositions", "Position", "Q2");
        used.importedFrom("Historical Positions");
        used.publishInstances(true);
        project.addSelection(used);
        var unused = population("OtherPositions", "Position", "Q3");
        unused.importedFrom("Historical Positions");
        project.addSelection(unused);

        person.addField("modelPositions", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(unused.name());
        var holder = project.getOrCreateClass("PositionHolder");
        holder.baseClassName(person.className());
        holder.addField("positions", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName(used.name());

        var inputs = ImportedPopulationInputs.of(project.copy());
        assertEquals(List.of("Q2"), inputs.qidsFor("Position"));
        assertEquals(List.of(used.name()), inputs.selectionNamesFor("Position"));
    }

    @Test void severalReferencedPopulationsOfOneClassContributeTheirUnion() {
        GeneratedProjectModel history = new GeneratedProjectModel();
        history.name("History");
        GeneratedClassModel firstConsumer = new GeneratedClassModel("FirstHolding");
        firstConsumer.membership(EntityBound.vocabulary("FirstPositions"));
        history.rootClass(firstConsumer);
        GeneratedClassModel secondConsumer = new GeneratedClassModel("SecondHolding");
        secondConsumer.membership(EntityBound.vocabulary("SecondPositions"));
        history.addClass(secondConsumer);
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.importedFrom("Historical Positions");
        history.addClass(position);
        PopulationSelection first = population(
                "FirstPositions", "Position", "Q1", "Q2");
        first.importedFrom("Historical Positions");
        history.addSelection(first);
        PopulationSelection second = population(
                "SecondPositions", "Position", "Q2", "Q3");
        second.importedFrom("Historical Positions");
        history.addSelection(second);

        assertEquals(List.of("Q1", "Q2", "Q3"),
                ImportedPopulationInputs.of(history).qidsFor("Position"));
    }

    @Test void aPopulationBoundingAGraphExpansionCrossesTheImportBoundary() {
        GeneratedProjectModel history = new GeneratedProjectModel();
        history.rootClass(new GeneratedClassModel("Person"));
        GeneratedClassModel position = new GeneratedClassModel("Position");
        position.importedFrom("Historical Positions");
        history.addClass(position);
        PopulationSelection population = population(
                "PositionsWithHolders", "Position", "Q2", "Q4");
        population.importedFrom("Historical Positions");
        history.addSelection(population);
        GeneratedClassModel graph = new GeneratedClassModel("PositionExpansion");
        graph.graphSource(new GraphClassSource(
                new GraphDiscoveryConfiguration.StartNode("Position",
                        GraphDiscoveryConfiguration.NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(
                        new GraphRelation("wikidata", "P39"),
                        GraphTraversalDirection.OUTGOING,
                        GraphDiscoveryConfiguration.NodeUse.CLASS_POPULATION,
                        "Position", null, List.of(),
                        GraphDiscoveryConfiguration.PopulationOperation.ADD, false,
                        "PositionsWithHolders"))));
        history.addClass(graph);

        assertEquals(List.of("Q2", "Q4"),
                ImportedPopulationInputs.of(history).qidsFor("Position"));
    }

    private static PopulationSelection population(
            String name, String className, String... qids) {
        PopulationSelection population = new PopulationSelection(name);
        population.className(className);
        population.instanceQids(List.of(qids));
        return population;
    }
}
