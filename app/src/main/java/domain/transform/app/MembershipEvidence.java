package domain.transform.app;

import domain.config.FieldSourceBindings;
import domain.config.GeneratedFieldModel;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.graph.GraphTraversalDirection;
import domain.datasource.graph.RelationRoute;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataStatementSource;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Hidden;
import objectview.annotations.Label;
import objectview.field.LinkedTextSequence;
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
    @Hidden private final String id;
    @DisplayField private final LinkedTextSequence source;
    @Label("Member evidence") private final List<Member> members;

    private MembershipEvidence(String id, LinkedTextSequence source, List<Member> members) {
        this.id = id;
        this.source = source;
        this.members = List.copyOf(members);
    }

    @Override public String getIdentifier() { return id; }
    @Override public String getDisplayName() { return source.text(); }

    static List<MembershipEvidence> of(Viewable group, String groupClass,
            GeneratedFieldModel field, Collection<? extends Viewable> members) {
        if (!(group instanceof WikidataDynamicObject owner) || members.isEmpty()) return List.of();
        List<MembershipEvidence> evidence = new ArrayList<>();
        MembershipEvidence authority = authoritativeRow(owner, field, members);
        if (authority != null) evidence.add(authority);
        addWikidataRoutes(evidence, owner, groupClass, field, members, authority != null);
        return List.copyOf(evidence);
    }

    /** Explain what the saved artifacts establish, including a missing member list. */
    static String describeSources(Viewable group, String groupClass, GeneratedFieldModel field,
            Collection<? extends Viewable> members, List<MembershipEvidence> evidence) {
        if (!(group instanceof WikidataDynamicObject owner)) return "";
        var sources = new ArrayList<String>();
        var infobox = owner.infoboxParameters();
        for (var key : FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE)
                .stream().map(MembershipEvidence::memberRow).filter(Objects::nonNull)
                .distinct().toList()) {
            String rowName = "“" + key.parameter() + "”";
            var row = infobox == null ? null : infobox.renderedFragment(key);
            if (evidence.stream().anyMatch(item -> infobox != null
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
        if (wikidataRoutes(owner, field) != null) {
            var matches = routeMatches(owner, groupClass, field);
            var memberQids = members.stream().map(SourceIdentities::wikidataQid)
                    .filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());
            if (matches.stream().anyMatch(match ->
                    match.status() == WikidataRelationRouteMatch.Status.RETAINED
                            && memberQids.contains(match.terminal().qid()))) {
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

    private static SourceBinding wikidataRoutes(WikidataDynamicObject owner, GeneratedFieldModel field) {
        var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        return binding != null && WikidataDatasourceProvider.ID.equals(binding.recipe().providerId())
                && WikidataDatasourceProvider.RELATION_ROUTES.equals(binding.recipe().operationId())
                && WikidataIds.isQid(owner.qid()) ? binding : null;
    }

    private static List<WikidataRelationRouteMatch> routeMatches(WikidataDynamicObject owner,
            String groupClass, GeneratedFieldModel field) {
        return owner.wikidataRelationRouteMatches().stream()
                .filter(match -> match.ownerClass().equals(groupClass) && match.field().equals(field.name()))
                .toList();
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
                    new Member(match.candidate(), text(" — “" + match.link().text() + "”"))).toList();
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
        var routes = WikidataRelationRouteSpec.parse(
                binding.recipe().parameter(WikidataDatasourceProvider.ROUTES_PARAMETER)).routes();
        Map<String, List<String>> retained = new LinkedHashMap<>();
        for (var match : routeMatches(owner, groupClass, field)) {
            if (match.status() == WikidataRelationRouteMatch.Status.RETAINED) {
                retained.computeIfAbsent(match.routeId(), ignored -> new ArrayList<>())
                        .add(match.terminal().qid());
            }
        }
        List<WikidataStatementSource> statements = owner.wikidataStatementSources();
        for (var route : routes) {
            var terminals = retained.get(route.id());
            if (terminals == null || route.steps().size() != 1) continue;
            var step = route.steps().getFirst();
            String pid = step.relation().relationId();
            if (!WikidataIds.isPid(pid)) continue;
            boolean outgoing = step.direction() == GraphTraversalDirection.OUTGOING;
            String routeUrl = outgoing ? SourceIdentities.wikidataUrl(owner) + "#" + pid
                    : "https://www.wikidata.org/wiki/Property:" + pid;
            List<Member> supported = new ArrayList<>();
            for (Viewable member : members) {
                String qid = SourceIdentities.wikidataQid(member);
                if (qid == null || !terminals.contains(qid)) continue;
                List<LinkedTextSequence.Part> detail = new ArrayList<>();
                for (var statement : statements) {
                    if (!proves(statement, step, owner.qid(), qid)) continue;
                    String url = SourceIdentities.wikidataStatementPermalink(statement.statement());
                    if (url.isEmpty()) continue;
                    detail.add(text(detail.isEmpty() ? " — " : ", "));
                    detail.add(link("claim", url));
                }
                if (detail.isEmpty()) detail.add(text(" — " + route.label()));
                supported.add(new Member(member, detail.toArray(LinkedTextSequence.Part[]::new)));
            }
            if (!supported.isEmpty()) {
                evidence.add(new MembershipEvidence("wikidata:" + route.id(),
                        LinkedTextSequence.of(link("Wikidata — " + route.label() + " (" + pid + ")",
                                routeUrl), text(corroboration ? " (corroborating)" : "")), supported));
            }
        }
    }

    private static boolean proves(WikidataStatementSource statement, RelationRoute.Step step,
            String owner, String member) {
        boolean outgoing = step.direction() == GraphTraversalDirection.OUTGOING;
        return step.relation().relationId().equals(statement.property())
                && (outgoing ? owner : member).equals(statement.subject())
                && (outgoing ? member : owner).equals(statement.object())
                && !"deprecated".equals(statement.rank());
    }

    private static final class Member extends ViewableAdapter {
        @Hidden private final String id;
        @DisplayField private final LinkedTextSequence evidence;

        private Member(Viewable member, LinkedTextSequence.Part... detail) {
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
