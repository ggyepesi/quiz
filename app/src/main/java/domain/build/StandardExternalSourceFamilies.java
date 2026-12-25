package domain.build;

import domain.datasource.wikipedia.WikipediaDatasourceProvider;

import java.util.List;

/** Standard per-run family catalogue; orchestration itself has no provider branches. */
public final class StandardExternalSourceFamilies {
    private StandardExternalSourceFamilies() { }

    /** Adapts the application's standard process clients to the provider-neutral seam. */
    public static domain.datasource.api.SourceRuntimeServices services(
            wikidata.WikidataSparqlClient dbpedia,
            wikidata.api.WikidataApiClient wikidata) {
        return services(null, dbpedia, wikidata);
    }

    public static domain.datasource.api.SourceRuntimeServices services(
            wikidata.WikidataSparqlClient wikidataSparql,
            wikidata.WikidataSparqlClient dbpedia,
            wikidata.api.WikidataApiClient wikidata) {
        return services(wikidataSparql, dbpedia, wikidata, null);
    }

    public static domain.datasource.api.SourceRuntimeServices services(
            wikidata.WikidataSparqlClient wikidataSparql,
            wikidata.WikidataSparqlClient dbpedia,
            wikidata.api.WikidataApiClient wikidata, work.QueryContext context) {
        return domain.datasource.api.SourceRuntimeServices.builder()
                .put(domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                        wikidata.WikidataSparqlClient.class, wikidataSparql)
                .put(domain.datasource.dbpedia.DbpediaDatasourceProvider.ID,
                        wikidata.WikidataSparqlClient.class, dbpedia)
                .put(domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                        wikidata.api.WikidataApiClient.class, wikidata)
                .put(domain.datasource.naturalearth.NaturalEarthDatasourceProvider.ID,
                        domain.datasource.naturalearth.NaturalEarthData.class,
                        domain.datasource.naturalearth.NaturalEarthData.standard())
                .put(WikipediaDatasourceProvider.ID, WikipediaInfoboxAcquisition.Fetcher.class,
                        context == null ? null : context.optional(WikipediaInfoboxAcquisition.Fetcher.class))
                .put(WikipediaDatasourceProvider.ID, work.QueryContext.class, context)
                .build();
    }

    /** The configured families, by name, for a phase that says what it is about to read. */
    public static String describe(domain.datasource.api.SourceExecutionPlan plan) {
        List<String> names = create().families().stream()
                .filter(family -> family.configured(plan))
                .map(ExternalSourceFamily::displayName).toList();
        return names.isEmpty() ? "no external field sources are configured"
                : String.join(", ", names);
    }

    public static ExternalSourceFamilyRegistry create() {
        return new ExternalSourceFamilyRegistry(List.of(
                new WikidataRelationRoutes(), new WikidataComputed(), new Dbpedia(), new Categories(),
                new ArticleIntroductions(), new WikipediaArticleSectionAcquisition(),
                new WikipediaTableReferenceFieldAcquisition(),
                new Infobox(), new Pageviews(), new NaturalEarthOutlines(),
                new ImageStatementAcquisition()));
    }

    /** One instance lives for one orchestration call, so replay rounds share its graph
     * cache while separate Preview/Generate/Enrich actions remain isolated. */
    private static final class WikidataRelationRoutes implements ExternalSourceFamily {
        private domain.datasource.graph.store.InMemoryGraphStore store;
        private WikidataGraphAdjacencyAcquisition acquirer;
        @Override public String id() {
            return domain.datasource.wikidata.WikidataDatasourceProvider
                    .FAMILY_RELATION_ROUTE_FIELD;
        }
        @Override public String displayName() { return "Wikidata relation routes"; }
        @Override public boolean producesEntityReferences() { return true; }
        @Override public int summaryOrder() { return 4; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 relation-route value(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            wikidata.api.WikidataApiClient api = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.api.WikidataApiClient.class).orElse(null);
            wikidata.WikidataSparqlClient sparql = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.WikidataSparqlClient.class).orElse(null);
            if (store == null) {
                store = new domain.datasource.graph.store.InMemoryGraphStore();
                acquirer = new WikidataGraphAdjacencyAcquisition(
                        api, sparql, context.log(), context.cancellation());
            }
            WikidataRelationRouteFieldAcquisition.Result result =
                    WikidataRelationRouteFieldAcquisition.apply(
                            context.model(), context.pool(), context.plan(), context.log(),
                            acquirer, store, context.dependencies(), api);
            String coverage = result.incomplete().isEmpty()
                    && result.unavailable().isEmpty() ? ""
                    : ", " + result.incomplete().size() + " incomplete and "
                            + result.unavailable().size() + " unavailable adjacency node(s)";
            List<String> warnings = result.complete() ? List.of() : List.of(
                    "Wikidata relation routes retained the values that were returned, but "
                            + result.incomplete().size() + " adjacency node(s) were incomplete "
                            + "and " + result.unavailable().size() + " were unavailable.");
            return new Outcome(id(), result.values(), result.values()
                    + " relation-route value(s)" + coverage, summaryOrder(), warnings);
        }
    }

    private record WikidataComputed() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.wikidata.WikidataDatasourceProvider.FAMILY_COMPUTED_FIELD;
        }
        @Override public String displayName() { return "Wikidata computed fields"; }
        @Override public int summaryOrder() { return 5; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 Wikidata computed value(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            wikidata.WikidataSparqlClient client = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.WikidataSparqlClient.class).orElse(null);
            wikidata.api.WikidataApiClient api = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.api.WikidataApiClient.class).orElse(null);
            WikidataComputedFieldAcquisition.Result result =
                    WikidataComputedFieldAcquisition.apply(context.model(), context.pool(),
                            context.plan(), client, api, context.log(), context.cancellation(),
                            context.dependencies());
            return new Outcome(id(), result.values(),
                    result.values() + " Wikidata computed value(s)", summaryOrder());
        }
    }

    private record Dbpedia() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.dbpedia.DbpediaDatasourceProvider.FAMILY_FIELD;
        }
        @Override public String displayName() { return "DBpedia"; }
        @Override public int summaryOrder() { return 30; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 DBpedia value(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            wikidata.WikidataSparqlClient client = context.services().find(
                    domain.datasource.dbpedia.DbpediaDatasourceProvider.ID,
                    wikidata.WikidataSparqlClient.class).orElse(null);
            if (client == null) {
                context.log().message("DBpedia acquisition skipped: no process-bound client.\n");
                return empty();
            }
            DBpediaFieldAcquisition.Result result = DBpediaFieldAcquisition.apply(
                    context.model(), context.pool(), context.plan(), client,
                    context.log());
            return new Outcome(id(), result.values(),
                    result.values() + " DBpedia value(s)", summaryOrder());
        }
    }

    private record Categories() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.wikipedia.WikipediaCategoryDiscoveryOperation.FAMILY;
        }
        @Override public String displayName() { return "Wikipedia category"; }
        @Override public int summaryOrder() { return 10; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 category membership(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            wikidata.api.WikidataApiClient client = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.api.WikidataApiClient.class).orElse(null);
            if (client == null) {
                context.log().message("Wikipedia category acquisition skipped: no "
                        + "process-bound Wikidata client.\n");
                return empty();
            }
            WikipediaCategoryAcquisition.Result result = WikipediaCategoryAcquisition.apply(
                    context.pool(), context.log(), context.cancellation(),
                    client, context.plan());
            return new Outcome(id(), result.memberships(),
                    result.memberships() + " category membership(s)", summaryOrder());
        }
    }

    private record Infobox() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.wikipedia.WikipediaDatasourceProvider.FAMILY_INFOBOX_FIELD;
        }
        @Override public String displayName() { return "Wikipedia infobox"; }
        @Override public int summaryOrder() { return 20; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 infobox value(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            wikidata.api.WikidataApiClient client = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.api.WikidataApiClient.class).orElse(null);
            if (client == null) {
                context.log().message("Wikipedia infobox acquisition skipped: no "
                        + "process-bound Wikidata client.\n");
                return empty();
            }
            var fetcher = context.services().find(
                    domain.datasource.wikipedia.WikipediaDatasourceProvider.ID,
                    WikipediaInfoboxAcquisition.Fetcher.class);
            WikipediaInfoboxAcquisition.Result result = fetcher.isPresent()
                    ? WikipediaInfoboxAcquisition.apply(context.model(), context.pool(),
                            context.log(), context.cancellation(), client, fetcher.get(),
                            context.plan())
                    : WikipediaInfoboxAcquisition.apply(context.model(), context.pool(),
                            context.log(), context.cancellation(), client, context.plan());
            List<String> warnings = new java.util.ArrayList<>();
            if (!result.complete()) warnings.add(
                    "Wikipedia infobox acquisition failed for "
                            + result.count(WikipediaInfoboxAcquisition.OutcomeState.FAILED)
                            + " configured field target(s); examined-empty fields remain "
                            + "separate from provider failures.");
            var bindings = context.plan().steps().stream()
                    .map(domain.datasource.api.SourceExecutionPlan.Step::binding)
                    .filter(WikipediaDatasourceProvider::addsPublishedInfoboxLinks).toList();
            int added = 0;
            String linkSummary = "";
            if (!bindings.isEmpty()) {
                var queries = context.services().find(WikipediaDatasourceProvider.ID, work.QueryContext.class)
                        .orElseGet(work.QueryContext::new).withCancellation(context.cancellation());
                var log = context.log();
                var linked = WikipediaBuildLinks.apply(context.model(), bindings, context.pool(),
                        new domain.curation.ManualCuration(null), queries, log::message,
                        ignored -> { }, new domain.runtime.BuiltGroupMembership(context.model(), log::message));
                added = linked.added();
                linkSummary = " · " + linked.summary();
                if (linked.state() != ProjectBuild.State.CURRENT) warnings.add(linked.summary());
            }
            return new Outcome(id(), result.values() + added,
                    result.values() + " infobox value(s), "
                            + result.count(WikipediaInfoboxAcquisition.OutcomeState.ANSWERED_EMPTY)
                            + " examined empty, "
                            + result.count(WikipediaInfoboxAcquisition.OutcomeState.FAILED)
                            + " failed" + linkSummary, summaryOrder(), warnings);
        }
    }

    private record ArticleIntroductions() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.wikipedia.WikipediaDatasourceProvider
                    .FAMILY_ARTICLE_INTRODUCTION_FIELD;
        }
        @Override public String displayName() {
            return "Wikipedia — " + WikipediaDatasourceProvider.ARTICLE_INTRODUCTION_LABEL;
        }
        @Override public int summaryOrder() { return 15; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 introduction value(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            wikidata.api.WikidataApiClient client = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.api.WikidataApiClient.class).orElse(null);
            // A host or test may supply the fetcher, as for infoboxes.
            WikipediaArticleIntroductionAcquisition.Fetcher fetcher = context.services().find(
                    domain.datasource.wikipedia.WikipediaDatasourceProvider.ID,
                    WikipediaArticleIntroductionAcquisition.Fetcher.class).orElse(null);
            WikipediaArticleIntroductionAcquisition.Result result = fetcher == null
                    ? WikipediaArticleIntroductionAcquisition.apply(
                            context.model(), context.pool(), context.log(),
                            context.cancellation(), client, context.plan())
                    : WikipediaArticleIntroductionAcquisition.apply(
                            context.model(), context.pool(), context.log(),
                            context.cancellation(), client, context.plan(), fetcher);
            return new Outcome(id(), result.values(),
                    result.values() + " introduction value(s)", summaryOrder());
        }
    }

    private record NaturalEarthOutlines() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.naturalearth.NaturalEarthDatasourceProvider.FAMILY_FIELD;
        }
        @Override public String displayName() { return "Natural Earth outlines"; }
        @Override public int summaryOrder() { return 50; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 outline(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            var data = context.services().find(
                    domain.datasource.naturalearth.NaturalEarthDatasourceProvider.ID,
                    domain.datasource.naturalearth.NaturalEarthData.class)
                    .orElseGet(domain.datasource.naturalearth.NaturalEarthData::standard);
            var result = NaturalEarthOutlineAcquisition.apply(
                    context.model(), context.pool(), context.log(), data, context.plan());
            return new Outcome(id(), result.values(), result.values() + " outline(s)", summaryOrder());
        }
    }

    private record Pageviews() implements ExternalSourceFamily {
        @Override public String id() {
            return domain.datasource.pageviews.PageviewsDatasourceProvider.FAMILY_FIELD;
        }
        @Override public String displayName() { return "Wikimedia Pageviews"; }
        @Override public int summaryOrder() { return 40; }
        @Override public boolean configured(domain.datasource.api.SourceExecutionPlan plan) {
            return plan != null && plan.acquires(id());
        }
        @Override public Outcome empty() {
            return new Outcome(id(), 0, "0 pageview value(s)", summaryOrder());
        }
        @Override public Outcome acquire(Context context) throws Exception {
            // The article comes from the entity's Wikipedia correspondence, which the
            // Wikidata entity client resolves when it was not retained.
            wikidata.api.WikidataApiClient client = context.services().find(
                    domain.datasource.wikidata.WikidataDatasourceProvider.ID,
                    wikidata.api.WikidataApiClient.class).orElse(null);
            PageviewsFieldAcquisition.Result result = PageviewsFieldAcquisition.apply(
                    context.model(), context.pool(), context.log(),
                    context.cancellation(), client, context.plan());
            return new Outcome(id(), result.values(),
                    result.values() + " pageview value(s)", summaryOrder());
        }
    }
}
