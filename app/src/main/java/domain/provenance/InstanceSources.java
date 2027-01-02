package domain.provenance;

import domain.config.GeneratedProjectModel;
import domain.curation.ValueSource;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.ValueObject;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Hidden;
import objectview.annotations.HiddenByDefault;
import objectview.annotations.Inline;
import objectview.field.FieldKind;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;
import objectview.field.FieldSet;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.plan.TypeShape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The read-only ObjectView projection of instance-level provenance.
 *
 * <p>Domains, snapshot objects and generated entities present {@link #schema} and
 * {@link #fields}; every reader that stores, identifies or merges an instance reads
 * {@link #backing} / {@link #backingSchema} instead, so the Sources collection never
 * reaches a snapshot, a schema graph or an identity.</p>
 */
public final class InstanceSources {
    private InstanceSources() { }

    public static final String FIELD = "@instance-sources";
    public static final String ACCEPTED_FIELD = "acceptedSource";
    private static final String TYPE = "Instance source";
    // Sources owns its entries. Select their fields by default and use ordinary disclosure.
    private static final FieldRef COLLECTION = FieldRef.described(
            FIELD, "Sources", FieldRole.PROVENANCE, FieldKind.COLLECTION, FieldKind.REFERENCE,
            "List<Source>", true, true, TYPE,
            false, false, false, true, false, "", true);

    public static final DatasourceInstanceField STATIC_RECORD_ORIGINS = new DatasourceInstanceField() {
        @Override public String name() { return "staticRecordSources"; }
        @Override public String label() { return "Saved record sources"; }
        @Override public boolean instanceOrigin() { return true; }
        @Override public Class<Entry> referenceType() { return Entry.class; }
        @Override public SourceValueSchema valueSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, "");
        }
        @Override public Object value(Object source) {
            if (!(source instanceof WikidataDynamicObject record)) return List.of();
            return record.populationSources().stream().map(InstanceSources::population).toList();
        }
    };

    static {
        RecordTypes.declare(TYPE, TypeShape.ofClass(Entry.class).fields());
    }

    private static boolean instanceOrigin(FieldRef field) {
        return field != null && field.role() == FieldRole.PROVENANCE && originName(field.name());
    }

    private static boolean originName(String name) {
        return name != null && SourceFields.DECLARED.origins().contains(name);
    }

    /** The fields whose declarations say they are the instance's own origin: each
     *  provider's declared instance-origin fields, plus the accepted curation record this
     *  class declares itself. Field and relation evidence is never among them. */
    static Set<String> originFields() { return SourceFields.DECLARED.origins(); }

    private record SourceFields(Set<String> origins, Set<String> evidence) {
        private static final SourceFields DECLARED = load();

        private static SourceFields load() {
            var origins = new LinkedHashSet<String>();
            var evidence = new LinkedHashSet<String>();
            for (var provider : domain.datasource.Datasources.standard().providers()) {
                for (var field : provider.declaredInstanceFields()) {
                    if (field.instanceOrigin()) origins.add(field.name());
                    if (field.sourceEntryEvidence()) evidence.add(field.name());
                }
            }
            origins.add(ACCEPTED_FIELD);
            origins.add(STATIC_RECORD_ORIGINS.name());
            return new SourceFields(Set.copyOf(origins), Set.copyOf(evidence));
        }
    }

    /** Use the same visible declaration in the card and the type's configuration. */
    public static FieldSchema schema(FieldSchema backing) {
        if (backing == null || backing instanceof PresentationSchema) return backing;
        List<FieldRef> fields = backing.fields();
        List<FieldRef> presentation = project(fields);
        return presentation == fields ? backing : new PresentationSchema(backing, presentation);
    }

    public static FieldSchema backingSchema(FieldSchema schema) {
        return schema instanceof PresentationSchema presentation ? presentation.backing() : schema;
    }

    private record PresentationSchema(FieldSchema backing, List<FieldRef> fields)
            implements FieldSchema { }

    private static List<FieldRef> project(List<FieldRef> fields) {
        if (fields.stream().noneMatch(InstanceSources::shownInSources)) return fields;
        var published = new ArrayList<FieldRef>();
        boolean placed = false;
        for (var field : fields) {
            if (!shownInSources(field) && !FIELD.equals(field.name())) {
                published.add(field);
                continue;
            }
            if (!placed) {
                published.add(COLLECTION);
                placed = true;
            }
        }
        return List.copyOf(published);
    }

    private static boolean shownInSources(FieldRef field) {
        return instanceOrigin(field) || sourceEntryEvidence(field);
    }

    private static boolean sourceEntryEvidence(FieldRef field) {
        return SourceFields.DECLARED.evidence().contains(field.name());
    }

    /** Supply the same labels and configured bounds to saved and freshly mapped cards. */
    public static void prepareWikidataEvidence(List<WikidataDynamicObject> pool, GeneratedProjectModel model) {
        prepareWikidataEvidence(WikidataObjectGraph.reachable(pool), model, List.of());
    }

    public static boolean hasWikidataEvidence(WikidataDynamicObject object) {
        return !object.wikidataStatementSources().isEmpty() || !object.wikidataRelationRouteMatches().isEmpty();
    }

    public static void prepareWikidataEvidence(List<WikidataDynamicObject> reachable, GeneratedProjectModel model,
            List<? extends Viewable> mapped) {
        var labels = new LinkedHashMap<String, String>();
        var evidenceOwners = new ArrayList<WikidataDynamicObject>();
        for (var object : reachable) {
            if (hasWikidataEvidence(object)) {
                evidenceOwners.add(object);
            }
            String id = object.qid();
            String label = object.getDisplayName();
            if (!id.isBlank() && label != null && !label.isBlank() && !id.equals(label)) {
                labels.putIfAbsent(id, label);
            }
        }
        if (evidenceOwners.isEmpty()) return;

        var populations = new LinkedHashMap<RouteField, String>();
        if (model != null) {
            for (var owner : model.classes()) {
                for (var field : owner.effectiveFields(model)) {
                    if (field.linkPopulationBound() != null) {
                        populations.put(new RouteField(owner.className(), field.name()),
                                field.linkPopulationBound().selectionName());
                    }
                }
            }
        }
        var context = new EvidenceContext(Map.copyOf(labels), Map.copyOf(populations));
        for (var owner : evidenceOwners) {
            setEvidenceContext(owner, context);
        }
        for (var owner : mapped) setEvidenceContext(owner, context);
    }

    private static void setEvidenceContext(Viewable owner, EvidenceContext context) {
        if (owner.fields() instanceof Projection projection) {
            projection.evidenceContext = context;
        }
    }

    private record RouteField(String ownerClass, String field) { }

    private record EvidenceContext(Map<String, String> labels, Map<RouteField, String> populations) {
        private static final EvidenceContext EMPTY = new EvidenceContext(Map.of(), Map.of());

        private String label(String id) {
            return wikidata.WikidataIds.isPid(id) ? PropertyLabels.LABELS.get(id) : labels.get(id);
        }

        private String population(WikidataRelationRouteMatch match) {
            return populations.get(new RouteField(match.ownerClass(), match.field()));
        }
    }

    public static FieldSet fields(FieldSet backing, Supplier<Entry> accepted) {
        return fields(backing, accepted, java.util.function.UnaryOperator.identity());
    }

    /** Add view-only fields while keeping the original backing available to storage readers. */
    public static FieldSet fields(FieldSet backing, Supplier<Entry> accepted,
            java.util.function.UnaryOperator<FieldSet> viewFields) {
        return new Projection(backing, accepted, viewFields);
    }

    /** Storage and identity readers keep the original provider fields and values. */
    public static FieldSet backing(FieldSet fields) {
        return fields instanceof Projection projection ? projection.backing : fields;
    }

    public static FieldSet backing(objectview.Viewable value) {
        return backing(FieldSet.of(value));
    }

    /** The accepted record's provider, native identifier and link, without its field evidence. */
    public static Entry accepted(ValueSource value, LinkedTextSequence caption) {
        if (value == null || caption == null) return null;
        String id = value.entityId();
        if (id == null || id.isBlank()) id = value.recordUrl();
        return new Entry(value.kind(), id, caption, null);
    }

    public static Entry population(PopulationSource source) {
        String title = source.label();
        if (WikidataDatasourceProvider.ID.equals(source.provenance()) && wikidata.WikidataIds.isQid(source.id())) {
            if (wikidata.WikidataIds.isPid(title)) {
                String property = PropertyLabels.LABELS.get(title);
                if (property != null) title = property + " (" + title + ")";
            }
            title = title == null || title.isBlank() ? source.id() : source.id() + " · " + title;
        }
        return new Entry(source.provenance(), source.id(), label(title, source.url()), null,
                source.citedPassage(), List.of(), List.of());
    }

    private static Entry entry(Source source) {
        if (source instanceof WikidataSource wikidata && !wikidata.qid().isBlank()) {
            return new Entry(source.provenance(), source.id(),
                    label("Wikidata: " + wikidata.qid(), wikidata.wikidataUrl()), null);
        }
        if (source instanceof WikipediaSource article && !article.title().isBlank()) {
            return new Entry(source.provenance(), source.id(),
                    label("Wikipedia: " + article.title(), article.url()), article.retainedArticle());
        }
        return null;
    }

    private static LinkedTextSequence label(String text, String url) {
        return LinkedTextSequence.of(url == null || url.isBlank()
                ? LinkedTextSequence.text(text) : LinkedTextSequence.link(text, url));
    }

    /** The presentation of a Source, including the Wikipedia structure already retained. */
    public static final class Entry extends ViewableAdapter implements Source, ValueObject {
        @Hidden private final String kind;
        @Hidden private final String id;
        @DisplayField private final LinkedTextSequence caption;
        @Inline @HiddenByDefault private final WikipediaArticle retainedArticle;
        @objectview.annotations.Label("Cited passage") private final String citedPassage;
        @objectview.annotations.Label("Wikidata statements")
        private final List<WikidataStatementSource> wikidataStatements;
        @objectview.annotations.Label("Wikidata relation route matches")
        private final List<WikidataRelationRouteMatch> wikidataRelationRouteMatches;

        private Entry(String kind, String id, LinkedTextSequence caption, WikipediaArticle retainedArticle) {
            this(kind, id, caption, retainedArticle, null, List.of(), List.of());
        }

        private Entry(String kind, String id, LinkedTextSequence caption, WikipediaArticle retainedArticle,
                String citedPassage,
                List<WikidataStatementSource> statements, List<WikidataRelationRouteMatch> routes) {
            this.kind = kind == null ? "" : kind.strip();
            this.id = id == null ? "" : id.strip();
            this.caption = caption;
            this.retainedArticle = retainedArticle;
            this.citedPassage = citedPassage;
            this.wikidataStatements = statements;
            this.wikidataRelationRouteMatches = routes;
        }

        @Override public String provenance() { return kind; }
        @Override public String id() { return id; }
        @Override public String typeName() { return TYPE; }
        @Override public String getIdentifier() { return ""; }
        @Override public String getDisplayName() { return caption.text(); }

        private boolean sameOrigin(Entry other) {
            return kind.equals(other.kind) && id.equals(other.id) && caption.parts().equals(other.caption.parts())
                    && Objects.equals(retainedArticle, other.retainedArticle)
                    && Objects.equals(citedPassage, other.citedPassage)
                    && wikidataStatements.equals(other.wikidataStatements)
                    && wikidataRelationRouteMatches.equals(other.wikidataRelationRouteMatches);
        }
    }

    private record Key(String provider, String id, List<String> urls) { }

    private static final class Projection implements FieldSet {
        private final FieldSet backing;
        private final Supplier<Entry> accepted;
        private final java.util.function.UnaryOperator<FieldSet> viewFields;

        // ObjectView keys disclosure by collection identity. Keep the list and its
        // members until the underlying descriptors change (including retained articles).
        private List<Source> origins = List.of();
        private List<Source> visible = List.of();
        private List<WikidataStatementSource> statements = List.of();
        private List<WikidataRelationRouteMatch> routes = List.of();
        private volatile EvidenceContext evidenceContext = EvidenceContext.EMPTY;
        private EvidenceContext visibleContext = EvidenceContext.EMPTY;

        private Projection(FieldSet backing, Supplier<Entry> accepted,
                java.util.function.UnaryOperator<FieldSet> viewFields) {
            this.backing = backing;
            this.accepted = accepted;
            this.viewFields = viewFields;
        }

        @Override public List<FieldRef> fields() { return project(viewFields.apply(backing).fields()); }
        @Override public FieldRef displayField() { return backing.displayField(); }
        @Override public boolean has(String name) {
            return FIELD.equals(name)
                    ? backing.field(FIELD) != null || backing.fields().stream()
                            .anyMatch(InstanceSources::shownInSources)
                    : !isProjectedOrigin(name) && viewFields.apply(backing).has(name);
        }

        @Override public Object read(String name) {
            // Evidence paths remain addressable for stored Transform rules. Only the
            // Sources entry publishes the evidence in its card field list.
            if (!FIELD.equals(name)) return isProjectedOrigin(name) ? null : viewFields.apply(backing).read(name);
            return sources();
        }

        @Override public Object readStored(String name) {
            return backing.readStored(name);
        }

        private boolean isProjectedOrigin(String name) {
            return originName(name) && instanceOrigin(backing.field(name));
        }

        private synchronized List<Source> sources() {
            var current = new ArrayList<Source>();
            var nextStatements = new ArrayList<WikidataStatementSource>();
            var nextRoutes = new ArrayList<WikidataRelationRouteMatch>();
            for (var field : backing.fields()) {
                if (sourceEntryEvidence(field) && backing.read(field.name()) instanceof Iterable<?> values) {
                    for (Object value : values) {
                        if (value instanceof WikidataStatementSource statement) nextStatements.add(statement);
                        else if (value instanceof WikidataRelationRouteMatch route) nextRoutes.add(route);
                    }
                }
                if (!instanceOrigin(field)) continue;
                if (ACCEPTED_FIELD.equals(field.name())) {
                    addValue(current, accepted.get());
                } else {
                    Object value = backing.read(field.name());
                    if (value instanceof Iterable<?> values) {
                        values.forEach(item -> addValue(current, item));
                    } else {
                        addValue(current, value);
                    }
                }
            }
            var context = evidenceContext;
            if (sameOrigins(current) && statements.equals(nextStatements)
                    && routes.equals(nextRoutes) && visibleContext == context) return visible;

            var entries = new LinkedHashMap<Key, Entry>();
            for (Source source : current) {
                Entry row = source instanceof Entry ready ? ready : entry(source);
                if (row != null) {
                    entries.putIfAbsent(new Key(row.provenance().toLowerCase(Locale.ROOT), row.id(), row.caption.urls()),
                            row);
                }
            }
            if (!nextStatements.isEmpty() || !nextRoutes.isEmpty()) {
                var views = nextStatements.stream().map(statement -> statement.evidenceView(context::label)).toList();
                var routeViews = nextRoutes.stream()
                        .map(match -> match.evidenceView(context::label, nextStatements, context.population(match)))
                        .toList();
                var key = entries.keySet().stream().filter(origin -> WikidataDatasourceProvider.ID.equals(origin.provider()))
                        .findFirst().orElse(new Key(WikidataDatasourceProvider.ID, "", List.of()));
                var origin = entries.get(key);
                entries.put(key, origin == null
                        ? new Entry(key.provider(), "", InstanceSources.label("Wikidata", null), null, null, views, routeViews)
                        : new Entry(origin.kind, origin.id, origin.caption, origin.retainedArticle, origin.citedPassage,
                                views, routeViews));
            }
            origins = List.copyOf(current);
            statements = List.copyOf(nextStatements);
            routes = List.copyOf(nextRoutes);
            visibleContext = context;
            visible = List.copyOf(entries.values());
            return visible;
        }

        private boolean sameOrigins(List<Source> current) {
            if (current.size() != origins.size()) return false;
            for (int i = 0; i < current.size(); i++) {
                Source before = origins.get(i);
                Source after = current.get(i);
                if (before == after) continue;
                if (before instanceof Entry oldEntry && after instanceof Entry newEntry
                        && oldEntry.sameOrigin(newEntry)) continue;
                if (before instanceof WikipediaSource oldArticle && after instanceof WikipediaSource newArticle
                        && oldArticle.equals(newArticle)
                        && oldArticle.retainedArticle() == newArticle.retainedArticle()) continue;
                return false;
            }
            return true;
        }

        private static void addValue(List<Source> sources, Object value) {
            if (value instanceof Source source) sources.add(source);
        }

        @Override public void write(String name, Object value) {
            if (FIELD.equals(name)) throw new UnsupportedOperationException("Sources are read-only");
            viewFields.apply(backing).write(name, value);
        }
    }

    private static final class PropertyLabels {
        private static final Map<String, String> LABELS = load();

        private static Map<String, String> load() {
            var store = new wikidata.explore.WikidataPropertyStore();
            try {
                return store.labels();
            } catch (java.io.IOException unavailable) {
                return Map.of();
            }
        }
    }
}
