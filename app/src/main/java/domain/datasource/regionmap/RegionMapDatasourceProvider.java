package domain.datasource.regionmap;

import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;

import java.util.List;
import java.util.Map;

/** Supplies a locator image from a registered map catalogue and a region code field. */
public final class RegionMapDatasourceProvider implements DatasourceProvider {
    public static final String ID = "region-maps";
    public static final String HIGHLIGHT_REGION = "highlight-region";
    public static final String CATALOGUE = "catalogue";
    public static final String CODE_FIELD = "codeField";

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Region maps"; }
    @Override public List<? extends DatasourceOperation> operations() { return List.of(new Highlight()); }

    public record Spec(String catalogue, String codeField) { }

    private record Highlight() implements DatasourceOperation {
        @Override public String id() { return HIGHLIGHT_REGION; }
        @Override public String displayName() { return "Highlight a region"; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(
                    new ParameterDescriptor(CATALOGUE, "Map catalogue", ParameterDescriptor.Kind.CHOICE,
                            true, "", RegionMapCatalogue.names(), "The shared background and region boundaries."),
                    new ParameterDescriptor(CODE_FIELD, "Region code field", ParameterDescriptor.Kind.MODEL_FIELD,
                            true, "", List.of(), "The field holding the region identifier used by this catalogue."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MEDIA, false, "");
        }
        @Override public String summary(SourceBinding binding) {
            String catalogue = binding.recipe().parameter(CATALOGUE);
            String codeField = binding.recipe().parameter(CODE_FIELD);
            return catalogue.isBlank() || codeField.isBlank() ? displayName()
                    : catalogue + " · highlight the region identified by " + codeField;
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            String catalogue = binding.recipe().parameter(CATALOGUE).strip();
            String codeField = binding.recipe().parameter(CODE_FIELD).strip();
            if (!RegionMapCatalogue.names().contains(catalogue)) {
                throw new IllegalArgumentException("Choose a registered map catalogue.");
            }
            if (codeField.isEmpty()) throw new IllegalArgumentException("Choose a region code field.");
            return new PreparedSourceOperation(ID, "Region maps", PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath() + " ← " + summary(binding),
                    Map.of("catalogue", catalogue, "input", codeField,
                            "output", "SVG image with the selected boundary highlighted on the shared map"),
                    new Spec(catalogue, codeField));
        }
    }
}
