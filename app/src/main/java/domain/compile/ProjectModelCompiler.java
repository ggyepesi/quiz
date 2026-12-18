package domain.compile;

import domain.config.*;

import java.util.*;

/**
 * Semantic-analysis boundary between the mutable editor model and runtime.
 *
 * <p>The compiler snapshots and validates the project, then resolves
 * inheritance, canonical field references, sort fields and class references
 * into immutable compiled values.</p>
 */
public final class ProjectModelCompiler {

    /** The one normalized snapshot and the immutable runtime view compiled from it. */
    public record Compilation(
            GeneratedProjectModel snapshot,
            CompiledProjectModel model) {
        public Compilation {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(model, "model");
        }
    }

    private ProjectModelCompiler() {
    }

    /**
     * The compiled model when it compiles, and nothing when it does not.
     *
     * <p>Refusing to RUN an invalid model is a gate; refusing to READ one is not. A model
     * under construction is invalid for most of the time someone is building it, so a
     * caller that merely describes what a model says — a snapshot save recording graph
     * state, a preview, a report — asks this and gets an empty answer, while generation
     * asks {@link #compile} and is stopped. The distinction is named here rather than
     * left to each caller to catch an exception and guess what to do with it.
     */
    public static Optional<CompiledProjectModel> compileIfValid(
            GeneratedProjectModel editable) {
        if (editable == null) return Optional.empty();
        try {
            return Optional.of(compile(editable));
        } catch (ModelCompilationException invalid) {
            return Optional.empty();
        }
    }

    public static CompiledProjectModel compile(
            GeneratedProjectModel editable) {

        return compileSnapshot(editable).model();
    }

    /**
     * Compiles once and retains the exact normalized snapshot the compiled values
     * describe. Execution must use this snapshot rather than returning to the mutable
     * editor model after validation.
     */
    public static Compilation compileSnapshot(
            GeneratedProjectModel editable) {

        if (editable == null) {
            throw new IllegalArgumentException(
                    "editable project must not be null");
        }

        // Never normalize the object currently owned by Swing controls.
        GeneratedProjectModel snapshot = editable.copy();
        // The owner reference's target is derived from the production sites. Derive it on
        // the snapshot, so an unsaved model never compiles against a stale target.
        domain.config.OwnedClassSemantics.synchronizeOwnerReferences(snapshot);
        snapshot.ensureDeclarationIdentities();
        GeneratedProjectModelValidator.ValidationResult validation =
                GeneratedProjectModelValidator.validate(snapshot);
        if (!validation.valid()) {
            throw new ModelCompilationException(validation);
        }

        List<CompiledClass> classes = new ArrayList<>();
        for (GeneratedClassModel clazz : snapshot.classes()) {
            classes.add(compileClass(snapshot, clazz));
        }

        CompiledProjectModel compiled = new CompiledProjectModel(
                snapshot.name(),
                snapshot.generationDepth(),
                snapshot.rootClass().declarationId(),
                snapshot.rootClass().className(),
                classes,
                snapshot.selections(),
                snapshot.entityRepresentationRules());
        return new Compilation(snapshot, compiled);
    }

    private static LinkPopulationBound.Publication statementLinkPopulation(
            GeneratedProjectModel project, GeneratedClassModel statement) {
        if (statement.statementSource() == null) return null;
        String valueField = StatementFieldSemantics.statementValueFieldName(statement);
        for (var field : statement.effectiveFields(project)) {
            if (!field.name().equals(valueField) || field.linkPopulationBound() == null) continue;
            var bound = field.linkPopulationBound();
            var publication = bound.resolve(project.findClass(field.entityClassName()));
            return publication == null
                    ? new LinkPopulationBound.Publication(bound, Set.of()) : publication;
        }
        return null;
    }

    private static CompiledClass compileClass(
            GeneratedProjectModel project,
            GeneratedClassModel clazz) {

        GeneratedClassModel base =
                clazz.hasBase()
                        ? project.resolveClass(clazz.baseClassId(), clazz.baseClassName())
                        : null;

        StatementClassSource statement = clazz.statementSource();
        GeneratedClassModel statementSource =
                statement == null
                        ? null
                        : project.resolveClass(
                                statement.sourceClassId(), statement.sourceClassName());

        List<CompiledField> ownFields =
                compileFields(project, clazz.fields(), newIdentitySet());
        List<CompiledField> effectiveFields =
                compileFields(
                        project,
                        clazz.effectiveFields(project),
                        newIdentitySet());

        CompiledCanonical canonical =
                compileCanonical(
                        canonicalForCompilation(clazz),
                        effectiveFields,
                        clazz.className());

        return new CompiledClass(
                clazz.declarationId(),
                clazz.className(),
                clazz.displayClassName(),
                clazz.baseClassName(),
                base == null ? "" : base.className(),
                clazz.hasDiscriminator()
                        ? clazz.effectiveDiscriminatorPid()
                        : "",
                clazz.discriminatorQid(),
                clazz.subclassCondition().includeDescendants(),
                clazz.generationDepth(),
                clazz.classKind(),
                CompiledFieldSource.from(
                        clazz.effectiveInstanceMapping(project)),
                clazz.effectiveMembership(project),
                clazz.seedQids(),
                canonical,
                CompiledStatementSource.from(
                        statement,
                        statementSource == null
                                ? ""
                                : statementSource.className(),
                        StatementFieldSemantics.statementSubjectFieldName(clazz),
                        StatementFieldSemantics.statementValueFieldName(clazz),
                        statementLinkPopulation(project, clazz),
                        statement == null ? null : StatementMapFields.resolve(project, clazz)),
                CompiledAggregateSource.from(clazz.aggregateSource()),
                ownFields,
                effectiveFields);
    }

    private static CanonicalSpec canonicalForCompilation(GeneratedClassModel clazz) {
        CanonicalSpec canonical = clazz.canonical().copy();
        // Aggregate identity belongs exclusively to AggregateClassSource.keys. A
        // legacy/editor-written CanonicalSpec key is neither consulted nor copied into
        // runtime, so the two declarations cannot drift.
        if (clazz.classKind() == ClassKind.AGGREGATE) canonical.keyFields().clear();
        return canonical;
    }

    private static CompiledCanonical compileCanonical(
            CanonicalSpec source,
            List<CompiledField> effectiveFields,
            String className) {

        CanonicalSpec canonical =
                source == null ? new CanonicalSpec() : source;

        Map<String, CompiledField> fields =
                fieldIndex(effectiveFields);

        List<String> resolvedKeys = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        // Compilation resolves and de-duplicates the STORED field names; it does
        // not invent an identity key. Default selection is an earlier, explicit
        // model-editing operation (StatementCanonicalDefaults), and an empty list
        // must remain empty so editable and compiled execution stay equivalent.
        for (String configuredKey : canonical.keyFields()) {
            String configured = clean(configuredKey);
            CompiledField resolved =
                    fields.get(configured.toLowerCase(Locale.ROOT));

            if (resolved == null) {
                throw semanticError(
                        className,
                        "canonical key field '" + configured
                                + "' does not exist in effective fields");
            }

            String lower =
                    resolved.name().toLowerCase(Locale.ROOT);
            if (seen.add(lower)) {
                resolvedKeys.add(resolved.name());
            }
        }

        String resolvedDisplayField = "";
        if (canonical.displayNameMode()
                == CanonicalSpec.DisplayNameMode.FIELD) {

            String configured =
                    clean(canonical.displayNameField());
            CompiledField resolved =
                    fields.get(configured.toLowerCase(Locale.ROOT));

            if (resolved == null) {
                throw semanticError(
                        className,
                        "display-name field '" + configured
                                + "' does not exist in effective fields");
            }

            resolvedDisplayField = resolved.name();
        }

        return new CompiledCanonical(
                resolvedKeys,
                canonical.duplicatePolicy(),
                canonical.displayNameMode(),
                resolvedDisplayField,
                canonical.displayNameTemplate(),
                canonical.labelLanguage(),
                canonical.primaryListField(),
                canonical.missingKeyPolicy(),
                canonical.reductions(),
                canonical.keepIndividualStatements());
    }

    private static List<CompiledField> compileFields(
            GeneratedProjectModel project,
            List<GeneratedFieldModel> fields,
            Set<GeneratedFieldModel> activePath) {

        List<CompiledField> result = new ArrayList<>();

        for (GeneratedFieldModel field : fields) {
            if (field == null || field.isNameField()) {
                continue;
            }

            if (!activePath.add(field)) {
                throw semanticError(
                        field.name(),
                        "recursive nested-field containment detected");
            }

            try {
                GeneratedClassModel referenced =
                        field.entityClassName().isBlank()
                                ? null
                                : project.resolveClass(
                                        field.entityDeclarationId(), field.entityClassName());

                String resolvedSort =
                        resolveSortField(project, field, referenced);

                result.add(CompiledField.from(
                        field,
                        referenced == null
                                ? ""
                                : referenced.className(),
                        resolvedSort,
                        compileFields(
                                project,
                                field.fields(),
                                activePath)));
            } finally {
                activePath.remove(field);
            }
        }

        return result;
    }

    /**
     * A sort name belongs to the referenced entity class, not to the owning
     * class. Resolve it once here and preserve the configured name separately.
     */
    private static String resolveSortField(
            GeneratedProjectModel project,
            GeneratedFieldModel field,
            GeneratedClassModel referencedClass) {

        String configured = clean(field.sortFieldName());

        if (configured.isBlank()) {
            return "";
        }

        if (referencedClass == null) {
            throw semanticError(
                    field.name(),
                    "sort field '" + configured
                            + "' requires a modeled entity class");
        }

        for (GeneratedFieldModel candidate
                : referencedClass.effectiveFields(project)) {
            if (candidate != null
                    && configured.equalsIgnoreCase(
                            candidate.name())) {
                return candidate.name();
            }
        }

        throw semanticError(
                field.name(),
                "sort field '" + configured
                        + "' does not exist on class "
                        + referencedClass.className());
    }

    private static Map<String, CompiledField> fieldIndex(
            List<CompiledField> fields) {

        LinkedHashMap<String, CompiledField> index =
                new LinkedHashMap<>();
        for (CompiledField field : fields) {
            index.putIfAbsent(
                    field.name().toLowerCase(Locale.ROOT),
                    field);
        }
        return Collections.unmodifiableMap(index);
    }

    private static Set<GeneratedFieldModel> newIdentitySet() {
        return Collections.newSetFromMap(
                new IdentityHashMap<>());
    }

    private static ModelCompilationException semanticError(
            String location,
            String message) {
        return new ModelCompilationException(
                location == null || location.isBlank()
                        ? message
                        : location + ": " + message);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    public static final class ModelCompilationException
            extends IllegalArgumentException {

        private final GeneratedProjectModelValidator.ValidationResult
                validation;

        public ModelCompilationException(
                GeneratedProjectModelValidator.ValidationResult
                        validation) {

            super("Cannot compile invalid model:"
                    + System.lineSeparator()
                    + validation.format());
            this.validation = validation;
        }

        public ModelCompilationException(String message) {
            super("Cannot compile model: " + message);
            validation = null;
        }

        public GeneratedProjectModelValidator.ValidationResult
        validation() {
            return validation;
        }
    }
}
