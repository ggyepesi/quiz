package domain.config;

import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A group template's records are rebuilt from the template on load and on every template edit,
 * and only the template is written. A configuration writer that reached the records through
 * findClass therefore lost its edit on Save without a word (TransformApp's rule promotion did).
 * Save now refuses such a change and names the template; ordinary saves never trip it.
 */
class GroupTemplateRecordsSaveTest {
    private static final String RECORDS = "EgyptianDeityGroup";

    @TempDir Path temp;

    @Test void aChangeMadeDirectlyToATemplatesRecordsIsRefusedAndNothingIsWritten() throws Exception {
        var file = temp.resolve("groups.model.json").toFile();
        var store = new GeneratedProjectModelStore();
        store.save(model(), file);
        byte[] before = Files.readAllBytes(file.toPath());
        var loaded = store.load(file);

        var members = loaded.findClass(RECORDS).fields().getFirst();
        FieldSourceBindings.put(members, new SourceBinding(SourceBindingTarget.fieldValue(RECORDS,
                members.name(), SourceBindingSlot.CANDIDATE_EVIDENCE), new SourceRecipe("wikipedia",
                "infobox-row-links", Map.of("property", "Rendered.Members"))));

        var refused = assertThrows(IOException.class, () -> store.save(loaded, file));
        assertEquals("Changes to the groups from the group template “Groups of Egyptian deities” would be "
                + "lost, because those groups are defined by the template. Make the change in the group "
                + "template, then save.", refused.getMessage());
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
    }

    @Test void unchangedRecordsAndTemplateEditsSaveRepeatedly() throws Exception {
        var file = temp.resolve("groups.model.json").toFile();
        var store = new GeneratedProjectModelStore();
        var model = model();
        store.save(model, file);
        store.save(model, file);
        var loaded = store.load(file);
        store.save(loaded, file);

        var template = loaded.groupTemplates().getFirst();
        loaded.putGroupTemplate(new GroupTemplate(template.id(), "Egyptian deity groups", template.sourceClassId(),
                "", "", "", false, List.of(), template.memberClassId(), template.memberClassName(), "", "", "",
                template.acquisition()));
        store.save(loaded, file);
        assertEquals("Egyptian deity groups", store.load(file).groupTemplates().getFirst().name());
    }

    private static GeneratedProjectModel model() {
        var model = new GeneratedProjectModel();
        var deity = new GeneratedClassModel("EgyptianDeity");
        model.rootClass(deity);
        model.putGroupTemplate(new GroupTemplate("decl:template", "Groups of Egyptian deities",
                "decl:group-records", "", "", "", false, List.of(), deity.declarationId(), deity.className(),
                "", "", "", new GroupTemplate.Acquisition(RECORDS, new SourceRecipe("wikipedia",
                        "category-members", Map.of("category", "Category:Groups of Egyptian deities")),
                        null, List.of(), false)));
        return model;
    }
}
