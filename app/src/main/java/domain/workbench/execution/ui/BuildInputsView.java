package domain.workbench.execution.ui;

import domain.build.BuildSources;
import domain.datasource.api.ConfigurationElement;
import domain.transform.DynamicViewable;
import objectview.Viewable;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.group.DefaultViewableGroup;
import objectview.render.GroupView;
import objectview.render.RenderContext;

import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * The Build inputs as compact rows through ordinary ObjectView groups and cards: what one
 * datasource does for one class, in one role. The same rows can be grouped by class.
 */
final class BuildInputsView {
    static final String INPUT = "Build input";
    private static final String MAPPING = "Datasource mapping";
    private static final String CONFIGURATION = "Saved Build configuration";
    private static final String SETTING = "Build input detail";
    private static final int SHOWN_ITEMS = 6;

    static {
        RecordTypes.declare(INPUT, RecordTypes.text("Class"), RecordTypes.text("Datasource"),
                RecordTypes.text("How"), RecordTypes.text("When"), RecordTypes.text("All items"),
                RecordTypes.records("Settings", MAPPING));
        RecordTypes.declare(MAPPING, RecordTypes.text("How"), RecordTypes.text("When"),
                RecordTypes.text("Build"), RecordTypes.value("Configured at"));
        RecordTypes.declare(CONFIGURATION, RecordTypes.records("Settings", SETTING),
                RecordTypes.records("Referenced inputs", SETTING), RecordTypes.value("Source citation"));
        RecordTypes.declare(SETTING, RecordTypes.records("Details", SETTING));
    }

    private BuildInputsView() { }

    /** Grouped by datasource, with a switch to the same rows grouped by class. Switching only regroups. */
    static JComponent grouped(List<BuildSources.Source> sources, Map<String, String> labels) {
        Function<String, String> names = qid -> labels.getOrDefault(qid, qid);
        var rows = BuildSources.rows(sources);
        var bySource = bySource(rows, names);
        var byClass = byClass(rows, names);
        var panel = new JPanel(new BorderLayout());
        var switcher = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
        var sourceButton = new JToggleButton("By datasource", true);
        var classButton = new JToggleButton("By class");
        sourceButton.setName("build.inputs.by-datasource");
        classButton.setName("build.inputs.by-class");
        var buttons = new ButtonGroup();
        buttons.add(sourceButton);
        buttons.add(classButton);
        switcher.add(sourceButton);
        switcher.add(classButton);
        panel.add(switcher, BorderLayout.NORTH);
        panel.add(bySource, BorderLayout.CENTER);
        sourceButton.addActionListener(event -> show(panel, bySource, byClass));
        classButton.addActionListener(event -> show(panel, byClass, bySource));
        return panel;
    }

    private static void show(JPanel panel, JComponent shown, JComponent hidden) {
        panel.remove(hidden);
        panel.add(shown, BorderLayout.CENTER);
        panel.revalidate();
        panel.repaint();
    }

    static GroupView bySource(List<BuildSources.Row> rows, Function<String, String> names) {
        var root = new InputGroup("All Build inputs");
        for (var row : rows) {
            root.getOrCreateChild(row.source()).getOrCreateChild(row.className())
                    .addMember(card(row, names, false), true);
        }
        return view(root);
    }

    static GroupView byClass(List<BuildSources.Row> rows, Function<String, String> names) {
        var root = new InputGroup("All Build inputs");
        for (var row : rows) {
            root.getOrCreateChild(row.className())
                    .addMember(card(row, names, true), true);
        }
        return view(root);
    }

    private static GroupView view(InputGroup root) {
        var context = new RenderContext();
        context.showEmptyFields(false);
        var grouped = new GroupView(root, context, INPUT);
        if (grouped.getTree().getRowCount() > 1) grouped.getTree().setSelectionRow(1);
        return grouped;
    }

    private static final class InputGroup extends DefaultViewableGroup<Viewable, InputGroup> {
        InputGroup(String label) { super(label); }
        @Override protected InputGroup newChild(String name) { return new InputGroup(name); }
    }

    /** One compact row, with the exact effects and placements on its individual mappings. */
    static DynamicViewable card(BuildSources.Row row, Function<String, String> names, boolean showSource) {
        var entries = row.items();
        var items = entries.stream().map(item -> item.caption(names)).distinct().toList();
        String shown = String.join(" · ", items.subList(0, Math.min(SHOWN_ITEMS, items.size())))
                + (items.size() > SHOWN_ITEMS ? " · +" + (items.size() - SHOWN_ITEMS) + " more" : "");
        String id = row.source() + "/" + row.className() + "/" + row.role();
        var card = new DynamicViewable(id, row.label() + " — " + shown);
        card.type(INPUT);
        card.put("Class", row.className());
        if (showSource) card.put("Datasource", row.source());
        card.put("How", row.how());
        card.put("When", BuildSources.readable(row.when(), names));
        if (items.size() > SHOWN_ITEMS) card.put("All items", String.join(" · ", items));
        card.put("Settings", IntStream.range(0, entries.size()).mapToObj(index ->
                mapping(id + "/" + index, entries.get(index), names)).toList());
        return card;
    }

    private static DynamicViewable mapping(String id, BuildSources.Item item, Function<String, String> names) {
        var mapping = item.mapping();
        var row = plain(id, item.caption(names), MAPPING);
        row.put("How", item.how());
        row.put("When", BuildSources.readable(item.when(), names));
        row.put("Build", mapping.buildPlacement());
        var configuration = plain(id + ":configuration", BuildSources.readable(mapping.configuredAt(), names), CONFIGURATION);
        var details = new ArrayList<>(mapping.effect().descriptionElements());
        details.addAll(mapping.settings());
        configuration.put("Settings", settings(id, details, names));
        if (mapping.reviewed() != null) {
            configuration.put("Source citation", mapping.reviewed().admission().source().recordLink());
        }
        var references = mapping.referencedInputs();
        if (!references.isEmpty()) {
            configuration.put("Referenced inputs", IntStream.range(0, references.size())
                    .mapToObj(index -> plain(id + ":input:" + index,
                            BuildSources.readable(references.get(index), names), SETTING)).toList());
        }
        row.put("Configured at", LinkedTextSequence.of(LinkedTextSequence.reference(
                configuration.getDisplayName(), configuration)));
        return row;
    }

    private static List<DynamicViewable> settings(String id, List<ConfigurationElement> elements,
                                                  Function<String, String> names) {
        return elements.stream().map(element -> {
            var row = plain(id + "/" + element.key(), BuildSources.readable(element.caption(), names), SETTING);
            if (!element.children().isEmpty()) row.put("Details", settings(row.getIdentifier(), element.children(), names));
            return row;
        }).toList();
    }

    private static DynamicViewable plain(String id, String label, String type) {
        var row = new DynamicViewable(id, label);
        row.type(type);
        return row;
    }
}
