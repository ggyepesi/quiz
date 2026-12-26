package domain.config;

import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.SourceRecipe;
import domain.datasource.wikidata.WikidataDatasourceProvider;

/** A Wikidata method declared in a model and registered in that model's datasource catalogue. */
public sealed interface ConfiguredLookup extends DatasourceOperation permits RelatedObjectLookup, WikidataTypeLookup {
    String ID_PREFIX = "lookup:";

    static boolean namesLookup(SourceRecipe recipe) {
        return recipe != null && WikidataDatasourceProvider.ID.equals(recipe.providerId())
                && recipe.operationId().startsWith(ID_PREFIX);
    }

    static void validateIdentity(String id, String name) {
        if (id == null || !id.startsWith(ID_PREFIX) || id.length() == ID_PREFIX.length()) {
            throw new IllegalArgumentException("A configured lookup needs a declaration ID.");
        }
        if (name.isBlank()) throw new IllegalArgumentException("Enter a lookup name.");
    }
}
