package domain.config;

import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceEffect;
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
            var key = WikipediaDatasourceProvider.infoboxRowLinks(row);
            if (key != null) reads.add("retained Wikipedia infobox row " + key);
        }
        return SourceEffect.of(String.join(" and ", reads), List.of(SourceEffect.Stage.BUILD),
                SourceEffect.change(SourceEffect.Kind.DECIDE_MEMBERSHIP),
                SourceEffect.change(SourceEffect.Kind.REVIEW_CONFLICTS));
    }

    private static List<SourceBinding> infoboxRows(GeneratedFieldModel field) {
        return FieldSourceBindings.bindings(field, SourceBindingSlot.CANDIDATE_EVIDENCE).stream()
                .filter(WikipediaDatasourceProvider::infoboxRowLinkOperation).toList();
    }
}
