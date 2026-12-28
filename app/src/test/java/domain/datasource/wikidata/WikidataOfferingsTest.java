package domain.datasource.wikidata;

import domain.datasource.api.BindingScope;
import domain.datasource.api.ConfigurationElement;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceRecipe;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.acquisition.ClassPopulationOperation;
import domain.datasource.api.acquisition.PopulationRequest;
import org.junit.jupiter.api.Test;
import domain.datasource.schema.FieldType;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The second provider, and the one that tests whether the abstraction is a catalogue or
 * only a plugin list.
 *
 * <p>Wikidata may be chosen as a class's identity authority: it supplies the identifier
 * that class is keyed by and the label its instances display. The provider contract does
 * not make that choice globally; it only makes the offering available to a class.
 */
class WikidataOfferingsTest {

    private static final DatasourceProvider WIKIDATA = new WikidataDatasourceProvider();

    private static DatasourceOperation offering(String id) {
        return WIKIDATA.operation(id).orElseThrow();
    }

    @Test void catalogueSettingsAppearOnlyForFieldsThatConfigureThem() {
        var propertyValue = offering(WikidataDatasourceProvider.PROPERTY_VALUE);
        var target = SourceBindingTarget.fieldValue("Example", "value", SourceBindingSlot.PRIMARY_FIELD_VALUE);
        var ordinary = new SourceBinding(target, new SourceRecipe(WIKIDATA.id(), propertyValue.id(),
                Map.of("property", "P1082")));
        assertFalse(propertyValue.reads(ordinary).contains("Catalogue"));
        assertTrue(propertyValue.configurationElements(ordinary).stream()
                .noneMatch(element -> element.key().equals("catalogue-fallback")));

        var withCatalogue = new SourceBinding(target, new SourceRecipe(WIKIDATA.id(), propertyValue.id(),
                Map.of("property", "P170", CatalogueReferenceFallback.PROPERTY, "P31",
                        CatalogueReferenceFallback.PREFIXES, "https://example.org/works/")));
        assertTrue(propertyValue.reads(withCatalogue).contains("Catalogue fallback"));
        var group = propertyValue.configurationElements(withCatalogue).stream()
                .filter(element -> element.key().equals("catalogue-fallback")).findFirst().orElseThrow();
        assertEquals(List.of(CatalogueReferenceFallback.PROPERTY, CatalogueReferenceFallback.PREFIXES),
                group.children().stream().map(ConfigurationElement::key).toList());
    }

    @Test void identityAndLabelAreOfferingsLikeAnyOther() {
        // The claim the whole design rests on. Before this, which source identified a
        // class was implicit in the extraction layer and could not be stated at all.
        assertEquals(BindingScope.CLASS_IDENTITY,
                offering(WikidataDatasourceProvider.IDENTIFIER).scope());
        assertEquals(BindingScope.CLASS_NAMES,
                offering(WikidataDatasourceProvider.LABEL).scope());
    }

    @Test void aliasesAreAnOfferingAClassMayDecline() {
        // A binding now makes code generation add the minor alternateNames field;
        // declining the offering omits both its acquisition and that field.
        DatasourceOperation aliases = offering(WikidataDatasourceProvider.ALIASES);

        assertEquals(BindingScope.CLASS_NAMES, aliases.scope());
        assertTrue(aliases.outputSchema().collection(),
                "several values, which is why they became a list field");
    }

    @Test void anOfferingSaysWhatModelTypeItBecomes() {
        // One vocabulary rather than a conversion written by hand at each place a
        // discovered value turns into a field.
        assertEquals(FieldType.ENTITY,
                offering(WikidataDatasourceProvider.IDENTIFIER)
                        .outputSchema().kind().fieldType());
        assertEquals(FieldType.STRING,
                offering(WikidataDatasourceProvider.DESCRIPTION)
                        .outputSchema().kind().fieldType());
    }

    @Test void somethingThatIsNotAFieldValueSaysSo() {
        // A retrieved document is evidence, not a field — a binding editor needs to know
        // that before it offers the binding, not after someone tries it.
        assertNull(SourceValueKind.DOCUMENT.fieldType());
        assertTrue(!SourceValueKind.DOCUMENT.bindableToField());
        assertTrue(SourceValueKind.LANGUAGE_TEXT.bindableToField());
    }

    @Test void theLabelCarriesItsLanguagePreferenceAsAParameter() {
        // en,mul is not a default anyone should have to know: mul is Wikidata's
        // multilingual label and is many entities' only Latin-script name.
        assertEquals("en,mul", offering(WikidataDatasourceProvider.LABEL).parameters()
                .stream().filter(p -> p.key().equals("languages"))
                .findFirst().orElseThrow().defaultValue());
    }

    @Test void everyOfferingSaysWhereItMayBeBound() {
        List<? extends DatasourceOperation> offerings = WIKIDATA.operations();

        assertTrue(!offerings.isEmpty());
        offerings.forEach(offering -> {
            assertTrue(offering.scope() != null, offering.id() + " has no binding scope");
            assertTrue(offering.outputSchema() != null,
                    offering.id() + " advertises no output shape");
        });
    }

    @Test void retainedArticleSuppliesTheConfiguredWikipediaSourceWithoutASitelink() {
        var value = new domain.runtime.WikidataDynamicObject("Q2831", "Ra");
        var parsed = wikipedia.WikipediaArticleClient.parseArticleText("<p>Ra</p>");
        value.wikipediaArticleEvidence(new domain.datasource.evidence.WikipediaArticle(
                wikipedia.WikipediaArticleClient.sourceDocument(
                        "Ra", "1", parsed.text(), List.of(), parsed.links()),
                parsed.text(), List.of(), parsed.structuredSections()), true);
        SourceBinding binding = new SourceBinding(
                SourceBindingTarget.sourceCorrespondence(
                        "Deity", SourceBindingSlot.ARTICLE_CORRESPONDENCE),
                new SourceRecipe("wikidata", WikidataDatasourceProvider.SITELINK,
                        Map.of("wiki", "enwiki")));

        Object source = WIKIDATA.instanceFields(binding).getFirst().value(value);

        assertEquals("Ra", ((domain.provenance.WikipediaSource) source).title());
    }

    @Test void populationOfferingsExposeTheLogicalSelectionGenerationConsumes() {
        ClassPopulationOperation membership = (ClassPopulationOperation)
                offering(WikidataDatasourceProvider.STATEMENT_MEMBERSHIP);
        PopulationRequest relation = membership.selection(new SourceRecipe(
                "wikidata", "statement-membership",
                Map.of("property", "P31", "values", "Q11424,Q202866")));
        ClassPopulationOperation seeds = (ClassPopulationOperation)
                offering(WikidataDatasourceProvider.SEED_LIST);
        PopulationRequest explicit = seeds.selection(new SourceRecipe(
                "wikidata", "seed-list", Map.of("ids", "Q42,Q1")));

        assertEquals(PopulationRequest.Kind.RELATION, relation.kind());
        assertEquals("P31", relation.relationId());
        assertEquals(List.of("Q11424", "Q202866"), relation.values().stream()
                .map(domain.datasource.EntityRef::id).toList());
        assertEquals(PopulationRequest.Kind.EXPLICIT, explicit.kind());
        assertEquals(List.of("Q42", "Q1"), explicit.values().stream()
                .map(domain.datasource.EntityRef::id).toList());
    }

    @Test void subclassExpansionBoundsTheObjectWhateverRelationReachesIt() {
        // "The subclasses of position": P279 into Q4164871, with the closure on the
        // object. This was refused for anything but P31 while no run could perform a
        // closure at all — a class configured with it generated nothing and the log
        // said only "Skip class — Subclass expansion is only valid for P31
        // membership". The backbone performs the closure for any property now.
        ClassPopulationOperation membership = (ClassPopulationOperation)
                offering(WikidataDatasourceProvider.STATEMENT_MEMBERSHIP);

        PopulationRequest subclassesOfPosition = membership.selection(new SourceRecipe(
                "wikidata", "statement-membership",
                Map.of("property", "P279", "values", "Q4164871",
                        "includeSubclasses", "true")));

        assertEquals(PopulationRequest.Kind.RELATION, subclassesOfPosition.kind());
        assertEquals("P279", subclassesOfPosition.relationId());
        assertTrue(subclassesOfPosition.includeDescendants());
        assertEquals(List.of("Q4164871"), subclassesOfPosition.values().stream()
                .map(domain.datasource.EntityRef::id).toList());
    }

    @Test void statementMembershipCanBeBoundOnlyByAQualifier() {
        ClassPopulationOperation membership = (ClassPopulationOperation)
                offering(WikidataDatasourceProvider.STATEMENT_MEMBERSHIP);

        PopulationRequest catalogue = membership.selection(new SourceRecipe(
                "wikidata", "statement-membership",
                Map.of("property", "P528", "conditionProperty", "P972",
                        "conditionValues", "Q499138")));

        assertEquals(PopulationRequest.Kind.RELATION, catalogue.kind());
        assertEquals("P528", catalogue.relationId());
        assertTrue(catalogue.values().isEmpty(),
                "the catalogue code itself is not a configured QID");
        assertEquals(new domain.datasource.api.acquisition.RelationCondition("P972",
                        List.of(domain.datasource.EntityRef.wikidata("Q499138"))),
                catalogue.relationCondition());
    }

    @Test void relationRoutesArePreparedOnceAsTypedFiniteSteps() {
        String routes = """
                [{"id":"direct","label":"Direct child","steps":[
                  {"relation":"P40","direction":"OUTGOING"}]},
                 {"id":"qualified-group","label":"Named child group","steps":[
                  {"relation":"statement:P40","direction":"OUTGOING"},
                  {"relation":"qualifier:P3831","direction":"OUTGOING"},
                  {"relation":"P527","direction":"OUTGOING"}]}]
                """;
        DatasourceOperation operation = offering(WikidataDatasourceProvider.RELATION_ROUTES);
        var prepared = operation.prepare(new SourceBinding(
                SourceBindingTarget.fieldValue("Character", "children",
                        SourceBindingSlot.PRIMARY_FIELD_VALUE),
                new SourceRecipe("wikidata", "relation-routes",
                        Map.of("routes", routes))));
        WikidataRelationRouteSpec spec = prepared.configuration(
                WikidataRelationRouteSpec.class);

        assertEquals(domain.datasource.api.PreparedSourceOperation.Execution.ACQUIRE,
                prepared.execution());
        assertEquals(2, spec.routes().size());
        assertEquals(List.of("statement:P40", "qualifier:P3831", "P527"),
                spec.routes().get(1).steps().stream()
                        .map(step -> step.relation().relationId()).toList());
        assertEquals(spec.routes(), WikidataRelationRouteSpec.parse(spec.toJson()).routes());
    }
}
