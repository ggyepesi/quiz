package domain.datasource.wikidata;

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
import wikidata.WikidataBinding;
import wikidata.WikidataIds;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static domain.datasource.wikidata.CollectionHoldingsPopulation.items;
import static domain.datasource.wikidata.CollectionHoldingsPopulation.pid;
import static domain.datasource.wikidata.CollectionHoldingsPopulation.property;
import static domain.datasource.wikidata.CollectionHoldingsPopulation.qids;

/** Ranks eligible creators by distinct collection works and Wikidata sitelinks. */
public final class RankedCollectionPopulation implements AcquiringClassPopulationOperation {
    public static final String ID = "collection-works-and-sitelinks";
    private static final long RANK_OFFSET = 60;
    private static final String USE_SELECTED_COLLECTIONS = "Use selected collections";
    private static final ParameterDescriptor COLLECTION_SOURCE = new ParameterDescriptor(
            "collectionSource", "Collection source", ParameterDescriptor.Kind.CHOICE, true, "",
            List.of(CollectionWorkRanking.TITLE, USE_SELECTED_COLLECTIONS),
            "Choose how to supply collections for the work count.");
    private static final ParameterDescriptor MAXIMUM_COLLECTIONS = new ParameterDescriptor(
            "maximumCollections", "Maximum collections", ParameterDescriptor.Kind.INTEGER, false, "", List.of(),
            "Use with Rank collections by work count. The ranking uses the configured work types and collection property.");
    private static final ParameterDescriptor COLLECTIONS = optionalItems("collections", "Collections",
            "Enter Wikidata IDs when you choose Use selected collections.");
    private static final ParameterDescriptor MEMBER_PROPERTY = property("memberProperty", "Creator membership property",
            "", "The Wikidata property that qualifies candidates for this class.");
    private static final ParameterDescriptor MEMBER_VALUES = items("memberValues", "Creator membership values",
            "", "Eligible creators have at least one of these values for the membership property.");
    private static final ParameterDescriptor MEMBER_TYPES = optionalItems("memberTypes", "Creator types",
            "When specified, creators must be a direct instance of one of these types.");
    private static final ParameterDescriptor EXCLUDED_MEMBERS = optionalItems("excludedMembers", "Excluded creators",
            "These Wikidata entities are outside the ranked population.");
    private static final ParameterDescriptor LIMIT = new ParameterDescriptor("limit", "Population limit",
            ParameterDescriptor.Kind.INTEGER, true, "", List.of(),
            "Total including approved members. The remaining places use equal work and sitelink rank credit, 1/(60 + rank).");

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Creators ranked by collection works and sitelinks"; }
    @Override public BindingScope scope() { return BindingScope.CLASS_POPULATION; }

    @Override public String summary(domain.datasource.api.SourceBinding binding) {
        try {
            var recipe = binding.recipe();
            return displayName() + " · " + collectionScope(recipe)
                    + " · up to " + limit(recipe) + " including approved members";
        } catch (IllegalArgumentException incomplete) {
            return displayName();
        }
    }
    @Override public boolean suppliesAdditionalCandidates() { return false; }
    @Override public SourceValueSchema outputSchema() {
        return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, EntityRef.WIKIDATA);
    }

    @Override public List<ParameterDescriptor> parameters() {
        var parameters = new ArrayList<>(CollectionHoldingsPopulation.workParameters());
        parameters.addAll(List.of(COLLECTION_SOURCE, MAXIMUM_COLLECTIONS, COLLECTIONS,
                MEMBER_PROPERTY, MEMBER_VALUES, MEMBER_TYPES, EXCLUDED_MEMBERS, LIMIT));
        return List.copyOf(parameters);
    }

    private static ParameterDescriptor optionalItems(String key, String label, String help) {
        return ParameterDescriptor.reference(key, label, false, "", help,
                new SourceReferenceSchema(EntityRef.WIKIDATA, SourceReferenceSchema.Kind.ENTITY, true));
    }

    @Override public PopulationAcquisition acquisition(SourceRecipe recipe) {
        var workTypes = CollectionHoldingsPopulation.workTypes(recipe);
        var collectionProperty = CollectionHoldingsPopulation.collectionProperty(recipe);
        var creatorProperty = CollectionHoldingsPopulation.creatorProperty(recipe);
        String collectionScope = collectionScope(recipe);
        var selectedCollections = qids(COLLECTIONS, recipe);
        var collectionRanking = ranksCollections(recipe)
                ? new CollectionWorkRanking(workTypes, collectionProperty, maximumCollections(recipe)) : null;
        var membershipProperty = pid(MEMBER_PROPERTY, recipe);
        var memberValues = qids(MEMBER_VALUES, recipe);
        var memberTypes = qids(MEMBER_TYPES, recipe);
        var exclusions = qids(EXCLUDED_MEMBERS, recipe);
        int limit = limit(recipe);
        return new PopulationAcquisition(EntityRef.WIKIDATA, displayName(), new Query<>() {
            @Override public String purpose() {
                return "Rank creators · " + collectionScope + " · up to " + limit;
            }
            @Override public String skeleton() {
                return WikidataQueryBuilder.creatorSitelinks(membershipProperty, memberValues, memberTypes, exclusions);
            }
            @Override public Map<String, String> parameters() { return recipe.parameters(); }
            @Override public int rowCount(AcquiredPopulation result) { return result.members().size(); }

            @Override public AcquiredPopulation execute(QueryContext context) throws Exception {
                var required = context.optional(PopulationAcquisition.RequiredMembers.class);
                var admitted = required == null ? List.<String>of() : required.identities();
                if (new HashSet<>(admitted).size() > limit) {
                    throw new PopulationAcquisition.Incomplete("The " + admitted.size()
                            + " approved members exceed the population limit of " + limit + ".");
                }
                return context.step(purpose(), "Wikidata", "", Map.of(), step -> {
                    var log = StepGenerationLog.of(context, step);
                    var collections = collectionRanking == null ? selectedCollections
                            : readRankedCollectionIds(context, collectionRanking);
                    var sitelinks = readCandidateCounts(context, skeleton());
                    var works = new HashMap<String, Set<String>>();
                    var byCollection = new HashMap<String, Map<String, Long>>();
                    CollectionHoldingsPopulation.readBatches(context, log, collections,
                            ids -> WikidataQueryBuilder.collectionWorkIdentities(ids, workTypes,
                                    creatorProperty, collectionProperty),
                            rows -> retainHoldings(rows, sitelinks.keySet(), works, byCollection));

                    var workCounts = new HashMap<String, Integer>();
                    works.forEach((qid, ids) -> workCounts.put(qid, ids.size()));
                    var picked = select(workCounts, sitelinks, admitted, limit);
                    var labels = CollectionHoldingsPopulation.collectionLabels(
                            WikidataAccess.of(context).api(), collections, log);
                    var sources = new LinkedHashMap<EntityRef, List<PopulationSource>>();
                    var members = picked.members().stream().map(EntityRef::wikidata).toList();
                    for (var member : members) {
                        var holdings = byCollection.get(member.id());
                        if (holdings != null) sources.put(member, CollectionHoldingsPopulation.evidence(holdings, labels));
                    }
                    step.summary(members.size() + " creators selected · " + admitted.stream().distinct().count()
                            + " approved · " + picked.approvedBelowCutoff() + " admitted below the combined cutoff.");
                    return new AcquiredPopulation(members, List.of(), sources);
                });
            }
        }, limit);
    }

    private static boolean ranksCollections(SourceRecipe recipe) {
        return CollectionWorkRanking.TITLE.equals(recipe.parameter(COLLECTION_SOURCE.key()));
    }

    private static String collectionScope(SourceRecipe recipe) {
        if (ranksCollections(recipe)) {
            if (!recipe.parameter(COLLECTIONS.key()).isBlank()) {
                throw new IllegalArgumentException("Clear Collections to rank collections by work count.");
            }
            return "top " + maximumCollections(recipe) + " collections by work count";
        }
        if (!USE_SELECTED_COLLECTIONS.equals(recipe.parameter(COLLECTION_SOURCE.key()))) {
            throw new IllegalArgumentException("Choose a collection source.");
        }
        if (!recipe.parameter(MAXIMUM_COLLECTIONS.key()).isBlank()) {
            throw new IllegalArgumentException("Clear Maximum collections to use selected collections.");
        }
        var selected = qids(COLLECTIONS, recipe);
        if (selected.isEmpty()) throw new IllegalArgumentException("Choose Wikidata items for Collections.");
        return selected.size() + " selected collections";
    }

    private static int maximumCollections(SourceRecipe recipe) {
        try {
            return CollectionWorkRanking.requireLimit(Integer.parseInt(recipe.parameter(MAXIMUM_COLLECTIONS.key())));
        } catch (NumberFormatException invalid) {
            throw CollectionWorkRanking.invalidLimit();
        }
    }

    private static List<String> readRankedCollectionIds(QueryContext context, CollectionWorkRanking ranking)
            throws Exception {
        try {
            return ranking.execute(context).stream().map(CollectionWorkRanking.CollectionCount::qid).toList();
        } catch (InterruptedException | java.util.concurrent.CancellationException stopped) {
            throw stopped;
        } catch (Exception unavailable) {
            throw new PopulationAcquisition.Incomplete("Could not rank collections by work count: "
                    + unavailable.getMessage(), unavailable);
        }
    }

    private static int limit(SourceRecipe recipe) {
        try {
            int value = Integer.parseInt(recipe.parameter(LIMIT.key()));
            if (value > 0) return value;
        } catch (NumberFormatException invalid) {
            // The same editor message also covers an empty or negative limit.
        }
        throw new IllegalArgumentException("The population limit must be a positive whole number.");
    }

    private static Map<String, Integer> readCandidateCounts(QueryContext context, String sparql) throws Exception {
        try {
            return context.step("Read eligible creators and sitelink counts", "Wikidata", sparql, Map.of(), step -> {
                var counts = new HashMap<String, Integer>();
                for (var row : WikidataAccess.sparql(context, Datasource.WIKIDATA).query(sparql)) {
                    String creator = row.qid("creator");
                    if (!WikidataIds.isQid(creator)) continue;
                    String count = row.value("sitelinks");
                    counts.merge(creator, count == null ? 0 : Integer.parseInt(count), Math::max);
                }
                step.summary(counts.size() + " eligible creators.");
                return counts;
            });
        } catch (InterruptedException stopped) {
            throw stopped;
        } catch (java.util.concurrent.CancellationException stopped) {
            throw stopped;
        } catch (Exception unavailable) {
            throw new PopulationAcquisition.Incomplete("The creator sitelink ranking is incomplete: "
                    + unavailable.getMessage(), unavailable);
        }
    }

    static void retainHoldings(List<WikidataBinding> rows, Set<String> eligible, Map<String, Set<String>> works,
            Map<String, Map<String, Long>> byCollection) {
        for (var row : rows) {
            String creator = row.qid("creator");
            String work = row.qid("work");
            String collection = row.qid("collection");
            if (!eligible.contains(creator) || !WikidataIds.isQid(work) || !WikidataIds.isQid(collection)) continue;
            works.computeIfAbsent(creator, ignored -> new HashSet<>()).add(work);
            byCollection.computeIfAbsent(creator, ignored -> new LinkedHashMap<>()).merge(collection, 1L, Long::sum);
        }
    }

    record Selection(List<String> members, long approvedBelowCutoff) { }

    static Selection select(Map<String, Integer> workCounts, Map<String, Integer> sitelinks,
            List<String> required, int limit) {
        var byId = Comparator.comparingInt((String qid) -> qid.length()).thenComparing(Comparator.naturalOrder());
        var workRanks = ranks(workCounts, byId);
        var siteRanks = ranks(sitelinks, byId);
        var candidates = new HashSet<>(workRanks.keySet());
        candidates.addAll(siteRanks.keySet());
        var ranking = candidates.stream().sorted(Comparator.<String>comparingDouble(
                qid -> credit(workRanks.get(qid)) + credit(siteRanks.get(qid))).reversed().thenComparing(byId))
                .limit(limit).toList();

        var approved = new LinkedHashSet<>(required);
        if (approved.size() > limit) throw new IllegalArgumentException("Approved members exceed the population limit.");
        var normal = ranking.stream().filter(qid -> !approved.contains(qid)).limit(limit - approved.size()).toList();
        var selected = new LinkedHashSet<>(normal);
        selected.addAll(approved);

        // Existing limits by parent rank use descending sitelinks among the selected
        // creators. Members admitted by review alone follow those selected by rank.
        var bySitelinks = Comparator.<String>comparingInt(qid -> sitelinks.getOrDefault(qid, 0))
                .reversed().thenComparing(Comparator.naturalOrder());
        var top = Set.copyOf(ranking);
        var ordered = new ArrayList<>(selected.stream().filter(top::contains).sorted(bySitelinks).toList());
        var reviewedOnly = approved.stream().filter(qid -> !top.contains(qid)).toList();
        ordered.addAll(reviewedOnly);
        return new Selection(List.copyOf(ordered), reviewedOnly.size());
    }

    private static Map<String, Integer> ranks(Map<String, Integer> counts, Comparator<String> byId) {
        var ordered = counts.keySet().stream().filter(qid -> counts.get(qid) > 0)
                .sorted(Comparator.<String>comparingInt(counts::get).reversed().thenComparing(byId)).toList();
        var result = new HashMap<String, Integer>();
        for (int index = 0; index < ordered.size(); index++) result.put(ordered.get(index), index + 1);
        return result;
    }

    private static double credit(Integer rank) { return rank == null ? 0 : 1.0 / (RANK_OFFSET + rank); }
}
