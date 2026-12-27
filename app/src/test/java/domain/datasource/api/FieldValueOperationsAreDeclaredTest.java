package domain.datasource.api;

import domain.datasource.Datasources;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which datasource operations may fill a field's primary or fallback value slot is a
 * decision, not a consequence of where a binding was put. The default effect describes an
 * operation by its slot, so in a value slot every operation without its own effect says it
 * fills the field: three review-only Wikipedia operations claimed exactly that until their
 * effects were declared. A value slot refuses an operation whose effect fills or links
 * nothing during Generate or Enrich, and this list is what makes that refusal reliable: an
 * operation joins or leaves it only by an explicit edit here.
 */
class FieldValueOperationsAreDeclaredTest {

    /** provider/operation ids allowed in a primary or fallback field-value slot. */
    private static final Set<String> FILLS_FIELD_VALUES = Set.of(
            "dbpedia/property",
            "natural-earth/country-outline",
            "wikidata/date-with-fallback",
            "wikidata/description",
            "wikidata/entity-label",
            "wikidata/incoming-relation-count",
            "wikidata/inherited-incoming-relation-count",
            "wikidata/latest-dated-quantity",
            "wikidata/property-value",
            "wikidata/quantity-with-unit",
            "wikidata/relation-route-labels",
            "wikidata/relation-routes",
            "wikidata/sitelink-count",
            "wikimedia-image-statements/depicts-and-inscription",
            "wikimedia-pageviews/article-views",
            "wikipedia/article-introduction",
            "wikipedia/article-section-text",
            "wikipedia/infobox-image",
            "wikipedia/infobox-parameter",
            "wikipedia/table-row-references");

    @Test void onlyTheDeclaredOperationsSupplyFieldValues() {
        var actual = new TreeSet<String>();
        for (DatasourceProvider provider : Datasources.standard().providers()) {
            for (DatasourceOperation operation : provider.operations()) {
                if (operation.scope() != BindingScope.FIELD_VALUE) continue;
                var binding = new SourceBinding(SourceBindingTarget.fieldValue(
                        "Owner", "field", SourceBindingSlot.PRIMARY_FIELD_VALUE),
                        new SourceRecipe(provider.id(), operation.id(), Map.of()));
                if (binding.fieldValueSlotProblem(operation.effect(binding)).isEmpty()) {
                    actual.add(provider.id() + "/" + operation.id());
                }
            }
        }
        assertEquals(new TreeSet<>(FILLS_FIELD_VALUES), actual,
                "An operation's effect in a value slot changed; declare its effect and update this list");
    }
}
