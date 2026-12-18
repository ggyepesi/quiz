package domain.datasource.discovery.ui;

import dataset.DomainStorage;
import domain.build.ProjectSave;
import domain.config.FieldCardinality;
import domain.config.GeneratedProjectModel;
import domain.datasource.schema.FieldType;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.DomainCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class MembershipSourceDiscoveryPanelTest {
    @TempDir Path folder;

    @Test void choosingTheActionDoesNotRunItAndTheExplicitInspectionDoesNotWrite() throws Exception {
        var storage = DomainStorage.in(folder.toFile());
        var model = new GeneratedProjectModel();
        model.name("Membership fixture");
        var group = model.getOrCreateClass("Group");
        model.rootClass(group);
        model.getOrCreateClass("Member");
        var members = group.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION);
        members.entityClassName("Member");
        model.putGroupTemplate(new domain.config.GroupTemplate(group.className() + " groups", group, "", members.name(), ""));
        var owner = new WikidataDynamicObject("Q1", "Example group");
        owner.type("Group");
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(List.of(owner), List.of(), null, model.copy()), null, List.of()),
                storage).write();
        var snapshot = storage.snapshotFile(model.name());
        var modelFile = storage.modelFile(model.name());
        var before = Files.readAllBytes(snapshot.toPath());
        var loaded = DomainCatalog.open(snapshot, modelFile, storage);
        AtomicReference<DiscoveryWorkbench> host = new AtomicReference<>();
        AtomicReference<List<String>> titles = new AtomicReference<>(List.of());
        try {
            SwingUtilities.invokeAndWait(() -> {
                var workbench = new DiscoveryWorkbench(loaded, (DiscoveryWorkbench.InitialSelection) null);
                host.set(workbench);
                var tree = workbench.navigator().tree();
                var evidence = child((DefaultMutableTreeNode) tree.getModel().getRoot(), "Membership evidence");
                var inspect = child(evidence, "Inspect membership sources");
                tree.setSelectionPath(new TreePath(inspect.getPath()));
                assertEquals(0, inspect.getChildCount(), "navigation does not analyze the project");
                var button = button(workbench, "Inspect retained membership sources");
                assertNotNull(button);
                button.doClick();
            });
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (titles.get().isEmpty() && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> {
                    var treeModel = host.get().navigator().tree().getModel();
                    var evidence = child((DefaultMutableTreeNode) treeModel.getRoot(), "Membership evidence");
                    var inspect = child(evidence, "Inspect membership sources");
                    titles.set(java.util.Collections.list(inspect.children()).stream().map(Object::toString).toList());
                });
                if (titles.get().isEmpty()) Thread.sleep(25);
            }
            assertEquals(List.of("(1) Owners", "(0) Wikidata routes", "(0) Wikipedia infobox rows",
                    "(0) Wikipedia article structures", "(0) Source overlap"), titles.get());
            assertArrayEquals(before, Files.readAllBytes(snapshot.toPath()));
        } finally {
            if (host.get() != null) SwingUtilities.invokeAndWait(host.get()::close);
        }
    }

    private static DefaultMutableTreeNode child(DefaultMutableTreeNode parent, String label) {
        return java.util.Collections.list(parent.children()).stream()
                .map(DefaultMutableTreeNode.class::cast)
                .filter(node -> label.equals(node.toString())).findFirst().orElseThrow();
    }

    private static JButton button(Component component, String text) {
        if (component instanceof JButton button && text.equals(button.getText())) return button;
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                var found = button(child, text);
                if (found != null) return found;
            }
        }
        return null;
    }
}
