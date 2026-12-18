package domain.datasource;

import domain.datasource.api.SourceBinding;

/** The label the installed operation gives its configured review recipe. */
public final class EvidenceRecipes {
    private EvidenceRecipes() { }

    public static String describe(SourceBinding binding) {
        if (binding == null) return "Incomplete evidence recipe";
        try {
            return binding.resolve(Datasources.standard()).summary(binding);
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            return binding.recipe().providerId() + " — " + binding.recipe().operationId();
        }
    }
}
