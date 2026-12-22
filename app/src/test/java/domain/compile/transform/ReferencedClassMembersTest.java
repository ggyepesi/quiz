package domain.compile.transform;

import domain.config.EntityBound;
import domain.config.FieldCardinality;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.MembershipPattern;
import domain.runtime.WikidataDynamicObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A referenced-only class has no population of its own: its members are what the links of
 * other members reach. The Countries Build replaced Zimbabwe's currencies with the three its
 * Wikipedia infobox names, after members had been included, and the Zimbabwean dollar — which
 * only Zimbabwe linked to — stayed as a Currency that nothing pointed to. Removing the last
 * link that made an instance a member must remove that membership too.
 */
class ReferencedClassMembersTest {

    @Test void anInstanceLeavesWithTheLastLinkThatMadeItAReferencedMember() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel country = new GeneratedClassModel("Country");
        country.membership(EntityBound.relation("P31", List.of("Q6256"), false));
        country.addField("currencies", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("CurrencyDetails");
        model.addClass(country);
        model.rootClass(country);
        GeneratedClassModel details = new GeneratedClassModel("CurrencyDetails");
        details.addField("currency", FieldType.ENTITY, FieldCardinality.SINGLE).entityClassName("Currency");
        model.addClass(details);
        model.addClass(new GeneratedClassModel("Currency"));
        GeneratedClassModel tender = new GeneratedClassModel("LegalTender");
        tender.seedQids().add("Q2");
        model.addClass(tender);
        assertEquals(MembershipPattern.REFERENCED, MembershipPattern.of(model.findClass("Currency"), model));

        var zimbabwe = member("Q954", "Zimbabwe", "Country");
        var southAfrica = member("Q258", "South Africa", "Country");
        var rand = member("Q181907", "rand", "Currency");
        var zimbabweanDollar = member("Q182803", "Zimbabwean dollar", "Currency");
        var tenderCurrency = member("Q2", "seeded currency", "Currency");
        tenderCurrency.assignClass("LegalTender");
        var zimbabweRand = details("Q954$rand", zimbabwe, rand);
        var southAfricaRand = details("Q258$rand", southAfrica, rand);
        southAfrica.put("currencies", List.of(southAfricaRand));
        // The replacement kept only the rand on Zimbabwe; the dollar's details record is gone.
        zimbabwe.put("currencies", List.of(zimbabweRand));
        var pool = new ArrayList<>(List.of(zimbabwe, southAfrica, zimbabweRand, southAfricaRand,
                rand, zimbabweanDollar, tenderCurrency));

        var removed = ReferencedClassMembers.retainReachable(model, pool);

        assertEquals(List.of(zimbabweanDollar), removed);
        assertEquals(List.of(zimbabwe, southAfrica, zimbabweRand, southAfricaRand, rand, tenderCurrency), pool,
                "a currency still linked stays, and so does one with a population of its own");
        assertTrue(ReferencedClassMembers.retainReachable(model, pool).isEmpty(),
                "a second pass over the same links removes nothing");
    }

    private static WikidataDynamicObject member(String qid, String name, String className) {
        var member = new WikidataDynamicObject(qid, name);
        member.type(className);
        return member;
    }

    private static WikidataDynamicObject details(String id, WikidataDynamicObject country,
                                                 WikidataDynamicObject currency) {
        var details = member(id, country.getDisplayName() + " — " + currency.getDisplayName(), "CurrencyDetails");
        details.put("currency", currency);
        return details;
    }
}
