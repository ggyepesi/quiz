package domain.datasource.wikidata;

import batch.BatchCheckpointStore;
import batch.BatchExecutor;
import batch.BatchPolicy;
import batch.WorkUnit;
import batch.WorkDescriptor;
import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceReferenceSchema;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.datasource.api.acquisition.AcquiredPopulation;
import domain.datasource.api.acquisition.AcquiringClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationAcquisition;
import domain.datasource.api.acquisition.PopulationSource;
import domain.runtime.MemberBatchQueryUnit;
import domain.runtime.GenerationLog;
import wikidata.WikidataBatchFailureClassifier;
import wikidata.WikidataBinding;
import wikidata.WikidataIds;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import wikidata.api.WikidataApiClient;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The creators of works held in a configurable set of collections. */
final class CollectionHoldingsPopulation implements AcquiringClassPopulationOperation {
    static final String ID = "collection-holdings";
    private static final int COLLECTION_BATCH_SIZE = 6;
    private static final ParameterDescriptor WORK_TYPES = items("workTypes", "Work types", "Q3305213",
            "Direct Wikidata types of the works to count.");
    private static final ParameterDescriptor CREATOR = property("creatorProperty", "Creator property", "P170",
            "The Wikidata property linking a work to its creator.");
    private static final ParameterDescriptor COLLECTION = property("collectionProperty", "Collection property", "P195",
            "The Wikidata property linking a work to its collection.");
    private static final ParameterDescriptor COLLECTIONS = items("collections", "Collections", "",
            "Only works held in these collections count.");
    private static final ParameterDescriptor MINIMUM = new ParameterDescriptor("minimumCollections",
            "Minimum distinct collections", ParameterDescriptor.Kind.TEXT, true, "2", List.of(),
            "Each creator must have at least one work in this many different selected collections.");

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Creators held by chosen collections"; }
    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }
    @Override public List<ParameterDescriptor> parameters() {
        return List.of(WORK_TYPES, CREATOR, COLLECTION, COLLECTIONS, MINIMUM);
    }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    static ParameterDescriptor items(String key, String label, String defaultValue, String explanation) {
        return ParameterDescriptor.reference(key, label, true, defaultValue, explanation,
                new SourceReferenceSchema(EntityRef.WIKIDATA, SourceReferenceSchema.Kind.ENTITY, true));
    }

    static ParameterDescriptor property(String key, String label, String defaultValue, String explanation) {
        return ParameterDescriptor.reference(key, label, true, defaultValue, explanation,
                new SourceReferenceSchema(EntityRef.WIKIDATA, SourceReferenceSchema.Kind.PROPERTY, false));
    }

    @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
        var workTypes = workTypes(recipe);
        var collections = qids(COLLECTIONS, recipe);
        String creatorProperty = pid(CREATOR, recipe);
        String collectionProperty = collectionProperty(recipe);
        int minimum;
        try {
            minimum = Integer.parseInt(MINIMUM.effectiveValue(recipe.parameter(MINIMUM.key())));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Minimum distinct collections must be a positive whole number.");
        }
        if (minimum < 1 || minimum > collections.size()) {
            throw new IllegalArgumentException("Choose a minimum between 1 and the number of selected collections.");
        }
        return new PopulationAcquisition(EntityRef.WIKIDATA, displayName(), new Query<>() {
            @Override public String purpose() {
                return "Find creators represented in at least " + minimum + " of " + collections.size() + " collections";
            }
            @Override public String skeleton() {
                return WikidataQueryBuilder.creatorsInCollections(collections.subList(0,
                        Math.min(collections.size(), COLLECTION_BATCH_SIZE)), workTypes, creatorProperty, collectionProperty);
            }
            @Override public Map<String, String> parameters() { return recipe.parameters(); }
            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }
            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                return context.step(purpose(), "Wikidata", "", parameters(), step -> {
                    var log = StepGenerationLog.of(context, step);
                    var counts = new LinkedHashMap<String, Map<String, Long>>();
                    readBatches(context, log, collections,
                            ids -> WikidataQueryBuilder.creatorsInCollections(ids, workTypes,
                                    creatorProperty, collectionProperty), rows -> {
                        for (var row : rows) {
                            String creator = row.qid("creator");
                            String collection = row.qid("collection");
                            if (!WikidataIds.isQid(creator) || !collections.contains(collection)) continue;
                            long count = Long.parseLong(row.value("works"));
                            if (count > 0) counts.computeIfAbsent(creator, ignored -> new LinkedHashMap<>())
                                    .merge(collection, count, Math::max);
                        }
                    });
                    var labels = counts.isEmpty() ? Map.<String, WikidataApiClient.ApiEntity>of()
                            : collectionLabels(WikidataAccess.of(context).api(), collections, log);
                    var sources = new LinkedHashMap<EntityRef, List<PopulationSource>>();
                    counts.entrySet().stream().filter(entry -> entry.getValue().size() >= minimum)
                            .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                                sources.put(EntityRef.wikidata(entry.getKey()), evidence(entry.getValue(), labels));
                            });
                    step.summary(sources.size() + " creators qualify.");
                    return new AcquiredPopulation(List.copyOf(sources.keySet()), List.of(), sources);
                });
            }
        });
    }

    static void readBatches(QueryContext context, GenerationLog log, List<String> collections,
            java.util.function.Function<List<String>, String> query,
            java.util.function.Consumer<List<WikidataBinding>> read) throws Exception {
        var client = WikidataAccess.sparql(context, Datasource.WIKIDATA);
        var work = new ArrayList<WorkUnit<List<WikidataBinding>>>();
        for (int first = 0; first < collections.size(); first += COLLECTION_BATCH_SIZE) {
            var batch = collections.subList(first, Math.min(first + COLLECTION_BATCH_SIZE, collections.size()));
            work.add(new MemberBatchQueryUnit("wikidata.collectionHoldings", "Read works in collections",
                    batch, query, client, Map.of()));
        }
        var executor = new BatchExecutor<List<WikidataBinding>>(BatchPolicy.defaults(),
                log.batchProgress(), WikidataBatchFailureClassifier.INSTANCE,
                context.cancellation(), BatchCheckpointStore.NONE, 2);
        List<WorkDescriptor> failed;
        try {
            failed = executor.runBestEffort(work, (descriptor, rows) -> read.accept(rows));
        } catch (BatchExecutor.BatchFailedException error) {
            throw new PopulationAcquisition.Incomplete(error.getMessage(), error);
        }
        if (!failed.isEmpty()) {
            throw new PopulationAcquisition.Incomplete("Could not read holdings for collections "
                    + String.join(", ", failed.stream()
                            .map(unit -> unit.parameters().get(MemberBatchQueryUnit.P_MEMBERS)).toList()) + ".");
        }
    }

    static List<PopulationSource> evidence(Map<String, Long> counts, Map<String, WikidataApiClient.ApiEntity> labels) {
        return counts.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(holding -> {
            String qid = holding.getKey();
            String label = CollectionCandidateDiscovery.label(qid, labels.get(qid));
            return new PopulationSource(ID, qid, label + " · " + holding.getValue()
                    + (holding.getValue() == 1 ? " work" : " works"), "https://www.wikidata.org/wiki/" + qid);
        }).toList();
    }

    static List<ParameterDescriptor> workParameters() {
        return List.of(WORK_TYPES, CREATOR, COLLECTION);
    }

    static String creatorProperty(SourceRecipe recipe) { return pid(CREATOR, recipe); }

    static List<String> workTypes(SourceRecipe recipe) { return qids(WORK_TYPES, recipe); }

    static String collectionProperty(SourceRecipe recipe) { return pid(COLLECTION, recipe); }

    static Map<String, WikidataApiClient.ApiEntity> collectionLabels(WikidataApiClient api,
            List<String> collections, GenerationLog log) throws Exception {
        if (api == null) return Map.of();
        try {
            return api.getEntities(collections, List.of());
        } catch (BatchExecutor.BatchFailedException unavailable) {
            log.message("Collection names unavailable. Holding evidence uses Wikidata IDs.\n");
            return Map.of();
        }
    }

    static List<String> qids(ParameterDescriptor parameter, SourceRecipe recipe) {
        var ids = Arrays.stream(parameter.effectiveValue(recipe.parameter(parameter.key())).split("[,\\s]+"))
                .filter(id -> !id.isBlank()).distinct().toList();
        if ((ids.isEmpty() && parameter.required()) || ids.stream().anyMatch(id -> !WikidataIds.isQid(id))) {
            throw new IllegalArgumentException("Choose Wikidata items for " + parameter.label() + ".");
        }
        return ids;
    }

    static String pid(ParameterDescriptor parameter, SourceRecipe recipe) {
        String id = parameter.effectiveValue(recipe.parameter(parameter.key()));
        if (!WikidataIds.isPid(id)) throw new IllegalArgumentException("Choose a Wikidata " + parameter.label().toLowerCase(java.util.Locale.ROOT) + ".");
        return id;
    }
}
