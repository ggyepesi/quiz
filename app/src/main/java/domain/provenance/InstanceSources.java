package domain.provenance;

import domain.curation.ValueSource;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.evidence.WikipediaArticle;
import domain.runtime.ValueObject;
import domain.runtime.WikidataDynamicObject;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Hidden;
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
import java.util.List;
import java.util.Locale;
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
    private static final FieldRef COLLECTION = FieldRef.described(
            FIELD, "Sources", FieldRole.PROVENANCE, FieldKind.COLLECTION, FieldKind.REFERENCE,
            "List<Source>", true, true, TYPE,
            false, false, false, false, "", true);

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
        return name != null && Origins.NAMES.contains(name);
    }

    /** The fields whose declarations say they are the instance's own origin: each
     *  provider's declared instance-origin fields, plus the accepted curation record this
     *  class declares itself. Field and relation evidence is never among them. */
    static java.util.Set<String> originFields() { return Origins.NAMES; }

    private static final class Origins {
        private static final java.util.Set<String> NAMES = names();

        private static java.util.Set<String> names() {
            var names = new java.util.LinkedHashSet<String>();
            for (var provider : domain.datasource.Datasources.standard().providers()) {
                for (var field : provider.declaredInstanceFields()) {
                    if (field.instanceOrigin()) names.add(field.name());
                }
            }
            names.add(ACCEPTED_FIELD);
            names.add(STATIC_RECORD_ORIGINS.name());
            return java.util.Set.copyOf(names);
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
        if (fields.stream().noneMatch(InstanceSources::instanceOrigin)) return fields;
        var published = new ArrayList<FieldRef>();
        boolean placed = false;
        for (var field : fields) {
            if (!instanceOrigin(field) && !FIELD.equals(field.name())) {
                published.add(field);
            } else if (!placed) {
                published.add(COLLECTION);
                placed = true;
            }
        }
        return List.copyOf(published);
    }

    public static FieldSet fields(FieldSet backing, Supplier<Entry> accepted) {
        return new Projection(backing, accepted);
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
        return new Entry(source.provenance(), source.id(), label(source.label(), source.url()), null);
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
        @Inline private final WikipediaArticle retainedArticle;

        private Entry(String kind, String id, LinkedTextSequence caption, WikipediaArticle retainedArticle) {
            this.kind = kind == null ? "" : kind.strip();
            this.id = id == null ? "" : id.strip();
            this.caption = caption;
            this.retainedArticle = retainedArticle;
        }

        @Override public String provenance() { return kind; }
        @Override public String id() { return id; }
        @Override public String typeName() { return TYPE; }
        @Override public String getIdentifier() { return ""; }
        @Override public String getDisplayName() { return caption.text(); }
    }

    private record Key(String provider, String id) { }

    private static final class Projection implements FieldSet {
        private final FieldSet backing;
        private final Supplier<Entry> accepted;

        // ObjectView keys disclosure by collection identity. Keep the list and its
        // members until the underlying descriptors change (including retained articles).
        private List<Source> origins = List.of();
        private List<Source> visible = List.of();

        private Projection(FieldSet backing, Supplier<Entry> accepted) {
            this.backing = backing;
            this.accepted = accepted;
        }

        @Override public List<FieldRef> fields() { return project(backing.fields()); }
        @Override public FieldRef displayField() { return backing.displayField(); }
        @Override public boolean has(String name) {
            return FIELD.equals(name)
                    ? backing.field(FIELD) != null || backing.fields().stream().anyMatch(InstanceSources::instanceOrigin)
                    : !isProjectedOrigin(name) && backing.has(name);
        }

        @Override public Object read(String name) {
            if (!FIELD.equals(name)) return isProjectedOrigin(name) ? null : backing.read(name);
            return sources();
        }

        private boolean isProjectedOrigin(String name) {
            return originName(name) && instanceOrigin(backing.field(name));
        }

        private synchronized List<Source> sources() {
            var current = new ArrayList<Source>();
            for (var field : backing.fields()) {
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
            if (sameOrigins(current)) return visible;

            var entries = new LinkedHashMap<Key, Source>();
            for (Source source : current) {
                Entry row = source instanceof Entry ready ? ready : entry(source);
                if (row != null) {
                    entries.putIfAbsent(new Key(row.provenance().toLowerCase(Locale.ROOT), row.id()), row);
                }
            }
            origins = List.copyOf(current);
            visible = List.copyOf(entries.values());
            return visible;
        }

        private boolean sameOrigins(List<Source> current) {
            if (current.size() != origins.size()) return false;
            for (int i = 0; i < current.size(); i++) {
                Source before = origins.get(i);
                Source after = current.get(i);
                if (before == after) continue;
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
            backing.write(name, value);
        }
    }
}
