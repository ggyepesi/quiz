package objectview.viewconfig;

import objectview.field.RecordTypes;

import org.junit.jupiter.api.Test;
import domain.provenance.InstanceSources;
import domain.transform.DynamicViewable;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tree-mode {@link ViewConfigEditor} serialization ({@code buildTreeConfig}) and
 * row-source switching. Covers three fixed defects:
 * <ol>
 *   <li>tree serialization dropped a reference's explicit / nested-editor config;</li>
 *   <li>an EXPLICIT EMPTY nested config was rewritten to an all-fields config;</li>
 *   <li>switching the row source left {@code treeMode} + the columns stale.</li>
 * </ol>
 * The dynamic sample gives a real nested reference (nomination.category) with its own
 * child fields, so the tree recurses and round-trips.
 */
class ViewConfigEditorTreeConfigTest {
    static {
        // The fixture records' types, declared as a producer declares them (#363).
        RecordTypes.declare("Category", RecordTypes.number("year"), RecordTypes.value("winner"));
        RecordTypes.declare("Nomination", RecordTypes.number("year"),
                RecordTypes.record("category", "Category"), RecordTypes.text("note"));
        RecordTypes.declare("Motivation", RecordTypes.text("action"));
        RecordTypes.declare("Laureate", RecordTypes.value("portrait"));
        RecordTypes.declare("LaureatesWithMotivation",
                RecordTypes.records("laureates", "Laureate"),
                RecordTypes.record("motivation", "Motivation"));
        RecordTypes.declare("NobelPrize",
                RecordTypes.records("laureatesWithMotivation", "LaureatesWithMotivation"));
    }



    /** nomination → category(reference) with year + winner child fields. */
    private static DynamicViewable nominationSample() {
        DynamicViewable category = new DynamicViewable("Q1", "Best Picture");
        category.type("Category");
        category.put("year", 1995);
        category.put("winner", true);

        DynamicViewable nomination = new DynamicViewable("N1", "A Nomination");
        nomination.type("Nomination");
        nomination.put("category", category);
        return nomination;
    }

    private static ViewConfig topConfig() {
        ViewConfig config = new ViewConfig();
        config.setCls(DynamicViewable.class);
        config.setAllFields(false);
        return config;
    }

    private static ViewConfig nestedConfig() {
        ViewConfig cfg = new ViewConfig();
        cfg.setCls(DynamicViewable.class);
        cfg.setAllFields(false);
        return cfg;
    }

    // Bug 2: a checked reference whose nested config is EXPLICITLY EMPTY must survive
    // the round-trip as empty — not be reinflated to an all-fields config.
    @Test void explicitEmptyNestedConfigStaysEmpty() {
        ViewConfig config = topConfig();
        config.addField("category", nestedConfig());   // present but empty (allFields=false)

        ViewConfig result =
                new ViewConfigEditor(config, nominationSample()).getConfig();

        ViewConfig category = result.getFieldConfig("category");
        assertNotNull(category, "category should be present");
        assertFalse(category.isAllFields(),
                "an explicit empty nested config must not become all-fields");
        assertTrue(category.getFields().isEmpty(),
                "an explicit empty nested config must stay empty, was " + category.getFields().keySet());
    }

    // Bug 1: a saved nested SUBSET (only some child fields) must round-trip exactly —
    // the selected child kept, the unselected child dropped.
    @Test void savedNestedSubsetRoundTrips() {
        ViewConfig config = topConfig();
        ViewConfig category = nestedConfig();
        category.addField("year", ViewConfig.leaf());   // year only, not winner
        config.addField("category", category);

        ViewConfig result =
                new ViewConfigEditor(config, nominationSample()).getConfig();

        ViewConfig resultCategory = result.getFieldConfig("category");
        assertNotNull(resultCategory);
        assertTrue(resultCategory.getFields().containsKey("year"),
                "selected nested field must be kept");
        assertFalse(resultCategory.getFields().containsKey("winner"),
                "unselected nested field must not appear");
    }

    /** allFields applies at this level; it must not silently turn a referenced
     * object's display into a selected child field. */
    @Test void referenceSelectionDoesNotImplicitlySelectDisplay() {
        ViewConfig config = ViewConfig.of(DynamicViewable.class);

        ViewConfig result = new ViewConfigEditor(
                config, true, nominationSample()).getConfig();

        ViewConfig category = result.getFieldConfig("category");
        assertNotNull(category);
        assertEquals(Set.of(), category.getFields().keySet(),
                "nested fields are selected only when the user checks them");
    }

    /** A scalar reference is one terminal value. Its standard display projection
     * supplies the link caption, but the editor offers no misleading child rows. */
    @Test void checkingAReferenceSelectsItsCaptionWithoutExposingChildren() throws Exception {
        for (boolean nameOnly : new boolean[] {true, false}) {
            DynamicViewable nomination = nominationSample();
            nomination.put("note", "x");
            ViewConfig config = new ViewConfig();
            config.setAllFields(false);
            config.addField("note", ViewConfig.leaf());
            ViewConfigEditor editor = new ViewConfigEditor(config, nameOnly, nomination);
            String display = objectview.field.ViewableContractFieldSet.DISPLAY_KEY;

            assertFalse(hasRow(editor, "category." + display));
            check(editor, "category");

            ViewConfig category = editor.getConfig().getFieldConfig("category");
            assertFalse(hasRow(editor, "category." + display));
            assertFalse(hasRow(editor, "category.year"));
            assertFalse(hasRow(editor, "category.winner"));
            assertFalse(category.isAllFields());
            assertEquals(Set.of(display), category.getFields().keySet());
        }
    }

    private static java.util.List<?> rowStates(ViewConfigEditor editor, String field)
            throws Exception {
        var rows = ViewConfigEditor.class.getDeclaredField(field);
        rows.setAccessible(true);
        return (java.util.List<?>) rows.get(editor);
    }

    private static FieldRow rowOf(Object state) throws Exception {
        var row = state.getClass().getDeclaredField("row");
        row.setAccessible(true);
        return (FieldRow) row.get(state);
    }

    private static boolean hasRow(ViewConfigEditor editor, String dotted) throws Exception {
        for (Object state : rowStates(editor, "allRows")) {
            if (rowOf(state).path().dotted().equals(dotted)) return true;
        }
        return false;
    }

    private static int rowDepth(ViewConfigEditor editor, String dotted) throws Exception {
        for (Object state : rowStates(editor, "allRows")) {
            FieldRow row = rowOf(state);
            if (row.path().dotted().equals(dotted)) return row.depth();
        }
        throw new AssertionError("no row " + dotted + "; rows=" + rowPaths(editor));
    }

    /** Checks a visible row through the table, as a click on its box does. */
    private static void check(ViewConfigEditor editor, String dotted) throws Exception {
        var tableField = ViewConfigEditor.class.getDeclaredField("table");
        tableField.setAccessible(true);
        javax.swing.JTable table = (javax.swing.JTable) tableField.get(editor);
        java.util.List<?> visible = rowStates(editor, "rows");
        for (int row = 0; row < visible.size(); row++) {
            if (!rowOf(visible.get(row)).path().dotted().equals(dotted)) continue;
            for (int col = 0; col < table.getModel().getColumnCount(); col++) {
                if (table.getModel().getColumnClass(col) == Boolean.class) {
                    table.getModel().setValueAt(Boolean.TRUE, row, col);
                    return;
                }
            }
        }
        throw new AssertionError("no visible row " + dotted);
    }

    // Bug 1 (metadata): reference-level metadata (thumb / answerType / display flags)
    // must survive even when the reference also has checked children.
    @Test void nestedMetadataSurvivesWhenChildrenExist() {
        ViewConfig config = topConfig();
        ViewConfig category = nestedConfig();
        category.setThumb(true);                          // metadata on the reference
        category.addField("year", ViewConfig.leaf());     // AND a checked child
        config.addField("category", category);

        ViewConfig result =
                new ViewConfigEditor(config, nominationSample()).getConfig();

        ViewConfig resultCategory = result.getFieldConfig("category");
        assertNotNull(resultCategory);
        assertTrue(resultCategory.getFields().containsKey("year"),
                "the checked child must be kept");
        assertTrue(resultCategory.isThumb(),
                "reference-level metadata must survive alongside children");
    }

    // Bug 2 (minor fields): switching in a new config must refresh the "All minor
    // fields" state, not leave it seeded from the config present at construction.
    @Test void switchRefreshesAllMinorFieldsFromNewConfig() {
        ViewConfigEditor editor =
                new ViewConfigEditor(topConfig(), (objectview.Viewable) null);  // all-minor off
        assertFalse(Boolean.TRUE.equals(editor.getConfig().minorFieldsVisible()));

        ViewConfig withMinor = topConfig();
        withMinor.setAllMinorFields(true);
        editor.setConfigRows(withMinor, null, null, Set.of());

        // The editor emits literal configs (directive 25): "all minor fields" arrives as
        // ticks plus the minor-fields switch, which is the state that must refresh.
        assertTrue(Boolean.TRUE.equals(editor.getConfig().minorFieldsVisible()),
                "the all-minor-fields state must refresh from the switched-in config");
    }

    // Bug 2 (visibility): the "All minor fields" bar must appear / disappear as a
    // switch changes whether it applies (a dynamic sample has no minor-fields notion).
    @Test void minorFieldsBarVisibilityFollowsSource() {
        // dynamic sample -> minor-fields bar not applicable -> hidden
        ViewConfigEditor editor = new ViewConfigEditor(topConfig(), nominationSample());
        assertFalse(editor.minorFieldsBarVisible(),
                "a dynamic sample has no minor-fields bar");

        // switch to a reflected (null) sample -> bar applies -> visible
        editor.setConfigRows(topConfig(), null, null, Set.of());
        assertTrue(editor.minorFieldsBarVisible(),
                "the bar must appear once the source makes it applicable");
    }

    // Bug 3: an editor created as a flat path table must switch cleanly to tree mode
    // (and rebuild its columns/model) when handed config rows.
    @Test void switchingRowSourceEntersTreeMode() {
        ViewConfigEditor editor =
                new ViewConfigEditor(FieldTableContributor.DEFAULT);   // path (flat) source
        assertFalse(editor.inTreeMode(), "a path source is flat");

        ViewConfig config = topConfig();
        config.addField("category", nestedConfig());   // category checked
        editor.setConfigRows(config, nominationSample(), null, Set.of());

        assertTrue(editor.inTreeMode(),
                "switching to a config source must enter tree mode");
        // Proves the model rebuilt as a tree (nested reference enumerated + serialized),
        // not a stale flat table.
        assertNotNull(editor.getConfig().getFieldConfig("category"),
                "the checked reference must serialize after the row-source switch");
    }

    @Test void dynamicCollectionsRecurseWhileScalarReferencesStayTerminal()
            throws Exception {
        DynamicViewable motivation = new DynamicViewable("M1", "Motivation");
        motivation.type("Motivation");
        motivation.put("action", "for discovering...");

        DynamicViewable laureate = new DynamicViewable("L1", "Laureate");
        laureate.type("Laureate");
        laureate.put("portrait", "portrait.jpg");

        DynamicViewable wrapper =
                new DynamicViewable("W1", "Laureates with motivation");
        wrapper.type("LaureatesWithMotivation");
        wrapper.put("laureates", List.of(laureate));
        wrapper.put("motivation", motivation);

        DynamicViewable prize = new DynamicViewable("P1", "Nobel Prize");
        prize.type("NobelPrize");
        prize.put("laureatesWithMotivation", List.of(wrapper));

        ViewConfigEditor editor = new ViewConfigEditor(topConfig(), prize);

        objectview.field.FieldPath motivationPath = objectview.field.FieldPath.parse(
                "laureatesWithMotivation.motivation");
        editor.setSelectedPath(motivationPath);
        assertEquals(motivationPath, editor.selectedPath(),
                "the scalar reference itself is selectable");
        assertFalse(hasRow(editor,
                        "laureatesWithMotivation.motivation.action"),
                "a scalar reference has no nested-field disclosure");

        objectview.field.FieldPath laureatePath =
                objectview.field.FieldPath.parse(
                        "laureatesWithMotivation.laureates.portrait");
        editor.setSelectedPath(laureatePath);
        assertEquals(laureatePath, editor.selectedPath(),
                "Laureate fields must be discovered recursively");
    }

    @Test void sourcesExposeTheirLinkedCaptionToFieldConfigurations()
            throws Exception {
        var entity = new domain.runtime.WikidataDynamicObject(
                "Q42", "Douglas Adams");
        objectview.Viewable source = (objectview.Viewable) ((java.util.List<?>)
                objectview.field.FieldSet.of(entity).read(InstanceSources.FIELD)).getFirst();
        var directRows = ConfigFieldRowSource.INSTANCE.rows(new FieldRowContext(
                ViewConfig.of(source.getClass()), source, false, false,
                java.util.Set.of(), null));
        assertTrue(directRows.stream().anyMatch(row -> "caption".equals(row.configName())),
                () -> "the source itself must publish the link row; rows=" + directRows);
        ViewConfig config = ViewConfig.of(entity.getClass());
        config.setAllFields(false);
        ViewConfigEditor editor = new ViewConfigEditor(config, entity);
        editor.setConnectedFieldSelection(true);
        objectview.field.FieldPath qidLink = objectview.field.FieldPath.parse(
                InstanceSources.FIELD + ".caption");

        editor.setSelectedPath(qidLink);

        assertTrue(hasRow(editor, qidLink.dotted()), () ->
                "the provenance collection's QID link is a real selectable value; rows="
                        + rowPaths(editor));
        assertEquals(qidLink, editor.selectedPath());
    }

    @Test void configuredSourcesAndDomainFieldsArePeerRows() throws Exception {
        var model = new domain.config.GeneratedProjectModel();
        var deity = new domain.config.GeneratedClassModel("EgyptianDeity");
        deity.addField("summary", domain.datasource.schema.FieldType.STRING,
                domain.config.FieldCardinality.SINGLE);
        domain.config.ClassSourceBindings.wikipediaArticle(deity, true);
        model.rootClass(deity);
        var amun = new domain.runtime.WikidataDynamicObject("Q1268", "Amun");
        amun.type("EgyptianDeity");
        amun.put("summary", "creator god");
        amun.enwikiTitle("Amun");
        var compiledDomain = domain.compile.transform.ProductCompiler.compile(
                model, new java.util.ArrayList<>(List.of(amun)));

        ViewConfigEditor editor = new ViewConfigEditor(
                topConfig(), compiledDomain.configSample("EgyptianDeity"));
        editor.setConnectedFieldSelection(true);
        editor.setFieldTypes(compiledDomain.fieldTypes("EgyptianDeity"));

        assertAll(() -> assertEquals(0, rowDepth(editor, InstanceSources.FIELD)),
                () -> assertFalse(hasRow(editor, "wikidataSource")),
                () -> assertFalse(hasRow(editor, "wikipediaSource")),
                () -> assertEquals(0, rowDepth(editor, "summary")));
        objectview.field.FieldPath caption = objectview.field.FieldPath.parse(InstanceSources.FIELD + ".caption");
        editor.setSelectedPath(caption);
        assertEquals(caption, editor.selectedPath());
    }

    @Test void schemaBackedReferenceCycleCanBeConfiguredToAnyManualDepth()
            throws Exception {
        var amun = new domain.runtime.WikidataDynamicObject("Q1268", "Amun");
        amun.type("EgyptianDeity");
        amun.put("summary", "creator god");
        var khonsu = new domain.runtime.WikidataDynamicObject("Q1050", "Khonsu");
        khonsu.type("EgyptianDeity");
        khonsu.put("summary", "moon god");
        amun.put("child", List.of(khonsu));
        khonsu.put("child", List.of(amun));
        var domain = new domain.runtime.SnapshotDomain(
                new java.util.ArrayList<>(List.of(amun, khonsu)));

        ViewConfig config = topConfig();
        ViewConfigEditor editor = new ViewConfigEditor(
                config, domain.representativeSample("EgyptianDeity"));
        editor.setConnectedFieldSelection(true);
        editor.setInheritsRecursion(true);
        editor.setFieldTypes(domain.fieldTypes("EgyptianDeity"));
        objectview.field.FieldPath selected = objectview.field.FieldPath.parse(
                "child.child.child.summary");

        editor.setSelectedPath(selected);

        assertTrue(hasRow(editor, selected.dotted()), () ->
                "each manual disclosure must materialize one more schema level; rows="
                        + rowPaths(editor));
        assertEquals(selected, editor.selectedPath());
    }

    private static java.util.List<String> rowPaths(ViewConfigEditor editor) {
        try {
            java.util.List<String> result = new java.util.ArrayList<>();
            for (Object state : rowStates(editor, "allRows")) {
                result.add(rowOf(state).path().dotted());
            }
            return result;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

}
