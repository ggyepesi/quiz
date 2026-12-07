package domain.datasource.naturalearth;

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

/**
 * Natural Earth: public-domain map data. Its one operation draws a country's outline.
 *
 * <p>The outline is keyed by the instance's ISO 3166-1 alpha-2 code, read from another
 * configured field of the same class, so the code is acquired the way every other value
 * is and this source adds no second route to it. The drawing is stored inside the value
 * as an SVG {@code data:} URL, so a saved domain shows its outlines offline and on the
 * web without depending on files bundled with the application.</p>
 */
public final class NaturalEarthDatasourceProvider implements DatasourceProvider {
    public static final String ID = "natural-earth";
    public static final String COUNTRY_OUTLINE = "country-outline";
    public static final String CODE_FIELD = "codeField";
    public static final String FAMILY_FIELD = "natural-earth-outline-field";

    private final List<DatasourceOperation> operations = List.of(new CountryOutline());

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Natural Earth"; }
    @Override public List<? extends DatasourceOperation> operations() { return operations; }

    /** What one binding asks for: the field holding the instance's ISO code. */
    public record CountryOutlineSpec(String codeField) {
        public CountryOutlineSpec {
            codeField = codeField == null ? "" : codeField.strip();
            if (codeField.isEmpty()) {
                throw new IllegalArgumentException("Choose the field that holds the ISO country code.");
            }
        }
    }

    private record CountryOutline() implements DatasourceOperation {
        @Override public String id() { return COUNTRY_OUTLINE; }
        @Override public String displayName() { return "Country outline"; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor(CODE_FIELD, "ISO code field",
                    ParameterDescriptor.Kind.MODEL_FIELD, true, "", List.of(),
                    "The field of this class holding the two-letter ISO 3166-1 code, such as HU."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MEDIA, false, "");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            if (binding == null) throw new IllegalArgumentException("binding is required");
            var spec = new CountryOutlineSpec(binding.recipe().parameter(CODE_FIELD));
            return new PreparedSourceOperation(FAMILY_FIELD, "Natural Earth",
                    PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " ← Natural Earth outline for the code in " + spec.codeField(),
                    Map.of("input", "ISO 3166-1 alpha-2 code in " + spec.codeField(),
                            "operation", "Draw the country's outline from Natural Earth "
                                    + NaturalEarthData.VERSION + " (1:10m map subunits)",
                            "output", "Store the outline as an SVG image in the field"),
                    spec);
        }
    }
}
