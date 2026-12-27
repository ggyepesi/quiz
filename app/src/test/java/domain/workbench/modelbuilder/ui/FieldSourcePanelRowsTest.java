package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.FieldReadingMenus;
import domain.workbench.ui.SourceChoicePicker;
import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleTextProjection;

import org.junit.jupiter.api.Test;
import domain.config.AdditionalRelation;
import domain.config.DomainReference;
import domain.config.FieldCardinality;
import domain.config.LinkPopulationBound;
import domain.config.PopulationSelection;
import domain.config.RuleDirection;
import domain.config.RelatedRankCriterion;
import domain.config.FieldProductionKind;
import domain.config.FieldSourceType;
import domain.config.FieldSourceMapping.StartingSubject;
import domain.datasource.schema.FieldType;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceRecipe;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.StatementClassSource;
import domain.config.StatementFieldSemantics;
import domain.config.OwnedFieldSource;
import domain.config.RelatedObjectLookup;

import javax.swing.JComponent;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a reader is shown when configuring one field.
 *
 * <p>A row that cannot apply to the field being configured is not shown at all. This is
 * the test the panel could not have while rows were built from string literals: nothing
 * held the label, so nothing could be hidden and there was no visible set to assert.
 */
class FieldSourcePanelRowsTest {

    @Test void theAllowedWikidataValuesAreVisibleAndEditedOnlyOnApply() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/countries/countries.model.json"));
        var field = model.findClass("Region").fields().stream()
                .filter(candidate -> candidate.name().equals("territorialStatus")).findFirst().orElseThrow();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.setProjectModel(model);
            panel.edit(field);
            var values = named(panel, WikidataIdListEditor.class, "field.source.allowedWikidataValues");
            assertTrue(values.isVisible());
            assertEquals(List.of("Q15239622"), values.shownIds());
            assertFalse(panel.hasUnappliedEdits());

            values.draftField().setText("Q43263");
            values.addButton().doClick();
            assertEquals(Set.of("Q15239622"), field.mapping().allowedQids());
            assertTrue(panel.hasUnappliedEdits());
            assertTrue(panel.applyUnappliedEdits());
            assertEquals(Set.of("Q15239622", "Q43263"), field.mapping().allowedQids());

            panel.edit(field);
            assertEquals(List.of("Q15239622", "Q43263"), values.shownIds());
            assertFalse(panel.hasUnappliedEdits());
        });
    }

    @Test void discoveryAddsTypesToTheRankedFieldDraftAndKeepsTheSavedOrderUntilApply() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/countries/countries.model.json"));
        var country = model.findClass("Country");
        var field = country.fields().stream().filter(value -> value.name().equals("largestSettlements"))
                .findFirst().orElseThrow();
        var original = List.copyOf(field.mapping().allowedTypeQids());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.setProjectModel(model);
            panel.edit(field);
            var target = panel.rankedTypeDraft();
            assertNotNull(target);
            assertEquals("Country → largestSettlements", target.fieldName());
            assertTrue(target.addTypes().test(List.of("Q532", "Q515", "Q5084")));
            assertEquals(original, List.copyOf(field.mapping().allowedTypeQids()));
            assertTrue(panel.hasUnappliedEdits());
            assertTrue(panel.applyUnappliedEdits());
            assertEquals(List.of("Q515", "Q3957", "Q486972", "Q532", "Q5084"),
                    List.copyOf(field.mapping().allowedTypeQids()));
            panel.edit(null);
            assertFalse(target.addTypes().test(List.of("Q1749")));
        });
    }

    @Test void relatedObjectsKeepEachStartingInstancesOwnTypesAfterReopen(@TempDir Path temp) throws Exception {
        var regions = field("regions", FieldType.ENTITY, FieldProductionKind.CHILD_OBJECTS, "Region");
        regions.cardinality(FieldCardinality.COLLECTION);
        regions.mapping().propertyPid("P150");
        regions.mapping().direction(domain.config.RuleDirection.ROOT_TO_ITEM);
        var german = new StartingSubject("Germany", List.of("Q1221156"));
        var italian = new StartingSubject("Italy", List.of("Q16110", "Q1710033"));
        regions.mapping().startingSubjects(Map.of("Q183", german));
        var project = projectContaining(regions, true);
        var italy = new domain.runtime.WikidataDynamicObject("Q38", "Italy");
        italy.type(project.rootClass().className());
        var germany = new domain.runtime.WikidataDynamicObject("Q183", "Germany");
        germany.type(project.rootClass().className());

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.sourceInstances(() -> List.of(italy, germany));
            panel.edit(regions);
            var subjects = named(panel, WikidataIdListEditor.class, "field.source.startingSubjects");
            var types = named(panel, WikidataIdListEditor.class, "field.source.relatedTypes");
            assertEquals(List.of("Q183"), subjects.shownIds());
            assertEquals(List.of("Q1221156"), types.shownIds());
            subjects.draftField().setText("Italy");
            assertTrue(subjects.addButton().isEnabled());
            subjects.addButton().doClick();
            assertEquals(List.of("Q183", "Q38"), subjects.shownIds());
            assertEquals("Q38", subjects.idList().getSelectedValue());
            assertEquals(List.of(), types.shownIds());
            types.draftField().setText("Q16110 Q1710033");
            types.addButton().doClick();
            subjects.idList().setSelectedValue("Q183", false);
            assertEquals(List.of("Q1221156"), types.shownIds());
            subjects.idList().setSelectedValue("Q38", false);
            assertEquals(List.of("Q16110", "Q1710033"), types.shownIds());
            assertTrue(panel.hasUnappliedEdits());
            panel.applyEdits();
            assertEquals(Map.of("Q183", german, "Q38", italian), regions.mapping().startingSubjects());
            assertTrue(regions.mapping().allowedTypeQids().isEmpty());

            subjects.draftField().setText("No matching country");
            subjects.addButton().doClick();
            assertTrue(components(subjects, JLabel.class).stream().anyMatch(label -> label.isVisible()
                    && label.getText().contains("No loaded instance matches")));
            assertEquals(List.of("Q183", "Q38"), subjects.shownIds());
            assertFalse(panel.hasUnappliedEdits());

            subjects.draftField().setText("Q29");
            subjects.addButton().doClick();
            assertEquals(List.of("Q183", "Q38", "Q29"), subjects.shownIds());
            panel.applyEdits();
            assertEquals(Map.of("Q183", german, "Q38", italian, "Q29", new StartingSubject("", List.of())),
                    regions.mapping().startingSubjects());
        });

        var file = temp.resolve("regions.model.json").toFile();
        var store = new GeneratedProjectModelStore();
        store.save(project, file);
        var reopened = store.load(file);
        assertEquals(Map.of("Q183", german, "Q38", italian, "Q29", new StartingSubject("", List.of())),
                reopened.rootClass().fields().getFirst().mapping().startingSubjects());
        assertFalse(reopened.findClass("Region").membership().bounded());
    }

    @Test void aSharedRegionsLookupCanBeReopenedAndUsedForAnotherCountry(@TempDir Path temp) throws Exception {
        var store = new GeneratedProjectModelStore();
        var original = store.load(Path.of("../data/wikidata/countries/countries.model.json").toFile());
        var originalCountry = original.findClass("Country");
        var originalRegions = originalCountry.fields().stream().filter(field -> field.name().equals("regions"))
                .findFirst().orElseThrow();
        var initialSubjects = new java.util.LinkedHashMap<>(originalRegions.mapping().startingSubjects());
        initialSubjects.remove("Q17");
        originalRegions.mapping().startingSubjects(initialSubjects);
        var before = Map.copyOf(initialSubjects);
        var signature = domain.build.DomainSave.signature(original);
        assertFalse(signature.isBlank());
        var lookup = RelatedObjectLookup.of(original, originalRegions);
        assertNotNull(lookup);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            var draft = original.copy();
            var regions = draft.findClass("Country").fields().stream()
                    .filter(field -> field.name().equals("regions")).findFirst().orElseThrow();
            regions.mapping().sourceType(FieldSourceType.SPARQL);
            regions.mapping().propertyPid("P150");
            FieldSourceBindings.synchronizeForSave(draft);
            panel.setProjectModel(draft);
            panel.edit(regions);
            var source = named(panel, JButton.class, "field.source.reads-from");
            var choice = components(source.getComponentPopupMenu(), javax.swing.JMenu.class).stream()
                    .filter(menu -> "RegionDiscovery".equals(menu.getText())).findFirst().orElseThrow().getItem(0);
            choice.doClick();
            assertNull(RelatedObjectLookup.of(draft, regions));
            assertTrue(panel.hasUnappliedEdits());
            assertTrue(panel.applyUnappliedEdits());
            assertEquals(lookup, RelatedObjectLookup.of(draft, regions));
            assertTrue(regions.mapping().propertyPid().isEmpty());
            assertEquals(before, regions.mapping().startingSubjects());
        });
        Path savedModels = Path.of("../data/wikidata");
        for (String dependency : List.of("languages", "geography", "datasources")) {
            Path relatedModel = Path.of(dependency, dependency + ".model.json");
            java.nio.file.Files.createDirectories(temp.resolve(dependency));
            java.nio.file.Files.copy(savedModels.resolve(relatedModel), temp.resolve(relatedModel));
        }
        var file = temp.resolve("countries/countries.model.json").toFile();
        store.save(original, file);
        var model = store.load(file);
        var country = model.findClass("Country");
        var regions = country.fields().stream().filter(field -> field.name().equals("regions")).findFirst().orElseThrow();
        assertEquals(lookup, RelatedObjectLookup.of(model, regions));
        assertEquals(signature, domain.build.DomainSave.signature(model));
        var rule = FieldSourcePanel.relatedPopulationRule(model, country.className(), regions.name());
        var requests = new ArrayList<String>();
        var fake = new wikidata.FakeWikidataSparqlClient() {
            @Override public List<wikidata.WikidataBinding> query(String sparql) {
                requests.add(sparql);
                if (requests.size() == 1) return List.of(
                        binding("value", "Q1490", "valueLabel", "Tokyo"),
                        binding("value", "Q122723", "valueLabel", "Kagawa"),
                        binding("value", "Q18883", "valueLabel", "Unclassified candidate"));
                return List.of(
                        binding("value", "Q1490", "type", "Q50337", "typeLabel", "Prefecture of Japan"),
                        binding("value", "Q1490", "type", "Q50337", "typeLabel", "Prefecture of Japan"),
                        binding("value", "Q122723", "type", "Q50337", "typeLabel", "Prefecture of Japan"),
                        binding("value", "Q1490", "type", "Q515", "typeLabel", "City"),
                        binding("value", "Q1", "type", "Q1", "typeLabel", "Outside the preview"));
            }
        };
        var context = wikidata.query.core.WikidataAccess.of(fake, null).bind();
        var result = new wikidata.explore.query.logical.PreviewRelatedPopulationTypesQuery(rule, "Q17", "Japan")
                .execute(context);
        assertEquals(2, requests.size());
        var candidates = requests.getFirst();
        assertTrue(candidates.contains("wd:Q17 p:P150"), candidates);
        assertTrue(candidates.contains("UNION") && candidates.contains("ps:P131"), candidates);
        assertTrue(candidates.contains("hint:Query hint:optimizer") &&
                candidates.indexOf("ps:P131 wd:Q17") < candidates.indexOf("?value p:P131"), candidates);
        assertTrue(candidates.contains("pq:P582") && candidates.contains("wdt:P576"), candidates);
        assertFalse(candidates.contains("VALUES ?allowedType"), candidates);
        assertTrue(requests.getLast().contains("?value wdt:P31 ?type"), requests.getLast());
        assertEquals(3, result.candidateCount());
        assertEquals(1, result.untypedCount());
        assertFalse(result.capped());
        assertEquals(List.of("Q50337", "Q515"), result.types().stream().map(type -> type.qid()).toList());
        assertEquals(2, result.types().getFirst().count());
        assertEquals(List.of("Kagawa", "Tokyo"), result.types().getFirst().examples().stream()
                .map(member -> member.label()).toList());
        assertEquals(before, regions.mapping().startingSubjects());

        var japan = new domain.runtime.WikidataDynamicObject("Q17", "Japan");
        japan.type(country.className());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var preview = new RelatedPopulationTypesPreview(result, false, ignored -> { });
            var view = components(preview, objectview.view.SearchableView.class).getFirst();
            try {
                var columns = view.table().columns().stream()
                        .map(objectview.field.ViewableFieldPaths.PathInfo::dotted).toList();
                assertTrue(columns.containsAll(List.of("Wikidata", "Candidates", "Examples")), columns.toString());
                var prefecture = (domain.transform.DynamicViewable) view.table().items().getFirst();
                assertEquals(2, prefecture.get("Candidates"));
                assertEquals("Kagawa, Tokyo", prefecture.get("Examples"));
                assertEquals("https://www.wikidata.org/wiki/Q50337",
                        view.renderContext().valueLink(prefecture.get("Wikidata")));
            } finally {
                view.dispose();
            }
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(model);
            panel.sourceInstances(() -> List.of(japan));
            panel.relatedPopulationPreviewRunner(new domain.workbench.execution.ui.SwingQueryRunner(context, null));
            panel.edit(regions);
            assertTrue(panel.selectConfigurationDetail(domain.config.FieldConfigurationProjection.PRIMARY));
            var button = named(panel, JButton.class, "field.source.previewRelatedTypes");
            assertTrue(button.isVisible() && button.isEnabled());
            assertEquals("Choose instance and preview types…", button.getText());
            assertTrue(panel.startingInstancePreviewChoices().stream()
                    .anyMatch(choice -> choice.label().equals("Japan") && choice.value().equals("Q17")));

            var limit = named(panel, JTextField.class, "field.source.relatedLimit");
            assertTrue(limit.isShowing() || limit.getParent().isVisible());
            assertEquals("200", limit.getText());
            limit.setText("25");
            panel.relatedRankingEditor().append(RelatedRankCriterion.typeOrder());
            var starting = components(panel, StartingInstancesEditor.class).getFirst();
            starting.addPreviewTypes("Q17", List.of(result.types().getFirst().qid()));
            assertEquals("Q17", starting.selectedSubject());
            assertEquals(before, regions.mapping().startingSubjects());
            assertTrue(panel.applyUnappliedEdits());
            var expected = new java.util.LinkedHashMap<>(before);
            expected.put("Q17", new StartingSubject("Japan", List.of("Q50337")));
            assertEquals(expected, regions.mapping().startingSubjects());
            assertEquals(25, regions.mapping().limit());
            assertEquals(List.of(RelatedRankCriterion.typeOrder()), regions.mapping().relatedRanking());
            assertEquals(lookup, RelatedObjectLookup.of(model, regions));
        });
    }

    private static wikidata.WikidataBinding binding(String... values) {
        var row = new java.util.LinkedHashMap<String, String>();
        for (int i = 0; i < values.length; i += 2) row.put(values[i], values[i + 1]);
        return new wikidata.WikidataBinding(row);
    }

    @Test void anAdditionalRelationshipCanBeSetReopenedAndRemoved(@TempDir Path temp) throws Exception {
        var regions = field("regions", FieldType.ENTITY, FieldProductionKind.CHILD_OBJECTS, "Region");
        regions.cardinality(FieldCardinality.COLLECTION);
        regions.mapping().propertyPid("P150");
        var project = projectContaining(regions, true);
        var reverse = new AdditionalRelation("P131", RuleDirection.ITEM_TO_ROOT, "P576");
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.edit(regions);
            var property = relationshipEditor(panel, "field.source.additionalRelation");
            property.draftField().setText("P131");
            property.setButton().doClick();
            named(panel, JComboBox.class, "field.source.additionalDirection")
                    .setSelectedItem(RuleDirection.ITEM_TO_ROOT);
            var absence = relationshipEditor(panel, "field.source.additionalAbsentProperty");
            absence.draftField().setText("P576");
            absence.setButton().doClick();
            assertTrue(panel.hasUnappliedEdits());
            panel.applyEdits();
            assertEquals(reverse, regions.mapping().additionalRelation());
        });

        var file = temp.resolve("regions.model.json").toFile();
        var store = new GeneratedProjectModelStore();
        store.save(project, file);
        var reopened = store.load(file);
        var reopenedField = reopened.rootClass().fields().getFirst();
        assertEquals(reverse, reopenedField.mapping().additionalRelation());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(reopened);
            panel.edit(reopenedField);
            var property = relationshipEditor(panel, "field.source.additionalRelation");
            assertEquals("P131", property.storage().getText());
            assertEquals(RuleDirection.ITEM_TO_ROOT,
                    named(panel, JComboBox.class, "field.source.additionalDirection").getSelectedItem());
            assertEquals("P576", relationshipEditor(panel, "field.source.additionalAbsentProperty").storage()
                    .getText());
            property.removeButton().doClick();
            panel.applyEdits();
        });
        store.save(reopened, file);
        assertEquals(null, store.load(file).rootClass().fields().getFirst().mapping().additionalRelation());
    }

    private static WikidataSingleIdEditor relationshipEditor(FieldSourcePanel panel, String name) {
        return components(panel, WikidataSingleIdEditor.class).stream()
                .filter(editor -> name.equals(editor.storage().getName())).findFirst().orElseThrow();
    }

    @Test void rankedRelatedObjectsExposeTheirLimitAndTypeFilters(@TempDir Path temp) throws Exception {
        var cities = field("cities", FieldType.ENTITY, FieldProductionKind.CHILD_OBJECTS, "City");
        cities.cardinality(FieldCardinality.COLLECTION);
        cities.mapping().propertyPid("P17");
        cities.mapping().allowedTypeQids().add("Q515");
        var project = projectContaining(cities, true);
        project.findClass("City").addField("population", FieldType.NUMBER, FieldCardinality.SINGLE)
                .mapping().propertyPid("P1082");
        project.findClass("City").addField("area", FieldType.NUMBER, FieldCardinality.SINGLE)
                .mapping().propertyPid("P2046");
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.edit(cities);
            named(panel, JTextField.class, "field.source.relatedLimit").setText("5");
            var ranking = panel.relatedRankingEditor();
            ranking.append(RelatedRankCriterion.typeOrder());
            ranking.append(RelatedRankCriterion.value("area", false));
            ranking.append(RelatedRankCriterion.value("population", true));
            components(ranking, JList.class).getFirst().setSelectedIndex(2);
            components(ranking, JButton.class).stream().filter(button -> "Up".equals(button.getText()))
                    .findFirst().orElseThrow().doClick();
            named(panel, JCheckBox.class, "field.source.includeRelatedSubclasses").doClick();
            var exclusions = named(panel, WikidataIdListEditor.class, "field.source.excludedRelatedTypes");
            exclusions.draftField().setText("Q1907114");
            exclusions.addButton().doClick();
            assertTrue(panel.hasUnappliedEdits());
            panel.applyEdits();
        });
        var store = new GeneratedProjectModelStore();
        var file = temp.resolve("cities.model.json").toFile();
        store.save(project, file);
        var reopened = store.load(file).rootClass().fields().getFirst();
        assertEquals(5, reopened.mapping().limit());
        assertEquals(List.of(RelatedRankCriterion.typeOrder(), RelatedRankCriterion.value("population", true),
                RelatedRankCriterion.value("area", false)), reopened.mapping().relatedRanking());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var editor = new FieldSourcePanel();
            editor.showLocalFieldEditor();
            editor.setProjectModel(project);
            editor.edit(cities);
            assertEquals(reopened.mapping().relatedRanking(), editor.relatedRankingEditor().chosen());
            assertFalse(editor.hasUnappliedEdits());
        });
        assertTrue(reopened.mapping().includeRelatedSubclasses());
        assertEquals(Set.of("Q1907114"), reopened.mapping().excludedTypeQids());
    }

    @Test void aSingleRelatedObjectCanBeRankedByTextAndResaved(@TempDir Path temp) throws Exception {
        var city = field("city", FieldType.ENTITY, FieldProductionKind.CHILD_OBJECTS, "City");
        city.mapping().propertyPid("P17");
        var project = projectContaining(city, true);
        var title = project.findClass("City").addField("shortTitle", FieldType.STRING, FieldCardinality.SINGLE);
        title.mapping().propertyPid("P1813");
        assertTrue(RelatedRankCriterion.canRankBy(title));
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.edit(city);
            panel.relatedRankingEditor().append(RelatedRankCriterion.value("shortTitle", false));
            panel.applyEdits();
        });
        var store = new GeneratedProjectModelStore();
        var file = temp.resolve("cities.model.json").toFile();
        store.save(project, file);
        var reopened = store.load(file);
        var field = reopened.rootClass().fields().getFirst();
        assertEquals(FieldCardinality.SINGLE, field.cardinality());
        assertEquals(List.of(RelatedRankCriterion.value("shortTitle", false)), field.mapping().relatedRanking());
        var compiled = domain.compile.ProjectModelCompiler.compile(reopened);
        var child = domain.compile.rule.RuleTreeCompiler.compileProject(compiled).edges().getFirst().childNode();
        var query = wikidata.query.template.rule.RuleNodeQueryBuilder.childQueryForParent(child, "Q28", child.limit());
        assertTrue(query.contains("ASC(?shortTitle_0)"), query);
        assertTrue(query.contains("LIMIT 1"), query);
    }

    @Test void anOwnedFieldCanConfigureTheSavedInverseThroughItsOwner() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/countries/countries.model.json"));
        var field = model.findClass("CountryGeography").fields().stream()
                .filter(value -> value.name().equals("otherBodiesOfWater")).findFirst().orElseThrow();

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(model);
            panel.edit(field);
            var inverse = named(panel, JComboBox.class, "field.source.inverseField");
            var exact = named(panel, JCheckBox.class, "field.source.exactInverseClass");
            assertEquals("countries", inverse.getSelectedItem());
            assertTrue(exact.isSelected());
            assertFalse(panel.hasUnappliedEdits());
            exact.doClick();
            assertTrue(panel.hasUnappliedEdits());
            assertTrue(panel.applyUnappliedEdits());
            assertFalse(field.mapping().exactInverseSourceClass());
        });
    }

    @Test void aCrossDomainFieldCanChooseAndReopenItsPublishedPopulation(@TempDir Path temp)
            throws Exception {
        var countries = new GeneratedProjectModel();
        countries.name("Countries");
        countries.rootClass(countries.getOrCreateClass("Country"));
        var selection = new PopulationSelection("All countries");
        selection.className("Country");
        selection.publishInstances(true);
        countries.addSelection(selection);
        var bound = new LinkPopulationBound(selection.declarationId(), selection.name());

        var reference = field("country", FieldType.ENTITY, FieldProductionKind.AUTO, "Countries:Country");
        var project = projectContaining(reference, false);
        project.name("Geography");
        DomainReference.resolve(project, name -> countries);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.edit(reference);
            var choice = named(panel, JComboBox.class, "field.linkPopulation");
            assertTrue(choice.isVisible());
            assertEquals(bound, choice.getItemAt(1));
            choice.setSelectedIndex(1);
            panel.applyEdits();
            assertEquals(bound, reference.linkPopulationBound());
        });

        var store = new GeneratedProjectModelStore();
        store.save(countries, temp.resolve("countries/countries.model.json").toFile());
        var modelFile = temp.resolve("geography/geography.model.json").toFile();
        store.save(project, modelFile);
        var reopened = store.load(modelFile);
        assertEquals(bound, reopened.rootClass().fields().getFirst().linkPopulationBound());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(reopened);
            panel.edit(reopened.rootClass().fields().getFirst());
            var choice = named(panel, JComboBox.class, "field.linkPopulation");
            assertEquals(bound, choice.getSelectedItem());
            choice.setSelectedIndex(0);
            panel.applyEdits();
            assertEquals(null, reopened.rootClass().fields().getFirst().linkPopulationBound());
        });
    }

    @Test void aCollectionChartUsesDeclaredFieldChoicesAndSurvivesReopening(@TempDir Path temp)
            throws Exception {
        var readings = field("readings", FieldType.ENTITY, FieldProductionKind.AUTO, "Reading");
        readings.cardinality(FieldCardinality.COLLECTION);
        var project = projectContaining(readings, true);
        var reading = project.findClass("Reading");
        reading.addField("station", FieldType.STRING, FieldCardinality.SINGLE);
        var baseline = reading.addField("baseline", FieldType.NUMBER, FieldCardinality.SINGLE);
        reading.addField("observed", FieldType.NUMBER, FieldCardinality.SINGLE);
        reading.addField("samples", FieldType.NUMBER, FieldCardinality.COLLECTION);
        var expected = new domain.config.CollectionChart("station", "baseline", "observed", "°C");

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.edit(readings);
            checkBox(panel, "Show comparison chart").doClick();
            var label = named(panel, JComboBox.class, "collectionChart.label");
            var left = named(panel, JComboBox.class, "collectionChart.left");
            var right = named(panel, JComboBox.class, "collectionChart.right");
            assertEquals(List.of("", "baseline", "observed"),
                    java.util.stream.IntStream.range(0, left.getItemCount()).mapToObj(left::getItemAt).toList());
            label.setSelectedItem("station");
            left.setSelectedItem("baseline");
            right.setSelectedItem("baseline");
            assertFalse(panel.applyUnappliedEdits());
            assertEquals(null, readings.collectionChart(), "invalid choices leave the field untouched");
            right.setSelectedItem("observed");
            named(panel, javax.swing.JTextField.class, "collectionChart.unit").setText("°C");
            assertTrue(panel.hasUnappliedEdits());
            assertTrue(panel.applyUnappliedEdits());
            assertEquals(expected, readings.collectionChart());
            assertTrue(domain.config.ConfigurationReferenceInventory.of(project)
                    .referencesToField(baseline).stream().anyMatch(reference ->
                            reference.relation() == domain.config.ConfigurationReferenceInventory.Relation.COLLECTION_CHART_FIELD));
        });

        var withoutChart = project.copy();
        withoutChart.rootClass().fields().getFirst().collectionChart(null);
        assertEquals(domain.build.DomainSave.signature(withoutChart), domain.build.DomainSave.signature(project));
        var store = new GeneratedProjectModelStore();
        var file = temp.resolve("study.model.json").toFile();
        store.save(project, file);
        var reopened = store.load(file);
        var saved = reopened.rootClass().fields().getFirst();
        assertEquals(expected, saved.collectionChart());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.setProjectModel(reopened);
            panel.edit(saved);
            assertTrue(checkBox(panel, "Show comparison chart").isSelected());
            assertEquals("observed", named(panel, JComboBox.class, "collectionChart.right").getSelectedItem());
            assertEquals("°C", named(panel, javax.swing.JTextField.class, "collectionChart.unit").getText());
        });
    }

    private static <T extends Component> T named(Container root, Class<T> type, String name) {
        return only(components(root, type).stream().filter(control -> name.equals(control.getName())).toList());
    }

    @Test void theGroupMembershipPolicyIsADraftUntilAppliedAndSurvivesSaveAndReopen(@TempDir Path temp)
            throws Exception {
        var members = field("members", FieldType.ENTITY, FieldProductionKind.AUTO, "Deity");
        members.cardinality(FieldCardinality.COLLECTION);
        var project = projectContaining(members, true);
        var owner = project.declaringClass(members);
        project.putGroupTemplate(new domain.config.GroupTemplate(owner.className() + " groups", owner, "", "members", ""));
        var ordinary = owner.addField("ordinary", FieldType.ENTITY, FieldCardinality.COLLECTION);
        ordinary.entityClassName("Deity");
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new FieldSourcePanel();
            panel.showLocalFieldEditor();
            panel.setProjectModel(project);
            panel.edit(ordinary);
            assertFalse(panel.corroboratedMembershipControl().isVisible());
            panel.edit(members);
            assertTrue(panel.corroboratedMembershipControl().isVisible());
            assertFalse(panel.corroboratedMembershipControl().isSelected());
            panel.corroboratedMembershipControl().doClick();
            assertFalse(members.corroboratedMembership(), "the checkbox changes only the draft");
            assertTrue(panel.hasUnappliedEdits());
            assertTrue(panel.appliedMembershipDescription().isEmpty());
            assertFalse(panel.applyUnappliedEdits(), "a policy without any declared source is not applied");
            assertFalse(members.corroboratedMembership());
            panel.addCandidateEvidenceRecipe("Loaded target instances linked from a rendered infobox row");
            panel.infoboxEvidenceKeyField().setText("Rendered.Members");
            panel.infoboxGroupList().doClick();
            button(panel, "Apply field source").doClick();
            assertTrue(members.corroboratedMembership());
            assertFalse(panel.hasUnappliedEdits());
            var expected = domain.config.CorroboratedMembershipInputs.effect(members).descriptionElements();
            for (var row : expected) assertTrue(panel.appliedMembershipDescription().contains(row.caption()));
            assertTrue(panel.appliedMembershipDescription().contains("retained Wikipedia infobox row “Members”"));
            assertTrue(panel.appliedMembershipDescription().contains("missing from the list"));
            assertTrue(panel.appliedMembershipDescription().contains("reuse a saved choice for the same evidence"));
            assertFalse(panel.appliedMembershipDescription().contains("Rendered.Members"));
        });
        var modelFile = temp.resolve("membership.model.json").toFile();
        var store = new GeneratedProjectModelStore();
        store.save(project, modelFile);
        var saved = store.load(modelFile);
        var savedMembers = saved.findClass(owner.className()).fields().getFirst();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var reopened = new FieldSourcePanel();
            reopened.setProjectModel(saved);
            reopened.edit(savedMembers);
            assertTrue(reopened.corroboratedMembershipControl().isSelected());
            assertTrue(reopened.appliedMembershipDescription().contains("may add or remove members"));
            assertTrue(reopened.appliedMembershipDescription().contains("asks for review"));
            reopened.corroboratedMembershipControl().doClick();
            button(reopened, "Apply field source").doClick();
            assertFalse(savedMembers.corroboratedMembership());
            assertTrue(reopened.appliedMembershipDescription().isEmpty());
        });
    }

    @Test void aReferenceCollectionCanPersistWikipediaIntroductionMentions() {
        GeneratedFieldModel characters = field("characters", FieldType.ENTITY,
                FieldProductionKind.AUTO, "Character");
        characters.cardinality(FieldCardinality.COLLECTION);
        GeneratedProjectModel project = projectContaining(characters, true);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(characters);

        JComboBox<?> candidates = comboContainingLabel(panel,
                "Loaded target instances mentioned in the introduction");
        assertTrue(candidates.isEnabled());
        selectLabel(candidates, "Loaded target instances mentioned in the introduction");
        panel.addCandidateEvidenceRecipe(
                "Loaded target instances mentioned in the introduction");
        button(panel, "Apply field source").doClick();

        domain.datasource.api.SourceBinding binding =
                domain.config.FieldSourceBindings.bindings(characters,
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertTrue(domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articleIntroductionMentions(binding));

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(characters);
        JComboBox<?> reopenedCandidates = comboContainingLabel(reopened,
                "Loaded target instances mentioned in the introduction");
        assertEquals(List.of("Introduction mentions"),
                reopened.candidateEvidenceRecipeDescriptions());
    }

    @Test void aReferenceCollectionCanPersistRenderedInfoboxLinkEvidence() {
        GeneratedFieldModel parents = field("parents", FieldType.ENTITY,
                FieldProductionKind.AUTO, "Deity");
        parents.cardinality(FieldCardinality.COLLECTION);
        GeneratedProjectModel project = projectContaining(parents, true);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(parents);

        JComboBox<?> candidates = comboContainingLabel(panel,
                "Loaded target instances linked from a rendered infobox row");
        selectLabel(candidates,
                "Loaded target instances linked from a rendered infobox row");
        panel.addCandidateEvidenceRecipe(
                "Loaded target instances linked from a rendered infobox row");
        panel.infoboxEvidenceKeyField().setText("Rendered.Parents");
        assertTrue(visibleRowLabels(panel).contains("Infobox value key:"));
        button(panel, "Apply field source").doClick();

        domain.datasource.api.SourceBinding binding =
                domain.config.FieldSourceBindings.bindings(parents,
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertEquals("Rendered.Parents",
                domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .infoboxRowLinks(binding));

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(parents);
        assertEquals(List.of("Infobox row links — Rendered.Parents"),
                reopened.candidateEvidenceRecipeDescriptions());
        assertEquals("Rendered.Parents",
                reopened.infoboxEvidenceKeyField().getText());
        reopened.selectConfigurationDetail(domain.config.FieldConfigurationProjection.EVIDENCE);
        reopened.infoboxBuildMode().setSelected(true);
        reopened.authoritativeInfoboxOwner().setText("Q42");
        assertTrue(visibleRowLabels(reopened).contains("Replace from row for owner QID:"));
        button(reopened, "Apply field source").doClick();
        panel.edit(parents);
        assertTrue(panel.infoboxBuildMode().isSelected());
        assertEquals("Q42", panel.authoritativeInfoboxOwner().getText());
        assertEquals(List.of("Infobox row links — Rendered.Parents"
                        + " — replace for Q42 during Build; add for other owners"),
                panel.candidateEvidenceRecipeDescriptions());
    }

    @Test void theBuildSentenceRecipeShowsAndKeepsItsOwnerAndExactLocation() {
        var members = field("members", FieldType.ENTITY, FieldProductionKind.AUTO, "Character");
        members.cardinality(FieldCardinality.COLLECTION);
        var project = projectContaining(members, true);
        var owner = project.classes().stream().filter(type -> type.fields().contains(members))
                .findFirst().orElseThrow();
        var target = SourceBindingTarget.fieldValue(owner.className(), members.name(),
                SourceBindingSlot.CANDIDATE_EVIDENCE);
        var parameters = Map.of(WikipediaDatasourceProvider.SENTENCE_OWNER_QID, "Q2984900",
                WikipediaDatasourceProvider.TABLE_SECTION, "The triad",
                WikipediaDatasourceProvider.SENTENCE_PREFIX, "The group consisted of");
        FieldSourceBindings.put(members, new SourceBinding(target, new SourceRecipe(
                WikipediaDatasourceProvider.ID, WikipediaDatasourceProvider.ARTICLE_SENTENCE_LINKS,
                parameters)));

        var panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(members);
        panel.selectConfigurationDetail(domain.config.FieldConfigurationProjection.EVIDENCE);
        assertTrue(visibleRowLabels(panel).containsAll(
                List.of("Owner QID:", "Article section path:", "Sentence starts with:")));
        var text = components(panel, JTextField.class).stream().map(JTextField::getText).toList();
        assertTrue(text.containsAll(parameters.values()));
        button(panel, "Apply field source").doClick();
        assertEquals(parameters, FieldSourceBindings.bindings(members, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .getFirst().recipe().parameters());
    }

    @Test void aReferenceCollectionCanPersistArticleTableColumnLinkEvidence() {
        GeneratedFieldModel members = field("members", FieldType.ENTITY,
                FieldProductionKind.AUTO, "Deity");
        members.cardinality(FieldCardinality.COLLECTION);
        GeneratedProjectModel project = projectContaining(members, true);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(members);

        JComboBox<?> candidates = comboContainingLabel(panel,
                "Loaded target instances linked from one article table column");
        selectLabel(candidates,
                "Loaded target instances linked from one article table column");
        panel.addCandidateEvidenceRecipe(
                "Loaded target instances linked from one article table column");
        panel.tableEvidenceSectionField().setText("Description > List of names");
        panel.tableEvidenceNameField().setText("Assessors");
        panel.tableEvidenceColumnField().setText("Name of the deity");
        assertTrue(visibleRowLabels(panel).contains("Article section path:"));
        assertTrue(visibleRowLabels(panel).contains("Table caption/name:"));
        assertTrue(visibleRowLabels(panel).contains("Table column:"));
        button(panel, "Apply field source").doClick();

        var binding = domain.config.FieldSourceBindings.bindings(members,
                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        var spec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articleTableColumnLinks(binding);
        assertEquals("Description > List of names", spec.sectionPath());
        assertEquals("Assessors", spec.table());
        assertEquals("Name of the deity", spec.column());

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(members);
        assertEquals(1, reopened.candidateEvidenceRecipeDescriptions().size());
        assertEquals("Description > List of names",
                reopened.tableEvidenceSectionField().getText());
        assertEquals("Assessors", reopened.tableEvidenceNameField().getText());
        assertEquals("Name of the deity", reopened.tableEvidenceColumnField().getText());
    }

    @Test void everyConfiguredEvidenceRecipeRemainsVisibleAndSurvivesApply() {
        GeneratedFieldModel members = field("members", FieldType.ENTITY,
                FieldProductionKind.AUTO, "Deity");
        members.cardinality(FieldCardinality.COLLECTION);
        GeneratedProjectModel project = projectContaining(members, true);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(members);

        panel.addCandidateEvidenceRecipe(
                "Loaded target instances linked from a rendered infobox row");
        panel.infoboxEvidenceKeyField().setText("Rendered.Members");
        panel.infoboxBuildMode().doClick();
        panel.addCandidateEvidenceRecipe(
                "Loaded target instances linked from one article table column");
        panel.tableEvidenceSectionField().setText("Description > List of names");
        panel.tableEvidenceColumnField().setText("Name of the deity");
        button(panel, "Apply field source").doClick();

        assertEquals(2, domain.config.FieldSourceBindings.bindings(members,
                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).size());
        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(members);
        assertEquals(List.of(
                        "Infobox row links — Rendered.Members — add during Build",
                        "Table-column links — section ‘Description > List of names’, "
                                + "column ‘Name of the deity’"),
                reopened.candidateEvidenceRecipeDescriptions());
        assertTrue(reopened.infoboxBuildMode().isSelected(), "the recipe restores its opt-in");
    }

    @Test void anInfoboxGroupSideListIsAnOperationSettingAndSurvivesEditing() {
        var provider = new domain.datasource.wikipedia.WikipediaDatasourceProvider();
        var operation = provider.operations().stream().filter(op -> op.id().equals(
                domain.datasource.wikipedia.WikipediaDatasourceProvider.INFOBOX_ROW_LINKS)).findFirst().orElseThrow();
        assertTrue(operation.parameters().stream().anyMatch(parameter ->
                parameter.key().equals(domain.datasource.wikipedia.WikipediaDatasourceProvider.MEMBERSHIP_CLAIM_KIND)
                        && parameter.options().equals(List.of("GROUP_LIST"))));

        var members = field("members", FieldType.ENTITY, FieldProductionKind.AUTO, "Deity");
        members.cardinality(FieldCardinality.COLLECTION);
        var project = projectContaining(members, true);
        var panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(members);
        panel.addCandidateEvidenceRecipe("Loaded target instances linked from a rendered infobox row");
        panel.infoboxEvidenceKeyField().setText("Rendered.Members");
        assertFalse(panel.infoboxGroupList().isSelected());
        panel.infoboxGroupList().doClick();
        button(panel, "Apply field source").doClick();

        var reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(members);
        assertTrue(reopened.infoboxGroupList().isSelected());
        assertEquals(List.of("Infobox row links — Rendered.Members — group-side membership list"),
                reopened.candidateEvidenceRecipeDescriptions());
    }

    @Test void oneTextValueCanPersistBoundedWikipediaArticlePassages() {
        GeneratedFieldModel narrative = field("narrativeText", FieldType.TEXT,
                FieldProductionKind.AUTO, "");
        GeneratedProjectModel project = projectContaining(narrative, true);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(narrative);

        JComboBox<?> evidence = comboContainingLabel(panel,
                "Bounded passages from the full article");
        assertTrue(evidence.isEnabled());
        selectLabel(evidence, "Bounded passages from the full article");
        panel.addCandidateEvidenceRecipe("Bounded passages from the full article");
        button(panel, "Apply field source").doClick();

        domain.datasource.api.SourceBinding binding =
                domain.config.FieldSourceBindings.bindings(narrative,
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertTrue(domain.datasource.wikipedia.WikipediaDatasourceProvider.articlePassages(binding));

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(narrative);
        JComboBox<?> reopenedEvidence = comboContainingLabel(reopened,
                "Bounded passages from the full article");
        assertEquals(List.of("Article content passages"),
                reopened.candidateEvidenceRecipeDescriptions());
    }

    @Test void articlePassageBlockKindSurvivesApplyAndReopen() {
        GeneratedFieldModel captions = field("captions", FieldType.TEXT,
                FieldProductionKind.AUTO, "");
        GeneratedProjectModel project = projectContaining(captions, true);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(captions);

        panel.addCandidateEvidenceRecipe("Bounded passages from the full article");
        panel.passageBlockKindBox().setSelectedItem("CAPTION");
        assertTrue(visibleRowLabels(panel).contains("Article block kind:"));
        button(panel, "Apply field source").doClick();

        var binding = domain.config.FieldSourceBindings.bindings(captions,
                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        assertEquals("CAPTION", binding.recipe().parameter(
                domain.datasource.wikipedia.WikipediaDatasourceProvider.PASSAGE_BLOCK_KIND));
        assertEquals("caption blocks",
                domain.datasource.wikipedia.WikipediaDatasourceProvider
                        .articlePassageSpec(binding).description());

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(captions);
        assertEquals("CAPTION", reopened.passageBlockKindBox().getSelectedItem());
        assertEquals(List.of("Article caption blocks"),
                reopened.candidateEvidenceRecipeDescriptions());
        button(reopened, "Apply field source").doClick();
        assertEquals("CAPTION", domain.config.FieldSourceBindings.bindings(captions,
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE)
                .getFirst().recipe().parameter(
                        domain.datasource.wikipedia.WikipediaDatasourceProvider
                                .PASSAGE_BLOCK_KIND));
    }

    @Test void aReferenceListMapsArticlePassagesOntoItsTargetClass() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel character = new GeneratedClassModel("Character");
        GeneratedFieldModel episodes = character.addField(
                "episodes", FieldType.ENTITY, FieldCardinality.COLLECTION);
        episodes.entityClassName("Episode");
        GeneratedClassModel episode = new GeneratedClassModel("Episode");
        episode.addField("summary", FieldType.TEXT, FieldCardinality.SINGLE);
        GeneratedFieldModel characters = episode.addField(
                "characters", FieldType.ENTITY, FieldCardinality.COLLECTION);
        characters.entityClassName("Character");
        project.rootClass(character);
        project.addClass(episode);
        episodes.entityDeclarationId(episode.declarationId());
        characters.entityDeclarationId(character.declarationId());
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(episodes);

        JComboBox<?> evidence = comboContainingLabel(panel,
                "One target instance per bounded article passage");
        selectLabel(evidence, "One target instance per bounded article passage");
        panel.addCandidateEvidenceRecipe(
                "One target instance per bounded article passage");
        panel.passageTextFieldBox().setSelectedItem("summary");
        panel.passageSourceFieldBox().setSelectedItem("characters");
        assertTrue(visibleRowLabels(panel).contains("Passage goes into:"));
        assertTrue(visibleRowLabels(panel).contains("Source instance goes into:"));
        button(panel, "Apply field source").doClick();

        var binding = domain.config.FieldSourceBindings.bindings(episodes,
                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        var spec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articlePassageInstances(binding);
        assertEquals("summary", spec.textField());
        assertEquals("characters", spec.sourceField());

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(episodes);
        assertEquals(List.of("Article passage instances"),
                reopened.candidateEvidenceRecipeDescriptions());
        assertEquals("summary", reopened.passageTextFieldBox().getSelectedItem());
        assertEquals("characters", reopened.passageSourceFieldBox().getSelectedItem());
    }

    @Test void aReferenceListMapsConfiguredTableRowsOntoAConcreteTargetSubclass() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel group = project.rootClass();
        group.className("DeityGroup");
        GeneratedFieldModel members = group.addField(
                "members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        members.entityClassName("DeityGroupMember");
        GeneratedClassModel base = new GeneratedClassModel("DeityGroupMember");
        GeneratedClassModel assessor = new GeneratedClassModel("AssessorOfMaat");
        assessor.baseClassName("DeityGroupMember");
        assessor.addField("rowDetails", FieldType.TEXT, FieldCardinality.COLLECTION);
        GeneratedFieldModel groups = assessor.addField(
                "groups", FieldType.ENTITY, FieldCardinality.COLLECTION);
        groups.entityClassName("DeityGroup");
        GeneratedFieldModel deities = assessor.addField(
                "deities", FieldType.ENTITY, FieldCardinality.COLLECTION);
        deities.entityClassName("EgyptianDeity");
        project.addClass(base);
        project.addClass(assessor);
        project.addClass(new GeneratedClassModel("EgyptianDeity"));
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(members);

        JComboBox<?> evidence = comboContainingLabel(panel,
                "One target instance per configured article table row");
        selectLabel(evidence, "One target instance per configured article table row");
        panel.addCandidateEvidenceRecipe(
                "One target instance per configured article table row");
        panel.tableEvidenceSectionField().setText("Description > List of names");
        panel.tableEvidenceNameField().setText("Assessors");
        panel.tableEvidenceColumnField().setText("Name of the deity");
        panel.tableRowTargetClassBox().setSelectedItem("AssessorOfMaat");
        panel.tableRowDetailsFieldBox().setSelectedItem("rowDetails");
        panel.tableRowSourceFieldBox().setSelectedItem("groups");
        panel.tableRowReferencesFieldBox().setSelectedItem("deities");
        button(panel, "Apply field source").doClick();

        var binding = domain.config.FieldSourceBindings.bindings(members,
                domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE).getFirst();
        var spec = domain.datasource.wikipedia.WikipediaDatasourceProvider
                .articleTableRowInstances(binding);
        assertEquals("AssessorOfMaat", spec.targetClass());
        assertEquals("rowDetails", spec.detailsField());
        assertEquals("groups", spec.sourceField());
        assertEquals("deities", spec.referencesField());
    }

    @Test void ownedFieldListsOwnerSitesAndOnlyApplyCreatesAnOverride() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        GeneratedFieldModel personDiscovery = person.addField(
                "discovery", FieldType.ENTITY, FieldCardinality.SINGLE);
        personDiscovery.entityClassName("Discovery");
        personDiscovery.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
        GeneratedClassModel organisation = new GeneratedClassModel("Organisation");
        GeneratedFieldModel organisationDiscovery = organisation.addField(
                "discovery", FieldType.ENTITY, FieldCardinality.SINGLE);
        organisationDiscovery.entityClassName("Discovery");
        organisationDiscovery.mapping().productionKind(
                FieldProductionKind.OWNED_COMPONENT);
        GeneratedClassModel discovery = new GeneratedClassModel("Discovery");
        discovery.ownedClass(true);
        GeneratedFieldModel date = discovery.addField(
                "date", FieldType.DATE, FieldCardinality.SINGLE);
        date.mapping().propertyPid("P575");
        project.rootClass(person);
        project.addClass(organisation);
        project.addClass(discovery);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(date);

        JComboBox<FieldSourcePanel.SourceContext> contexts = panel.sourceContextBox();
        assertEquals(3, contexts.getItemCount());
        contexts.setSelectedIndex(2);
        assertTrue(organisationDiscovery.ownedFieldSources().isEmpty(),
                "inspection must not mutate the model");

        panel.pendingPropertyField().setText("P734");
        panel.applyEdits();

        OwnedFieldSource override =
                organisationDiscovery.ownedFieldSources().getFirst();
        assertEquals("date", override.fieldPath());
        assertEquals("P734", override.mapping().propertyPid());
        assertEquals("P575", date.mapping().propertyPid(),
                "the shared default remains unchanged");
        assertTrue(personDiscovery.ownedFieldSources().isEmpty());

        button(panel, "Use shared default").doClick();
        assertTrue(organisationDiscovery.ownedFieldSources().isEmpty());
        assertEquals("P575", panel.pendingPropertyField().getText());
    }

    @Test void anOrdinaryFieldIsNotOfferedTheRowsOfOtherKinds() {
        FieldSourcePanel panel = editing(field("birthName", FieldType.STRING,
                FieldProductionKind.AUTO, ""));

        List<String> shown = visibleRowLabels(panel);
        assertTrue(shown.contains("Load as:"), shown.toString());
        for (String elsewhere : List.of("Inverse of:", "Match role field:",
                "Match value field:", "Subject field:", "Graph expansion:",
                "Qualifier time:", "Missing qualifier:", "Reify role:")) {
            assertTrue(!shown.contains(elsewhere),
                    elsewhere + " belongs to another kind of field: " + shown);
        }
    }

    @Test void anInverseFieldIsAskedWhichForwardFieldItReads() {
        FieldSourcePanel panel = editing(field("holders", FieldType.ENTITY,
                FieldProductionKind.INVERT, "Person"));

        assertTrue(visibleRowLabels(panel).contains("Inverse of:"),
                "an INVERT field must be asked the one thing it needs");
    }

    /** US Presidents shows a president's terms opened inside the card. Opening and applying
     *  the inverse field once rewrote that to Reference, so saving changed the model. An
     *  inverse with no inline choice still shows its members as links. */
    @Test void anInverseFieldKeepsInlineDetailsAndOtherwiseShowsLinks() {
        GeneratedFieldModel terms = field("terms", FieldType.ENTITY,
                FieldProductionKind.INVERT, "Person");
        terms.renderMode(domain.config.FieldRenderMode.INLINE_DETAILS);
        FieldSourcePanel panel = editing(terms);
        panel.applyEdits();
        assertEquals(domain.config.FieldRenderMode.INLINE_DETAILS, terms.renderMode());

        GeneratedFieldModel holders = field("holders", FieldType.ENTITY,
                FieldProductionKind.INVERT, "Person");
        panel = editing(holders);
        panel.applyEdits();
        assertEquals(domain.config.FieldRenderMode.REFERENCE, holders.renderMode());
    }

    /** A union's sources are picked from the owning class's declared fields, the way
     *  a quiz key's paths are, and never typed. */
    @Test void aFieldUnionPicksItsSourcePathsFromTheOwnersFieldsAndIsNotAnInverse()
            throws Exception {
        GeneratedFieldModel allMoons = field("allMoons", FieldType.ENTITY,
                FieldProductionKind.UNION, "Moon");
        GeneratedProjectModel project = projectContaining(allMoons, true);
        GeneratedClassModel planet = project.declaringClass(allMoons);
        planet.addField("moons", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Moon");
        planet.addField("moonKinds", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("MoonKind");
        GeneratedClassModel moonKind = new GeneratedClassModel("MoonKind");
        moonKind.addField("moons", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Moon");
        project.addClass(moonKind);
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(allMoons);

        List<String> shown = visibleRowLabels(panel);
        assertTrue(shown.contains("Union of fields:"), shown.toString());
        assertFalse(shown.contains("Inverse of:"), shown.toString());
        assertTrue(components(panel, javax.swing.JTextArea.class).stream().noneMatch(javax.swing.JTextArea::isEditable),
                "no path is typed; a read-only source description is not an editor");

        objectview.viewconfig.ViewConfigEditor picker = only(
                components(panel, objectview.viewconfig.ViewConfigEditor.class));
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            picker.setSelectedPath(objectview.field.FieldPath.parse("moonKinds.moons"));
            assertTrue(picker.checkFieldPath(objectview.field.FieldPath.of("moons")));
            assertTrue(picker.checkFieldPath(objectview.field.FieldPath.of("moonKinds")));
            assertTrue(picker.checkFieldPath(
                    objectview.field.FieldPath.of("moonKinds", "moons")));
        });
        button(panel, "Apply field source").doClick();

        assertEquals(FieldCardinality.COLLECTION, allMoons.cardinality());
        assertEquals(List.of("moons", "moonKinds.moons"),
                allMoons.mapping().unionSourcePaths(),
                "moonKinds is the way to its moons, not a source of its own");

        FieldSourcePanel reopened = new FieldSourcePanel();
        reopened.setProjectModel(project);
        reopened.edit(allMoons);
        assertEquals(List.of(objectview.field.FieldPath.of("moons"),
                        objectview.field.FieldPath.of("moonKinds"),
                        objectview.field.FieldPath.of("moonKinds", "moons")),
                only(components(reopened, objectview.viewconfig.ViewConfigEditor.class))
                        .selectedFieldPaths(),
                "the stored sources come back ticked");
    }

    /**
     * Expansion follows an edge and then follows it again, so it is offered only where
     * the target is the owner's own class. A cross-class target reaches instances of
     * something else, and treating their seeds as coverage of this edge would be false.
     */
    @Test void aFieldPointingAtItsOwnClassMayDeclareGraphExpansion() {
        GeneratedFieldModel broader =
                field("broader", FieldType.ENTITY, FieldProductionKind.AUTO, "Owner");
        broader.mapping().sourceType(FieldSourceType.SPARQL);
        broader.mapping().propertyPid("P279");

        assertTrue(visibleRowLabels(editing(broader)).contains("Graph expansion:"),
                "the row appears exactly where the traversal rule says it could apply");
    }

    @Test void aFieldPointingAtAnotherClassMayNot() {
        GeneratedFieldModel spouse =
                field("spouse", FieldType.ENTITY, FieldProductionKind.AUTO, "Person");
        spouse.mapping().sourceType(FieldSourceType.SPARQL);
        spouse.mapping().propertyPid("P26");

        assertFalse(visibleRowLabels(editing(spouse)).contains("Graph expansion:"),
                "Person is not the owner's class, so following the edge twice would "
                        + "leave the population this edge is about");
    }

    @Test void aVocabularyTargetIsNotOfferedEntityGraphExpansion() {
        GeneratedFieldModel genre =
                field("genre", FieldType.ENTITY, FieldProductionKind.AUTO, "Genres");
        genre.mapping().sourceType(FieldSourceType.SPARQL);
        genre.mapping().propertyPid("P136");

        FieldSourcePanel panel = new FieldSourcePanel();
        GeneratedProjectModel project = projectContaining(genre, false);
        project.addSelection(new domain.config.VocabularySelection("Genres"));
        panel.setProjectModel(project);
        panel.edit(genre);

        assertTrue(!visibleRowLabels(panel).contains("Graph expansion:"),
                "a selection is an entity-shaped target, but not a modeled traversal class");
    }

    @Test void changingTheLiveTypeImmediatelyRevealsDateProjectionRows() {
        FieldSourcePanel panel = editing(field(
                "when", FieldType.STRING, FieldProductionKind.AUTO, ""));
        JComboBox<?> type = comboContaining(panel, FieldType.DATE);

        type.setSelectedItem(FieldType.DATE);
        panel.selectConfigurationDetail(domain.config.FieldConfigurationProjection.PRIMARY);
        List<String> shown = visibleRowLabels(panel);
        assertTrue(shown.contains("Subject field:"), shown.toString());
        assertTrue(shown.contains("Match value field:"), shown.toString());
        assertTrue(!shown.contains("Match role field:"), shown.toString());

        type.setSelectedItem(FieldType.STRING);
        shown = visibleRowLabels(panel);
        assertTrue(!shown.contains("Subject field:"), shown.toString());
        assertTrue(!shown.contains("Match value field:"), shown.toString());
    }

    @Test void companionMatchShowsAllThreeMatchingRows() {
        FieldSourcePanel panel = editing(field(
                "match", FieldType.STRING, FieldProductionKind.COMPANION_MATCH, ""));
        panel.selectConfigurationDetail(domain.config.FieldConfigurationProjection.PRIMARY);
        List<String> shown = visibleRowLabels(panel);

        assertTrue(shown.contains("Subject field:"), shown.toString());
        assertTrue(shown.contains("Match value field:"), shown.toString());
        assertTrue(shown.contains("Match role field:"), shown.toString());
    }

    @Test void statementObjectIsAnExplicitFieldSourceNotARepeatedProperty() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.statementSource(new StatementClassSource("P39"));
        GeneratedFieldModel position = holding.addField(
                "position", FieldType.ENTITY, FieldCardinality.SINGLE);
        position.mapping().propertyPid("P39");
        position.sourceBindings().add(new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue(
                        "OfficeHolding", "position",
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new domain.datasource.api.SourceRecipe("wikidata", "property",
                        java.util.Map.of("property", "P39"))));
        // An additional source the field carried before it became an end of the
        // triple. Bindings are re-derived from it at save time, so clearing the
        // binding list alone let the producer walk back in one save later.
        domain.config.FieldSourceMapping fallback =
                new domain.config.FieldSourceMapping();
        fallback.propertyPid("birthPlace");
        fallback.sourceType(domain.config.FieldSourceType.DBPEDIA);
        position.fallbackMapping(fallback);
        project.addClass(holding);

        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(project);
        panel.edit(position);
        comboContaining(panel, FieldProductionKind.STATEMENT_OBJECT)
                .setSelectedItem(FieldProductionKind.STATEMENT_OBJECT);
        button(panel, "Apply field source").doClick();

        assertEquals(FieldProductionKind.STATEMENT_OBJECT,
                position.mapping().productionKind());
        assertEquals("", position.mapping().propertyPid(),
                "the statement class owns P39; its object field does not repeat it");
        assertTrue(position.sourceBindings().isEmpty(),
                "the old direct field recipe must not remain as a second producer");
        assertEquals("position",
                StatementFieldSemantics.statementValueFieldName(holding));

        domain.config.FieldSourceBindings.synchronizeForSave(project);

        assertTrue(position.sourceBindings().isEmpty(),
                "and no producer is re-derived when the model is saved: "
                        + position.sourceBindings());
    }

    // The qualifier SOURCE is the deliberate exception: it stays visible on a class
    // that cannot use it, so the class/field relationship is explicit. Only the
    // settings OF a qualifier disappear when there is no qualifier to settle.
    @Test void theQualifierSourceStaysVisibleWhileItsSettingsDoNot() {
        FieldSourcePanel panel = editing(field(
                "birthName", FieldType.STRING, FieldProductionKind.AUTO, ""));
        panel.selectConfigurationDetail(domain.config.FieldConfigurationProjection.PRIMARY);
        List<String> shown = visibleRowLabels(panel);

        assertTrue(shown.contains("Statement qualifier:"), shown.toString());
        assertTrue(!shown.contains("Reify role:"), shown.toString());
    }

    /**
     * One Apply writes the field's type and its source together, so the source is checked
     * against the type being applied. It was checked against the stored type, which
     * refused Pageviews on a String field being turned into a Number in the same Apply.
     */
    @Test void aDatasourceOperationIsCheckedAgainstTheTypeAppliedWithIt() {
        GeneratedFieldModel views = field("views", FieldType.STRING,
                FieldProductionKind.AUTO, "");
        FieldSourcePanel panel = editing(views);
        FieldReadingMenus.select(panel, "Wikimedia Pageviews", "English Wikipedia article views");

        button(panel, "Apply field source").doClick();
        assertEquals(null, domain.config.FieldSourceBindings.binding(views,
                domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                "a String field still refuses a number source");

        selectLabel(comboContaining(panel, FieldType.NUMBER), FieldType.NUMBER.toString());
        button(panel, "Apply field source").doClick();
        assertEquals(FieldType.NUMBER, views.type());
        assertEquals(domain.datasource.pageviews.PageviewsDatasourceProvider.ARTICLE_VIEWS,
                domain.config.FieldSourceBindings.binding(views,
                        domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE)
                        .recipe().operationId());
    }

    @Test void wikipediaIntroductionsShareOneChoiceAndKeepTheirConfiguredProjection() {
        var description = field("description", FieldType.STRING, FieldProductionKind.AUTO, "");
        description.mapping().sourceType(FieldSourceType.WIKIPEDIA_ARTICLE_LEAD_SENTENCE);
        var panel = editing(description);
        var from = FieldReadingMenus.readsFrom(panel);
        assertEquals(1, FieldReadingMenus.items(from, "Wikipedia").stream()
                .filter(item -> item.getText().equals("Article introduction")).count());
        assertTrue(FieldReadingMenus.items(from, "Wikipedia").stream()
                .anyMatch(item -> item.getText().equals("Infobox value")));
        assertTrue(FieldReadingMenus.items(from, "Wikipedia").stream()
                .anyMatch(item -> item.getText().equals("Text from a selected section")));
        assertTrue(from.getText().startsWith("Wikipedia — Article introduction"));

        var choices = FieldReadingMenus.<ArticleTextProjection>choices(panel, "field.source.introduction-projection");
        assertTrue(button(choices, SourceChoicePicker.CHOOSE).isEnabled());
        assertEquals(List.of(ArticleTextProjection.LEAD_SENTENCE), choices.chosen());
        choices.append(ArticleTextProjection.LEAD_PARAGRAPH);
        assertEquals(FieldSourceType.WIKIPEDIA_ARTICLE_LEAD_SENTENCE, description.mapping().sourceType());
        button(panel, "Apply field source").doClick();
        assertEquals(FieldSourceType.WIKIPEDIA_ARTICLE_LEAD_PARAGRAPH, description.mapping().sourceType());
        assertEquals(List.of(ArticleTextProjection.LEAD_PARAGRAPH),
                FieldReadingMenus.<ArticleTextProjection>choices(editing(description),
                        "field.source.introduction-projection").chosen());

        FieldReadingMenus.select(panel, "Wikipedia", "Infobox value");
        var keys = FieldReadingMenus.infoboxKeys(panel);
        assertTrue(button(keys, SourceChoicePicker.CHOOSE).isEnabled());
        keys.append("Rendered.Description");
        keys.append("Rendered.Summary");
        assertEquals(List.of("Rendered.Summary"), keys.chosen());
        button(panel, "Apply field source").doClick();
        assertEquals("Rendered.Summary", description.mapping().propertyPid());
        assertEquals(List.of("Rendered.Summary"), FieldReadingMenus.infoboxKeys(editing(description)).chosen());
    }

    private static GeneratedFieldModel field(
            String name, FieldType type, FieldProductionKind kind, String target) {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        project.addClass(person);
        project.rootClass(person);
        GeneratedFieldModel created = person.addField(name, type, FieldCardinality.SINGLE);
        created.entityClassName(target);
        created.mapping().productionKind(kind);
        return created;
    }

    private static FieldSourcePanel editing(GeneratedFieldModel field) {
        FieldSourcePanel panel = new FieldSourcePanel();
        panel.setProjectModel(projectContaining(field, true));
        panel.edit(field);
        return panel;
    }

    private static GeneratedProjectModel projectContaining(
            GeneratedFieldModel field, boolean includeTargetClass) {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel owner = new GeneratedClassModel("Owner");
        // The field has to be IN this project, or it has no declaring class here and
        // every rule that asks who owns it answers null.
        owner.fields().add(field);
        project.addClass(owner);
        project.rootClass(owner);
        if (includeTargetClass && !field.entityClassName().isBlank()
                && project.findClass(field.entityClassName()) == null) {
            project.addClass(new GeneratedClassModel(field.entityClassName()));
        }
        return project;
    }

    private static JComboBox<?> comboContaining(Container root, Object value) {
        ArrayDeque<Container> pending = new ArrayDeque<>();
        Set<Component> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(root);
        while (!pending.isEmpty()) {
            for (Component component : pending.removeFirst().getComponents()) {
                if (!seen.add(component)) continue;
                if (component instanceof JComboBox<?> combo) {
                    for (int i = 0; i < combo.getItemCount(); i++) {
                        if (value.equals(combo.getItemAt(i))) return combo;
                    }
                }
                if (component instanceof Container child) pending.addLast(child);
            }
        }
        throw new AssertionError("No combo contains " + value);
    }

    private static JComboBox<?> comboContainingLabel(Container root, String label) {
        for (JComboBox<?> combo : components(root, JComboBox.class)) {
            for (int i = 0; i < combo.getItemCount(); i++) {
                Object item = combo.getItemAt(i);
                if (item != null && label.equals(item.toString())) return combo;
            }
        }
        throw new AssertionError("No combo contains " + label);
    }

    private static void selectLabel(JComboBox<?> combo, String label) {
        for (int i = 0; i < combo.getItemCount(); i++) {
            Object item = combo.getItemAt(i);
            if (item != null && label.equals(item.toString())) {
                combo.setSelectedIndex(i);
                return;
            }
        }
        throw new AssertionError("No combo item named " + label);
    }

    private static JButton button(Container root, String text) {
        ArrayDeque<Container> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            for (Component component : pending.removeFirst().getComponents()) {
                if (component instanceof JButton button && text.equals(button.getText())) {
                    return button;
                }
                if (component instanceof Container child) pending.addLast(child);
            }
        }
        throw new AssertionError("No button named " + text);
    }

    private static JCheckBox checkBox(Container root, String text) {
        return components(root, JCheckBox.class).stream()
                .filter(box -> text.equals(box.getText())).findFirst()
                .orElseThrow(() -> new AssertionError("No checkbox named " + text));
    }

    private static <T extends Component> List<T> components(Container root, Class<T> type) {
        List<T> found = new ArrayList<>();
        ArrayDeque<Container> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            for (Component component : pending.removeFirst().getComponents()) {
                if (type.isInstance(component)) found.add(type.cast(component));
                if (component instanceof Container child) pending.addLast(child);
            }
        }
        return found;
    }

    private static <T> T only(List<T> found) {
        assertEquals(1, found.size(), found.toString());
        return found.get(0);
    }

    /** The labels a reader can actually see, in layout order. */
    private static List<String> visibleRowLabels(Container root) {
        List<String> labels = new ArrayList<>();
        collect(root, labels);
        return labels;
    }

    private static void collect(Container root, List<String> labels) {
        for (Component component : root.getComponents()) {
            if (component instanceof JLabel label && component.isVisible()
                    && label.getText() != null && label.getText().endsWith(":")) {
                labels.add(label.getText());
            }
            if (component instanceof Container child
                    && !(component instanceof JComponent c && !c.isVisible())) {
                collect(child, labels);
            }
        }
    }
}
