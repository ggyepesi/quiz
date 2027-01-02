package domain.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.config.DomainReference;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.OwnedFieldSources;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.PoolCopy;
import domain.compile.transform.QualifierLoader;
import domain.datasource.api.SourceBindingSlot;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.InfoboxLinkDecision;
import domain.curation.ManualCuration;
import domain.datasource.Datasources;
import domain.config.ModelSourceExecutionPlan;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.evidence.WikipediaFragment;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.enrichment.WikimediaEntityLookup;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.enrichment.WikipediaLinkedReferenceResolver.Link;
import domain.enrichment.WikipediaLinkedReferenceResolver.Match;
import domain.enrichment.WikipediaLinkedReferenceResolver.Resolution;
import domain.provenance.WikipediaCorrespondence;
import domain.provenance.WikidataStatementSource;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldAccess;
import process.ProcessStatus;
import wikidata.WikidataIds;
import wikidata.api.WikidataApiClient;
import wikidata.query.core.WikidataAccess;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

/** Applies explicitly configured Wikipedia links to a staged pool. */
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

    record Result(ProjectBuild.State state, String summary, int added) {
        Result(ProjectBuild.State state, String summary) { this(state, summary, 0); }
    }
    private record Evidence(SourceDocument document, String location,
                            List<WikipediaArticle.ArticleLink> links, String rowDigest, String text) {
        static Evidence infobox(SourceDocument document, InfoboxParameters.Key key,
                                WikipediaFragment row) throws IOException {
            var links = row.links().stream()
                    .map(link -> List.of(link.text(), link.targetTitle(), link.start(), link.end())).toList();
            var content = ROW_JSON.writeValueAsString(List.of(row.text(), links));
            return new Evidence(document, key.toString(), row.links(), ContentDigest.sha256(content).encoded(), row.text());
        }

        String article() {
            return evidenceUrl(document);
        }
    }
    private static final ObjectMapper ROW_JSON = new ObjectMapper();
    private static final Pattern NON_ARTICLE_TITLE = Pattern.compile(
            "(?i)^:?(?:wikt|wiktionary|file|category|help|special):");

    private record OwnerEvidence(WikidataDynamicObject owner, Evidence evidence,
                                 List<Link> links, boolean replace) { }
    private record PreferredRow(Resolution links, InfoboxStatementLinks.RowMatches names) { }
    private record Addition(WikidataDynamicObject owner, String sourceClass, String field, Viewable member) {}
    private record Replacement(WikidataDynamicObject owner, String sourceClass, String field, List<Viewable> members,
                               String row, String article, List<String> setAside, String previousSource,
                               InfoboxStatementLinks statements, List<InfoboxStatementLinks.Qualified> qualified) {}
    private record Fallback(WikidataDynamicObject owner, String field, Evidence evidence,
                            InfoboxStatementLinks statements, String qid) {}

    static List<SourceBinding> configured(GeneratedProjectModel model) {
        return FieldSourceBindings.collect(model).stream()
                .filter(binding -> !MembershipBuild.manages(model, binding.target().className(), binding.target().fieldPath()))
                .filter(binding -> WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(binding)
                        || WikipediaDatasourceProvider.articleSentenceLinks(binding) != null).toList();
    }

    static List<String> unboundFields(GeneratedProjectModel model) {
        List<String> problems = new ArrayList<>();
        for (var binding : configured(model)) {
            var target = binding.target();
            var field = OwnedFieldSources.declaredField(model, target.className(), target.fieldPath());
            if (field != null) {
                try {
                    InfoboxStatementLinks.of(model, field, binding);
                } catch (IllegalArgumentException invalid) {
                    problems.add(target.className() + "." + target.fieldPath() + " — " + invalid.getMessage());
                }
            }
            if (field != null && DomainReference.of(field.entityClassName()).isPresent()
                    && field.linkPopulationBound() == null) {
                problems.add(target.className() + "." + target.fieldPath()
                        + " needs a published population for its links to " + field.entityClassName() + ".");
            }
        }
        return problems.stream().distinct().toList();
    }

    static Result apply(GeneratedProjectModel model, List<SourceBinding> bindings,
            List<WikidataDynamicObject> pool,
            ManualCuration curation, QueryContext context, Consumer<String> log,
            Consumer<String> written, BuiltGroupMembership groups) throws Exception {
        log.accept("Apply configured Wikipedia links to eligible instances.");
        var infoboxBindings = bindings.stream()
                .filter(WikipediaDatasourceProvider::applyInfoboxLinksDuringBuild).toList();
        GenerationLog sink = GenerationLog.of(log);
        // A generated or explicitly loaded run may lack the rendered evidence. Use the
        // same acquisition when a configured owner still needs it.
        var unreadInfoboxOwners = pool.stream().filter(object ->
                WikidataIds.isQid(object.qid()) && !object.renderedInfoboxAnswered()
                        && infoboxBindings.stream().anyMatch(binding ->
                                applies(model, object, binding) && !generated(model, object, binding))).toList();
        if (!unreadInfoboxOwners.isEmpty()) {
            var plan = SourceExecutionPlan.compileResolved(infoboxBindings,
                    ModelSourceExecutionPlan.resolver(model, Datasources.standard()), ignored -> null);
            var api = WikidataAccess.api(context);
            var fetcher = context.optional(WikipediaInfoboxAcquisition.Fetcher.class);
            var acquisition = WikipediaInfoboxAcquisition.applyForBuild(
                    model, unreadInfoboxOwners, sink, context.cancellation(), api, fetcher, plan);
            if (!acquisition.complete()) {
                return new Result(ProjectBuild.State.INCOMPLETE, "Wikipedia infobox fetch failed for "
                        + acquisition.outcomes().stream().filter(outcome ->
                                outcome.state() == WikipediaInfoboxAcquisition.OutcomeState.FAILED)
                                .map(outcome -> outcome.instance() + " (" + outcome.qid() + ")")
                                .distinct().toList());
            }
        }
        var articleOwners = WikipediaArticleAcquisition.targets(model, pool, bindings,
                (owner, binding) -> !generated(model, owner, binding));
        if (!articleOwners.isEmpty()) {
            var retained = WikipediaArticleAcquisition.retain(articleOwners, pool, context);
            log.accept(retained.summary());
            if (!retained.complete()) return new Result(ProjectBuild.State.INCOMPLETE, retained.problem());
        }
        var lookup = context.optional(WikimediaEntityLookup.class);
        if (lookup == null) lookup = new WikimediaEntityLookup();
        var reviews = new LinkReviews(model, curation, context, log, written, !infoboxBindings.isEmpty());
        var resolver = new WikipediaLinkedReferenceResolver(pool.stream()
                .filter(member -> !member.isPart() && member.hasTypeStamp()).toList());
        Map<String, List<Correction>> authored = new java.util.LinkedHashMap<>();
        curation.corrections().stream().filter(c -> c.effectivePolicy() == CorrectionPolicy.REPLACE
                        || c.effectivePolicy() == CorrectionPolicy.ADD_TO_COLLECTION)
                .forEach(c -> authored.computeIfAbsent(c.qid(), ignored -> new ArrayList<>()).add(c));
        List<Addition> additions = new ArrayList<>();
        List<Replacement> replacements = new ArrayList<>();
        List<Fallback> fallbacks = new ArrayList<>();
        int withoutEvidence = 0;
        int unresolved = 0;
        for (var binding : bindings) {
            var target = binding.target();
            String path = target.fieldPath();
            var field = OwnedFieldSources.declaredField(model, target.className(), path);
            if (field == null || path.contains(".") || !field.collection()
                    || field.type() != domain.datasource.schema.FieldType.ENTITY
                    || field.entityClassName().isBlank()) {
                throw new IllegalArgumentException("Wikipedia links require a declared reference-list "
                        + "field, not " + target.className() + "." + path);
            }
            var groupTemplate = groups.template(target.className(), path);
            var statementLinks = InfoboxStatementLinks.of(model, field, binding);
            boolean preferred = WikipediaDatasourceProvider.prefersInfoboxStatementMap(binding);
            boolean fillsMissing = WikipediaDatasourceProvider.fillsMissingInfoboxStatement(binding);
            boolean retainedPublished = WikipediaDatasourceProvider.addsPublishedInfoboxLinks(binding);
            var targetClass = statementLinks != null ? statementLinks.objectClass(model)
                    : groupTemplate == null ? model.findClass(field.entityClassName())
                    : groupTemplate.memberClass(model);
            var reference = targetClass != null && targetClass.isReferenced()
                    ? DomainReference.ofReferencedClass(targetClass) : null;
            var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(binding));
            var sentence = WikipediaDatasourceProvider.articleSentenceLinks(binding);
            if (sentence != null && !sentence.configured()) {
                throw new IllegalArgumentException("Article sentence links require an owner QID, a section and a sentence prefix.");
            }
            String authoritative = WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(binding);
            if (preferred) WikipediaDatasourceProvider.infoboxOwnersForReview(binding).stream()
                    .filter(qid -> pool.stream().anyMatch(owner -> qid.equals(owner.qid())
                            && FieldSourceTargeting.applies(model, owner, model.findClass(target.className()), target)))
                    .forEach(qid -> log.accept(target.className() + " " + qid + "." + path
                            + " is reserved for review. The Wikipedia row does not replace its links."));
            if (!authoritative.isEmpty() && pool.stream().filter(owner ->
                    authoritative.equals(owner.qid()) && applies(model, owner, binding)).count() != 1) {
                return incomplete(target.className() + " " + authoritative + "." + path
                        + " — the authoritative row " + key + " requires exactly one loaded owner");
            }
            List<OwnerEvidence> rows = new ArrayList<>();
            for (var owner : pool) {
                context.cancellation().throwIfCancelled();
                if (!applies(model, owner, binding) || generated(model, owner, binding)
                        || retainedPublished && !owner.directClassNames().contains(target.className())
                        || sentence != null && !sentence.ownerQid().equals(owner.qid())) continue;
                boolean replace = preferred || !authoritative.isEmpty() && authoritative.equals(owner.qid());
                Evidence evidence;
                if (sentence != null) {
                    var article = owner.wikipediaArticle();
                    var selected = WikipediaSentenceLinks.select(article, sentence);
                    if (selected.size() > 1) {
                        var conflict = new Conflict(owner.getDisplayName() + " (" + owner.qid() + ")",
                                path, sentence.description(), evidenceUrl(article.document()), sentence.prefix(),
                                "more than one sentence matches this recipe", List.of());
                        if (reviews.prompt(conflict) != Review.SKIP) return awaiting(conflict);
                        continue;
                    }
                    evidence = selected.isEmpty() ? null : new Evidence(article.document(),
                            sentence.description(), selected.getFirst().links(), null, "");
                    if (evidence == null || evidence.links().isEmpty()) {
                        log.accept(owner.getDisplayName() + " (" + owner.qid() + ")." + path
                                + ": no member links in " + sentence.description()
                                + (article == null ? " (no Wikipedia article)" : " in " + evidenceUrl(article.document()))
                                + "; kept the existing group and members.");
                    }
                } else {
                    var infobox = owner.infoboxParameters();
                    var row = key == null || infobox == null ? null : infobox.renderedFragment(key);
                    evidence = row == null ? null : Evidence.infobox(infobox.document(), key, row);
                }
                var candidateLinks = evidence == null ? List.<Link>of()
                        : WikipediaLinkedReferenceResolver.fragmentLinks(
                                WikipediaDatasourceProvider.infoboxBuildLinks(binding, evidence.links())).stream()
                        .filter(link -> !preferred || isArticleName(link))
                        .toList();
                if (evidence == null || !replace && candidateLinks.isEmpty()) {
                    if (preferred) log.accept(owner.getDisplayName() + "." + path
                            + ": no Wikipedia row. Kept Wikidata relationships.");
                    else if (replace) return incomplete(owner, path, key, "the row is missing");
                    withoutEvidence++;
                    continue;
                }
                rows.add(new OwnerEvidence(owner, evidence, candidateLinks, replace));
            }
            if (rows.isEmpty()) continue;
            var bound = field.linkPopulationBound();
            var publication = reference == null || bound == null ? null : bound.resolve(targetClass);
            if ((reference != null || retainedPublished) && publication == null) {
                return new Result(ProjectBuild.State.INCOMPLETE, target.className() + "." + path
                        + " needs a published population for its links to " + field.entityClassName() + ".");
            }
            var resolvedTitles = publication == null && !fillsMissing && !preferred ? Map.<String, String>of()
                    : lookup.qidsByWikipediaTitles(rows.stream()
                            .flatMap(row -> row.links().stream())
                            .filter(link -> !preferred || resolver.retainedQid(link) == null)
                            .map(Link::targetTitle).distinct().toList()).execute(context);
            BiPredicate<Link, Viewable> compatible = (link, member) ->
                    member instanceof WikidataDynamicObject candidate
                            && FieldSourceTargeting.applies(model, candidate, targetClass, null);
            var preferredRows = new LinkedHashMap<OwnerEvidence, PreferredRow>();
            Map<String, WikidataApiClient.ApiStatement> excluded = Map.of();
            if (preferred) {
                for (var row : rows) {
                    var resolution = resolver.resolveOccurrences(row.links(), resolvedTitles, compatible);
                    var evidence = row.evidence();
                    var names = statementLinks.matchRow(evidence.text(), evidence.links(),
                            resolution.matches(), currentValues(row.owner(), path));
                    preferredRows.put(row, new PreferredRow(resolution, names));
                }
                var candidates = preferredRows.values().stream()
                        .filter(row -> row.links().unresolvedLinks().isEmpty() && row.links().ambiguities().isEmpty()
                                && row.names().unresolvedText().isEmpty())
                        .flatMap(row -> row.names().matches().stream())
                        .map(match -> match.candidate().getIdentifier()).toList();
                excluded = QualifierLoader.excludedValueTypes(WikidataAccess.api(context),
                        statementLinks.statement().statementSource().excludedTypeQids(), candidates, sink);
            }
            for (var row : rows) {
                context.cancellation().throwIfCancelled();
                var owner = row.owner();
                var evidence = row.evidence();
                var ownerEdits = authored.getOrDefault(owner.getIdentifier(), List.of()).stream()
                        .filter(c -> c.field().equals(path)
                                && (c.type() == null || c.type().equals(owner.identityTypeName())
                                    || owner.directClassNames().contains(c.type())))
                        .toList();
                if (preferred && !ownerEdits.isEmpty()) continue;
                if (fillsMissing) {
                    if (!ownerEdits.isEmpty() || fallbacks.stream().anyMatch(fallback ->
                            fallback.owner() == owner && fallback.field().equals(path))) continue;
                    var ids = row.links().stream()
                            .map(link -> resolvedTitles.getOrDefault(link.targetTitle(), ""))
                            .distinct().toList();
                    if (ids.size() == 1 && WikidataIds.isQid(ids.getFirst())) {
                        fallbacks.add(new Fallback(owner, path, evidence, statementLinks, ids.getFirst()));
                    } else {
                        unresolved++;
                        log.accept(owner.getDisplayName() + "." + path + " needs review: "
                                + evidence.location() + " does not identify one linked item in " + evidence.article());
                    }
                    continue;
                }
                var resolution = publication != null
                        ? WikipediaLinkedReferenceResolver.resolvePublished(
                                row.links(), resolvedTitles, reference, publication.qids())
                        : preferred ? preferredRows.get(row).links()
                        : statementLinks == null ? resolver.resolveDetailed(row.links(), lookup, context, compatible)
                        : resolver.resolveOccurrences(row.links(), lookup, context, compatible);
                unresolved += resolution.unresolvedLinks().size();
                if (retainedPublished && !resolution.unresolvedLinks().isEmpty()) {
                    var names = resolution.unresolvedLinks().stream()
                            .map(WikipediaLinkedReferenceResolver.Link::targetTitle).distinct().toList();
                    log.accept(owner.getDisplayName() + "." + path + " — needs review (no published card): "
                            + String.join(", ", names) + ". " + evidence.article() + ".");
                }
                var existing = groups.currentMembers(target.className(), owner, path, currentValues(owner, path));
                var current = statementLinks == null ? existing : statementLinks.objects(existing);
                if (row.replace()) {
                    if (!ownerEdits.isEmpty()) {
                        return incomplete(owner, path, key, "saved curation also sets this list");
                    }
                    if (!resolution.unresolvedLinks().isEmpty() || !resolution.ambiguities().isEmpty()) {
                        List<String> unresolvedTitles = new ArrayList<>(resolution.unresolvedLinks()
                                .stream().map(WikipediaLinkedReferenceResolver.Link::targetTitle).toList());
                        resolution.ambiguities().forEach(ambiguity ->
                                unresolvedTitles.add(ambiguity.link().targetTitle()));
                        String issue = "no unique loaded compatible target for " + String.join(", ", unresolvedTitles);
                        if (!preferred) return incomplete(owner, path, key, issue);
                        fallbackForReview(log, owner, path, evidence, issue);
                        continue;
                    }
                    var matching = resolution.matches();
                    if (preferred) {
                        var matchedRow = preferredRows.get(row).names();
                        if (!matchedRow.unresolvedText().isEmpty()) {
                            fallbackForReview(log, owner, path, evidence, "unresolved row text “"
                                    + matchedRow.unresolvedText() + "”");
                            continue;
                        }
                        matching = eligibleMatches(matchedRow.matches(), excluded, owner, path, log);
                    }
                    List<Viewable> exact = matching.stream().map(Match::candidate).distinct().toList();
                    if (exact.isEmpty()) {
                        if (!preferred) return incomplete(owner, path, key, "the row has no member links");
                        fallbackForReview(log, owner, path, evidence, "the row names no resolved items");
                        continue;
                    }
                    if (replacements.stream().anyMatch(replacement ->
                            replacement.owner() == owner && replacement.field().equals(path))) {
                        return incomplete(owner, path, key, "more than one row is configured to replace this list");
                    }
                    var setAside = current.stream().filter(Viewable.class::isInstance)
                            .map(Viewable.class::cast).filter(previous -> !contains(exact, previous))
                            .map(Viewable::getDisplayName).toList();
                    String previousSource = FieldSourceBindings.bindings(field, SourceBindingSlot.PRIMARY_FIELD_VALUE)
                            .stream().map(SourceBinding::recipe)
                            .filter(recipe -> "wikidata".equals(recipe.providerId()))
                            .map(recipe -> recipe.parameter("property")).filter(WikidataIds::isPid)
                            .findFirst().map(pid -> "https://www.wikidata.org/wiki/" + owner.qid() + "#" + pid)
                            .orElse("");
                    if (statementLinks != null) previousSource = "https://www.wikidata.org/wiki/"
                            + owner.qid() + "#" + statementLinks.statement().statementSource().propertyPid();
                    replacements.add(new Replacement(owner, target.className(), path, exact,
                            evidence.location(), evidence.article(), setAside, previousSource, statementLinks,
                            statementLinks == null ? List.of() : statementLinks.qualify(evidence.text(), matching)));
                    continue;
                }
                for (var match : resolution.matches()) {
                    if (contains(current, match.candidate())) continue;
                    if (rejects(ownerEdits, match.candidate())) {
                        var conflict = conflict(owner, path, evidence, match.link().targetTitle(),
                                "the addition contradicts a saved replacement for this field", List.of());
                        if (reviews.decide(owner, evidence, List.of(match.candidate()), conflict) != Review.SKIP) {
                            return awaiting(conflict);
                        }
                        continue;
                    }
                    additions.add(new Addition(owner, target.className(), path, match.candidate()));
                    log.accept(owner.getDisplayName() + " (" + owner.qid() + ")." + path
                            + ": matched " + match.candidate().getDisplayName() + " ("
                            + match.candidate().getIdentifier() + ") from " + evidence.article() + ".");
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
                        additions.add(new Addition(owner, target.className(), path, allowed.getFirst()));
                        continue;
                    }
                    var conflict = conflict(owner, path, evidence, ambiguity.link().targetTitle(),
                            allowed.isEmpty() ? "no compatible target agrees with the saved replacement"
                                    : "more than one compatible loaded instance has this QID: "
                                            + allowed.stream().map(value -> value.identityTypeName() + " "
                                                    + value.getIdentifier()).toList(), allowed);
                    int choice = reviews.decide(owner, evidence, ambiguity.candidates(), conflict);
                    if (choice == Review.STOP) return awaiting(conflict);
                    if (choice != Review.SKIP) additions.add(new Addition(owner, target.className(), path, allowed.get(choice)));
                }
            }
        }
        // Nothing is installed until the batch has passed the conflict checks.
        var qualifierIds = replacements.stream().flatMap(replacement -> replacement.qualified().stream())
                .map(InfoboxStatementLinks.Qualified::qualifierId).filter(WikidataIds::isQid).distinct().toList();
        var qualifiers = qualifierIds.isEmpty() ? Map.<String, WikidataApiClient.ApiEntity>of()
                : WikidataAccess.api(context).getEntities(qualifierIds, List.of(), sink.batchSink());
        var qualifierLabels = new LinkedHashMap<String, String>();
        qualifiers.forEach((qid, value) -> qualifierLabels.put(qid, value.label()));
        int changed = 0;
        var changedPaths = new java.util.LinkedHashSet<SourceExecutionPlan.Field>();
        for (var addition : additions) {
            if (replacements.stream().anyMatch(replacement ->
                    replacement.owner() == addition.owner()
                            && replacement.field().equals(addition.field()))) continue;
            var current = groups.currentMembers(addition.sourceClass(), addition.owner(), addition.field(),
                    currentValues(addition.owner(), addition.field()));
            if (contains(current, addition.member())) continue;
            var values = new ArrayList<>(current);
            values.add(addition.member());
            if (!groups.write(addition.sourceClass(), addition.owner(), addition.field(), values, null)) {
                addition.owner().put(addition.field(), values);
                changedPaths.add(new SourceExecutionPlan.Field(addition.sourceClass(), addition.field()));
            }
            changed++;
        }
        var changedFields = new java.util.LinkedHashSet<WikidataDynamicObject>();
        for (var replacement : replacements) {
            if (replacement.statements() != null) {
                var statements = replacement.statements();
                statements.replace(model, pool, replacement.owner(),
                        currentValues(replacement.owner(), replacement.field()), replacement.qualified(), qualifierLabels,
                        replacement.row(), replacement.article());
            } else if (!groups.write(replacement.sourceClass(), replacement.owner(), replacement.field(), replacement.members(), null)) {
                replacement.owner().put(replacement.field(), replacement.members());
                changedFields.add(replacement.owner());
                changedPaths.add(new SourceExecutionPlan.Field(replacement.sourceClass(), replacement.field()));
            }
            log.accept("Replaced " + replacement.owner().getDisplayName() + " ("
                    + replacement.owner().qid() + ")." + replacement.field() + " with "
                    + replacement.members().size() + " links from " + replacement.row()
                    + " in " + replacement.article() + ".");
            if (!replacement.setAside().isEmpty()) {
                log.accept(replacement.owner().getDisplayName() + " — "
                        + replacement.field()
                        + ": set aside " + String.join(", ", replacement.setAside())
                        + " because the cited Wikipedia row does not name them."
                        + (replacement.previousSource().isEmpty() ? ""
                            : " Wikidata claims: " + replacement.previousSource()));
            }
        }
        ModelInverts.refreshFrom(model, pool, changedPaths);
        WikidataRelationRouteCoverage.settle(changedFields);
        changed += applyFallbacks(model, pool, fallbacks, context, log);
        return new Result(ProjectBuild.State.CURRENT, "Wikipedia links: added " + changed
                + (replacements.isEmpty() ? "" : "; replaced " + replacements.size() + " owner list(s)")
                + "; " + withoutEvidence + " without the configured row or sentence; " + unresolved
                + " links with no eligible target", changed);
    }

    private static void fallbackForReview(Consumer<String> log, WikidataDynamicObject owner, String path,
                                          Evidence evidence, String issue) {
        log.accept(owner.getDisplayName() + "." + path + " needs review: " + issue + " in "
                + evidence.article() + ". Kept Wikidata relationships.");
    }

    private static boolean isArticleName(Link link) {
        return !NON_ARTICLE_TITLE.matcher(link.targetTitle()).find()
                && link.text().codePoints().anyMatch(Character::isLetter);
    }

    private static List<Match> eligibleMatches(List<Match> matches,
            Map<String, WikidataApiClient.ApiStatement> excluded, WikidataDynamicObject owner, String path,
            Consumer<String> log) {
        var eligible = new ArrayList<Match>();
        var noted = new HashSet<String>();
        for (var match : matches) {
            var id = match.candidate().getIdentifier();
            var excludedType = excluded.get(id);
            if (excludedType == null) {
                eligible.add(match);
            } else if (noted.add(id)) {
                log.accept(owner.getDisplayName() + "." + path + ": excluded " + match.candidate().getDisplayName()
                        + " (" + id + ") from the Wikipedia row because of its Wikidata type "
                        + excludedType.value() + " · "
                        + WikidataStatementSource.statementUrl(excludedType.id()));
            }
        }
        return eligible;
    }

    private static int applyFallbacks(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            List<Fallback> fallbacks, QueryContext context, Consumer<String> log) throws IOException {
        if (fallbacks.isEmpty()) return 0;
        var missing = new LinkedHashMap<String, List<String>>();
        for (var fallback : fallbacks) {
            if (!targets(model, pool, fallback).isEmpty()) continue;
            var name = fallback.statements().objectClass(model).className();
            var qids = missing.computeIfAbsent(name, ignored -> new ArrayList<>());
            if (!qids.contains(fallback.qid())) qids.add(fallback.qid());
        }
        if (!missing.isEmpty()) {
            var acquired = ProjectBuild.loadIdentities(model, missing, context);
            var loaded = acquired.result();
            try {
                if (acquired.status() != ProcessStatus.SUCCEEDED || loaded == null) {
                    context.cancellation().throwIfCancelled();
                    throw new IOException("Could not load the linked relationship targets: "
                            + acquired.summary(), acquired.error());
                }
                var combined = PoolCopy.appending(pool, loaded.dynamicObjects());
                pool.clear();
                pool.addAll(combined);
            } finally {
                if (loaded != null) loaded.runtime().close();
            }
        }
        int changed = 0;
        for (var fallback : fallbacks) {
            context.cancellation().throwIfCancelled();
            var owner = pool.stream().filter(fallback.owner()::equals).findFirst().orElseThrow();
            if (!currentValues(owner, fallback.field()).isEmpty()) continue;
            var matches = targets(model, pool, fallback);
            if (matches.size() != 1) {
                log.accept(owner.getDisplayName() + "." + fallback.field()
                        + " needs review: could not load one compatible instance for the link in "
                        + fallback.evidence().article());
                continue;
            }
            var member = matches.getFirst();
            fallback.statements().replace(model, pool, owner, List.of(),
                    List.of(new InfoboxStatementLinks.Qualified(member, "")), Map.of(),
                    fallback.evidence().location(), fallback.evidence().article());
            log.accept("Filled " + owner.getDisplayName() + "." + fallback.field()
                    + " with " + member.getDisplayName() + " from " + fallback.evidence().article() + ".");
            changed++;
        }
        return changed;
    }

    private static List<WikidataDynamicObject> targets(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, Fallback fallback) {
        var type = fallback.statements().objectClass(model);
        return pool.stream().filter(value -> fallback.qid().equals(value.qid())
                && FieldSourceTargeting.applies(model, value, type, null)).toList();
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
        String scope = WikipediaDatasourceProvider.infoboxOwnerScope(binding);
        return (scope.isEmpty() || scope.equals(owner.qid()))
                && !WikipediaDatasourceProvider.infoboxOwnersForReview(binding).contains(owner.qid())
                && FieldSourceTargeting.applies(model, owner, model.findClass(binding.target().className()),
                        binding.target())
                && (!WikipediaDatasourceProvider.fillsMissingInfoboxStatement(binding)
                    || currentValues(owner, binding.target().fieldPath()).isEmpty());
    }

    private static boolean generated(GeneratedProjectModel model, WikidataDynamicObject owner,
            SourceBinding binding) {
        return GeneratedGroups.manages(model, owner, binding.target().fieldPath());
    }

    private static List<Object> currentValues(WikidataDynamicObject owner, String field) {
        Object value = FieldAccess.getPath(owner, field);
        if (value == null) return List.of();
        if (value instanceof Collection<?> values) return new ArrayList<>(values);
        if (value instanceof Map<?, ?> entries) return new ArrayList<>(entries.keySet());
        if (value instanceof Viewable) return List.of(value);
        throw new IllegalStateException(owner.getDisplayName() + "." + field + " is not a collection");
    }

    private static boolean contains(List<?> current, Viewable candidate) {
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
        return candidate.getIdentifier().equals(correction.referenceIdentifier())
                && candidate.identityTypeName().equals(correction.referenceType());
    }

    private static Conflict conflict(WikidataDynamicObject owner, String field,
            Evidence evidence, String link, String reason, List<Viewable> choices) {
        return new Conflict(owner.getDisplayName() + " (" + owner.qid() + ")", field,
                evidence.location(), evidence.article(), link, reason, choices);
    }

    private static final class LinkReviews {
        private final GeneratedProjectModel model;
        private final ManualCuration curation;
        private final QueryContext context;
        private final Review reviewer;
        private final Consumer<String> log;
        private final Consumer<String> written;
        private final Map<InfoboxLinkDecision.Site, InfoboxLinkDecision> remembered = new LinkedHashMap<>();

        LinkReviews(GeneratedProjectModel model, ManualCuration curation, QueryContext context,
                    Consumer<String> log, Consumer<String> written, boolean readInfoboxDecisions) throws IOException {
            this.model = model;
            this.curation = curation;
            this.context = context;
            this.reviewer = context.optional(Review.class);
            this.log = log;
            this.written = written;
            if (readInfoboxDecisions) {
                curation.infoboxLinkDecisions().forEach(decision -> remembered.put(decision.site(), decision));
            }
        }

        int decide(WikidataDynamicObject owner, Evidence evidence, List<Viewable> candidates,
                   Conflict conflict) throws Exception {
            // #587 is about rendered infobox rows; the article-sentence recipe keeps its review.
            if (evidence.rowDigest() == null) return prompt(conflict);

            var site = new InfoboxLinkDecision.Site(identity(owner),
                    conflict.field(), conflict.row(), conflict.link());
            var choices = conflict.choices().stream().map(this::identity).toList();
            var proof = new InfoboxLinkDecision.Evidence(evidence.document().documentId(),
                    evidence.rowDigest(), sortedIdentities(candidates.stream().map(this::identity).toList()),
                    sortedIdentities(choices));
            var previous = remembered.get(site);
            if (previous != null && previous.evidence().equals(proof)) {
                log.accept(conflict.description() + " — reused the choice saved in " + curation.file().getPath());
                return previous.action() == InfoboxLinkDecision.Action.SKIP_LINK
                        ? Review.SKIP : choices.indexOf(previous.target());
            }

            int choice = prompt(conflict);
            if (choice != Review.STOP) {
                var decision = new InfoboxLinkDecision(site, proof, conflict.article(),
                        choice == Review.SKIP ? InfoboxLinkDecision.Action.SKIP_LINK
                                : InfoboxLinkDecision.Action.USE_TARGET,
                        choice == Review.SKIP ? null : choices.get(choice));
                log.accept("Saving the review of " + conflict.description() + " to " + curation.file().getPath());
                curation.saveInfoboxLinkDecision(decision);
                remembered.put(site, decision);
                written.accept(curation.file().getPath());
            }
            return choice;
        }

        private InfoboxLinkDecision.Instance identity(Viewable value) {
            String type = value.identityTypeName();
            var declared = model.findClass(type);
            return new InfoboxLinkDecision.Instance(declared == null ? type : declared.declarationId(),
                    value.getIdentifier());
        }

        private static List<InfoboxLinkDecision.Instance> sortedIdentities(
                List<InfoboxLinkDecision.Instance> values) {
            return values.stream().distinct().sorted(Comparator.comparing(InfoboxLinkDecision.Instance::type)
                    .thenComparing(InfoboxLinkDecision.Instance::id)).toList();
        }

        private int prompt(Conflict conflict) throws Exception {
            log.accept(conflict.description());
            if (reviewer == null) return Review.STOP;
            int decision = reviewer.decide(conflict);
            context.cancellation().throwIfCancelled();
            if (decision < Review.STOP || decision >= conflict.choices().size()) {
                throw new IllegalArgumentException("Invalid Wikipedia link review decision");
            }
            return decision;
        }
    }

    private static Result awaiting(Conflict conflict) {
        return new Result(ProjectBuild.State.AWAITING_DECISION, conflict.description()
                + ". Open Build project in the Workbench to review this link.");
    }
}
