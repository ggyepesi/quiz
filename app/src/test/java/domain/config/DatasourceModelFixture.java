package domain.config;

import dataset.DomainStorage;
import domain.datasource.Datasources;
import domain.datasource.api.SourceRecipe;
import domain.datasource.schema.FieldType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DatasourceModelFixture {
    private DatasourceModelFixture() { }

    public static GeneratedFieldModel addMap(GeneratedProjectModel project, GeneratedClassModel owner,
            SourceRecipe recipe) {
        var field = owner.addField("openMap", FieldType.MAP_VIEW, FieldCardinality.SINGLE);
        field.mapping().productionKind(FieldProductionKind.ON_DEMAND);
        field.sourceBindings().add(OnDemandFields.bind(project, owner, field, recipe, Datasources.standard()));
        return field;
    }

    /** Include the model dependency when reopening a shipped map-enabled configuration in isolation. */
    public static void copyTo(DomainStorage storage) throws IOException {
        var repo = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var target = storage.modelFile("Datasources").toPath();
        Files.createDirectories(target.getParent());
        Files.copy(repo.modelFile("Datasources").toPath(), target);
    }
}
