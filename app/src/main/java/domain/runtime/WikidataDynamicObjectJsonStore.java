package domain.runtime;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import domain.DomainModel;
import domain.compile.transform.SelfReferenceLedger;
import domain.config.GeneratedProjectModel;
import domain.provenance.InstanceSources;
import domain.datasource.api.acquisition.PopulationSource;
import domain.provenance.QualifierSources;
import domain.provenance.CitedText;
import domain.datasource.graph.GraphDiscoveryState;
import objectview.field.FieldSchema;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Saves/loads extracted WikidataDynamicObject graphs.
 *
 * <p>One qid maps to one object. Reference fields (e.g. a constellation's
 * neighbours, which point at other constellations) make the graph cyclic and
 * deep, so objects are <b>not</b> inlined recursively — that would loop forever
 * or blow Jackson's nesting-depth limit. Instead the graph is flattened: every
 * reachable object is written once into a pool keyed by qid, and object-valued
 * fields are stored as {@link Ref} markers (just a qid) and re-linked on load.
 *
 * <p>The reader accepts the flattened format with inline or shared embedded images.
 * Older formats must be regenerated from their source/model.
 */
public class WikidataDynamicObjectJsonStore {

    private static final int INLINE_IMAGE_FORMAT_VERSION = 7;
    private static final int SHARED_IMAGE_FORMAT_VERSION = 8;

    // Object identity is ⟨typeKey, qid⟩, not the bare qid — so two entities that merely
    // share a name across types (a State "France" vs a ViewableGroup "France") never
    // merge. Pool key + Ref markers carry both parts. Keep the separator escaped: a raw
    // NUL byte makes this Java source look binary to Git and invalid to javac.
    private static final char SEP = '\0';

    private static String compositeKey(String type, String qid) {
        if (qid == null || qid.isBlank()) {
            return null;
        }
        return (type == null ? "" : type) + SEP + qid;
    }

    /** A stamped entity or a typed reference keeps its type identity. A bare reference
     *  can be absorbed into the one typed entity for its identifier. */
    private static String typePart(WikidataDynamicObject o) {
        return o != null && (o.hasTypeStamp() || o.hasTypedReferenceIdentity())
                ? storedTypeKey(o) : "";
    }

    /** The pool key's type part, never an internal load type: an entity keyed by plumbing
     *  would be a different entity after the plumbing is retracted. Falls back to the
     *  object's first real class, or to blank (absorbed as an untyped copy). */
    private static String storedTypeKey(WikidataDynamicObject o) {
        String key = o.typeKey();
        if (!WikidataDynamicObject.isInternalClassName(key)) {
            return key;
        }
        return o.directClassNames().stream()
                .filter(name -> !WikidataDynamicObject.isInternalClassName(name))
                .findFirst().orElse("");
    }

    /** Pool/ref key: ⟨typeKey, qid⟩. */
    private static String poolKey(WikidataDynamicObject o) {
        return o == null ? null : compositeKey(typePart(o), o.getIdentifier());
    }

    /** The qid part of a composite key. */
    private static String qidPart(String key) {
        if (key == null) {
            return null;
        }
        int i = key.indexOf(SEP);
        return i < 0 ? key : key.substring(i + 1);
    }

    private final ObjectMapper mapper;

    public WikidataDynamicObjectJsonStore() {
        this(new ObjectMapper());
    }

    /** Package seam for proving that snapshot loading never materializes a JSON tree. */
    WikidataDynamicObjectJsonStore(ObjectMapper mapper) {
        this.mapper = java.util.Objects.requireNonNull(mapper, "mapper");

        mapper.setVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE);
        mapper.setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY);

        mapper.activateDefaultTypingAsProperty(
                BasicPolymorphicTypeValidator.builder()
                        .allowIfSubType("domain.")
                        .allowIfSubType("java.util")
                        .allowIfSubType("java.lang")
                        .build(),
                ObjectMapper.DefaultTyping.NON_FINAL,
                "@class");

        mapper.enable(SerializationFeature.INDENT_OUTPUT);
    }

    // ------------------------------------------------------------------
    // Save
    // ------------------------------------------------------------------

    public void save(List<WikidataDynamicObject> objects, File file)
            throws IOException {
        saveWithFieldGraph(objects, file);
    }

    /** Saves the snapshot and returns the graph accumulated by the same walk. */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects, File file)
            throws IOException {
        return saveWithFieldGraph(objects, file, (DomainModel) null);
    }

    /**
     * Saves values and enriches the observed field graph with the producing
     * domain's declared schema. This preserves null fields and empty typed
     * collections without writing placeholder values into the instances.
     */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects, File file, DomainModel schema)
            throws IOException {
        return saveWithGroupRootBindings(objects, List.of(), file, schema);
    }

    /** Generated-domain counterpart using the exact model that produced the values. */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects,
            File file,
            domain.config.GeneratedProjectModel schema)
            throws IOException {
        return saveWithFieldGraph(objects, file, schema, List.of());
    }

    /** Saves a caller-owned graph ledger instead of deriving execution state from seeds. */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects,
            File file,
            domain.config.GeneratedProjectModel schema,
            List<LoadedDeclaration> loadedDeclarations,
            domain.datasource.graph.GraphDiscoveryState graphDiscovery)
            throws IOException {
        return saveWithFieldGraph(objects, file, schema, loadedDeclarations,
                graphDiscovery, domain.compile.transform.SelfReferenceLedger.EMPTY);
    }

    /** Saves both durable run ledgers beside the object graph they describe. */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects,
            File file,
            domain.config.GeneratedProjectModel schema,
            List<LoadedDeclaration> loadedDeclarations,
            domain.datasource.graph.GraphDiscoveryState graphDiscovery,
            domain.compile.transform.SelfReferenceLedger selfReferences)
            throws IOException {
        return saveWithFieldGraph(objects, file, schema, loadedDeclarations,
                graphDiscovery, selfReferences, List.of());
    }

    /** Save the ordinary run and its independent authored group trees in one snapshot. */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects,
            File file,
            domain.config.GeneratedProjectModel schema,
            List<LoadedDeclaration> loadedDeclarations,
            domain.datasource.graph.GraphDiscoveryState graphDiscovery,
            domain.compile.transform.SelfReferenceLedger selfReferences,
            List<GroupRootBinding> groups) throws IOException {
        return saveWithFieldGraph(objects, file, schema, loadedDeclarations, graphDiscovery,
                selfReferences, groups, null);
    }

    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects, File file, GeneratedProjectModel schema,
            List<LoadedDeclaration> loadedDeclarations, GraphDiscoveryState graphDiscovery,
            SelfReferenceLedger selfReferences, List<GroupRootBinding> groups,
            List<TemplateGroupSnapshot> templateGroups) throws IOException {
        this.pendingGraphDiscovery = graphDiscovery == null
                ? domain.datasource.graph.GraphDiscoveryState.EMPTY : graphDiscovery;
        this.pendingSelfReferences = selfReferences == null
                ? domain.compile.transform.SelfReferenceLedger.EMPTY : selfReferences;
        return saveWithFieldGraphInternal(objects, file, schema, loadedDeclarations, groups, templateGroups);
    }

    /** …recording which declarations have been FETCHED, so a later enrich asks only for
     *  what is new rather than re-asking for every entity Wikidata had no answer for. */
    public SnapshotFieldGraph saveWithFieldGraph(
            List<WikidataDynamicObject> objects,
            File file,
            domain.config.GeneratedProjectModel schema,
            List<LoadedDeclaration> loadedDeclarations)
            throws IOException {
        this.pendingGraphDiscovery =
                domain.build.WikidataGraphDiscoveryState.compute(
                        schema, objects);
        return saveWithFieldGraphInternal(objects, file, schema, loadedDeclarations, List.of(), null);
    }

    private SnapshotFieldGraph saveWithFieldGraphInternal(
            List<WikidataDynamicObject> objects,
            File file,
            domain.config.GeneratedProjectModel schema,
            List<LoadedDeclaration> loadedDeclarations,
            List<GroupRootBinding> groups,
            List<TemplateGroupSnapshot> templateGroups)
            throws IOException {
        this.pendingDeclarations = loadedDeclarations == null
                ? List.of() : List.copyOf(loadedDeclarations);
        try {
            return saveWithGroupRootBindingsInternal(
                    objects, groups, file,
                    builder -> builder.declare(schema),
                    domain.compile.transform.RoleSelections.materialize(schema, objects), templateGroups);
        } finally {
            this.pendingDeclarations = List.of();
            this.pendingGraphDiscovery = domain.datasource.graph.GraphDiscoveryState.EMPTY;
            this.pendingSelfReferences =
                    domain.compile.transform.SelfReferenceLedger.EMPTY;
        }
    }

    /** Carried between the public save and the internal writer, which every save path
     *  funnels through; empty for the saves that know nothing about declarations. */
    private List<LoadedDeclaration> pendingDeclarations = List.of();
    private domain.datasource.graph.GraphDiscoveryState pendingGraphDiscovery =
            domain.datasource.graph.GraphDiscoveryState.EMPTY;
    private domain.compile.transform.SelfReferenceLedger pendingSelfReferences =
            domain.compile.transform.SelfReferenceLedger.EMPTY;
    private List<PersistedMember> persistedMembers = List.of();

    /**
     * One entry per entity the last save actually wrote: its stored identity and the
     * classes it claims once copies of the same ⟨type, qid⟩ have been absorbed.
     *
     * <p>A census taken by walking the pool instead describes objects that do not
     * survive the write. Absorbing a copy drops a base class in favour of the concrete
     * subtype it found, so History's counts row named Position 357 times beside a
     * snapshot whose every office claimed only PositionWithHolders — a drift log
     * reporting a class the file it accompanies does not contain.
     */
    public List<PersistedMember> persistedMembers() {
        return persistedMembers;
    }

    /** A written entity's identity and claimed classes, for counting what was saved. */
    public record PersistedMember(String typeKey, String id, List<String> classNames) { }

    /** The direct classes the snapshot will assign to its roots after pooling copies. */
    public static Set<String> rootClassNames(List<WikidataDynamicObject> memberRoots,
                                             List<GroupRootBinding> groupRootBindings,
                                             GeneratedProjectModel schema) {
        var records = snapshotRecords(memberRoots, groupRootBindings, builder -> builder.declare(schema));
        Set<String> classes = new LinkedHashSet<>();
        records.byQid().forEach((qid, instances) -> entityGroups(instances).forEach((type, copies) -> {
            if (records.roots().contains(compositeKey(type, qid))) {
                classes.addAll(mergedClasses(copies, records.fieldGraph()));
            }
        }));
        return classes;
    }

    public SnapshotFieldGraph saveWithGroupRootBindings(
            List<WikidataDynamicObject> memberRoots,
            List<GroupRootBinding> groupRootBindings,
            File file,
            DomainModel schema)
            throws IOException {
        return saveWithGroupRootBindings(memberRoots, groupRootBindings, file, schema, null);
    }

    public SnapshotFieldGraph saveWithGroupRootBindings(List<WikidataDynamicObject> memberRoots,
            List<GroupRootBinding> groupRootBindings, File file, DomainModel schema,
            List<TemplateGroupSnapshot> templateGroups) throws IOException {
        return saveWithGroupRootBindingsInternal(memberRoots, groupRootBindings, file,
                builder -> builder.declare(schema), selectionMap(schema), templateGroups);
    }

    private SnapshotFieldGraph saveWithGroupRootBindingsInternal(
            List<WikidataDynamicObject> memberRoots,
            List<GroupRootBinding> groupRootBindings,
            File file,
            java.util.function.Consumer<SnapshotFieldGraph.Builder> declareSchema,
            Map<String, ? extends List<? extends objectview.Viewable>> selections,
            List<TemplateGroupSnapshot> templateGroups)
            throws IOException {

        if (memberRoots == null) memberRoots = List.of();
        if (groupRootBindings == null) groupRootBindings = List.of();

        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        var records = snapshotRecords(memberRoots, groupRootBindings, declareSchema);
        FlatSnapshot snapshot = new FlatSnapshot();
        snapshot.version = INLINE_IMAGE_FORMAT_VERSION;
        snapshot.loadedDeclarations = new ArrayList<>(pendingDeclarations);
        snapshot.graphDiscovery = pendingGraphDiscovery;
        snapshot.selfReferences = pendingSelfReferences;
        snapshot.templateGroups = templateGroups == null ? null : new ArrayList<>(templateGroups);
        snapshot.fieldGraph = records.fieldGraph();
        snapshot.roots.addAll(records.roots());
        for (GroupRootBinding binding : groupRootBindings) {
            WikidataDynamicObject o = binding.root();
            String k = poolKey(o);
            if (k != null && o.hasTypeStamp()) {
                snapshot.groupRoots.add(k);
                snapshot.groupRootBindings.add(
                        new GroupRootRef(binding.memberType(), k));
            }
        }
        if (selections != null) {
            for (Map.Entry<String, ? extends List<? extends objectview.Viewable>> entry
                    : selections.entrySet()) {
                RoleSelectionRef role = new RoleSelectionRef();
                role.name = entry.getKey();
                java.util.LinkedHashSet<String> refs = new java.util.LinkedHashSet<>();
                for (objectview.Viewable member : entry.getValue()) {
                    if (member instanceof WikidataDynamicObject w) {
                        String key = poolKey(w);
                        if (key != null) refs.add(key);
                    }
                }
                role.members.addAll(refs);
                snapshot.roleSelections.add(role);
            }
        }
        // One qid can now yield SEVERAL entities — one per distinct real type — so a State
        // "France" and a ViewableGroup "France" stay separate ⟨type, qid⟩ objects instead
        // of merging. An untyped reference copy is absorbed into the single stamped entity.
        var images = new EmbeddedImages(snapshot.embeddedImages);
        for (List<WikidataDynamicObject> instances : records.byQid().values()) {
            for (var group : entityGroups(instances).entrySet()) {
                snapshot.entities.add(toEntity(group.getValue(), group.getKey(), snapshot.fieldGraph, images));
            }
        }
        if (!snapshot.embeddedImages.isEmpty()) snapshot.version = SHARED_IMAGE_FORMAT_VERSION;
        List<PersistedMember> members = new ArrayList<>();
        for (Entity entity : snapshot.entities) {
            members.add(new PersistedMember(entity.typeKey, entity.id,
                    List.copyOf(entity.classes)));
        }
        persistedMembers = List.copyOf(members);

        mapper.writeValue(file, snapshot);
        return snapshot.fieldGraph;
    }

    private record SnapshotRecords(Map<String, List<WikidataDynamicObject>> byQid,
                                   Set<String> roots, SnapshotFieldGraph fieldGraph) { }

    private static SnapshotRecords snapshotRecords(
            List<WikidataDynamicObject> memberRoots, List<GroupRootBinding> groupRootBindings,
            java.util.function.Consumer<SnapshotFieldGraph.Builder> declareSchema) {
        // Group EVERY reachable instance by qid (following object-valued fields
        // through cycles). A qid can have several instances — a rich carrier plus
        // field-poor reference copies made outside the registry — so we MERGE their
        // fields (union) into one entity, keeping the richest data. Otherwise a poor
        // copy reached first would overwrite the carrier, dropping e.g. its `type`.
        LinkedHashMap<String, List<WikidataDynamicObject>> byQid =
                new LinkedHashMap<>();
        SnapshotFieldGraph.Builder fieldGraph = SnapshotFieldGraph.builder();
        java.util.Set<Object> visited =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (WikidataDynamicObject o : memberRoots) {
            collect(o, byQid, visited, fieldGraph);
        }
        for (GroupRootBinding binding : groupRootBindings) {
            if (binding == null || binding.root() == null
                    || binding.memberType() == null
                    || binding.memberType().isBlank()) {
                throw new IllegalArgumentException(
                        "Every group root requires an explicit member type");
            }
            collect(binding.root(), byQid, visited, fieldGraph);
        }
        if (declareSchema != null) {
            declareSchema.accept(fieldGraph);
        }
        fieldGraph.markMembers(memberRoots);
        Set<String> rootKeys = new LinkedHashSet<>();
        for (WikidataDynamicObject o : memberRoots) {
            String k = poolKey(o);
            // Roots are MEMBERS — entities stamped with a modeled class. An unstamped
            // pool entity is a reference target only (e.g. an INLINE `type`/P31 field's
            // class values like "film"/"human", pulled into the shared registry): it
            // stays in `entities` via the collect() reachability above, but must NOT
            // become a top-level member/root.
            if (k != null && o.hasTypeStamp()) rootKeys.add(k);
        }
        return new SnapshotRecords(byQid, rootKeys, fieldGraph.build());
    }

    private static Map<String, List<objectview.Viewable>> selectionMap(DomainModel domain) {
        if (domain == null) return Map.of();
        LinkedHashMap<String, List<objectview.Viewable>> result = new LinkedHashMap<>();
        for (String name : domain.selectionNames()) {
            result.put(name, domain.selectionMembers(name));
        }
        return result;
    }

    private static void collect(
            WikidataDynamicObject o,
            Map<String, List<WikidataDynamicObject>> byQid,
            java.util.Set<Object> visited,
            SnapshotFieldGraph.Builder fieldGraph) {
        if (o == null) return;
        java.util.ArrayDeque<Object> pending = new java.util.ArrayDeque<>();
        pending.addLast(o);
        while (!pending.isEmpty()) {
            Object value = pending.removeLast();
            if (value instanceof WikidataDynamicObject current) {
                if (!visited.add(current)) continue;
                fieldGraph.observe(current);
                String key = keyOf(current);
                // A value object is inlined by encode(), NOT pooled — but its fields
                // are still traversed so nested ENTITIES are pooled. The explicit
                // work stack is load-bearing: a generated graph may contain thousands
                // of successive references, well beyond the Java call-stack limit.
                if (key != null && !current.isValueObject()) {
                    byQid.computeIfAbsent(key, ignored -> new ArrayList<>()).add(current);
                }
                pushInEncounterOrder(pending, current.dynamicFields().values());
            } else if (value instanceof java.util.Collection<?> collection) {
                if (!visited.add(collection)) continue;
                pushInEncounterOrder(pending, collection);
            } else if (value instanceof java.util.Map<?, ?> map) {
                if (!visited.add(map)) continue;
                pushInEncounterOrder(pending, map.values());
                pushInEncounterOrder(pending, map.keySet());
            }
        }
    }

    /** Push in reverse because the deque is LIFO, preserving the recursive walk's
     * deterministic first-to-last encounter order without consuming the call stack. */
    private static void pushInEncounterOrder(
            java.util.ArrayDeque<Object> pending, Collection<?> values) {
        Object[] ordered = values.toArray();
        for (int i = ordered.length - 1; i >= 0; i--) {
            if (ordered[i] != null) pending.addLast(ordered[i]);
        }
    }

    /** Split one qid's instances by their real type key into one entity per type, so
     *  different types sharing a name stay distinct. Instances with NO real type (bare
     *  reference copies) are absorbed into the single stamped entity; only when there are
     *  genuinely 2+ real types do they split, with any untyped remainder kept on its own. */
    private static Map<String, List<WikidataDynamicObject>> entityGroups(
            List<WikidataDynamicObject> instances) {
        LinkedHashMap<String, List<WikidataDynamicObject>> byType = new LinkedHashMap<>();
        List<WikidataDynamicObject> untyped = new ArrayList<>();
        for (WikidataDynamicObject o : instances) {
            String key = typePart(o);
            if (!key.isBlank()) {
                byType.computeIfAbsent(key, k -> new ArrayList<>()).add(o);
            } else {
                // No real class of its own — a bare reference copy, or one carrying only
                // plumbing. Either way it is absorbed into the stamped entity for its qid.
                untyped.add(o);
            }
        }
        if (byType.size() <= 1) {
            String type = byType.isEmpty() ? null : byType.keySet().iterator().next();
            return java.util.Collections.singletonMap(type, instances);
        }
        if (!untyped.isEmpty()) byType.put(null, untyped);
        return byType;
    }

    // One entity DTO per ⟨typeKey, qid⟩, MERGING its instances: a resolved label
    // over the bare qid, a real class stamp over the untyped sentinel, and the
    // UNION of every field's values (so a rich carrier's `type` isn't lost to a
    // field-poor reference copy). Object-valued fields become ⟨type, qid⟩ refs.
    private Entity toEntity(List<WikidataDynamicObject> instances, String typeKey,
                            SnapshotFieldGraph graph, EmbeddedImages images) throws IOException {
        WikidataDynamicObject first = instances.get(0);
        Entity e = new Entity();
        e.id = first.getIdentifier();
        e.typeKey = typeKey;
        e.domainReference = instances.stream().map(WikidataDynamicObject::domainReference)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        e.name = first.getDisplayName();
        for (WikidataDynamicObject o : instances) {
            String n = o.getDisplayName();
            if (n != null && !n.equals(e.id)) { e.name = n; break; }
        }
        java.util.LinkedHashSet<String> aliases = new java.util.LinkedHashSet<>();
        for (WikidataDynamicObject o : instances) aliases.addAll(o.aliases());
        e.aliases.addAll(aliases);
        e.enwikiTitle = instances.stream().map(WikidataDynamicObject::enwikiTitle)
                .filter(title -> !title.isBlank()).findFirst().orElse("");
        var populationSources = new LinkedHashMap<String, PopulationSource>();
        instances.forEach(instance -> instance.populationSources()
                .forEach(source -> populationSources.putIfAbsent(source.id(), source)));
        e.populationSources.addAll(populationSources.values());
        instances.stream().flatMap(instance -> instance.qualifierSources().stream()).distinct()
                .forEach(e.qualifierSources::add);
        for (var instance : instances) {
            instance.tableRowEvidence().forEach(e.tableRowEvidence::putIfAbsent);
            instance.citedText().forEach((field, entries) -> {
                var combined = new java.util.LinkedHashSet<>(e.citedText.getOrDefault(field, List.of()));
                combined.addAll(entries);
                e.citedText.put(field, List.copyOf(combined));
            });
        }
        java.util.LinkedHashMap<String, domain.provenance.WikidataStatementSource> statements =
                new java.util.LinkedHashMap<>();
        for (WikidataDynamicObject o : instances) {
            o.wikidataStatementSources().forEach(source ->
                    statements.putIfAbsent(source.statement(), source));
        }
        e.wikidataStatements.addAll(statements.values());
        java.util.LinkedHashMap<String, domain.provenance.WikidataRelationRouteMatch> routeMatches =
                new java.util.LinkedHashMap<>();
        for (WikidataDynamicObject o : instances) {
            for (domain.provenance.WikidataRelationRouteMatch match
                    : o.wikidataRelationRouteMatches()) {
                routeMatches.merge(match.getIdentifier(), match,
                        domain.provenance.WikidataRelationRouteMatch::merge);
            }
        }
        e.wikidataRelationRouteMatches.addAll(routeMatches.values());
        for (WikidataDynamicObject instance : instances) e.membershipDecisions.putAll(instance.membershipDecisions());
        java.util.LinkedHashSet<domain.datasource.evidence.CategoryMembership> categories =
                new java.util.LinkedHashSet<>();
        for (WikidataDynamicObject o : instances) categories.addAll(o.categoryMemberships());
        if (!categories.isEmpty()) {
            e.wikipediaCategoryDocument = categories.iterator().next().document();
            categories.stream().map(domain.datasource.evidence.CategoryMembership::category)
                    .forEach(e.wikipediaCategories::add);
        }
        e.categoryMembershipsAnswered = instances.stream()
                .anyMatch(WikidataDynamicObject::categoryMembershipsAnswered);
        for (WikidataDynamicObject o : instances) {
            if (o.infoboxParameters() != null) { writeInfobox(e, o.infoboxParameters()); break; }
        }
        e.infoboxAnswered = instances.stream().anyMatch(WikidataDynamicObject::infoboxAnswered);
        e.renderedInfoboxAnswered = instances.stream()
                .anyMatch(WikidataDynamicObject::renderedInfoboxAnswered);
        for (WikidataDynamicObject o : instances) {
            if (o.wikipediaArticle() != null) {
                e.wikipediaArticle = o.wikipediaArticle();
                break;
            }
        }
        for (WikidataDynamicObject o : instances) {
            if (o.articleIntroduction() != null) {
                writeArticleIntroduction(e, o.articleIntroduction());
                break;
            }
        }
        e.articleIntroductionAnswered = instances.stream()
                .anyMatch(WikidataDynamicObject::articleIntroductionAnswered);
        e.wikipediaArticleAnswered = instances.stream()
                .anyMatch(WikidataDynamicObject::wikipediaArticleAnswered);
        for (WikidataDynamicObject o : instances) {
            String label = o.getReferenceLabel();
            if (label != null && !label.isBlank()
                    && !label.equals(o.getDisplayName())) {
                e.referenceLabel = label;
                break;
            }
        }

        Set<String> classes = mergedClasses(instances, graph);
        for (WikidataDynamicObject o : instances) {
            o.fieldStatuses().forEach((field, status) ->
                    e.fieldStatus.putIfAbsent(field, status.stored()));
        }
        e.classes.addAll(classes);
        e.type = mostSpecificClass(classes, graph);
        if (e.type == null) {
            for (WikidataDynamicObject o : instances) {
                String t = o.typeName();
                if (t != null && !t.isBlank() && !"WikidataDynamicObject".equals(t)
                        && !WikidataDynamicObject.isInternalClassName(t)) {
                    e.type = t;
                    break;
                }
            }
        }

        Map<String, Object> merged = new LinkedHashMap<>();
        for (WikidataDynamicObject o : instances) {
            for (Map.Entry<String, Object> f : o.dynamicFields().entrySet()) {
                merged.merge(f.getKey(), f.getValue(),
                        WikidataDynamicObjectJsonStore::unionValues);
            }
        }
        for (Map.Entry<String, Object> f : merged.entrySet()) {
            e.fields.put(f.getKey(), encode(f.getValue(), images));
        }
        return e;
    }

    private static Set<String> mergedClasses(List<WikidataDynamicObject> instances,
                                             SnapshotFieldGraph graph) {
        java.util.LinkedHashSet<String> classes = new java.util.LinkedHashSet<>();
        for (WikidataDynamicObject o : instances) {
            if (o.hasTypeStamp()) classes.addAll(o.directClassNames());
        }
        // Internal load types (a reify's "__subject_X") are plumbing, never a model class.
        // The generation un-stamps them, but a saved pool is the wrong place to find out
        // that some path missed one — so the boundary drops them unconditionally.
        classes.removeIf(WikidataDynamicObject::isInternalClassName);
        // A duplicate reference copy can still carry the old base stamp beside the
        // richer subtype carrier. Base membership is inherited, not a second direct claim.
        classes.removeIf(base -> classes.stream().anyMatch(candidate ->
                !candidate.equals(base) && isSubclassOf(candidate, base, graph)));
        return classes;
    }

    /** Union values across duplicate instances using typed reference identity, inline
     *  field contents, and scalar equality. A single element is stored as a scalar. */
    private static Object unionValues(Object a, Object b) {
        List<Object> out = new ArrayList<>();
        addFlattened(out, a);
        addFlattened(out, b);
        return out.size() == 1 ? out.get(0) : out;
    }

    private static void addFlattened(List<Object> out, Object v) {
        if (v instanceof java.util.Collection<?> col) {
            for (Object e : col) addFlattened(out, e);
        } else if (v != null) {
            for (Object existing : out) {
                if (sameValue(existing, v)) return;
            }
            out.add(v);
        }
    }

    private static boolean sameValue(Object a, Object b) {
        if (a == b) return true;
        if (a instanceof WikidataDynamicObject wa
                && b instanceof WikidataDynamicObject wb) {
            if (wa.isValueObject() || wb.isValueObject()) {
                return wa.isValueObject() && wb.isValueObject()
                        && domain.config.StableIdentity.of(wa).equals(domain.config.StableIdentity.of(wb));
            }
            return wa.getIdentifier() != null
                    && wa.getIdentifier().equals(wb.getIdentifier())
                    && java.util.Objects.equals(typePart(wa), typePart(wb));
        }
        return a != null && a.equals(b);
    }

    private Object encode(Object v, EmbeddedImages images) throws IOException {
        if (v instanceof WikidataDynamicObject w) {
            // A value object is serialized INLINE (a nested Entity) rather than a Ref to
            // a pooled entity — it has no identity and belongs to this parent.
            return w.isValueObject() ? inlineEntity(w, images) : new Ref(typePart(w), w.getIdentifier());
        }
        if (v instanceof Quantity quantity) {
            return new QuantityVal(quantity);
        }
        if (v instanceof aux.FlexibleDate d) {
            // The compact form carries the precision ("1959" vs "1959-04-06"),
            // so a marker string is enough to restore the typed date on load.
            return new DateVal(d.format());
        }
        if (v instanceof objectview.media.MediaValue media) {
            // Media is a value shape, not a Java subtype to restore. Keep it structural
            // so snapshots never depend on the curation, UI, or datasource class that
            // happened to supply it.
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("$media", true);
            out.put("label", media.mediaLabel());
            images.writeUrl(media.mediaUrl(), out);
            out.put("svg", media.mediaSvg());
            return out;
        }
        if (v instanceof Enum<?> e) {
            return e.toString();
        }
        if (v instanceof java.util.Collection<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object e : list) out.add(encode(e, images));
            return out;
        }
        if (v instanceof java.util.Map<?, ?> map) {
            if (map.keySet().stream().anyMatch(key -> !(key instanceof String))) {
                var entries = new ArrayList<List<Object>>();
                for (var entry : map.entrySet()) {
                    entries.add(java.util.Arrays.asList(encode(entry.getKey(), images), encode(entry.getValue(), images)));
                }
                return new KeyedMap(entries);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.put(String.valueOf(entry.getKey()), encode(entry.getValue(), images));
            }
            return out;
        }
        if (v == null || v instanceof String || v instanceof Number
                || v instanceof Boolean || v instanceof Character) {
            return v;
        }
        throw new IOException("Unsupported snapshot field value "
                + v.getClass().getName()
                + "; convert it to a scalar, reference, collection, map, date, or MediaValue");
    }

    /** Keep one-off and external URLs inline. Pool a payload only after its second occurrence. */
    private static final class EmbeddedImages {
        private final Map<String, Map<String, Object>> firstUse = new LinkedHashMap<>();
        private final List<String> payloads;

        private EmbeddedImages(List<String> payloads) {
            this.payloads = payloads;
        }

        private void writeUrl(String url, Map<String, Object> media) {
            if (isEmbeddedImage(url)) {
                var previous = firstUse.putIfAbsent(url, media);
                if (previous != null) {
                    var index = (Integer) previous.get("embeddedImage");
                    if (index == null) {
                        index = payloads.size();
                        payloads.add(url);
                        previous.remove("url");
                        previous.put("embeddedImage", index);
                    }
                    media.put("embeddedImage", index);
                    return;
                }
            }
            media.put("url", url);
        }
    }

    private static boolean isEmbeddedImage(String url) {
        return url != null && url.startsWith("data:image/");
    }

    private static boolean supportedVersion(int version) {
        return version == INLINE_IMAGE_FORMAT_VERSION || version == SHARED_IMAGE_FORMAT_VERSION;
    }

    // ------------------------------------------------------------------
    // Load
    // ------------------------------------------------------------------

    public List<WikidataDynamicObject> load(File file) throws IOException {
        return new ArrayList<>(loadAllWithFieldGraph(file).memberRoots());
    }

    /** Every entity in the snapshot (the whole pool — roots AND referenced
     *  children, e.g. constellations and their stars), re-linked. */
    public List<WikidataDynamicObject> loadAll(File file) throws IOException {
        return loadAllWithFieldGraph(file).objects();
    }

    /** Read the saved group graph for a consumer that needs membership, without loading the instance pool. */
    public List<TemplateGroupSnapshot> loadTemplateGroups(File file) throws IOException {
        try (var parser = mapper.getFactory().createParser(file)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw unsupportedSnapshot(file);
            }
            int version = -1;
            List<TemplateGroupSnapshot> groups = null;
            while (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.END_OBJECT) {
                String name = parser.currentName();
                if (name == null || parser.nextToken() == null) throw unsupportedSnapshot(file);
                switch (name) {
                    case "version" -> version = parser.getIntValue();
                    case "templateGroups" -> groups = readList(parser, TemplateGroupSnapshot.class);
                    default -> parser.skipChildren();
                }
                if (supportedVersion(version) && groups != null) return List.copyOf(groups);
            }
            if (!supportedVersion(version)) throw unsupportedSnapshot(file);
            return List.of();
        }
    }

    /**
     * Reads only the durable graph-expansion ledger from a snapshot.
     *
     * <p>ModelBuilder needs this when a model is selected, before its instances are
     * loaded. Parsing the whole entity pool merely to preserve coverage would make a
     * domain switch pay the cost of loading tens of thousands of objects.
     */
    public domain.datasource.graph.GraphDiscoveryState loadGraphDiscovery(File file)
            throws IOException {
        int version = -1;
        domain.datasource.graph.GraphDiscoveryState result =
                domain.datasource.graph.GraphDiscoveryState.EMPTY;
        try (com.fasterxml.jackson.core.JsonParser parser =
                     mapper.getFactory().createParser(file)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw new IOException("Unsupported snapshot format; regenerate " + file);
            }
            while (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.END_OBJECT) {
                String name = parser.currentName();
                if (name == null || parser.nextToken() == null) break;
                if ("version".equals(name)) {
                    version = parser.getIntValue();
                } else if ("graphDiscovery".equals(name)
                        && parser.currentToken()
                        != com.fasterxml.jackson.core.JsonToken.VALUE_NULL) {
                    domain.datasource.graph.GraphDiscoveryState loaded = mapper.readValue(
                            parser, domain.datasource.graph.GraphDiscoveryState.class);
                    if (loaded != null) result = loaded;
                } else {
                    parser.skipChildren();
                }
            }
        }
        if (!supportedVersion(version)) {
            throw new IOException("Unsupported snapshot version; regenerate " + file);
        }
        return result;
    }

    /**
     * Loads instances and their persisted schema from one parse of a current snapshot.
     */
    public LoadedSnapshot loadAllWithFieldGraph(File file) throws IOException {
        StreamedSnapshot loaded = readStreamedSnapshot(file);
        FlatSnapshot snapshot = loaded.metadata();
        if (snapshot == null || !supportedVersion(snapshot.version)
                || snapshot.fieldGraph == null
                || snapshot.fieldGraph.version != SnapshotFieldGraph.FORMAT_VERSION) {
            throw new IOException("Unsupported snapshot version; regenerate " + file);
        }
        boolean usesSharedImages = snapshot.version == SHARED_IMAGE_FORMAT_VERSION;
        if (usesSharedImages == snapshot.embeddedImages.isEmpty()) {
            throw new IOException("Embedded image table disagrees with the snapshot version in " + file);
        }
        Map<String, WikidataDynamicObject> entities = loaded.entities();
        finishEntities(entities, snapshot.fieldGraph, snapshot.embeddedImages);
        List<WikidataDynamicObject> objects = new ArrayList<>(entities.values());
        attachSchemas(objects, snapshot.fieldGraph);
        List<WikidataDynamicObject> groups = resolveRoots(
                snapshot.groupRoots, entities);
        return new LoadedSnapshot(objects, snapshot.fieldGraph,
                resolveRoots(snapshot.roots, entities), groups,
                resolveGroupRootBindings(snapshot, entities),
                resolveRoleSelections(snapshot, entities),
                snapshot.loadedDeclarations == null
                        ? List.of() : List.copyOf(snapshot.loadedDeclarations),
                snapshot.graphDiscovery == null
                        ? domain.datasource.graph.GraphDiscoveryState.EMPTY
                        : snapshot.graphDiscovery,
                snapshot.selfReferences == null
                        ? domain.compile.transform.SelfReferenceLedger.EMPTY
                        : snapshot.selfReferences,
                snapshot.templateGroups);
    }

    /**
     * Reads the flattened pool without ever holding a second representation of the
     * complete file. An entity DTO exists only long enough to create its live shell;
     * its still-encoded fields move onto that shell and are resolved after every shell
     * exists. This is the load-side counterpart of the flattened on-disk graph: a
     * large snapshot must not first become a still-larger JsonNode tree.
     */
    private StreamedSnapshot readStreamedSnapshot(File file) throws IOException {
        FlatSnapshot snapshot = new FlatSnapshot();
        Map<String, WikidataDynamicObject> entities = new LinkedHashMap<>();
        java.util.Set<String> present = new java.util.HashSet<>();
        try (com.fasterxml.jackson.core.JsonParser parser =
                     mapper.getFactory().createParser(file)) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw unsupportedSnapshot(file);
            }
            while (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.END_OBJECT) {
                String name = parser.currentName();
                if (name == null || parser.nextToken() == null) {
                    throw unsupportedSnapshot(file);
                }
                switch (name) {
                    case "version" -> snapshot.version = parser.getIntValue();
                    case "roots" -> snapshot.roots = readList(parser, String.class);
                    case "groupRoots" -> snapshot.groupRoots = readList(parser, String.class);
                    case "groupRootBindings" -> snapshot.groupRootBindings =
                            readList(parser, GroupRootRef.class);
                    case "templateGroups" -> snapshot.templateGroups =
                            readList(parser, TemplateGroupSnapshot.class);
                    case "roleSelections" -> snapshot.roleSelections =
                            readList(parser, RoleSelectionRef.class);
                    case "embeddedImages" -> snapshot.embeddedImages = readList(parser, String.class);
                    case "entities" -> readEntities(parser, entities, file);
                    case "loadedDeclarations" -> snapshot.loadedDeclarations =
                            readList(parser, LoadedDeclaration.class);
                    case "graphDiscovery" -> snapshot.graphDiscovery = readValue(
                            parser, domain.datasource.graph.GraphDiscoveryState.class);
                    case "selfReferences" -> snapshot.selfReferences = readValue(
                            parser, domain.compile.transform.SelfReferenceLedger.class);
                    case "fieldGraph" -> snapshot.fieldGraph =
                            readValue(parser, SnapshotFieldGraph.class);
                    default -> parser.skipChildren();
                }
                present.add(name);
            }
        }
        if (!present.containsAll(java.util.Set.of(
                "entities", "roots", "groupRoots", "groupRootBindings", "fieldGraph"))) {
            throw unsupportedSnapshot(file);
        }
        return new StreamedSnapshot(snapshot, entities);
    }

    private <T> T readValue(com.fasterxml.jackson.core.JsonParser parser, Class<T> type)
            throws IOException {
        if (parser.currentToken() == com.fasterxml.jackson.core.JsonToken.VALUE_NULL) {
            return null;
        }
        return mapper.readValue(parser, type);
    }

    private <T> List<T> readList(
            com.fasterxml.jackson.core.JsonParser parser, Class<T> elementType)
            throws IOException {
        if (parser.currentToken() == com.fasterxml.jackson.core.JsonToken.VALUE_NULL) {
            return new ArrayList<>();
        }
        com.fasterxml.jackson.databind.JavaType type = mapper.getTypeFactory()
                .constructCollectionType(ArrayList.class, elementType);
        List<T> value = mapper.readValue(parser, type);
        return value == null ? new ArrayList<>() : value;
    }

    /** Reads the default-typed List wrapper and releases every Entity DTO immediately. */
    private void readEntities(
            com.fasterxml.jackson.core.JsonParser parser,
            Map<String, WikidataDynamicObject> byKey,
            File file) throws IOException {
        if (parser.currentToken() != com.fasterxml.jackson.core.JsonToken.START_ARRAY) {
            throw unsupportedSnapshot(file);
        }
        com.fasterxml.jackson.core.JsonToken token = parser.nextToken();
        boolean typedWrapper = token == com.fasterxml.jackson.core.JsonToken.VALUE_STRING;
        if (typedWrapper) {
            if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_ARRAY) {
                throw unsupportedSnapshot(file);
            }
            token = parser.nextToken();
        }
        while (token != com.fasterxml.jackson.core.JsonToken.END_ARRAY) {
            if (token != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                throw unsupportedSnapshot(file);
            }
            Entity entity = mapper.readValue(parser, Entity.class);
            WikidataDynamicObject shell = shell(entity);
            byKey.put(compositeKey(entity.typeKey, entity.id), shell);
            token = parser.nextToken();
        }
        if (typedWrapper
                && parser.nextToken() != com.fasterxml.jackson.core.JsonToken.END_ARRAY) {
            throw unsupportedSnapshot(file);
        }
    }

    private static IOException unsupportedSnapshot(File file) {
        return new IOException("Unsupported snapshot format; regenerate " + file);
    }

    private record StreamedSnapshot(
            FlatSnapshot metadata, Map<String, WikidataDynamicObject> entities) { }

    private static Map<String, List<WikidataDynamicObject>> resolveRoleSelections(
            FlatSnapshot snapshot, Map<String, WikidataDynamicObject> entities)
            throws IOException {
        LinkedHashMap<String, List<WikidataDynamicObject>> result = new LinkedHashMap<>();
        if (snapshot.roleSelections == null) return result;
        for (RoleSelectionRef role : snapshot.roleSelections) {
            if (role == null || role.name == null || role.name.isBlank()) continue;
            result.put(role.name, resolveRoots(role.members, entities));
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static List<LoadedGroupRoot> resolveGroupRootBindings(
            FlatSnapshot snapshot,
            Map<String, WikidataDynamicObject> entities) throws IOException {
        List<LoadedGroupRoot> result = new ArrayList<>();
        for (GroupRootRef ref : snapshot.groupRootBindings) {
            if (ref == null || ref.memberType == null || ref.memberType.isBlank()) {
                throw new IOException("Snapshot group root has no member type");
            }
            WikidataDynamicObject root = entities.get(ref.root);
            if (root == null) throw new IOException(
                    "Snapshot group root is missing from entity pool: " + ref.root);
            result.add(new LoadedGroupRoot(ref.memberType, root));
        }
        return List.copyOf(result);
    }

    private static void attachSchemas(
            Collection<WikidataDynamicObject> objects,
            SnapshotFieldGraph graph) {
        if (objects == null || graph == null) {
            return;
        }
        Map<String, FieldSchema> schemas = new LinkedHashMap<>();
        for (WikidataDynamicObject object : objects) {
            String className = mostSpecificClass(
                    object.directClassNames(), graph);
            if (className == null) className = object.typeName();
            object.dynamicFieldSchema(schemas.computeIfAbsent(className,
                    type -> InstanceSources.schema(graph.fieldSchema(type, Set.of()))));
            // Being a part is a property of the TYPE, so it survives the round trip
            // through the schema rather than through each object: reloaded, it is still
            // kept out of the served datasets.
            if (graph.isPart(className)) {
                object.part(true);
            }
        }
    }

    private static String mostSpecificClass(
            Collection<String> classes, SnapshotFieldGraph graph) {
        String best = null;
        int bestDepth = -1;
        if (classes == null) return null;
        for (String candidate : classes) {
            if (candidate == null || candidate.isBlank()) continue;
            int depth = 0;
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String current = candidate; current != null && seen.add(current);
                 current = graph == null ? null : graph.baseType(current)) {
                depth++;
            }
            if (depth > bestDepth || (depth == bestDepth
                    && (best == null || candidate.compareTo(best) < 0))) {
                best = candidate;
                bestDepth = depth;
            }
        }
        return best;
    }

    private static boolean isSubclassOf(
            String candidate, String expected, SnapshotFieldGraph graph) {
        if (candidate == null || expected == null || graph == null) return false;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String current = candidate; current != null && seen.add(current);
             current = graph.baseType(current)) {
            if (expected.equals(current)) return true;
        }
        return false;
    }


    /** Creates the live identity object while the streamed DTO is still in hand. */
    private static WikidataDynamicObject shell(Entity e) {
        boolean reference = (e.type == null || e.type.isBlank()) && e.classes.isEmpty()
                && e.typeKey != null && !e.typeKey.isBlank();
        var object = e.domainReference != null
                ? WikidataDynamicObject.domainReference(e.id, e.name, e.domainReference)
                : reference ? WikidataDynamicObject.typedReference(e.id, e.name, e.typeKey)
                : new WikidataDynamicObject(e.id, e.name);
        if (e.type != null && !e.type.isBlank()) object.type(e.type);
        object.directClasses(e.classes);
        if (e.typeKey != null && !e.typeKey.isBlank()) object.typeKey(e.typeKey);
        object.referenceLabel(e.referenceLabel);
        object.aliases(e.aliases);
        object.enwikiTitle(e.enwikiTitle);
        object.addPopulationSources(e.populationSources);
        object.addQualifierSources(e.qualifierSources);
        object.mergeCitedText(e.citedText);
        e.tableRowEvidence.forEach(object::tableRowEvidence);
        object.wikidataStatementSources(e.wikidataStatements);
        object.wikidataRelationRouteMatches(e.wikidataRelationRouteMatches);
        object.membershipDecisions(e.membershipDecisions);
        if (e.categoryMembershipsAnswered || !e.wikipediaCategories.isEmpty()) {
            object.categoryMemberships(categoryMemberships(e));
        }
        if (e.infoboxAnswered || e.renderedInfoboxAnswered
                || e.wikipediaInfoboxDocument != null) {
            object.infoboxEvidence(infoboxParameters(e), e.infoboxAnswered,
                    e.renderedInfoboxAnswered);
        }
        if (e.wikipediaArticleAnswered || e.wikipediaArticle != null) {
            object.wikipediaArticleEvidence(e.wikipediaArticle, e.wikipediaArticleAnswered);
        }
        if (e.articleIntroductionAnswered || e.wikipediaArticleDocument != null) {
            object.articleIntroductionEvidence(articleIntroduction(e),
                    e.articleIntroductionAnswered);
        }
        e.fieldStatus.forEach((field, token) -> {
            FieldStatus status = FieldStatus.fromStored(token);
            if (status != null) object.fieldStatus(field, status);
        });
        // These encoded values are the one retained representation of the fields.
        // Once every shell exists, finishEntities replaces Refs in place.
        object.dynamicFields().putAll(e.fields);
        return object;
    }

    /** Resolves the encoded values after all identities are known, including cycles. */
    private void finishEntities(
            Map<String, WikidataDynamicObject> byKey, SnapshotFieldGraph fieldGraph, List<String> embeddedImages)
            throws IOException {
        for (WikidataDynamicObject object : byKey.values()) {
            String concreteType = mostSpecificClass(
                    object.directClassNames(), fieldGraph);
            if (concreteType != null) object.type(concreteType);
        }
        var references = new SnapshotReferences(byKey, uniqueByQid(byKey), embeddedImages);
        for (WikidataDynamicObject object : byKey.values()) {
            for (var field : object.dynamicFields().entrySet()) {
                field.setValue(decode(field.getValue(), references));
            }
        }
    }

    private record SnapshotReferences(Map<String, WikidataDynamicObject> byKey,
                                      Map<String, WikidataDynamicObject> byQidSingle,
                                      List<String> embeddedImages) {
        private String imageUrl(Object index) throws IOException {
            if (index instanceof Integer i && i >= 0 && i < embeddedImages.size()) {
                String url = embeddedImages.get(i);
                if (isEmbeddedImage(url)) return url;
            }
            throw new IOException("Invalid embedded image reference in saved snapshot: " + index);
        }
    }

    private static List<domain.datasource.evidence.CategoryMembership> categoryMemberships(Entity e) {
        if (e == null || e.wikipediaCategoryDocument == null
                || e.wikipediaCategories == null || e.wikipediaCategories.isEmpty()) {
            return List.of();
        }
        return e.wikipediaCategories.stream().filter(java.util.Objects::nonNull)
                .filter(value -> !value.isBlank())
                .map(value -> new domain.datasource.evidence.CategoryMembership(
                        value, e.wikipediaCategoryDocument)).toList();
    }

    private static void writeInfobox(Entity e, domain.datasource.evidence.InfoboxParameters acquired) {
        if (acquired == null) return;
        e.wikipediaInfoboxDocument = acquired.document();
        e.wikipediaInfoboxTemplate = acquired.template();
        e.wikipediaInfoboxParameters.putAll(acquired.parameters());
        e.wikipediaInfoboxRenderedValues.putAll(acquired.renderedValues());
    }

    /** Null when the page was read and carried no infobox: answered, with nothing to say. */
    private static domain.datasource.evidence.InfoboxParameters infoboxParameters(Entity e) {
        if (e == null || e.wikipediaInfoboxDocument == null
                || ((e.wikipediaInfoboxTemplate == null
                        || e.wikipediaInfoboxTemplate.isBlank())
                    && e.wikipediaInfoboxRenderedFields.isEmpty()
                    && e.wikipediaInfoboxRenderedValues.isEmpty())) {
            return null;
        }
        return new domain.datasource.evidence.InfoboxParameters(e.wikipediaInfoboxTemplate,
                e.wikipediaInfoboxParameters, e.wikipediaInfoboxRenderedFields,
                e.wikipediaInfoboxRenderedValues,
                e.wikipediaInfoboxDocument);
    }

    private static void writeArticleIntroduction(Entity e,
            domain.datasource.evidence.ArticleIntroduction introduction) {
        if (introduction == null) return;
        e.wikipediaArticleDocument = introduction.document();
        e.wikipediaArticleIntroduction = introduction.text();
        e.wikipediaArticleLinks = introduction.links();
    }

    private static domain.datasource.evidence.ArticleIntroduction articleIntroduction(Entity e) {
        if (e == null || e.wikipediaArticleDocument == null) return null;
        return new domain.datasource.evidence.ArticleIntroduction(
                e.wikipediaArticleIntroduction, e.wikipediaArticleDocument,
                e.wikipediaArticleLinks);
    }

    /** Map each qid to its entity only when that qid has a single entity. This resolves
     *  current-format untyped reference copies without confusing cross-type namesakes. */
    private static Map<String, WikidataDynamicObject> uniqueByQid(
            Map<String, WikidataDynamicObject> byKey) {
        Map<String, WikidataDynamicObject> single = new java.util.HashMap<>();
        java.util.Set<String> ambiguous = new java.util.HashSet<>();
        for (Map.Entry<String, WikidataDynamicObject> e : byKey.entrySet()) {
            String qid = qidPart(e.getKey());
            if (qid == null) {
                continue;
            }
            if (single.putIfAbsent(qid, e.getValue()) != null) {
                ambiguous.add(qid);
            }
        }
        ambiguous.forEach(single::remove);
        return single;
    }

    private static List<WikidataDynamicObject> resolveRoots(
            List<String> keys,
            Map<String, WikidataDynamicObject> byKey) throws IOException {
        if (keys == null || keys.isEmpty()) {
            return new ArrayList<>();
        }
        List<WikidataDynamicObject> roots = new ArrayList<>();
        for (String key : keys) {
            WikidataDynamicObject value = byKey.get(key);
            if (value == null) throw new IOException(
                    "Snapshot root is missing from entity pool: " + key);
            roots.add(value);
        }
        return roots;
    }

    private Object decode(Object v, SnapshotReferences references) throws IOException {
        if (v instanceof Ref ref) {
            WikidataDynamicObject o = references.byKey().get(compositeKey(ref.type, ref.id));
            // An untyped ref may not match a stamped entity's ⟨type, qid⟩ key;
            // resolve it only when the qid identifies one entity unambiguously.
            return o != null ? o : references.byQidSingle().get(ref.id);
        }
        if (v instanceof Entity e) {
            return inlineWdo(e, references);   // an inlined value object, not a ref
        }
        if (v instanceof DateVal d) {
            return aux.FlexibleDate.parse(d.date);
        }
        if (v instanceof QuantityVal quantity) {
            return new Quantity(quantity.amount, quantity.unit, quantity.unitId);
        }
        if (v instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object e : list) out.add(decode(e, references));
            return out;
        }
        if (v instanceof KeyedMap keyed) {
            var decoded = new LinkedHashMap<Object, Object>();
            for (var pair : keyed.entries) {
                if (pair == null || pair.size() != 2) continue;
                Object encodedKey = pair.getFirst();
                Object key = encodedKey instanceof Ref ref ? references.byKey().get(compositeKey(ref.type, ref.id))
                        : decode(encodedKey, references);
                if (key != null) decoded.put(key, decode(pair.get(1), references));
            }
            return decoded;
        }
        if (v instanceof Map<?, ?> map) {
            if (Boolean.TRUE.equals(map.get("$media"))) {
                Object label = map.get("label");
                Object url = map.containsKey("embeddedImage")
                        ? references.imageUrl(map.get("embeddedImage")) : map.get("url");
                return new objectview.media.MediaValueData(
                        label == null ? "" : String.valueOf(label),
                        url == null ? "" : String.valueOf(url),
                        Boolean.TRUE.equals(map.get("svg")));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.put(String.valueOf(entry.getKey()),
                        decode(entry.getValue(), references));
            }
            return out;
        }
        return v;
    }

    /** A value object serialized in place: a nested {@link Entity} (no qid) with its
     *  fields recursively encoded (entity fields still become Refs). */
    private Entity inlineEntity(WikidataDynamicObject w, EmbeddedImages images) throws IOException {
        Entity e = new Entity();
        e.id = null;                       // a value has no identity
        e.name = w.getDisplayName();
        e.aliases.addAll(w.aliases());
        e.enwikiTitle = w.enwikiTitle();
        e.populationSources.addAll(w.populationSources());
        e.qualifierSources.addAll(w.qualifierSources());
        e.citedText.putAll(w.citedText());
        e.tableRowEvidence.putAll(w.tableRowEvidence());
        e.wikidataStatements.addAll(w.wikidataStatementSources());
        e.wikidataRelationRouteMatches.addAll(w.wikidataRelationRouteMatches());
        e.membershipDecisions.putAll(w.membershipDecisions());
        if (!w.categoryMemberships().isEmpty()) {
            e.wikipediaCategoryDocument = w.categoryMemberships().getFirst().document();
            w.categoryMemberships().stream()
                    .map(domain.datasource.evidence.CategoryMembership::category)
                    .forEach(e.wikipediaCategories::add);
        }
        e.categoryMembershipsAnswered = w.categoryMembershipsAnswered();
        writeInfobox(e, w.infoboxParameters());
        e.infoboxAnswered = w.infoboxAnswered();
        e.renderedInfoboxAnswered = w.renderedInfoboxAnswered();
        e.wikipediaArticle = w.wikipediaArticle();
        writeArticleIntroduction(e, w.articleIntroduction());
        e.articleIntroductionAnswered = w.articleIntroductionAnswered();
        e.wikipediaArticleAnswered = w.wikipediaArticleAnswered();
        String referenceLabel = w.getReferenceLabel();
        if (referenceLabel != null
                && !referenceLabel.equals(w.getDisplayName())) {
            e.referenceLabel = referenceLabel;
        }
        e.type = w.typeName();              // still carried, for rendering
        e.classes.addAll(w.directClassNames());
        for (Map.Entry<String, Object> f : w.dynamicFields().entrySet()) {
            e.fields.put(f.getKey(), encode(f.getValue(), images));
        }
        return e;
    }

    /** Reconstruct an inlined value object (a field-value {@link Entity}, never a pool
     *  member) — a WDO with no qid, marked as a value, fields decoded recursively. */
    private WikidataDynamicObject inlineWdo(Entity e, SnapshotReferences references) throws IOException {
        WikidataDynamicObject o = new WikidataDynamicObject(null, e.name);
        if (e.type != null && !e.type.isBlank()) {
            o.type(e.type);
        }
        o.directClasses(e.classes);
        o.referenceLabel(e.referenceLabel);
        o.aliases(e.aliases);
        o.enwikiTitle(e.enwikiTitle);
        o.addPopulationSources(e.populationSources);
        o.addQualifierSources(e.qualifierSources);
        o.mergeCitedText(e.citedText);
        e.tableRowEvidence.forEach(o::tableRowEvidence);
        o.wikidataStatementSources(e.wikidataStatements);
        o.wikidataRelationRouteMatches(e.wikidataRelationRouteMatches);
        o.membershipDecisions(e.membershipDecisions);
        if (e.categoryMembershipsAnswered || !e.wikipediaCategories.isEmpty()) {
            o.categoryMemberships(categoryMemberships(e));
        }
        if (e.infoboxAnswered || e.renderedInfoboxAnswered
                || e.wikipediaInfoboxDocument != null) {
            o.infoboxEvidence(infoboxParameters(e), e.infoboxAnswered,
                    e.renderedInfoboxAnswered);
        }
        if (e.wikipediaArticleAnswered || e.wikipediaArticle != null) {
            o.wikipediaArticleEvidence(e.wikipediaArticle, e.wikipediaArticleAnswered);
        }
        if (e.articleIntroductionAnswered || e.wikipediaArticleDocument != null) {
            o.articleIntroductionEvidence(articleIntroduction(e),
                    e.articleIntroductionAnswered);
        }
        o.valueObject(true);
        for (Map.Entry<String, Object> entry : e.fields.entrySet()) {
            o.dynamicFields().put(entry.getKey(), decode(entry.getValue(), references));
        }
        return o;
    }

    private static String keyOf(WikidataDynamicObject o) {
        if (o == null) return null;
        String qid = o.getIdentifier();
        return qid == null || qid.isBlank() ? null : qid;
    }

    public ObjectMapper mapper() {
        return mapper;
    }

    // ------------------------------------------------------------------
    // On-disk shapes
    // ------------------------------------------------------------------

    /** A reference to another entity in the same snapshot, by ⟨type, qid⟩. {@code type}
     *  is blank only for a current-format untyped target, resolved by unique qid. */
    public static class Ref {
        public String type;
        public String id;

        public Ref() {}

        public Ref(String type, String qid) {
            this.type = type;
            this.id = qid;
        }
    }

    /** Maps with typed keys are stored as entries so reference keys keep their type and id. */
    public static class KeyedMap {
        public List<List<Object>> entries = List.of();
        public KeyedMap() { }
        KeyedMap(List<List<Object>> entries) { this.entries = entries; }
    }

    /** A typed date value, in {@link aux.FlexibleDate}'s self-describing
     *  string form ("1959", "1959-04-06", "500 BC"). */
    public static class DateVal {
        public String date;

        public DateVal() {}

        public DateVal(String date) {
            this.date = date;
        }
    }

    /** A measured number with the unit of its original statement. */
    public static class QuantityVal {
        public double amount;
        public String unit;
        public String unitId;

        public QuantityVal() {}

        public QuantityVal(Quantity quantity) {
            amount = quantity.amount();
            unit = quantity.unit();
            unitId = quantity.unitId();
        }
    }

    public static class Entity {
        public String id;
        public String name;
        // wbgetentities "Also known as" identity metadata (not a claim field).
        public List<String> aliases = new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public String enwikiTitle;
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public List<PopulationSource> populationSources = new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public List<QualifierSources.Assertion> qualifierSources = new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Map<String, List<CitedText>> citedText = new LinkedHashMap<>();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Map<String, List<domain.provenance.TableRowEvidence>> tableRowEvidence = new LinkedHashMap<>();
        /** Full source triples for statement-derived records. */
        public List<domain.provenance.WikidataStatementSource> wikidataStatements =
                new ArrayList<>();
        /** Configured relation-route matches retained for per-route coverage. */
        public List<domain.provenance.WikidataRelationRouteMatch> wikidataRelationRouteMatches =
                new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Map<String, domain.membership.CorroboratedMembership.Decision> membershipDecisions = new LinkedHashMap<>();
        public domain.datasource.evidence.SourceDocument wikipediaCategoryDocument;
        public List<String> wikipediaCategories = new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean categoryMembershipsAnswered;
        public domain.datasource.evidence.SourceDocument wikipediaInfoboxDocument;
        public String wikipediaInfoboxTemplate;
        public Map<String, String> wikipediaInfoboxParameters = new LinkedHashMap<>();
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Map<String, String> wikipediaInfoboxRenderedFields = new LinkedHashMap<>();
        /** Structured rendered rows. The string map above is read-only legacy input. */
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public Map<String, domain.datasource.evidence.WikipediaFragment>
                wikipediaInfoboxRenderedValues = new LinkedHashMap<>();
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean infoboxAnswered;
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean renderedInfoboxAnswered;
        public domain.datasource.evidence.SourceDocument wikipediaArticleDocument;
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public String wikipediaArticleIntroduction;
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        public List<domain.datasource.evidence.ArticleIntroduction.Link> wikipediaArticleLinks =
                new ArrayList<>();
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean articleIntroductionAnswered;
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public domain.datasource.evidence.WikipediaArticle wikipediaArticle;
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        public boolean wikipediaArticleAnswered;
        // Generic Viewable reference label when it differs from the display name.
        public String referenceLabel;
        // The stamped domain class (e.g. "Constellation", "Star"); null for an
        // untyped leaf reference. Lets one snapshot carry several classes.
        public String type;
        // Direct semantic class claims. Base-class membership is derived from the
        // persisted class hierarchy in fieldGraph.
        public List<String> classes = new ArrayList<>();
        // The OBJECT-identity type key ⟨typeKey, qid⟩ (stable logical class name).
        // Null for untyped leaves.
        public String typeKey;
        // The domain and class a link to another domain's saved instance addresses.
        @com.fasterxml.jackson.annotation.JsonInclude(
                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public domain.config.DomainReference domainReference;
        public Map<String, Object> fields = new LinkedHashMap<>();
        // Why a field is empty when the SOURCE said so — "unknown" / "none". Absent for
        // the ordinary case, so an existing snapshot loads unchanged.
        public Map<String, String> fieldStatus = new LinkedHashMap<>();
    }

    /** Flattened snapshot: a root-qid list plus a deduped entity pool. */
    public static class FlatSnapshot {
        public int version = INLINE_IMAGE_FORMAT_VERSION;
        public List<String> roots = new ArrayList<>();
        public List<String> groupRoots = new ArrayList<>();
        public List<GroupRootRef> groupRootBindings = new ArrayList<>();
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public List<TemplateGroupSnapshot> templateGroups;
        public List<RoleSelectionRef> roleSelections = new ArrayList<>();
        /** Exact embedded image URLs referenced by more than one field value. */
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        public List<String> embeddedImages = new ArrayList<>();
        public List<Entity> entities = new ArrayList<>();
        /** Declarations already fetched — see {@link LoadedDeclaration}. */
        public List<LoadedDeclaration> loadedDeclarations = new ArrayList<>();
        /** Pattern-relative graph expansion coverage; additive for old snapshots. */
        public domain.datasource.graph.GraphDiscoveryState graphDiscovery =
                domain.datasource.graph.GraphDiscoveryState.EMPTY;
        /** Decisions about self-referential records, including records not in entities. */
        public domain.compile.transform.SelfReferenceLedger selfReferences =
                domain.compile.transform.SelfReferenceLedger.EMPTY;
        public SnapshotFieldGraph fieldGraph;
    }

    public record LoadedSnapshot(
            List<WikidataDynamicObject> objects,
            SnapshotFieldGraph fieldGraph,
            List<WikidataDynamicObject> memberRoots,
            List<WikidataDynamicObject> groupRoots,
            List<LoadedGroupRoot> groupRootBindings,
            Map<String, List<WikidataDynamicObject>> roleSelections,
            List<LoadedDeclaration> loadedDeclarations,
            domain.datasource.graph.GraphDiscoveryState graphDiscovery,
            domain.compile.transform.SelfReferenceLedger selfReferences,
            List<TemplateGroupSnapshot> templateGroups) {

        public LoadedSnapshot(
                List<WikidataDynamicObject> objects, SnapshotFieldGraph fieldGraph,
                List<WikidataDynamicObject> memberRoots,
                List<WikidataDynamicObject> groupRoots,
                List<LoadedGroupRoot> groupRootBindings,
                Map<String, List<WikidataDynamicObject>> roleSelections) {
            this(objects, fieldGraph, memberRoots, groupRoots, groupRootBindings,
                    roleSelections, List.of(), domain.datasource.graph.GraphDiscoveryState.EMPTY,
                    domain.compile.transform.SelfReferenceLedger.EMPTY, null);
        }
    }

    public record GroupRootBinding(String memberType, WikidataDynamicObject root) {}
    public record LoadedGroupRoot(String memberType, WikidataDynamicObject root) {}

    public static class GroupRootRef {
        public String memberType;
        public String root;

        public GroupRootRef() {}
        public GroupRootRef(String memberType, String root) {
            this.memberType = memberType;
            this.root = root;
        }
    }

    public static class RoleSelectionRef {
        public String name;
        public List<String> members = new ArrayList<>();
    }

}
