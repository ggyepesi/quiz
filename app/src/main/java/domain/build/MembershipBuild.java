package domain.build;

import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.curation.ManualCuration;
import domain.datasource.api.SourceEffect;
import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.membership.CorroboratedMembership;
import domain.membership.CorroboratedMembership.Assessment;
import domain.membership.CorroboratedMembership.Decision;
import domain.membership.CorroboratedMembership.Evidence;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Kind;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.membership.CorroboratedMembership.Site;
import domain.membership.CorroboratedMembership.SetAside;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataStatementSource;
import domain.provenance.WikipediaSource;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import work.QueryContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** The opted-in membership phase. Review and unattended Build read through the same preparation. */
public final class MembershipBuild {
    private MembershipBuild() { }

    @FunctionalInterface public interface Review {
        /** The index of a listed whole-list choice, or -1 to leave it for review. */
        int decide(GeneratedProjectModel model, Inspection inspection) throws Exception;
    }

    public record Inspection(WikidataDynamicObject owner, Assessment assessment, String configuredClass,
                             Map<Identity, String> memberNames, Map<String, String> sourceNames) {
        public String memberName(Identity member) { return memberNames.getOrDefault(member, "Unnamed member"); }
        public String sourceName(Evidence source) { return sourceNames.getOrDefault(source.key(), "Retained evidence"); }
    }

    public static Assessment saveChoice(ManualCuration curation, Assessment assessment, int answer)
            throws IOException {
        var choice = assessment.choose(answer);
        curation.saveMembershipReviewChoice(choice);
        return CorroboratedMembership.assess(assessment.site(), assessment.evidence(), choice);
    }
    record Result(ProjectBuild.State state, String message) { }
    private record Field(GeneratedClassModel owner, GeneratedFieldModel field) {
        @Override public String toString() { return owner.className() + "." + field.name(); }
    }

    public static boolean configured(GeneratedProjectModel model) {
        return !fields(model).isEmpty();
    }

    static Map<String, SourceEffect> effects(GeneratedProjectModel model) {
        var effects = new LinkedHashMap<String, SourceEffect>();
        for (var field : fields(model)) {
            effects.put(field.toString(), CorroboratedMembershipInputs.effect(field.field()));
        }
        return effects;
    }

    private static List<Field> fields(GeneratedProjectModel model) {
        return model.classes().stream().flatMap(owner -> owner.fields().stream()
                .filter(GeneratedFieldModel::corroboratedMembership).map(field -> new Field(owner, field))).toList();
    }

    public static boolean manages(GeneratedProjectModel model, String type, String field) {
        var owner = model.findClass(type);
        return owner != null && owner.effectiveFields(model).stream()
                .anyMatch(value -> value.name().equals(field) && value.corroboratedMembership());
    }

    /** A retained-evidence preview; does not acquire data, change instances or save a decision. */
    public static List<Inspection> inspect(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
                                           ManualCuration curation, QueryContext context) throws IOException {
        var known = new LinkedHashMap<Site, ReviewChoice>();
        for (var choice : curation.membershipReviewChoices()) known.put(choice.site(), choice);
        var owners = pool.stream().filter(value -> !value.isPart() && value.hasTypeStamp()).toList();
        var resolver = new WikipediaLinkedReferenceResolver(owners);
        var byQid = new LinkedHashMap<String, List<WikidataDynamicObject>>();
        var memberNames = new LinkedHashMap<Identity, String>();
        var statements = new LinkedHashMap<String, WikidataStatementSource>();
        for (var instance : owners) {
            String name = instance.getDisplayName();
            if (name != null && !name.isBlank() && !name.equals(instance.qid())) {
                memberNames.putIfAbsent(identity(model, instance), name);
            }
            var qid = SourceIdentities.wikidataQid(instance);
            if (qid != null) byQid.computeIfAbsent(qid, ignored -> new ArrayList<>()).add(instance);
            instance.wikidataStatementSources().forEach(statement -> statements.putIfAbsent(statement.statement(), statement));
        }
        var names = Map.copyOf(memberNames);

        List<Inspection> result = new ArrayList<>();
        for (var configured : fields(model)) {
            var field = configured.field();
            CorroboratedMembershipInputs inputs;
            try {
                inputs = CorroboratedMembershipInputs.resolve(model, configured.owner(), field);
            } catch (IllegalArgumentException invalid) {
                throw new IOException(configured + ": " + invalid.getMessage(), invalid);
            }
            var memberClass = inputs.memberClass();
            for (var owner : owners) {
                context.cancellation().throwIfCancelled();
                if (!FieldSourceTargeting.applies(model, owner, configured.owner(), null)) continue;
                if (curation.corrections().stream().anyMatch(correction -> correction.authoritative()
                        && field.name().equals(correction.field()) && owner.getIdentifier().equals(correction.qid())
                        && (correction.type() == null || owner.directClassNames().contains(correction.type())))) {
                    throw new IOException(owner.getDisplayName() + "." + field.name()
                            + " has a saved field correction; review or remove it before using corroborated membership");
                }
                var evidence = new ArrayList<Evidence>();
                var sourceNames = new LinkedHashMap<String, String>();
                var matches = owner.wikidataRelationRouteMatches(configured.owner().className(), field.name());
                for (var route : inputs.routes()) {
                    var reached = matches.stream().filter(match -> route.id().equals(match.routeId())).toList();
                    if (reached.isEmpty()) continue;
                    var members = new ArrayList<Identity>();
                    var setAside = new ArrayList<SetAside>();
                    var ids = new LinkedHashSet<String>();
                    for (var match : reached) {
                        var compatible = byQid.getOrDefault(match.terminal().qid(), List.of()).stream()
                                .filter(instance -> FieldSourceTargeting.applies(model, instance, memberClass, null))
                                .map(instance -> identity(model, instance)).distinct().toList();
                        if (compatible.size() > 1) throw new IOException(owner.getDisplayName()
                                + ": ambiguous typed route target " + match.terminal().qid());
                        members.addAll(compatible);
                        if (compatible.isEmpty()) setAside.add(new SetAside(
                                match.terminal().getDisplayName() + " (" + match.terminal().qid() + ")",
                                match.terminal().wikidataUrl()));
                        ids.addAll(match.statements());
                    }
                    var sources = ids.stream().sorted().map(statements::get).filter(Objects::nonNull).toList();
                    String origin = sharedReference(sources, ids.size());
                    String evidenceKey = "Wikidata route: " + route.id();
                    sourceNames.put(evidenceKey, CorroboratedMembershipInputs.sourceName(route));
                    evidence.add(new Evidence(evidenceKey, route.membershipClaimKind(),
                            origin, ids.stream().sorted().toList().toString(), members,
                            sources.stream().map(WikidataStatementSource::statementUrl).toList(),
                            setAside.stream().distinct().toList()));
                }
                for (var binding : inputs.rows()) {
                    var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(binding));
                    var box = owner.infoboxParameters();
                    var row = box == null ? null : box.renderedFragment(key);
                    if (row == null && !owner.renderedInfoboxAnswered()) {
                        throw new IOException(owner.getDisplayName() + ": " + key
                                + " was not read; retain it through Generate or Enrich before reviewing membership");
                    }
                    if (row == null) continue;
                    var rowLinks = WikipediaLinkedReferenceResolver.fragmentLinks(row.links());
                    var resolution = resolver.resolveRetained(rowLinks,
                            (link, member) -> member instanceof WikidataDynamicObject target
                                    && FieldSourceTargeting.applies(model, target, memberClass, null));
                    if (!resolution.ambiguities().isEmpty()) {
                        throw new IOException(owner.getDisplayName() + ": ambiguous retained member link in " + key);
                    }
                    var setAside = resolution.unresolvedLinks().stream().map(link -> new SetAside(
                            link.text().isBlank() ? link.targetTitle() : link.text(),
                            new WikipediaSource(link.targetTitle()).url())).toList();
                    String url = WikipediaCorrespondence.revisionUrl(box.document());
                    if (url.isBlank()) url = box.document().url();
                    var members = resolution.matches().stream().map(match -> identity(model, match.candidate())).toList();
                    // The retained fragment may be re-materialized with different link offsets.
                    // Only the displayed text and actual link destinations identify the list.
                    String content = ContentDigest.sha256(row.text().strip() + "\n"
                            + rowLinks.stream().map(link -> link.text().strip() + " → "
                                    + link.targetTitle().replace('_', ' ').strip()).toList()).encoded();
                    String evidenceKey = "Wikipedia row: " + key;
                    sourceNames.put(evidenceKey, CorroboratedMembershipInputs.sourceName(key));
                    evidence.add(new Evidence(evidenceKey, Kind.GROUP_LIST, origin(box.document().url()),
                            content, members, url.isBlank() ? List.of() : List.of(url), setAside));
                }
                var site = new Site(identity(model, owner), field.name());
                result.add(new Inspection(owner, CorroboratedMembership.assess(site, evidence, known.get(site)),
                        configured.owner().className(),
                        names, Map.copyOf(sourceNames)));
            }
        }
        return List.copyOf(result);
    }

    private static String sharedReference(List<WikidataStatementSource> statements, int expected) {
        if (expected == 0 || statements.size() != expected) return "";
        java.util.Set<String> common = null;
        for (var statement : statements) {
            var urls = new LinkedHashSet<String>();
            statement.references().forEach(ref -> ref.claims().getOrDefault("P854", List.of()).stream()
                    .map(MembershipBuild::origin).filter(url -> !url.isBlank()).forEach(urls::add));
            if (common == null) common = urls;
            else common.retainAll(urls);
        }
        return common != null && common.size() == 1 ? common.iterator().next() : "";
    }

    private static String origin(String url) {
        if (url == null) return "";
        String clean = url.split("#", 2)[0].strip();
        return clean.startsWith("https://") || clean.startsWith("http://") ? clean : "";
    }

    private static Identity identity(GeneratedProjectModel model, Viewable instance) {
        var type = model.findClass(instance.identityTypeName());
        return new Identity(type == null ? instance.identityTypeName() : type.declarationId(), instance.getIdentifier());
    }

    static Result apply(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
                        ManualCuration curation, QueryContext context, Consumer<String> log,
                        Consumer<String> written) throws Exception {
        List<Inspection> inspections;
        try {
            inspections = inspect(model, pool, curation, context);
        } catch (IOException incomplete) {
            return new Result(ProjectBuild.State.INCOMPLETE, incomplete.getMessage());
        }
        var byId = new LinkedHashMap<Identity, WikidataDynamicObject>();
        pool.stream().filter(instance -> !instance.isPart() && instance.hasTypeStamp())
                .forEach(instance -> byId.putIfAbsent(identity(model, instance), instance));
        var applied = new ArrayList<Map.Entry<WikidataDynamicObject, Decision>>();
        var reviewer = context.optional(Review.class);
        for (var inspection : inspections) {
            var assessment = inspection.assessment();
            String name = inspection.owner().getDisplayName() + "." + assessment.site().field();
            for (var source : assessment.evidence()) {
                if (!source.setAside().isEmpty()) log.accept(name + " — " + source.key()
                        + ": set aside " + source.setAside().size() + " link(s) without a compatible loaded member: "
                        + String.join(", ", source.setAside().stream().map(SetAside::label).toList()));
            }
            if (assessment.awaitingDecision()) {
                int answer = reviewer == null ? -1 : reviewer.decide(model, inspection);
                context.cancellation().throwIfCancelled();
                if (answer < 0) return new Result(ProjectBuild.State.AWAITING_DECISION,
                        name + ": " + assessment.reason() + " Open Build project to review the lists.");
                assessment = saveChoice(curation, assessment, answer);
                written.accept(curation.file().getPath());
            }
            var decision = assessment.decision();
            log.accept(name + ": " + decision.rule().label() + " (" + decision.members().size() + " members)");
            applied.add(Map.entry(inspection.owner(), decision));
        }
        for (var entry : applied) {
            Decision decision = entry.getValue();
            var members = decision.members().stream().map(byId::get).map(Objects::requireNonNull).toList();
            entry.getKey().put(decision.site().field(), members);
            entry.getKey().membershipDecision(decision.site().field(), decision);
        }
        WikidataRelationRouteCoverage.settle(applied.stream().map(Map.Entry::getKey).distinct().toList());
        return new Result(ProjectBuild.State.CURRENT, "Corroborated membership: " + applied.size() + " owner field(s) decided.");
    }
}
