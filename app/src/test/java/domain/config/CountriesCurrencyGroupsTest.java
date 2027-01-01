package domain.config;

import dataset.DomainStorage;
import domain.build.ProjectSave;
import domain.compile.transform.StatementMapValues;
import domain.curation.ManualCuration;
import domain.datasource.api.acquisition.PopulationSource;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import objectview.group.ViewableGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CountriesCurrencyGroupsTest {
    @Test void savedCurrencyNamesGroupExistingCardsWithoutChangingTheirLinks(@TempDir File directory) throws Exception {
        var source = DomainStorage.in(new File("../data/wikidata"));
        var storage = DomainStorage.in(directory);
        DatasourceModelFixture.copyTo(storage);
        for (String domain : List.of("Languages", "Geography")) {
            var target = storage.modelFile(domain).toPath();
            Files.createDirectories(target.getParent());
            Files.copy(source.modelFile(domain).toPath(), target);
        }
        var model = new GeneratedProjectModelStore().load(source.modelFile("Countries"));
        // Political grouping of the reverse map is covered by CrossDomainReferenceContractTest.
        model.groupedMapUses().forEach(model::removeGroupedMapUse);
        var maps = StatementMapFields.resolve(model, model.findClass("CurrencyDetails"));
        record Example(String country, String currency, String label) { }
        var examples = List.of(
                new Example("Q114", "Q202882", "Kenyan shilling"),
                new Example("Q924", "Q4589", "Tanzanian shilling"),
                new Example("Q1036", "Q4598", "Ugandan shilling"),
                new Example("Q1045", "Q4603", "Somali shilling"),
                new Example("Q34754", "Q737384", "Somaliland shilling"),
                new Example("Q902", "Q194453", "Bangladeshi taka"),
                new Example("Q1009", "Q847739", "Central African CFA franc"),
                new Example("Q1008", "Q861690", "West African CFA franc"),
                new Example("Q25279", "Q737779", "Caribbean guilder"));
        var pool = new ArrayList<WikidataDynamicObject>();
        String evidence = "https://en.wikipedia.org/wiki/Special:PermanentLink/1394350160";
        for (var example : examples) {
            var country = card("Country", example.country(), example.country());
            var currency = card("Currency", example.currency(), example.label());
            var details = card("CurrencyDetails", example.country() + "$" + example.currency(), "Currency details");
            details.addPopulationSources(List.of(new PopulationSource("Wikipedia", evidence, "Currency infobox", evidence)));
            details.put("status", List.of("de jure"));
            StatementMapValues.put(maps, country, currency, details);
            pool.addAll(List.of(country, currency, details));
        }
        var kenya = pool.stream().filter(card -> card.getIdentifier().equals("Q114")).findFirst().orElseThrow();
        var tanzanianShilling = pool.stream().filter(card -> card.getIdentifier().equals("Q4589"))
                .findFirst().orElseThrow();
        var secondShilling = card("CurrencyDetails", "Q114$Q4589", "Currency details");
        pool.add(secondShilling);
        StatementMapValues.put(maps, kenya, tanzanianShilling, secondShilling);
        ProjectSave.plan(new ProjectSave.Input(model,
                new ProjectSave.Run(pool, List.of(), null, model), null, List.of()), storage).write();
        var curation = ManualCuration.forSnapshot(storage.snapshotFile("Countries"));
        var shipped = ManualCuration.forSnapshot(source.snapshotFile("Countries")).corrections();
        shipped.stream().filter(edit -> "Currency".equals(edit.type()) && "currencyName".equals(edit.field()))
                .filter(edit -> examples.stream().anyMatch(example -> example.currency().equals(edit.qid())))
                .forEach(curation::restore);
        assertEquals(8, curation.corrections().size());
        assertTrue(curation.corrections().stream().allMatch(edit -> !edit.source().recordUrl().isBlank()));
        curation.save();

        var reopened = DomainCatalog.openProject(storage.snapshotFile("Countries"), storage.modelFile("Countries"), storage);
        var binding = ConfiguredGroups.bindingForGroupClass(reopened.groupRootBindings(), "By currency name");
        var groupCards = binding.root().getChildren().stream()
                .collect(Collectors.toMap(ViewableGroup::getName, group -> group));
        var groups = groupCards.values().stream().collect(Collectors.toMap(ViewableGroup::getName,
                group -> group.getMembers().stream().map(Viewable::getIdentifier).collect(Collectors.toSet())));
        assertEquals(Map.of("Shilling", Set.of("Q202882", "Q4589", "Q4598", "Q4603", "Q737384"),
                "Taka", Set.of("Q194453"), "Franc", Set.of("Q847739", "Q861690"),
                "Needs review", Set.of("Q737779")), groups);

        var cards = reopened.instancesOf("Currency").stream().collect(Collectors.toMap(Viewable::getIdentifier, card -> card));
        var countries = reopened.instancesOf("Country").stream().collect(Collectors.toMap(Viewable::getIdentifier, card -> card));
        for (var example : examples) {
            var currency = cards.get(example.currency());
            assertEquals(example.label(), currency.getDisplayName());
            var country = countries.get(example.country());
            var currencies = assertInstanceOf(Map.class, country.fields().read("currencies"));
            var details = assertInstanceOf(WikidataDynamicObject.class, currencies.get(currency));
            String expected = groups.entrySet().stream().filter(entry -> entry.getValue().contains(example.currency()))
                    .map(Map.Entry::getKey).findFirst().orElseThrow();
            var links = assertInstanceOf(List.class, country.fields().read("currencyGroups"));
            assertEquals(1, links.size());
            assertSame(groupCards.get(expected), links.getFirst());
            assertEquals(List.of("de jure"), details.get("status"));
            assertEquals(List.of(evidence), details.populationSources().stream().map(PopulationSource::url).toList());
            var reverse = assertInstanceOf(Map.class, currency.fields().read("currencyOfCountries"));
            assertSame(details, reverse.get(country));
        }
        assertEquals(2, assertInstanceOf(Map.class, countries.get("Q114").fields().read("currencies")).size());
    }

    private static WikidataDynamicObject card(String type, String id, String label) {
        var card = new WikidataDynamicObject(id, label);
        card.type(type);
        return card;
    }
}
