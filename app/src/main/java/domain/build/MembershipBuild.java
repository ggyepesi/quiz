package domain.build;

import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.curation.ManualCuration;
import domain.curation.Corrections;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.evidence.WikipediaArticle;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.datasource.wikipedia.WikipediaSentenceLinks;
import domain.enrichment.WikipediaLinkedReferenceResolver;
import domain.membership.CorroboratedMembership;
import domain.membership.CorroboratedMembership.Assessment;
import domain.membership.CorroboratedMembership.Decision;
import domain.membership.CorroboratedMembership.Evidence;
import domain.membership.CorroboratedMembership.Identity;
import domain.membership.CorroboratedMembership.Kind;
import domain.membership.CorroboratedMembership.ReviewChoice;
import domain.membership.CorroboratedMembership.Rule;
import domain.membership.CorroboratedMembership.Site;
import domain.membership.CorroboratedMembership.SetAside;
import domain.membership.CorroboratedMembership.WikipediaSentenceList;
import domain.provenance.SourceIdentities;
import domain.provenance.WikidataStatementSource;
import domain.provenance.WikipediaSource;
import domain.provenance.WikipediaCorrespondence;
import domain.runtime.BuiltGroupMembership;
import domain.runtime.TemplateGroupSnapshot.InstanceRef;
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
                             Map<Identity, String> memberNames, Map<String, String> sourceNames,
                             WikipediaArticle usedArticle) {
        public Inspection(WikidataDynamicObject owner, Assessment assessment, String configuredClass,
                Map<Identity, String> memberNames, Map<String, String> sourceNames) {
            this(owner, assessment, configuredClass, memberNames, sourceNames, null);
        }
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
        return inspect(model, pool, List.of(), curation, context);
    }

    static List<Inspection> inspect(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            List<WikidataDynamicObject> savedOwners, ManualCuration curation, QueryContext context) throws IOException {
        return inspect(model, pool, SelectedSentences.read(model, savedOwners, curation), curation, context);
    }

    private static List<Inspection> inspect(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            SelectedSentences sentences, ManualCuration curation, QueryContext context) throws IOException {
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
            var curated = Corrections.authoritativeTargets(owners, curation.corrections(), field.name());
            for (var owner : owners) {
                context.cancellation().throwIfCancelled();
                if (!usesPolicy(model, configured, owner)) continue;
                var site = site(model, owner, field.name());
                if (curated.contains(owner)) {
                    result.add(new Inspection(owner, CorroboratedMembership.keptByCuration(site),
                            configured.owner().className(), names, Map.of()));
                    continue;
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
                    String evidenceKey = CorroboratedMembershipInputs.routeEvidenceKey(route);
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
                    String evidenceKey = CorroboratedMembershipInputs.rowEvidenceKey(key);
                    sourceNames.put(evidenceKey, CorroboratedMembershipInputs.sourceName(key));
                    var fragment = new WikipediaSentenceLinks.Sentence(row.text(), row.links());
                    evidence.add(wikipediaList(model, memberClass, owner, resolver, evidenceKey,
                            "the “" + key.parameter() + "” infobox row", box.document(), fragment));
                }
                WikipediaArticle usedArticle = null;
                var selected = sentences.choices().get(site);
                if (selected != null) {
                    usedArticle = sentences.articleFor(site, owner);
                    if (usedArticle == null && !owner.wikipediaArticleAnswered()) {
                        throw new IOException(owner.getDisplayName()
                                + ": the selected Wikipedia article has not been retained. "
                                + "Build can read the article; membership preview does not fetch it.");
                    }
                    if (usedArticle == null) {
                        throw new IOException(owner.getDisplayName()
                                + ": the group's Wikipedia article was checked and no longer exists, so the "
                                + "selected membership sentence cannot be read. Select another source or remove "
                                + "the sentence selection in Inspect retained membership sources.");
                    }
                    var sentence = usedArticle == null || !selected.documentId().equals(usedArticle.document().documentId())
                            ? null : WikipediaSentenceLinks.find(usedArticle, selected.contentKey());
                    if (sentence == null) {
                        throw new IOException(owner.getDisplayName()
                                + ": the selected Wikipedia membership sentence is missing or changed. "
                                + "Inspect retained membership sources and select the sentence again before building.");
                    }
                    try {
                        sentence = sentence.selecting(selected.approvedLinks());
                    } catch (IllegalArgumentException invalid) {
                        throw new IOException(owner.getDisplayName() + ": " + invalid.getMessage(), invalid);
                    }
                    String evidenceKey = CorroboratedMembershipInputs.SENTENCE_KEY;
                    sourceNames.put(evidenceKey, CorroboratedMembershipInputs.SENTENCE_NAME);
                    evidence.add(wikipediaList(model, memberClass, owner, resolver, evidenceKey,
                            "the selected sentence", usedArticle.document(), sentence));
                }
                result.add(new Inspection(owner, CorroboratedMembership.assess(site, evidence, known.get(site)),
                        configured.owner().className(),
                        names, Map.copyOf(sourceNames), usedArticle));
            }
        }
        return List.copyOf(result);
    }

    private record SelectedSentences(Map<Site, WikipediaSentenceList> choices,
            Map<Identity, WikipediaArticle> savedArticles) {
        static SelectedSentences read(GeneratedProjectModel model, List<WikidataDynamicObject> savedOwners,
                ManualCuration curation) throws IOException {
            var choices = new LinkedHashMap<Site, WikipediaSentenceList>();
            for (var sentence : curation.membershipSentenceLists()) choices.put(sentence.site(), sentence);
            var articles = new LinkedHashMap<Identity, WikipediaArticle>();
            if (!choices.isEmpty()) {
                for (var saved : savedOwners) {
                    if (saved.hasTypeStamp() && !saved.isPart() && saved.wikipediaArticle() != null) {
                        articles.putIfAbsent(identity(model, saved), saved.wikipediaArticle());
                    }
                }
            }
            return new SelectedSentences(choices, articles);
        }

        WikipediaArticle articleFor(Site site, WikidataDynamicObject owner) {
            if (owner.wikipediaArticle() != null || owner.wikipediaArticleAnswered()) {
                return owner.wikipediaArticle();
            }
            return savedArticles.get(site.owner());
        }

        List<WikidataDynamicObject> unreadOwners(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
                ManualCuration curation) {
            var unread = new LinkedHashSet<WikidataDynamicObject>();
            if (choices.isEmpty()) return List.of();
            var owners = pool.stream().filter(value -> !value.isPart() && value.hasTypeStamp()).toList();
            for (var configured : fields(model)) {
                String field = configured.field().name();
                var curated = Corrections.authoritativeTargets(owners, curation.corrections(), field);
                for (var owner : owners) {
                    if (curated.contains(owner) || owner.wikipediaArticleAnswered()
                            || !usesPolicy(model, configured, owner)) continue;
                    var site = site(model, owner, field);
                    if (choices.containsKey(site) && articleFor(site, owner) == null) unread.add(owner);
                }
            }
            return List.copyOf(unread);
        }
    }

    private static boolean usesPolicy(GeneratedProjectModel model, Field configured,
            WikidataDynamicObject owner) {
        return FieldSourceTargeting.applies(model, owner, configured.owner(), null)
                && !GeneratedGroups.manages(model, owner, configured.field().name());
    }

    private static Evidence wikipediaList(GeneratedProjectModel model, GeneratedClassModel memberClass,
            WikidataDynamicObject owner, WikipediaLinkedReferenceResolver resolver, String key, String location,
            domain.datasource.evidence.SourceDocument document, WikipediaSentenceLinks.Sentence fragment) throws IOException {
        var resolution = resolver.resolveRetained(WikipediaLinkedReferenceResolver.fragmentLinks(fragment.links()),
                (link, member) -> member instanceof WikidataDynamicObject target
                        && FieldSourceTargeting.applies(model, target, memberClass, null));
        if (!resolution.ambiguities().isEmpty()) {
            throw new IOException(owner.getDisplayName() + ": ambiguous retained member link in " + location);
        }
        var setAside = resolution.unresolvedLinks().stream().map(link -> new SetAside(
                link.text().isBlank() ? link.targetTitle() : link.text(),
                new WikipediaSource(link.targetTitle()).url())).toList();
        String url = WikipediaCorrespondence.revisionUrl(document);
        if (url.isBlank()) url = document.url();
        var members = resolution.matches().stream().map(match -> identity(model, match.candidate())).toList();
        return new Evidence(key, Kind.GROUP_LIST, origin(document.url()), fragment.contentKey(),
                members, url.isBlank() ? List.of() : List.of(url), setAside);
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
        var ref = InstanceRef.of(model, instance);
        return new Identity(ref.classId(), ref.id());
    }

    public static Site site(GeneratedProjectModel model, Viewable owner, String field) {
        return new Site(identity(model, owner), field);
    }

    static Result apply(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
                        List<WikidataDynamicObject> savedOwners,
                        ManualCuration curation, QueryContext context, Consumer<String> log,
                        Consumer<String> written, BuiltGroupMembership groups) throws Exception {
        List<Inspection> inspections;
        try {
            var sentences = SelectedSentences.read(model, savedOwners, curation);
            var unread = sentences.unreadOwners(model, pool, curation);
            if (!unread.isEmpty()) {
                var retained = WikipediaArticleAcquisition.retain(unread, context);
                log.accept(retained.summary());
                if (!retained.complete()) {
                    return new Result(ProjectBuild.State.INCOMPLETE, retained.problem());
                }
            }
            inspections = inspect(model, pool, sentences, curation, context);
        } catch (IOException incomplete) {
            return new Result(ProjectBuild.State.INCOMPLETE, incomplete.getMessage());
        }
        var byId = new LinkedHashMap<Identity, WikidataDynamicObject>();
        pool.stream().filter(instance -> !instance.isPart() && instance.hasTypeStamp())
                .forEach(instance -> byId.putIfAbsent(identity(model, instance), instance));
        record Chosen(Inspection inspection, Decision decision) { }
        var applied = new ArrayList<Chosen>();
        var retained = new java.util.IdentityHashMap<WikidataDynamicObject, WikipediaArticle>();
        int curated = 0;
        var reviewer = context.optional(Review.class);
        for (var inspection : inspections) {
            var assessment = inspection.assessment();
            String name = inspection.owner().getDisplayName() + "." + assessment.site().field();
            if (assessment.decision() != null && assessment.decision().rule() == Rule.CURATED) {
                log.accept(name + ": kept saved curation");
                curated++;
                continue;
            }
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
            applied.add(new Chosen(inspection, decision));
            if (inspection.usedArticle() != null && inspection.owner().wikipediaArticle() == null) {
                retained.put(inspection.owner(), inspection.usedArticle());
            }
        }
        for (var entry : applied) {
            Decision decision = entry.decision();
            var members = decision.members().stream().map(byId::get).map(Objects::requireNonNull).toList();
            String field = decision.site().field();
            if (!groups.write(entry.inspection().configuredClass(), entry.inspection().owner(), field, members, decision)) {
                throw new IllegalStateException("No group template for " + entry.inspection().configuredClass() + "." + field);
            }
            entry.inspection().owner().membershipDecision(field, null); // Supersede decisions stored on older source records.
        }
        retained.forEach((owner, article) -> owner.wikipediaArticleEvidence(article, true));
        return new Result(ProjectBuild.State.CURRENT, "Corroborated membership: " + applied.size()
                + " group source(s) decided; " + curated + " kept as saved curation.");
    }
}
