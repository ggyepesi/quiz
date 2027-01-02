package domain.workbench.modelbuilder.ui;

import domain.workbench.ui.OrderedChoiceList;

import domain.build.RetryRankedLookupsTest;
import domain.datasource.text.TextDatasourceProvider;
import domain.datasource.wikidata.CatalogueReferenceFallback;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import domain.DomainCapability;
import domain.DelegatingDomainModel;
import domain.config.AggregateClassSource;
import domain.config.ClassConfigurationProjection;
import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.config.FieldConfigurationProjection;
import domain.config.FieldProductionKind;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.config.GeneratedProjectModelValidator;
import domain.config.GraphClassSource;
import domain.config.GroupTemplate;
import domain.config.GroupTemplate.SubgroupName;
import domain.config.StatementClassSource;
import domain.config.RuleDirection;
import domain.runtime.TemplateGroupSnapshot;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
import domain.runtime.WikidataDynamicObject;
import domain.datasource.EntityRef;
import domain.datasource.graph.GraphDiscoveryConfiguration;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchExpansion;
import domain.datasource.graph.GraphDiscoveryConfiguration.MatchOutput;
import domain.datasource.graph.GraphDiscoveryConfiguration.NodeUse;
import domain.datasource.graph.GraphRelation;
import domain.datasource.graph.GraphTraversalDirection;
import domain.transform.ui.WorkbenchPurpose;
import domain.transform.ui.ProjectBacking;
import domain.workbench.configuration.ui.ProjectConfigurationPanel;
import domain.workbench.unified.ui.UnifiedWorkbenchPanel;
import domain.workbench.ui.WorkbenchActionResultNavigator;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.border.TitledBorder;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the four class editors put on screen, in order, checked in.
 *
 * <p>A change to a panel is a diff of {@code docs/panel-layout.txt} before it is
 * anything else. Nothing else in this suite can see the properties these editors are
 * designed around — which rows come first, whether a control is offered twice, whether
 * four kinds are laid out the same way — so a change to them used to be reported as done
 * on the strength of a green suite that could not perceive it. The panels drifted for a
 * day that way: the triple ended up seventh on one editor and last on another while
 * every test passed.
 *
 * <p>This is to the editors what {@code counts.tsv} is to generation: the artifact that
 * can see the change. Regenerate it by running with {@code -Dpanel.layout.write=true}
 * and READ the diff — the file is the agreement about what these panels look like.
 */
class PanelLayoutIsCheckedInTest {

    private static final Path GOLDEN = Path.of("../docs/panel-layout.txt");

    @Test void theEditorsLookLikeTheCheckedInLayout(@TempDir Path temporary) throws Exception {
        StringBuilder actual = new StringBuilder();
        describeEditors(actual);
        var retry = RetryRankedLookupsTest.retryPlanPanel(temporary);
        SwingUtilities.invokeAndWait(() -> describe(actual, "Unified Workbench / Retry failed lookups plan", retry));
        Path golden = Files.isRegularFile(GOLDEN) ? GOLDEN : Path.of("docs/panel-layout.txt");
        if (Boolean.getBoolean("panel.layout.write")) {
            Files.writeString(golden, actual.toString().stripTrailing() + "\n");
        }
        // The artifact describes components and order; the number of blank lines after
        // its final component is not panel structure.
        String checkedIn = Files.readString(golden).stripTrailing();
        String rendered = actual.toString().stripTrailing();
        if (!checkedIn.equals(rendered)) {
            // The diff is the point, and an assertion message is not where anyone can
            // read a 300-line one.
            Path seen = golden.resolveSibling("panel-layout.actual.txt");
            Files.writeString(seen, actual.toString().stripTrailing() + "\n");
            assertEquals(checkedIn, rendered,
                    "the editors no longer look like " + golden + "; diff it against "
                            + seen + ", then re-run with -Dpanel.layout.write=true to "
                            + "accept the new layout");
        }
    }

    private static void describeEditors(StringBuilder actual) throws Exception {
        GeneratedProjectModel project = project();

        DomainOverviewPanel overview = new DomainOverviewPanel(project);
        describe(actual, "Project - DomainOverviewPanel", overview);

        ClassSourcePanel source = new ClassSourcePanel();
        source.setProjectModel(project);
        source.edit(project.findClass("Person"));
        describeClass(actual, "Source class", source, source.configurationEditor());

        StatementSourcePanel statement = new StatementSourcePanel();
        statement.setProjectModel(project);
        statement.edit(project.findClass("Award"));
        describeClass(actual, "Statement class", statement, statement.configurationEditor());

        var navigator = new SingleRootClassModelPanel(project);
        navigator.selectClass(project.findClass("Award"));
        describe(actual, "Statement class actions - SingleRootClassModelPanel", navigator);

        var relationship = new QualifiedRelationshipEditor(project, project.findClass("Person"));
        describe(actual, "Add field - Qualified relationship", relationship);

        OwnedClassPanel owned = new OwnedClassPanel(project);
        owned.edit(project.findClass("Name"));
        describeClass(actual, "Owned class", owned, owned.configurationEditor());

        AggregateClassPanel aggregate = new AggregateClassPanel(project);
        aggregate.edit(project.findClass("Prize"));
        describeClass(actual, "Aggregate class", aggregate, aggregate.configurationEditor());

        FieldSourcePanel field = new FieldSourcePanel();
        field.setProjectModel(project);
        field.edit(project.findClass("Person").fields().get(0));
        describe(actual, "Field - FieldSourcePanel", field);
        // The editor's rows live in one detail section per configuration node and only
        // the selected section is visible, so each section is rendered on its own.
        for (String section : List.of(
                domain.config.FieldConfigurationProjection.PRIMARY,
                domain.config.FieldConfigurationProjection.FALLBACK,
                domain.config.FieldConfigurationProjection.CATEGORY,
                domain.config.FieldConfigurationProjection.EVIDENCE,
                domain.config.FieldConfigurationProjection.REFINE)) {
            if (!field.selectConfigurationDetail(section)) {
                actual.append("== Field section ").append(section)
                        .append(" - no node offers it ==\n\n");
                continue;
            }
            describe(actual, "Field section " + section, field);
        }

        var countries = new domain.config.GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/countries/countries.model.json"));
        var exactFlagColours = countries.groupTemplates().stream()
                .filter(template -> template.storedTextSetField().equals("flagColors")).findFirst().orElseThrow();
        describe(actual, "Group template - Saved text sets",
                new GroupTemplateEditor.StoredValueForm(countries, exactFlagColours, false, List.of()).panel());
        var currencyNames = countries.groupTemplates().stream()
                .filter(template -> "By currency name".equals(template.name())).findFirst().orElseThrow();
        describe(actual, "Group template - Saved currency names",
                new GroupTemplateEditor.StoredValueForm(countries, currencyNames, false, List.of()).panel());
        var country = countries.findClass("Country");
        var currencyGroupField = country.fields().stream()
                .filter(candidate -> candidate.name().equals("currencyGroups")).findFirst().orElseThrow();
        var membershipForm = new SingleRootClassModelPanel.MembershipFieldForm(
                countries, country, List.of(currencyNames), currencyGroupField);
        assertEquals("currencies keys", membershipForm.memberInput.getSelectedItem().toString());
        describe(actual, "Field from groups - Map keys", membershipForm.panel);
        var geography = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/geography/geography.model.json").toFile());
        var waterGroups = geography.groupTemplates().stream()
                .filter(template -> "By water type".equals(template.name())).findFirst().orElseThrow();
        var waterGroupsEditor = new GroupTemplateEditor.StoredValueForm(geography, waterGroups, true, List.of());
        assertEquals(waterGroups, waterGroupsEditor.template(geography, waterGroups.id()));
        describe(actual, "Group template - Saved reference values", waterGroupsEditor.panel());
        var includeSubclasses = find(waterGroupsEditor.panel(), JCheckBox.class,
                check -> "group.includeSubclasses".equals(check.getName()));
        includeSubclasses.setSelected(true);
        assertTrue(waterGroupsEditor.template(geography, waterGroups.id()).storedReferenceGroups().includeSubclasses());
        var seaGroup = waterGroups.storedReferenceGroups().groups().stream()
                .filter(group -> "Seas".equals(group.name())).findFirst().orElseThrow();
        var seaGroupEditor = new GroupTemplateEditor.ReferenceValueGroupForm(geography, seaGroup, null, Map.of());
        assertEquals(seaGroup, seaGroupEditor.value(seaGroup.id()));
        describe(actual, "Group template - Edit matching group", seaGroupEditor.panel);

        var art = new GeneratedProjectModel();
        var movement = new GeneratedClassModel("Movement");
        art.rootClass(movement);
        var card = new WikidataDynamicObject("local-movement", "Impressionism");
        card.type("Movement");
        var cardLabels = GroupTemplateEditor.referenceCards(art, movement, List.of(card));
        var matchingCard = InstanceRef.of(art, card);
        var typedGroup = new GroupTemplate.ReferenceValueGroup("decl:impressionism", "Impressionists", List.of());
        var typedGroupEditor = new GroupTemplateEditor.ReferenceValueGroupForm(art, typedGroup, movement, cardLabels);
        var available = find(typedGroupEditor.panel, JList.class, list -> "available.choices".equals(list.getName()));
        assertEquals(matchingCard, available.getModel().getElementAt(0));
        available.setSelectedIndex(0);
        find(typedGroupEditor.panel, JButton.class, button -> "Add".equals(button.getText())).doClick();
        assertEquals(List.of(matchingCard), typedGroupEditor.value(typedGroup.id()).values());
        describe(actual, "Group template - Edit matching cards", typedGroupEditor.panel);
        var parent = new WikidataDynamicObject("Q4692", "Renaissance");
        parent.type("Movement");
        movement.addField("partOf", FieldType.ENTITY, FieldCardinality.COLLECTION).entityClassName("Movement");
        card.put("partOf", List.of(parent));
        var link = new GroupTemplate.ParentLinkReview(matchingCard, InstanceRef.of(art, parent), "Check the parent");
        var parentReview = new ParentLinkReviewForm(art, movement, "partOf", List.of(card, parent), List.of(link));
        describe(actual, "Group template - Parent links for review", parentReview);
        domain.datasource.discovery.ui.LinkedListGroupReviewTest.inspectLayout(
                panel -> describe(actual, "Discovery - Preview groups from a linked list", panel));
        domain.datasource.discovery.ui.FindGapsPanelTest.inspectLayout(panel -> {
            describe(actual, "Discovery - Find gaps", panel);
            find(panel, JComboBox.class, choice -> "Saved relation routes".equals(choice.getSelectedItem()))
                    .setSelectedItem("Wikidata statement");
            describe(actual, "Discovery - Find gaps from Wikidata statements", panel);
        });
        domain.datasource.discovery.ui.WebSourcesPanelTest.inspectLayout(
                panel -> describe(actual, "Discovery - Web page sources", panel));
        describe(actual, "Discovery - Map page links",
                domain.workbench.ui.PageMapPickerTest.layoutFixture());
        describe(actual, "Discovery - Preview saved page map",
                domain.workbench.ui.PageMapPickerTest.savedMapLayoutFixture());
        describe(actual, "Discovery - Mark group and members",
                domain.datasource.discovery.ui.PageMembershipPickerTest.layoutFixture());
        assertEquals(List.of(link), parentReview.value());
        find(parentReview, JButton.class, button -> "Use selected link in outline".equals(button.getText())).doClick();
        assertEquals(List.of(), parentReview.value());
        assertTrue(find(parentReview, JButton.class,
                button -> "Set aside a saved link…".equals(button.getText())).isEnabled());
        var mapTemplate = countries.groupedMapTemplates().getFirst();
        var politicalGroups = countries.findGroupTemplate(mapTemplate.groupTemplateId());
        var nodes = mapTemplate.outputs().stream().flatMap(output -> output.groups().stream())
                .map(id -> new TemplateGroupSnapshot.Node(id, null, null, id.substring(id.lastIndexOf(':') + 1),
                        List.of(), List.of(), List.of(), List.of())).toList();
        var subgroups = new GroupTemplateEditor.ReferenceSubgroupForm(
                countries, politicalGroups, nodes, politicalGroups.referenceSubgroups());
        assertEquals(politicalGroups.referenceSubgroups(), subgroups.value());
        describe(actual, "Group template - Subgroups from field", subgroups.panel);
        var us = new WikidataDynamicObject("Q30", "United States");
        us.type("Country");
        var rule = politicalGroups.referenceSubgroups();
        var subgroupNames = new GroupTemplateEditor.SubgroupNamesForm(countries, rule, List.of(us));
        assertEquals(rule.customNames(), subgroupNames.value());
        describe(actual, "Group template - Edit subgroup names", subgroupNames);
        var namesTable = find(subgroupNames, JTable.class);
        assertEquals("Territories of United States", namesTable.getValueAt(0, 0));
        namesTable.setValueAt("U.S. jurisdictions overseas", 0, 1);
        assertEquals(List.of(new SubgroupName(
                countries.findClass("Country").declarationId(), "Q30", "U.S. jurisdictions overseas")),
                subgroupNames.value());
        namesTable.setValueAt("", 0, 1);
        assertEquals(List.of(), subgroupNames.value());
        var mapGroupFixture = new TemplateGroupSnapshot(politicalGroups.id(), politicalGroups.name(),
                politicalGroups.sourceClassId(), politicalGroups.memberClass(countries).declarationId(), "", "members",
                "", "", false, nodes);
        var groupedMaps = GroupedMapEditor.templateForm(countries, List.of(mapGroupFixture), mapTemplate);
        assertEquals(mapTemplate, groupedMaps.value());
        describe(actual, "Map template - Countries by political status", groupedMaps);
        var status = countries.findClass("CurrencyDetails").fields().getFirst();
        var qualifier = new FieldSourcePanel();
        qualifier.setProjectModel(countries);
        qualifier.edit(status);
        describe(actual, "Statement qualifier list - CurrencyDetails.status", qualifier);
        var constellations = new GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/constellations/constellations.model.json"));
        SwingUtilities.invokeAndWait(() -> {
            var header = new ClassHeaderEditor(() -> constellations);
            header.show(constellations.findClass("Constellation"));
            var superclass = find(header, JComboBox.class, box -> "class.superclass".equals(box.getName()));
            var choices = java.util.stream.IntStream.range(0, superclass.getItemCount())
                    .mapToObj(superclass::getItemAt).toList();
            assertTrue(choices.contains("Person"));
            assertTrue(choices.contains("CelestialBody"));
            assertTrue(constellations.findClass("Countries:Country").isReferenced());
            assertTrue(constellations.classes().stream().filter(GeneratedClassModel::isReferenced)
                    .noneMatch(clazz -> choices.contains(clazz.className())));
            describe(actual, "Constellation - Class settings with Open map", header);
        });
        var datasourceModel = new GeneratedProjectModelStore()
                .load(Path.of("../data/wikidata/datasources/datasources.model.json").toFile());
        var validation = GeneratedProjectModelValidator.validate(datasourceModel);
        assertEquals(true, validation.valid(), validation.format());
        SwingUtilities.invokeAndWait(() -> {
            try (var editor = new ModelSourceWorkbenchPanel(datasourceModel)) {
                editor.edit(datasourceModel.findDatasourceClass("NaturalEarth"));
                describe(actual, "Datasources - NaturalEarth declaration", editor);
                editor.edit(datasourceModel.datasourceMethod("natural-earth", "country"));
                describe(actual, "Datasources - NaturalEarth.country declaration", editor);
                editor.edit(datasourceModel.datasourceMethod("natural-earth", "waterBody"));
                describe(actual, "Datasources - NaturalEarth.waterBody declaration", editor);
                editor.edit(datasourceModel.datasourceMethod("natural-earth", "landformPopulation"));
                describe(actual, "Datasources - NaturalEarth.landformPopulation declaration", editor);
                editor.edit(datasourceModel.datasourceMethod("OpenMap", "constellation"));
                describe(actual, "Datasources - OpenMap.constellation declaration", editor);
                editor.edit(datasourceModel.findDatasourceClass("Wikipedia"));
                describe(actual, "Datasources - Wikipedia declaration", editor);
                editor.edit(datasourceModel.datasourceMethod("wikipedia", "infobox-parameter"));
                describe(actual, "Datasources - Wikipedia.infoboxValue declaration", editor);
                editor.edit(datasourceModel.findDatasourceClass("Wikidata"));
                describe(actual, "Datasources - Wikidata declaration", editor);
                editor.edit(datasourceModel.datasourceMethod("wikidata", "property-value"));
                describe(actual, "Datasources - Wikidata.propertyValue declaration", editor);
            }
        });
        SwingUtilities.invokeAndWait(() -> {
            var population = new ClassSourcePanel();
            population.setProjectModel(geography);
            population.edit(geography.findClass("Peak"));
            population.configurationEditor().tree().selectDetail(ClassConfigurationProjection.PRODUCTION);
            describe(actual, "Geography - Peak population", population);
            var river = geography.findClass("River");
            var headwater = river.fields().stream().filter(f -> f.name().equals("headwaterLocation"))
                    .findFirst().orElseThrow();
            var reader = new FieldSourcePanel();
            reader.setProjectModel(geography);
            reader.edit(headwater);
            assertEquals(true, reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            var parameter = find(reader, OrderedChoiceList.class,
                    list -> "field.source.infobox-key".equals(list.getName()));
            assertEquals(List.of("Infobox river.source1_location"), parameter.chosen());
            describe(actual, "Wikipedia method - River.headwaterLocation", reader);
            var length = river.fields().stream().filter(f -> f.name().equals("length")).findFirst().orElseThrow();
            reader.edit(length);
            assertEquals(true, reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            assertEquals("P2043", reader.propertyPidField().getText());
            describe(actual, "Wikidata method - River.length", reader);

            reader.setProjectModel(countries);
            var territorialStatus = countries.findClass("Region").fields().stream()
                    .filter(candidate -> candidate.name().equals("territorialStatus")).findFirst().orElseThrow();
            reader.edit(territorialStatus);
            assertTrue(reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            describe(actual, "Countries - Region territorialStatus", reader);

            var currencies = countries.findClass("Country").fields().stream()
                    .filter(candidate -> candidate.name().equals("currencies")).findFirst().orElseThrow();
            reader.edit(currencies);
            assertTrue(reader.selectConfigurationDetail(FieldConfigurationProjection.EVIDENCE));
            describe(actual, "Countries - Currency infobox precedence", reader);

            var openMapField = countries.findClass("Country").fields().stream()
                    .filter(candidate -> candidate.name().equals("openMap")).findFirst().orElseThrow();
            reader.edit(openMapField);
            assertTrue(reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            assertEquals("isoCode", find(reader, JComboBox.class,
                    combo -> "domain.datasource.parameter.codeField".equals(combo.getName())).getSelectedItem());
            assertEquals("country", find(reader, JComboBox.class,
                    combo -> "domain.datasource.parameter.extent".equals(combo.getName())).getSelectedItem());
            describe(actual, "Country - Open map field on demand", reader);

            reader.edit(domain.config.OnDemandFields.declared(countries, countries.findClass("Settlement")).getFirst());
            assertTrue(reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            describe(actual, "Settlement - Open map field on demand", reader);

            reader.setProjectModel(geography);
            reader.edit(domain.config.OnDemandFields.declared(geography, river).getFirst());
            assertTrue(reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            assertEquals("countries", find(reader, JComboBox.class,
                    combo -> "domain.datasource.parameter.countryLinksField".equals(combo.getName())).getSelectedItem());
            assertEquals("nearbySettlements", find(reader, JComboBox.class,
                    combo -> "domain.datasource.parameter.settlementLinksField".equals(combo.getName())).getSelectedItem());
            describe(actual, "River - Open map field on demand", reader);

            reader.edit(domain.config.OnDemandFields.declared(geography, geography.findClass("BodyOfWater")).getFirst());
            assertTrue(reader.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            var lakeLayer = find(reader, JButton.class,
                    button -> "datasource.geometry-layer.ne_10m_lakes_europe.geojson.gz".equals(button.getName()));
            var opened = new java.util.concurrent.atomic.AtomicReference<domain.config.DatasourceClass.Method>();
            reader.onDatasourceMethod(opened::set);
            lakeLayer.doClick(0);
            assertEquals(geography.datasourceMethod("natural-earth", "waterBody"), opened.get());
            describe(actual, "BodyOfWater - Open map field on demand", reader);

            var nearby = geography.findClass("BodyOfWater").fields().stream()
                    .filter(value -> value.name().equals("nearbySettlements")).findFirst().orElseThrow();
            reader.edit(nearby);
            var infoboxFallback = reader.configurationTree().nodes().stream()
                    .filter(node -> node.caption().equals("Wikipedia — Rendered infobox row links"))
                    .findFirst().orElseThrow();
            reader.configurationTree().select(infoboxFallback.id());
            assertTrue(find(reader, javax.swing.JCheckBox.class, checkbox -> checkbox.getText()
                    .equals("Add missing links to published cards from retained rows")).isSelected());
            describe(actual, "BodyOfWater.nearbySettlements - Wikipedia infobox fallback", reader);
        });
        SwingUtilities.invokeAndWait(() -> {
            var otherWaters = countries.findClass("CountryGeography").fields().stream()
                    .filter(value -> value.name().equals("otherBodiesOfWater")).findFirst().orElseThrow();
            var inverse = new FieldSourcePanel();
            inverse.showLocalFieldEditor();
            inverse.setProjectModel(countries);
            inverse.edit(otherWaters);
            describe(actual, "Saved inverse - CountryGeography.otherBodiesOfWater", inverse);
        });
        var settlements = countries.findClass("Country").fields().stream()
                .filter(value -> value.name().equals("largestSettlements")).findFirst().orElseThrow();
        var rankedField = new FieldSourcePanel();
        rankedField.setProjectModel(countries);
        rankedField.edit(settlements);
        assertEquals(true, rankedField.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
        describe(actual, "Ranked related objects - Country.largestSettlements", rankedField);
        var painting = new GeneratedProjectModelStore()
                .load(java.nio.file.Path.of("../data/wikidata/painting/painting.model.json").toFile());
        SwingUtilities.invokeAndWait(() -> {
            var painterSource = new ClassSourcePanel();
            painterSource.setProjectModel(painting);
            painterSource.edit(painting.findClass("Painter"));
            assertTrue(painterSource.configurationEditor().tree().selectDetail(ClassConfigurationProjection.PRODUCTION));
            describe(actual, "Painter - Sitelink ranking", painterSource);
            var recipe = painting.findClass("Painter").populationSource();
            painterSource.applyEdits();
            assertEquals(recipe, painting.findClass("Painter").populationSource());
        });

        var works = painting.findClass("Painter").fields().stream()
                .filter(value -> value.name().equals("works")).findFirst().orElseThrow();
        var rankBands = new FieldSourcePanel();
        rankBands.setProjectModel(painting);
        rankBands.edit(works);
        assertEquals(true, rankBands.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
        var cataloguePrefixes = find(rankBands, JTextField.class, input ->
                ("domain.datasource.parameter." + CatalogueReferenceFallback.PREFIXES).equals(input.getName()));
        var savedPrefixes = works.mapping().catalogueReferenceFallback().urlPrefixes();
        assertEquals(String.join(" ", savedPrefixes), cataloguePrefixes.getText());
        describe(actual, "Limits by parent rank - Painter.works", rankBands);
        cataloguePrefixes.setText("https://mng.hu/mutargyak/");
        assertEquals(savedPrefixes, works.mapping().catalogueReferenceFallback().urlPrefixes());
        assertTrue(rankBands.applyUnappliedEdits());
        assertEquals(List.of("https://mng.hu/mutargyak/"), works.mapping().catalogueReferenceFallback().urlPrefixes());
        var sitelinkRank = painting.findClass("Painter").fields().stream()
                .filter(value -> value.name().equals("sitelinkRank")).findFirst().orElseThrow();
        var classRank = new FieldSourcePanel();
        classRank.setProjectModel(painting);
        classRank.edit(sitelinkRank);
        assertEquals("sitelinkCount", find(classRank, javax.swing.JComboBox.class,
                box -> "field.source.populationRank".equals(box.getName())).getSelectedItem());
        describe(actual, "Rank within class - Painter.sitelinkRank", classRank);
        var start = painting.findClass("Movement").fields().stream()
                .filter(value -> value.name().equals("start")).findFirst().orElseThrow();
        var dateSource = new FieldSourcePanel();
        dateSource.setProjectModel(painting);
        dateSource.edit(start);
        assertTrue(dateSource.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
        describe(actual, "Wikidata method - Movement.start", dateSource);
        var settlementTypes = new wikidata.explore.query.result.MembershipTypePreview(
                "Q98966309", "Classification of human settlements", false, 2, false,
                List.of(new wikidata.explore.query.result.MembershipTypeCandidate.Member("Q515", "City"),
                        new wikidata.explore.query.result.MembershipTypeCandidate.Member("Q3957", "Town")));
        describe(actual, "Discovery - add types to the ranked field draft",
                SubclassDiscoveryPanel.previewView(settlementTypes, rankedField.rankedTypeDraft()));

        SwingUtilities.invokeAndWait(() -> {
            var regions = countries.findClass("Country").fields().stream()
                    .filter(value -> value.name().equals("regions")).findFirst().orElseThrow();
            var regionField = new FieldSourcePanel();
            regionField.showLocalFieldEditor();
            regionField.setProjectModel(countries);
            regionField.relatedPopulationPreviewRunner(new domain.workbench.execution.ui.SwingQueryRunner(
                    new work.QueryContext(), null));
            regionField.edit(regions);
            assertTrue(regionField.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
            describe(actual, "Country regions - Related-object lookup call", regionField);
            for (String kind : List.of("land", "water")) {
                var neighbours = countries.findClass("Country").fields().stream()
                        .filter(value -> value.name().equals(kind + "Neighbours")).findFirst().orElseThrow();
                var neighbourField = new FieldSourcePanel();
                neighbourField.showLocalFieldEditor();
                neighbourField.setProjectModel(countries);
                neighbourField.edit(neighbours);
                assertTrue(neighbourField.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY));
                describe(actual, "Country " + kind + " neighbours - Table reference map", neighbourField);
            }
            var lookup = countries.findDatasourceClass("RegionDiscovery").methods().getFirst();
            var declaration = new DatasourceClassEditor();
            declaration.showDeclaration(countries, lookup);
            describe(actual, "Country regions - Shared datasource method", declaration);
            var prefectures = new wikidata.explore.query.logical.PreviewRelatedPopulationTypesQuery.Type(
                    "Q50337", "Prefecture of Japan", 1,
                    List.of(new wikidata.explore.query.result.MembershipTypeCandidate.Member("Q1490", "Tokyo")));
            var found = new wikidata.explore.query.logical.PreviewRelatedPopulationTypesQuery.Result(
                    1, 0, false, List.of(prefectures));
            describe(actual, "Country regions - Preview candidate types",
                    new RelatedPopulationTypesPreview(found, true, ignored -> { }));
        });
        SwingUtilities.invokeAndWait(() -> {
            var waterModel = geography.copy();
            var bodyOfWater = waterModel.findClass("BodyOfWater");
            var waterMethod = waterModel.findDatasourceClass("WaterDiscovery").methods().getFirst();
            domain.config.ClassSourceBindings.alternativePopulationSource(bodyOfWater,
                    waterMethod.recipe(java.util.Map.of(domain.config.WikidataTypeLookup.TYPES, "Q39594,Q1322134")));
            wikidata.ui.WikidataLabels.seed(java.util.Map.of("Q39594", "Bay", "Q1322134", "Gulf"));
            var declaration = new DatasourceClassEditor();
            declaration.showDeclaration(waterModel, waterMethod);
            describe(actual, "Geography - Shared water type method", declaration);
            var waters = new ClassSourcePanel();
            waters.offerMembershipTypePreview();
            waters.membershipTypePreviewEditable(true);
            waters.setProjectModel(waterModel);
            waters.setQueryRunner(new domain.workbench.execution.ui.SwingQueryRunner(new work.QueryContext(), null));
            waters.edit(bodyOfWater);
            waters.configurationEditor().tree().selectDetail(ClassConfigurationProjection.PRODUCTION);
            describe(actual, "Geography - Choose water type", waters);
            var bays = new wikidata.explore.query.result.MembershipTypePreview("Q39594", "Bay", false, 1, false,
                    List.of(new wikidata.explore.query.result.MembershipTypeCandidate.Member("Q38684", "Bay of Bengal")));
            describe(actual, "Geography - Preview water type members",
                    ClassSourcePanel.populationTypePreviewView("BodyOfWater", bays, true, () -> { }));
        });

        // A work's stories: the text source it reads, and the recipe that names it.
        GeneratedProjectModel stories = storiesProject();
        TextSourceEditorPanel text = new TextSourceEditorPanel();
        text.edit(stories, stories.textSources().getFirst());
        describe(actual, "Text source - TextSourceEditorPanel", text);
        var perseus = new domain.config.TextSource("Apollodorus (Frazer, 1921)");
        perseus.site(domain.config.TextSource.Site.PERSEUS);
        perseus.workQid("Q817383");
        perseus.pages(List.of("urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5"));
        text.browseChapters(() -> { });
        text.edit(stories, perseus);
        describe(actual, "Perseus text source - TextSourceEditorPanel", text);
        FieldSourcePanel storiesField = new FieldSourcePanel();
        storiesField.setProjectModel(stories);
        storiesField.edit(stories.findClass("Work").fields().getFirst());
        storiesField.selectConfigurationDetail(FieldConfigurationProjection.EVIDENCE);
        describe(actual, "Field section field-candidate-evidence - text passages", storiesField);

        var egypt = new domain.config.GeneratedProjectModelStore().load(
                new java.io.File("../data/wikidata/egyptiangods/egyptiangods.model.json"));
        var members = egypt.findClass("EgyptianDeityGroup").fields().stream()
                .filter(value -> value.name().equals("members")).findFirst().orElseThrow();
        FieldSourcePanel groupField = new FieldSourcePanel();
        groupField.setProjectModel(egypt);
        groupField.edit(members);
        describe(actual, "Corroborated membership policy - EgyptianDeityGroup.members", groupField);
        var infobox = groupField.configurationTree().nodes().stream().filter(node ->
                node.caption().equals("Wikipedia — Rendered infobox row links")).findFirst().orElseThrow();
        groupField.configurationTree().select(infobox.id());
        describe(actual, "Field section field-candidate-evidence - rendered infobox", groupField);

        GeneratedProjectModel graphProject = new GeneratedProjectModel();
        GeneratedClassModel position = new GeneratedClassModel("Position");
        GeneratedFieldModel jurisdiction = position.addField(
                "jurisdiction", FieldType.ENTITY, FieldCardinality.COLLECTION);
        jurisdiction.mapping().propertyPid("P1001");
        jurisdiction.mapping().propertyLabel("jurisdiction");
        jurisdiction.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        graphProject.rootClass(position);
        GeneratedClassModel relevance = new GeneratedClassModel("PositionRelevance");
        relevance.classKind(domain.config.ClassKind.GRAPH);
        graphProject.addClass(relevance);
        GraphConstraintsPanel graph = new GraphConstraintsPanel(graphProject);
        graph.edit(relevance);
        for (String section : List.of(
                domain.config.GraphConfigurationProjection.START,
                domain.config.GraphConfigurationProjection.PATH,
                domain.config.GraphConfigurationProjection.EDGE,
                domain.config.GraphConfigurationProjection.NODE,
                domain.config.GraphConfigurationProjection.EVIDENCE,
                domain.config.GraphConfigurationProjection.IDENTITY,
                domain.config.GraphConfigurationProjection.DISPLAY_NAME)) {
            if (!graph.selectConfigurationDetail(section)) {
                actual.append("== Graph section ").append(section)
                        .append(" - no node offers it ==\n\n");
                continue;
            }
            describe(actual, "Graph section " + section, graph);
        }
        relevance.graphSource(new GraphClassSource(new GraphDiscoveryConfiguration.StartNode(
                position.className(), NodeUse.INTERMEDIATE_ONLY),
                List.of(new GraphDiscoveryConfiguration.NextNode(new GraphRelation("wikidata", "P1365"),
                        GraphTraversalDirection.OUTGOING, NodeUse.CLASS_POPULATION, position.className(),
                        null, List.of(), GraphDiscoveryConfiguration.PopulationOperation.ADD, true)
                        .withMatchExpansion(new MatchExpansion(List.of(EntityRef.wikidata("Q1")),
                                1, MatchOutput.MATCHES_AND_DESCENDANTS, true)))));
        graph.edit(relevance);
        graph.selectAppliedNode(0);
        describe(actual, "Graph section match and depth", graph);

        var trees = new GeneratedProjectModelStore().load(Path.of("../data/wikidata/trees/trees.model.json").toFile());
        wikidata.ui.WikidataLabels.withCachedLabels(() -> {
            var population = new ClassSourcePanel();
            population.setProjectModel(trees);
            population.edit(trees.findClass("Tree"));
            population.configurationEditor().tree().selectDetail(ClassConfigurationProjection.PRODUCTION);
            describe(actual, "Trees population", population);
        });

        var backing = ClassConfigurationTreeTest.transformationProject();
        var output = backing.projectModel().findClass("SelectedPosition");
        var transform = new domain.transform.ui.TransformController(
                new domain.runtime.SnapshotDomain(List.of()), null);
        describeConfigurationHost(actual, "TransformApp", backing, output, transform,
                WorkbenchPurpose.TRANSFORM);
        describeConfigurationHost(actual, "DataSourceApp", backing, output, transform,
                WorkbenchPurpose.DATASOURCE);
        backing.projectModel().rootClass().fields().getFirst().mapping().propertyPid("P1082");
        domain.config.FieldSourceBindings.synchronizeForSave(backing.projectModel());
        var opened = new DelegatingDomainModel(transform.domain()) {
            @Override public <T extends DomainCapability> T capability(Class<T> type) {
                return type == ProjectBacking.class ? type.cast(backing) : super.capability(type);
            }
        };
        SwingUtilities.invokeAndWait(() -> {
            try (var unified = new UnifiedWorkbenchPanel(opened)) {
                find(unified, SingleRootClassModelPanel.class)
                        .selectField(backing.projectModel().rootClass().fields().getFirst());
                var editor = find(unified, FieldSourcePanel.class);
                editor.selectConfigurationDetail(FieldConfigurationProjection.PRIMARY);
                var tabs = find(unified, JTabbedPane.class,
                        pane -> "unified.action-tabs".equals(pane.getName()));
                describe(actual, "Unified Workbench / Configuration / Field source", unified);
                selectAction(tabs, "Datasource", "Field acquisition plan");
                describe(actual, "Unified Workbench / Datasource / Field acquisition plan", unified);

                tabs.setSelectedIndex(tabs.indexOfTab("Configuration"));
                find(unified, SingleRootClassModelPanel.class).selectClass(output);
                find(unified, ClassSourcePanel.class).configurationEditor().tree()
                        .selectDetail(ClassConfigurationProjection.TRANSFORMATION);
                describe(actual, "Unified Workbench / Configuration / Edit transformation", unified);
                tabs.setSelectedIndex(tabs.indexOfTab("Transform"));
                var transformActions = (WorkbenchActionResultNavigator) unified.transformView();
                selectAction(transformActions, "Preview population");
                describe(actual, "Unified Workbench / Transform / Preview population",
                        (Container) tabs.getSelectedComponent());

                selectAction(tabs, "Build", "Build project");
                describe(actual, "Unified Workbench / Build project", unified);
                find(unified, SingleRootClassModelPanel.class).selectConstruct(backing.projectModel());
                find(unified, AbstractButton.class, button -> "Edit build steps".equals(button.getText())).doClick(0);
                describe(actual, "Unified Workbench / Edit build steps", unified);
                find(unified, AbstractButton.class, button -> "Hide build steps".equals(button.getText())).doClick(0);
                for (String action : List.of("Run a single step", "Review graph decisions", "Run graph", "Saved instances")) {
                    selectAction(tabs, "Build", action);
                    describe(actual, "Unified Workbench / " + action, unified);
                }
            }
        });
    }

    private static void selectAction(JTabbedPane tabs, String title, String action) {
        tabs.setSelectedIndex(tabs.indexOfTab(title));
        selectAction((WorkbenchActionResultNavigator) tabs.getSelectedComponent(), action);
    }

    private static void selectAction(WorkbenchActionResultNavigator navigator, String caption) {
        var tree = navigator.tree();
        var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
        var node = Collections.list(root.depthFirstEnumeration()).stream()
                .map(DefaultMutableTreeNode.class::cast)
                .filter(candidate -> caption.equals(candidate.toString()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing action " + caption));
        tree.setSelectionPath(new TreePath(node.getPath()));
    }

    // --- the walk ---

    private static void describeConfigurationHost(StringBuilder out, String host,
            ClassConfigurationTreeTest.FixtureProject backing, GeneratedClassModel output,
            domain.transform.ui.TransformController controller, WorkbenchPurpose purpose) {
        try (var configuration = new ProjectConfigurationPanel(
                backing, controller, purpose, List.of(), output, () -> { })) {
            var source = find(configuration, ClassSourcePanel.class);
            source.configurationEditor().tree().selectDetail(
                    domain.config.ClassConfigurationProjection.TRANSFORMATION);
            describe(out, host + " configuration / Population transformation", configuration);
            var navigator = find(configuration, SingleRootClassModelPanel.class);
            navigator.selectField(backing.projectModel().rootClass().fields().getFirst());
            describe(out, host + " configuration / Field definition", configuration);
        }
    }

    private static void describeClass(StringBuilder out, String title, Container panel,
            ClassConfigurationEditor editor) {
        var tree = editor.tree();
        for (var section : tree.nodes()) {
            if (section.referenceTarget() != null) continue;
            tree.select(section.id());
            describe(out, title + " / " + section.caption(), panel);
        }
    }

    private static void describe(StringBuilder out, String title, Container panel) {
        out.append("== ").append(title).append(" ==\n");
        walk(out, panel, 1);
        out.append('\n');
    }

    private static void walk(StringBuilder out, Container container, int depth) {
        for (Component child : container.getComponents()) {
            if (!child.isVisible()) continue;
            String line = describe(child);
            int next = depth;
            if (line != null) {
                out.append("  ".repeat(depth)).append(line).append('\n');
                next = depth + 1;
            }
            if (child instanceof Container nested) walk(out, nested, next);
        }
    }

    /** The assembled pieces, named — the thing the four editors are made OF. */
    private static final List<String> PIECES = List.of(
            "ClassHeaderEditor", "TripleEditor", "EntityEndEditor",
            "ClassIdentityEditor", "DisplayNameEditor", "OrderedChoiceList");

    private static String describe(Component component) {
        String piece = component.getClass().getSimpleName();
        if (PIECES.contains(piece)) {
            String box = titledBorder(component);
            return "piece: " + piece + (box == null ? "" : "  [" + box + "]");
        }
        String box = titledBorder(component);
        if (box != null) return "box: " + box;
        // An id editor paints its ids as rows; what it holds is its storage (#404).
        if (component instanceof TextBackedEditor backed) {
            return "ids: [" + plain(backed.storage().getText()) + "]"
                    + (backed.storage().isEditable() ? "" : "  (read-only)");
        }
        // Ids render as links reading "label (Q5)" (#404); the dump shows what a reader
        // sees. Offline there are no labels, so it shows the ids themselves.
        if (component instanceof wikidata.ui.WikidataIdText links) {
            String text = links.shownText().strip();
            return text.isBlank() ? null
                    : (links.followsField() ? "links: " : "label: ") + text;
        }
        if (component instanceof JLabel label) {
            String text = plain(label.getText());
            return text.isBlank() ? null : "label: " + text;
        }
        if (component instanceof AbstractButton button) {
            // A combo's own arrow is not a control anyone configures.
            String text = plain(button.getText());
            if (text.isBlank()) return null;
            return (button.getClass().getSimpleName().equals("JCheckBox")
                    ? "check: " : "button: ") + text
                    + (button.isEnabled() ? "" : "  (disabled)");
        }
        if (component instanceof JComboBox<?> combo) {
            return "combo: " + combo.getItemCount() + " item(s)"
                    + (combo.isEnabled() ? "" : "  (disabled)");
        }
        if (component instanceof JTextField field) {
            return "text: [" + plain(field.getText()) + "]"
                    + (field.isEnabled() ? "" : "  (disabled)");
        }
        if (component instanceof JTextArea area) {
            if ("load.instances.status".equals(area.getName())) return "label: " + plain(area.getText());
            return "field.acquisition.plan".equals(area.getName())
                    ? "plan: " + plain(area.getText()).replaceAll("\\s+", " ")
                    : "textarea";
        }
        if (component instanceof JTabbedPane tabs && "unified.action-tabs".equals(tabs.getName())) {
            return "tabs: " + IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt)
                    .toList() + " (selected: " + tabs.getTitleAt(tabs.getSelectedIndex()) + ")";
        }
        if (component instanceof JList<?> list) {
            return javax.swing.SwingUtilities.getAncestorNamed("field.source.relatedRanking", list) != null
                    || javax.swing.SwingUtilities.getAncestorNamed("field.source.parentRankLimits", list) != null
                    ? rankingList(list) : "list";
        }
        return null;
    }


    private static <T> String rankingList(JList<T> list) {
        return "list: " + IntStream.range(0, list.getModel().getSize()).mapToObj(index -> {
            Component cell = list.getCellRenderer().getListCellRendererComponent(
                    list, list.getModel().getElementAt(index), index, false, false);
            return cell instanceof JLabel label ? plain(label.getText()) : "";
        }).toList();
    }

    private static String titledBorder(Component component) {
        if (!(component instanceof javax.swing.JComponent widget)) return null;
        if (widget.getBorder() instanceof TitledBorder titled) {
            String title = plain(titled.getTitle());
            return title.isBlank() ? null : title;
        }
        return null;
    }

    private static <T extends Component> T find(Container root, Class<T> type) {
        return find(root, type, ignored -> true);
    }

    private static <T extends Component> T find(Container root, Class<T> type, Predicate<T> match) {
        for (Component child : root.getComponents()) {
            if (type.isInstance(child) && match.test(type.cast(child))) return type.cast(child);
            if (child instanceof Container nested) {
                T found = find(nested, type, match);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Swing labels carry HTML; the layout is about the words, not the markup. */
    private static String plain(String text) {
        if (text == null) return "";
        return text.replaceAll("<[^>]*>", " ").replaceAll("&mdash;", "-")
                .replaceAll("&rarr;", "->").replaceAll("&amp;", "&")
                .replaceAll("\\s+", " ").trim();
    }

    // --- one class of every kind ---

    private static GeneratedProjectModel storiesProject() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel work = new GeneratedClassModel("Work");
        project.rootClass(work);
        GeneratedClassModel character = new GeneratedClassModel("Character");
        project.addClass(character);
        GeneratedClassModel story = new GeneratedClassModel("Story");
        story.classKind(domain.config.ClassKind.SOURCE);
        project.addClass(story);
        story.addField("title", FieldType.TEXT, FieldCardinality.SINGLE);
        story.addField("text", FieldType.TEXT, FieldCardinality.SINGLE);
        story.addField("work", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Work");
        story.addField("characters", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Character");
        GeneratedFieldModel storiesField = work.addField(
                "stories", FieldType.ENTITY, FieldCardinality.COLLECTION);
        storiesField.entityClassName("Story");
        domain.config.TextSource text = new domain.config.TextSource("Prose Edda (Brodeur, 1916)");
        text.workQid("Q205882");
        text.pages(List.of("The Prose Edda (1916 translation by Arthur Gilchrist Brodeur)/Gylfaginning"));
        project.addTextSource(text);
        domain.config.FieldSourceBindings.put(storiesField, new domain.datasource.api.SourceBinding(
                domain.datasource.api.SourceBindingTarget.fieldValue("Work", "stories",
                        domain.datasource.api.SourceBindingSlot.CANDIDATE_EVIDENCE),
                new domain.datasource.api.SourceRecipe(
                        TextDatasourceProvider.ID,
                        TextDatasourceProvider.TEXT_PASSAGE_INSTANCES,
                        java.util.Map.of(
                                TextDatasourceProvider.TEXT_SOURCES,
                                text.declarationId(),
                                TextDatasourceProvider.PASSAGE_TEXT_FIELD, "text",
                                TextDatasourceProvider.PASSAGE_SOURCE_FIELD, "work",
                                TextDatasourceProvider.PASSAGE_TITLE_FIELD, "title",
                                TextDatasourceProvider.PASSAGE_REFERENCES_FIELD,
                                "characters"))));
        return project;
    }

    private static GeneratedProjectModel project() {
        GeneratedProjectModel project = new GeneratedProjectModel();

        GeneratedClassModel person = new GeneratedClassModel("Person");
        person.membership(EntityBound.relation("P31", List.of("Q5"), false));
        GeneratedFieldModel birthDate = person.addField(
                "birthDate", FieldType.DATE, FieldCardinality.SINGLE);
        birthDate.mapping().propertyPid("P569");
        birthDate.mapping().propertyLabel("date of birth");
        birthDate.mapping().direction(RuleDirection.ROOT_TO_ITEM);
        project.addClass(person);

        GeneratedClassModel award = new GeneratedClassModel("Award");
        StatementClassSource statement = new StatementClassSource("Person", "P166");
        statement.objectBound(EntityBound.explicit(List.of("Q35637")));
        award.statementSource(statement);
        award.addField("category", FieldType.ENTITY, FieldCardinality.SINGLE)
                .mapping().productionKind(FieldProductionKind.STATEMENT_OBJECT);
        project.addClass(award);

        GeneratedClassModel name = new GeneratedClassModel("Name");
        name.ownedClass(true);
        name.addField("given", FieldType.STRING, FieldCardinality.SINGLE);
        project.addClass(name);
        GeneratedFieldModel site = person.addField(
                "structuredName", FieldType.ENTITY, FieldCardinality.SINGLE);
        site.entityClassName("Name");
        site.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);

        GeneratedClassModel prize = new GeneratedClassModel("Prize");
        prize.aggregateSource(new AggregateClassSource("Award", "awards"));
        prize.addField("awards", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Award");
        project.addClass(prize);

        project.rootClass(person);
        return project;
    }
}
