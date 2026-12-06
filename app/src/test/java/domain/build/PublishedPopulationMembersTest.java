package domain.build;

import dataset.DomainStorage;
import domain.compile.transform.Canonicalization;
import domain.compile.transform.MaterializedPopulationStore;
import domain.compile.transform.ProductCompiler;
import domain.DomainModel;
import domain.compile.ProjectModelCompiler;
import domain.config.GeneratedProjectModelStore;
import domain.config.GeneratedProjectModel;
import domain.config.FieldCardinality;
import domain.config.FieldProductionKind;
import domain.config.ModelSourceExecutionPlan;
import domain.config.PopulationSelection;
import domain.datasource.Datasources;
import domain.datasource.schema.FieldType;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.wikidata.WikidataDatasourceProvider;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.ViewableContractFieldSet;
import objectview.render.Card;
import objectview.render.RenderContext;
import objectview.render.TextRow;
import objectview.view.SearchableView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import wikidata.FakeWikidataSparqlClient;
import wikidata.WikidataBinding;
import wikidata.WikidataSparqlClient;
import wikidata.api.FakeWikidataApiClient;
import wikidata.api.WikidataApiClient;
import work.CancellationToken;

import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublishedPopulationMembersTest {
    @Test void theSouthAfricanCheetahPublishesOneMammalWithSevenWikidataSynonyms(@TempDir Path temp)
            throws Exception {
        String cheetahId = "Q20721337";
        Map<String, String> names = Map.of(
                "Q124790889", "Acinonyx guttatus obergi",
                "Q124790946", "Acinonyx rex",
                "Q41083342", "Felis fearonii",
                "Q124795629", "Felis guttata",
                "Q124798855", "Felis lanea",
                "Q124799512", "Felis fearonis",
                "Q124790891", "Acinonyx guttatus");
        var models = new GeneratedProjectModelStore();
        var taxonomy = models.load(new File("../data/wikidata/taxonomy/taxonomy.model.json"));
        var plan = ModelSourceExecutionPlan.compileStored(taxonomy, Datasources.standard());
        var population = (PopulationSelection) taxonomy.findSelection("Felidae and Canidae taxonomy");
        assertEquals("synonyms", population.omitMembersListedIn());
        var cheetah = taxon(cheetahId, "South African cheetah");
        var candidates = new ArrayList<WikidataDynamicObject>();
        candidates.add(cheetah);
        names.forEach((qid, name) -> candidates.add(taxon(qid, name)));
        var parent = taxon("Q228283", "Felis");
        parent.put("childTaxa", candidates.stream()
                .filter(value -> value.qid().equals("Q124795629")).toList());
        candidates.add(parent);

        var api = new FakeWikidataApiClient()
                .entity(cheetahId, cheetah.getDisplayName(), Map.of("P105", List.of("Q68947")))
                .entity(parent.qid(), "Felis", Map.of("P105", List.of("Q34740")));
        names.forEach((qid, name) -> {
            api.entity(qid, name, Map.of("P105", List.of("Q7432")));
            api.statement(qid, "P225", qid + "$scientific-name", name, Map.of());
            api.statement(cheetahId, "P1420", cheetahId + "$" + qid, qid, Map.of());
        });
        var sparql = new FakeWikidataSparqlClient() {
            @Override public List<WikidataBinding> query(String query) {
                if (!query.contains("wd:" + cheetahId) || !query.contains("p:P12763")
                        || query.contains("FILTER(STR(?statement)")) return List.of();
                return List.of(new WikidataBinding(Map.of(
                        "subject", "http://www.wikidata.org/entity/Q124795629",
                        "value", "http://www.wikidata.org/entity/" + cheetahId,
                        "statement", "http://www.wikidata.org/entity/statement/Q124795629-synonym")));
            }
        };
        var services = SourceRuntimeServices.builder()
                .put(WikidataDatasourceProvider.ID, WikidataApiClient.class, api)
                .put(WikidataDatasourceProvider.ID, WikidataSparqlClient.class, sparql)
                .build();
        var acquisition = ExternalSourceAcquisition.applyWithSemanticReplay(taxonomy, candidates, plan,
                services, GenerationLog.NOOP, new CancellationToken(),
                ExternalSourceAcquisition.FailurePolicy.STRICT, List.of(),
                new GenerationQualityTracker(), Set.of(WikidataDatasourceProvider.FAMILY_RELATION_ROUTE_FIELD));
        assertTrue(acquisition.sources().complete(), acquisition.sources().failures().toString());
        assertTrue(cheetah.wikidataRelationRouteMatches().stream().anyMatch(match ->
                match.routeId().equals("inverse-taxon-synonym-of")));
        var selected = PublishedPopulationMembers.select(taxonomy, population, candidates, GenerationLog.NOOP);
        assertEquals(List.of(cheetah, parent), selected);
        assertEquals(1, ((List<?>) parent.get("childTaxa")).size(), "Keep the model's working data intact");

        var storage = DomainStorage.in(temp.toFile());
        MaterializedPopulationStore.publish(taxonomy, population, taxonomy.findClass("Taxon"),
                selected, storage, "test-fixture");
        var imported = new ArrayList<>(MaterializedPopulationStore.loadPublished(taxonomy, population, storage));
        assertEquals(List.of(cheetahId, parent.qid()), imported.stream().map(WikidataDynamicObject::qid).toList());
        var mammals = models.load(new File("../data/wikidata/mammals/mammals.model.json"));
        SemanticConvergence.apply(mammals, imported, api, GenerationLog.NOOP, List.of(),
                new GenerationQualityTracker());
        Canonicalization.apply(ProjectModelCompiler.compile(mammals), imported, GenerationLog.NOOP);
        var domain = ProductCompiler.compile(mammals, imported);
        var cards = domain.memberRoots().stream().filter(card -> domain.isInstanceOf(card, "Mammal")).toList();
        assertEquals(List.of(cheetahId), cards.stream().map(card -> card.getIdentifier()).toList());
        var synonyms = ((List<?>) imported.getFirst().get("synonyms")).stream()
                .map(WikidataDynamicObject.class::cast).toList();
        assertEquals(names, synonyms.stream().collect(java.util.stream.Collectors.toMap(
                WikidataDynamicObject::qid, value -> (String) value.get("scientificName"))));
        synonyms.forEach(name -> assertEquals(Set.of("TaxonSynonym"), name.directClassNames()));
        assertSynonymsOnCard(domain, cards.getFirst(), names.values().stream().toList());
    }

    @Test void publicationKeepsUnresolvedTargetsConflictsAndChains() {
        var population = new PopulationSelection("Published taxa");
        population.className("Taxon");
        population.omitMembersListedIn("related");
        var retained = taxon("Q1", "Retained");
        var competing = taxon("Q2", "Competing");
        var unique = taxon("Q3", "Unique");
        var disputed = taxon("Q4", "Disputed");
        var intermediate = taxon("Q5", "Intermediate");
        var indirect = taxon("Q6", "Indirect");
        retained.put("related", List.of(unique, disputed, intermediate, taxon("Q7", "Outside")));
        competing.put("related", List.of(disputed));
        intermediate.put("related", List.of(indirect));
        var candidates = List.of(retained, competing, unique, disputed, intermediate, indirect);
        assertEquals(List.of(retained, competing, disputed, intermediate, indirect),
                PublishedPopulationMembers.select(new GeneratedProjectModel(), population, candidates,
                        GenerationLog.NOOP));
        assertEquals(Set.of("Taxon"), unique.directClassNames());
    }

    @Test void publicationRetainsSynonymTaxaNeededByForwardReferences() {
        var model = new GeneratedProjectModel();
        var taxon = model.rootClass();
        taxon.className("Taxon");
        model.getOrCreateClass("TaxonSynonym");
        taxon.addField("synonyms", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("TaxonSynonym");
        taxon.addField("parentTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Taxon");
        var children = taxon.addField("childTaxa", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Taxon");
        children.mapping().productionKind(FieldProductionKind.INVERT);
        var population = new PopulationSelection("Published taxa");
        population.className("Taxon");
        population.omitMembersListedIn("synonyms");

        var accepted = taxon("Q1", "Accepted");
        var child = taxon("Q2", "Child");
        var parent = taxon("Q3", "Parent synonym");
        var ancestor = taxon("Q4", "Ancestor synonym");
        var alias = taxon("Q5", "Synonym with a derived inverse link only");
        for (var synonym : List.of(parent, ancestor, alias)) synonym.assignClass("TaxonSynonym");
        accepted.put("synonyms", List.of(parent, ancestor, alias));
        child.put("parentTaxa", List.of(parent));
        parent.put("parentTaxa", List.of(ancestor));
        accepted.put("childTaxa", List.of(alias));

        var published = PublishedPopulationMembers.select(model, population,
                List.of(accepted, child, parent, ancestor, alias), GenerationLog.NOOP);

        assertEquals(List.of(accepted, child, parent, ancestor), published);
        assertEquals(List.of(parent), published.get(1).get("parentTaxa"));
        assertEquals(List.of(ancestor), published.get(2).get("parentTaxa"));
        assertEquals(3, ((List<?>) published.getFirst().get("synonyms")).size());
        assertEquals(List.of(alias), accepted.get("childTaxa"));
    }

    @Test void publicationKeepsForwardReferencesOnNestedSynonymRecords() {
        var model = new GeneratedProjectModel();
        var taxon = model.rootClass();
        taxon.className("Taxon");
        var synonym = model.getOrCreateClass("TaxonSynonym");
        taxon.addField("synonyms", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("TaxonSynonym");
        taxon.addField("parentTaxon", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Taxon");
        synonym.addField("documentedParent", FieldType.ENTITY, FieldCardinality.SINGLE)
                .entityClassName("Taxon");
        var population = new PopulationSelection("Published taxa");
        population.className("Taxon");
        population.omitMembersListedIn("synonyms");

        var accepted = taxon("Q1", "Accepted");
        var other = taxon("Q2", "Other accepted taxon");
        var nested = taxon("Q3", "Nested synonym");
        var needed = taxon("Q4", "Documented parent");
        var unneeded = taxon("Q5", "Parent in the unpublished role");
        for (var alias : List.of(nested, needed, unneeded)) alias.assignClass("TaxonSynonym");
        accepted.put("synonyms", List.of(nested));
        other.put("synonyms", List.of(needed, unneeded));
        nested.put("documentedParent", needed);
        nested.put("parentTaxon", unneeded);

        var published = PublishedPopulationMembers.select(model, population,
                List.of(accepted, other, nested, needed, unneeded), GenerationLog.NOOP);

        assertEquals(List.of(accepted, other, needed), published);
        var publishedNested = (WikidataDynamicObject) ((List<?>) published.getFirst().get("synonyms")).getFirst();
        assertEquals(Set.of("TaxonSynonym"), publishedNested.directClassNames());
        assertSame(published.getLast(), publishedNested.get("documentedParent"));
        assertEquals(List.of(needed, unneeded), published.get(1).get("synonyms"));
        assertEquals(Set.of("Taxon", "TaxonSynonym"), nested.directClassNames());
    }

    private static WikidataDynamicObject taxon(String qid, String label) {
        var value = new WikidataDynamicObject(qid, label);
        value.type("Taxon");
        value.put("scientificName", label);
        return value;
    }

    private static void assertSynonymsOnCard(DomainModel domain, Viewable mammal, List<String> names)
            throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var context = new RenderContext(List.of(mammal));
            context.setSchemas(domain::fieldSchema);
            var view = SearchableView.builder(List.of(mammal)).sample(domain.configSample("Mammal"))
                    .fieldTypes(domain.fieldTypes("Mammal")).renderContext(context).build();
            try {
                var card = (Card) view.cardList().getVirtualList().buildIfNeeded(mammal);
                assertEquals("South African cheetah", card.getTitle());
                var path = FieldPath.of("synonyms");
                if (card.expandCollectionsOnPath(path)) card.refresh();
                var namePath = path.append(ViewableContractFieldSet.DISPLAY_KEY);
                var rows = components(card).filter(TextRow.class::isInstance)
                        .map(TextRow.class::cast).filter(row -> row.represents(namePath)).toList();
                assertEquals(names.size(), rows.size());
                names.forEach(name -> assertTrue(rows.stream()
                        .anyMatch(row -> row.matchesRenderedText(List.of(name), true)), name));
            } finally {
                view.dispose();
            }
        });
    }

    private static Stream<Component> components(Component component) {
        return Stream.concat(Stream.of(component), component instanceof Container container
                ? Arrays.stream(container.getComponents()).flatMap(PublishedPopulationMembersTest::components)
                : Stream.empty());
    }
}
