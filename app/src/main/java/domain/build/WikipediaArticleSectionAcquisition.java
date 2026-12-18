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
import java.util.LinkedHashMap;
import java.util.List;

/** Fill text fields from configured headings, reusing article evidence when available. */
record WikipediaArticleSectionAcquisition() implements ExternalSourceFamily {
    @Override public String id() { return WikipediaDatasourceProvider.FAMILY_ARTICLE_SECTION_FIELD; }
    @Override public String displayName() {
        return "Wikipedia — " + WikipediaDatasourceProvider.ARTICLE_SECTION_TEXT_LABEL;
    }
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
        // Existing article evidence is already the owner's input. For unread owners,
        // new article evidence belongs to this read, while the title and field value
        // belong to the actual instance.
        var articleInputs = new LinkedHashMap<WikidataDynamicObject, WikidataDynamicObject>();
        for (var read : reads) {
            articleInputs.computeIfAbsent(read.object(), owner -> {
                if (!WikipediaArticleAcquisition.unread(owner)) return owner;
                var input = new WikidataDynamicObject(owner.getIdentifier(), owner.getDisplayName());
                input.enwikiTitle(WikipediaCorrespondence.title(owner));
                return input;
            });
        }
        var acquired = WikipediaArticleAcquisition.retain(articleInputs.values(), context.dependencies(),
                api, articles, context.log(), context.cancellation());
        articleInputs.forEach((owner, input) -> {
            if (owner.enwikiTitle().isBlank() && !input.enwikiTitle().isBlank()) {
                owner.enwikiTitle(input.enwikiTitle());
            }
        });

        int filled = 0;
        int empty = 0;
        int failed = 0;
        for (var read : reads) {
            context.cancellation().throwIfCancelled();
            var object = read.object();
            var declaration = read.declaration();
            var field = declaration.field();
            if (object.get(field) != null) continue;
            var input = articleInputs.get(object);
            if (WikipediaArticleAcquisition.unread(input)) {
                object.recordFieldAnswer(field, false);
                failed++;
                continue;
            }
            object.recordFieldAnswer(field, true);
            if (fill(object, declaration, input)) filled++;
            else empty++;
        }
        var warnings = acquired.complete() ? List.<String>of() : List.of(acquired.problem());
        return new Outcome(id(), filled, filled + " article section value(s), "
                + empty + " examined empty, " + failed + " failed", summaryOrder(), warnings);
    }

    private static boolean fill(WikidataDynamicObject object, Declaration declaration,
            WikidataDynamicObject input) {
        var article = input.wikipediaArticle();
        // A redirect to a broader article can describe a different instance, such as a
        // species article reached from one subspecies. Require the configured article itself.
        if (article == null || !article.document().title().equalsIgnoreCase(
                WikipediaCorrespondence.title(input).replace('_', ' ').strip())) return false;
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
