package domain.enrichment;

import domain.config.DomainReference;
import objectview.Viewable;
import wikidata.WikidataIds;
import domain.runtime.WikidataDynamicObject;
import work.QueryContext;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** Resolves retained Wikipedia article links only to loaded, typed domain instances. */
public final class WikipediaLinkedReferenceResolver {
    public record Link(String text, String targetTitle, int start, int end) {
        public Link {
            text = clean(text);
            targetTitle = clean(targetTitle);
        }
    }

    public record Match(Viewable candidate, Link link) { }

    public record Ambiguity(Link link, List<Viewable> candidates) {
        public Ambiguity { candidates = List.copyOf(candidates); }
    }

    public record Resolution(List<Match> matches, int resolvedLinks, List<Link> unresolvedLinks,
                             List<Ambiguity> ambiguities) {
        public Resolution {
            matches = matches == null ? List.of() : List.copyOf(matches);
            unresolvedLinks = unresolvedLinks == null
                    ? List.of() : List.copyOf(unresolvedLinks);
            ambiguities = List.copyOf(ambiguities);
        }
    }

    record LinkResolution(
            Map<Link, Viewable> matches,
            int resolvedLinks,
            List<Link> unresolvedLinks, List<Ambiguity> ambiguities) {
        LinkResolution {
            matches = matches == null ? Map.of()
                    : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(matches));
            unresolvedLinks = unresolvedLinks == null
                    ? List.of() : List.copyOf(unresolvedLinks);
            ambiguities = List.copyOf(ambiguities);
        }
    }

    private final Map<String, List<Viewable>> byArticleTitle;
    private final Map<String, List<Viewable>> byQid;

    public WikipediaLinkedReferenceResolver(Collection<? extends Viewable> candidates) {
        LinkedHashMap<String, LinkedHashMap<String, Viewable>> qids = new LinkedHashMap<>();
        LinkedHashMap<String, java.util.ArrayList<Viewable>> titles = new LinkedHashMap<>();
        if (candidates != null) {
            for (Viewable candidate : candidates) {
                if (candidate == null || !WikidataIds.isQid(candidate.getIdentifier())) continue;
                qids.computeIfAbsent(candidate.getIdentifier(), ignored -> new LinkedHashMap<>())
                        .putIfAbsent(candidate.identityTypeName(), candidate);
                if (candidate instanceof WikidataDynamicObject wikidata) {
                    String title = domain.provenance.WikipediaCorrespondence.title(wikidata);
                    if (!title.isBlank()) {
                        titles.computeIfAbsent(key(title), ignored ->
                                new java.util.ArrayList<>()).add(candidate);
                    }
                }
            }
        }
        LinkedHashMap<String, List<Viewable>> immutable = new LinkedHashMap<>();
        titles.forEach((title, values) -> immutable.put(title, List.copyOf(values)));
        byArticleTitle = Map.copyOf(immutable);
        LinkedHashMap<String, List<Viewable>> typedQids = new LinkedHashMap<>();
        qids.forEach((qid, values) -> typedQids.put(qid, List.copyOf(values.values())));
        byQid = Map.copyOf(typedQids);
    }

    List<Match> resolve(List<Link> links, WikimediaEntityLookup lookup, QueryContext context)
            throws Exception {
        return resolve(links, lookup, context, (link, candidate) -> true);
    }

    List<Match> resolve(List<Link> links, WikimediaEntityLookup lookup, QueryContext context,
            java.util.function.BiPredicate<Link, Viewable> admissible)
            throws Exception {
        return resolveDetailed(links, lookup, context, admissible).matches();
    }

    public Resolution resolveDetailed(
            List<Link> links, WikimediaEntityLookup lookup, QueryContext context)
            throws Exception {
        return resolveDetailed(links, lookup, context, (link, candidate) -> true);
    }

    public Resolution resolveDetailed(
            List<Link> links, WikimediaEntityLookup lookup, QueryContext context,
            java.util.function.BiPredicate<Link, Viewable> admissible)
            throws Exception {
        LinkResolution each = resolveEachDetailed(links, lookup, context, admissible);
        return summarize(each);
    }

    /** Keep every occurrence when different parts of a source list can qualify the same item differently. */
    public Resolution resolveOccurrences(List<Link> links, WikimediaEntityLookup lookup, QueryContext context,
            java.util.function.BiPredicate<Link, Viewable> admissible) throws Exception {
        return occurrences(resolveEachDetailed(links, lookup, context, admissible));
    }

    public Resolution resolveOccurrences(List<Link> links, Map<String, String> resolvedTitles,
            BiPredicate<Link, Viewable> admissible) {
        return occurrences(resolveKnownLinks(links, resolvedTitles, admissible));
    }

    private static Resolution occurrences(LinkResolution each) {
        var matches = each.matches().entrySet().stream()
                .map(entry -> new Match(entry.getValue(), entry.getKey())).toList();
        return new Resolution(matches, each.resolvedLinks(), each.unresolvedLinks(), each.ambiguities());
    }

    /** Inspect retained links against retained article correspondences; never fetch redirects. */
    public Resolution resolveRetained(List<Link> links) {
        return resolveRetained(links, (link, candidate) -> true);
    }

    public Resolution resolveRetained(List<Link> links,
            java.util.function.BiPredicate<Link, Viewable> admissible) {
        return summarize(resolveKnownLinks(links, Map.of(), admissible));
    }

    private static Resolution summarize(LinkResolution each) {
        LinkedHashMap<String, Match> matches = new LinkedHashMap<>();
        each.matches().forEach((link, candidate) -> matches.putIfAbsent(
                candidate.getIdentifier(), new Match(candidate, link)));
        return new Resolution(List.copyOf(matches.values()), each.resolvedLinks(),
                each.unresolvedLinks(), each.ambiguities());
    }

    LinkResolution resolveEachDetailed(
            List<Link> links, WikimediaEntityLookup lookup, QueryContext context)
            throws Exception {
        return resolveEachDetailed(links, lookup, context, (link, candidate) -> true);
    }

    private LinkResolution resolveEachDetailed(
            List<Link> links, WikimediaEntityLookup lookup, QueryContext context,
            java.util.function.BiPredicate<Link, Viewable> admissible)
            throws Exception {
        if (links == null || links.isEmpty() || byQid.isEmpty() || lookup == null) {
            return resolveKnownLinks(links, Map.of(), admissible);
        }
        List<String> unresolved = links.stream().filter(java.util.Objects::nonNull)
                .filter(link -> !link.targetTitle().isBlank() && retainedQid(link) == null)
                .map(Link::targetTitle).distinct().toList();
        Map<String, String> resolved = unresolved.isEmpty() ? Map.of()
                : lookup.qidsByWikipediaTitles(unresolved).execute(context);
        return resolveKnownLinks(links, resolved, admissible);
    }

    /** The unique entity denoted by a retained article correspondence, not by its label. */
    public String retainedQid(Link link) {
        List<String> direct = byArticleTitle.getOrDefault(key(link.targetTitle()), List.of())
                .stream().map(Viewable::getIdentifier).distinct().toList();
        return direct.size() == 1 ? direct.getFirst() : null;
    }

    /** Loaded candidates for an identity already resolved from an article or a source claim. */
    public List<Viewable> candidates(String qid) {
        return qid == null ? List.of() : byQid.getOrDefault(qid, List.of());
    }

    /** Published QIDs supply identities for links. The referenced domain owns the cards. */
    public static Resolution resolvePublished(List<Link> links, Map<String, String> resolvedTitles,
                                               DomainReference target, Set<String> allowedQids) {
        return summarize(resolveLinks(links, link -> {
            String qid = resolvedTitles.get(link.targetTitle());
            return qid == null || !allowedQids.contains(qid) ? List.of()
                    : List.of(WikidataDynamicObject.domainReference(
                            qid, link.targetTitle().replace('_', ' '), target));
        }, (link, candidate) -> true));
    }

    private LinkResolution resolveKnownLinks(List<Link> links, Map<String, String> resolvedTitles,
                                             BiPredicate<Link, Viewable> admissible) {
        if (byQid.isEmpty()) {
            return new LinkResolution(Map.of(), 0, links == null ? List.of() : links, List.of());
        }
        return resolveLinks(links, link -> {
            String qid = retainedQid(link);
            return candidates(qid == null ? resolvedTitles.get(link.targetTitle()) : qid);
        }, admissible);
    }

    private static LinkResolution resolveLinks(List<Link> links, Function<Link, List<Viewable>> candidates,
                                               BiPredicate<Link, Viewable> admissible) {
        if (links == null || links.isEmpty()) {
            return new LinkResolution(Map.of(), 0,
                    links == null ? List.of() : links, List.of());
        }
        BiPredicate<Link, Viewable> accepts = admissible == null
                ? (link, candidate) -> true : admissible;
        LinkedHashMap<Link, Viewable> matches = new LinkedHashMap<>();
        int resolvedLinks = 0;
        java.util.ArrayList<Link> unresolvedLinks = new java.util.ArrayList<>();
        java.util.ArrayList<Ambiguity> ambiguities = new java.util.ArrayList<>();
        for (Link link : links) {
            if (link == null || link.targetTitle().isBlank()) continue;
            List<Viewable> choices = candidates.apply(link).stream()
                    .filter(candidate -> accepts.test(link, candidate)).toList();
            if (choices.size() == 1) {
                resolvedLinks++;
                matches.putIfAbsent(link, choices.getFirst());
            } else if (choices.size() > 1) {
                ambiguities.add(new Ambiguity(link, choices));
            } else {
                unresolvedLinks.add(link);
            }
        }
        return new LinkResolution(matches, resolvedLinks, unresolvedLinks, ambiguities);
    }

    static List<Link> introductionLinks(
            List<domain.datasource.evidence.ArticleIntroduction.Link> links) {
        return links == null ? List.of() : links.stream()
                .map(link -> new Link(link.text(), link.targetTitle(),
                        link.start(), link.end()))
                .toList();
    }

    public static List<Link> fragmentLinks(
            List<domain.datasource.evidence.WikipediaArticle.ArticleLink> links) {
        return links == null ? List.of() : links.stream()
                .map(link -> new Link(link.text(), link.targetTitle(),
                        link.start(), link.end()))
                .toList();
    }

    private static String key(String value) {
        return clean(value).replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
