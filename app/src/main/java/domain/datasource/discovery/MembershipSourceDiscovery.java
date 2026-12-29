package domain.datasource.discovery;

import domain.DomainModel;
import domain.build.MembershipBuild;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.GroupClassSpec;
import domain.config.GroupTemplate;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.evidence.SourceDocument;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.graph.RelationRoute;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.datasource.wikipedia.WikipediaTableRows;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.enrichment.WikipediaLinkedReferenceResolver.Resolution;
import domain.membership.CorroboratedMembership.WikipediaSentenceList;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataRelationRouteMatch;
import domain.provenance.WikidataSource;
import domain.provenance.WikidataStatementSource;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** One class-wide inspection of saved membership evidence. No provider or writer is used. */
public final class MembershipSourceDiscovery {
    private MembershipSourceDiscovery() { }

    public record Scope(String ownerClass, String field, String memberClass) {
        @Override public String toString() { return ownerClass + "." + field; }
    }

    public enum Retention {
        UNREAD("Not retained — use Enrich where configured"),
        EMPTY("Checked — no retained result"), RETAINED("Retained");
        private final String label;
        Retention(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public record Owner(Viewable instance, Retention infobox, Retention article) { }

    public record Route(RelationRoute route, Map<Viewable, List<WikidataRelationRouteMatch>> owners) {
        public Route {
            owners = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(owners));
        }
        public long reachedOwners() { return owners.values().stream().filter(matches -> !matches.isEmpty()).count(); }
    }

    public enum Location { INFOBOX_ROW, SECTION, SENTENCE, LIST, TABLE_COLUMN }

    public record LinkedEntity(String qid, Set<String> instanceOf) {
        public LinkedEntity { instanceOf = Set.copyOf(instanceOf); }
    }

    public record Occurrence(Viewable owner, Location kind, String location, String text,
                             String sourceUrl, Resolution links, Map<String, LinkedEntity> outsidePopulation,
                             WikipediaSentenceList sentenceList, List<WikipediaLinkedReferenceResolver.Link> sentenceLinks) {
        public Occurrence {
            outsidePopulation = Map.copyOf(outsidePopulation);
            sentenceLinks = List.copyOf(sentenceLinks);
        }
    }

    /** Observed overlap only; neither source is assumed to be an authoritative or complete list. */
    public record Comparison(Occurrence infobox, RelationRoute route, List<Viewable> inBoth,
                             List<Viewable> infoboxOnly, List<WikidataSource> routeOnly) { }

    public record Report(List<Owner> owners, List<Route> routes, List<Occurrence> infobox,
                         List<Occurrence> structures) {
        public Report {
            owners = List.copyOf(owners);
            routes = List.copyOf(routes);
            infobox = List.copyOf(infobox);
            structures = List.copyOf(structures);
        }

        /** Infobox occurrences by row label, rows with the most supported groups first. */
        public Map<String, List<Occurrence>> infoboxRows() {
            var byLabel = new LinkedHashMap<String, List<Occurrence>>();
            infobox.forEach(value -> byLabel.computeIfAbsent(value.location(), ignored -> new ArrayList<>()).add(value));
            var ordered = new LinkedHashMap<String, List<Occurrence>>();
            byLabel.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<String, List<Occurrence>>>comparingLong(
                            entry -> supported(entry.getValue())).reversed().thenComparing(Map.Entry::getKey))
                    .forEach(entry -> ordered.put(entry.getKey(), List.copyOf(entry.getValue())));
            return java.util.Collections.unmodifiableMap(ordered);
        }

        /** Occurrences whose links resolved to at least one compatible loaded member. */
        public static long supported(List<Occurrence> occurrences) {
            return occurrences.stream().filter(row -> !row.links().matches().isEmpty()).count();
        }

        public List<Comparison> comparisons() {
            List<Comparison> comparisons = new ArrayList<>();
            for (var row : infobox) {
                if (row.links().matches().isEmpty()) continue;
                var rowMembers = row.links().matches().stream().map(WikipediaLinkedReferenceResolver.Match::candidate)
                        .collect(Collectors.toMap(SourceIdentities::wikidataQid, value -> value,
                                (first, second) -> first, LinkedHashMap::new));
                for (var route : routes) {
                    var reached = route.owners().getOrDefault(row.owner(), List.of());
                    if (reached.isEmpty()) continue;
                    var terminals = reached.stream().map(WikidataRelationRouteMatch::terminal).distinct().toList();
                    var routeQids = terminals.stream().map(WikidataSource::qid).collect(Collectors.toSet());
                    comparisons.add(new Comparison(row, route.route(),
                            rowMembers.entrySet().stream().filter(entry -> routeQids.contains(entry.getKey()))
                                    .map(Map.Entry::getValue).toList(),
                            rowMembers.entrySet().stream().filter(entry -> !routeQids.contains(entry.getKey()))
                                    .map(Map.Entry::getValue).toList(),
                            terminals.stream().filter(terminal -> !rowMembers.containsKey(terminal.qid())).toList()));
                }
            }
            return List.copyOf(comparisons);
        }
    }

    public static List<Scope> scopes(GeneratedProjectModel model) {
        if (model == null) return List.of();
        var available = new ArrayList<Scope>();
        for (var type : model.classes()) {
            var group = GroupTemplate.forSource(model, type);
            var member = group == null ? null : group.memberClass(model);
            if (member == null) continue;
            type.effectiveFields(model).stream()
                    .filter(field -> field.name().equals(group.membersField()))
                    .filter(GroupClassSpec::acceptsMembersField).findFirst()
                    .ifPresent(field -> available.add(new Scope(type.className(), field.name(), member.className())));
        }
        return List.copyOf(available);
    }

    public static Report inspect(DomainModel domain, GeneratedProjectModel model, Scope scope) {
        var field = model.findClass(scope.ownerClass()).effectiveFields(model).stream()
                .filter(value -> value.name().equals(scope.field())).findFirst().orElseThrow();
        var binding = FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
        var configuredRoutes = binding == null || !WikidataDatasourceProvider.ID.equals(binding.recipe().providerId())
                || !WikidataDatasourceProvider.RELATION_ROUTES.equals(binding.recipe().operationId())
                ? List.<RelationRoute>of() : WikidataRelationRouteSpec.parse(
                        binding.recipe().parameter(WikidataDatasourceProvider.ROUTES_PARAMETER)).routes();
        var owners = new ArrayList<Owner>();
        var routes = new LinkedHashMap<RelationRoute, Map<Viewable, List<WikidataRelationRouteMatch>>>();
        configuredRoutes.forEach(route -> routes.put(route, new LinkedHashMap<>()));
        var infobox = new ArrayList<Occurrence>();
        var structures = new ArrayList<Occurrence>();
        var links = new WikipediaLinkedReferenceResolver(domain.instances());
        var knownTypes = domain.instances().stream().filter(WikidataDynamicObject.class::isInstance)
                .map(WikidataDynamicObject.class::cast).flatMap(value -> value.wikidataStatementSources().stream())
                .filter(statement -> "P31".equals(statement.property()) && wikidata.WikidataIds.isQid(statement.object()))
                .collect(Collectors.groupingBy(WikidataStatementSource::subject,
                        Collectors.mapping(WikidataStatementSource::object, Collectors.toSet())));
        var reader = new EvidenceReader(domain, model, scope, links, knownTypes);
        for (Viewable value : domain.instancesOf(scope.ownerClass())) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            var owner = value instanceof WikidataDynamicObject dynamic ? dynamic : null;
            var box = owner == null ? null : owner.infoboxParameters();
            var article = owner == null ? null : owner.wikipediaArticle();
            owners.add(new Owner(value,
                    retention(box != null && !box.renderedValues().isEmpty(),
                            owner != null && owner.renderedInfoboxAnswered()),
                    retention(article != null, owner != null && owner.wikipediaArticleAnswered())));
            var matches = owner == null ? List.<WikidataRelationRouteMatch>of()
                    : owner.wikidataRelationRouteMatches(scope.ownerClass(), scope.field());
            routes.forEach((route, byOwner) -> byOwner.put(value, matches.stream()
                    .filter(match -> route.id().equals(match.routeId())).toList()));
            if (box != null) box.renderedValues().forEach((label, row) ->
                    reader.add(infobox, value, Location.INFOBOX_ROW, label, row.text(), box.document(), row.links()));
            if (article != null) {
                article.sections().forEach(section ->
                        reader.section(structures, value, article.document(), section, ""));
            }
        }
        structures.sort(Comparator.<Occurrence>comparingInt(item -> item.links().matches().size()).reversed()
                .thenComparing(Occurrence::location));
        return new Report(owners, routes.entrySet().stream()
                .map(entry -> new Route(entry.getKey(), entry.getValue())).toList(), infobox, structures);
    }

    /** The report as diffable text: the artifact that shows what discovery measured. */
    public static String describe(Scope scope, Report report) {
        var text = new StringBuilder();
        Comparator<Viewable> byId = Comparator.comparing(Viewable::getIdentifier);
        text.append("== Owners of ").append(scope).append(" (").append(report.owners().size()).append(") ==\n");
        report.owners().stream().sorted(Comparator.comparing(Owner::instance, byId)).forEach(owner ->
                text.append(name(owner.instance())).append(" — infobox: ").append(owner.infobox())
                        .append("; article: ").append(owner.article()).append('\n'));
        text.append("== Wikidata routes ==\n");
        for (var route : report.routes()) {
            text.append(route.route().label()).append(" (").append(route.route().id()).append("): ")
                    .append(route.reachedOwners()).append(" of ").append(route.owners().size())
                    .append(" groups have saved matches\n");
        }
        text.append("== Wikipedia infobox rows ==\n");
        report.infoboxRows().forEach((label, rows) -> text.append(oneLine(label)).append(": ")
                .append(Report.supported(rows)).append(" of ").append(report.owners().size())
                .append(" groups have resolved compatible links; row retained for ")
                .append(rows.size()).append(" groups\n"));
        text.append("== Wikipedia article structures ==\n");
        report.structures().stream().sorted(Comparator.comparing(Occurrence::owner, byId)
                .thenComparing(Occurrence::location)).forEach(item ->
                text.append(name(item.owner())).append(" — ").append(item.kind()).append(' ')
                        .append(oneLine(item.location())).append(": ").append(counts(item)).append('\n'));
        text.append("== Source overlap (known links, not a decision) ==\n");
        report.comparisons().stream().sorted(Comparator.comparing((Comparison value) -> value.infobox().owner(), byId)
                .thenComparing(value -> value.infobox().location()).thenComparing(value -> value.route().id()))
                .forEach(value -> text.append(name(value.infobox().owner())).append(" — ")
                        .append(value.infobox().location()).append(" ↔ ").append(value.route().id()).append(": ")
                        .append(value.inBoth().size()).append(" shared, ").append(value.infoboxOnly().size())
                        .append(" infobox only, ").append(value.routeOnly().size()).append(" route only\n"));
        return text.toString();
    }

    private static String name(Viewable value) {
        return value.getIdentifier() + " " + oneLine(value.getDisplayName());
    }

    /** Retained captions may contain authored line breaks; one occurrence stays one line. */
    private static String oneLine(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    private static String counts(Occurrence item) {
        return item.links().matches().size() + " compatible, " + item.links().ambiguities().size()
                + " ambiguous, " + item.outsidePopulation().size() + " outside member class";
    }

    private static Retention retention(boolean retained, boolean answered) {
        return retained ? Retention.RETAINED : answered ? Retention.EMPTY : Retention.UNREAD;
    }

    private record EvidenceReader(DomainModel domain, GeneratedProjectModel model, Scope scope,
                                  WikipediaLinkedReferenceResolver resolver,
                                  Map<String, Set<String>> instanceOf) {
        void add(List<Occurrence> into, Viewable owner, Location kind, String location, String text,
                SourceDocument document, List<WikipediaArticle.ArticleLink> links) {
            add(into, owner, kind, location, text, document, links, null);
        }

        void add(List<Occurrence> into, Viewable owner, Location kind, String location, String text,
                SourceDocument document, List<WikipediaArticle.ArticleLink> links, WikipediaSentenceList sentenceList) {
            var sourceLinks = WikipediaLinkedReferenceResolver.fragmentLinks(links);
            var result = resolver.resolveRetained(sourceLinks,
                    (link, candidate) -> domain.isInstanceOf(candidate, scope.memberClass()));
            var outside = new LinkedHashMap<String, LinkedEntity>();
            for (var link : result.unresolvedLinks()) {
                String qid = resolver.retainedQid(link);
                if (qid != null) outside.put(link.targetTitle(), new LinkedEntity(qid, instanceOf.getOrDefault(qid, Set.of())));
            }
            if (kind != Location.INFOBOX_ROW && result.matches().isEmpty()
                    && result.ambiguities().isEmpty() && outside.isEmpty()) return;
            String url = WikipediaCorrespondence.revisionUrl(document);
            into.add(new Occurrence(owner, kind, location, text,
                    url.isEmpty() ? document.url() : url, result, outside, sentenceList,
                    sentenceList == null ? List.of() : sourceLinks));
        }

        void section(List<Occurrence> into, Viewable owner, SourceDocument document,
                WikipediaArticle.Section section, String parent) {
            String path = parent.isEmpty() ? section.heading() : parent + " > " + section.heading();
            // A section is measured by its own blocks; its subsections are their own locations,
            // so a parent never repeats (and outranks) the list or table that holds the links.
            add(into, owner, Location.SECTION, path, "", document,
                    section.blocks().stream().flatMap(block -> block.links().stream()).toList());
            for (var block : section.blocks()) {
                if (block.list() != null) list(into, owner, document, path, block.list());
                if (block.table() != null) {
                    var table = block.table();
                    String title = table.caption().isEmpty() ? table.getDisplayName() : table.caption();
                    for (var column : WikipediaTableRows.linkedColumns(table)) {
                        add(into, owner, Location.TABLE_COLUMN, path + " > " + title + " > " + column.column(),
                                "", document, column.links());
                    }
                }
                int number = 0;
                for (var sentence : WikipediaSentenceLinks.sentences(block)) {
                    add(into, owner, Location.SENTENCE, path + " > " + block.getDisplayName() + " > Sentence " + ++number,
                            sentence.text(), document, sentence.links(),
                            new WikipediaSentenceList(MembershipBuild.site(model, owner, scope.field()),
                                    document.documentId(), sentence.contentKey()));
                }
            }
            section.sections().forEach(child -> section(into, owner, document, child, path));
        }

        void list(List<Occurrence> into, Viewable owner, SourceDocument document,
                String parent, WikipediaArticle.ArticleList list) {
            String path = parent + " > " + list.getDisplayName();
            add(into, owner, Location.LIST, path, "", document,
                    list.items().stream().flatMap(item -> item.links().stream()).distinct().toList());
            for (var item : list.items()) {
                item.lists().forEach(child -> list(into, owner, document, path + " > " + item.getDisplayName(), child));
            }
        }
    }
}
