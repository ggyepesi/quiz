package quiz.web;

import domain.config.DomainReference;
import domain.datasource.api.MapViewOperation;
import domain.runtime.SnapshotDomain;

import domain.runtime.WikidataDynamicObject;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import objectview.media.ImageRef;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.ResolvedFieldPath;
import objectview.plan.Disclosure;
import objectview.plan.DecisionRenderer;
import objectview.plan.PlanResolver;
import objectview.plan.RenderExecutor;
import objectview.plan.RenderSink;
import objectview.plan.Representation;
import objectview.plan.ScalarText;
import objectview.plan.TypeShape;
import objectview.plan.ViewConfigDesugar;
import objectview.plan.ViewDefaults;
import objectview.viewconfig.ViewConfig;
import objectview.viewconfig.ViewConfigJsonIO;
import quiz.QuizInputs;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Builds a {@link ViewableView} from any {@link Viewable}: the web sink of the shared
 * {@link RenderExecutor}. A card's config is its type's saved config, else the one
 * default, rewritten into literal ticks where it enters; the executor decides what is
 * shown, how and where it navigates, exactly as for the desktop card, and this class
 * only paints those decisions as JSON. Also the quiz's field and value readers.
 */
public final class ViewableJson {

    static final String IMAGE_PATH = "/api/image/";

    private static final ObjectMapper MAPPER =
            new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
                    .addMixIn(MapViewOperation.Result.class, MapFrameJson.class);

    /** A map frame is sent without the method's card values and frame labels, which only the desktop card paints. */
    @JsonIgnoreProperties({"values", "labels"})
    private abstract static class MapFrameJson { }

    private static final ViewableJson UNSCOPED = new ViewableJson(type -> null);
    private final java.util.function.Function<String, FieldSchema> typeSchemas;

    ViewableJson(java.util.function.Function<String, FieldSchema> typeSchemas) {
        this.typeSchemas = typeSchemas;
    }

    ViewableView servedCard(Viewable q) {
        return render(q, null, Disclosure.INITIAL);
    }

    ViewableView servedCard(Viewable q, String logicalType) {
        return render(q, null, Disclosure.INITIAL, logicalType);
    }

    ViewableView.Ref servedCardRef(Viewable q, String logicalType) {
        String thumb = logicalType.equals(q.typeName()) ? thumbUrl(q)
                : thumbUrl(q, FieldSet.of(q, schema(q, logicalType)), logicalType);
        return new ViewableView.Ref(q.getIdentifier(), q.getDisplayName(), logicalType, thumb, null);
    }

    private ViewableView render(Viewable q, ViewConfig config, Disclosure disclosure) {
        return render(q, config, disclosure, q.typeName());
    }

    private ViewableView render(Viewable q, ViewConfig config, Disclosure disclosure, String logicalType) {
        var executor = renderExecutor(disclosure);
        var level = executor.level(q, viewConfig(q, config, logicalType), logicalType, schema(q, logicalType));
        return card(level, q, FieldPath.ROOT, executor);
    }

    /** The card of {@code q} under its type's saved config, else the default. */
    public static ViewableView of(Viewable q) {
        return of(q, (ViewConfig) null);
    }

    /** The card of {@code q} under {@code config} instead of its saved one. */
    static ViewableView of(Viewable q, ViewConfig config) {
        return UNSCOPED.render(q, config, Disclosure.INITIAL);
    }

    /** Test/adapter entry point that applies the same disclosure state as another
     * renderer. Production cards use {@link Disclosure#INITIAL}. */
    static ViewableView of(Viewable q, ViewConfig config, Disclosure disclosure) {
        return UNSCOPED.render(q, config, disclosure);
    }

    /** A collection member fetched by its chip: the projection the collection's config
     * gives it, i.e. the child config at {@code path} of {@code root}'s card config. */
    public static ViewableView member(Viewable q, Viewable root, String path) {
        return member(q, root, null, path);
    }

    /** {@link #member} with {@code root}'s card under {@code rootConfig} instead of its
     * saved one. */
    static ViewableView member(Viewable q, Viewable root, ViewConfig rootConfig,
                               String path) {
        return UNSCOPED.servedMember(q, root, rootConfig, path);
    }

    ViewableView servedMember(Viewable q, Viewable root, ViewConfig rootConfig, String path) {
        return servedMember(q, root, rootConfig, path, q.typeName(), root.typeName());
    }

    ViewableView servedMember(Viewable q, Viewable root, ViewConfig rootConfig, String path,
                              String logicalType, String rootType) {
        FieldPath at = path == null || path.isBlank() ? FieldPath.ROOT : FieldPath.parse(path);
        ViewConfig config = viewConfig(root, rootConfig, rootType);
        for (String segment : at.segments()) {
            config = config == null ? null : config.getFieldConfig(segment);
            // An inherited field reads its ancestor's config (#368).
            if (config != null) config = config.effective();
        }
        var executor = renderExecutor(Disclosure.INITIAL);
        var level = executor.level(q, config == null ? ViewConfig.leaf() : config,
                logicalType, schema(q, logicalType));
        return card(level, root, at, executor);
    }

    public static String json(Viewable q) {
        try {
            return MAPPER.writeValueAsString(of(q));
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize " + q, e);
        }
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /** Render-model for a (possibly dotted) field path of {@code owner}, or
     *  null. A path like {@code namedAfter.area} walks the reference(s) then
     *  reads the leaf field — so quizzes can use nested fields. */
    public static ViewableView.Field fieldOf(Viewable owner, String path) {
        return UNSCOPED.servedField(owner, path);
    }

    ViewableView.Field servedField(Viewable owner, String path) {
        return servedField(owner, path, false);
    }

    ViewableView.Field servedField(Viewable owner, String path, boolean hideInstanceLinks) {
        FieldPath field = FieldPath.parse(path);
        var occurrences = ResolvedFieldPath.resolve(owner, field, this::schema).occurrences();
        if (occurrences.isEmpty()) return null;
        if (occurrences.size() == 1) return fieldOfSingle(occurrences.getFirst(), hideInstanceLinks);

        var leaves = occurrences.stream().map(occurrence -> fieldOfSingle(occurrence, hideInstanceLinks))
                .filter(Objects::nonNull).toList();
        var combined = combineLeaves(field.leaf(), leaves);
        return combined == null ? null : combined.withHeading(occurrences.getFirst().field().label());
    }

    private static String lastSegment(String path) {
        int i = path.lastIndexOf('.');
        return i < 0 ? path : path.substring(i + 1);
    }

    // Combines the same leaf field gathered from several collection members:
    // images become one "images" strip; anything else becomes a "list" of each
    // member's value (so e.g. sharesBorderWith.name lists every neighbour name).
    private static ViewableView.Field combineLeaves(
            String name, List<ViewableView.Field> leaves) {
        if (leaves.isEmpty()) {
            return null;
        }
        boolean allImages = leaves.stream().allMatch(f -> "image".equals(f.kind()) || "images".equals(f.kind()));
        if (allImages) {
            List<String> urls = new ArrayList<>();
            for (ViewableView.Field f : leaves) {
                if (f.url() != null) {
                    urls.add(f.url());
                } else if (f.values() != null) {
                    urls.addAll(f.values());
                }
            }
            return urls.isEmpty() ? null : ViewableView.Field.images(name, urls);
        }
        List<String> vals = new ArrayList<>();
        for (ViewableView.Field f : leaves) {
            String s = leafText(f);
            if (s != null && !s.isBlank()) {
                vals.add(s);
            }
        }
        return vals.isEmpty() ? null : ViewableView.Field.list(name, vals);
    }

    private static String leafText(ViewableView.Field f) {
        if (f.value() != null) {
            return f.value();
        }
        if (f.ref() != null) {
            return f.ref().name();
        }
        if (f.values() != null && !f.values().isEmpty()) {
            return String.join(", ", f.values());
        }
        if (f.refs() != null && !f.refs().isEmpty()) {
            List<String> ns = new ArrayList<>();
            for (ViewableView.Ref r : f.refs()) {
                ns.add(r.name());
            }
            return String.join(", ", ns);
        }
        return f.label();
    }

    /** The individual member values of a (possibly dotted) field path: a
     *  collection/map field yields one entry per member; a single field yields
     *  one entry. Lets a quiz ask about ONE member of a set (e.g. one of a
     *  constellation's bordering constellations) instead of the whole joined
     *  list. */
    List<String> servedStringValues(Viewable owner, String path) {
        List<String> out = new ArrayList<>();
        collectStrings(scopedFieldValue(owner, path), out);
        return out;
    }

    private static void collectStrings(Object v, List<String> out) {
        if (v == null) {
            return;
        }
        if (v instanceof Collection<?> c) {
            for (Object o : c) {
                collectStrings(o, out);
            }
            return;
        }
        if (v instanceof Map<?, ?> m) {
            for (Object o : m.values()) {
                collectStrings(o, out);
            }
            return;
        }
        String s = asString(v);
        if (s != null && !s.isBlank()) {
            out.add(s);
        }
    }

    /** A plain string value of a (possibly dotted) field path. */
    public static String stringValue(Viewable owner, String path) {
        return UNSCOPED.servedStringValue(owner, path);
    }

    /** An image strip for a collection image path (e.g. sharesBorderWith.chart)
     *  where each member's image is the name-BLURRING chart endpoint for that
     *  member — used when the member name isn't being revealed, so the chart
     *  doesn't give the answer away. Null if no member has such an image. */
    public static ViewableView.Field blurredImageStrip(Viewable owner, String path) {
        String leaf = lastSegment(path);
        String parent = path.contains(".")
                ? path.substring(0, path.lastIndexOf('.'))
                : "";
        List<String> urls = new ArrayList<>();
        for (Viewable m : resolveAll(owner, parent)) {
            ViewableView.Field lf = fieldOf(m, leaf);
            if (lf != null && "image".equals(lf.kind())) {
                urls.add(BlurredImageService.blurUrl(m.typeName(), m.getIdentifier(), leaf));
            }
        }
        if (urls.isEmpty()) {
            return null;
        }
        return urls.size() == 1
                ? ViewableView.Field.image(leaf, urls.get(0))
                : ViewableView.Field.images(leaf, urls);
    }

    // All objects reached by walking a dotted path, fanning out at every
    // collection segment (so the parent of a strip yields all members).
    private static List<Viewable> resolveAll(Viewable owner, String path) {
        List<Viewable> cur = new ArrayList<>();
        cur.add(owner);
        if (path == null || path.isBlank()) {
            return cur;
        }
        for (String seg : path.split("\\.")) {
            List<Viewable> next = new ArrayList<>();
            for (Viewable o : cur) {
                next.addAll(stepIntoAll(o, seg));
            }
            cur = next;
            if (cur.isEmpty()) {
                break;
            }
        }
        return cur;
    }

    /** The object reached by walking a dotted path (every segment a reference),
     *  or {@code owner} for an empty path, or null if a step has no target. */
    public static Viewable resolvePath(Viewable owner, String path) {
        if (path == null || path.isBlank()) {
            return owner;
        }
        Viewable cur = owner;
        for (String seg : path.split("\\.")) {
            if (cur == null) {
                return null;
            }
            cur = stepInto(cur, seg);
        }
        return cur;
    }

    // Resolves one path segment to a referenced Viewable (the first one, if the
    // field is a collection/map of references).
    private static Viewable stepInto(Viewable owner, String segment) {
        if (owner == null || segment == null) {
            return null;
        }
        Object v = rawFieldValue(owner, segment);
        if (v instanceof Viewable q) {
            return q;
        }
        if (v instanceof Collection<?> c) {
            for (Object o : c) {
                if (o instanceof Viewable q) {
                    return q;
                }
            }
        }
        if (v instanceof Map<?, ?> m) {
            for (Object o : m.values()) {
                if (o instanceof Viewable q) {
                    return q;
                }
            }
        }
        return null;
    }

    // All referenced Viewables for a path segment (every member of a
    // collection/map, or the single referenced object).
    private static List<Viewable> stepIntoAll(Viewable owner, String segment) {
        if (owner == null || segment == null) {
            return List.of();
        }
        Object v = rawFieldValue(owner, segment);
        List<Viewable> out = new ArrayList<>();
        if (v instanceof Viewable q) {
            out.add(q);
        } else if (v instanceof Collection<?> c) {
            for (Object o : c) {
                if (o instanceof Viewable q) {
                    out.add(q);
                }
            }
        } else if (v instanceof Map<?, ?> m) {
            for (Object o : m.values()) {
                if (o instanceof Viewable q) {
                    out.add(q);
                }
            }
        }
        return out;
    }

    private static Object rawFieldValue(Viewable owner, String name) {
        // The ONE shared access path, including contract fields that are declared but
        // not stored. In particular @view:display reads getDisplayName(); reading the
        // backing FieldSet directly returned null even though /api/fields offered the
        // field, so a quiz using “Display label” produced zero questions.
        return objectview.field.FieldAccess.getPathValues(
                owner, objectview.field.FieldPath.parse(name));
    }

    private Object scopedFieldValue(Viewable owner, String path) {
        return objectview.field.FieldAccess.getPathValues(owner, FieldPath.parse(path), this::schema);
    }

    /** Render-model for one leaf of a resolved quiz field path. */
    private ViewableView.Field fieldOfSingle(ResolvedFieldPath.Occurrence occurrence, boolean hideInstanceLinks) {
        Object value = occurrence.value();
        if (!ViewableAdapter.isValidQuizValue(value)) {
            return null;
        }
        FieldRef fr = occurrence.field();
        String fieldName = fr.name();
        if (value instanceof objectview.field.LinkedTextSequence original) {
            var linked = hideInstanceLinks ? original.withoutInstanceLinks() : original;
            return ViewableView.Field.linkedText(fieldName, linked.text(), linked.parts().stream().map(part -> {
                var target = part.reference();
                var ref = target == null ? null : new ViewableView.Ref(target.getIdentifier(), target.getDisplayName(),
                        target.typeName(), null, null);
                return new ViewableView.LinkPart(part.text(), part.url().isBlank() ? null : part.url(), ref);
            }).toList()).withHeading(fr.label());
        }
        if (fr.role().renderedInHeader()) {
            return ViewableView.Field.text(fieldName, asString(value)).withHeading(fr.label());
        }
        if (!(occurrence.owner() instanceof Viewable owner)) {
            return leaf(occurrence.renderOwner(), fr, value).withHeading(fr.label());
        }
        // The one field under the child config the card gives it, painted by the
        // same sink as the card.
        ViewConfig child = viewConfig(owner, null).getFieldConfig(fieldName);
        ViewConfig one = ViewConfig.leaf();
        one.instanceTextLinksVisible(!hideInstanceLinks);
        one.addField(fieldName, child == null ? ViewConfig.leaf() : child);
        return card(owner, one, owner, FieldPath.ROOT, renderExecutor(Disclosure.INITIAL)).fields().stream()
                .filter(field -> fieldName.equals(field.name()))
                .findFirst().orElse(null);
    }

    /**
     * A plain string value of a field for use as a quiz answer/option:
     * Viewable -> display name, collection/map -> joined items, else the
     * value's string. Null if empty.
     */
    String servedStringValue(Viewable owner, String fieldName) {
        // Both backings and synthetic contract fields resolve through the same path
        // reader, then stringify. No dynamic/declared fork.
        String s = asString(scopedFieldValue(owner, fieldName));
        return s == null || s.isBlank() ? null : s;
    }

    private static String asString(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Viewable q) {
            return q.getDisplayName();
        }
        if (v instanceof Collection<?> c) {
            return joinItems(c);
        }
        if (v instanceof Map<?, ?> m) {
            return joinItems(m.values());
        }
        return String.valueOf(v);
    }

    private static String joinItems(Collection<?> items) {
        List<String> parts = new ArrayList<>();
        for (Object item : items) {
            String s = item instanceof Viewable q ? q.getDisplayName() : String.valueOf(item);
            if (s != null && !s.isBlank()) {
                parts.add(s);
            }
        }
        return String.join(", ", parts);
    }

    // ---- The card: a sink of the shared executor ----------------------------

    // Per-type saved view config, keyed by domain typeName so one config drives both
    // surfaces. A sentinel marks "looked up, none found" so we don't re-read.
    private static final ViewConfig NO_CONFIG = new ViewConfig();
    private static final Map<String, ViewConfig> CONFIG_CACHE = new ConcurrentHashMap<>();

    private static ViewConfig savedConfig(String typeName) {
        if (typeName == null || typeName.isBlank()) return null;
        ViewConfig c = CONFIG_CACHE.computeIfAbsent(typeName, t -> {
            ViewConfig loaded = ViewConfigJsonIO.loadForType(t);
            return loaded == null ? NO_CONFIG : loaded;
        });
        return c == NO_CONFIG ? null : c;
    }

    /** The literal config {@code q}'s card renders under: {@code given}, else its type's
     * saved config, else the one default — rewritten here, where it enters the web. */
    static ViewConfig literalFor(Viewable q, ViewConfig given) {
        return UNSCOPED.viewConfig(q, given);
    }

    private ViewConfig viewConfig(Viewable q, ViewConfig given) {
        return viewConfig(q, given, q.typeName());
    }

    private ViewConfig viewConfig(Viewable q, ViewConfig given, String logicalType) {
        TypeShape shape = logicalType.equals(q.typeName())
                ? TypeShape.of(q, schema(q), typeSchemas)
                : TypeShape.ofType(logicalType, type -> type.equals(logicalType)
                        ? schema(q, logicalType) : typeSchemas.apply(type));
        ViewConfig config = given != null ? given : savedConfig(logicalType);
        return config == null ? ViewDefaults.newView(shape)
                : ViewConfigDesugar.preparedView(config, shape);
    }

    /** The schema the web renders {@code q} with: its type's served schema, else the one
     * a loaded object carries, with the registered structural fields and internal "__"
     * plumbing marked structural. Null for a declared class, whose reflected fields are
     * its schema. Never the keys an object happens to hold. */
    FieldSchema schema(Viewable q) {
        return schema(q, q.typeName());
    }

    private FieldSchema schema(Viewable q, String logicalType) {
        FieldSchema base = typeSchemas.apply(logicalType);
        if (base == null) base = FieldSet.carriedSchema(q);
        if (base == null) return null;
        List<FieldRef> fields = new ArrayList<>();
        for (FieldRef field : base.fields()) {
            boolean plumbing = field.name() != null && field.name().startsWith("__");
            fields.add(plumbing && !field.structural()
                    ? FieldRef.withStructural(field, true) : field);
        }
        return () -> fields;
    }

    /** Whether {@code q} has a card of its own on the web: a pooled entity of a served
     * domain type, which a chip fetches by id. Rule 7 makes a scalar reference to it a
     * navigation chip. */
    private static boolean navigable(Viewable q) {
        return !isValueObject(q) && !isBlank(q.getIdentifier())
                && !q.typeName().equals(q.getClass().getSimpleName());
    }

    /** The fields of {@code instance}'s type, or of the type {@code path} leads to from
     * it: read from the schemas, never from the values any instance holds. */
    public static List<FieldRef> typeFields(Viewable instance, String path) {
        return fieldsAt(UNSCOPED.fieldShape(instance), path);
    }

    private TypeShape fieldShape(Viewable instance) {
        return instance == null ? null : TypeShape.of(instance, schema(instance), typeSchemas);
    }

    private static List<FieldRef> fieldsAt(TypeShape shape, String path) {
        if (path != null && !path.isBlank()) {
            for (String segment : FieldPath.parse(path).segments()) {
                FieldRef field = shape == null ? null : shape.fields().stream()
                        .filter(f -> f.name().equals(segment)).findFirst().orElse(null);
                shape = field == null ? null : shape.nested(field);
            }
        }
        return shape == null ? List.of() : shape.fields();
    }

    /** The fields recognized when playing a saved definition, including older selections. */
    List<FieldRef> selectableFields(Viewable instance, String path) {
        return selectableFields(fieldShape(instance), path);
    }

    List<FieldRef> quizFieldChoices(Viewable instance, String path) {
        return selectableFields(QuizInputs.fieldChoices(fieldShape(instance)), path);
    }

    List<QuizInputs.ConnectionField> quizConnectionFields(Viewable instance) {
        return QuizInputs.connectionFields(fieldShape(instance));
    }

    String quizFieldLabel(Viewable instance, String path) {
        FieldPath field = FieldPath.parse(path);
        return selectableFields(instance, field.parent().dotted()).stream()
                .filter(choice -> choice.name().equals(field.leaf()) && choice.reference()
                        && choice.role() == FieldRole.DISPLAY).map(FieldRef::label)
                .findFirst().orElse(path);
    }

    private static List<FieldRef> selectableFields(TypeShape shape, String path) {
        var declared = fieldsAt(shape, path);
        if (path != null && !path.isBlank() && declared.isEmpty()) return List.of();
        var fields = new LinkedHashMap<String, FieldRef>();
        for (var field : objectview.field.ViewableContractFieldSet.fieldRefs()) fields.put(field.name(), field);
        for (var field : declared) {
            if (!field.structural()) fields.putIfAbsent(field.name(), field);
        }
        return List.copyOf(fields.values());
    }

    /** The kind a field is painted as on the web, from its schema. */
    public static String webKind(FieldRef field) {
        boolean media = field.kind() == objectview.field.FieldKind.MEDIA
                || field.valueKind() == objectview.field.FieldKind.MEDIA;
        boolean collection = field.collection()
                || field.kind() == objectview.field.FieldKind.COLLECTION;
        if (media) return collection ? "images" : "image";
        if (field.terminalReferenceCollection()) return "list";
        if (field.reference() || field.annotatedReference()) return collection ? "refs" : "ref";
        if (field.link()) return "link";
        return collection ? "list" : "text";
    }

    /** The executor the web renders with; the disclosure is the client's to change. */
    static RenderExecutor executor(Disclosure disclosure) {
        return UNSCOPED.renderExecutor(disclosure);
    }

    private RenderExecutor renderExecutor(Disclosure disclosure) {
        return new RenderExecutor(new PlanResolver(), this::schema,
                ViewableJson::navigable, disclosure,
                wikidata.ui.WikidataLinks.valueLinker());
    }

    /** Serializes the card of {@code q} under {@code literal}; config paths start at
     * {@code base}, and {@code root} is the card whose config that is. */
    private static ViewableView card(Viewable q, ViewConfig literal, Viewable root,
                                     FieldPath base, RenderExecutor executor) {
        return card(executor.level(q, literal), root, base, executor);
    }

    private static ViewableView card(RenderExecutor.Level level, Viewable root,
                                     FieldPath base, RenderExecutor executor) {
        Viewable q = level.target();
        Set<Viewable> ancestors = Collections.newSetFromMap(new IdentityHashMap<>());
        ancestors.add(q);
        return new Sink(executor, root, new ArrayList<>(List.of(q))).card(level,
                new RenderSink.Occurrence(base, "", ""), ancestors);
    }

    /** Paints executor decisions as JSON. It makes no selection, representation,
     * navigation or caption decision of its own. */
    private record Sink(RenderExecutor executor, Viewable root, List<Viewable> path)
            implements DecisionRenderer<ViewableView.Field, Sink.Context> {

        private record Context(Viewable owner, Set<Viewable> ancestors) {}

        ViewableView card(RenderExecutor.Level level, RenderSink.Occurrence at,
                          Set<Viewable> ancestors) {
            Viewable q = level.target();
            List<ViewableView.Field> fields = new ArrayList<>();
            for (RenderExecutor.Decision decision : executor.fields(level, at, ancestors)) {
                ViewableView.Field field = field(q, decision, ancestors);
                if (field != null) fields.add(decision.field().field().role() == FieldRole.PROVENANCE
                        ? field.asSourceField() : field);
            }
            return new ViewableView(q.getIdentifier(),
                    level.caption() == null ? "" : level.caption(), level.plan().logicalType(), fields,
                    level.config().visibleFieldTabs(fields.stream().map(ViewableView.Field::name).toList()));
        }

        private ViewableView.Field field(Viewable owner, RenderExecutor.Decision decision,
                                         Set<Viewable> ancestors) {
            return renderDecision(decision, new Context(owner, ancestors));
        }

        @Override public ViewableView.Field skip(RenderExecutor.Decision decision,
                                                 Context context) {
            return null;
        }

        @Override public ViewableView.Field leaf(RenderExecutor.Decision decision,
                                                 Context context) {
            return ViewableJson.leaf(
                    context.owner(), decision.field().field(), decision.displayValue(context.owner()));
        }

        @Override public ViewableView.Field navigation(RenderExecutor.Decision decision,
                                                       Context context) {
            return ViewableView.Field.ref(decision.field().name(),
                    navigation(decision.object()));
        }

        @Override public ViewableView.Field backReference(RenderExecutor.Decision decision,
                                                          Context context) {
            return ViewableView.Field.ref(decision.field().name(), alreadyShown(decision.object()));
        }

        @Override public ViewableView.Field object(RenderExecutor.Decision decision,
                                                   Context context) {
            return object(decision.field().name(), decision, context.ancestors())
                    .withHoverText(decision.object().caption() == null ? null : decision.object().target().hoverText());
        }

        @Override public ViewableView.Field collection(RenderExecutor.Decision decision,
                                                       Context context) {
            return collection(context.owner(), decision.field().name(), decision,
                    context.ancestors()).withHeading(decision.field().label());
        }

        private static ViewableView.Ref navigation(RenderExecutor.Level object) {
            Viewable target = object.target();
            String type = DomainReference.targetOf(target)
                    .map(ref -> new ViewableStore.Address(ref.domainName(), ref.className()).toString())
                    .orElseGet(target::typeName);
            return new ViewableView.Ref(target.getIdentifier(),
                    object.caption() == null
                            ? objectview.render.ReferenceRow.NAVIGATION_LABEL
                            : object.caption(),
                    type, thumb(object), null, null, object.captionUrl(), linkParts(object));
        }

        private ViewableView.Ref alreadyShown(RenderExecutor.Level object) {
            int depth = 0;
            for (Viewable ancestor : path.reversed()) {
                if (ancestor == object.target()) {
                    return new ViewableView.Ref(null, "Already shown", null, null,
                            null, null, null, null, depth);
                }
                depth++;
            }
            throw new IllegalStateException("A repeated object must be on its rendering path");
        }

        /**
         * An object occurrence, as the desktop card paints it. With nothing ticked under
         * it besides its caption it is a value: its caption, or its field name alone
         * (rule 3). Otherwise it is open in place (rule 6), under its caption when ticked.
         */
        private ViewableView.Field object(String name, RenderExecutor.Decision decision,
                                          Set<Viewable> ancestors) {
            RenderExecutor.Level object = decision.object();
            if (!object.hasBody()) {
                if (object.caption() == null) return ViewableView.Field.empty(name);
                if (object.linkedCaption() != null) {
                    return ViewableView.Field.linkedText(
                            name, object.caption(), linkParts(object));
                }
                return object.captionUrl() == null
                        ? ViewableView.Field.text(name, object.caption())
                        : ViewableView.Field.link(
                                name, object.caption(), object.captionUrl());
            }
            if (!decision.open()) {
                // A folded object (an inherited level, #368) is a chip the reader opens:
                // fetched under the config at its path, so each open reads one level.
                Viewable target = object.target();
                String chip = object.caption() != null ? object.caption() : name;
                if (navigable(target) && root != null) {
                    return ViewableView.Field.ref(name, new ViewableView.Ref(
                            target.getIdentifier(), chip, target.typeName(), thumb(object),
                            null, new ViewableView.Via(root.typeName(),
                                    root.getIdentifier(), decision.at().path().toString()),
                            object.captionUrl(), linkParts(object)));
                }
                // A value object has no pool address to fetch, but folding must not
                // discard its configured body. Carry the same projection inline; the
                // client still builds/paints it only when the chip is opened.
                return ViewableView.Field.ref(name, new ViewableView.Ref(
                        null, chip, target.typeName(), thumb(object),
                        nested(object, decision.at(), ancestors), null, object.captionUrl(),
                        linkParts(object)));
            }
            return ViewableView.Field.inline(name,
                    List.of(nested(object, decision.at(), ancestors)));
        }

        private ViewableView nested(RenderExecutor.Level object, RenderSink.Occurrence at,
                                    Set<Viewable> ancestors) {
            ancestors.add(object.target());
            path.add(object.target());
            try {
                return card(object, at, ancestors);
            } finally {
                path.removeLast();
                ancestors.remove(object.target());
            }
        }

        /** The single member directly, or a counted collection of projected members. */
        private ViewableView.Field collection(Viewable owner, String name,
                                              RenderExecutor.Decision decision,
                                              Set<Viewable> ancestors) {
            if (decision.value() instanceof Map<?, ?> map && !decision.field().field().mapKeyType().isBlank()) {
                var entries = new ArrayList<ViewableView.MapEntry>();
                for (var entry : executor.mapRows(decision, map, ancestors)) {
                    var key = entry.key();
                    ViewableView.Ref reference = null;
                    if (key != null) {
                        var address = DomainReference.targetOf(key);
                        reference = new ViewableView.Ref(address.isPresent() || navigable(key) ? key.getIdentifier() : null,
                                key.getDisplayName(), address.map(DomainReference::qualifiedName)
                                        .orElse(entry.keyField().targetType()), null, null);
                    }
                    var details = entry.details();
                    entries.add(new ViewableView.MapEntry(reference,
                            details.object() != null && details.object().hasBody()
                                    ? nested(details.object(), details.at(), ancestors) : null,
                            !entry.foldableDetails() || details.open()));
                }
                return ViewableView.Field.map(name, entries).collection(decision.size(), decision.open());
            }
            Collection<?> items = RenderExecutor.members(decision.value());
            boolean open = decision.open();
            List<String> images = images(owner, name, items);
            if (decision.singleMemberInline()) {
                if (!images.isEmpty()) return ViewableView.Field.image(name, images.getFirst());
                RenderExecutor.Decision member = executor.member(decision.field(), items.iterator().next(),
                        decision.at().member(0), ancestors);
                ViewableView.Field value = field(owner, member, ancestors);
                return value == null ? ViewableView.Field.empty(name) : value;
            }
            if (!images.isEmpty()) {
                return ViewableView.Field.images(name, images).collection(items.size(), open);
            }

            if (decision.field().field().terminalReferenceCollection()
                    || decision.field().field().valueText() != null) {
                var values = new ArrayList<ViewableView.Ref>();
                int index = 0;
                for (Object item : items) {
                    var member = executor.member(decision.field(), item, decision.at().member(index++), ancestors);
                    if (member.kind() != RenderExecutor.Kind.LEAF) continue;
                    Object display = member.displayValue(owner);
                    if (display instanceof objectview.field.LinkedTextSequence linked) {
                        String label = item instanceof Viewable entity ? entity.getDisplayName() : ScalarText.of(item);
                        values.add(new ViewableView.Ref(null, label,
                                null, null, null, null, null, ViewableJson.linkParts(linked)));
                    } else {
                        values.add(new ViewableView.Ref(null, ScalarText.of(display), null, null, null));
                    }
                }
                var field = values.stream().anyMatch(value -> value.links() != null)
                        ? ViewableView.Field.refs(name, values)
                        : ViewableView.Field.list(name, values.stream().map(ViewableView.Ref::name).toList());
                return field.collection(decision.size(), open);
            }

            List<ViewableView.Ref> refs = new ArrayList<>();
            List<String> values = new ArrayList<>();
            int index = 0;
            for (Object item : items) {
                RenderExecutor.Decision member = executor.member(decision.field(), item,
                        decision.at().member(index++), ancestors);
                switch (member.kind()) {
                    case OBJECT -> {
                        ViewableView.Ref ref = member(member, ancestors);
                        if (ref != null) refs.add(ref);
                    }
                    case NAVIGATION -> refs.add(navigation(member.object()));
                    case BACK_REFERENCE -> refs.add(alreadyShown(member.object()));
                    case LEAF -> {
                        String text = ScalarText.of(member.value());
                        if (!text.isBlank()) values.add(text);
                    }
                    default -> { }
                }
            }
            ViewableView.Field field = !refs.isEmpty()
                    ? ViewableView.Field.refs(name, refs)
                    : ViewableView.Field.list(name, values);
            return field.collection(decision.size(), open);
        }

        /**
         * A collection member is the collection's projection (rule 7). Pooled members
         * keep the address of that projection, and a member that starts open carries
         * its body inline. Other members without a fetch address carry their body inline
         * for disclosure by the client.
         * With nothing ticked below its caption it is the caption alone, and with no
         * caption either it shows nothing, as on the desktop.
         */
        private ViewableView.Ref member(RenderExecutor.Decision member,
                                        Set<Viewable> ancestors) {
            RenderExecutor.Level object = member.object();
            Viewable target = object.target();
            String caption = object.caption() == null ? "" : object.caption();
            if (!object.hasBody()) {
                return object.caption() == null ? null : new ViewableView.Ref(
                        null, caption, target.typeName(), thumb(object), null,
                        null, object.captionUrl(), linkParts(object)).withHoverText(target.hoverText());
            }
            if (navigable(target) && root != null) {
                return new ViewableView.Ref(target.getIdentifier(), caption,
                        target.typeName(), thumb(object),
                        member.open() ? nested(object, member.at(), ancestors) : null,
                        new ViewableView.Via(root.typeName(), root.getIdentifier(),
                                member.at().path().toString()), object.captionUrl(),
                        linkParts(object)).withHoverText(target.hoverText());
            }
            return new ViewableView.Ref(null, caption, target.typeName(), thumb(object),
                    nested(object, member.at(), ancestors), null, object.captionUrl(),
                    linkParts(object)).withHoverText(target.hoverText());
        }

        private static List<ViewableView.LinkPart> linkParts(
                RenderExecutor.Level object) {
            return ViewableJson.linkParts(object.linkedCaption());
        }

        /** The avatar of a chip: its first ticked media field. An unticked field is
         * never read (rule 1). */
        private static String thumb(RenderExecutor.Level object) {
            Viewable target = object.target();
            for (objectview.plan.ObjectPlan.FieldPlan field : object.plan().body()) {
                if (field.representation() != Representation.MEDIA
                        && field.representation() != Representation.VALUE) continue;
                String url = mediaUrl(target, field.name(),
                        object.fields().read(field.name()));
                if (url != null) return url;
            }
            return null;
        }
    }

    private static List<ViewableView.LinkPart> linkParts(objectview.field.LinkedTextSequence linked) {
        if (linked == null) return null;
        return linked.parts().stream().map(part -> new ViewableView.LinkPart(
                part.text(), part.url().isBlank() ? null : part.url())).toList();
    }

    // ---- Leaves -------------------------------------------------------------

    enum MapDrawing { INSTANCE }

    /** A text, link or media value: the shape decides, for declared and dynamic fields
     * alike. Scalar values, including both booleans, are rendered literally. */
    private static ViewableView.Field leaf(Viewable owner, FieldRef fr, Object value) {
        String name = fr.name();
        if (value == MapDrawing.INSTANCE) {
            return new ViewableView.Field(name, "map-drawing", null, null, null, null, null, null, null);
        }
        if (value instanceof objectview.field.LinkedTextSequence linked) {
            return ViewableView.Field.linkedText(name, linked.text(), linkParts(linked));
        }
        String media = mediaUrl(owner, name, value);
        if (media != null) return ViewableView.Field.image(name, media);
        if (fr.link() && value instanceof String s && !s.isBlank()) {
            return linkField(name, s, fr.linkText());
        }
        if (value instanceof String s && isHttp(s)) {
            // https so it isn't mixed-content-blocked on an https page.
            String url = httpsUrl(s);
            return isImageKey(name)
                    ? ViewableView.Field.image(name, url)       // e.g. a sky chart
                    : linkField(name, url, name);               // e.g. a wikidata link
        }
        return ViewableView.Field.text(name, ScalarText.of(value));
    }

    /** The URL of a media value: http(s) media goes direct; a declared ImageRef or
     * local (file:/bundled) media is rendered by the server. Null for anything else. */
    private static String mediaUrl(Viewable owner, String field, Object value) {
        if (value instanceof ImageRef) {
            return imageApi(owner.typeName(), owner.getIdentifier(), field);
        }
        if (value instanceof objectview.media.MediaValue m
                && m.mediaUrl() != null && !m.mediaUrl().isBlank()) {
            return isHttp(m.mediaUrl()) ? httpsUrl(m.mediaUrl())
                    : imageApi(owner.typeName(), owner.getIdentifier(), field);
        }
        return null;
    }

    /** A collection of images (e.g. flag versions): one URL per media member, indexed
     * by position; empty when the collection holds anything else. */
    private static List<String> images(Viewable owner, String name, Collection<?> items) {
        List<String> urls = new ArrayList<>();
        int idx = 0;
        for (Object item : items) {
            if (item instanceof objectview.media.MediaValue m
                    && m.mediaUrl() != null && !m.mediaUrl().isBlank()
                    && isHttp(m.mediaUrl())) {
                urls.add(httpsUrl(m.mediaUrl()));        // browser-fetchable directly
            } else if (item instanceof ImageRef
                    || (item instanceof objectview.media.MediaValue m2
                            && m2.mediaUrl() != null && !m2.mediaUrl().isBlank())) {
                urls.add(imageApi(owner.typeName(), owner.getIdentifier(), name)
                        + "/" + idx);                    // server-rendered (file:/bundled)
            } else {
                return List.of();
            }
            idx++;
        }
        return urls;
    }

    private static boolean isImageKey(String name) {
        String n = name.toLowerCase();
        return n.contains("chart") || n.contains("image") || n.contains("img")
                || n.contains("photo") || n.contains("logo") || n.contains("portrait")
                || n.contains("flag");
    }

    private static boolean isHttp(String s) {
        return s.startsWith("http://") || s.startsWith("https://");
    }

    // Upgrade http→https so an image/link isn't mixed-content-blocked when the
    // page itself is served over https.
    private static String httpsUrl(String s) {
        return s != null && s.startsWith("http://") ? "https://" + s.substring(7) : s;
    }

    private static ViewableView.Field linkField(String name, String rawValue, String annotationText) {
        String label = null;
        String url = rawValue;

        int bar = rawValue.indexOf('|');
        if (bar > 0 && bar < rawValue.length() - 1) {
            label = rawValue.substring(0, bar).trim();
            url = rawValue.substring(bar + 1).trim();
        }

        if (annotationText != null && !annotationText.isBlank()) {
            label = annotationText.trim();
        }

        return ViewableView.Field.link(name, label == null ? url : label, url);
    }

    /** A small render URL for {@code q}'s first media field (e.g. a Laureate's portrait),
     *  so a chip / list item can show an avatar — null if it has none. Http media goes
     *  direct; local (file:/bundled) media routes through the server render endpoint. */
    public static String thumbUrl(Viewable q) {
        return thumbUrl(q, FieldSet.of(q), q.typeName());
    }

    private static String thumbUrl(Viewable q, FieldSet fs, String logicalType) {
        for (objectview.field.FieldRef fr : fs.fields()) {
            Object v = fs.read(fr.name());
            if (v instanceof objectview.media.MediaValue m
                    && m.mediaUrl() != null && !m.mediaUrl().isBlank()) {
                return isHttp(m.mediaUrl())
                        ? httpsUrl(m.mediaUrl())
                        : imageApi(logicalType, q.getIdentifier(), fr.name());
            }
            if (v instanceof objectview.media.ImageRef) {
                return imageApi(logicalType, q.getIdentifier(), fr.name());
            }
        }
        return null;
    }

    private static String imageApi(String type, String id, String field) {
        return IMAGE_PATH + enc(type) + "/" + enc(id) + "/" + enc(field);
    }

    /** A value object either by its Java type (hand-written domain) or by the runtime
     *  flag carried on a snapshot-loaded {@link WikidataDynamicObject}. */
    private static boolean isValueObject(Viewable q) {
        return q instanceof domain.runtime.ValueObject
                || (q instanceof domain.runtime.WikidataDynamicObject w
                        && w.isValueObject());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
