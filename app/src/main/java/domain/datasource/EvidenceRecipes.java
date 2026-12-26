package domain.datasource;

import domain.datasource.api.SourceBinding;
import domain.datasource.api.DatasourceOperation;

import java.util.function.Function;

/** The label the installed operation gives its configured review recipe. */
public final class EvidenceRecipes {
    private EvidenceRecipes() { }

    public static String describe(SourceBinding binding) {
        return describe(binding, source -> source.resolve(Datasources.standard()));
    }

    public static String describe(SourceBinding binding, Function<SourceBinding, DatasourceOperation> resolve) {
        if (binding == null) return "Incomplete evidence recipe";
        try {
            return resolve.apply(binding).summary(binding);
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            return binding.recipe().providerId() + " — " + binding.recipe().operationId();
        }
    }
}
