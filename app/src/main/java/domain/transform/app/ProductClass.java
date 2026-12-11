package domain.transform.app;

import objectview.field.FieldRef;
import objectview.field.FieldSchema;

import java.util.List;

/**
 * A compiled domain class: its identity {@code className} (what instances stamp
 * and transforms/codegen match on), a display {@code displayName} (the model
 * alias when set, else the className), and its typed {@link ProductField}s
 * (declared fields plus structural markers). Produced once at transform-context
 * entry from the declared model, so consumers read typed classes instead of
 * inferring shape from raw instances.
 */
public record ProductClass(String className,
                           String displayName,
                           String baseClassName,
                           boolean entityIdentity,
                           boolean quizInput,
                           boolean standaloneInstances,
                           List<ProductField> fields) {

    public ProductClass(String className, String displayName,
                        List<ProductField> fields) {
        this(className, displayName, null, true, fields);
    }

    /** Back-compat for callers created before identity semantics joined the schema. */
    public ProductClass(String className, String displayName, String baseClassName,
                        List<ProductField> fields) {
        this(className, displayName, baseClassName, true, fields);
    }

    public ProductClass(String className, String displayName, String baseClassName,
                        boolean entityIdentity, List<ProductField> fields) {
        this(className, displayName, baseClassName, entityIdentity, true, fields);
    }

    public ProductClass(String className, String displayName, String baseClassName,
                        boolean entityIdentity, boolean quizInput, List<ProductField> fields) {
        this(className, displayName, baseClassName, entityIdentity, quizInput, true, fields);
    }

    public ProductField field(String name) {
        for (ProductField f : fields) {
            if (f.name().equals(name)) {
                return f;
            }
        }
        return null;
    }

    /** This class as a complete {@link FieldSchema}. Structural fields remain in
     *  the schema with an explicit role: persistence retains them while ordinary
     *  field pickers consistently omit them. */
    public FieldSchema asFieldSchema() {
        List<FieldRef> refs = fields.stream().map(ProductField::asFieldRef).toList();
        return () -> refs;
    }
}
