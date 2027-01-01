package domain.transform.app;

import domain.config.CorroboratedMembershipInputs;
import domain.config.FieldSourceBindings;
import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.config.GeneratedFieldModel;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.RelationRoute;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.membership.CorroboratedMembership;
import domain.membership.CorroboratedMembership.Decision;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Hidden;
import objectview.annotations.Label;
import objectview.field.LinkedTextSequence;
import objectview.field.RecordTypes;
import objectview.plan.TypeShape;
import wikidata.WikidataIds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static objectview.field.LinkedTextSequence.link;
import static objectview.field.LinkedTextSequence.reference;
import static objectview.field.LinkedTextSequence.text;

/** Read-only, versioned evidence for the existing member links of a configured group. */
final class MembershipEvidence extends ViewableAdapter {
    static final String TYPE = "MembershipEvidence";

    static {
        RecordTypes.declare(TYPE, TypeShape.ofClass(MembershipEvidence.class).fields());
        RecordTypes.declare(MemberEvidence.class.getSimpleName(), TypeShape.ofClass(MemberEvidence.class).fields());
    }

    @Hidden private final String id;
    @DisplayField private final LinkedTextSequence source;
    @Label("Member evidence") private final List<MemberEvidence> members;

    private MembershipEvidence(String id, LinkedTextSequence source, List<MemberEvidence> members) {
        this.id = id;
        this.source = source;
        this.members = List.copyOf(members);
    }

    @Override public String getIdentifier() { return id; }
    @Override public String getDisplayName() { return source.text(); }

    static List<MembershipEvidence> of(Viewable group, String groupClass,
            GeneratedFieldModel field, Collection<? extends Viewable> members) {
        return of(group, groupClass, field, members, null);
    }

    static List<MembershipEvidence> of(Viewable group, String groupClass,
            GeneratedFieldModel field, Collection<? extends Viewable> members, Decision built) {
        if (!(group instanceof WikidataDynamicObject owner)) return List.of();
        var decision = built == null ? owner.membershipDecisions().get(field.name()) : built;
        if (decision != null) return decision.evidence().stream()
                .map(item -> savedEvidence(owner, groupClass, field, item, members)).toList();
        if (members.isEmpty()) return List.of();
        List<MembershipEvidence> evidence = new ArrayList<>();
        MembershipEvidence authority = authoritativeRow(owner, field, members);
        if (authority != null) evidence.add(authority);
        addWikidataRoutes(evidence, owner, groupClass, field, members, authority != null);
        return List.copyOf(evidence);
    }

    static List<MembershipEvidence> reviewed(List<Correction> decisions, List<Viewable> members) {
        Map<List<LinkedTextSequence.Part>, Map<Viewable, MemberEvidence>> bySource = new LinkedHashMap<>();
        for (var decision : decisions) {
            if (decision.source() == null || decision.effectivePolicy() == CorrectionPolicy.REMOVE_FROM_COLLECTION) {
                continue;
            }
            var source = decision.source().recordLink();
            if (source == null) continue;
            var urls = source.urls();
            for (var member : members) {
                if (references(decision, member)) {
                    var supported = bySource.computeIfAbsent(source.parts(), ignored -> new LinkedHashMap<>());
                    supported.computeIfAbsent(member, value -> urls.isEmpty() ? new MemberEvidence(value)
                            : new MemberEvidence(value, text(" — "), link("Citation", urls.getFirst())));
                }
            }
        }
        var result = new ArrayList<MembershipEvidence>();
        bySource.forEach((source, supported) -> result.add(new MembershipEvidence(
                "reviewed:" + result.size(), LinkedTextSequence.of(source.toArray(LinkedTextSequence.Part[]::new)),
                List.copyOf(supported.values()))));
        return List.copyOf(result);
    }

    private static boolean references(Correction decision, Viewable member) {
        String type = member.identityTypeName();
        String id = member.getIdentifier();
        if (decision.value() instanceof List<?> values) {
            return values.stream().anyMatch(value -> value instanceof Map<?, ?> identity
                    && type.equals(identity.get("type")) && id.equals(identity.get("id")));
        }
        return id.equals(decision.value()) && type.equals(decision.referenceType());
    }

    /** Explain what the saved artifacts establish, including a missing member list. */
    static String describeSources(Viewable group, String groupClass, GeneratedFieldModel field,
            Collection<? extends Viewable> members, List<MembershipEvidence> evidence) {
        return describeSources(group, groupClass, field, members, evidence, null);
    }

    static String describeSources(Viewable group, String groupClass, GeneratedFieldModel field,
            Collection<? extends Viewable> members, List<MembershipEvidence> evidence, Decision built) {
        if (!(group instanceof WikidataDynamicObject owner)) return "";
        var decision = built == null ? owner.membershipDecisions().get(field.name()) : built;
        var sources = new ArrayList<String>();
        // A saved decision says which rule applied; the source checks still say what was found.
        if (decision != null) sources.add("Build membership evidence: " + decision.rule().label()
                + " (" + decision.members().size() + " members).");
        var infobox = owner.infoboxParameters();
        for (var key : FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .stream().map(MembershipEvidence::memberRow).filter(Objects::nonNull)
                .distinct().toList()) {
            String rowName = "“" + key.parameter() + "”";
            var row = infobox == null ? null : infobox.renderedFragment(key);
            boolean decided = decision != null && decision.evidence().stream().anyMatch(item ->
                    item.key().equals(CorroboratedMembershipInputs.rowEvidenceKey(key)));
            if (decided || evidence.stream().anyMatch(item -> infobox != null
                    && item.id.equals(infobox.document().versionId() + ":" + key))) {
                sources.add("Wikipedia: the " + rowName + " infobox row supplies the saved member list.");
            } else if (row != null) {
                sources.add("Wikipedia: the " + rowName + " infobox row "
                        + (WikipediaLinkedReferenceResolver.fragmentLinks(row.links()).isEmpty()
                                ? "has no member links." : "contains links, but no Wikipedia member list is recorded."));
            } else if (owner.renderedInfoboxAnswered()) {
                sources.add("Wikipedia: the saved infobox check found no " + rowName
                        + " row. This check does not cover article text or tables.");
            } else {
                sources.add("Wikipedia: no completed check of the " + rowName + " infobox row is recorded.");
            }
        }
        for (var binding : FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE)) {
            var sentence = WikipediaDatasourceProvider.articleSentenceLinks(binding);
            if (sentence == null || !sentence.configured() || !sentence.ownerQid().equals(owner.qid())) continue;
            if (!owner.wikipediaArticleAnswered() && owner.wikipediaArticle() == null) {
                sources.add("Wikipedia Build: no saved article check for " + sentence.description() + ".");
                continue;
            }
            var matches = WikipediaSentenceLinks.select(owner.wikipediaArticle(), sentence);
            if (matches.size() > 1) {
                sources.add("Wikipedia Build: more than one sentence matched " + sentence.description() + ".");
            } else {
                int links = matches.isEmpty() ? 0 : matches.getFirst().links().size();
                sources.add("Wikipedia Build: " + sentence.description() + " has "
                        + (links == 0 ? "no source links" : links + " source links") + ".");
            }
        }
        if (wikidataRoutes(owner, field) != null) {
            var matches = owner.wikidataRelationRouteMatches(groupClass, field.name());
            var memberQids = members.stream().map(SourceIdentities::wikidataQid)
                    .filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());
            boolean supportsMembers = decision == null
                    ? matches.stream().anyMatch(match -> match.status() == WikidataRelationRouteMatch.Status.RETAINED
                            && memberQids.contains(match.terminal().qid()))
                    : evidence.stream().anyMatch(item -> CorroboratedMembershipInputs.routeId(item.id) != null
                            && !item.members.isEmpty());
            if (supportsMembers) {
                sources.add("Wikidata: the configured relation routes support saved member links.");
            } else if (!matches.isEmpty()) {
                sources.add("Wikidata: the configured relation routes found candidates, "
                        + "but none are recorded as members of this group.");
            } else {
                sources.add("Wikidata: no member links are recorded for the configured relation routes.");
            }
        }
        if (sources.isEmpty()) return "";
        if (members.isEmpty()) sources.addFirst("No members in the saved group.");
        return String.join(" ", sources);
    }

    private static InfoboxParameters.Key memberRow(SourceBinding binding) {
        return InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(binding));
    }

    /**
     * A saved decision is explained with the same rendering as unsaved evidence: one source link
     * in the caption, and a route's per-member claims on the member rows they support.
     */
    private static MembershipEvidence savedEvidence(WikidataDynamicObject owner, String groupClass,
            GeneratedFieldModel field, CorroboratedMembership.Evidence evidence,
            Collection<? extends Viewable> members) {
        var ids = evidence.members().stream().map(CorroboratedMembership.Identity::id)
                .collect(java.util.stream.Collectors.toSet());
        var named = members.stream().filter(member -> ids.contains(member.getIdentifier())).toList();
        var caption = new ArrayList<LinkedTextSequence.Part>();
        List<MemberEvidence> supported;
        String routeId = CorroboratedMembershipInputs.routeId(evidence.key());
        var route = routeId == null ? null : routes(owner, field).stream()
                .filter(value -> value.id().equals(routeId)).findFirst().orElse(null);
        if (route != null) {
            caption.addAll(routeCaption(owner, route, false).parts());
            supported = routeMembers(owner, groupClass, field, route, named, false);
        } else {
            String name = CorroboratedMembershipInputs.wikipediaSourceName(evidence.key());
            caption.add(evidence.sources().size() == 1 ? link(name, evidence.sources().getFirst()) : text(name));
            supported = named.stream().map(MemberEvidence::new).toList();
        }
        if (!evidence.setAside().isEmpty()) {
            caption.add(text(" — set aside " + evidence.setAside().size() + ": "));
            boolean first = true;
            for (var skipped : evidence.setAside()) {
                if (!first) caption.add(text(", "));
                caption.add(link(skipped.label(), skipped.url()));
                first = false;
            }
        }
        return new MembershipEvidence(evidence.key(), LinkedTextSequence.of(
                caption.toArray(LinkedTextSequence.Part[]::new)), supported);
    }

    private static SourceBinding wikidataRoutes(WikidataDynamicObject owner, GeneratedFieldModel field) {
        var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        return binding != null && WikidataDatasourceProvider.ID.equals(binding.recipe().providerId())
                && WikidataDatasourceProvider.RELATION_ROUTES.equals(binding.recipe().operationId())
                && WikidataIds.isQid(owner.qid()) ? binding : null;
    }

    private static MembershipEvidence authoritativeRow(WikidataDynamicObject owner,
            GeneratedFieldModel field, Collection<? extends Viewable> members) {
        var infobox = owner.infoboxParameters();
        if (infobox == null) return null;
        String revisionUrl = WikipediaCorrespondence.revisionUrl(infobox.document());
        if (revisionUrl.isEmpty()) return null;
        for (var binding : FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE)) {
            if (!WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(binding)
                    || !owner.qid().equals(WikipediaDatasourceProvider
                            .authoritativeInfoboxOwnerQid(binding))) continue;
            var key = memberRow(binding);
            var row = key == null ? null : infobox.renderedFragment(key);
            if (row == null) continue;
            var resolution = new WikipediaLinkedReferenceResolver(members).resolveRetained(
                    WikipediaLinkedReferenceResolver.fragmentLinks(row.links()));
            // Do not attribute changed or partly resolved membership to the article.
            if (!resolution.ambiguities().isEmpty() || !resolution.unresolvedLinks().isEmpty()
                    || resolution.matches().size() != members.size()) continue;
            var supported = resolution.matches().stream().map(match ->
                    new MemberEvidence(match.candidate(), text(" — “" + match.link().text() + "”"))).toList();
            return new MembershipEvidence(infobox.document().versionId() + ":" + key,
                    LinkedTextSequence.of(link("Wikipedia — " + key.parameter() + " row",
                            revisionUrl), text(" (authoritative)")), supported);
        }
        return null;
    }

    private static void addWikidataRoutes(List<MembershipEvidence> evidence,
            WikidataDynamicObject owner, String groupClass, GeneratedFieldModel field,
            Collection<? extends Viewable> members, boolean corroboration) {
        var binding = wikidataRoutes(owner, field);
        if (binding == null) return;
        for (var route : routes(owner, field)) {
            var supported = routeMembers(owner, groupClass, field, route, members, true);
            if (!supported.isEmpty()) {
                evidence.add(new MembershipEvidence("wikidata:" + route.id(),
                        routeCaption(owner, route, corroboration), supported));
            }
        }
    }

    private static List<RelationRoute> routes(WikidataDynamicObject owner, GeneratedFieldModel field) {
        var binding = wikidataRoutes(owner, field);
        return binding == null ? List.of() : WikidataRelationRouteSpec.parse(
                binding.recipe().parameter(WikidataDatasourceProvider.ROUTES_PARAMETER)).routes();
    }

    /** The executor's own record: which route reached which member, and the statements that
     *  made that path true (#590). Nothing here re-derives a claim from properties. */
    private static List<MemberEvidence> routeMembers(WikidataDynamicObject owner, String groupClass,
            GeneratedFieldModel field, RelationRoute route, Collection<? extends Viewable> members,
            boolean retainedInSourceOnly) {
        Map<String, WikidataRelationRouteMatch> reached = new LinkedHashMap<>();
        for (var match : owner.wikidataRelationRouteMatches(groupClass, field.name())) {
            if (route.id().equals(match.routeId())
                    && (!retainedInSourceOnly || match.status() == WikidataRelationRouteMatch.Status.RETAINED)) {
                reached.putIfAbsent(match.terminal().qid(), match);
            }
        }
        List<MemberEvidence> supported = new ArrayList<>();
        for (Viewable member : members) {
            var match = reached.get(SourceIdentities.wikidataQid(member));
            if (match == null) continue;
            List<LinkedTextSequence.Part> detail = new ArrayList<>();
            for (String statement : match.statements()) {
                String url = SourceIdentities.wikidataStatementPermalink(statement);
                if (url.isEmpty()) continue;
                detail.add(text(detail.isEmpty() ? " — " : ", "));
                detail.add(link("claim", url));
            }
            if (detail.isEmpty()) detail.add(text(" — " + route.label()));
            supported.add(new MemberEvidence(member, detail.toArray(LinkedTextSequence.Part[]::new)));
        }
        return supported;
    }

    /** A one-property route names and links its property; a longer path links the owner. */
    private static LinkedTextSequence routeCaption(WikidataDynamicObject owner, RelationRoute route,
            boolean corroboration) {
        String pid = route.steps().size() == 1 ? route.steps().getFirst().relation().relationId() : "";
        boolean property = WikidataIds.isPid(pid);
        String url = !property ? SourceIdentities.wikidataUrl(owner)
                : route.steps().getFirst().direction() == GraphTraversalDirection.OUTGOING
                ? SourceIdentities.wikidataUrl(owner) + "#" + pid
                : "https://www.wikidata.org/wiki/Property:" + pid;
        return LinkedTextSequence.of(link("Wikidata — " + route.label()
                + (property ? " (" + pid + ")" : ""), url),
                text(corroboration ? " (corroborating)" : ""));
    }

    private static final class MemberEvidence extends ViewableAdapter {
        @Hidden private final String id;
        @DisplayField private final LinkedTextSequence evidence;

        private MemberEvidence(Viewable member, LinkedTextSequence.Part... detail) {
            id = member.identityTypeName() + ":" + member.getIdentifier();
            var parts = new ArrayList<LinkedTextSequence.Part>();
            parts.add(reference(member.getDisplayName(), member));
            parts.addAll(List.of(detail));
            evidence = LinkedTextSequence.of(parts.toArray(LinkedTextSequence.Part[]::new));
        }

        @Override public String getIdentifier() { return id; }
        @Override public String getDisplayName() { return evidence.text(); }
    }
}
