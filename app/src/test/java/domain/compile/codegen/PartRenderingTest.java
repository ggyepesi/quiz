package domain.compile.codegen;

import aux.FlexibleDate;
import domain.build.DomainFinalization;
import domain.build.GenerationQualityTracker;
import domain.build.SemanticConvergence;
import domain.compile.transform.ProductCompiler;
import domain.datasource.Datasources;
import domain.datasource.schema.FieldType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import objectview.render.TextBlock;
import objectview.render.TextRow;
import objectview.view.SearchableView;
import objectview.viewconfig.ViewConfig;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;
import domain.config.*;
import domain.compile.transform.OwnedComponents;
import domain.compile.transform.ReferentKindClassifier;
import domain.compile.transform.SnapshotEntityKindClassifier;
import domain.compile.ProjectModelCompiler;
import wikidata.api.FakeWikidataApiClient;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A part takes its owner's display name, and the owner still keeps its own heading.
 *
 * <p>Those two together are the case worth guarding. While a part was named "owner —
 * site" the names could not collide; now they are the same string, so a renderer that
 * suppressed a heading by comparing it with a child's would drop the owner's title —
 * which is the objection the old naming convention existed to avoid. Inside its owner
 * the part shows no heading of its own, and the owner's survives.
 */
class PartRenderingTest {

    @Test void aPartTakesItsOwnersNameAndTheOwnerKeepsItsHeading() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        project.name("people");
        GeneratedClassModel person = new GeneratedClassModel("Person");
        GeneratedFieldModel site = person.addField(
                "birthName", FieldType.ENTITY, FieldCardinality.SINGLE);
        site.entityClassName("BirthName");
        site.renderMode(FieldRenderMode.INLINE);
        site.mapping().productionKind(FieldProductionKind.OWNED_COMPONENT);
        GeneratedClassModel birthName = new GeneratedClassModel("BirthName");
        birthName.ownedClass(true);
        birthName.addField("familyName", FieldType.STRING, FieldCardinality.SINGLE)
                .mapping().propertyPid("P734");
        project.rootClass(person);
        project.addClass(birthName);

        WikidataDynamicObject source = new WikidataDynamicObject("Q42", "Douglas Adams");
        source.type("Person");
        source.typeKey("Person");
        OwnedComponents.apply(project, List.of(source), null, null);
        WikidataDynamicObject component =
                (WikidataDynamicObject) source.get("birthName");
        component.put("familyName", "Adams");

        assertEquals("Douglas Adams", component.getDisplayName(),
                "the owner's name is the default; which component it is, its class and "
                        + "production site already say");
        assertTrue(component.isPart());

        try (GeneratedViewableRuntime runtime =
                     new GeneratedViewableRuntimeBuilder().build(project)) {
            Viewable mapped = (Viewable) new GeneratedViewableMapper(runtime)
                    .mapRoots(List.of(source)).getFirst();
            Viewable part = (Viewable) read(mapped, "birthName");
            assertNotNull(part);
            assertTrue(part.isPart(), "the mapped instance carries the declaration too");
            assertTrue(objectview.ViewableAdapter.isInline(
                            mapped.getClass().getDeclaredField("birthName")),
                    "owned value fields retain their configured inline semantics");

            Card[] card = new Card[1];
            javax.swing.SwingUtilities.invokeAndWait(() -> card[0] = new Card(
                    mapped, ViewConfig.of(mapped.getClass()),
                    new RenderContext(List.of(mapped)), false));
            assertEquals("Douglas Adams", card[0].getTitle(),
                    "the owner keeps its own heading even though its part now carries "
                            + "the same name");

            ViewConfig selectedAsWhole = ViewConfig.leaf();
            selectedAsWhole.setCls((Class<? extends Viewable>) mapped.getClass());
            ViewConfig everyPartField = ViewConfig.leaf();
            everyPartField.setAllFields(true);
            selectedAsWhole.addField("birthName", everyPartField);
            Card[] whole = new Card[1];
            javax.swing.SwingUtilities.invokeAndWait(() -> whole[0] = new Card(
                    mapped, selectedAsWhole,
                    new RenderContext(List.of(mapped)), false));
            assertTrue(whole[0].hasRenderedConfiguredContent(),
                    "an undrilled inline selection renders the owned value's fields");
        }
    }

    @Test void mammalDiscoveryShowsItsDetailsInTheOwnerCardByDefault() throws Exception {
        var project = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mammals/mammals.model.json"));
        var lion = new WikidataDynamicObject("Q140", "Lion");
        lion.type("Mammal");
        var linnaeus = new WikidataDynamicObject("Q1043", "Carl Linnaeus");
        linnaeus.type("Person");
        var coauthor = new WikidataDynamicObject("Q1", "Another author");
        coauthor.type("Person");
        var pool = new ArrayList<>(List.of(lion, linnaeus, coauthor));
        OwnedComponents.apply(project, List.of(lion), null, null).addTo(pool);
        var discovery = (WikidataDynamicObject) lion.get("discovery");
        discovery.put("date", new FlexibleDate(1758));
        discovery.put("discoverers", List.of(linnaeus, coauthor));

        try (var runtime = new GeneratedViewableRuntimeBuilder().build(project)) {
            var generated = new GeneratedViewableMapper(runtime).mapRoots(pool);
            SwingUtilities.invokeAndWait(() -> assertDiscoveryCard(new Card(generated.getFirst(), null,
                    new RenderContext(generated), false)));
        }

        var domain = ProductCompiler.compile(project, pool);
        SwingUtilities.invokeAndWait(() -> {
            var context = new RenderContext(List.of(lion, linnaeus, coauthor));
            context.setSchemas(domain::fieldSchema);
            var view = SearchableView.builder(List.of(lion))
                    .sample(domain.configSample("Mammal"))
                    .fieldTypes(domain.fieldTypes("Mammal"))
                    .renderContext(context).build();
            try {
                var config = view.configState().view().getFieldConfig("discovery");
                assertNotNull(config);
                assertFalse(config.hasField("owner"));
                assertFalse(config.hasField(FieldSet.of(discovery).displayField().name()));
                var card = (Card) view.cardList().getVirtualList().buildIfNeeded(lion);
                assertDiscoveryCard(card);
            } finally {
                view.dispose();
            }
        });
    }

    @Test void mammalDiscovererInheritsPersonFieldsAndLinksToTheDiscoveredMammal(@TempDir File directory)
            throws Exception {
        var project = new GeneratedProjectModelStore().load(new File(
                "../data/wikidata/mammals/mammals.model.json"));
        var discovered = new WikidataDynamicObject("Q173651", "African wild dog");
        discovered.type("Mammal");
        var person = new WikidataDynamicObject("Q31621", "Coenraad Jacob Temminck");
        person.type("Discoverer");
        var pool = new ArrayList<>(List.of(discovered));
        OwnedComponents.apply(project, pool, null, null).addTo(pool);
        var part = (WikidataDynamicObject) discovered.get("discovery");
        part.put("discoverers", List.of(person));

        var source = new FakeWikidataApiClient()
                .entity(person.qid(), person.getDisplayName(),
                        Map.of("P31", List.of("Q5"), "P734", List.of("Q1")))
                .entity("Q1", "Temminck");
        assertEquals(1, ReferentKindClassifier.apply(project, pool, source, null).classified());
        assertEquals("MammalDiscoverer", person.typeName());
        assertEquals(0, SnapshotEntityKindClassifier.apply(project, pool, pool, null).classified());
        var compiled = ProjectModelCompiler.compile(project);
        SemanticConvergence.apply(project, pool, source, null, List.of(), new GenerationQualityTracker(),
                ModelSourceExecutionPlan.compileStored(project, Datasources.standard()));
        assertEquals("MammalDiscoverer", person.typeName(),
                "the Person admission reached through the structured name keeps the narrower representation");
        assertEquals("MammalDiscoverer", person.typeKey());
        DomainFinalization.apply(project, compiled, pool, List.of(), source, null);
        assertTrue(pool.stream().anyMatch(value -> value == person), "the discoverer has a top-level card");
        assertSame(discovered, ((List<?>) person.get("discoveries")).getFirst());

        var snapshot = new File(directory, "mammals.snapshot.json");
        var store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(pool, snapshot, project);
        var saved = store.loadAll(snapshot);
        var savedPerson = saved.stream().filter(value -> value.typeName().equals("MammalDiscoverer"))
                .findFirst().orElseThrow();
        var savedMammal = saved.stream().filter(value -> value.typeName().equals("Mammal"))
                .findFirst().orElseThrow();
        assertSame(savedMammal, ((List<?>) savedPerson.get("discoveries")).getFirst());

        var domain = ProductCompiler.compile(project, saved);
        assertTrue(domain.isInstanceOf(savedPerson, "Person"));
        assertTrue(domain.fieldTypes("MammalDiscoverer").fieldNames().contains("structuredName"));
        assertFalse(domain.fieldTypes("Person").fieldNames().contains("discoveries"));
        var focused = new AtomicReference<Object>();
        SwingUtilities.invokeAndWait(() -> {
            var context = new RenderContext(List.of(savedMammal, savedPerson)) {
                @Override public boolean focusTopLevel(Object target, Component source) {
                    focused.set(target);
                    return true;
                }
            };
            context.setSchemas(domain::fieldSchema);
            var view = SearchableView.builder(List.of(savedPerson))
                    .sample(domain.configSample("MammalDiscoverer"))
                    .fieldTypes(domain.fieldTypes("MammalDiscoverer"))
                    .renderContext(context).build();
            try {
                var card = view.cardList().getVirtualList().buildIfNeeded(savedPerson);
                var row = components(card).filter(ReferenceRow.class::isInstance)
                        .map(ReferenceRow.class::cast)
                        .filter(link -> link.represents(FieldPath.of("discoveries")))
                        .findFirst().orElseThrow();
                assertTrue(row.matchesRenderedText(List.of("African wild dog"), true));
                assertTrue(row.getToolTipText().contains("jump to its card"));
                row.setSize(400, 40);
                var click = new Point(150, 12);
                row.beginSelection(click);
                row.endSelection(click);
                assertSame(savedMammal, focused.get());
            } finally {
                view.dispose();
            }
        });
    }

    private static void assertDiscoveryCard(Card card) {
        assertEquals("Lion", card.getTitle());
        var components = components(card).toList();
        var date = FieldPath.parse("discovery.date");
        assertTrue(components.stream().anyMatch(component ->
                component instanceof TextBlock block && block.hasMatchingRow(date, List.of("1758"))
                        || component instanceof TextRow row && row.represents(date)
                        && row.matchesRenderedText(List.of("1758"), true)));
        for (String discoverer : List.of("Carl Linnaeus", "Another author")) {
            assertTrue(components.stream().filter(TextRow.class::isInstance)
                    .map(TextRow.class::cast).anyMatch(row ->
                            row.matchesRenderedText(List.of(discoverer), true)), discoverer);
        }
        assertFalse(components.stream().filter(TextRow.class::isInstance)
                .map(TextRow.class::cast).anyMatch(row -> row.represents(FieldPath.parse("discovery.owner"))));
        assertFalse(components.stream().filter(TextRow.class::isInstance)
                .map(TextRow.class::cast).anyMatch(row -> row.represents(FieldPath.of("discovery"))
                        && row.matchesRenderedText(List.of("Lion"), true)));
    }

    private static Stream<Component> components(Component component) {
        return component instanceof Container container
                ? Stream.concat(Stream.of(component), Arrays.stream(container.getComponents())
                        .flatMap(PartRenderingTest::components))
                : Stream.of(component);
    }

    private static Object read(Object owner, String field) {
        objectview.field.FieldSet set = ((Viewable) owner).fields();
        for (objectview.field.FieldRef ref : set.fields()) {
            if (ref.name().equalsIgnoreCase(field)) return set.read(ref.name());
        }
        return null;
    }
}
