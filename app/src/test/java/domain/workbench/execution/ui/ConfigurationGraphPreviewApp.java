package domain.workbench.execution.ui;

import dataset.DomainStorage;
import domain.build.BuildSources;
import domain.build.ConfigurationPaths;
import domain.config.BuildOperation;
import domain.config.GeneratedProjectModel;
import domain.config.GeneratedProjectModelStore;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Runs the workbench's graph view over a small, read-only sample of Egyptian Gods. */
public final class ConfigurationGraphPreviewApp {
    private static final Path WIKIDATA = Path.of("data/wikidata");
    private static final Path MODEL = WIKIDATA.resolve("egyptiangods/egyptiangods.model.json");
    private static final Set<String> DEITY_FIELDS = Set.of("partOf", "equivalent", "summary", "symbol");

    private ConfigurationGraphPreviewApp() { }

    public static void main(String[] args) throws Exception {
        Path checkout = Path.of(".");
        Path emptyData = Files.createTempDirectory("quiz-configuration-preview-");
        Sample sample;
        try {
            sample = loadSample(checkout, DomainStorage.in(emptyData.toFile()));
        } finally {
            Files.delete(emptyData);
        }
        var properties = ConfigurationPaths.propertyNames(checkout.resolve(WIKIDATA).resolve("properties.tsv").toFile());

        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ignored) {
                // Use the default look and feel if the platform look and feel is unavailable.
            }
            var frame = new JFrame("Configuration graph preview — Egyptian Gods");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setContentPane(preview(sample, properties));
            frame.setMinimumSize(new Dimension(790, 470));
            frame.setSize(1120, 680);
            frame.setLocationByPlatform(true);
            frame.setVisible(true);
        });
    }

    record Sample(GeneratedProjectModel project, ConfigurationPaths paths) { }

    static BuildInputsView preview(Sample sample, Map<String, String> properties) {
        var overview = new ConfigurationGraphOverview(sample.project(), sample.paths(), id -> id, properties::get);
        return new BuildInputsView(overview, sample.paths(), Map.of(), properties);
    }

    static Sample loadSample(Path checkout, DomainStorage emptyData) throws Exception {
        var saved = new GeneratedProjectModelStore().load(checkout.resolve(MODEL).toFile());
        var sample = new GeneratedProjectModel();
        sample.name("Egyptian Gods graph preview");
        var deity = saved.findClass("EgyptianDeity").copy();
        deity.fields().removeIf(field -> !DEITY_FIELDS.contains(field.name()));
        sample.rootClass(deity);
        for (String name : List.of("DeityGroupMember", "DeityGroup", "DeityGroupDiscovery")) {
            sample.addClass(saved.findClass(name).copy());
        }
        // The row classes the saved members recipes name, whichever they currently are (#603 re-review).
        var savedGroup = saved.findClass("DeityGroup");
        savedGroup.fields().stream().filter(field -> savedGroup.groupSpec().membersField().equals(field.name()))
                .flatMap(field -> field.sourceBindings().stream())
                .map(binding -> binding.recipe().parameter(WikipediaDatasourceProvider.TABLE_ROW_TARGET_CLASS))
                .filter(rowClass -> !rowClass.isBlank() && sample.findClass(rowClass) == null)
                .distinct().forEach(rowClass -> sample.addClass(saved.findClass(rowClass).copy()));

        var group = sample.findClass("DeityGroup");
        var members = group.fields().stream().filter(field -> group.groupSpec().membersField().equals(field.name()))
                .findFirst().orElseThrow();
        members.sourceBindings().removeIf(binding -> {
            String rowClass = binding.recipe().parameter(WikipediaDatasourceProvider.TABLE_ROW_TARGET_CLASS);
            return !rowClass.isBlank() && sample.findClass(rowClass) == null;
        });
        sample.buildOperations(saved.buildOperations().stream().filter(operation ->
                operation.kind().target() == BuildOperation.Kind.Target.GRAPH
                        ? operation.target(sample) != null
                        : operation.kind() == BuildOperation.Kind.GENERATE_PROJECT
                                || operation.kind() == BuildOperation.Kind.SAVE_PROJECT_RESULT).toList());
        return new Sample(sample, ConfigurationPaths.of(sample, BuildSources.saved(sample, emptyData)));
    }
}
