package domain.runtime;

import domain.runtime.WikidataDynamicObjectJsonStore;

import domain.runtime.WikidataDynamicObject;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import domain.provenance.InstanceSources;
import domain.provenance.Source;
import org.junit.jupiter.api.io.TempDir;
import domain.DomainField;
import domain.DomainSchemas;
import domain.compile.transform.ProductCompiler;
import domain.config.FieldCardinality;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.GroupTemplate;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotFieldGraphStoreTest {

    @TempDir File dir;

    @Test void separateChildGroupsAreStructuralInTheGroupSchemaWhenTheFieldIsInherited()
            throws Exception {
        var model = new GeneratedProjectModel();
        model.rootClass(new GeneratedClassModel("Language"));
        var base = new GeneratedClassModel("FamilyBase");
        base.addField("subfamilies", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("LanguageFamily");
        model.addClass(base);
        var family = new GeneratedClassModel("LanguageFamily");
        family.baseClassName(base.className());
        family.addField("members", FieldType.ENTITY, FieldCardinality.COLLECTION)
                .entityClassName("Language");
        model.addClass(family);
        model.putGroupTemplate(new GroupTemplate("Language families", family, "", "members", "subfamilies"));
        var subgroup = new GeneratedClassModel("FamilyExtension");
        subgroup.baseClassName(family.className());
        model.addClass(subgroup);

        var product = ProductCompiler.classSchemas(model);
        assertTrue(product.structuralFields("LanguageFamily").contains("subfamilies"));
        assertTrue(product.structuralFields("FamilyExtension").contains("subfamilies"));
        assertFalse(product.structuralFields("FamilyBase").contains("subfamilies"));

        var file = new File(dir, "child-groups.snapshot.json");
        var store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(List.of(wdo("Q1", "LanguageFamily", false)), file, model);
        var graph = store.loadAllWithFieldGraph(file).fieldGraph();
        assertTrue(graph.types.get("LanguageFamily").fields.get("subfamilies").structural);
        assertTrue(graph.types.get("FamilyExtension").fields.get("subfamilies").structural);
        assertFalse(graph.types.get("FamilyBase").fields.get("subfamilies").structural);
        assertFalse(graph.types.get("LanguageFamily").fields.get("members").structural);
    }

    @Test void relationRouteCoverageAndItsNestedOperationSchemaRoundTrip()
            throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel character = new GeneratedClassModel("Character");
        var children = character.addField(
                "children", FieldType.ENTITY, FieldCardinality.COLLECTION);
        children.entityClassName("Character");
        domain.config.FieldSourceBindings.put(children,
                new domain.datasource.api.SourceBinding(
                        domain.datasource.api.SourceBindingTarget.fieldValue(
                                "Character", "children",
                                domain.datasource.api.SourceBindingSlot.PRIMARY_FIELD_VALUE),
                        new domain.datasource.api.SourceRecipe("wikidata", "relation-routes",
                                Map.of("routes", "[{\"id\":\"direct\",\"steps\":["
                                        + "{\"relation\":\"P40\","
                                        + "\"direction\":\"OUTGOING\"}]}]"))));
        model.rootClass(character);

        WikidataDynamicObject owner = wdo("Q101", "Character", false);
        owner.addWikidataRelationRouteMatch(new domain.provenance.WikidataRelationRouteMatch(
                "Character", "children", "direct", "Direct child",
                new domain.provenance.WikidataSource("Q201", "Antiphantes"),
                domain.provenance.WikidataRelationRouteMatch.Status.RETAINED,
                List.of("Q200$60ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d")));
        File file = new File(dir, "route-coverage.snapshot.json");
        WikidataDynamicObjectJsonStore store = new WikidataDynamicObjectJsonStore();

        store.saveWithFieldGraph(List.of(owner), file, model);
        var loaded = store.loadAllWithFieldGraph(file);

        var restored = loaded.objects().getFirst()
                .wikidataRelationRouteMatches().getFirst();
        assertEquals("direct", restored.routeId());
        assertEquals("Q201", restored.terminal().qid());
        assertEquals(domain.provenance.WikidataRelationRouteMatch.Status.RETAINED,
                restored.status());
        assertEquals(List.of("Q200$60ee0b7c-4158-d5d2-5cb3-4cbe2aa6e82d"), restored.statements(),
                "the statements that proved the path survive save and load (#590)");
        SnapshotDomain domain = new SnapshotDomain(
                loaded.objects(), loaded.fieldGraph());
        assertNull(domain.fieldSchema("Character").field("wikidataRelationRouteMatches"));
        assertNull(domain.fieldSchema("Character").field("wikidataStatements"));
        var transform = new domain.transform.ui.TransformController(domain, null);
        List<String> paths = transform.fields("Character").stream()
                .map(DomainField::field).toList();
        assertTrue(paths.contains("wikidataRelationRouteMatches.route"),
                paths.toString());
        assertTrue(paths.contains("wikidataRelationRouteMatches.status"),
                paths.toString());
        assertTrue(paths.contains("wikidataRelationRouteMatches.coverage"),
                paths.toString());
        assertEquals("WikidataRelationRouteMatch", transform.operationFieldSchema("Character")
                .field("wikidataRelationRouteMatches").targetType());
        var operationFields = DomainSchemas.fieldTypes(transform::operationFieldSchema, "Character");
        var operationRoute = operationFields.field("wikidataRelationRouteMatches");
        assertFalse(operationRoute.structural(), "the original field remains selectable for Transform operations");
        assertTrue(operationRoute.nested().fieldNames().contains("route"));
        assertTrue(transform.addField("Character", "note", objectview.field.FieldKind.TEXT));
        assertNotNull(transform.fieldSchema("Character").field("note"));
        assertNull(transform.fieldSchema("Character").field("wikidataRelationRouteMatches"));
        assertNotNull(transform.operationFieldSchema("Character").field("wikidataRelationRouteMatches"));
    }

    @Test void generatedModelEnrichesOnlyTheFieldGraph() throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel state = new GeneratedClassModel("State");
        state.addField("population", FieldType.NUMBER, FieldCardinality.SINGLE);
        state.addField("tags", FieldType.STRING, FieldCardinality.COLLECTION);
        state.addField("admissionDate", FieldType.DATE, FieldCardinality.SINGLE);
        model.rootClass(state);

        WikidataDynamicObject instance = wdo("Q1", "State", false);
        instance.put("population", 10L);
        instance.put("tags", new ArrayList<>());
        List<WikidataDynamicObject> objects = new ArrayList<>(List.of(instance));

        File fallbackFile = new File(dir, "generated-fallback.snapshot.json");
        File richFile = new File(dir, "generated-rich.snapshot.json");
        WikidataDynamicObjectJsonStore store = new WikidataDynamicObjectJsonStore();
        store.save(objects, fallbackFile);
        store.saveWithFieldGraph(objects, richFile, model);

        ObjectNode fallback = (ObjectNode) store.mapper().readTree(fallbackFile);
        ObjectNode rich = (ObjectNode) store.mapper().readTree(richFile);
        fallback.remove("fieldGraph");
        rich.remove("fieldGraph");
        assertEquals(fallback, rich,
                "model enrichment must not change roots or entity values");

        SnapshotFieldGraph fallbackGraph =
                store.loadAllWithFieldGraph(fallbackFile).fieldGraph();
        SnapshotFieldGraph richGraph =
                store.loadAllWithFieldGraph(richFile).fieldGraph();
        assertFalse(fallbackGraph.types.get("State").fields
                .containsKey("admissionDate"));
        SnapshotFieldGraph.TypeShape richState = richGraph.types.get("State");
        assertTrue(richState.fields.containsKey("admissionDate"));
        assertEquals("Date", richState.fields.get("admissionDate").typeLabel());
        assertEquals("Collection<String>", richState.fields.get("tags").typeLabel());
        var source = richGraph.fieldSchema("State", java.util.Set.of())
                .field("wikidataSource");
        assertEquals("Wikidata source", source.label());
        assertEquals(objectview.field.FieldRole.PROVENANCE, source.role());
        SnapshotDomain domain = new SnapshotDomain(
                store.loadAllWithFieldGraph(richFile).objects(), richGraph);
        assertFalse(domain.fields("State").stream()
                .anyMatch(field -> "wikidataSource".equals(field.field())),
                "inspectable provenance is not a domain-operation field");
    }

    @Test void aLoadedDomainsSourcesAreNeverWrittenBackIntoTheSnapshot() throws Exception {
        var model = new GeneratedProjectModel();
        var person = new GeneratedClassModel("Person");
        domain.config.ClassSourceBindings.wikipediaArticle(person, true);
        model.rootClass(person);
        var entity = wdo("Q42", "Person", false);
        entity.enwikiTitle("Douglas Adams");
        entity.put("description", "writer");

        var store = new WikidataDynamicObjectJsonStore();
        File initial = new File(dir, "original.snapshot.json");
        store.saveWithFieldGraph(List.of(entity), initial, model);
        var loaded = store.loadAllWithFieldGraph(initial);
        var pool = new ArrayList<>(loaded.objects());
        var product = domain.compile.transform.ProductCompiler.compile(model, pool);
        var fields = objectview.field.FieldSet.of(pool.getFirst());
        List<?> origins = assertInstanceOf(List.class, fields.read(InstanceSources.FIELD));
        assertEquals(List.of("Q42", "enwiki:Douglas Adams"),
                origins.stream().map(Source.class::cast).map(Source::id).toList());

        File saved = new File(dir, "resaved.snapshot.json");
        store.saveWithFieldGraph(pool, saved, product);
        var storedGraph = store.loadAllWithFieldGraph(saved).fieldGraph();
        assertNotNull(storedGraph.fieldSchema("Person", java.util.Set.of()).field("wikidataSource"));
        assertNotNull(storedGraph.fieldSchema("Person", java.util.Set.of()).field("wikipediaSource"));
        assertFalse(java.nio.file.Files.readString(saved.toPath()).contains(
                InstanceSources.FIELD));
    }

    @Test void generatedModelSubclassHierarchySurvivesTheRichSave() throws Exception {
        // Phase B relies on this: a generated model's subclass (baseClassName) must round-trip
        // through the rich save, so its baseType edge and its own field survive save -> load.
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        person.addField("name", FieldType.STRING, FieldCardinality.SINGLE);
        model.addClass(person);
        GeneratedClassModel director = new GeneratedClassModel("Director");
        director.baseClassName("Person");
        director.addField("credits", FieldType.NUMBER, FieldCardinality.SINGLE);
        model.addClass(director);
        model.rootClass(person);

        WikidataDynamicObject alice = wdo("Q1", "Director", false);
        alice.put("name", "Alice");
        alice.put("credits", 12L);
        WikidataDynamicObject bob = wdo("Q2", "Person", false);
        bob.put("name", "Bob");

        File file = new File(dir, "generated-subclass.snapshot.json");
        WikidataDynamicObjectJsonStore store = new WikidataDynamicObjectJsonStore();
        store.saveWithFieldGraph(new ArrayList<>(List.of(alice, bob)), file, model);

        var loaded = store.loadAllWithFieldGraph(file);
        SnapshotDomain restored = new SnapshotDomain(loaded.objects(), loaded.fieldGraph());

        assertEquals("Person", restored.baseType("Director"),
                "the model's subclass hierarchy survives the rich save");
        assertNotNull(restored.fieldSchema("Director").field("credits"),
                "the subclass's own field survives");
        assertNull(restored.fieldSchema("Person").field("credits"),
                "the subclass field does not leak onto the base");
        assertEquals(2, restored.instancesOf("Person").size(),
                "a Director is polymorphically a Person after reload");
    }

    @Test void selfReferenceDecisionsSurviveWithoutTheDroppedObjects() throws Exception {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel nomination = new GeneratedClassModel("Nomination");
        model.rootClass(nomination);
        WikidataDynamicObject kept = wdo("Q1$a", "Nomination", false);
        var statementSource = new domain.provenance.WikidataStatementSource(
                "Q1$a", "Q1", "P1411", "Q2", "Category", "preferred",
                Map.of("P805", List.of("Q3")),
                List.of(new domain.provenance.WikidataStatementSource.Reference(
                        "reference-hash", Map.of("P248", List.of("Q4")))));
        kept.addWikidataStatementSource(statementSource);
        var ledger = new domain.compile.transform.SelfReferenceLedger(true, List.of(
                new domain.compile.transform.SelfReferenceLedger.Entry(
                        domain.compile.transform.SelfReferenceLedger.Decision.DROPPED,
                        "Nomination", "dropped", "phantom", "real", "witness",
                        List.of("category", "ceremony"), "same-slot witness",
                        statementSource, statementSource),
                new domain.compile.transform.SelfReferenceLedger.Entry(
                        domain.compile.transform.SelfReferenceLedger.Decision.SUSPECTED,
                        "Nomination", "suspect", "survivor", "", "",
                        List.of(), "survived", null, null)));
        File file = new File(dir, "self-reference-ledger.snapshot.json");

        new WikidataDynamicObjectJsonStore().saveWithFieldGraph(
                List.of(kept), file, model, List.of(),
                domain.datasource.graph.GraphDiscoveryState.EMPTY, ledger);
        var loaded = new WikidataDynamicObjectJsonStore().loadAllWithFieldGraph(file);

        assertEquals(List.of("Q1$a"), loaded.objects().stream()
                .map(WikidataDynamicObject::getIdentifier).toList());
        assertEquals(statementSource.getDisplayName(), loaded.objects().getFirst()
                .wikidataStatementSources().getFirst().getDisplayName());
        assertEquals(ledger, loaded.selfReferences(),
                "the decision about an absent object is snapshot metadata, not a field");
    }

    @Test void graphRoundTripsWithInlineValuesAndDrivesDomainWithoutInstanceScan()
            throws Exception {
        WikidataDynamicObject laureate = wdo("L1", "Laureate", false);
        laureate.put("portrait", "portrait.jpg");

        WikidataDynamicObject motivation = wdo(null, "Motivation", true);
        motivation.put("action", "promotion");
        motivation.put("topics", List.of("international law"));

        WikidataDynamicObject wrapper =
                wdo(null, "LaureatesWithMotivation", true);
        wrapper.put("laureates", List.of(laureate));
        wrapper.put("motivation", motivation);

        WikidataDynamicObject prize = wdo("P1", "NobelPrize", false);
        prize.put("laureatesWithMotivation", List.of(wrapper));

        File file = new File(dir, "nobel.snapshot.json");
        WikidataDynamicObjectJsonStore store =
                new WikidataDynamicObjectJsonStore();
        store.save(List.of(prize, laureate), file);

        WikidataDynamicObjectJsonStore.LoadedSnapshot loaded =
                store.loadAllWithFieldGraph(file);
        assertEquals(SnapshotFieldGraph.FORMAT_VERSION,
                loaded.fieldGraph().version);
        assertTrue(loaded.fieldGraph().types.get("Motivation").valueObject);
        assertFalse(loaded.fieldGraph().memberTypes().contains("Motivation"),
                "inline VALUE types are graph nodes, not selectable members");

        // Destroy the runtime values after load. The domain must still expose its
        // complete nested schema because the persisted graph is authoritative.
        loaded.objects().forEach(o -> o.dynamicFields().clear());
        SnapshotDomain domain = new SnapshotDomain(
                new ArrayList<>(loaded.objects()), loaded.fieldGraph());
        List<String> fields = domain.fields("NobelPrize").stream()
                .map(DomainField::field).toList();

        assertTrue(fields.contains(
                "laureatesWithMotivation.motivation.action"), fields.toString());
        assertTrue(fields.contains(
                "laureatesWithMotivation.laureates.portrait"), fields.toString());
    }

    @Test void preGraphSnapshotMustBeRegenerated()
            throws Exception {
        WikidataDynamicObject laureate = wdo("L1", "Laureate", false);
        laureate.put("portrait", "portrait.jpg");
        File file = new File(dir, "legacy.snapshot.json");
        WikidataDynamicObjectJsonStore store =
                new WikidataDynamicObjectJsonStore();
        store.save(List.of(laureate), file);

        ObjectNode json = (ObjectNode) store.mapper().readTree(file);
        json.remove("fieldGraph");
        json.put("version", 2);
        store.mapper().writeValue(file, json);

        java.io.IOException failure = assertThrows(java.io.IOException.class,
                () -> store.loadAllWithFieldGraph(file));
        assertTrue(failure.getMessage().contains("regenerate"));
    }

    @Test void previousFlatSnapshotVersionMustBeRegenerated() throws Exception {
        File file = new File(dir, "previous.snapshot.json");
        WikidataDynamicObjectJsonStore store =
                new WikidataDynamicObjectJsonStore();
        store.save(List.of(wdo("L1", "Laureate", false)), file);

        ObjectNode json = (ObjectNode) store.mapper().readTree(file);
        json.put("version", 5);
        store.mapper().writeValue(file, json);

        java.io.IOException failure = assertThrows(java.io.IOException.class,
                () -> store.loadAllWithFieldGraph(file));
        assertTrue(failure.getMessage().contains("regenerate"));
    }

    @Test void bareReferencesKeepTheirTransparentTextShape()
            throws Exception {
        WikidataDynamicObject film =
                new WikidataDynamicObject("Q11424", "film"); // deliberately unstamped
        WikidataDynamicObject work = wdo("W1", "Work", false);
        work.put("type", List.of(film));

        File file = new File(dir, "bare-reference.snapshot.json");
        WikidataDynamicObjectJsonStore store =
                new WikidataDynamicObjectJsonStore();
        store.save(List.of(work), file);

        var graph = store.loadAllWithFieldGraph(file).fieldGraph();
        SnapshotFieldGraph.FieldShape type =
                graph.types.get("Work").fields.get("type");
        assertTrue(type.collection);
        assertFalse(type.reference,
                "an unstamped label object must remain transparent to rendering");
        assertEquals("Collection<String>", type.typeLabel());
    }

    @Test void anExplicitlyRootlessCurrentSnapshotStaysRootless()
            throws Exception {
        WikidataDynamicObject group = wdo("All", "ViewableGroup", false);
        File file = new File(dir, "group-only.snapshot.json");
        WikidataDynamicObjectJsonStore store =
                new WikidataDynamicObjectJsonStore();

        store.saveWithGroupRootBindings(
                List.of(), List.of(new WikidataDynamicObjectJsonStore.GroupRootBinding(
                        "State", group)), file, null);

        var loaded = store.loadAllWithFieldGraph(file);
        assertTrue(loaded.memberRoots().isEmpty());
        assertEquals(List.of("All"), loaded.groupRoots().stream()
                .map(WikidataDynamicObject::getIdentifier).toList());
        assertEquals(List.of("State"), loaded.groupRootBindings().stream()
                .map(WikidataDynamicObjectJsonStore.LoadedGroupRoot::memberType).toList());
    }

    @Test void anUnsupportedFieldValueFailsBeforeADeadSnapshotIsWritten() {
        WikidataDynamicObject object = wdo("Q1", "Thing", false);
        object.put("opaque", new Object());
        File file = new File(dir, "unsupported.snapshot.json");

        java.io.IOException failure = assertThrows(java.io.IOException.class,
                () -> new WikidataDynamicObjectJsonStore().save(List.of(object), file));

        assertTrue(failure.getMessage().contains("Unsupported snapshot field value"));
        assertFalse(file.exists(), "validation must precede opening the destination file");
    }

    @Test void aDeepReachableEntityGraphIsSavedWithoutUsingTheJavaCallStack()
            throws Exception {
        int depth = 6_000;
        WikidataDynamicObject root = wdo("Q0", "Node", false);
        WikidataDynamicObject current = root;
        for (int i = 1; i < depth; i++) {
            WikidataDynamicObject next = wdo("Q" + i, "Node", false);
            current.put("next", List.of(next));
            current = next;
        }
        File file = new File(dir, "deep-entity-graph.snapshot.json");
        WikidataDynamicObjectJsonStore store = new WikidataDynamicObjectJsonStore();

        store.save(List.of(root), file);

        var loaded = store.loadAllWithFieldGraph(file);
        assertEquals(depth, loaded.objects().size(),
                "every entity reached through the deep path must be pooled");
        assertEquals("Q0", loaded.memberRoots().getFirst().getIdentifier());
    }

    @Test void loadingAFlattenedSnapshotDoesNotMaterializeAJsonTree()
            throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper treeRejectingMapper =
                new com.fasterxml.jackson.databind.ObjectMapper() {
                    @Override
                    public com.fasterxml.jackson.databind.JsonNode readTree(File file) {
                        throw new AssertionError(
                                "the complete snapshot must not be materialized as a tree");
                    }
                };
        WikidataDynamicObjectJsonStore store =
                new WikidataDynamicObjectJsonStore(treeRejectingMapper);
        WikidataDynamicObject target = wdo("Q2", "Node", false);
        WikidataDynamicObject root = wdo("Q1", "Node", false);
        root.put("next", List.of(target));
        File file = new File(dir, "streamed-load.snapshot.json");
        store.save(List.of(root), file);

        var loaded = store.loadAllWithFieldGraph(file);

        assertEquals(2, loaded.objects().size());
        assertSame(loaded.objects().stream()
                        .filter(value -> "Q2".equals(value.getIdentifier()))
                        .findFirst().orElseThrow(),
                ((List<?>) loaded.memberRoots().getFirst().get("next")).getFirst(),
                "streaming must still resolve references to the shared entity shell");
    }

    private static WikidataDynamicObject wdo(
            String id, String type, boolean valueObject) {
        WikidataDynamicObject object =
                new WikidataDynamicObject(id, type);
        object.type(type);
        object.valueObject(valueObject);
        return object;
    }
}
