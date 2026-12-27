package domain.workbench.execution.ui;

import domain.testing.SavedDomainSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import javax.imageio.ImageIO;
import javax.swing.JLabel;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerationResultSourceLinkTest {
    private static final SavedDomainSnapshot NOBEL = SavedDomainSnapshot.local("nobelprizes");

    static boolean nobelSnapshotPresent() {
        return NOBEL.exists();
    }

    @Test void resultCardsLeaveTheTitleForTheConfiguredDisplayLabel() {
        var statement = new domain.runtime.WikidataDynamicObject(
                "modeled-key", "Nomination");
        statement.wikidataStatementSources(List.of(
                new domain.provenance.WikidataStatementSource(
                        "Q28$67ADCA97-2FF9-43AD-A4DC-0349086680AC",
                        "Q28", "P1411", "Q103916", "Best Actor")));

        var card = GenerationWorkflows.instanceCards(List.of(statement)).getFirst();

        assertNull(card.decoration().get());
        assertEquals("Nomination", card.view().getDisplayName());
        assertEquals("Q28 — P1411 → Best Actor (Q103916)",
                ((domain.provenance.WikidataStatementSource)
                        assertInstanceOf(List.class,
                                objectview.field.FieldSet.of(statement)
                                        .read("wikidataStatements"))
                                .getFirst()).getDisplayName());
    }

    @Test void severalStatementSourcesCannotSqueezeOutTheDisplayLabel() throws Exception {
        var record = new domain.runtime.WikidataDynamicObject(
                "modeled-key", "Le Duc Tho — Nobel Peace Prize");
        record.wikidataStatementSources(List.of(
                new domain.provenance.WikidataStatementSource(
                        "Q1$a", "Q1", "P166", "Q35637", "Nobel Peace Prize"),
                new domain.provenance.WikidataStatementSource(
                        "Q2$b", "Q2", "P166", "Q35637", "Nobel Peace Prize")));
        objectview.render.Card[] rendered = new objectview.render.Card[1];

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            rendered[0] = new objectview.render.Card(
                    record, objectview.viewconfig.ViewConfig.of(record.getClass()),
                    new objectview.render.RenderContext(), false);
            rendered[0].setSize(260, 160);
            layoutTree(rendered[0]);
        });

        JLabel title = findLabel(rendered[0], record.getDisplayName());
        assertNotNull(title);
        assertTrue(title.getWidth() > 0,
                "the configured display label keeps title space");
    }

    @EnabledIf("nobelSnapshotPresent")
    @Test void savedMultiLaureateNobelCardKeepsItsLabelAndSourceField()
            throws Exception {
        var storedRecord = NOBEL.loadObjects().stream()
                .filter(value -> "LaureatesWithMotivation".equals(value.typeName()))
                .filter(value -> "Le Duc Tho — Nobel Peace Prize"
                        .equals(value.getDisplayName()))
                .findFirst().orElseThrow();
        assertEquals(2, assertInstanceOf(List.class, storedRecord.get("laureates")).size(),
                "the fixture is the reported multi-laureate record");

        var model = NOBEL.loadModel();
        var product = domain.compile.transform.ProductCompiler.compile(
                model, new java.util.ArrayList<>(List.of(storedRecord)));
        var controller = new domain.transform.ui.TransformController(product, null);
        objectview.Viewable record = storedRecord;

        objectview.field.FieldSet fields = objectview.field.FieldSet.of(record);
        Object sourceValue = fields.read("wikidataStatements");
        assertEquals(2, assertInstanceOf(List.class, sourceValue).size());
        assertNull(fields.field("wikidataStatements"));
        assertEquals(objectview.field.FieldRole.PROVENANCE,
                domain.provenance.InstanceSources.backing(fields).field("wikidataStatements").role());

        objectview.render.Card[] rendered = new objectview.render.Card[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            objectview.render.RenderContext context =
                    new objectview.render.RenderContext();
            context.setValueLinker(wikidata.ui.WikidataLinks.valueLinker());
            context.setFieldSchemaResolver(value ->
                    controller.renderedFieldSchema(value, record.typeName()));
            var wikidata = assertInstanceOf(objectview.Viewable.class, assertInstanceOf(List.class,
                    fields.read(domain.provenance.InstanceSources.FIELD)).getFirst());
            context.setExpanded(wikidata, true);
            var evidence = objectview.field.FieldSet.of(wikidata).read("wikidataStatements");
            context.setCollectionExpanded(evidence, true);
            for (Object source : assertInstanceOf(List.class, evidence)) context.setExpanded(source, true);
            // Provenance is inspectable: a default shows each source's caption, and
            // ticking the statement's fields shows them below it.
            objectview.viewconfig.ViewConfig statement =
                    objectview.viewconfig.ViewConfig.leaf();
            for (String field : List.of("@view:display", "statementSubject",
                    "statementProperty", "statementObject", "statementValue", "guid",
                    "statementJson")) {
                statement.addField(field, objectview.viewconfig.ViewConfig.leaf());
            }
            objectview.viewconfig.ViewConfig config =
                    objectview.viewconfig.ViewConfig.of(record.getClass());
            var sources = objectview.viewconfig.ViewConfig.leaf();
            sources.addField("caption", objectview.viewconfig.ViewConfig.leaf());
            sources.addField("wikidataStatements", statement);
            config.addField(domain.provenance.InstanceSources.FIELD, sources);
            rendered[0] = new objectview.render.Card(record, config, context, false);
            rendered[0].setOpaque(true);
            rendered[0].setBackground(java.awt.Color.WHITE);
            java.awt.Dimension preferred = rendered[0].getPreferredSize();
            rendered[0].setSize(Math.max(720, preferred.width), preferred.height);
            layoutTree(rendered[0]);
        });

        JLabel title = findLabel(rendered[0], record.getDisplayName());
        assertNotNull(title, "the configured display label is the card header");
        assertTrue(title.getWidth() > 0,
                "the configured display label keeps title space");
        assertNotNull(findField(rendered[0], "wikidataStatements"),
                "provenance is an ordinary expandable field below the header");
        assertNotNull(findField(rendered[0], "statementSubject"));
        assertNotNull(findField(rendered[0], "statementProperty"));
        assertNotNull(findField(rendered[0], "statementObject"));
        assertNull(findField(rendered[0], "statementValue"));
        assertNotNull(findField(rendered[0], "guid"));
        assertNotNull(findField(rendered[0], "statementJson"));

        File artifact = new File(
                "target/ui-artifacts/nobel-multi-laureate-source.png");
        assertTrue(artifact.getParentFile().mkdirs()
                        || artifact.getParentFile().isDirectory());
        BufferedImage image = new BufferedImage(
                rendered[0].getWidth(), rendered[0].getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        rendered[0].printAll(graphics);
        graphics.dispose();
        ImageIO.write(image, "png", artifact);
    }

    @EnabledIf("nobelSnapshotPresent")
    @Test void savedMultiLaureateRecordIsFoundByEveryLaureatesDisplayName()
            throws Exception {
        var loaded = new domain.runtime.WikidataDynamicObjectJsonStore()
                .loadAllWithFieldGraph(NOBEL.file());
        domain.DomainModel domain = new domain.runtime.SnapshotDomain(
                loaded.objects(), loaded.fieldGraph());
        List<objectview.Viewable> records = domain.instances().stream()
                .filter(value -> "LaureatesWithMotivation".equals(value.typeName()))
                .map(objectview.Viewable.class::cast)
                .toList();
        objectview.Viewable medicine1974 = records.stream()
                .filter(value -> "George Emil Palade — Nobel Prize in Physiology or Medicine"
                        .equals(value.getDisplayName()))
                .findFirst().orElseThrow();

        objectview.viewconfig.FieldTypeSource schema =
                domain.fieldTypes("LaureatesWithMotivation");
        objectview.viewconfig.FieldTypeSource laureateSchema =
                schema.field("laureates").nested();
        String display = laureateSchema.fieldNames().stream()
                .filter(name -> laureateSchema.field(name).role()
                        == objectview.field.FieldRole.DISPLAY)
                .findFirst().orElse(
                        objectview.field.ViewableContractFieldSet.DISPLAY_KEY);
        objectview.viewconfig.ViewConfig laureate = new objectview.viewconfig.ViewConfig();
        laureate.setAllFields(false);
        laureate.addField(display, objectview.viewconfig.ViewConfig.leaf());
        objectview.viewconfig.ViewConfig search = new objectview.viewconfig.ViewConfig();
        search.setAllFields(false);
        search.addField("laureates", laureate);

        var paths = selectedPaths(
                search, schema, true);
        var hits = new objectview.search.SearchAndSort().searchViewablesByPath(
                records, List.of("duve"), paths, false);

        assertTrue(hits.values().stream().flatMap(List::stream)
                        .anyMatch(value -> value == medicine1974),
                "laureates → Display label searches every member of the list");
    }

    @EnabledIf("nobelSnapshotPresent")
    @Test void savedRequiredYearExcludesOnlyIncompleteAwardRecords()
            throws Exception {
        var objects = NOBEL.loadObjects();

        List<domain.runtime.WikidataDynamicObject> awardRecords = objects.stream()
                .filter(value -> "LaureatesWithMotivation".equals(value.typeName()))
                .toList();
        assertEquals(714, awardRecords.size());
        assertTrue(awardRecords.stream().noneMatch(value -> {
            Object year = value.get("year");
            return year == null || year.toString().isBlank();
        }), "Expectation REQUIRED removes every award record without a year");

        assertTrue(objects.stream().anyMatch(value ->
                        "Q56509417".equals(value.getIdentifier())),
                "dropping an invalid award record must not erase its source entity");
        assertTrue(objects.stream().anyMatch(value ->
                        "Q629583".equals(value.getIdentifier())),
                "dropping an invalid award record must not erase its source entity");
    }

    @Test void restoredSelfReferenceDecisionLinksToItsStatementSource() {
        String statement = "Q28$67ADCA97-2FF9-43AD-A4DC-0349086680AC";
        var source = new domain.provenance.WikidataStatementSource(
                statement, "Q28", "P1411", "Q103916", "Best Actor");
        var ledger = new domain.compile.transform.SelfReferenceLedger(true, List.of(
                new domain.compile.transform.SelfReferenceLedger.Entry(
                        domain.compile.transform.SelfReferenceLedger.Decision.KEPT,
                        "Nomination", statement, "Nomination", "", "",
                        List.of("category"), "no witness", source, null)));
        var effects = domain.build.RuleEffects.fromRun(
                List.of(),
                domain.build.GenerationRun.SelfReferenceAudit.restored(ledger),
                domain.build.GenerationRun.OwnedCompositionAudit.notRun(),
                domain.build.GenerationRun.KindClassificationAudit.notRun(),
                domain.build.GenerationRun.ProjectionAudit.notRun());
        var decision = effects.getFirst().instances().getFirst();

        var card = GenerationWorkflows.instanceCards(List.of(decision)).getFirst();

        assertEquals(statement, decision.getIdentifier());
        assertNull(card.decoration().get());
        assertEquals(source,
                domain.provenance.InstanceSources.backing(decision).read("wikidataSource"));
    }

    private static JLabel findLabel(java.awt.Component root, String text) {
        if (root instanceof JLabel label && text.equals(label.getText())) return label;
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                JLabel found = findLabel(child, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static javax.swing.JComponent findField(
            java.awt.Component root, String fieldName) {
        if (root instanceof javax.swing.JComponent component
                && fieldName.equals(component.getClientProperty(
                objectview.field.FieldProperties.FIELD_NAME_PROPERTY))) {
            return component;
        }
        if (root instanceof java.awt.Container container) {
            for (java.awt.Component child : container.getComponents()) {
                javax.swing.JComponent found = findField(child, fieldName);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void layoutTree(java.awt.Container container) {
        container.doLayout();
        for (java.awt.Component child : container.getComponents()) {
            if (child instanceof java.awt.Container nested) layoutTree(nested);
        }
    }

    // The selection's value paths (LiteralPaths.selection) against a class, sample or
    // schema shape; the old collectors each read the shorthand themselves.
    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.viewconfig.ViewConfig config, boolean excludeMedia) {
        return objectview.plan.LiteralPaths.selection(config,
                objectview.plan.TypeShape.ofClass(config.getCls()), excludeMedia);
    }

    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.Viewable sample, objectview.viewconfig.ViewConfig config,
            boolean excludeMedia) {
        return objectview.plan.LiteralPaths.selection(config,
                objectview.plan.TypeShape.of(sample, null, null), excludeMedia);
    }

    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.viewconfig.ViewConfig config,
            objectview.viewconfig.FieldTypeSource schema, boolean excludeMedia) {
        return objectview.plan.LiteralPaths.selection(config,
                objectview.plan.TypeShape.of(schema), excludeMedia);
    }

    private static java.util.List<objectview.field.ViewableFieldPaths.PathInfo> selectedPaths(
            objectview.viewconfig.ViewConfig config) {
        return selectedPaths(config, true);
    }
}
