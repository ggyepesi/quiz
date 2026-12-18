package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.build.NameCollisions;
import domain.config.GeneratedProjectModelStore;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import domain.transform.ui.ReflectionDomain;
import domain.workbench.execution.NameCollision;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.FieldProperties;
import objectview.render.Card;
import objectview.render.ReferenceRow;
import objectview.render.RenderContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static domain.workbench.execution.ui.NameCollisionInspectionTest.components;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameCollisionComparisonTest {
    @Test void actualCardsAreSideBySideAndUsedByLinksNavigateToTheirOwners() throws Exception {
        var first = new Item("Q1", "Shared", "Settlement");
        var second = new Item("Q2", "Shared", "Settlement");
        var otherType = new Item("Q1", "Shared", "Other");
        var country = new ReferringCountry(first, second, otherType);
        var domain = new ReflectionDomain(List.of(first, second, country, otherType));
        var selected = new AtomicReference<Object>();
        var navigation = new RenderContext() {
            @Override public boolean focusTopLevel(Object target, Component origin) {
                selected.set(target);
                return true;
            }
        };
        var collision = new NameCollision("Settlement", "Shared", List.of(first, second));
        inspect(domain, List.of(collision), navigation, panel -> {
            var cards = components(panel, Card.class);
            assertEquals(List.of(first, second), cards.stream().map(Card::getViewable).toList());
            var comparison = namedPanel(panel, "nameCollisions.cards");
            assertEquals(comparison.getComponent(0).getY(), comparison.getComponent(1).getY());
            assertTrue(comparison.getComponent(0).getX() < comparison.getComponent(1).getX());
            assertEquals(Set.of("Capitals", "Settlements"), Set.copyOf(linkFields(comparison.getComponent(0))));
            assertEquals(List.of("Settlements"), linkFields(comparison.getComponent(1)),
                    "A repeated link counts once and a different class with the same ID does not match.");
            var link = links(comparison.getComponent(0)).getFirst();
            Point click = new Point(link.getWidth() - 10, 8);
            link.beginSelection(click);
            link.endSelection(click);
            assertSame(country, selected.get());
        });
    }

    @Test
    @EnabledIfSystemProperty(named = "cross.domain.saved", matches = "true")
    void savedCountriesShowsDifferentKingstonOwnersAndTheSameCaliOwner() throws Exception {
        var storage = DomainStorage.in(Path.of("../data/wikidata").toFile());
        var model = new GeneratedProjectModelStore().load(storage.modelFile("Countries"));
        var domain = DomainCatalog.runBacked(storage).stream()
                .filter(entry -> entry.name().equals("Countries")).findFirst().orElseThrow().opener().open();
        var instances = domain.instances().stream().filter(WikidataDynamicObject.class::isInstance)
                .map(WikidataDynamicObject.class::cast).toList();
        var classes = NameCollisions.classes(NameCollisions.detect(instances, model),
                NameCollisions.Meaning.ENTITY_AMBIGUITY);
        var settlements = classes.stream().filter(type -> type.className().equals("Settlement"))
                .findFirst().orElseThrow();
        var collisions = settlements.collisions().stream().filter(group -> Set.of("Kingston", "Cali").contains(group.name()))
                .map(group -> new NameCollision("Settlement", group.name(), domain.instancesOf("Settlement")
                        .stream().filter(member -> group.ids().contains(member.getIdentifier())).toList()))
                .toList();
        assertEquals(2, collisions.size());

        var reached = new AtomicReference<Viewable>();
        var navigation = new RenderContext() {
            @Override public boolean focusTopLevel(Object target, Component origin) {
                reached.set((Viewable) target);
                return true;
            }
        };
        inspect(domain, collisions, navigation, panel -> {
            assertEquals("Cali", panel.selectedCollision().name());
            var cali = columnsById(panel);
            assertEquals(Set.of("Q51103", "Q23696223"), cali.keySet());
            for (var column : cali.values()) {
                assertEquals(List.of("Largest Settlements"), linkFields(column));
                assertEquals(List.of("Colombia"), linkNames(column));
            }

            var kingston = collisions.stream().filter(collision -> collision.name().equals("Kingston"))
                    .findFirst().orElseThrow();
            panel.selectForInspection(kingston);
            layout(panel);
            var columns = columnsById(panel);
            assertEquals(Set.of("Q30963", "Q34692"), columns.keySet());
            assertNotSame(columns.get("Q30963"), columns.get("Q34692"));
            for (var column : columns.values()) {
                assertEquals(List.of("Capitals", "Largest Settlements"), linkFields(column));
            }
            assertEquals(List.of("Norfolk Island", "Norfolk Island"), linkNames(columns.get("Q30963")));
            assertEquals(List.of("Jamaica", "Jamaica"), linkNames(columns.get("Q34692")));
            for (var expected : Map.of("Q30963", "Q31057", "Q34692", "Q766").entrySet()) {
                var link = links(columns.get(expected.getKey())).getFirst();
                Point click = new Point(link.getWidth() - 10, 8);
                link.beginSelection(click);
                link.endSelection(click);
                assertEquals(expected.getValue(), reached.get().getIdentifier());
            }
        });
    }

    private static void inspect(DomainModel domain, List<NameCollision> collisions, RenderContext navigation,
            Consumer<NameCollisionInspectionPanel> checks) throws Exception {
        var inspection = new AtomicReference<NameCollisionInspectionPanel>();
        SwingUtilities.invokeAndWait(() -> inspection.set(new NameCollisionInspectionPanel(
                collisions, new RenderContext(), domain, navigation)));
        var panel = inspection.get();
        try {
            var ready = new AtomicReference<>(false);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            do {
                SwingUtilities.invokeAndWait(() -> ready.set(components(panel, ReferenceRow.class).stream()
                        .anyMatch(link -> SwingUtilities.getAncestorNamed("nameCollisions.usedBy", link) != null)));
                if (!ready.get()) Thread.sleep(25);
            } while (!ready.get() && System.nanoTime() < deadline);
            assertTrue(ready.get(), "The comparison did not show any referring fields");
            SwingUtilities.invokeAndWait(() -> {
                panel.setSize(1200, 760);
                layout(panel);
                checks.accept(panel);
            });
        } finally {
            SwingUtilities.invokeAndWait(panel::close);
        }
    }

    private static Map<String, Component> columnsById(NameCollisionInspectionPanel panel) {
        var columns = namedPanel(panel, "nameCollisions.cards").getComponents();
        var result = new LinkedHashMap<String, Component>();
        for (var column : columns) {
            var card = components(column, Card.class).getFirst();
            result.put(card.getViewable().getIdentifier(), column);
        }
        return result;
    }

    private static JPanel namedPanel(Component root, String name) {
        return components(root, JPanel.class).stream().filter(panel -> name.equals(panel.getName()))
                .findFirst().orElseThrow();
    }

    private static List<ReferenceRow> links(Component column) {
        return components(namedPanel(column, "nameCollisions.usedBy"), ReferenceRow.class);
    }

    private static List<Object> linkFields(Component column) {
        return links(column).stream().map(link -> link.getClientProperty(FieldProperties.FIELD_NAME_PROPERTY)).toList();
    }

    private static List<Object> linkNames(Component column) {
        return links(column).stream().map(link -> link.getClientProperty(FieldProperties.FIELD_VALUE_PROPERTY)).toList();
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) {
            if (child instanceof Container container) layout(container);
        }
    }

    private static class Item extends ViewableAdapter {
        private final String id;
        private final String name;
        private final String type;

        Item(String id, String name, String type) {
            this.id = id;
            this.name = name;
            this.type = type;
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return name; }
        @Override public String typeName() { return type; }
    }

    private static final class ReferringCountry extends Item {
        private final Map<Item, String> capitals;
        private final List<Item> settlements;

        ReferringCountry(Item first, Item second, Item otherType) {
            super("Q3", "Referring country", "Country");
            capitals = Map.of(first, "capital");
            settlements = List.of(first, second, second, otherType);
        }
    }
}
