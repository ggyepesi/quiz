package domain.build;

import domain.config.ConstructInventory;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.OwnedFieldSources;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.ManualCuration;
import domain.datasource.Datasources;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikimediaEntityLookup;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldAccess;
import wikidata.WikidataIds;
import wikipedia.WikipediaArticleClient;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Applies explicitly configured Wikipedia links to the final staged Build pool. */
public final class WikipediaBuildLinks {
    private WikipediaBuildLinks() { }

    public record Conflict(String owner, String field, String row, String article,
                           String link, String reason, List<Viewable> choices) {
        public Conflict { choices = List.copyOf(choices); }
        public String description() {
            return owner + " — " + field + " — " + row + " in " + article + " — link “"
                    + link + "”: " + reason;
        }
    }

    @FunctionalInterface public interface Review {
        int SKIP = -1;
        int STOP = -2;
        /** Return the index of an explicitly chosen target, SKIP, or STOP. */
        int decide(Conflict conflict) throws Exception;
    }

    record Result(ProjectBuild.State state, String summary) { }
    private record Evidence(SourceDocument document, String location,
                            List<WikipediaArticle.ArticleLink> links) {
        String article() {
            return evidenceUrl(document);
        }
    }
    private record Addition(WikidataDynamicObject owner, String field, Viewable member) {}
    private record Replacement(WikidataDynamicObject owner, String field, List<Viewable> members,
                               String row, String article) {}

    static List<SourceBinding> configured(GeneratedProjectModel model) {
        return FieldSourceBindings.collect(model).stream()
                .filter(binding -> WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(binding)
                        || WikipediaDatasourceProvider.articleSentenceLinks(binding) != null).toList();
    }

    static Result apply(GeneratedProjectModel model, List<SourceBinding> bindings,
            List<WikidataDynamicObject> pool, ManualCuration curation,
            QueryContext context, Consumer<String> log) throws Exception {
        log.accept("Apply configured Wikipedia links to loaded compatible instances.");
        var infoboxBindings = bindings.stream()
                .filter(WikipediaDatasourceProvider::applyInfoboxLinksDuringBuild).toList();
        GenerationLog sink = GenerationLog.of(log);
        // A reused Build checkpoint may predate the rendered evidence, or a later step
        // may have introduced an owner. Use the same acquisition, never a second reader.
        if (infoboxBindings.stream().anyMatch(binding -> pool.stream().anyMatch(object ->
                WikidataIds.isQid(object.qid()) && !object.renderedInfoboxAnswered()
                        && applies(model, object, binding)))) {
            var plan = SourceExecutionPlan.compile(infoboxBindings, Datasources.standard());
            var api = WikidataAccess.api(context);
            var fetcher = context.optional(WikipediaInfoboxAcquisition.Fetcher.class);
            var acquisition = fetcher == null
                    ? WikipediaInfoboxAcquisition.apply(model, pool, sink, context.cancellation(), api, plan)
                    : WikipediaInfoboxAcquisition.apply(model, pool, sink, context.cancellation(), api, fetcher, plan);
            if (!acquisition.complete()) {
                return new Result(ProjectBuild.State.INCOMPLETE, "Wikipedia infobox fetch failed for "
                        + acquisition.outcomes().stream().filter(outcome ->
                                outcome.state() == WikipediaInfoboxAcquisition.OutcomeState.FAILED)
                                .map(outcome -> outcome.instance() + " (" + outcome.qid() + ")")
                                .distinct().toList());
            }
        }
        var lookup = new WikimediaEntityLookup();
        var fetcher = context.optional(WikipediaArticleClient.Fetcher.class);
        var articles = fetcher == null ? new WikipediaArticleClient()
                : new WikipediaArticleClient(fetcher);
        var review = context.optional(Review.class);
        var resolver = new WikipediaLinkedReferenceResolver(pool.stream()
                .filter(member -> !member.isPart() && member.hasTypeStamp()).toList());
        Map<String, List<Correction>> authored = new java.util.LinkedHashMap<>();
        curation.corrections().stream().filter(c -> c.effectivePolicy() == CorrectionPolicy.REPLACE
                        || c.effectivePolicy() == CorrectionPolicy.ADD_TO_COLLECTION)
                .forEach(c -> authored.computeIfAbsent(c.qid(), ignored -> new ArrayList<>()).add(c));
        List<Addition> additions = new ArrayList<>();
        List<Replacement> replacements = new ArrayList<>();
        int withoutEvidence = 0;
        int unresolved = 0;
        for (var binding : bindings) {
            var target = binding.target();
            String path = target.fieldPath();
            var field = OwnedFieldSources.declaredField(model, target.className(), path);
            if (field == null || path.contains(".") || !field.collection()
                    || field.type() != domain.datasource.schema.FieldType.ENTITY
                    || field.entityClassName().isBlank()) {
                throw new IllegalArgumentException("Build Wikipedia links require a declared reference-list "
                        + "field, not " + target.className() + "." + path);
            }
            var targetClass = model.findClass(field.entityClassName());
            var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(binding));
            var sentence = WikipediaDatasourceProvider.articleSentenceLinks(binding);
            if (sentence != null && !sentence.configured()) {
                throw new IllegalArgumentException("Article sentence links require an owner QID, a section and a sentence prefix.");
            }
            String authoritative = WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(binding);
            if (!authoritative.isEmpty() && pool.stream().filter(owner ->
                    authoritative.equals(owner.qid()) && applies(model, owner, binding)).count() != 1) {
                return incomplete(target.className() + " " + authoritative + "." + path
                        + " — the authoritative row " + key + " requires exactly one loaded owner");
            }
            for (var owner : pool) {
                context.cancellation().throwIfCancelled();
                if (!applies(model, owner, binding)
                        || sentence != null && !sentence.ownerQid().equals(owner.qid())) continue;
                boolean replace = !authoritative.isEmpty() && authoritative.equals(owner.qid());
                Evidence evidence;
                if (sentence != null) {
                    var article = article(owner, articles, lookup, context, log);
                    var selected = WikipediaSentenceLinks.select(article, sentence);
                    if (selected.size() > 1) {
                        var conflict = new Conflict(owner.getDisplayName() + " (" + owner.qid() + ")",
                                path, sentence.description(), evidenceUrl(article.document()), sentence.prefix(),
                                "more than one sentence matches this recipe", List.of());
                        if (decide(review, conflict, context, log) != Review.SKIP) return awaiting(conflict);
                        continue;
                    }
                    evidence = selected.isEmpty() ? null : new Evidence(article.document(),
                            sentence.description(), selected.getFirst().links());
                    if (evidence == null || evidence.links().isEmpty()) {
                        log.accept(owner.getDisplayName() + " (" + owner.qid() + ")." + path
                                + ": no member links in " + sentence.description()
                                + (article == null ? " (no Wikipedia article)" : " in " + evidenceUrl(article.document()))
                                + "; kept the existing group and members.");
                    }
                } else {
                    var infobox = owner.infoboxParameters();
                    var row = key == null || infobox == null ? null : infobox.renderedFragment(key);
                    evidence = row == null ? null : new Evidence(infobox.document(), key.toString(), row.links());
                }
                if (evidence == null || !replace && evidence.links().isEmpty()) {
                    if (replace) return incomplete(owner, path, key, "the row is missing");
                    withoutEvidence++;
                    continue;
                }
                var resolution = resolver.resolveDetailed(
                        WikipediaLinkedReferenceResolver.fragmentLinks(evidence.links()), lookup, context,
                        (link, member) -> member instanceof WikidataDynamicObject candidate
                                && FieldSourceTargeting.applies(model, candidate, targetClass, null));
                unresolved += resolution.unresolvedLinks().size();
                var current = currentValues(owner, path);
                var ownerEdits = authored.getOrDefault(owner.getIdentifier(), List.of()).stream()
                        .filter(c -> c.field().equals(path)
                                && (c.type() == null || c.type().equals(owner.identityTypeName())
                                    || owner.directClassNames().contains(c.type())))
                        .toList();
                if (replace) {
                    if (!ownerEdits.isEmpty()) {
                        return incomplete(owner, path, key, "saved curation also sets this list");
                    }
                    if (!resolution.unresolvedLinks().isEmpty() || !resolution.ambiguities().isEmpty()) {
                        List<String> unresolvedTitles = new ArrayList<>(resolution.unresolvedLinks()
                                .stream().map(WikipediaLinkedReferenceResolver.Link::targetTitle).toList());
                        resolution.ambiguities().forEach(ambiguity ->
                                unresolvedTitles.add(ambiguity.link().targetTitle()));
                        return incomplete(owner, path, key, "no unique loaded compatible target for "
                                + String.join(", ", unresolvedTitles));
                    }
                    List<Viewable> exact = resolution.matches().stream()
                            .map(WikipediaLinkedReferenceResolver.Match::candidate).toList();
                    if (exact.isEmpty()) return incomplete(owner, path, key, "the row has no member links");
                    if (replacements.stream().anyMatch(replacement ->
                            replacement.owner() == owner && replacement.field().equals(path))) {
                        return incomplete(owner, path, key, "more than one row is configured to replace this list");
                    }
                    replacements.add(new Replacement(owner, path, exact,
                            evidence.location(), evidence.article()));
                    continue;
                }
                for (var match : resolution.matches()) {
                    if (contains(current, match.candidate())) continue;
                    if (rejects(ownerEdits, match.candidate())) {
                        var conflict = conflict(owner, path, evidence, match.link().targetTitle(),
                                "the addition contradicts a saved replacement for this field", List.of());
                        if (decide(review, conflict, context, log) != Review.SKIP) return awaiting(conflict);
                        continue;
                    }
                    additions.add(new Addition(owner, path, match.candidate()));
                    if (sentence != null) {
                        log.accept(owner.getDisplayName() + " (" + owner.qid() + ")." + path
                                + ": matched " + match.candidate().getDisplayName() + " ("
                                + match.candidate().getIdentifier() + ") from " + evidence.article() + ".");
                    }
                }
                for (var ambiguity : resolution.ambiguities()) {
                    if (ambiguity.candidates().stream().anyMatch(candidate -> contains(current, candidate))) {
                        continue; // the field already links this source identity; do not add another representation
                    }
                    List<Viewable> allowed = ambiguity.candidates().stream()
                            .filter(candidate -> !rejects(ownerEdits, candidate)).toList();
                    var chosen = allowed.stream().filter(candidate -> ownerEdits.stream().anyMatch(edit ->
                            edit.effectivePolicy() == CorrectionPolicy.ADD_TO_COLLECTION
                                    && names(edit, candidate))).toList();
                    if (chosen.size() == 1) allowed = chosen;
                    if (allowed.size() == 1) {
                        additions.add(new Addition(owner, path, allowed.getFirst()));
                        continue;
                    }
                    var conflict = conflict(owner, path, evidence, ambiguity.link().targetTitle(),
                            allowed.isEmpty() ? "no compatible target agrees with the saved replacement"
                                    : "more than one compatible loaded instance has this QID: "
                                            + allowed.stream().map(value -> value.identityTypeName() + " "
                                                    + value.getIdentifier()).toList(), allowed);
                    int choice = decide(review, conflict, context, log);
                    if (choice == Review.STOP) return awaiting(conflict);
                    if (choice != Review.SKIP) additions.add(new Addition(owner, path, allowed.get(choice)));
                }
            }
        }
        // Nothing is installed until the batch has passed the conflict checks.
        int changed = 0;
        for (var addition : additions) {
            if (replacements.stream().anyMatch(replacement ->
                    replacement.owner() == addition.owner()
                            && replacement.field().equals(addition.field()))) continue;
            var current = currentValues(addition.owner(), addition.field());
            if (contains(current, addition.member())) continue;
            var values = new ArrayList<>(current);
            values.add(addition.member());
            addition.owner().put(addition.field(), values);
            changed++;
        }
        for (var replacement : replacements) {
            replacement.owner().put(replacement.field(), replacement.members());
            log.accept("Replaced " + replacement.owner().getDisplayName() + " ("
                    + replacement.owner().qid() + ")." + replacement.field() + " with "
                    + replacement.members().size() + " links from " + replacement.row()
                    + " in " + replacement.article() + ".");
        }
        if (!replacements.isEmpty()) {
            WikidataRelationRouteCoverage.settle(replacements.stream().map(Replacement::owner).distinct().toList());
        }
        return new Result(ProjectBuild.State.CURRENT, "Wikipedia links: added " + changed
                + (replacements.isEmpty() ? "" : "; replaced " + replacements.size() + " owner list(s)")
                + "; " + withoutEvidence + " without the configured row or sentence; " + unresolved
                + " links with no loaded compatible target");
    }

    private static WikipediaArticle article(WikidataDynamicObject owner, WikipediaArticleClient articles,
            WikimediaEntityLookup lookup, QueryContext context, Consumer<String> log) throws Exception {
        if (owner.wikipediaArticleAnswered() || owner.wikipediaArticle() != null) return owner.wikipediaArticle();
        String title = WikipediaCorrespondence.title(owner);
        if (title.isBlank()) {
            var record = lookup.byQid(owner.qid()).execute(context);
            title = record == null ? "" : record.sitelink(wikidata.WikidataLanguageDefaults.wikipediaSite());
        }
        log.accept(title.isBlank() ? "No Wikipedia article for " + owner.getDisplayName() + " (" + owner.qid() + ")."
                : "Read structured article " + WikipediaArticleClient.pageUrl(title)
                        + " for " + owner.getDisplayName() + " (" + owner.qid() + ").");
        var page = title.isBlank() ? null : articles.structuredByTitle(title).execute(context);
        var article = page == null ? null : page.article().structuredArticle();
        if (!title.isBlank() && article == null) {
            throw new IOException("No structured Wikipedia response for "
                    + WikipediaArticleClient.pageUrl(title) + " (" + owner.qid() + ")");
        }
        owner.wikipediaArticleEvidence(article, true);
        return article;
    }

    private static String evidenceUrl(SourceDocument document) {
        String revision = WikipediaCorrespondence.revisionUrl(document);
        return revision.isEmpty() ? document.url() : revision;
    }

    private static Result incomplete(WikidataDynamicObject owner, String path,
            InfoboxParameters.Key row, String reason) {
        return incomplete(owner.getDisplayName() + " (" + owner.qid() + ")."
                + path + " — " + row + ": " + reason);
    }

    private static Result incomplete(String message) {
        return new Result(ProjectBuild.State.INCOMPLETE, "Cannot replace links from Wikipedia: " + message + ".");
    }

    private static boolean applies(GeneratedProjectModel model, WikidataDynamicObject owner,
            SourceBinding binding) {
        return FieldSourceTargeting.applies(model, owner, model.findClass(binding.target().className()),
                binding.target());
    }

    private static List<Object> currentValues(WikidataDynamicObject owner, String field) {
        Object value = FieldAccess.getPath(owner, field);
        if (value == null) return List.of();
        if (value instanceof Collection<?> values) return new ArrayList<>(values);
        throw new IllegalStateException(owner.getDisplayName() + "." + field + " is not a collection");
    }

    private static boolean contains(List<Object> current, Viewable candidate) {
        return current.stream().anyMatch(value -> value instanceof Viewable existing
                && candidate.getIdentifier().equals(existing.getIdentifier())
                && candidate.identityTypeName().equals(existing.identityTypeName()));
    }

    private static boolean rejects(List<Correction> replacements, Viewable candidate) {
        return replacements.stream().anyMatch(correction ->
                correction.effectivePolicy() == CorrectionPolicy.REPLACE && !names(correction, candidate));
    }

    private static boolean names(Correction correction, Viewable candidate) {
        Object value = correction.value();
        if (value instanceof List<?> entries) return entries.stream().anyMatch(entry ->
                entry instanceof Map<?, ?> ref && candidate.getIdentifier().equals(ref.get("id"))
                        && candidate.identityTypeName().equals(ref.get("type")));
        return candidate.getIdentifier().equals(value)
                && candidate.identityTypeName().equals(correction.referenceType());
    }

    private static Conflict conflict(WikidataDynamicObject owner, String field,
            Evidence evidence, String link, String reason, List<Viewable> choices) {
        return new Conflict(owner.getDisplayName() + " (" + owner.qid() + ")", field,
                evidence.location(), evidence.article(), link, reason, choices);
    }

    private static int decide(Review review, Conflict conflict, QueryContext context,
            Consumer<String> log) throws Exception {
        log.accept(conflict.description());
        if (review == null) return Review.STOP;
        int decision = review.decide(conflict);
        context.cancellation().throwIfCancelled();
        if (decision < Review.STOP || decision >= conflict.choices().size()) {
            throw new IllegalArgumentException("Invalid Wikipedia link review decision");
        }
        return decision;
    }

    private static Result awaiting(Conflict conflict) {
        return new Result(ProjectBuild.State.AWAITING_DECISION, conflict.description()
                + ". Open Build project in the Workbench to review this link.");
    }
}
