package domain.config;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The population node used to ask only whether a class had a catalogue population recipe,
 * so a subclass by condition, every class filled by being
 * referenced, and a class populated from a Wikipedia category were offered
 * "+ Configure population source" as if nothing were set. Blank means unset, and nothing
 * else: the node reads the same membership decision generation uses.
 */
class ClassConfigurationProjectionTest {

    @Test void aConfiguredPopulationIsNeverOfferedAsAnEmptySlot() throws Exception {
        GeneratedProjectModel norse = load("norsemythology");
        var conditioned = new GeneratedClassModel("ConditionedPlace");
        conditioned.baseClassName("NorseLocation");
        conditioned.subclassCondition(SubclassCondition.propertyValue("P361", "Q1798538"));
        norse.addClass(conditioned);
        assertPopulation(norse, conditioned.className(), ConfigurationNode.Kind.STORED_CONFIGURATION,
                "Population: Subclass by condition");
        assertPopulation(norse, "NorseLiteraryWork", ConfigurationNode.Kind.STORED_CONFIGURATION,
                "Population: Seeded");
        assertPopulation(norse, "MythologicalEntity", ConfigurationNode.Kind.STORED_CONFIGURATION,
                "Population: Referenced only");

        assertPopulation(categoryPopulated(), "DeityGroup", ConfigurationNode.Kind.STORED_CONFIGURATION,
                "Population: Wikipedia — Find instances in a category");
    }

    @Test void aClassPopulationShowsTheRegisteredSourcesDescription() throws Exception {
        var project = categoryPopulated();
        var clazz = project.findClass("DeityGroup");
        var population = section(ClassConfigurationProjection.project(project, clazz, clazz.classKind()),
                ClassConfigurationProjection.PRODUCTION);
        var source = population.children().stream().filter(node -> node.bindingSite() != null)
                .findFirst().orElseThrow();
        assertEquals(List.of("Runs during: Generate", "May change: decides which instances exist"),
                source.children().stream().map(ConfigurationNode::caption).filter(caption ->
                        caption.startsWith("Runs during:") || caption.startsWith("May change:")).toList());
    }

    @Test void aClassWithNoPopulationOffersTheSlot() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel lonely = new GeneratedClassModel("Lonely");
        project.rootClass(lonely);
        assertPopulation(project, "Lonely", ConfigurationNode.Kind.AVAILABLE_SLOT,
                "+ Configure population source");
    }

    @Test void optionalSectionsWithNothingSetAreAddSlots() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel lonely = new GeneratedClassModel("Lonely");
        project.rootClass(lonely);
        ConfigurationNode root = ClassConfigurationProjection.project(
                project, lonely, ClassKind.SOURCE);
        assertEquals(ConfigurationNode.Kind.AVAILABLE_SLOT,
                section(root, ClassConfigurationProjection.REPRESENTATION).kind());
        assertEquals(ConfigurationNode.Kind.AVAILABLE_SLOT,
                section(root, ClassConfigurationProjection.SOURCE_LINKS).kind());
    }

    private static void assertPopulation(GeneratedProjectModel project, String className,
            ConfigurationNode.Kind kind, String caption) {
        GeneratedClassModel clazz = project.findClass(className);
        ConfigurationNode population = section(ClassConfigurationProjection.project(
                project, clazz, clazz.classKind()), ClassConfigurationProjection.PRODUCTION);
        assertEquals(caption, population.caption(), className);
        assertEquals(kind, population.kind(), className);
    }

    private static ConfigurationNode section(ConfigurationNode root, String detailKey) {
        return root.children().stream().filter(node -> node.detailKey().equals(detailKey))
                .findFirst().orElseThrow(() -> new AssertionError("no " + detailKey));
    }

    /** A class whose members are the articles of a Wikipedia category. */
    private static GeneratedProjectModel categoryPopulated() {
        var project = new GeneratedProjectModel();
        var groups = new GeneratedClassModel("DeityGroup");
        var category = new domain.datasource.api.SourceRecipe("wikipedia", "category-members",
                java.util.Map.of("category", "Category:Groups of Egyptian deities"));
        groups.populationSource(category);
        groups.sourceBindings().add(new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.classPopulation(groups.className()), category));
        ClassSourceBindings.synchronize(groups);
        project.rootClass(groups);
        return project;
    }

    private static GeneratedProjectModel load(String name) throws Exception {
        return new GeneratedProjectModelStore().load(
                new File("../data/wikidata/" + name + "/" + name + ".model.json"));
    }
}
