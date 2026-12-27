package domain.datasource.worldportindex;

import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationSource;
import domain.provenance.InstanceSources;
import domain.runtime.WikidataDynamicObject;
import objectview.utils.UrlOpener;
import wikidata.WikidataBinding;
import wikidata.WikidataIds;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Nominates Wikidata port identities from a configured World Port Index archive. */
public final class WorldPortIndexDatasourceProvider implements DatasourceProvider {
    public static final String ID = "world-port-index";
    public static final String POPULATION = "portPopulation";
    private static final String WPI_ID = "P7625";

    @FunctionalInterface
    interface Archive {
        InputStream open(URI uri) throws Exception;
    }

    private static final DatasourceInstanceField ORIGIN = new DatasourceInstanceField() {
        @Override public String name() { return "worldPortIndexSources"; }
        @Override public String label() { return "World Port Index sources"; }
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
    @Override public String displayName() { return "World Port Index"; }
    @Override public List<? extends DatasourceOperation> operations() { return List.of(new PortPopulation()); }
    @Override public List<DatasourceInstanceField> declaredInstanceFields() { return List.of(ORIGIN); }
    @Override public List<DatasourceInstanceField> instanceFields(SourceBinding binding) {
        return List.of(ORIGIN);
    }

    private static final class PortPopulation implements AcquiringClassPopulationOperation {
        private static final ParameterDescriptor ARCHIVE = new ParameterDescriptor(
                "archive", "World Port Index archive", ParameterDescriptor.Kind.TEXT, true, "", List.of(),
                "HTTPS URL of a dated archive containing NGA's UpdatedPub150.csv export.");
        private static final ParameterDescriptor SIZE = new ParameterDescriptor(
                "size", "Harbour size", ParameterDescriptor.Kind.CHOICE, true, "",
                List.of("Large", "Medium", "Small", "Very Small"), "Keep rows of the selected size in the index.");
        private static final ParameterDescriptor EXCLUDED_USES = new ParameterDescriptor(
                "excludedUses", "Excluded harbour uses", ParameterDescriptor.Kind.TEXT, false, "", List.of(),
                "Comma-separated World Port Index uses to skip, such as Military and Ferry.");
        private static final ParameterDescriptor TYPES = ParameterDescriptor.reference("types",
                "Wikidata port types", true, "",
                "Keep a unique Wikidata match only if it has at least one of these direct instance-of types.",
                new SourceReferenceSchema(EntityRef.WIKIDATA, SourceReferenceSchema.Kind.ENTITY, true));

        @Override public String id() { return POPULATION; }
        @Override public String displayName() { return "Read ports from the World Port Index"; }
        @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
        @Override public List<ParameterDescriptor> parameters() { return List.of(ARCHIVE, SIZE, EXCLUDED_USES, TYPES); }
        @Override public SourceValueSchema outputSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
        }
        @Override public Optional<MethodDeclaration> methodDeclaration() {
            return Optional.of(new MethodDeclaration(id(), SourceBindingSlot.CLASS_POPULATION,
                    List.of(MethodArgument.parameter("Text", ARCHIVE.key(), ARCHIVE),
                            MethodArgument.parameter("Text", SIZE.key(), SIZE),
                            MethodArgument.parameter("Text", EXCLUDED_USES.key(), EXCLUDED_USES),
                            MethodArgument.parameter("List<Item>", TYPES.key(), TYPES))));
        }
        @Override public String contributionInput(SourceBinding binding) {
            return binding.recipe().parameter(SIZE.key());
        }

        @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
            URI uri = URI.create(recipe.parameter(ARCHIVE.key()));
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                throw new IllegalArgumentException("Choose an HTTPS URL for the World Port Index archive.");
            }
            String size = recipe.parameter(SIZE.key());
            if (!SIZE.options().contains(size)) throw new IllegalArgumentException("Choose a harbour size.");
            var excludedUses = Arrays.stream(recipe.parameter(EXCLUDED_USES.key()).split(","))
                    .map(value -> value.strip().toLowerCase(Locale.ROOT)).filter(value -> !value.isEmpty())
                    .collect(Collectors.toSet());
            var types = Arrays.stream(recipe.parameter(TYPES.key()).split("[,\\s]+"))
                    .map(value -> value.toUpperCase(Locale.ROOT)).collect(Collectors.toSet());
            if (types.isEmpty() || types.stream().anyMatch(type -> !WikidataIds.isQid(type))) {
                throw new IllegalArgumentException("Choose at least one valid Wikidata port type.");
            }
            return new PopulationAcquisition(EntityRef.WIKIDATA, "World Port Index ports", new Query<>() {
                @Override public String purpose() { return "Read " + size.toLowerCase(Locale.ROOT) + " World Port Index ports"; }
                @Override public String skeleton() { return uri.toString(); }
                @Override public Map<String, String> parameters() { return recipe.parameters(); }
                @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }

                @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                    Archive archive = context.optional(Archive.class);
                    var catalogue = context.step(purpose(), "World Port Index", skeleton(), parameters(),
                            log -> PortIndexCatalogue.read(archive == null
                                    ? UrlOpener.open(uri.toURL()) : archive.open(uri)));
                    context.cancellation().throwIfCancelled();
                    var selected = catalogue.stream().filter(port -> size.equals(port.size()))
                            .filter(port -> !excludedUses.contains(port.use().toLowerCase(Locale.ROOT)))
                            .toList();
                    if (selected.isEmpty()) return new AcquiredPopulation(List.of(), List.of());

                    var rows = matchQuery(context, selected);
                    return resolve(uri, catalogue, selected, rows, types);
                }
            });
        }
    }

    private static List<WikidataBinding> matchQuery(QueryContext context, List<PortIndexCatalogue.Port> selected)
            throws Exception {
        var ids = selected.stream().map(PortIndexCatalogue.Port::number).distinct().toList();
        var rows = new ArrayList<WikidataBinding>();
        final int batchSize = 200;
        for (int first = 0; first < ids.size(); first += batchSize) {
            var batch = ids.subList(first, Math.min(first + batchSize, ids.size()));
            var query = new WikidataQueryBuilder().select("number", "item", "type", "otherNumber")
                    .valuesRaw("number", batch.stream().map(id -> "\"" + id + "\"").toList())
                    .optional("""
                            ?item wdt:%1$s ?number, ?otherNumber .
                            OPTIONAL { ?item wdt:P31 ?type . }
                            """.formatted(WPI_ID))
                    .build();
            context.cancellation().throwIfCancelled();
            rows.addAll(context.step("Match " + batch.size() + " World Port Index numbers in Wikidata",
                    "SPARQL", query, Map.of(), log -> {
                        var answer = WikidataAccess.sparql(context, Datasource.WIKIDATA).query(query);
                        var covered = answer.stream().map(row -> row.value("number")).collect(Collectors.toSet());
                        if (!covered.containsAll(batch)) {
                            throw new IOException("Incomplete Wikidata answer for World Port Index numbers: "
                                    + String.join(", ", batch.stream().filter(id -> !covered.contains(id)).toList()));
                        }
                        return answer;
                    }));
        }
        context.cancellation().throwIfCancelled();
        return rows;
    }

    private static AcquiredPopulation resolve(URI archive, List<PortIndexCatalogue.Port> catalogue,
            List<PortIndexCatalogue.Port> selected, List<WikidataBinding> rows, Set<String> allowedTypes) {
        var catalogueCounts = catalogue.stream().collect(Collectors.groupingBy(
                PortIndexCatalogue.Port::number, Collectors.counting()));
        var candidates = new HashMap<String, Set<String>>();
        var numbersByItem = new HashMap<String, Set<String>>();
        var portItems = new LinkedHashSet<String>();
        for (var row : rows) {
            String item = row.qid("item");
            String number = row.value("number");
            if (!WikidataIds.isQid(item) || !catalogueCounts.containsKey(number)) continue;
            candidates.computeIfAbsent(number, ignored -> new LinkedHashSet<>()).add(item);
            String linkedNumber = row.value("otherNumber");
            if (catalogueCounts.containsKey(linkedNumber)) {
                numbersByItem.computeIfAbsent(item, ignored -> new LinkedHashSet<>()).add(linkedNumber);
            }
            String type = row.qid("type");
            if (type != null && allowedTypes.contains(type)) portItems.add(item);
        }

        var members = new LinkedHashMap<EntityRef, List<PopulationSource>>();
        var review = new ArrayList<String>();
        for (var port : selected) {
            var matches = candidates.getOrDefault(port.number(), Set.of());
            String reason = reviewReason(port, catalogueCounts.get(port.number()), matches, numbersByItem, portItems);
            if (reason != null) {
                review.add(port.caption() + ": " + reason);
                continue;
            }
            var identity = EntityRef.wikidata(matches.iterator().next());
            members.put(identity, List.of(new PopulationSource(ID, port.number(),
                    port.caption() + " · World Port Index", archive.toString())));
        }
        return new AcquiredPopulation(List.copyOf(members.keySet()), review, members);
    }

    private static String reviewReason(PortIndexCatalogue.Port port, long rowCount, Set<String> matches,
            Map<String, Set<String>> numbersByItem, Set<String> portItems) {
        if (rowCount > 1) return "this index number occurs on " + rowCount + " catalogue rows";
        if (matches.isEmpty()) return "no Wikidata item has this index number";
        if (matches.size() > 1) {
            return "multiple Wikidata items have this index number (" + String.join(", ", matches) + ")";
        }
        String item = matches.iterator().next();
        var numbers = numbersByItem.getOrDefault(item, Set.of());
        if (numbers.size() > 1) {
            return item + " also identifies other catalogue rows (" + String.join(", ", numbers) + ")";
        }
        if (!portItems.contains(item)) return item + " has none of the configured Wikidata port types";
        return null;
    }
}
