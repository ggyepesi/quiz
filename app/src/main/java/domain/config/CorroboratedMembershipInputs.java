package domain.config;

import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceEffect;
import domain.datasource.evidence.InfoboxParameters;
import domain.datasource.graph.RelationRoute;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.datasource.wikidata.WikidataRelationRouteSpec;
import domain.datasource.wikipedia.WikipediaDatasourceProvider;
import domain.membership.CorroboratedMembership.Kind;

import java.util.ArrayList;
import java.util.List;

/** The authored inputs of the opted-in Build policy, resolved equally for validation and execution. */
public record CorroboratedMembershipInputs(
        GeneratedClassModel memberClass, List<RelationRoute> routes, List<SourceBinding> rows) {

    public static final String SELECTED_SENTENCE_RULE =
            "Uses the exact sentence selected in curation. Build reads its Wikipedia article only if no copy is retained.";
    public static final String POLICY_NAME = "Agreement and group-side lists decide; review the rest";
    private static final List<String> DECISION_RULES = List.of(
            "Keep a saved correction to the group’s member list.",
            "Otherwise, use the group-side list (on the group’s own record or article) if it is the only one, or if those lists agree.",
            "If there is no group-side list, use the member-side claims (on the members’ own records, pointing back to the group).",
            "If group-side lists disagree, or a member-side claim names someone missing from the list, "
                    + "reuse a saved choice for the same evidence or ask for review.");

    private static String decisionRules() {
        return bullets(DECISION_RULES);
    }

    private static String bullets(List<String> lines) {
        return "• " + String.join("\n• ", lines);
    }

    private static String describeSources(GeneratedProjectModel model, GeneratedClassModel owner,
                                         GeneratedFieldModel field) {
        try {
            var inputs = resolve(model, owner, field);
            var sources = new ArrayList<String>();
            for (var route : inputs.routes()) {
                sources.add(sourceName(route) + ": " + route.membershipClaimKind().label()
                        + (route.membershipClaimKind() == Kind.GROUP_LIST
                                ? " (on the group’s record)" : " (on the members’ records)"));
            }
            for (var row : inputs.rows()) {
                var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(row));
                sources.add(sourceName(key) + " (infobox row): " + Kind.GROUP_LIST.label());
            }
            return bullets(sources);
        } catch (IllegalArgumentException invalid) {
            return "Configuration needs attention: " + invalid.getMessage();
        }
    }

    public static CorroboratedMembershipInputs resolve(GeneratedProjectModel model,
            GeneratedClassModel owner, GeneratedFieldModel field) {
        var group = GroupTemplate.forSource(model, owner);
        var target = group == null ? null : group.memberClass(model);
        if (group == null || !group.membersField().equals(field.name())
                || target == null || !GroupClassSpec.acceptsMembersField(field)) {
            throw new IllegalArgumentException(
                    "Corroborated membership requires the class's declared group members field.");
        }
        var primary = FieldSourceBindings.effectivePrimary(owner.className(), field);
        if (primary != null && (!WikidataDatasourceProvider.ID.equals(primary.recipe().providerId())
                || !WikidataDatasourceProvider.RELATION_ROUTES.equals(primary.recipe().operationId()))) {
            throw new IllegalArgumentException("Corroborated membership requires Wikidata relation routes as the primary source.");
        }
        var routes = primary == null ? List.<RelationRoute>of()
                : WikidataRelationRouteSpec.parse(primary.recipe().parameter(
                        WikidataDatasourceProvider.ROUTES_PARAMETER)).routes();
        var unnamed = routes.stream().filter(route -> route.membershipClaimKind() == null)
                .map(RelationRoute::label).toList();
        if (!unnamed.isEmpty()) {
            throw new IllegalArgumentException("Declare a membership claim kind on every route. Missing: "
                    + String.join(", ", unnamed) + ".");
        }
        var rows = infoboxRows(field);
        for (var row : rows) {
            var key = WikipediaDatasourceProvider.infoboxRowLinks(row);
            if (key == null || WikipediaDatasourceProvider.infoboxMembershipClaimKind(row) != Kind.GROUP_LIST
                    || WikipediaDatasourceProvider.applyInfoboxLinksDuringBuild(row)
                    || !WikipediaDatasourceProvider.authoritativeInfoboxOwnerQid(row).isEmpty()) {
                throw new IllegalArgumentException("For corroborated membership, configure a rendered infobox row,"
                        + " declare it a group-side list, and turn off the legacy Build link and per-owner replacement settings.");
            }
        }
        if (routes.isEmpty() && rows.isEmpty()) {
            throw new IllegalArgumentException("Corroborated membership has no declared membership sources.");
        }
        return new CorroboratedMembershipInputs(target, routes, rows);
    }

    /** Applied field policy, separate from its acquisition bindings' own effects. */
    public static SourceEffect effect(GeneratedFieldModel field) {
        var reads = new ArrayList<String>();
        if (FieldSourceBindings.binding(field, SourceBindingSlot.PRIMARY_FIELD_VALUE) != null) {
            reads.add("retained Wikidata relation routes");
        }
        for (var row : infoboxRows(field)) {
            var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(row));
            if (key != null) reads.add("retained Wikipedia infobox row “" + key.parameter() + "”");
        }
        reads.add("any Wikipedia membership sentence selected in curation");
        return SourceEffect.of(String.join(" and ", reads), List.of(SourceEffect.Stage.BUILD),
                SourceEffect.change(SourceEffect.Kind.RETAIN),
                SourceEffect.change(SourceEffect.Kind.DECIDE_MEMBERSHIP),
                SourceEffect.change(SourceEffect.Kind.REVIEW_CONFLICTS));
    }

    /** The field editor and Build review describe the same applied declaration. */
    public static String describe(GeneratedProjectModel model, GeneratedClassModel owner, GeneratedFieldModel field) {
        var description = new StringBuilder("Applied membership policy: ").append(POLICY_NAME);
        effect(field).descriptionElements().stream().map(ConfigurationElement::caption)
                .forEach(line -> description.append('\n').append(line));
        return description.append("\n\nSources configured on this field\n")
                .append(describeSources(model, owner, field))
                .append("\n\nHow Build decides\n").append(decisionRules())
                .append("\n\nFor a member-side claim missing from the group-side list, review can keep the list or add the claimed member. "
                        + "Without evidence, a group can remain empty. Only compatible instances already loaded in "
                        + "this project can be linked; unresolved links are set aside, and an unread source is not "
                        + "treated as an empty list. A selected Wikipedia sentence can supply another group-side list. ")
                .append(SELECTED_SENTENCE_RULE).append(" Build stops if the sentence is missing or changed.")
                .toString();
    }

    public static String sourceName(RelationRoute route) { return "Wikidata — " + route.label(); }

    // One spelling of each evidence key, for Build (whose fingerprints include it) and for the
    // explanation that renders a saved decision.
    private static final String ROUTE_KEY = "Wikidata route: ";
    private static final String ROW_KEY = "Wikipedia row: ";
    public static final String SENTENCE_KEY = "Wikipedia article sentence";
    public static final String SENTENCE_NAME = "Wikipedia — selected membership sentence";

    public static String routeEvidenceKey(RelationRoute route) { return ROUTE_KEY + route.id(); }
    public static String rowEvidenceKey(InfoboxParameters.Key row) { return ROW_KEY + row; }

    /** The route a saved evidence item came from, or null when it is not a route. */
    public static String routeId(String evidenceKey) {
        return evidenceKey != null && evidenceKey.startsWith(ROUTE_KEY) ? evidenceKey.substring(ROUTE_KEY.length()) : null;
    }

    /** The reader's name for a saved Wikipedia evidence item. */
    public static String wikipediaSourceName(String evidenceKey) {
        if (SENTENCE_KEY.equals(evidenceKey)) return SENTENCE_NAME;
        var row = evidenceKey != null && evidenceKey.startsWith(ROW_KEY)
                ? InfoboxParameters.Key.parse(evidenceKey.substring(ROW_KEY.length())) : null;
        return row == null ? "Wikipedia" : sourceName(row) + " row";
    }
    public static String sourceName(InfoboxParameters.Key row) { return "Wikipedia — " + row.parameter(); }

    private static List<SourceBinding> infoboxRows(GeneratedFieldModel field) {
        return FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE).stream()
                .filter(WikipediaDatasourceProvider::infoboxRowLinkOperation).toList();
    }
}
