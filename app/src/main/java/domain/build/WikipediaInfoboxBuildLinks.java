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
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikimediaEntityLookup;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldAccess;
import wikidata.WikidataIds;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** The opt-in application of a configured rendered row, on the final staged Build pool. */
public final class WikipediaInfoboxBuildLinks {
    private WikipediaInfoboxBuildLinks() { }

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
    private record Addition(WikidataDynamicObject owner, String field, Viewable member) {}
    private record Replacement(WikidataDynamicObject owner, String field, List<Viewable> members,
                               String row, String article) {}

    static List<SourceBinding> configured(GeneratedProjectModel model) {
        return FieldSourceBindings.collect(model).stream()
                .filter(WikipediaDatasourceProvider::applyInfoboxLinksDuringBuild).toList();
    }

    static Result apply(GeneratedProjectModel model, List<SourceBinding> bindings,
            List<WikidataDynamicObject> pool, ManualCuration curation,
            QueryContext context, Consumer<String> log) throws Exception {
        log.accept("Apply configured Wikipedia infobox rows to loaded compatible instances.");
        var plan = SourceExecutionPlan.compile(bindings, Datasources.standard());
        GenerationLog sink = GenerationLog.of(log);
        // A reused Build checkpoint may predate the rendered evidence, or a later step
        // may have introduced an owner. Use the same acquisition, never a second reader.
        if (bindings.stream().anyMatch(binding -> pool.stream().anyMatch(object ->
                WikidataIds.isQid(object.qid()) && !object.renderedInfoboxAnswered()
                        && applies(model, object, binding)))) {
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
        var review = context.optional(Review.class);
        var resolver = new WikipediaLinkedReferenceResolver(pool.stream()
                .filter(member -> !member.isPart() && member.hasTypeStamp()).toList());
        Map<String, List<Correction>> authored = new java.util.LinkedHashMap<>();
        curation.corrections().stream().filter(c -> c.effectivePolicy() == CorrectionPolicy.REPLACE
                        || c.effectivePolicy() == CorrectionPolicy.ADD_TO_COLLECTION)
                .forEach(c -> authored.computeIfAbsent(c.qid(), ignored -> new ArrayList<>()).add(c));
        List<Addition> additions = new ArrayList<>();
        List<Replacement> replacements = new ArrayList<>();
        int withoutRow = 0;
        int unresolved = 0;
        for (var binding : bindings) {
            var target = binding.target();
            String path = target.fieldPath();
            var field = OwnedFieldSources.declaredField(model, target.className(), path);
            if (field == null || path.contains(".") || !field.collection()
                    || field.type() != domain.datasource.schema.FieldType.ENTITY
                    || field.entityClassName().isBlank()) {
                throw new IllegalArgumentException("Build infobox links require a declared reference-list "
                        + "field, not " + target.className() + "." + path);
            }
            var targetClass = model.findClass(field.entityClassName());
            var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(binding));
            String authoritative = WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(binding);
            if (!authoritative.isEmpty() && pool.stream().filter(owner ->
                    authoritative.equals(owner.qid()) && applies(model, owner, binding)).count() != 1) {
                return incomplete(target.className() + " " + authoritative + "." + path
                        + " — the authoritative row " + key + " requires exactly one loaded owner");
            }
            for (var owner : pool) {
                context.cancellation().throwIfCancelled();
                if (!applies(model, owner, binding)) continue;
                boolean replace = !authoritative.isEmpty() && authoritative.equals(owner.qid());
                var infobox = owner.infoboxParameters();
                var row = infobox == null ? null : infobox.renderedFragment(key);
                if (row == null) {
                    if (replace) return incomplete(owner, path, key, "the row is missing");
                    withoutRow++;
                    continue;
                }
                var resolution = resolver.resolveDetailed(
                        WikipediaLinkedReferenceResolver.fragmentLinks(row.links()), lookup, context,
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
                            key.toString(), infobox.document().url()));
                    continue;
                }
                for (var match : resolution.matches()) {
                    if (contains(current, match.candidate())) continue;
                    if (rejects(ownerEdits, match.candidate())) {
                        var conflict = conflict(owner, path, key, infobox, match.link().targetTitle(),
                                "the addition contradicts a saved replacement for this field", List.of());
                        if (decide(review, conflict, context, log) != Review.SKIP) return awaiting(conflict);
                        continue;
                    }
                    additions.add(new Addition(owner, path, match.candidate()));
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
                    var conflict = conflict(owner, path, key, infobox, ambiguity.link().targetTitle(),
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
        return new Result(ProjectBuild.State.CURRENT, "Wikipedia infobox links: added " + changed
                + (replacements.isEmpty() ? "" : "; replaced " + replacements.size() + " owner list(s)")
                + "; " + withoutRow + " with no configured row; " + unresolved
                + " links with no loaded compatible target");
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
            InfoboxParameters.Key key, InfoboxParameters infobox, String link,
            String reason, List<Viewable> choices) {
        return new Conflict(owner.getDisplayName() + " (" + owner.qid() + ")", field,
                key.toString(), infobox.document().url(), link, reason, choices);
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
