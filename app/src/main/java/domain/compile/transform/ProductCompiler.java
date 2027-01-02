package domain.compile.transform;

import objectview.Viewable;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import domain.transform.app.ProductClass;
import domain.transform.app.ProductDomain;
import domain.transform.app.ProductField;
import domain.transform.app.ProductSchema;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.Quantity;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.TemplateGroupSnapshot;
import domain.transform.app.ConfiguredGroups;
import domain.config.FieldCardinality;
import domain.datasource.schema.FieldType;
import domain.config.FieldRenderMode;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.config.GroupTemplate;
import domain.config.FieldProductionKind;
import domain.config.InverseFieldResolution;
import domain.config.OwnedClassSemantics;
import domain.config.OnDemandFields;
import domain.config.PopulationSelection;
import domain.config.StatementFieldSemantics;
import domain.enrichment.TextPassageLinks;
import domain.provenance.QualifierSources;
import domain.provenance.CitedText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Compiles a declared model + loaded snapshot pool into a {@link ProductDomain}
 * once, at transform-context entry — THE bridge where wikidata conventions are
 * resolved so nothing downstream has to know them:
 *
 * <ul>
 *   <li>reference fields whose target class the model doesn't declare (e.g.
 *       {@code forWork} -&gt; {@code ForWork}) collapse to display-name strings;
 *       fields explicitly declared as unclassed entities instead remain generic
 *       identity-bearing references;
 *   <li>bare references (unstamped, no substance — e.g. the {@code type} values)
 *       collapse too (via {@link BareReferenceCollapse});
 *   <li>each field's shape and label come from the model declaration; instance
 *       samples never redefine schema;
 *   <li>legacy embedded {@code wikidata} links and an undeclared statement
 *       {@code source} reify back-ref are removed; a declared field with that name
 *       remains ordinary domain data; datasource provenance is
 *       supplied by the same declared instance-field mechanism as ModelBuilder.
 * </ul>
 *
 * The result is a typed {@link ProductSchema}; QID never surfaces as a field.
 */
public final class ProductCompiler {

    private ProductCompiler() {}

    public static ProductDomain compile(GeneratedProjectModel model,
                                        List<WikidataDynamicObject> pool) {
        return compile(model, pool, Map.of());
    }

    public static ProductDomain compile(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            Map<String, ? extends List<? extends Viewable>> persistedRoleSelections) {
        return compile(model, pool, persistedRoleSelections, classSchemas(model));
    }

    /** Compile declarations before reading or changing instance values. */
    public static ProductSchema classSchemas(GeneratedProjectModel model) {
        List<ProductClass> classes = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (GeneratedClassModel c : model.classes()) {
            if (c != null && seen.add(c.className())) classes.add(compileClass(model, c));
        }
        return new ProductSchema(classes, List.of());
    }

    /** Use the same compiled declarations that curation read before materializing the pool. */
    public static ProductDomain compile(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            Map<String, ? extends List<? extends Viewable>> persistedRoleSelections,
            ProductSchema classSchemas) {
        return compile(model, pool, persistedRoleSelections, classSchemas, population -> true, null, null, pool);
    }

    /** The workbench reads local populations from its live project model. */
    public static ProductDomain compileForWorkingProject(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            Map<String, ? extends List<? extends Viewable>> persistedRoleSelections,
            ProductSchema classSchemas) {
        return compile(model, pool, persistedRoleSelections, classSchemas,
                PopulationSelection::isImported, null, null, pool);
    }

    public static ProductDomain compileSaved(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            Map<String, ? extends List<? extends Viewable>> persistedRoleSelections,
            ProductSchema classSchemas, boolean workingProject, List<TemplateGroupSnapshot> templateGroups,
            Collection<? extends Viewable> memberCards) {
        return compile(model, pool, persistedRoleSelections, classSchemas,
                population -> !workingProject || population.isImported(), templateGroups, null, memberCards);
    }

    public static ProductDomain compileBuiltGroups(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
                                                   ProductSchema classSchemas, BuiltGroupMembership membership) {
        return compile(model, pool, Map.of(), classSchemas, population -> true, null, membership, pool);
    }

    private static ProductDomain compile(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            Map<String, ? extends List<? extends Viewable>> persistedRoleSelections,
            ProductSchema classSchemas, Predicate<PopulationSelection> includePopulation,
            List<TemplateGroupSnapshot> templateGroups, BuiltGroupMembership membership,
            Collection<? extends Viewable> memberCards) {
        QualifierSources.projectItemLabels(model, pool);
        // A modeled entity field is a typed boundary. Enforce it again at the serving
        // boundary as well as at generation finalization: an older or externally supplied
        // snapshot must not turn an unstamped or incompatible QID into a dead reference.
        EntityFieldTypeConstraints.apply(model, pool, null);
        // Capture semantic field roles while references are still canonical objects;
        // convention resolution below may collapse non-member references to labels.
        Map<String, List<Viewable>> roleSelections = new LinkedHashMap<>();
        Map<String, List<Viewable>> derivedRoleSelections =
                RoleSelections.materialize(model, pool);
        // Persisted membership describes the exact saved pool and wins while the role
        // definitions are unchanged. A changed/added/removed model role changes the key
        // set (keys are owner.field based), so re-materialize instead of silently using
        // stale snapshot semantics until the next regeneration.
        boolean definitionsMatch = persistedRoleSelections != null
                && !persistedRoleSelections.isEmpty()
                && persistedRoleSelections.keySet().equals(derivedRoleSelections.keySet());
        if (definitionsMatch) {
            persistedRoleSelections.forEach((name, members) ->
                    roleSelections.put(name, List.copyOf(members)));
        } else {
            roleSelections.putAll(derivedRoleSelections);
        }
        // A saved population is a selection too. Materialized here, while the pool
        // still holds every loaded instance, so a loaded domain offers it by name
        // beside the roles; a role keeps its name if the two ever collide.
        PopulationSelections.materialize(model, pool, includePopulation)
                .forEach(roleSelections::putIfAbsent);
        // The snapshot pool also carries presentation graphs (currently saved group
        // roots) beside the modeled instances. Product compilation owns ONLY instances
        // of classes declared by this model. Applying reference collapse to a
        // ViewableGroup turns its children/members into display strings, so the saved
        // facet tree is still present in the file but empty when TransformApp opens it.
        // Keep one explicit owner boundary and use it for every in-place normalization.
        Set<String> modeledTypes = model.classes().stream()
                .filter(java.util.Objects::nonNull)
                .map(GeneratedClassModel::className)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        // Ownership is membership: an object belongs here when it is stamped and one of
        // its direct classes is declared, whichever class happens to be its primary
        // carrier. typeName() alone missed members whose carrier is undeclared (#439).
        List<WikidataDynamicObject> modeledPool = pool.stream()
                .filter(value -> value != null && value.hasTypeStamp()
                        && value.directClassNames().stream().anyMatch(modeledTypes::contains))
                .toList();
        // 1. Drop Wikimedia-meta noise (e.g. "Wikimedia list article", a Wikinews
        //    article) from references before collapse — an entity's P31 `type` picks
        //    up such non-domain values, and they'd otherwise become bogus strings.
        filterNoiseReferences(modeledPool);
        // 2. References that name an unmodeled class read as their display-name
        //    string. An explicitly UNCLASSED entity is different: the declaration says
        //    to keep its identity and label without inventing a target class.
        collapseUnmodeledReferences(model, modeledPool);
        // 3. A declared entity field keeps compatible stamped references even when the
        //    referent is outside the loaded top-level population. Other raw references
        //    still collapse to labels.
        List<String> memberList = memberClasses(model, modeledPool);
        collapseReferencesOutsideDeclaredEntityFields(model, modeledPool);

        // 4. Remove legacy extraction plumbing. Datasource provenance is exposed
        //    through ConfiguredInstanceFields below, not a second dynamic field.
        stripUndeclaredStatementSource(model, modeledPool);
        stripLegacyWikidata(modeledPool);
        // 5. Drop the reify forward list (`__Nomination`): the declared model never
        //    had it, so the relation stays one-directional (like Constellation/Star —
        //    navigate Nomination as its own member type, no auto-materialized inverse).
        stripReifyLists(model, modeledPool);

        // Datasource instance fields are derived from retained source facts. Generated
        // ModelBuilder classes receive the same values in GeneratedViewableMapper;
        // dynamic TransformApp instances receive them here as transient view fields.
        // Keeping them out of dynamicFieldValues() prevents a derived provenance link
        // from becoming a second persisted domain-data path.
        materializeConfiguredInstanceFields(model, modeledPool);
        TextPassageLinks.install(model, modeledPool);

        ProductSchema schema = classSchemas.withMembers(memberList);
        if (model.isStaticDatasource()) {
            for (var record : modeledPool) {
                record.dynamicFieldSchema(schema.fieldSchema(record.typeName()));
            }
        }
        applyDeclaredCardinality(modeledPool, schema);
        PopulationRanks.apply(model, modeledPool, () -> schema);
        ReferencePresence.apply(model, modeledPool);
        // Give every instance of a class the SAME field order (its ProductClass
        // order), so cards read consistently instead of each entity's raw
        // extraction-insertion order.
        reorderInstanceFields(modeledPool, schema);
        // The schema view is built lazily (only if the user opens it) and captures
        // the declared model so it can show ModelClass ↔ ProductClass side by side.
        // ProductDomain is generic — the wikidata universe is supplied here.
        return new ProductDomain(schema, pool, WikidataDynamicObject.class,
                () -> new domain.transform.app.ProductSchemaInspector(model, schema),
                roleSelections, ConfiguredGroups.rootBindings(model, pool, templateGroups, membership, memberCards));
    }

    /** Match generated instances' cardinality when the saved pool holds a compact
     * singleton or several provider values for a single field. Keep every provider value. */
    private static void applyDeclaredCardinality(List<WikidataDynamicObject> pool, ProductSchema schema) {
        Map<String, List<FieldRef>> fieldsByClass = new LinkedHashMap<>();
        for (WikidataDynamicObject object : pool) {
            List<FieldRef> fields = fieldsByClass.computeIfAbsent(object.typeName(), type -> {
                var declared = schema.fieldSchema(type);
                return declared == null ? List.of() : declared.fields();
            });
            for (FieldRef field : fields) {
                String name = field.name();
                Object value = object.get(name);
                if (field.collection() || field.kind() == FieldKind.COLLECTION) {
                    if (value != null && !(value instanceof Collection<?>) && !(value instanceof Map<?, ?>)) {
                        object.put(name, new ArrayList<>(List.of(value)));
                    }
                } else if (value instanceof Iterable<?>) {
                    // Project the first value of the declared kind without discarding the saved list.
                    object.runtimeFieldProjection(name, stored -> {
                        Object values = stored.get(name);
                        Object declared = FieldCardinality.firstMapped(values,
                                item -> FieldKind.ofValue(item) == field.kind() ? item : null);
                        return declared != null ? declared
                                : FieldCardinality.firstMapped(values, item -> item);
                    });
                }
            }
        }
    }

    private static void materializeConfiguredInstanceFields(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        Map<String, List<GeneratedFieldModel>> measuredFields = new LinkedHashMap<>();
        for (WikidataDynamicObject object : pool) {
            Map<String, domain.config.ConfiguredInstanceFields.Field> fields =
                    new LinkedHashMap<>();
            for (String className : object.directClassNames()) {
                GeneratedClassModel owner = model.findClass(className);
                if (owner == null) continue;
                for (domain.config.ConfiguredInstanceFields.Field field
                        : domain.config.ConfiguredInstanceFields.of(
                                owner, model, domain.datasource.Datasources.standard())) {
                    fields.putIfAbsent(field.name(), field);
                }
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (domain.config.ConfiguredInstanceFields.Field field
                    : fields.values()) {
                Object value = field.value(object);
                if (value != null && !(value instanceof String text && text.isBlank())) {
                    values.put(field.name(), value);
                }
            }
            object.runtimeFields(values);
            for (GeneratedFieldModel field : measuredFields.computeIfAbsent(object.typeName(), type -> {
                GeneratedClassModel owner = model.findClass(type);
                return owner == null ? List.of() : owner.effectiveFields(model).stream()
                        .filter(declared -> declared != null && declared.type() == FieldType.NUMBER
                                && !declared.unit().isBlank()).toList();
            })) {
                object.runtimeFieldProjection(field.name(),
                        stored -> measuredValue(stored.get(field.name()), field.unit()));
            }
        }
    }

    // Unlike the typed Java mapper, which can only hold a Quantity, a dynamic field keeps text
    // that is not a number rather than dropping the acquired value.
    private static Object measuredValue(Object raw, String unit) {
        if (raw instanceof Collection<?> values) {
            return values.stream().map(value -> measuredValue(value, unit)).toList();
        }
        Quantity quantity = Quantity.from(raw, unit);
        return quantity == null ? raw : quantity;
    }

    /** Reorder each stamped instance's fields to its ProductClass's field order —
     *  declared fields (model order) first, then any extras — so all instances of a
     *  class render their fields in the same order. */
    private static void reorderInstanceFields(List<WikidataDynamicObject> pool,
                                              ProductSchema schema) {
        for (WikidataDynamicObject o : pool) {
            if (o == null || !o.hasTypeStamp()) {
                continue;
            }
            ProductClass pc = schema.get(o.typeName());
            Map<String, Object> map = o.dynamicFields();
            if (pc == null || map.size() <= 1) {
                continue;
            }
            Map<String, Object> ordered = new LinkedHashMap<>();
            for (ProductField f : pc.fields()) {
                if (map.containsKey(f.name())) {
                    ordered.put(f.name(), map.get(f.name()));
                }
            }
            for (Map.Entry<String, Object> e : map.entrySet()) {
                ordered.putIfAbsent(e.getKey(), e.getValue());
            }
            map.clear();
            map.putAll(ordered);
        }
    }

    private static ProductClass compileClass(GeneratedProjectModel model,
                                             GeneratedClassModel c) {
        List<ProductField> fields = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        Set<String> outlineFields = GroupClassSpec.childOutlineFields(model, c);
        var cardGroup = GroupTemplate.forSource(model, c);
        FieldRef members = cardGroup != null && cardGroup.recordAsCard() ? cardGroup.cardMembers(model) : null;
        for (GeneratedFieldModel f : c.effectiveFields(model)) {
            if (f == null || OnDemandFields.isOnDemand(f) || !names.add(f.name())) {
                continue;
            }
            var compiled = compileField(model, c, f, outlineFields.contains(f.name()));
            fields.add(members != null && members.name().equals(f.name()) ? compiled.withDeclaration(members) : compiled);
        }
        // Datasource-contributed fields are ordinary declared fields here exactly as
        // in generated ModelBuilder classes. Model-derived fields (including an owned
        // instance's owner reference) are already in effectiveFields above.
        for (domain.config.ConfiguredInstanceFields.Field configured
                : domain.config.ConfiguredInstanceFields.of(
                        c, model, domain.datasource.Datasources.standard())) {
            objectview.field.FieldRef declaration =
                    domain.config.ConfiguredInstanceFields.toFieldRef(
                            configured);
            if (names.add(declaration.name())) {
                fields.add(ProductField.declared(declaration));
            }
        }
        // The reify `source` back-ref is structural — stripped, documented here.
        if (c.reifiesStatements() && names.add("source")) {
            fields.add(ProductField.structural("source"));
        }
        // One question, asked once. It used to read the canonical spec and then
        // correct the answer for owned classes, because a part borrows its owner's QID
        // and so looked like an entity to anything reading the id alone.
        return new ProductClass(c.className(), c.displayClassName(),
                c.baseClassName(), c.classKind().identityFromSource(), c.quizInput(),
                c.standaloneInstances() && !model.groupAcquisitionRecord(c.className()), fields);
    }

    private static ProductField compileField(
            GeneratedProjectModel model, GeneratedClassModel owner,
            GeneratedFieldModel f, boolean structural) {
        FieldType type = f.type();
        var membership = model.findGroupTemplate(f.membershipTemplateId());
        var groupCard = membership == null || !membership.recordAsCard() || !f.membershipValueField().isEmpty()
                ? null : membership.source(model);
        String target = groupCard == null ? f.entityClassName() : groupCard.className();
        boolean targetDeclared = type == FieldType.ENTITY
                && (f.unclassedEntity() || model.findClass(target) != null);
        boolean ownerReference = OwnedClassSemantics.isOwnerReferenceField(owner, f);
        boolean reference = targetDeclared || ownerReference;

        boolean collection = f.collection();

        String label = f.cardinality() == FieldCardinality.MAP ? f.displayType()
                : label(model, type, target, reference, collection);
        String nested = reference ? target : null;
        ProductField field = new ProductField(f.name(), label, reference, collection, nested, structural,
                type == FieldType.ENTITY);
        var declaration = f.renderMode().describe(field.asFieldRef(), ownerReference
                ? objectview.field.FieldRole.OWNER : objectview.field.FieldRole.NONE);
        if (reference && declaration.opensWithOwner()
                && f.mapping().productionKind() == FieldProductionKind.INVERT) {
            String inverse = InverseFieldResolution.resolve(f.mapping().inverseField(), f.mapping().propertyPid(),
                    InverseFieldResolution.forwardFields(model, nested, owner.className()));
            if (inverse != null && !inverse.contains(".")) {
                declaration = FieldRef.withInverseOwnerField(declaration, inverse);
            }
        }
        if (f.cardinality() == FieldCardinality.MAP) {
            declaration = FieldRef.withMapKeyType(declaration, f.mapKeyClassName());
        }
        declaration = FieldRef.withHiddenByDefault(declaration, f.hiddenByDefault());
        if (StatementFieldSemantics.isUnclassedEntityQualifierList(owner, f)) {
            declaration = FieldRef.withTerminalReferenceCollection(declaration);
            if (f.renderMode() == FieldRenderMode.WITH_SOURCES) {
                String property = f.mapping().qualifierPid();
                declaration = FieldRef.withValueText(declaration,
                        (record, value) -> QualifierSources.linkedLabel(record, property, value));
            }
        } else if (f.renderMode() == FieldRenderMode.WITH_SOURCES
                && FieldRenderMode.supportsTextSources(f.definition())) {
            declaration = FieldRef.withValueText(declaration,
                    (record, value) -> record instanceof WikidataDynamicObject instance
                            ? CitedText.links(value, instance.citedText(f.name())) : null);
        }
        return field.withDeclaration(declaration);
    }

    private static String label(GeneratedProjectModel model, FieldType type,
                                String target, boolean reference, boolean collection) {
        String base;
        if (reference) {
            GeneratedClassModel tc = model.findClass(target);
            base = tc != null ? tc.displayClassName()
                    : target == null || target.isBlank() ? "Viewable" : target;
        } else if (type == FieldType.ENTITY) {
            base = "String";   // an unmodeled / bare reference, read as its label
        } else {
            base = scalarLabel(type);
        }
        return collection ? "List<" + base + ">" : base;
    }

    private static String scalarLabel(FieldType type) {
        return switch (type) {
            case NUMBER -> "Number";
            case DATE -> "Date";
            case BOOLEAN -> "Boolean";
            case IMAGE -> "Image";
            case TEXT -> "Text";
            default -> "String";
        };
    }

    // --- convention resolution ------------------------------------------------

    /** Collapses, in place, values of ENTITY fields whose named target class
     *  isn't in the model — on instances stamped as the owning class. Explicitly
     *  unclassed entities retain their identity and label as generic references. */
    private static void collapseUnmodeledReferences(GeneratedProjectModel model,
                                                    List<WikidataDynamicObject> pool) {
        // (className, fieldName) pairs to collapse.
        Set<String> unmodeled = new LinkedHashSet<>();
        Set<String> seen = new LinkedHashSet<>();
        for (GeneratedClassModel c : model.classes()) {
            if (c == null || !seen.add(c.className())) {
                continue;
            }
            for (GeneratedFieldModel f : c.effectiveFields(model)) {
                if (f != null && f.type() == FieldType.ENTITY
                        && !f.unclassedEntity()
                        && !OwnedClassSemantics.isOwnerReferenceField(c, f)
                        && model.findClass(f.entityClassName()) == null) {
                    unmodeled.add(c.className() + " " + f.name());
                }
            }
        }
        if (unmodeled.isEmpty()) {
            return;
        }
        String separator = String.valueOf((char) 0);
        Set<String> primaryAliases = new LinkedHashSet<>();
        for (WikidataDynamicObject object : pool) {
            if (object == null) continue;
            for (GeneratedClassModel owner : model.classesOf(
                    object.directClassNames(), object.typeName())) {
                for (String field : object.dynamicFields().keySet()) {
                    if (unmodeled.contains(owner.className() + separator + field)) {
                        primaryAliases.add(object.typeName() + separator + field);
                    }
                }
            }
        }
        unmodeled.addAll(primaryAliases);
        for (WikidataDynamicObject o : pool) {
            if (o == null || !o.hasTypeStamp()) {
                continue;
            }
            for (Map.Entry<String, Object> e : o.dynamicFields().entrySet()) {
                if (unmodeled.contains(o.typeName() + " " + e.getKey())) {
                    e.setValue(toDisplayString(e.getValue()));
                }
            }
        }
    }

    /** The reify `source` back-ref is pure plumbing — remove it from a statement
     *  instance so no surface renders it (no view operation reads it either). A
     *  statement class that DECLARES a field of that name, in any role, owns it as
     *  domain data; which role it plays does not decide whether it survives. */
    private static void stripUndeclaredStatementSource(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        Set<String> legacyOwners = new LinkedHashSet<>();
        for (GeneratedClassModel owner : model.classes()) {
            if (owner != null && owner.reifiesStatements()
                    && owner.effectiveFields(model).stream().noneMatch(field ->
                    field != null && ModelStatementReifications.SYNTHETIC_SUBJECT_FIELD
                            .equals(field.name()))) {
                legacyOwners.add(owner.className());
            }
        }
        if (legacyOwners.isEmpty()) return;
        for (WikidataDynamicObject o : pool) {
            if (o != null && o.directClassNames().stream().anyMatch(legacyOwners::contains)) {
                o.remove(ModelStatementReifications.SYNTHETIC_SUBJECT_FIELD);
            }
        }
    }

    /** Remove the obsolete embedded link; wikidataSource is the declared field. */
    private static void stripLegacyWikidata(List<WikidataDynamicObject> pool) {
        for (WikidataDynamicObject o : pool) {
            if (o == null) {
                continue;
            }
            o.dynamicFields().remove("wikidata");
            o.dynamicFields().remove("Wikidata");
        }
    }

    /** A reference is Wikimedia-meta noise (a "Wikimedia list article", a Wikinews
     *  article, …) — not a domain value, so it's dropped from its field. */
    private static boolean isNoiseReference(Object v) {
        if (!(v instanceof WikidataDynamicObject w)) {
            return false;
        }
        String n = w.getDisplayName();
        if (n == null) {
            return false;
        }
        String s = n.toLowerCase();
        return s.contains("wikimedia") || s.contains("wikinews");
    }

    /** Drop Wikimedia-meta noise referents from every field, in place. */
    private static void filterNoiseReferences(List<WikidataDynamicObject> pool) {
        for (WikidataDynamicObject o : pool) {
            if (o == null) {
                continue;
            }
            for (Map.Entry<String, Object> e
                    : new ArrayList<>(o.dynamicFields().entrySet())) {
                Object v = e.getValue();
                if (isNoiseReference(v)) {
                    o.remove(e.getKey());
                } else if (v instanceof List<?> list) {
                    List<Object> kept = new ArrayList<>();
                    for (Object i : list) {
                        if (!isNoiseReference(i)) {
                            kept.add(i);
                        }
                    }
                    if (kept.size() != list.size()) {
                        if (kept.isEmpty()) {
                            o.remove(e.getKey());
                        } else {
                            o.dynamicFields().put(e.getKey(),
                                    kept.size() == 1 ? kept.get(0) : kept);
                        }
                    }
                }
            }
        }
    }

    /** Remove the reify forward-list field ({@code __Nomination}) from the source
     *  entities — the declared model never had it; the relation stays one-directional. */
    private static void stripReifyLists(GeneratedProjectModel model,
                                        List<WikidataDynamicObject> pool) {
        Set<String> keys = new LinkedHashSet<>();
        for (GeneratedClassModel c : model.classes()) {
            if (c != null && c.reifiesStatements()) {
                keys.add("__" + c.className());
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        for (WikidataDynamicObject o : pool) {
            if (o != null) {
                for (String k : keys) {
                    o.remove(k);
                }
            }
        }
    }

    /** A declared modeled or explicitly unclassed entity field, and the owned class's
     *  polymorphic owner field, keep references without making those referents top-level
     *  members. References in every other field collapse to text. */
    private static void collapseReferencesOutsideDeclaredEntityFields(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        Set<String> entityFields = new LinkedHashSet<>();
        for (GeneratedClassModel owner : model.classes()) {
            if (owner == null) continue;
            for (GeneratedFieldModel field : owner.effectiveFields(model)) {
                if (retainsEntityReference(model, owner, field)) {
                    entityFields.add(owner.className() + "\0" + field.name());
                }
            }
        }
        // The stored field map belongs to the object, not only to whichever one of its
        // configured classes became typeName(). Publish every declared entity field
        // through that primary carrier before the existing collapse pass reads it.
        String separator = String.valueOf((char) 0);
        for (WikidataDynamicObject object : pool) {
            if (object == null) continue;
            for (GeneratedClassModel owner : model.classesOf(
                    object.directClassNames(), object.typeName())) {
                for (GeneratedFieldModel field : owner.effectiveFields(model)) {
                    if (retainsEntityReference(model, owner, field)) {
                        entityFields.add(object.typeName() + separator + field.name());
                    }
                }
            }
        }
        for (WikidataDynamicObject o : pool) {
            if (o == null) {
                continue;
            }
            for (String key : new ArrayList<>(o.dynamicFields().keySet())) {
                if (!entityFields.contains(o.typeName() + "\0" + key)) {
                    o.dynamicFields().put(key,
                            collapseReference(o.dynamicFields().get(key)));
                }
            }
        }
    }

    private static boolean retainsEntityReference(
            GeneratedProjectModel model, GeneratedClassModel owner,
            GeneratedFieldModel field) {
        return field != null && field.type() == FieldType.ENTITY
                && (field.unclassedEntity()
                        || OwnedClassSemantics.isOwnerReferenceField(owner, field)
                        || model.findClass(field.entityClassName()) != null);
    }

    private static Object collapseReference(Object v) {
        if (v instanceof WikidataDynamicObject w) {
            return w.getDisplayName();
        }
        if (v instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object i : list) {
                out.add(collapseReference(i));
            }
            return out;
        }
        return v;
    }

    private static Object toDisplayString(Object v) {
        if (v instanceof WikidataDynamicObject w) {
            return w.getDisplayName();
        }
        if (v instanceof Collection<?> c) {
            List<Object> out = new ArrayList<>(c.size());
            for (Object i : c) {
                out.add(toDisplayString(i));
            }
            return out;
        }
        return v;
    }

    /** Member classes: declared classes that actually have STAMPED instances in
     *  the pool (a real entity you can select/browse), ordered as the model
     *  declares them. A declared class that only ever appears as a bare label —
     *  never stamped, e.g. the `type` values — stays a reference target, not a
     *  member. Identity-only entities (e.g. Category, whose only field is the
     *  wikidata link) ARE members: their QID identity is what you group by. */
    private static List<String> memberClasses(GeneratedProjectModel model,
                                              List<WikidataDynamicObject> pool) {
        Set<String> stamped = new LinkedHashSet<>();
        for (WikidataDynamicObject o : pool) {
            if (o != null && o.hasTypeStamp()) {
                stamped.addAll(o.directClassNames());
            }
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (GeneratedClassModel c : model.classes()) {
            if (c == null || !seen.add(c.className())) continue;
            String name = c.className();
            // An independently populated class is still available when every member
            // has been classified into a subtype.
            if (stamped.contains(name) || c.populationSource() != null
                    && stamped.stream().anyMatch(type -> model.isSameOrSubclass(type, name))) {
                out.add(name);
            }
        }
        return out;
    }

}
