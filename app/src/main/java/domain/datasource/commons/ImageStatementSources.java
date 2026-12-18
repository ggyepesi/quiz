package domain.datasource.commons;

import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.ModelConfigurationReference;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import objectview.render.FieldLabels;
import wikidata.WikidataIds;

import java.util.List;
import java.util.Map;

/** An image's exact Commons record and the matching Wikidata item are complementary sources. */
public final class ImageStatementSources implements DatasourceProvider {
    public static final String ID = "wikimedia-image-statements";
    public static final String OPERATION = "depicts-and-inscription";
    public static final String FAMILY = "wikimedia-image-statement-values";
    public static final String LABEL = "Statements about a saved image";
    public static final String DEPICTS = "P180";
    public static final String INSCRIPTION = "P1684";
    private static final String IMAGE_FIELD = "imageField";
    private static final String ITEM_PROPERTY = "itemProperty";
    private static final String IMAGE_PROPERTY = "imageProperty";
    private static final String VALUE = "value";

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Wikidata and Wikimedia Commons"; }
    @Override public List<? extends DatasourceOperation> operations() { return List.of(new ImageStatements()); }

    public enum Value {
        DEPICTED_OBJECTS("Depicts", DEPICTS), INSCRIPTIONS("Inscription", INSCRIPTION);

        private final String label;
        private final String property;

        Value(String label, String property) {
            this.label = label;
            this.property = property;
        }

        public String property() { return property; }
    }

    public record Spec(String imageField, String itemProperty, String imageProperty, Value value) { }

    private record ImageStatements() implements DatasourceOperation {
        @Override public String id() { return OPERATION; }
        @Override public String displayName() { return LABEL; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public SourceValueSchema outputSchema() { return SourceValueSchema.collection(SourceValueKind.TEXT); }

        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor(IMAGE_FIELD, "Owner’s image field",
                            ParameterDescriptor.Kind.OWNER_IMAGE_FIELD, true, "", List.of(),
                            "Choose an image already on the instance that owns these details."),
                    property(ITEM_PROPERTY, "Wikidata relationship to the pictured item",
                            "The owner’s statement that links to the item pictured in this image."),
                    property(IMAGE_PROPERTY, "Image property on the pictured item",
                            "The image statement used to verify that the Wikidata item matches the saved file."),
                    new ParameterDescriptor(VALUE, "Read", ParameterDescriptor.Kind.CHOICE, true, "",
                            List.of(Value.DEPICTED_OBJECTS.label, Value.INSCRIPTIONS.label),
                            "Choose which statements supply the field values."));
        }

        private static ParameterDescriptor property(String key, String label, String help) {
            return ParameterDescriptor.reference(key, label, true, "", help,
                    new SourceReferenceSchema("wikidata", SourceReferenceSchema.Kind.PROPERTY, false));
        }

        @Override public List<ModelConfigurationReference> modelFieldInputs(SourceBinding binding) {
            String imageField = binding.recipe().parameter(IMAGE_FIELD);
            if (!binding.target().contextual() || imageField.isBlank()) return List.of();
            return List.of(ModelConfigurationReference.fieldParameterReference(
                    binding.target().contextClassName(), imageField, "Owner’s image field", "", IMAGE_FIELD, true));
        }

        @Override public String summary(SourceBinding binding) {
            String field = binding.recipe().parameter(IMAGE_FIELD);
            String read = binding.recipe().parameter(VALUE);
            return read.isBlank() || field.isBlank() ? LABEL : read + " from " + FieldLabels.humanize(field);
        }

        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            if (!binding.target().contextual()) {
                throw new IllegalArgumentException("Choose the ownership site whose image this source reads.");
            }
            String imageField = binding.recipe().parameter(IMAGE_FIELD).strip();
            String itemProperty = binding.recipe().parameter(ITEM_PROPERTY).strip();
            String imageProperty = binding.recipe().parameter(IMAGE_PROPERTY).strip();
            if (imageField.isBlank()) throw new IllegalArgumentException("Choose the owner’s image field.");
            if (!WikidataIds.isPid(itemProperty) || !WikidataIds.isPid(imageProperty)) {
                throw new IllegalArgumentException("Choose the Wikidata item relationship and image property.");
            }
            String read = binding.recipe().parameter(VALUE);
            Value value = read.equals(Value.DEPICTED_OBJECTS.label) ? Value.DEPICTED_OBJECTS
                    : read.equals(Value.INSCRIPTIONS.label) ? Value.INSCRIPTIONS : null;
            if (value == null) throw new IllegalArgumentException("Choose Depicts or Inscription.");
            return new PreparedSourceOperation(FAMILY, "Wikidata and Wikimedia Commons",
                    PreparedSourceOperation.Execution.ACQUIRE, summary(binding), Map.of("input", imageField,
                    "output", "Retain each sourced value for the exact saved Commons file"),
                    new Spec(imageField, itemProperty, imageProperty, value));
        }
    }
}
