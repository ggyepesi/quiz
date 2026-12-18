package domain.datasource.glottolog;

import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationSource;
import domain.datasource.EntityRef;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthPointMap;
import domain.provenance.InstanceSources;
import domain.runtime.WikidataDynamicObject;
import wikidata.WikidataIds;
import wikidata.api.WikidataApiClient;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.CancellationToken;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A versioned language and family catalogue, with optional Wikidata identities. */
public final class GlottologDatasourceProvider implements DatasourceProvider {
    public static final String ID = "glottolog";
    static final String POPULATION = "language-catalogue";

    @FunctionalInterface
    interface Archive {
        InputStream open(URI uri) throws IOException, InterruptedException;
    }

    private static final DatasourceInstanceField ORIGIN = new DatasourceInstanceField() {
        @Override public String name() { return "glottologCatalogueSources"; }
        @Override public String label() { return "Glottolog catalogue sources"; }
        @Override public boolean instanceOrigin() { return true; }
        @Override public Class<InstanceSources.Entry> referenceType() { return InstanceSources.Entry.class; }
        @Override public SourceValueSchema valueSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, ID);
        }
        @Override public Object value(Object source) {
            if (!(source instanceof WikidataDynamicObject item)) return List.of();
            return item.populationSources().stream().filter(origin -> ID.equals(origin.provenance()))
                    .map(InstanceSources::population).toList();
        }
    };

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Glottolog"; }
    @Override public List<? extends domain.datasource.api.DatasourceOperation> operations() {
        return List.of(new CataloguePopulation());
    }
    @Override public List<DatasourceInstanceField> declaredInstanceFields() { return List.of(ORIGIN); }
    @Override public List<DatasourceInstanceField> instanceFields(SourceBinding binding) {
        return List.of(ORIGIN);
    }

    private static final class CataloguePopulation implements AcquiringClassPopulationOperation {
        @Override public String id() { return POPULATION; }
        @Override public String displayName() { return "Read the Glottolog language catalogue"; }
        @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, ID);
        }
        @Override public ContributionMethod contributionMethod() {
            return new ContributionMethod("Glottolog catalogue",
                    "Reads languages and their family tree from a pinned release, matches Wikidata identities by code,"
                            + " and supplies location maps when configured.");
        }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(parameter("release", "Glottolog release", "Version of the catalogue."),
                    parameter("archive", "Catalogue archive", "HTTPS address of the release's languoid CSV archive."),
                    parameter("languageClass", "Language class", "Class receiving language records."),
                    parameter("familyClass", "Family class", "Class receiving family records."),
                    parameter("languageParentField", "Language family field", "Collection field receiving a language's parent family."),
                    parameter("familyParentField", "Parent family field", "Collection field receiving a family's parent family."),
                    parameter("glottocodeField", "Glottocode field", "Collection field receiving the catalogue identifier."),
                    parameter("isoField", "ISO 639-3 field", "Collection field receiving the language's ISO code."),
                    optionalField("locationField", "Location image field",
                            "Image field for the language's representative point on a Natural Earth map."),
                    optionalField("mapLinkField", "Glottolog map link field",
                            "Text field linking to the language's interactive map in Glottolog."));
        }

        @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
            var settings = Settings.from(recipe);
            Query<AcquiredPopulation> query = new Query<>() {
                @Override public String purpose() { return "Read Glottolog " + settings.release(); }
                @Override public String skeleton() {
                    return "Read the catalogue and match Wikidata by Glottocode or ISO 639-3"
                            + (settings.locationField().isBlank() ? "" : "; draw the catalogue's representative points");
                }
                @Override public Map<String, String> parameters() { return recipe.parameters(); }
                @Override public int rowCount(AcquiredPopulation result) { return result.records().size(); }
                @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                    Archive archive = context.optional(Archive.class);
                    var catalogue = context.step(purpose(), "Glottolog", settings.archive().toString(), parameters(),
                            log -> GlottologCatalogue.read(archive == null
                                    ? download(settings.archive()) : archive.open(settings.archive())));
                    context.cancellation().throwIfCancelled();
                    var codes = index(context, "P1394", "Glottocode");
                    var iso = index(context, "P220", "ISO 639-3 code");
                    if (settings.locationField().isBlank() || catalogue.values().stream().noneMatch(entry ->
                            entry.language() && !entry.bookkeeping() && entry.hasLocation())) {
                        return materialize(settings, catalogue, codes, iso, null, context.cancellation());
                    }
                    var configured = context.optional(NaturalEarthData.class);
                    var data = configured == null ? NaturalEarthData.standard() : configured;
                    return context.step("Draw language location maps", "Natural Earth",
                            data.cacheFile().toString(), Map.of(), log ->
                                    materialize(settings, catalogue, codes, iso,
                                            new NaturalEarthPointMap(data.shapes()), context.cancellation()));
                }
            };
            return new PopulationAcquisition(ID, "Glottolog " + settings.release() + " language catalogue", query);
        }
    }

    private static ParameterDescriptor parameter(String key, String name, String help) {
        return new ParameterDescriptor(key, name, ParameterDescriptor.Kind.TEXT, true, "", List.of(), help);
    }

    private static ParameterDescriptor optionalField(String key, String name, String help) {
        return new ParameterDescriptor(key, name, ParameterDescriptor.Kind.TEXT, false, "", List.of(), help);
    }

    record Settings(String release, URI archive, String languageClass, String familyClass,
                    String languageParentField, String familyParentField, String glottocodeField, String isoField,
                    String locationField, String mapLinkField) {
        static Settings from(SourceRecipe recipe) {
            URI archive = URI.create(recipe.parameter("archive"));
            if (!"https".equalsIgnoreCase(archive.getScheme()) || archive.getHost() == null) {
                throw new IllegalArgumentException("Choose an HTTPS URL for the Glottolog catalogue archive.");
            }
            var settings = new Settings(recipe.parameter("release"), archive, recipe.parameter("languageClass"),
                    recipe.parameter("familyClass"), recipe.parameter("languageParentField"),
                    recipe.parameter("familyParentField"),
                    recipe.parameter("glottocodeField"), recipe.parameter("isoField"),
                    recipe.parameter("locationField"), recipe.parameter("mapLinkField"));
            if (settings.languageClass().equals(settings.familyClass())) {
                throw new IllegalArgumentException("Choose distinct language and family classes.");
            }
            return settings;
        }
    }

    private static InputStream download(URI uri) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(45))
                .header("User-Agent", WikidataApiClient.DEFAULT_USER_AGENT).GET().build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IOException("Glottolog catalogue download failed with HTTP " + response.statusCode());
            }
            return new java.io.ByteArrayInputStream(response.body());
        }
    }

    private static Map<String, Set<String>> index(QueryContext context, String property, String label) throws Exception {
        var query = new WikidataQueryBuilder().select("item", "code").truthy("item", property, "code").build();
        return context.step("Read Wikidata matches by " + label, "SPARQL", query, Map.of(), log -> {
            var matches = new HashMap<String, Set<String>>();
            for (var row : WikidataAccess.sparql(context, Datasource.WIKIDATA).query(query)) {
                String code = row.value("code");
                String id = row.qid("item");
                if (code != null && !code.isBlank() && WikidataIds.isQid(id)) {
                    matches.computeIfAbsent(code, ignored -> new LinkedHashSet<>()).add(id);
                }
            }
            if (matches.isEmpty()) throw new IOException("Wikidata returned no " + label + " mappings.");
            return matches;
        });
    }

    private static AcquiredPopulation materialize(Settings settings, Map<String, GlottologCatalogue.Entry> catalogue,
            Map<String, Set<String>> byGlottocode, Map<String, Set<String>> byIso,
            NaturalEarthPointMap maps, CancellationToken cancellation) throws IOException {
        var selected = new LinkedHashMap<String, GlottologCatalogue.Entry>();
        var parents = new HashMap<String, String>();
        for (var entry : catalogue.values()) {
            if (!entry.language() || entry.bookkeeping()) continue;
            for (var child = entry; child != null && selected.putIfAbsent(child.id(), child) == null;) {
                var parent = GlottologCatalogue.parentFamily(child, catalogue);
                if (parent != null) parents.put(child.id(), parent.id());
                child = parent;
            }
        }
        var review = new ArrayList<String>();
        var offered = new LinkedHashMap<String, Set<String>>();
        var reverse = new HashMap<String, Set<String>>();
        for (var entry : catalogue.values()) {
            var direct = byGlottocode.getOrDefault(entry.id(), Set.of());
            var iso = entry.language() ? byIso.getOrDefault(entry.iso(), Set.of()) : Set.<String>of();
            var agreement = new LinkedHashSet<>(direct);
            agreement.retainAll(iso);
            // A shared code can refer to several Wikidata items. Both codes must
            // agree on one of them before they can resolve that ambiguity.
            var candidates = agreement;
            if (agreement.size() != 1) {
                candidates = new LinkedHashSet<>(direct);
                candidates.addAll(iso);
            }
            offered.put(entry.id(), candidates);
            for (var qid : candidates) reverse.computeIfAbsent(qid, ignored -> new LinkedHashSet<>()).add(entry.id());
        }
        var identities = new LinkedHashMap<String, EntityRef>();
        for (var entry : selected.values()) {
            var candidates = offered.get(entry.id());
            String qid = candidates.size() == 1 ? candidates.iterator().next() : "";
            if (!candidates.isEmpty() && (qid.isEmpty() || reverse.get(qid).size() > 1)) {
                review.add(entry.name() + " (" + entry.id() + "): " + String.join(", ", candidates));
                qid = "";
            }
            identities.put(entry.id(), qid.isEmpty() ? new EntityRef(ID, entry.id()) : EntityRef.wikidata(qid));
        }
        var records = new ArrayList<AcquiredPopulation.Record>();
        for (var entry : selected.values()) {
            cancellation.throwIfCancelled();
            var values = new LinkedHashMap<String, Object>();
            values.put(settings.glottocodeField(), List.of(entry.id()));
            if (entry.language() && !entry.iso().isBlank()) values.put(settings.isoField(), List.of(entry.iso()));
            var parent = identities.get(parents.get(entry.id()));
            var references = Map.of(entry.language() ? settings.languageParentField() : settings.familyParentField(),
                    parent == null ? List.<EntityRef>of() : List.of(parent));
            String page = "https://glottolog.org/resource/languoid/id/" + entry.id();
            if (entry.language() && entry.hasLocation()) {
                if (maps != null) values.put(settings.locationField(), maps.image(
                        entry.name() + " · Glottolog " + settings.release() + " and Natural Earth",
                        entry.latitude(), entry.longitude()));
                if (!settings.mapLinkField().isBlank()) values.put(settings.mapLinkField(), page + ".bigmap.html");
            }
            var source = new PopulationSource(ID, settings.release() + ":" + entry.id(),
                    entry.name() + " in Glottolog " + settings.release(),
                    page);
            records.add(new AcquiredPopulation.Record(identities.get(entry.id()), entry.name(),
                    entry.language() ? settings.languageClass() : settings.familyClass(),
                    values, references, List.of(source)));
        }
        return new AcquiredPopulation(List.of(), review, Map.of(), records);
    }
}
