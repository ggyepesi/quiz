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

    public static final String POLICY_NAME = "Agreement and group-side lists decide; review the rest";
    private static final String POLICY_DETAILS = """
            A group-side list names the members together on the group's own record or article. \
            A member-side claim is recorded on a member and points back to the group.

            • Build uses a single group-side list, or the common list when several group-side \
            lists agree. Member-side claims already on that list do not add duplicates.
            • Build asks when group-side lists disagree, or when a member-side claim names someone \
            missing from the list. In the latter case you can keep the list or add the claimed member.
            • If there is no group-side list, Build uses the member-side claims it can resolve. \
            With no evidence of either kind, the group can remain empty.
            • Only compatible instances already loaded in this project can be linked. \
            An unresolved link is set aside; a source that wasn't read is not treated as an empty list.
            • Build reuses your saved choice for the same evidence. If the evidence changes, \
            Build evaluates it again and asks if there is still a conflict.
            • Saved curation takes precedence. An explicitly selected Wikipedia sentence can \
            supply a group-side list. Build reads its article if no copy is retained, and stops \
            if the sentence is missing or changed.
            """;

    public static CorroboratedMembershipInputs resolve(GeneratedProjectModel model,
            GeneratedClassModel owner, GeneratedFieldModel field) {
        var group = owner.groupSpec();
        var target = model.findClass(field.entityClassName());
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
        try {
            var inputs = resolve(model, owner, field);
            description.append("\n\nSources configured on this field");
            for (var route : inputs.routes()) {
                description.append("\n• ").append(sourceName(route)).append(": ")
                        .append(route.membershipClaimKind() == Kind.GROUP_LIST
                                ? "group-side list" : "member-side claims");
            }
            for (var row : inputs.rows()) {
                var key = InfoboxParameters.Key.parse(WikipediaDatasourceProvider.infoboxRowLinks(row));
                description.append("\n• ").append(sourceName(key)).append(" (infobox row): group-side list");
            }
        } catch (IllegalArgumentException invalid) {
            description.append("\n\nConfiguration needs attention: ").append(invalid.getMessage());
        }
        return description.append("\n\nHow Build decides\n").append(POLICY_DETAILS.stripTrailing()).toString();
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
