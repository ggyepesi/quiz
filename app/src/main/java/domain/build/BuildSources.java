package domain.build;

import dataset.DomainStorage;
import domain.config.BuildOperation;
import domain.config.ConfigurationReferenceInventory;
import domain.config.CorroboratedMembershipInputs;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;
import domain.config.MembershipPattern;
import domain.config.ModelSourceExecutionPlan;
import domain.curation.ManualCuration;
import domain.datasource.Datasources;
import domain.datasource.EntityRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.DatasourceOperation.ContributionMethod;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.SourceEffect;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceInputRequirement;
import domain.datasource.api.acquisition.PopulationRequest;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.membership.CorroboratedMembership.Kind;
import domain.membership.CorroboratedMembership.WikipediaSentenceList;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Another, read-only view of the saved configuration, with Build placements as details. */
public final class BuildSources {
    public static final String TITLE = "Datasource contributions";
    public static final String SAVED_CURATION = "Saved curation";

    private BuildSources() { }

    public enum Role {
        DISCOVERY("Finds instances of "),
        GROUPS("Finds groups for "),
        IDENTITY("Identifies "),
        VALUES("Fills values on "),
        LINKS("Links existing instances for "),
        CORRESPONDENCE("Supplies a source link for "),
        EVIDENCE("Supplies evidence for "),
        ON_DEMAND("Supplies an on-demand value for "),
        ADMISSION("Adds reviewed instances of ");

        private final String verb;
        Role(String verb) { this.verb = verb; }
    }

    /** One line of the compact view. It keeps the contributions, not just their captions. */
    public record Row(String source, String className, String role, List<Contribution> contributions) {
        public Row { contributions = List.copyOf(contributions); }

        public List<Item> items() {
            return contributions.stream().flatMap(contribution -> contribution.mappings().stream()
                    .map(mapping -> new Item(mapping, contribution.methodDescription()))).toList();
        }

        /** The role, naming the field when all its evidence is for one field ("Evidence for Members"). */
        public String label() {
            var targets = items().stream().map(item -> item.mapping().output()).distinct().toList();
            return targets.size() == 1 && targets.getFirst().startsWith(EVIDENCE_FOR)
                    ? "Evidence for " + targets.getFirst().substring(EVIDENCE_FOR.length()) : role;
        }

        public String how() {
            return contributions.stream().map(Contribution::methodDescription).distinct()
                    .collect(Collectors.joining("\n"));
        }

        public String when() {
            var byStage = new EnumMap<SourceEffect.Stage, LinkedHashSet<SourceEffect.Change>>(SourceEffect.Stage.class);
            items().forEach(item -> item.mapping().effect().activities().forEach(activity ->
                    byStage.computeIfAbsent(activity.stage(), ignored -> new LinkedHashSet<>())
                            .addAll(activity.changes())));
            return new SourceEffect("", byStage.entrySet().stream()
                    .map(entry -> new SourceEffect.Activity(entry.getKey(), List.copyOf(entry.getValue())))
                    .toList()).activitiesText();
        }
    }

    /** A mapping together with its own method, even when several share a compact row. */
    public record Item(Mapping mapping, String how) {
        public String caption(Function<String, String> names) {
            String input = readable(mapping.input(), names);
            // "evidence for Members" is said once by the row label, not repeated on every item.
            return mapping.output().isBlank() || mapping.output().startsWith(EVIDENCE_FOR)
                    ? input : mapping.output() + " ← " + input;
        }

        public String when() { return mapping.effect().activitiesText(); }
    }

    private static final List<String> ROLE_ORDER = List.of("Finds instances", "Finds groups", "Admitted by review",
            "Identity and names", "Fills fields", "Links existing instances", "Evidence", "On demand");

    /** The compact rows, merged by datasource, class and role, in reading order. */
    public static List<Row> rows(List<Source> sources) {
        var merged = new LinkedHashMap<List<String>, List<Contribution>>();
        for (var source : sources) {
            for (var contribution : source.contributions()) {
                merged.computeIfAbsent(List.of(source.name(), contribution.className(), role(contribution)),
                        ignored -> new ArrayList<>()).add(contribution);
            }
        }
        var classOrder = new ArrayList<String>();
        merged.keySet().forEach(key -> { if (!classOrder.contains(key.get(1))) classOrder.add(key.get(1)); });
        var sourceOrder = sources.stream().map(Source::name).distinct().toList();
        return merged.entrySet().stream().map(entry -> new Row(entry.getKey().get(0), entry.getKey().get(1),
                        entry.getKey().get(2), entry.getValue()))
                .sorted(Comparator.<Row>comparingInt(row -> sourceOrder.indexOf(row.source()))
                        .thenComparingInt(row -> classOrder.indexOf(row.className()))
                        .thenComparingInt(row -> ROLE_ORDER.indexOf(row.role())))
                .toList();
    }

    private static String role(Contribution contribution) {
        return switch (contribution.role()) {
            case DISCOVERY -> "Finds instances";
            case GROUPS -> "Finds groups";
            case IDENTITY, CORRESPONDENCE -> "Identity and names";
            case VALUES -> contribution.mappings().stream().allMatch(mapping -> mapping.source() != null
                    && mapping.source().target().scope() == BindingScope.CLASS_NAMES)
                    ? "Identity and names" : "Fills fields";
            case LINKS -> "Links existing instances";
            case EVIDENCE -> "Evidence";
            case ON_DEMAND -> "On demand";
            case ADMISSION -> "Admitted by review";
        };
    }

    private static final java.util.regex.Pattern TABLE =
            java.util.regex.Pattern.compile("section ‘([^’]*)’[^;]*?(?:, owner (Q\\d+))?$");
    private static final java.util.regex.Pattern QID = java.util.regex.Pattern.compile("\\b(Q\\d+)\\b");

    /** Names instead of identifiers: a table by its own heading, an instance by its label. */
    private static final String EVIDENCE_FOR = "evidence for ";

    public static String readable(String text, java.util.function.Function<String, String> names) {
        var table = TABLE.matcher(text);
        if (text.contains("Wikipedia table") && table.find()) {
            String[] path = table.group(1).split(" > ");
            text = "table “" + path[path.length - 1] + "”" + (table.group(2) == null ? "" : " for " + table.group(2));
        }
        return withSavedLabels(text, names);
    }

    static String withSavedLabels(String text, java.util.function.Function<String, String> names) {
        return QID.matcher(text).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(
                names.apply(match.group(1))));
    }

    /** Labels of the saved instances, so the view can name them; empty when nothing is saved. */
    public static Map<String, String> savedLabels(GeneratedProjectModel model, DomainStorage storage) {
        var snapshot = storage.snapshotFile(model.name());
        if (!snapshot.isFile()) return Map.of();
        try {
            var labels = new LinkedHashMap<String, String>();
            for (var object : ProjectLoad.project(model, storage, snapshot).objects()) {
                String qid = object.qid(), label = object.getDisplayName();
                if (!qid.isBlank() && label != null && !label.isBlank() && !label.equals(qid)) {
                    labels.putIfAbsent(qid, label);
                }
            }
            return Map.copyOf(labels);
        } catch (Exception unreadable) {
            return Map.of();
        }
    }

    public record Placement(String step, SourceEffect.Stage stage, boolean groups) {
        public Placement(String step, SourceEffect.Stage stage) { this(step, stage, false); }
        public String description() { return step; }
    }

    /** A mapping retains its authored site, or the compiled binding for derived declarations. */
    public record Mapping(SourceExecutionPlan.Step source, ConfigurationReferenceInventory.BindingSite site,
                          String input, String output, String target, String fieldPath, String configuredAt,
                          SourceEffect effect, List<ConfigurationElement> settings,
                          List<ConfigurationReferenceInventory.Reference> references,
                          List<Placement> placements, ProjectBuild.ReviewedInput reviewed) {
        public Mapping {
            settings = List.copyOf(settings);
            references = List.copyOf(references);
            placements = List.copyOf(placements);
        }

        public String summary() {
            return output.isBlank() ? input : input + " → " + output;
        }

        public List<String> referencedInputs() {
            return references.stream().map(ref -> {
                var target = ref.target();
                return target.kind() == ConfigurationReferenceInventory.SiteKind.DATASOURCE_INPUT
                        ? target.className() + " — " + target.displayName()
                        : ref.role() + ": " + target.displayName();
            }).distinct().toList();
        }

        public String buildPlacement() {
            if (placements.isEmpty()) {
                if (!reviewOnly()) return "Not scheduled for this Build";
                return effect.runsDuring().contains(SourceEffect.Stage.ENRICH)
                        ? "Enrich retains evidence; changes need review" : "Find data review only";
            }
            return placements.stream().map(Placement::description).distinct().collect(Collectors.joining("; "));
        }

        private boolean reviewOnly() {
            var stages = effect.runsDuring();
            return stages.contains(SourceEffect.Stage.FIND_DATA)
                    && !stages.contains(SourceEffect.Stage.GENERATE) && !stages.contains(SourceEffect.Stage.BUILD);
        }
    }

    public record Contribution(String className, String target, Role role, ContributionMethod method,
                               List<SourceInputRequirement> inputs, List<Mapping> mappings) {
        public Contribution {
            inputs = List.copyOf(inputs);
            mappings = List.copyOf(mappings);
        }

        public String caption() { return role.verb + target + " — " + method.name(); }

        public String how() {
            return role == Role.DISCOVERY
                    ? methodDescription() + " Selection: " + mappingSummaries() + "." : methodDescription();
        }

        String methodDescription() {
            var article = inputs.stream().filter(input ->
                    input.kind() == SourceInputRequirement.Kind.ARTICLE_CORRESPONDENCE).findFirst();
            if (article.isEmpty()) return method.how();
            String link = "Follows the Wikipedia article link";
            if (article.get().sourceId().equals(EntityRef.WIKIDATA)) {
                link += " supplied by Wikidata";
            }
            return link + ". " + method.how();
        }

        private String mappingSummaries() {
            return mappings.stream().map(Mapping::summary).distinct().collect(Collectors.joining("; "));
        }

        public String provides() {
            if (role == Role.DISCOVERY) return "Candidate instances of " + target + ".";
            if (role == Role.VALUES && mappings.stream().noneMatch(mapping -> mapping.output().isBlank())
                    && mappings.stream().map(mapping -> mapping.source().operation().id()).distinct().count() == 1) {
                return mappings.stream().map(Mapping::output).distinct().collect(Collectors.joining(", "));
            }
            String summary = mappingSummaries();
            if (mappings.stream().allMatch(Mapping::reviewOnly)) return summary + " (changes need review)";
            if (role == Role.EVIDENCE) {
                var buildChanges = mappings.stream().filter(mapping -> mapping.source() != null).flatMap(mapping -> mapping.effect().at(SourceEffect.Stage.BUILD).stream())
                        .map(SourceEffect::changesText).distinct().collect(Collectors.joining("; "));
                if (!buildChanges.isBlank()) return summary + ". During Build: " + buildChanges + ".";
            }
            return summary;
        }
    }

    /** A local input does not masquerade as a registered external datasource. */
    public record Source(DatasourceProvider provider, String name, List<Contribution> contributions) {
        public Source { contributions = List.copyOf(contributions); }

        public boolean scheduled() {
            return contributions.stream().flatMap(c -> c.mappings().stream())
                    .anyMatch(m -> !m.placements().isEmpty());
        }
    }

    private record Group(String className, String target, Role role, ContributionMethod method,
                         List<SourceInputRequirement> inputs) {
        Contribution contribution(List<Mapping> mappings) {
            return new Contribution(className, target, role, method, inputs, mappings);
        }
    }

    private record SourceKey(DatasourceProvider provider, String title) { }

    /** Saved, instance-specific source choices supplement the class and field declarations. */
    public static List<Source> saved(GeneratedProjectModel model, DomainStorage storage) throws Exception {
        var curation = ManualCuration.forSnapshot(storage.snapshotFile(model.name()));
        return of(model, ProjectBuild.plan(model, storage), curation.membershipSentenceLists());
    }

    public static List<Source> of(GeneratedProjectModel model, List<ProjectBuild.Step> buildPlan) {
        return of(model, buildPlan, List.of());
    }

    private static List<Source> of(GeneratedProjectModel model, List<ProjectBuild.Step> buildPlan,
                                  List<WikipediaSentenceList> selectedSentences) {
        var registry = Datasources.standard();
        var plan = ModelSourceExecutionPlan.compileStored(model, registry);
        var inventory = ConfigurationReferenceInventory.of(model, registry);
        var sites = inventory.bindingSites().stream().collect(Collectors.groupingBy(
                ConfigurationReferenceInventory.BindingSite::binding, Collectors.toCollection(ArrayDeque::new)));
        var placements = buildPlacements(model, buildPlan);
        Map<SourceKey, Map<Group, List<Mapping>>> sources = new LinkedHashMap<>();
        for (var step : plan.steps()) {
            var provider = registry.provider(step.recipe().providerId()).orElseThrow();
            var target = step.target();
            var scope = target.scope();
            var owner = model.findClass(target.className());
            // These declarations name the derived instances, not a population of the base itself.
            if ((scope == BindingScope.CLASS_IDENTITY || scope == BindingScope.CLASS_NAMES)
                    && MembershipPattern.superclassOnlyInConfiguration(owner, model)) continue;
            var operation = step.operation();
            var role = role(step);
            var inputs = step.prepared().inputRequirements();
            var authoredSites = sites.get(step.binding());
            var site = authoredSites == null ? null : authoredSites.pollFirst();
            var field = target.fieldPath();
            boolean groupMembers = scope == BindingScope.FIELD_VALUE && GroupTemplate.suppliesMembers(model, owner, field);
            String contributionTarget = groupMembers ? target.description() : target.className();
            if (!groupMembers && target.contextual()) {
                contributionTarget += " (when produced by " + target.contextClassName() + "."
                        + target.contextFieldPath() + ")";
            }
            var group = new Group(target.className(), contributionTarget, role,
                    operation.contributionMethod(), inputs);
            var refs = site == null ? List.<ConfigurationReferenceInventory.Reference>of()
                    : inventory.from(site.bindingSite()).stream().filter(reference ->
                            switch (reference.relation()) {
                                case DATASOURCE_RECIPE_CLASS, DATASOURCE_RECIPE_FIELD,
                                     DATASOURCE_RECIPE_TEXT_SOURCE, DATASOURCE_INPUT -> true;
                                default -> false;
                            }).toList();
            String location = switch (scope) {
                case CLASS_POPULATION -> target.className() + " → Population"
                        + (target.slot() == SourceBindingSlot.POPULATION_ADMISSION ? " → Admit only" : "");
                case GROUP_POPULATION -> "Group templates → " + target.className();
                case FIELD_VALUE, ON_DEMAND_FIELD -> target.className() + " → Fields → " + field
                        + " → " + operation.summary(step.binding());
                case CLASS_IDENTITY -> target.className() + " → Identity";
                case CLASS_NAMES -> target.className() + " → Display name";
                case SOURCE_CORRESPONDENCE -> target.className() + " → Source links";
                case DOCUMENT_EVIDENCE -> target.className() + " → " + scope.label();
            };
            if (target.contextual()) location += " (at " + target.contextClassName() + "."
                    + target.contextFieldPath() + ")";
            String input = operation.contributionInput(step.binding());
            if (input.isBlank()) input = step.effect().reads();
            if (scope == BindingScope.CLASS_POPULATION) input = populationDescription(model, step, input);
            String output = switch (scope) {
                case FIELD_VALUE, ON_DEMAND_FIELD -> field;
                default -> "";
            };
            if (role == Role.EVIDENCE && !output.isBlank()) output = "evidence for " + output;
            add(sources, new SourceKey(provider, provider.displayName()), group,
                    new Mapping(step, site, input, output, target.description(), field, location, step.effect(),
                            operation.configurationElements(step.binding()), refs,
                            placements.stream().filter(p -> step.effect().runsDuring().contains(p.stage()))
                                    .filter(p -> (scope == BindingScope.GROUP_POPULATION) == p.groups()).toList(), null));
        }
        var wikipedia = registry.provider(WikipediaDatasourceProvider.ID).orElseThrow();
        for (var selected : selectedSentences) {
            var owner = model.findClassById(selected.site().owner().declaration());
            String field = selected.site().field();
            if (owner == null || !MembershipBuild.manages(model, owner.className(), field)) continue;
            String target = owner.className() + "." + field;
            String document = selected.documentId().replaceFirst(":", ": ");
            var effect = SourceEffect.of("The exact Wikipedia sentence selected in curation",
                    List.of(SourceEffect.Stage.BUILD), SourceEffect.change(SourceEffect.Kind.RETAIN));
            add(sources, new SourceKey(wikipedia, wikipedia.displayName()),
                    new Group(owner.className(), target, Role.EVIDENCE,
                            new ContributionMethod("Selected membership sentence",
                                    CorroboratedMembershipInputs.SELECTED_SENTENCE_RULE), List.of()),
                    new Mapping(null, null, document + " (" + Kind.GROUP_LIST.label() + ")",
                            "evidence for " + field, target, field,
                            "Saved curation → " + document + " → selected membership sentence",
                            effect, List.of(), List.of(),
                            placements.stream().filter(p -> p.stage() == SourceEffect.Stage.BUILD).toList(), null));
        }
        for (int index = 0; index < buildPlan.size(); index++) {
            var step = buildPlan.get(index);
            String name = stepName(index, step);
            var placement = placements.stream().filter(p -> p.step().equals(name)).toList();
            for (var input : step.reviewedInputs()) {
                var target = model.findClass(input.className());
                int rankedLimit = domain.config.ClassSourceBindings.rankedPopulationLimit(model, target);
                String how = rankedLimit > 0
                        ? "Reserves places for accepted identities within the " + rankedLimit + "-member population limit."
                        : "Adds the accepted identities through ordinary generation, without deciding group membership.";
                add(sources, new SourceKey(null, SAVED_CURATION), new Group(input.className(),
                        input.className(), Role.ADMISSION, new ContributionMethod("Reviewed admissions", how),
                        List.of()), reviewed(model, input, placement));
            }
        }
        return sources.entrySet().stream().map(entry -> new Source(entry.getKey().provider(), entry.getKey().title(),
                entry.getValue().entrySet().stream().map(group ->
                        group.getKey().contribution(group.getValue())).toList())).toList();
    }

    private static Role role(SourceExecutionPlan.Step step) {
        return switch (step.target().scope()) {
            case CLASS_POPULATION -> Role.DISCOVERY;
            case GROUP_POPULATION -> Role.GROUPS;
            case CLASS_IDENTITY -> Role.IDENTITY;
            case SOURCE_CORRESPONDENCE -> Role.CORRESPONDENCE;
            case CLASS_NAMES -> Role.VALUES;
            case ON_DEMAND_FIELD -> Role.ON_DEMAND;
            case DOCUMENT_EVIDENCE -> Role.EVIDENCE;
            case FIELD_VALUE -> {
                var changes = step.effect().activities().stream()
                        .filter(activity -> activity.stage() == SourceEffect.Stage.GENERATE
                                || activity.stage() == SourceEffect.Stage.ENRICH)
                        .flatMap(activity -> activity.changes().stream()).map(SourceEffect.Change::kind)
                        .collect(Collectors.toSet());
                if (changes.contains(SourceEffect.Kind.FILL)) yield Role.VALUES;
                yield changes.contains(SourceEffect.Kind.LINK) ? Role.LINKS : Role.EVIDENCE;
            }
        };
    }

    private static String populationDescription(GeneratedProjectModel model, SourceExecutionPlan.Step step, String input) {
        var request = step.prepared().configuration(PopulationRequest.class);
        var owner = model.findClass(step.target().className());
        if (owner == null || request == null || request.kind() != PopulationRequest.Kind.RELATION
                || !request.relationId().equals(owner.membership().relationPid())) return input;
        var mapping = owner.instanceMapping();
        String property = mapping.propertyLabel().isBlank() ? request.relationId() : mapping.propertyLabel();
        String value = request.values().size() == 1 && !mapping.sourceLabel().isBlank()
                ? mapping.sourceLabel() : request.values().stream().map(ref -> ref.id()).collect(Collectors.joining(", "));
        if (value.isBlank()) return input;
        return property + " → " + value + (request.includeDescendants() ? ", including subclasses" : "")
                + (request.relationCondition() == null ? "" : ", with the configured qualifier")
                + (mapping.requireSitelink() ? "; requires a Wikipedia article" : "");
    }

    private static void add(Map<SourceKey, Map<Group, List<Mapping>>> sources,
                            SourceKey source, Group group, Mapping mapping) {
        sources.computeIfAbsent(source, ignored -> new LinkedHashMap<>())
                .computeIfAbsent(group, ignored -> new ArrayList<>()).add(mapping);
    }

    private static List<Placement> buildPlacements(GeneratedProjectModel model, List<ProjectBuild.Step> plan) {
        if (!ProjectBuild.orderProblems(model).isEmpty()) return List.of();
        var linkSteps = ProjectBuild.wikipediaLinkSteps(model, plan);
        List<Placement> result = new ArrayList<>();
        for (int index = 0; index < plan.size(); index++) {
            var step = plan.get(index);
            if (!step.runs()) break;
            String name = stepName(index, step);
            if (step.operation().kind() == BuildOperation.Kind.GENERATE_PROJECT) {
                result.add(new Placement(name, SourceEffect.Stage.GENERATE));
            }
            if (linkSteps.contains(step)) result.add(new Placement(name, SourceEffect.Stage.BUILD));
            if (step.operation().kind() == BuildOperation.Kind.FILL_GENERATED_GROUPS) {
                result.add(new Placement(name, SourceEffect.Stage.BUILD, true));
            }
        }
        return result;
    }

    private static String stepName(int index, ProjectBuild.Step step) {
        return (index + 1) + " · " + step.description();
    }

    private static Mapping reviewed(GeneratedProjectModel model, ProjectBuild.ReviewedInput input,
                                    List<Placement> placements) {
        var admission = input.admission();
        String origin;
        String location;
        if (admission.citedOutsideTheModel()) {
            origin = "Cited by: " + input.ownerName();
            location = SAVED_CURATION + " → " + input.ownerName();
        } else {
            var owner = model.findClassById(admission.site().owner().declaration());
            String group = input.ownerName();
            String field = admission.site().field();
            origin = "Proposed for: " + (owner == null ? "" : owner.className() + " ") + group + " → " + field;
            location = SAVED_CURATION + " → " + group + " → " + field;
        }
        var settings = List.of(new ConfigurationElement("admitted", "Instance: " + input.memberName()
                        + (input.memberName().equals(admission.member().id()) ? "" : " (" + admission.member().id() + ")")),
                new ConfigurationElement("origin", origin));
        return new Mapping(null, null, input.memberName(), "", input.className() + " — " + input.memberName(), "",
                location,
                SourceEffect.of("One saved admission", List.of(SourceEffect.Stage.GENERATE),
                        SourceEffect.change(SourceEffect.Kind.ADMIT)), settings, List.of(), placements, input);
    }

    /** The plain-text artifact renders the same compact rows as the workbench. */
    public static String describe(List<Source> sources) {
        var rows = rows(sources);
        var out = new StringBuilder();
        String source = null, className = null;
        for (var row : rows) {
            if (!row.source().equals(source)) {
                source = row.source();
                className = null;
                out.append("== ").append(source).append(" ==\n");
            }
            if (!row.className().equals(className)) {
                className = row.className();
                out.append(className).append('\n');
            }
            out.append("  ").append(row.label()).append(": ")
                    .append(row.items().stream().map(item -> item.caption(Function.identity())).distinct()
                            .collect(Collectors.joining(" · "))).append('\n');
            out.append("    How: ").append(row.how().replace("\n", "\n         ")).append('\n')
                    .append("    When: ").append(row.when()).append('\n');
            for (var item : row.items()) {
                var mapping = item.mapping();
                out.append("    - ").append(item.caption(Function.identity()))
                        .append(" — configured at ").append(mapping.configuredAt())
                        .append(" — Build: ").append(mapping.buildPlacement()).append('\n');
                if (!item.when().equals(row.when())) {
                    out.append("      When: ").append(item.when()).append('\n');
                }
            }
        }
        return out.toString();
    }

}
