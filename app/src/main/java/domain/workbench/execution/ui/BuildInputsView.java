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

import javax.swing.JComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;


/** Renders the datasource/contribution projection through ordinary ObjectView groups and cards. */
final class BuildInputsView {
    private static final String CONTRIBUTION = "Datasource contribution";
    private static final String MAPPING = "Datasource mapping";
    private static final String CONFIGURATION = "Saved Build configuration";
    private static final String SETTING = "Build input detail";

    static {
        RecordTypes.declare(CONTRIBUTION, RecordTypes.text("How"), RecordTypes.text("Provides"), RecordTypes.records("Mappings", MAPPING));
        RecordTypes.declare(MAPPING, RecordTypes.text("Build"), RecordTypes.value("Configured at"));
        RecordTypes.declare(CONFIGURATION, RecordTypes.records("Settings", SETTING),
                RecordTypes.records("Referenced inputs", SETTING), RecordTypes.value("Source citation"));
        RecordTypes.declare(SETTING, RecordTypes.records("Details", SETTING));
    }

    private BuildInputsView() { }

    static JComponent grouped(List<BuildSources.Source> sources) {
        var root = new InputGroup("All sources and inputs");
        cards(sources).forEach((source, rows) -> {
            var group = root.getOrCreateChild(source);
            rows.forEach(card -> group.addMember(card, true));
        });
        var context = new RenderContext();
        context.showEmptyFields(false);
        var grouped = new GroupView(root, context, CONTRIBUTION);
        if (grouped.getTree().getRowCount() > 1) grouped.getTree().setSelectionRow(1);
        return grouped;
    }

    private static final class InputGroup extends DefaultViewableGroup<Viewable, InputGroup> {
        InputGroup(String label) { super(label); }
        @Override protected InputGroup newChild(String name) { return new InputGroup(name); }
    }

    static Map<String, List<DynamicViewable>> cards(List<BuildSources.Source> sources) {
        var groups = new LinkedHashMap<String, List<DynamicViewable>>();
        for (var source : sources) {
            var contributions = source.contributions();
            var id = source.provider() == null ? source.name() : source.provider().id();
            var cards = IntStream.range(0, contributions.size())
                    .mapToObj(index -> contribution(id + "/" + index, contributions.get(index))).toList();
            groups.merge(source.name(), cards, (left, right) ->
                    Stream.concat(left.stream(), right.stream()).toList());
        }
        return groups;
    }

    private static DynamicViewable contribution(String id, BuildSources.Contribution contribution) {
        var card = card(id, contribution.caption(), CONTRIBUTION);
        card.put("How", contribution.how());
        card.put("Provides", contribution.provides());
        card.put("Mappings", IntStream.range(0, contribution.mappings().size()).mapToObj(index ->
                mapping(id + "/" + index, contribution.mappings().get(index))).toList());
        return card;
    }

    private static DynamicViewable mapping(String id, BuildSources.Mapping mapping) {
        var row = card(id, mapping.summary(), MAPPING);
        row.put("Build", mapping.buildPlacement());
        var configuration = card(id + ":configuration", mapping.configuredAt(), CONFIGURATION);
        var details = new ArrayList<>(mapping.effect().descriptionElements());
        details.addAll(mapping.settings());
        configuration.put("Settings", settings(id, details));
        if (mapping.reviewed() != null) {
            configuration.put("Source citation", mapping.reviewed().admission().source().recordLink());
        }
        var references = mapping.referencedInputs();
        if (!references.isEmpty()) {
            configuration.put("Referenced inputs", IntStream.range(0, references.size())
                    .mapToObj(index -> card(id + ":input:" + index, references.get(index), SETTING)).toList());
        }
        row.put("Configured at", LinkedTextSequence.of(LinkedTextSequence.reference(
                configuration.getDisplayName(), configuration)));
        return row;
    }

    private static List<DynamicViewable> settings(String id, List<ConfigurationElement> elements) {
        return elements.stream().map(element -> {
            var row = card(id + "/" + element.key(), element.caption(), SETTING);
            if (!element.children().isEmpty()) row.put("Details", settings(row.getIdentifier(), element.children()));
            return row;
        }).toList();
    }

    private static DynamicViewable card(String id, String label, String type) {
        var row = new DynamicViewable(id, label);
        row.type(type);
        return row;
    }
}
