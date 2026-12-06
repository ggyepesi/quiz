package domain.build;

import domain.config.GeneratedClassModel;
import domain.config.OwnedFieldSources;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaDatasourceProvider.ArticleSectionSpec;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.AcquiredFieldSource;
import domain.runtime.WikidataDynamicObject;
import wikidata.api.WikidataApiClient;
import wikipedia.WikipediaArticleClient;

import java.util.ArrayList;
import java.util.List;

/** Fill text fields from configured headings in the shared, retained article. */
record WikipediaArticleSectionAcquisition() implements ExternalSourceFamily {
    @Override public String id() { return WikipediaDatasourceProvider.FAMILY_ARTICLE_SECTION_FIELD; }
    @Override public String displayName() { return "Wikipedia article section text"; }
    @Override public int summaryOrder() { return 16; }

    @Override public boolean configured(SourceExecutionPlan plan) {
        return plan != null && plan.acquires(id());
    }

    @Override public Outcome empty() {
        return new Outcome(id(), 0, "0 article section value(s)", summaryOrder());
    }

    @Override public Outcome acquire(Context context) throws Exception {
        var declarations = context.plan().steps(BindingScope.FIELD_VALUE).stream()
                .filter(step -> id().equals(step.prepared().familyId()))
                .map(step -> declaration(context, step)).toList();
        List<Read> reads = new ArrayList<>();
        for (var object : context.pool()) {
            for (var declaration : declarations) {
                if (object.get(declaration.field()) == null && FieldSourceTargeting.applies(
                        context.model(), object, declaration.owner(), declaration.target())) {
                    reads.add(new Read(object, declaration));
                }
            }
        }
        if (reads.isEmpty()) return empty();

        var api = context.services().find(WikidataDatasourceProvider.ID, WikidataApiClient.class)
                .orElse(null);
        var fetcher = context.services().find(WikipediaDatasourceProvider.ID,
                WikipediaArticleClient.Fetcher.class);
        var articles = fetcher.map(WikipediaArticleClient::new).orElseGet(WikipediaArticleClient::new);
        var retained = WikipediaArticleAcquisition.retain(reads.stream().map(Read::object).toList(),
                context.dependencies(), api, articles, context.log(), context.cancellation());

        int filled = 0;
        int empty = 0;
        int failed = 0;
        for (var read : reads) {
            context.cancellation().throwIfCancelled();
            var object = read.object();
            var declaration = read.declaration();
            var field = declaration.field();
            if (object.get(field) != null) continue;
            if (!object.wikipediaArticleAnswered() && object.wikipediaArticle() == null) {
                object.recordFieldAnswer(field, false);
                failed++;
                continue;
            }
            object.recordFieldAnswer(field, true);
            if (fill(object, declaration)) filled++;
            else empty++;
        }
        var warnings = retained.complete() ? List.<String>of() : List.of(retained.problem());
        return new Outcome(id(), filled, filled + " article section value(s), "
                + empty + " examined empty, " + failed + " failed", summaryOrder(), warnings);
    }

    private static boolean fill(WikidataDynamicObject object, Declaration declaration) {
        var article = object.wikipediaArticle();
        // A redirect to a broader article can describe a different instance, such as a
        // species article reached from one subspecies. Require the configured article itself.
        if (article == null || !article.document().title().equalsIgnoreCase(
                WikipediaCorrespondence.title(object).replace('_', ' ').strip())) return false;
        var passage = declaration.spec().select(article).orElse(null);
        if (passage == null) return false;
        object.put(declaration.field(), passage.text());
        AcquiredFieldSource.wikipedia(object, declaration.field(), passage.label(), article.document());
        return true;
    }

    private static Declaration declaration(Context context, SourceExecutionPlan.Step step) {
        var target = step.target();
        var owner = context.model().findClass(target.className());
        var field = OwnedFieldSources.declaredField(context.model(), target.className(), target.fieldPath());
        if (owner == null || field == null) {
            throw new IllegalArgumentException("Datasource plan targets unknown field "
                    + target.className() + "." + target.fieldPath());
        }
        return new Declaration(owner, field.name(), target,
                step.prepared().configuration(ArticleSectionSpec.class));
    }

    private record Declaration(GeneratedClassModel owner, String field,
                               SourceBindingTarget target, ArticleSectionSpec spec) { }
    private record Read(WikidataDynamicObject object, Declaration declaration) { }
}
