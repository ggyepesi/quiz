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

    /** The named lookup expressed as the ordinary membership rule used for acquisition. */
    static EntityBound acquisitionMembership(GeneratedProjectModel project, GeneratedClassModel caller) {
        SourceRecipe recipe = caller.declaredPopulationSource();
        var lookup = WikidataTypeLookup.of(project, recipe);
        return lookup == null ? null : lookup.membership(recipe);
    }

    /** The caller's field with its method's relationship resolved for acquisition. */
    static GeneratedFieldModel acquisitionField(GeneratedProjectModel project, GeneratedFieldModel field) {
        var lookup = RelatedObjectLookup.of(project, field);
        return lookup == null ? field : lookup.acquisitionField(field);
    }

    static void validateIdentity(String id, String name) {
        if (id == null || !id.startsWith(ID_PREFIX) || id.length() == ID_PREFIX.length()) {
            throw new IllegalArgumentException("A configured lookup needs a declaration ID.");
        }
        if (name.isBlank()) throw new IllegalArgumentException("Enter a lookup name.");
    }
}
