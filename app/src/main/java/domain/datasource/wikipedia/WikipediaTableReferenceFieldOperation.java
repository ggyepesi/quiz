package domain.datasource.wikipedia;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.ModelConfigurationReference;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Match existing instances to the rows of one article and read typed links from those rows. */
public final class WikipediaTableReferenceFieldOperation implements DatasourceOperation {
    public static final String ID = "table-row-references";
    public static final String FAMILY = "wikipedia-table-row-references";
    public static final String LABEL = "Links from matching table rows";
    public static final String ENDPOINT_ITEM = "endpointItem";
    public static final String ENDPOINT_VALUE = "endpointValue";
    public static final String RECORD_SOURCE = "recordSource";
    public static final String RECORD_TABLES = "recordTables";

    @Override public String id() { return ID; }
    @Override public String displayName() { return LABEL; }
    @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    @Override public List<ParameterDescriptor> parameters() {
        return List.of(
                text("article", "Wikipedia article", true, "The English Wikipedia article title."),
                text("section", "Section path", true, "The heading path in Wikipedia Discovery."),
                text("table", "Table caption or name", false, "Leave blank when the column headings identify the table."),
                text("ownerColumn", "Instance column", true, "The first article link identifies the instance for this row."),
                text("valueColumn", "Links column", true, "The first article link on each line supplies a field value."),
                text("markers", "Keep entries marked", false,
                        "Optional exact text markers, separated by |. Leave blank to keep all linked entries."),
                text("otherMarkers", "Other recognised markers", false,
                        "Optional exact markers for entries that explicitly belong to a different category."),
                new ParameterDescriptor("reciprocal", "Link in both directions", ParameterDescriptor.Kind.BOOLEAN,
                        false, "false", List.of(), "Use when the field links instances of the same class. "
                                + "If both rows give a recognised marker for a pair, both must match."),
                new ParameterDescriptor(ENDPOINT_ITEM, "Endpoint item", ParameterDescriptor.Kind.MODEL_FIELD,
                        false, "", List.of(), "Choose the item reference on the record’s endpoint."),
                new ParameterDescriptor(ENDPOINT_VALUE, "Endpoint linked value", ParameterDescriptor.Kind.MODEL_FIELD,
                        false, "", List.of(), "Choose the linked value on the same endpoint."),
                new ParameterDescriptor(RECORD_SOURCE, "Record evidence", ParameterDescriptor.Kind.MODEL_FIELD,
                        false, "", List.of(), "Choose a text list displayed With sources on the record."),
                new ParameterDescriptor(RECORD_TABLES, "Record tables", ParameterDescriptor.Kind.WIKIPEDIA_PAIR_TABLES,
                        false, "", List.of(), "Map both endpoints from all data rows of a pinned Wikipedia revision."));
    }

    private static ParameterDescriptor text(String key, String label, boolean required, String help) {
        return new ParameterDescriptor(key, label, ParameterDescriptor.Kind.TEXT, required, "", List.of(), help);
    }

    public static boolean readsReferences(SourceBinding binding) {
        return binding != null && WikipediaDatasourceProvider.ID.equals(binding.recipe().providerId())
                && ID.equals(binding.recipe().operationId());
    }

    @Override public List<ModelConfigurationReference> configurationReferences(SourceBinding binding) {
        var references = new ArrayList<ModelConfigurationReference>();
        for (var parameter : parameters()) {
            if (parameter.kind() != ParameterDescriptor.Kind.MODEL_FIELD) continue;
            var name = binding.recipe().parameter(parameter.key());
            if (!name.isBlank()) {
                references.add(ModelConfigurationReference.bindingTargetField(name, parameter.label(), true));
            }
        }
        return List.copyOf(references);
    }

    @Override public List<ModelConfigurationReference> modelFieldInputs(SourceBinding binding) {
        // These are destinations on the details class, resolved by the model's map validator.
        return List.of();
    }

    @Override public List<ConfigurationElement> configurationElements(SourceBinding binding) {
        if (binding == null) return List.of();
        var elements = new ArrayList<ConfigurationElement>();
        for (var element : DatasourceOperation.super.configurationElements(binding)) {
            if (!RECORD_TABLES.equals(element.key())) elements.add(element);
        }
        try {
            var tables = WikipediaPairRecordTable.read(binding.recipe().parameter(RECORD_TABLES));
            if (!tables.isEmpty()) {
                elements.add(new ConfigurationElement(RECORD_TABLES, "Record tables", tables.stream()
                        .map(table -> new ConfigurationElement(table.section(), table.article() + " · " + table.section(),
                                List.of(new ConfigurationElement("ends", table.firstColumn() + " → " + table.secondColumn()),
                                        new ConfigurationElement("revision", "Revision " + table.revision()),
                                        new ConfigurationElement("rows", "All data rows"))))
                        .toList()));
            }
        } catch (IllegalArgumentException invalid) {
            elements.add(new ConfigurationElement(RECORD_TABLES, "Invalid record tables"));
        }
        return List.copyOf(elements);
    }

    @Override public String summary(SourceBinding binding) {
        return binding.recipe().parameter("article") + " · " + binding.recipe().parameter("section");
    }

    @Override public PreparedSourceOperation prepare(SourceBinding binding) {
        var recipe = binding.recipe();
        var table = new Table(recipe.parameter("article"), recipe.parameter("section"),
                recipe.parameter("table"), recipe.parameter("ownerColumn"), recipe.parameter("valueColumn"));
        var markers = markers(recipe.parameter("markers"));
        String item = recipe.parameter(ENDPOINT_ITEM);
        String value = recipe.parameter(ENDPOINT_VALUE);
        String source = recipe.parameter(RECORD_SOURCE);
        var recordTables = WikipediaPairRecordTable.read(recipe.parameter(RECORD_TABLES));
        boolean hasDetails = !item.isBlank() || !value.isBlank() || !source.isBlank()
                || !recordTables.isEmpty();
        if (hasDetails && (item.isBlank() || value.isBlank() || source.isBlank())) {
            throw new IllegalArgumentException("Choose both endpoint fields and the evidence field for the linked records.");
        }
        var details = hasDetails ? new Details(item, value, source, recordTables) : null;
        var spec = new Spec(table, markers, markers(recipe.parameter("otherMarkers")),
                Boolean.parseBoolean(recipe.parameter("reciprocal")), details);
        String selection = markers.isEmpty() ? "all linked entries" : "entries marked " + String.join(" or ", markers);
        return new PreparedSourceOperation(FAMILY, LABEL, PreparedSourceOperation.Execution.ACQUIRE,
                summary(binding) + " · " + selection, Map.of(
                        "Match rows", table.ownerColumn(),
                        "Read values", table.valueColumn() + " · " + selection,
                        "Links", spec.reciprocal() ? "Both directions between loaded instances" : "From each matched instance"),
                spec);
    }

    private static List<String> markers(String input) {
        return Arrays.stream(input.split("\\|")).map(String::strip)
                .filter(value -> !value.isBlank()).distinct().toList();
    }

    public record Table(String article, String section, String caption, String ownerColumn, String valueColumn) { }
    public record Details(String endpointItem, String endpointValue, String recordSource,
                          List<WikipediaPairRecordTable> recordTables) { }

    public record Spec(Table table, List<String> markers, List<String> otherMarkers, boolean reciprocal, Details details) {
        public boolean matches(String text) {
            return markers.isEmpty() || markers.stream().anyMatch(text::contains);
        }

        public boolean marked(String text) {
            return matches(text) || otherMarkers.stream().anyMatch(text::contains);
        }
    }
}
