package domain.runtime;

import domain.provenance.InstanceSources;

import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.Viewable;
import domain.DomainModel;
import domain.config.GeneratedClassModel;
import domain.config.FieldDefinitions;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.config.OnDemandFields;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Versioned, persisted semantic shape of a snapshot.
 *
 * <p>The graph is accumulated while the snapshot writer already walks every reachable
 * object. Consequently opening a saved domain does not have to rediscover its schema
 * by scanning tens or hundreds of thousands of instances. Inline VALUE objects are
 * ordinary graph nodes; their value/entity distinction is metadata and never changes
 * field traversal or rendering.
 */
public final class SnapshotFieldGraph {

    public static final int FORMAT_VERSION = 2;
    private static final int MAX_PATH_DEPTH = 6;

    public int version = FORMAT_VERSION;
    public Map<String, TypeShape> types = new LinkedHashMap<>();

    public SnapshotFieldGraph() {}

    /** Backward-compatible derivation for a snapshot written before the graph existed. */
    public static SnapshotFieldGraph derive(
            Collection<WikidataDynamicObject> roots) {
        Builder builder = builder();
        Set<WikidataDynamicObject> seen =
                Collections.newSetFromMap(new IdentityHashMap<>());
        if (roots != null) {
            for (WikidataDynamicObject root : roots) {
                derive(root, builder, seen);
            }
        }
        return builder.build();
    }

    private static void derive(Object value, Builder builder,
                               Set<WikidataDynamicObject> seen) {
        if (value instanceof WikidataDynamicObject object) {
            if (!seen.add(object)) {
                return;
            }
            builder.observe(object);
            for (Object nested : object.dynamicFieldValues().values()) {
                derive(nested, builder, seen);
            }
        } else if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                derive(item, builder, seen);
            }
        } else if (value instanceof Map<?, ?> map) {
            for (Object item : map.values()) {
                derive(item, builder, seen);
            }
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Every class the snapshot actually represents — carried by, or referenced from,
     *  its instances. The CURATABLE set: a field-only class such as {@code Language} is
     *  here (its instances are type-stamped), independent of whether it is served. The
     *  {@code member} bit only distinguishes {@link #memberTypes()} (served on the quiz
     *  web UI) from the referenced classes; it does not gate what exists. */
    public List<String> allTypes() {
        List<String> result = new ArrayList<>();
        for (TypeShape type : types.values()) {
            if (hasSubstance(type)) {
                result.add(type.name);
            }
        }
        return result;
    }

    /** Whether instances of this type are parts of another object (an owned component). */
    public boolean isPart(String typeName) {
        TypeShape type = typeName == null ? null : types.get(typeName);
        return type != null && type.part;
    }

    /** The subset of {@link #allTypes()} served on the quiz web UI — the explicit
     *  member roots supplied at save (see {@code markMembers}), minus the parts. */
    public List<String> memberTypes() {
        List<String> result = new ArrayList<>();
        for (TypeShape type : types.values()) {
            // …and never a PART, whatever an older snapshot marked: it is read inside
            // its owner, never served in its own right.
            if (type.member && !type.part && hasSubstance(type)) {
                result.add(type.name);
            }
        }
        return result;
    }

    public String baseType(String typeName) {
        TypeShape type = types.get(typeName);
        return type == null || type.baseType == null || type.baseType.isBlank()
                ? null : type.baseType;
    }

    public void declareExhaustiveValues(
            String typeName, String fieldName, Collection<String> values) {
        TypeShape type = types.computeIfAbsent(typeName, TypeShape::new);
        FieldShape field = type.fields.computeIfAbsent(fieldName, FieldShape::new);
        field.allowedValues = values == null ? new ArrayList<>()
                : values.stream().filter(java.util.Objects::nonNull).distinct()
                        .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        field.exhaustiveValues = true;
    }

    public domain.DomainModel.ValueSelection valueSelection(
            String typeName, objectview.field.FieldPath path) {
        if (typeName == null || path == null || path.segments().isEmpty()) return null;
        TypeShape type = types.get(typeName);
        FieldShape field = null;
        for (int i = 0; type != null && i < path.segments().size(); i++) {
            field = type.fields.get(path.segments().get(i));
            if (field == null) return null;
            if (i + 1 < path.segments().size()) type = types.get(field.primaryTargetType());
        }
        return field != null && field.exhaustiveValues
                ? new domain.DomainModel.ValueSelection(field.allowedValues, true) : null;
    }

    private static boolean hasSubstance(TypeShape type) {
        return !type.fields.isEmpty()
                && !(type.fields.size() == 1
                && type.fields.containsKey("wikidata"));
    }

    /**
     * Canonical top-level schema reconstructed directly from the persisted field
     * graph. No instance sampling or type-label parsing is needed on load.
     */
    public FieldSchema fieldSchema(
            String typeName, Set<String> extraStructuralFields) {
        TypeShape type = types.get(typeName);
        if (type == null) {
            return null;
        }
        Set<String> extra = extraStructuralFields == null
                ? Set.of() : extraStructuralFields;
        List<FieldRef> refs = new ArrayList<>();
        for (FieldShape field : type.fields.values()) {
            FieldKind valueKind = field.reference
                    ? FieldKind.REFERENCE : field.scalarKind();
            // Carry the persisted DISPLAY designation back onto the schema so a loaded
            // snapshot marks its display field the same way reflection does — the config
            // guard then suppresses the synthetic "Display label" and rendering consumes
            // the field as the title instead of a duplicate row.
            refs.add(FieldRef.withMapKeyType(FieldRef.described(
                    field.name,
                    field.label == null || field.label.isBlank()
                            ? field.name : field.label,
                    field.role(),
                    field.domainKind(), valueKind,
                    field.typeLabel(), field.reference, field.collection,
                    field.primaryTargetType(),
                    field.structural || extra.contains(field.name),
                    field.minor,
                    field.inline && !field.reference,
                    field.embedded || (field.inline && field.reference),
                    field.link, field.linkText,
                    field.annotatedReference, field.opensWithOwner, "", field.hiddenByDefault), field.mapKeyType));
        }
        List<FieldRef> immutable = List.copyOf(refs);
        return () -> immutable;
    }

    /**
     * Small shape-bearing object tree for the existing dynamic field editor API.
     * Values are placeholders; all authoritative labels and nesting come from
     * {@link #fieldSchema(String, Set)}.
     */
    public WikidataDynamicObject shapeSample(String typeName) {
        return shapeSample(typeName, new LinkedHashSet<>(), 0);
    }

    private WikidataDynamicObject shapeSample(String typeName,
                                               Set<String> chain,
                                               int depth) {
        TypeShape type = types.get(typeName);
        if (type == null) {
            return null;
        }
        WikidataDynamicObject sample =
                new WikidataDynamicObject("__shape__:" + typeName, typeName);
        sample.type(typeName);
        sample.valueObject(type.valueObject);
        sample.part(type.part);
        if (depth > MAX_PATH_DEPTH || !chain.add(typeName)) {
            return sample;
        }
        for (FieldShape field : type.fields.values()) {
            Object value;
            String target = field.primaryTargetType();
            if (field.reference && target != null) {
                value = shapeSample(target, new LinkedHashSet<>(chain), depth + 1);
            } else {
                value = field.placeholder();
            }
            if (field.mapKeyType != null && !field.mapKeyType.isBlank()) {
                var key = shapeSample(field.mapKeyType, new LinkedHashSet<>(chain), depth + 1);
                value = key == null || value == null ? Map.of() : Map.of(key, value);
            } else if (field.collection) {
                value = value == null ? List.of() : List.of(value);
            }
            if (value != null) {
                sample.put(field.name, value);
            }
        }
        chain.remove(typeName);
        return sample;
    }

    public static final class Builder {
        private final SnapshotFieldGraph graph = new SnapshotFieldGraph();

        /**
         * Observe one object only. The snapshot writer invokes this from its existing
         * reachability walk, so graph construction adds no second instance traversal.
         */
        public void observe(WikidataDynamicObject object) {
            if (object == null || !object.hasTypeStamp()
                    || object.typeName() == null
                    || object.typeName().isBlank()) {
                return;
            }
            java.util.Set<String> classes = object.directClassNames();
            if (classes.isEmpty()) classes = java.util.Set.of(object.typeName());
            for (String className : classes) {
                // Plumbing is not schema: a reify's internal subject load type must not
                // become a type in the graph the apps read their classes from.
                if (WikidataDynamicObject.isInternalClassName(className)) {
                    continue;
                }
                TypeShape type = graph.types.computeIfAbsent(className, TypeShape::new);
                type.member |= !object.isValueObject();
                type.valueObject |= object.isValueObject();
                // Observed like the other shape bits: a type is a part when the
                // objects carrying it are.
                type.part |= object.isPart();
                for (Map.Entry<String, Object> entry
                        : object.dynamicFieldValues().entrySet()) {
                    type.fields.computeIfAbsent(entry.getKey(), FieldShape::new)
                            .observe(entry.getValue());
                }
                // Dynamic values are only one half of the artificial class. Keep the
                // annotation-declared semantic fields on their shared carrier too — in
                // particular WikidataDynamicObject.wikidataSource. Otherwise an object
                // can visibly carry provenance before save while its persisted class
                // configuration says the field does not exist.
                if (!object.dynamicFieldValues().isEmpty()) {
                    objectview.field.FieldSet fields = InstanceSources.backing(object);
                    for (objectview.field.FieldRef field : fields.fields()) {
                        if (InstanceSources.FIELD.equals(field.name())
                                || object.dynamicFieldValues().containsKey(field.name())) continue;
                        if (field.role() == objectview.field.FieldRole.NONE
                                && !field.link() && !field.reference()) continue;
                        FieldShape shape = type.fields.computeIfAbsent(field.name(), FieldShape::new);
                        shape.declare(field);
                        shape.observe(fields.read(field.name()));
                    }
                }
            }
        }

        /**
         * Add the producing domain's declared shape after observing its values.
         * Observation remains authoritative for actual cardinality/targets; the
         * declaration fills gaps left by null fields and empty collections.
         */
        public void declare(DomainModel domain) {
            if (domain == null) {
                return;
            }
            for (String typeName : domain.types()) {
                if (typeName == null || typeName.isBlank()
                        || WikidataDynamicObject.isInternalClassName(typeName)) {
                    continue;
                }
                TypeShape type = graph.types.computeIfAbsent(
                        typeName, TypeShape::new);
                String baseType = domain.baseType(typeName);
                type.baseType = WikidataDynamicObject.isInternalClassName(baseType)
                        ? null : baseType;
                declareType(typeName, domain, new LinkedHashSet<>());
            }
        }

        /**
         * Add the exact ModelBuilder declaration that produced a generated pool.
         * Observed values remain authoritative; this supplies declaration-only shape
         * such as null fields, empty typed collections, inheritance and render metadata.
         */
        public void declare(GeneratedProjectModel model) {
            if (model == null) {
                return;
            }
            Set<String> seen = new LinkedHashSet<>();
            for (GeneratedClassModel generatedClass : model.classes()) {
                if (generatedClass == null
                        || WikidataDynamicObject.isInternalClassName(
                                generatedClass.className())
                        || !seen.add(generatedClass.className())) {
                    continue;
                }
                TypeShape type = graph.types.computeIfAbsent(
                        generatedClass.className(), TypeShape::new);
                String baseType = generatedClass.baseClassName();
                type.baseType = WikidataDynamicObject.isInternalClassName(baseType)
                        ? null : baseType;
                var outlineFields = GroupClassSpec.childOutlineFields(model, generatedClass);
                for (GeneratedFieldModel generatedField
                        : generatedClass.effectiveFields(model)) {
                    if (generatedField == null || OnDemandFields.isOnDemand(generatedField)
                            || generatedField.name() == null || generatedField.name().isBlank()) {
                        continue;
                    }
                    FieldRef declared = FieldDefinitions.toFieldRef(
                            generatedField.definition());
                    if (generatedField.cardinality() == domain.config.FieldCardinality.MAP) {
                        declared = FieldRef.withMapKeyType(declared, generatedField.mapKeyClassName());
                    }
                    if (outlineFields.contains(generatedField.name())) {
                        declared = FieldRef.withStructural(declared, true);
                    }
                    FieldShape shape = type.fields.computeIfAbsent(
                            generatedField.name(), FieldShape::new);
                    shape.declare(declared);
                    // The generated model's name field IS the class's display (like a
                    // @DisplayField on a reflection class), so persist it as DISPLAY —
                    // otherwise a generated snapshot shows the synthetic "Display label"
                    // instead of its name, unlike a re-exported reflection domain.
                    if (generatedField.isNameField()) {
                        shape.display = true;
                    }
                    if (declared != null && declared.targetType() != null
                            && !declared.targetType().isBlank()
                            && !WikidataDynamicObject.isInternalClassName(
                                    declared.targetType())) {
                        graph.types.computeIfAbsent(
                                declared.targetType(), TypeShape::new);
                    }
                }
                for (domain.config.ConfiguredInstanceFields.Field configured
                        : domain.config.ConfiguredInstanceFields.of(
                                generatedClass, model, domain.datasource.Datasources.standard())) {
                    FieldRef declared = domain.config.ConfiguredInstanceFields
                            .toFieldRef(configured);
                    type.fields.computeIfAbsent(
                            declared.name(), FieldShape::new).declare(declared);
                    if (configured.valueSchema().kind()
                            == domain.datasource.api.SourceValueKind.ENTITY_REFERENCE) {
                        declareReferenceType(configured.referenceType(),
                                new LinkedHashSet<>());
                    }
                }
                if (generatedClass.reifiesStatements()) {
                    type.fields.computeIfAbsent("source", FieldShape::new)
                            .declare(FieldRef.withStructural(
                                    FieldRef.of("source", FieldKind.REFERENCE,
                                            "Viewable", true, false, false),
                                    true));
                }
            }
        }

        /** Declare a provider-owned structured reference from its one reflected
         * contract. This lets a saved snapshot offer nested operation paths without
         * scanning values or inventing a second schema description. */
        private void declareReferenceType(
                Class<? extends Viewable> referenceType,
                Set<Class<? extends Viewable>> seen) {
            if (referenceType == null || referenceType == Viewable.class
                    || !seen.add(referenceType)) {
                return;
            }
            String typeName = referenceType.getSimpleName();
            TypeShape type = graph.types.computeIfAbsent(typeName, TypeShape::new);
            for (java.lang.reflect.Field reflected
                    : objectview.ViewableAdapter.getAllFields(referenceType)) {
                FieldRef declared = objectview.field.ReflectionFieldSet.describe(
                        reflected, referenceType);
                type.fields.computeIfAbsent(declared.name(), FieldShape::new)
                        .declare(declared);
                Class<? extends Viewable> nested =
                        objectview.field.ViewableFieldPaths.nestedViewableClass(reflected);
                if (nested != null && !declared.structural()) {
                    declareReferenceType(nested, seen);
                }
            }
        }

        /** Root membership is domain topology, not reachability. After the full graph
         * has been observed/declared, mark only explicitly supplied member-root types. */
        public void markMembers(
                Collection<WikidataDynamicObject> memberRoots) {
            for (TypeShape type : graph.types.values()) {
                type.member = false;
            }
            if (memberRoots == null) {
                return;
            }
            for (WikidataDynamicObject root : memberRoots) {
                if (root == null || root.isValueObject()
                        || root.typeName() == null || root.typeName().isBlank()) {
                    continue;
                }
                // A PART is in the pool because it is reachable, not because it is a
                // root: an owned component has no name and no independent existence, so
                // listing its type as a served dataset would offer the reader a list of
                // things that cannot be told apart or spoken about.
                if (root.isPart()) {
                    continue;
                }
                for (String directClass : root.directClassNames()) {
                    markMemberAndBases(directClass);
                }
            }
        }

        private void markMemberAndBases(String className) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            String current = className;
            while (current != null && !current.isBlank() && seen.add(current)
                    && !WikidataDynamicObject.isInternalClassName(current)) {
                TypeShape type = graph.types.computeIfAbsent(current, TypeShape::new);
                type.member = true;
                current = type.baseType;
            }
        }

        private void declareType(String typeName, DomainModel domain,
                                 Set<String> chain) {
            if (WikidataDynamicObject.isInternalClassName(typeName)) {
                return;
            }
            FieldSchema schema = InstanceSources.backingSchema(domain.fieldSchema(typeName));
            if (schema == null || !chain.add(typeName)) {
                return;
            }
            TypeShape type = graph.types.computeIfAbsent(
                    typeName, TypeShape::new);
            String baseType = domain.baseType(typeName);
            type.baseType = WikidataDynamicObject.isInternalClassName(baseType)
                    ? null : baseType;
            for (FieldRef declared : schema.fields()) {
                if (declared == null || declared.name() == null
                        || declared.name().isBlank()
                        || InstanceSources.FIELD.equals(declared.name())) {
                    continue;
                }
                FieldShape field = type.fields.computeIfAbsent(
                        declared.name(), FieldShape::new);
                field.declare(declared);
                domain.DomainModel.ValueSelection selection = domain.valueSelection(
                        typeName, objectview.field.FieldPath.of(declared.name()));
                if (selection != null && selection.exhaustive()) {
                    field.allowedValues = new ArrayList<>(selection.values());
                    field.exhaustiveValues = true;
                }
                String target = declared.targetType();
                if (!declared.structural() && target != null
                        && !target.isBlank()
                        && !WikidataDynamicObject.isInternalClassName(target)) {
                    graph.types.computeIfAbsent(
                            target, TypeShape::new);
                    declareType(target, domain,
                            new LinkedHashSet<>(chain));
                }
            }
            chain.remove(typeName);
        }

        public SnapshotFieldGraph build() {
            return graph;
        }
    }

    public static final class TypeShape {
        public String name;
        public boolean member;
        public boolean valueObject;
        /** Instances are PARTS of another object: an owned component, in the pool
         *  because it is reachable rather than because it is a root. Persisted so a
         *  loaded snapshot still knows not to serve it as a dataset of its own. */
        public boolean part;
        public String baseType;
        public Map<String, FieldShape> fields = new LinkedHashMap<>();

        public TypeShape() {}

        TypeShape(String name) {
            this.name = name;
        }
    }

    public static final class FieldShape {
        public String name;
        public boolean scalarObserved;
        public boolean collection;
        public boolean reference;
        public boolean structural;
        public boolean minor;
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean hiddenByDefault;
        public boolean inline;
        /** Structured embedding, separate from scalar inline presentation. Older
         * snapshots omit it and are migrated from inline+reference when read. */
        public boolean embedded;
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean opensWithOwner;
        public boolean link;
        public String linkText = "";
        public boolean annotatedReference;
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public String mapKeyType = "";
        // This field is the type's DISPLAY field (a @DisplayField in the source model).
        // Persisted so a loaded snapshot knows which field backs getDisplayName(), instead
        // of losing that designation and showing the synthetic "Display label" alongside it.
        public boolean display;
        /** Human-facing field label; absent in older snapshots. */
        public String label = "";
        /** Semantic role; absent in older snapshots, where display is retained above. */
        public String role = "";
        public String scalarKind = FieldKind.UNKNOWN.name();
        public String scalarTypeLabel = "";
        public List<String> targetTypes = new ArrayList<>();
        /** Explicit closed vocabulary; unlike observed values, safe for a non-editable picker. */
        public List<String> allowedValues = new ArrayList<>();
        public boolean exhaustiveValues;

        public FieldShape() {}

        FieldShape(String name) {
            this.name = name;
        }

        void declare(FieldRef field) {
            if (field == null) {
                return;
            }
            collection |= field.collection();
            reference |= field.reference();
            structural |= field.structural();
            minor |= field.minor();
            hiddenByDefault |= field.hiddenByDefault();
            inline |= field.inline();
            embedded |= field.embedded();
            opensWithOwner |= field.opensWithOwner();
            link |= field.link();
            if (field.linkText() != null && !field.linkText().isBlank()) {
                linkText = field.linkText();
            }
            annotatedReference |= field.annotatedReference();
            if (!field.mapKeyType().isBlank()) mapKeyType = field.mapKeyType();
            if (field.label() != null && !field.label().isBlank()) {
                label = field.label();
            }
            if (field.role() != null && field.role() != FieldRole.NONE) {
                role = field.role().name();
            }
            // Recognized by ROLE, never by the field name: a real @DisplayField field is
            // DISPLAY-role, while the synthetic contract alias uses the reserved key.
            display |= field.role() == FieldRole.DISPLAY
                    && !objectview.field.ViewableContractFieldSet.DISPLAY_KEY.equals(field.name());
            String target = field.targetType();
            if (target != null && !target.isBlank()
                    && !targetTypes.contains(target)) {
                targetTypes.add(target);
            }
            if (!field.reference()) {
                declareKind(field.valueKind());
                // A declared ORDERED (a @Numeric field) is authoritative over the kind
                // OBSERVED from values: "300 million"/"100" observe as TEXT, but the
                // declaration says it's a number. Without this the annotation is lost
                // whenever observe() ran first, and the field would sort as text.
                if (field.valueKind() == FieldKind.ORDERED) {
                    scalarKind = FieldKind.ORDERED.name();
                }
                String label = elementTypeLabel(field.typeLabel() == null
                        ? "" : field.typeLabel().trim());
                if (!label.isBlank()) {
                    // The declared label is more precise than the kind fallback
                    // ("FlexibleDate", not merely "Ordered").
                    scalarTypeLabel = label;
                }
            }
        }

        FieldRole role() {
            if (role != null && !role.isBlank()) {
                try {
                    return FieldRole.valueOf(role);
                } catch (IllegalArgumentException ignored) {
                    // A newer producer's role remains an ordinary field to this reader.
                }
            }
            return display ? FieldRole.DISPLAY : FieldRole.NONE;
        }

        void declareKind(FieldKind kind) {
            if (kind == null || kind == FieldKind.UNKNOWN
                    || kind == FieldKind.COLLECTION
                    || kind == FieldKind.REFERENCE) {
                return;
            }
            if (scalarKind() == FieldKind.UNKNOWN) {
                scalarKind = kind.name();
            }
            if (scalarTypeLabel == null || scalarTypeLabel.isBlank()) {
                scalarTypeLabel = switch (kind) {
                    case BOOLEAN -> "Boolean";
                    case ORDERED -> "Ordered";
                    case TEXT -> "String";
                    case MEDIA -> "MediaValue";
                    default -> "";
                };
            }
        }

        private static String elementTypeLabel(String label) {
            int open = label.indexOf('<');
            int close = label.lastIndexOf('>');
            if (open < 0 || close <= open) {
                return label;
            }
            String inside = label.substring(open + 1, close).trim();
            // For Map<K,V>, the value is the field's element type.
            int comma = inside.lastIndexOf(',');
            return comma < 0 ? inside : inside.substring(comma + 1).trim();
        }

        void observe(Object value) {
            if (value instanceof Collection<?> collectionValue) {
                collection = true;
                for (Object item : collectionValue) {
                    observeAtom(item);
                }
            } else if (value instanceof Map<?, ?> mapValue) {
                collection = true;
                for (Object item : mapValue.values()) {
                    observeAtom(item);
                }
            } else {
                scalarObserved = true;
                observeAtom(value);
            }
        }

        private void observeAtom(Object value) {
            if (value == null) {
                return;
            }
            if (value instanceof WikidataDynamicObject dynamic
                    && !dynamic.hasTypeStamp()
                    && (dynamic.dynamicFieldValues().isEmpty()
                    || (dynamic.dynamicFieldValues().size() == 1
                    && dynamic.dynamicFieldValues().containsKey("wikidata")))) {
                observeAtom(dynamic.getDisplayName());
                return;
            }
            if (value instanceof Viewable viewable) {
                reference = true;
                String target = viewable.typeName();
                if (target != null && !target.isBlank()
                        && !"WikidataDynamicObject".equals(target)
                        && !targetTypes.contains(target)) {
                    targetTypes.add(target);
                }
                return;
            }
            FieldKind observed = FieldKind.ofValue(value);
            FieldKind previous = scalarKind();
            if (previous == FieldKind.UNKNOWN) {
                scalarKind = observed.name();
                scalarTypeLabel = value.getClass().getSimpleName();
            } else if (previous != observed) {
                scalarKind = FieldKind.UNKNOWN.name();
                scalarTypeLabel = "Object";
            }
        }

        public String primaryTargetType() {
            return targetTypes.isEmpty() ? null : targetTypes.get(0);
        }

        public FieldKind scalarKind() {
            try {
                return FieldKind.valueOf(scalarKind);
            } catch (Exception ignored) {
                return FieldKind.UNKNOWN;
            }
        }

        public FieldKind domainKind() {
            return collection ? FieldKind.COLLECTION
                    : reference ? FieldKind.REFERENCE : scalarKind();
        }

        public String typeLabel() {
            String element = reference && primaryTargetType() != null
                    ? primaryTargetType()
                    : scalarTypeLabel == null || scalarTypeLabel.isBlank()
                    ? "Object" : scalarTypeLabel;
            if (mapKeyType != null && !mapKeyType.isBlank()) return "Map<" + mapKeyType + ", " + element + ">";
            return collection ? "Collection<" + element + ">" : element;
        }

        Object placeholder() {
            return switch (scalarKind()) {
                case BOOLEAN -> false;
                case ORDERED -> 0;
                case MEDIA -> new WikidataMediaValue();
                default -> "";
            };
        }
    }

}
