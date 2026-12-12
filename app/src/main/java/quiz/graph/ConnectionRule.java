package quiz.graph;

import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.ViewableContractFieldSet;

/** How one field connects two cards in a connection quiz. */
public record ConnectionRule(FieldPath field, Kind kind) {
    public enum Kind {
        RELATION("Direct link"),
        SHARED_VALUE("Shared value");

        private final String label;

        Kind(String label) { this.label = label; }

        public boolean supports(FieldRef field) {
            if (field == null || field.structural() || ViewableContractFieldSet.DISPLAY_KEY.equals(field.name())) {
                return false;
            }
            if (field.reference() || field.annotatedReference()) return true;
            return this == SHARED_VALUE && switch (field.valueKind()) {
                case TEXT, ORDERED, BOOLEAN -> true;
                default -> false;
            };
        }

        @Override public String toString() { return label; }
    }

    public boolean supports(FieldRef ref) { return field.size() == 1 && kind.supports(ref); }
}
