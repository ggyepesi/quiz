package domain.datasource.discovery;

import dataset.DomainStorage;
import domain.DomainModel;
import domain.DomainSchemas;
import domain.config.DomainReference;
import domain.config.EntityBound;
import domain.config.FieldSourceBindings;
import domain.config.GeneratedProjectModel;
import domain.config.OwnedFieldSources;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataRelationRouteMatch.Status;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.LinkedDomains;
import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldPath;
import objectview.field.FieldRef;
import objectview.field.LinkedTextSequence;
import objectview.field.TypedMapEntries;
import wikidata.QualifierCondition;
import wikidata.WikidataIds;
import wikidata.api.FactDemand.EntityMetadata;
import wikidata.api.WikidataApiClient;
import wikidata.api.WikidataApiClient.ApiEntity;
import wikidata.api.WikidataApiClient.ApiStatement;
import wikidata.explore.query.logical.StepGenerationLog;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Compares a stated relationship with saved cards. This query has no project effects. */
public final class FindGaps implements Query<FindGaps.Report> {
    private static final String INSTANCE_OF = "P31";
    private static final String SERIES_ORDINAL = "P1545";

    /** An outgoing Wikidata property and the class and field to compare. An empty field checks card coverage alone. */
    public record StatementScope(String property, String targetClass, String field) {
        public StatementScope {
            property = property.strip().toUpperCase(Locale.ROOT);
            if (!WikidataIds.isPid(property) || targetClass == null || targetClass.isBlank()) {
                throw new IllegalArgumentException("Choose a Wikidata property and a target class.");
            }
            field = field == null ? "" : field;
        }
    }

    public enum Finding {
        MISSING_CARD("Missing card"), MISSING_LINK("Missing link"), NEEDS_REVIEW("Needs review");

        private final String label;
        Finding(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public record Gap(Finding finding, Viewable owner, String target, String targetLabel, String targetClass,
                      String field, String position, LinkedTextSequence evidence, String reason) { }

    public record Report(int owners, int examined, int present, List<Gap> gaps) {
        public Report { gaps = List.copyOf(gaps); }
    }

    private record Candidate(WikidataDynamicObject owner, String target, String label, String targetClass,
                             String field, String position, LinkedTextSequence evidence, String route) { }

    private final DomainModel domain;
    private final GeneratedProjectModel model;
    private final String ownerClass;
    private final List<WikidataDynamicObject> owners;
    private final StatementScope statement;
    private final DomainStorage storage;

    public FindGaps(DomainModel domain, GeneratedProjectModel model, String ownerClass,
                    List<WikidataDynamicObject> owners, StatementScope statement, DomainStorage storage) {
        this.domain = domain;
        this.model = model;
        this.ownerClass = ownerClass;
        this.owners = List.copyOf(owners);
        this.statement = statement;
        this.storage = storage;
    }

    @Override public String purpose() { return "Find gaps"; }
    @Override public String skeleton() { return "Wikidata evidence → saved cards and links"; }
    @Override public int rowCount(Report report) { return report.gaps().size(); }
    @Override public Map<String, String> parameters() {
        var parameters = new LinkedHashMap<String, String>();
        parameters.put("Owner class", ownerClass);
        parameters.put("Selected cards", owners.stream().map(WikidataDynamicObject::getDisplayName).toList().toString());
        if (statement == null) parameters.put("Evidence", "Saved relation routes");
        else {
            parameters.put("Wikidata property", statement.property());
            parameters.put("Target class", statement.targetClass());
            if (!statement.field().isBlank()) parameters.put("Field", statement.field());
        }
        return parameters;
    }

    @Override public Report execute(QueryContext context) throws Exception {
        var candidates = statement == null ? routes() : statements(context);
        if (candidates.isEmpty()) return new Report(owners.size(), 0, 0, List.of());

        var targetIds = new LinkedHashSet<String>();
        candidates.forEach(candidate -> targetIds.add(candidate.target()));
        var saved = new HashMap<String, List<Viewable>>();
        for (var card : domain.instances()) {
            context.cancellation().throwIfCancelled();
            String id = SourceIdentities.wikidataQid(card);
            if (targetIds.contains(id)) saved.computeIfAbsent(id, ignored -> new ArrayList<>()).add(card);
        }

        var linked = linkedDomains(context, candidates);
        var facts = statement == null ? Map.<String, ApiEntity>of() : targetFacts(context, targetIds, saved);
        var labelIds = new LinkedHashSet<String>();
        if (statement == null) candidates.stream().filter(candidate -> !saved.containsKey(candidate.target()))
                .filter(candidate -> candidate.label().isBlank() || candidate.label().equals(candidate.target()))
                .forEach(candidate -> labelIds.add(candidate.target()));
        else facts.values().forEach(entity -> labelIds.addAll(entity.entityQids(INSTANCE_OF)));
        var labels = labels(context, labelIds);

        var gaps = new ArrayList<Gap>();
        for (var candidate : candidates) {
            context.cancellation().throwIfCancelled();
            var cards = saved.getOrDefault(candidate.target(), List.of());
            var reference = DomainReference.of(candidate.targetClass());
            Gap gap;
            if (reference.isPresent()) {
                var target = reference.get();
                if (linked.domain(target.domainName()).isEmpty()) {
                    gap = gap(candidate, candidate.label(), Finding.NEEDS_REVIEW,
                            linked.failure(target.domainName()).orElse("Could not check the saved cards in " + target.domainName() + "."));
                } else {
                    gap = compare(candidate, linked.find(target, candidate.target()).stream().toList(), List.of(),
                            facts.get(candidate.target()), labels);
                }
            } else {
                var compatible = cards.stream().filter(card -> domain.isInstanceOf(card, candidate.targetClass())).toList();
                gap = compare(candidate, compatible, cards, facts.get(candidate.target()), labels);
            }
            if (gap != null) gaps.add(gap);
        }
        return new Report(owners.size(), candidates.size(), candidates.size() - gaps.size(), gaps);
    }

    private LinkedDomains linkedDomains(QueryContext context, List<Candidate> candidates) throws Exception {
        if (storage == null || model == null || candidates.stream()
                .noneMatch(candidate -> DomainReference.of(candidate.targetClass()).isPresent())) return LinkedDomains.none();
        return context.step("Read cards saved by linked domains", "Saved domains", "Resolve configured references", Map.of(),
                step -> LinkedDomains.load(model, storage, null, LinkedDomains.none(), ignored -> { }));
    }

    private List<Candidate> routes() {
        var candidates = new ArrayList<Candidate>();
        for (var owner : owners) {
            var byField = new LinkedHashMap<List<String>, Candidate>();
            for (var match : owner.wikidataRelationRouteMatches()) {
                if (!ownerClass.equals(match.ownerClass()) && !domain.isInstanceOf(owner, match.ownerClass())) continue;
                if (!WikidataIds.isQid(match.terminal().qid())) continue;
                var leaf = DomainSchemas.resolve(domain, match.ownerClass(), match.field());
                String type = referenceTarget(leaf);
                var evidence = new ArrayList<LinkedTextSequence.Part>();
                for (String id : match.statements()) {
                    if (!evidence.isEmpty()) evidence.add(LinkedTextSequence.text(" · "));
                    evidence.add(LinkedTextSequence.link("Wikidata statement", SourceIdentities.wikidataStatementPermalink(id)));
                }
                if (evidence.isEmpty()) evidence.add(LinkedTextSequence.link("Reached Wikidata item", match.terminal().wikidataUrl()));
                String route = "The saved “" + match.route() + "” route reached this item. ";
                if (match.status() == Status.NOT_RETAINED) route += "The saved route records that the field left it out. ";
                else if (match.status() == Status.MATCHED) route += "The route has no recorded final field result. ";
                var candidate = new Candidate(owner, match.terminal().qid(), match.terminal().getDisplayName(), type, match.field(),
                        "", LinkedTextSequence.of(evidence.toArray(LinkedTextSequence.Part[]::new)), route);
                byField.merge(List.of(match.field(), type, candidate.target()), candidate, FindGaps::mergeRoutes);
            }
            candidates.addAll(byField.values());
        }
        return candidates;
    }

    private static Candidate mergeRoutes(Candidate first, Candidate second) {
        var evidence = new ArrayList<>(first.evidence().parts());
        for (var part : second.evidence().parts()) {
            if (!part.linked() || evidence.contains(part)) continue;
            evidence.add(LinkedTextSequence.text(" · "));
            evidence.add(part);
        }
        return new Candidate(first.owner(), first.target(), firstKnown(first.target(), first.label(), second.label()),
                first.targetClass(), first.field(), "", LinkedTextSequence.of(evidence.toArray(LinkedTextSequence.Part[]::new)),
                first.route().equals(second.route()) ? first.route() : first.route() + second.route());
    }

    private List<Candidate> statements(QueryContext context) throws Exception {
        var ids = owners.stream().map(WikidataDynamicObject::qid).filter(WikidataIds::isQid).distinct().toList();
        var byOwner = context.step("Read Wikidata statements for the selected cards", "Wikidata API",
                "Outgoing " + statement.property(), parameters(), step -> api(context).getStatements(ids,
                        statement.property(), List.of(SERIES_ORDINAL), StepGenerationLog.of(context, step).batchSink()));
        var result = new ArrayList<Candidate>();
        for (var owner : owners) {
            var best = QualifierCondition.select(byOwner.get(owner.qid()), null, ApiStatement::rank, ApiStatement::qualifiers);
            best.stream().filter(value -> WikidataIds.isQid(value.value()))
                    .sorted(Comparator.comparing(FindGaps::ordinalNumber, Comparator.nullsLast(Comparator.naturalOrder())))
                    .forEach(value -> {
                        String permalink = SourceIdentities.wikidataStatementPermalink(value.id());
                        if (permalink.isBlank()) permalink = SourceIdentities.wikidataUrl(owner) + "#" + statement.property();
                        result.add(new Candidate(owner, value.value(), "", statement.targetClass(), statement.field(),
                                ordinal(value), LinkedTextSequence.of(LinkedTextSequence.link("Wikidata statement", permalink)), ""));
                    });
        }
        return result;
    }

    private Map<String, ApiEntity> targetFacts(QueryContext context, Set<String> ids, Map<String, List<Viewable>> saved)
            throws Exception {
        var unknown = ids.stream().filter(id -> saved.getOrDefault(id, List.of()).stream()
                .noneMatch(card -> domain.isInstanceOf(card, statement.targetClass()))).toList();
        if (unknown.isEmpty()) return Map.of();
        return context.step("Check the Wikidata type and English article of targets without a matching card",
                "Wikidata API", "Labels, instance of and English Wikipedia sitelinks", Map.of(), step -> {
                    var result = api(context).getEntityClaimsPartial(unknown, List.of(INSTANCE_OF),
                            Set.of(EntityMetadata.LABEL, EntityMetadata.SITELINKS), StepGenerationLog.of(context, step).batchSink());
                    if (result.failedBatches() > 0) step.partial(result.unavailableQids().size() + " items unavailable");
                    return result.entities();
                });
    }

    private Map<String, ApiEntity> labels(QueryContext context, Set<String> ids) throws Exception {
        if (ids.isEmpty()) return Map.of();
        return context.step("Read Wikidata labels for the findings", "Wikidata API", "Item labels", Map.of(), step -> {
            var result = api(context).getEntitiesBestEffort(List.copyOf(ids), List.of(), Set.of(EntityMetadata.LABEL),
                    StepGenerationLog.of(context, step).batchSink());
            if (result.failedBatches() > 0) step.partial(result.unavailableQids().size() + " labels unavailable");
            return result.entities();
        });
    }

    private Gap compare(Candidate candidate, List<Viewable> compatible, List<Viewable> cards, ApiEntity fact,
                        Map<String, ApiEntity> labels) {
        String label = compatible.isEmpty()
                ? firstKnown(candidate.target(), candidate.label(), name(fact), name(labels.get(candidate.target())),
                        cards.isEmpty() ? "" : cards.getFirst().getDisplayName())
                : compatible.getFirst().getDisplayName();
        if (candidate.targetClass().isBlank()) {
            return gap(candidate, label, Finding.NEEDS_REVIEW, "The saved route's field no longer declares a target class.");
        }
        if (compatible.size() > 1) {
            return gap(candidate, label, Finding.NEEDS_REVIEW, "Several saved cards in " + candidate.targetClass()
                    + " share this Wikidata identity.");
        }
        if (compatible.isEmpty()) return missingCard(candidate, label, cards, fact, labels);
        if (!candidate.field().isBlank() && hasLink(candidate)) return null;

        String reason;
        if (!candidate.field().isBlank()) {
            reason = "The target card exists. " + candidate.field() + " has no link to it.";
        } else if (referenceFields(domain, ownerClass, candidate.targetClass()).isEmpty()) {
            reason = "The target card exists. " + ownerClass + " has no field for links to " + candidate.targetClass() + ".";
        } else {
            return gap(candidate, label, Finding.NEEDS_REVIEW, "The target card exists. Choose a field to check the link.");
        }
        return gap(candidate, label, Finding.MISSING_LINK, reason);
    }

    private Gap missingCard(Candidate candidate, String label, List<Viewable> cards, ApiEntity fact,
                            Map<String, ApiEntity> labels) {
        String absence = "There is no saved " + candidate.targetClass() + " card for this item.";
        var type = model == null ? null : model.findClass(candidate.targetClass());
        if (!candidate.route().isEmpty()) {
            var field = OwnedFieldSources.declaredField(model, ownerClass, candidate.field());
            var binding = field == null ? null : FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE);
            String rule = binding != null && WikidataDatasourceProvider.RELATION_ROUTES.equals(binding.recipe().operationId())
                    && Boolean.parseBoolean(binding.recipe().parameter(WikidataDatasourceProvider.EXISTING_MEMBERS_ONLY))
                    ? " The configured field only links to existing cards." : "";
            return gap(candidate, label, Finding.MISSING_CARD, candidate.route() + absence + rule);
        }
        if (type != null && fact != null && !fact.missing()) {
            EntityBound membership = type.effectiveMembership(model);
            var instanceTypes = fact.entityQids(INSTANCE_OF);
            if (membership.kind() == EntityBound.Kind.RELATION && INSTANCE_OF.equals(membership.relationPid())
                    && !membership.fromValues() && !membership.includeDescendants() && membership.qualifierCondition() == null
                    && !instanceTypes.isEmpty() && instanceTypes.stream().noneMatch(membership.qids()::contains)) {
                String types = String.join(", ", instanceTypes.stream().map(id -> firstKnown(id, name(labels.get(id)))).toList());
                return gap(candidate, label, Finding.NEEDS_REVIEW, absence + " Wikidata types this item as " + types
                        + ", outside the direct instance-of rule for " + candidate.targetClass() + ". Check the statement target.");
            }
            if (type.instanceMapping().requireSitelink() && (fact.enwikiTitle() == null || fact.enwikiTitle().isBlank())) {
                return gap(candidate, label, Finding.MISSING_CARD, absence + " The configured population requires an English "
                        + "Wikipedia article. Wikidata has no English article link for this item.");
            }
        }
        if (!cards.isEmpty()) {
            return gap(candidate, label, Finding.NEEDS_REVIEW, absence + " A saved card with this identity belongs to "
                    + String.join(", ", cards.stream().flatMap(card -> domain.directClasses(card).stream()).distinct().sorted().toList()) + ".");
        }
        String reason = fact == null ? " Wikidata type and article information was unavailable."
                : " The saved data does not show why the item was omitted.";
        return gap(candidate, label, Finding.MISSING_CARD, absence + reason);
    }

    private boolean hasLink(Candidate candidate) {
        Object value = FieldAccess.getPathValues(candidate.owner(), FieldPath.parse(candidate.field()),
                card -> domain.fieldSchema(domain.mostSpecificClass(card)));
        return containsLink(value, candidate.target(), candidate.targetClass());
    }

    private boolean containsLink(Object value, String id, String type) {
        if (value instanceof TypedMapEntries.Entry entry) return containsLink(entry.key(), id, type);
        if (value instanceof Viewable card) {
            return id.equals(SourceIdentities.wikidataQid(card)) && (domain.isInstanceOf(card, type)
                    || DomainReference.targetOf(card).map(DomainReference::qualifiedName).filter(type::equals).isPresent());
        }
        if (value instanceof Collection<?> values) return values.stream().anyMatch(item -> containsLink(item, id, type));
        if (value instanceof Map<?, ?> map) return map.keySet().stream().anyMatch(item -> containsLink(item, id, type));
        return false;
    }

    public static List<String> referenceFields(DomainModel domain, String ownerClass, String targetClass) {
        if (ownerClass == null || targetClass == null) return List.of();
        var schema = domain.fieldSchema(ownerClass);
        return schema == null ? List.of() : schema.fields().stream()
                .filter(field -> !field.structural() && field.role().domainValue())
                .filter(field -> domain.isSubclassOf(targetClass, referenceTarget(field)))
                .map(FieldRef::name).toList();
    }

    private static String referenceTarget(FieldRef field) {
        if (field == null) return "";
        if (!field.mapKeyType().isBlank()) return field.mapKeyType();
        return field.reference() && field.targetType() != null ? field.targetType() : "";
    }

    private static Gap gap(Candidate candidate, String label, Finding finding, String reason) {
        return new Gap(finding, candidate.owner(), candidate.target(), label, candidate.targetClass(), candidate.field(),
                candidate.position(), candidate.evidence(), reason);
    }

    private static String name(ApiEntity entity) { return entity == null ? "" : entity.label(); }

    private static String firstKnown(String id, String... names) {
        for (String name : names) if (name != null && !name.isBlank() && !name.equals(id)) return name;
        return id;
    }

    private static String ordinal(ApiStatement value) {
        return value.qualifier(SERIES_ORDINAL).stream().findFirst().orElse("");
    }

    private static BigInteger ordinalNumber(ApiStatement value) {
        String ordinal = ordinal(value);
        return ordinal.matches("[0-9]+") ? new BigInteger(ordinal) : null;
    }

    private static WikidataApiClient api(QueryContext context) {
        var supplied = context.optional(WikidataApiClient.class);
        return (supplied == null ? WikidataAccess.api(context).newRunClient() : supplied).cancellation(context.cancellation());
    }
}
