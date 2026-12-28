package domain.datasource.api;

/**
 * The model site and semantic slot to which a {@link SourceRecipe} is attached.
 *
 * <p>The slot distinguishes simultaneous uses at one site (for example candidate
 * evidence and a fallback value source). Replacing a singular recipe compares targets,
 * not providers: choosing DBpedia after Wikipedia infobox replaces the same fallback
 * slot instead of leaving two competing configurations behind. Candidate evidence is
 * the one ordered additive slot: its recipes share a target and remain visible children.
 */
public record SourceBindingTarget(
        BindingScope scope,
        String className,
        String fieldPath,
        SourceBindingSlot slot,
        String classDeclarationId,
        String contextClassName,
        String contextFieldPath,
        String contextClassDeclarationId) {

    public SourceBindingTarget(BindingScope scope, String className, String fieldPath,
            SourceBindingSlot slot, String classDeclarationId) {
        this(scope, className, fieldPath, slot, classDeclarationId, "", "", "");
    }

    public SourceBindingTarget(BindingScope scope, String className, String fieldPath,
            SourceBindingSlot slot) {
        this(scope, className, fieldPath, slot, "", "", "", "");
    }

    public SourceBindingTarget {
        if (scope == null) throw new IllegalArgumentException("Binding scope is required");
        className = cleanRequired(className, "class name");
        fieldPath = clean(fieldPath);
        if (slot == null) throw new IllegalArgumentException("Binding slot is required");
        classDeclarationId = clean(classDeclarationId);
        contextClassName = clean(contextClassName);
        contextFieldPath = clean(contextFieldPath);
        contextClassDeclarationId = clean(contextClassDeclarationId);
        if (slot.scope() != scope) {
            throw new IllegalArgumentException(
                    "Source binding slot " + slot + " has scope " + slot.scope()
                            + ", not " + scope);
        }
        if ((scope == BindingScope.FIELD_VALUE || scope == BindingScope.ON_DEMAND_FIELD) && fieldPath.isBlank()) {
            throw new IllegalArgumentException("A field-value binding needs a field path");
        }
        if (scope != BindingScope.FIELD_VALUE && scope != BindingScope.ON_DEMAND_FIELD && !fieldPath.isBlank()) {
            throw new IllegalArgumentException(
                    "Only a field binding may name a field path");
        }
        if (scope != BindingScope.FIELD_VALUE
                && (!contextClassName.isBlank() || !contextFieldPath.isBlank()
                || !contextClassDeclarationId.isBlank())) {
            throw new IllegalArgumentException(
                    "Only a field-value binding may name an ownership context");
        }
        if (contextClassName.isBlank() != contextFieldPath.isBlank()) {
            throw new IllegalArgumentException(
                    "An ownership context needs both its class and field path");
        }
    }

    public static SourceBindingTarget classPopulation(String className) {
        return new SourceBindingTarget(
                BindingScope.CLASS_POPULATION, className, "",
                SourceBindingSlot.CLASS_POPULATION);
    }

    public static SourceBindingTarget populationAdmission(String className) {
        return new SourceBindingTarget(BindingScope.CLASS_POPULATION, className, "",
                SourceBindingSlot.POPULATION_ADMISSION);
    }

    public static SourceBindingTarget additionalClassPopulation(String className) {
        return new SourceBindingTarget(BindingScope.CLASS_POPULATION, className, "",
                SourceBindingSlot.ADDITIONAL_CLASS_POPULATION);
    }

    public static SourceBindingTarget onDemand(String className, String declarationId, String fieldName) {
        return new SourceBindingTarget(BindingScope.ON_DEMAND_FIELD, className, fieldName,
                SourceBindingSlot.ON_DEMAND, declarationId);
    }

    public static SourceBindingTarget classIdentity(String className) {
        return new SourceBindingTarget(BindingScope.CLASS_IDENTITY, className, "",
                SourceBindingSlot.CLASS_IDENTITY);
    }

    public static SourceBindingTarget classNames(
            String className, SourceBindingSlot slot) {
        return new SourceBindingTarget(BindingScope.CLASS_NAMES, className, "", slot);
    }

    public static SourceBindingTarget sourceCorrespondence(
            String className, SourceBindingSlot slot) {
        return new SourceBindingTarget(
                BindingScope.SOURCE_CORRESPONDENCE, className, "", slot);
    }

    public static SourceBindingTarget fieldValue(
            String className, String fieldPath, SourceBindingSlot slot) {
        return new SourceBindingTarget(
                BindingScope.FIELD_VALUE, className, fieldPath, slot);
    }

    /** A value source used only when an owned component is produced at one site. */
    public static SourceBindingTarget ownedFieldValue(
            String className, String fieldPath,
            String ownerClassName, String ownerFieldPath,
            SourceBindingSlot slot) {
        return new SourceBindingTarget(BindingScope.FIELD_VALUE, className, fieldPath,
                slot, "", ownerClassName, ownerFieldPath, "");
    }

    public boolean contextual() {
        return !contextClassName.isBlank();
    }

    /** The field or class this binding applies to, including an owned production site. */
    public String description() {
        String target = fieldPath.isBlank() ? className : className + "." + fieldPath;
        return contextual() ? target + " (when produced by " + contextClassName
                + "." + contextFieldPath + ")" : target;
    }

    /** Slot replacement remains compatible with callers that have not yet resolved the
     * readable class hint to an id. The id is the durable resolver; it is deliberately
     * not a second dimension of slot identity. */
    @Override public boolean equals(Object other) {
        return other instanceof SourceBindingTarget that
                && scope == that.scope
                && className.equals(that.className)
                && fieldPath.equals(that.fieldPath)
                && contextClassName.equals(that.contextClassName)
                && contextFieldPath.equals(that.contextFieldPath)
                && slot == that.slot;
    }

    @Override public int hashCode() {
        return java.util.Objects.hash(scope, className, fieldPath, slot,
                contextClassName, contextFieldPath);
    }

    private static String cleanRequired(String value, String what) {
        String clean = clean(value);
        if (clean.isBlank()) throw new IllegalArgumentException(what + " is required");
        return clean;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
