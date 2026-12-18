package domain.workbench.execution.ui;

import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.render.Card;
import objectview.render.RenderContext;
import objectview.render.RenderingMode;
import org.junit.jupiter.api.Test;
import domain.workbench.execution.NameCollision;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class NameCollisionInspectionTest {

    @Test void collisionRowContainsTheActualInstancesRatherThanCaptionShells() {
        StubViewable first = new StubViewable(
                "Q97183299", "Constellation", "Gladii Electorales Saxonici");
        StubViewable second = new StubViewable(
                "Q4292387", "Constellation", "Gladii Electorales Saxonici");

        NameCollision collision = new NameCollision(
                "Constellation", "Gladii Electorales Saxonici", List.of(first, second));

        assertEquals("Gladii Electorales Saxonici", collision.getDisplayName());
        assertEquals("Constellation", collision.className());
        assertEquals(2, collision.instances());
        assertEquals(List.of(first, second), collision.entities());
    }

    @Test void collisionNamesAreAlphabeticalSearchableRowsAndSelectionChangesMembers()
            throws Exception {
        StubViewable lycusMember = new StubViewable("Q2", "Character", "Lycus");
        StubViewable agenorMember = new StubViewable("Q1", "Character", "Agenor");
        NameCollision lycus = new NameCollision(
                "Character", "Lycus", List.of(lycusMember));
        NameCollision agenor = new NameCollision(
                "Character", "Agenor", List.of(agenorMember));
        AtomicReference<NameCollisionInspectionPanel> panel = new AtomicReference<>();

        SwingUtilities.invokeAndWait(() -> panel.set(new NameCollisionInspectionPanel(
                List.of(lycus, agenor), new RenderContext(), null, null)));
        try {
            assertEquals(List.of("Agenor", "Lycus"), panel.get().collisions().stream()
                    .map(NameCollision::name).toList());
            assertEquals(RenderingMode.TABLE, panel.get().collisionView().mode());
            assertNotNull(panel.get().collisionView().search(),
                    "collision names themselves must have ObjectView search controls");
            assertEquals(agenor, panel.get().selectedCollision());
            assertEquals(List.of(agenorMember), components(panel.get(), Card.class).stream()
                    .map(Card::getViewable).toList());

            SwingUtilities.invokeAndWait(() -> panel.get().selectForInspection(lycus));
            assertEquals(lycus, panel.get().selectedCollision());
            assertEquals(List.of(lycusMember), components(panel.get(), Card.class).stream()
                    .map(Card::getViewable).toList());
        } finally {
            SwingUtilities.invokeAndWait(panel.get()::close);
        }
    }

    static <T extends Component> List<T> components(Component component, Class<T> type) {
        var matches = new ArrayList<T>();
        if (type.isInstance(component)) matches.add(type.cast(component));
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) matches.addAll(components(child, type));
        }
        return matches;
    }

    private static final class StubViewable extends ViewableAdapter {
        private final String id;
        private final String type;
        private final String label;

        private StubViewable(String id, String type, String label) {
            this.id = id;
            this.type = type;
            this.label = label;
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return label; }
        @Override public String typeName() { return type; }
        @Override public String identityTypeName() { return type; }
    }
}
