package domain.config;

/**
 * Names an existing population lookup. Starting instances bind a related-object
 * field's input, and membership types bind a class population's input.
 */
public record PopulationRecipe(String name, Input input) {
    public enum Input { STARTING_INSTANCE, WIKIDATA_TYPE }

    public PopulationRecipe {
        name = name == null ? "" : name.strip();
        if (name.isEmpty()) throw new IllegalArgumentException("Enter a recipe name.");
        if (input == null) throw new IllegalArgumentException("Choose the recipe input.");
    }
}
