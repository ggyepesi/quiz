package domain.datasource.wikipedia;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Match existing instances to the rows of one article and read typed links from those rows. */
public final class WikipediaTableReferenceFieldOperation implements DatasourceOperation {
    public static final String ID = "table-row-references";
    public static final String FAMILY = "wikipedia-table-row-references";
    public static final String LABEL = "Links from matching table rows";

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
                                + "If both rows give a recognised marker for a pair, both must match."));
    }

    private static ParameterDescriptor text(String key, String label, boolean required, String help) {
        return new ParameterDescriptor(key, label, ParameterDescriptor.Kind.TEXT, required, "", List.of(), help);
    }

    @Override public String summary(SourceBinding binding) {
        return binding.recipe().parameter("article") + " · " + binding.recipe().parameter("section");
    }

    @Override public PreparedSourceOperation prepare(SourceBinding binding) {
        var recipe = binding.recipe();
        var table = new Table(recipe.parameter("article"), recipe.parameter("section"),
                recipe.parameter("table"), recipe.parameter("ownerColumn"), recipe.parameter("valueColumn"));
        var markers = markers(recipe.parameter("markers"));
        var spec = new Spec(table, markers, markers(recipe.parameter("otherMarkers")),
                Boolean.parseBoolean(recipe.parameter("reciprocal")));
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
    public record Spec(Table table, List<String> markers, List<String> otherMarkers, boolean reciprocal) {
        public boolean matches(String text) {
            return markers.isEmpty() || markers.stream().anyMatch(text::contains);
        }

        public boolean marked(String text) {
            return matches(text) || otherMarkers.stream().anyMatch(text::contains);
        }
    }
}
