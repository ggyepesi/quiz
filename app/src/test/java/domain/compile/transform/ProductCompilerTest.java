package domain.compile.transform;

import org.junit.jupiter.api.Test;
import domain.provenance.InstanceSources;
import domain.transform.app.ProductDomain;
import domain.DomainField;
import domain.curation.Correction;
import domain.curation.Corrections;
import objectview.field.FieldPath;
import quiz.web.ViewableJson;
import objectview.field.FieldSet;
import objectview.media.MediaValueData;
import objectview.viewconfig.FieldTypeSource;
import domain.runtime.WikidataDynamicObject;
import domain.config.FieldCardinality;
import domain.datasource.schema.FieldType;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.ClassSourceBindings;
import domain.config.FieldProductionKind;
import domain.config.OwnedClassSemantics;
import domain.config.StatementClassSource;
import domain.config.StatementIdentity;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import domain.DomainModel;

/**
 * The compile step reads the declared model as the authority: a reference to a
 * modeled class stays a reference (labelled by class), a reference to an UNMODELED
 * class collapses to a display string, cardinality comes from the model, the reify
 * undeclared reify `source` and legacy embedded `wikidata` values are removed, datasource fields
 * use their shared declarations, and QID is never a field.
 */
class ProductCompilerTest {

    @Test void aSingleValuedFieldProjectsItsFirstUsableValueWithoutDiscardingTheSavedList() {
        var project = new GeneratedProjectModel();
        var base = project.getOrCreateClass("MythicBeing");
        base.addField("portrait", FieldType.IMAGE, FieldCardinality.SINGLE);
        base.addField("artwork", FieldType.IMAGE, FieldCardinality.COLLECTION);
        base.addField("epithet", FieldType.STRING, FieldCardinality.SINGLE);
        var deity = project.getOrCreateClass("Deity");
        deity.baseClassName(base.className());
        project.rootClass(deity);
        var entity = new WikidataDynamicObject("Q1", "A deity");
        entity.type(deity.className());
        var image = new MediaValueData("First", "https://example.test/first.jpg", false);
        var other = new MediaValueData("Second", "https://example.test/second.jpg", false);
        var supplied = List.of("not an image", image, other);
        entity.put("portrait", supplied);
        entity.put("artwork", List.of(image, other));
        entity.put("epithet", List.of("Vanadís", "Mardöll"));

        var domain = ProductCompiler.compile(project, List.of(entity));
        var fields = FieldSet.of(entity, domain.fieldSchema(deity.className()));
        assertFalse(fields.field("portrait").collection());
        assertSame(image, fields.read("portrait"));
        assertEquals(supplied, entity.dynamicFieldValues().get("portrait"),
                "the view projection never rewrites the source values");
        assertEquals(List.of(image, other), fields.read("artwork"),
                "declared image collections still show every image");
        assertEquals("Vanadís", fields.read("epithet"),
                "the rule is the field's declared count, not something special about images");
        assertEquals(List.of("Vanadís", "Mardöll"), entity.dynamicFieldValues().get("epithet"));
    }

    private static GeneratedProjectModel model() {
        GeneratedProjectModel m = new GeneratedProjectModel();

        GeneratedClassModel osc = new GeneratedClassModel("OscarNominations");
        m.rootClass(osc);

        // A declared class used as a reference target (a member once instances exist).
        m.addClass(new GeneratedClassModel("Category"));
        // A declared-but-bare label class.
        m.addClass(new GeneratedClassModel("Type"));

        GeneratedClassModel nom = new GeneratedClassModel("Nomination");
        nom.statementSource(new StatementClassSource(
                "OscarNominations", "P1411"));   // -> reify `source` back-ref
        ref(nom, "nominee", "OscarNominations", FieldCardinality.SINGLE);
        ref(nom, "forWork", "ForWork", FieldCardinality.SINGLE);      // ForWork is UNMODELED
        ref(nom, "target", "Category", FieldCardinality.COLLECTION);
        // presenter targets a MODELED member class, but its referent is unstamped.
        ref(nom, "presenter", "OscarNominations", FieldCardinality.SINGLE);
        nom.addField("won", FieldType.BOOLEAN, FieldCardinality.SINGLE);
        // A statement class states its key; nothing chooses one for it. This is what
        // the editor offers — the triple's own components — accepted explicitly.
        nom.canonical().keyFields().addAll(
                StatementIdentity.structuralKey(nom));
        m.addClass(nom);

        return m;
    }

    private static void ref(GeneratedClassModel c, String name,
                            String target, FieldCardinality card) {
        GeneratedFieldModel f = c.addField(name, FieldType.ENTITY, card);
        f.entityClassName(target);
    }

    private static WikidataDynamicObject substantive(String qid, String name) {
        WikidataDynamicObject o = new WikidataDynamicObject(qid, name);
        o.put("marker", "x");   // a field beyond `wikidata` so it isn't bare
        return o;
    }

    private static List<WikidataDynamicObject> pool() {
        WikidataDynamicObject osc = substantive("Q1", "The Nominee");
        osc.type("OscarNominations");
        osc.put("wikidata", "http://www.wikidata.org/entity/Q1");   // a real entity
        // P31 `type` with a real value plus Wikimedia-meta noise to be filtered.
        osc.put("type", new java.util.ArrayList<>(List.of(
                new WikidataDynamicObject("Q11424", "film"),
                new WikidataDynamicObject("Q13406463", "Wikimedia list article"))));

        WikidataDynamicObject film = substantive("Q2", "Schindler's List");   // ForWork

        // Category is stamped but identity-only (only the wikidata link) — still a
        // member, and now the link makes it a fielded (expandable) reference.
        WikidataDynamicObject cat = new WikidataDynamicObject("Q3", "Best Picture");
        cat.type("Category");
        cat.put("wikidata", "http://www.wikidata.org/entity/Q3");

        WikidataDynamicObject nom = new WikidataDynamicObject("Q4-abc", "Nomination 1");
        nom.type("Nomination");         // a reified statement — no wikidata link
        nom.put("nominee", osc);
        nom.put("forWork", film);
        nom.put("target", new java.util.ArrayList<>(List.of(cat)));
        // presenter's referent is an unstamped person — NOT a member of any class.
        nom.put("presenter", new WikidataDynamicObject("Q900", "A Presenter"));
        nom.put("won", Boolean.TRUE);
        nom.put("source", osc);   // the reify back-ref

        osc.put("__Nomination", new java.util.ArrayList<>(List.of(nom)));  // reify forward list

        return new java.util.ArrayList<>(List.of(osc, cat, nom));
    }

    private static DomainField field(ProductDomain d, String type, String path) {
        for (DomainField f : d.fields(type)) {
            if (f.field().equals(path)) {
                return f;
            }
        }
        return null;
    }

    @Test void declaredStampedClassesAreMembersIncludingIdentityOnly() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        // Category IS stamped (identity-only) -> a member you can select/group by.
        // Type is never stamped -> stays a reference-only label, not a member.
        assertEquals(List.of("OscarNominations", "Category", "Nomination"), d.types());
    }

    /** #439: which objects compilation normalizes is decided by membership, not by the
     *  primary carrier name — a declared class's member whose carrier is undeclared is
     *  still this model's instance, while a saved group root (no declared class) is not. */
    @Test void aMemberWhoseCarrierIsUndeclaredIsStillNormalized() {
        List<WikidataDynamicObject> pool = pool();
        WikidataDynamicObject member = substantive("Q5", "Another nominee");
        member.type("ImportedCarrier");
        member.assignClass("OscarNominations");
        member.put("wikidata", "http://www.wikidata.org/entity/Q5");
        WikidataDynamicObject group = substantive("Q6", "a group root");
        group.type("ViewableGroup");
        group.put("wikidata", "http://www.wikidata.org/entity/Q6");
        pool.add(member);
        pool.add(group);

        ProductCompiler.compile(model(), pool);

        assertEquals("ImportedCarrier", member.typeName());
        assertNull(member.get("wikidata"),
                "a declared class's member is normalized whatever its carrier");
        assertNotNull(group.get("wikidata"),
                "an object of no declared class is left as it was saved");
    }

    @Test void compiledSchemaDeclaresWhichClassesHaveIndependentEntityIdentity() {
        ProductDomain domain = ProductCompiler.compile(model(), pool());

        assertTrue(domain.entityIdentity("OscarNominations"));
        assertFalse(domain.entityIdentity("Nomination"),
                "a statement record is DERIVED even when its identifier is synthetic");
        assertFalse(domain.entityIdentity("DoesNotExist"));
    }

    @Test void modeledReferenceStaysAReference() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        DomainField nominee = field(d, "Nomination", "nominee");
        assertNotNull(nominee);
        assertTrue(nominee.reference(), "nominee -> modeled OscarNominations");
        assertEquals("OscarNominations",
                d.fieldTypes("Nomination").field("nominee").typeLabel());
    }

    @Test void unmodeledReferenceCollapsesToString() {
        List<WikidataDynamicObject> pool = pool();
        ProductDomain d = ProductCompiler.compile(model(), pool);

        DomainField forWork = field(d, "Nomination", "forWork");
        assertNotNull(forWork);
        assertFalse(forWork.reference(), "forWork -> unmodeled ForWork, a string");
        assertEquals("String", d.fieldTypes("Nomination").field("forWork").typeLabel());

        // The instance value itself was collapsed to the display name.
        WikidataDynamicObject nom = pool.stream()
                .filter(o -> "Nomination".equals(o.typeName())).findFirst().orElseThrow();
        assertEquals("Schindler's List", nom.dynamicFieldValues().get("forWork"));
        assertTrue(d.entityOrigin("Nomination", FieldPath.parse("forWork")),
                "collapsed String retains its entity-field provenance");
    }

    @Test void explicitlyUnclassedEntityRemainsAGenericReference() {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel deity = new GeneratedClassModel("EgyptianDeity");
        GeneratedFieldModel associatedAnimal = deity.addField(
                "associatedAnimal", FieldType.ENTITY, FieldCardinality.COLLECTION);
        associatedAnimal.unclassedEntity(true);
        project.rootClass(deity);

        WikidataDynamicObject cat = new WikidataDynamicObject("Q146", "cat");
        WikidataDynamicObject bastet = substantive("Q146007", "Bastet");
        bastet.type("EgyptianDeity");
        bastet.put("associatedAnimal", new java.util.ArrayList<>(List.of(cat)));

        ProductDomain domain = ProductCompiler.compile(
                project, new java.util.ArrayList<>(List.of(bastet, cat)));

        DomainField field = field(domain, "EgyptianDeity", "associatedAnimal");
        assertNotNull(field);
        assertTrue(field.reference(),
                "unclassedEntity explicitly keeps identity without naming a class");
        assertEquals("List<Viewable>",
                domain.fieldTypes("EgyptianDeity").field("associatedAnimal").typeLabel());
        assertSame(cat, ((List<?>) bastet.get("associatedAnimal")).getFirst(),
                "the entity must not collapse to its display-name text");
    }

    @Test void statementQualifiersKeepTheDeclaredFieldNameOnDesktopAndWeb() {
        var project = model();
        var qualifier = project.findClass("Nomination")
                .addField("subjectHasRole", FieldType.ENTITY, FieldCardinality.SINGLE);
        qualifier.unclassedEntity(true);
        qualifier.mapping().qualifierPid("P2868");
        qualifier.mapping().qualifierLabel("subject has role");
        var instances = pool();
        var nomination = instances.stream().filter(value -> value.typeName().equals("Nomination"))
                .findFirst().orElseThrow();
        nomination.put(qualifier.name(), new WikidataDynamicObject("Q1", "Example role"));

        var domain = ProductCompiler.compile(project, instances);
        assertEquals(qualifier.name(), domain.fieldSchema("Nomination").field(qualifier.name()).label());
        var web = ViewableJson.fieldOf(nomination, qualifier.name());
        assertNotNull(web);
        assertEquals(qualifier.name(), web.name());
        assertNull(web.heading(), "The web uses the declared name when it has no separate heading");
    }

    @Test void ownedClassOwnerRemainsAPolymorphicReference() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        GeneratedFieldModel discoveryField = person.addField(
                "discovery", FieldType.ENTITY, FieldCardinality.SINGLE);
        discoveryField.entityClassName("Discovery");
        discoveryField.mapping().productionKind(
                FieldProductionKind.OWNED_COMPONENT);
        GeneratedClassModel discovery = new GeneratedClassModel("Discovery");
        discovery.ownedClass(true);
        model.rootClass(person);
        model.addClass(discovery);
        WikidataDynamicObject owner = substantive("Q1", "Discovered body");
        owner.type("Person");
        OwnedComponents.Result composed = OwnedComponents.apply(
                model, List.of(owner), null, null);
        WikidataDynamicObject component = composed.components().get(0);
        List<WikidataDynamicObject> pool = new java.util.ArrayList<>(
                List.of(owner, component));

        ProductDomain domain = ProductCompiler.compile(model, pool);

        assertSame(owner, component.get("owner"));
        assertTrue(field(domain, "Discovery", "owner").reference());
        assertEquals(OwnedClassSemantics.OWNER_ROLE,
                domain.fieldTypes("Discovery").field("owner").typeLabel(),
                "the named owner role, never the Java Viewable interface");
    }

    /**
     * The panel is never handed the compiled domain directly — the workbench wraps it in
     * a WorkingDomain (base + derived classes). A wrapper that does not FORWARD this
     * question inherits the interface default, which answers from the runtime FieldRef;
     * a collapsed reference is no longer one, so the default says "not an entity field"
     * for exactly the fields that were, and every Unnamed count reads zero.
     */
    @Test void entityProvenanceSurvivesTheWorkingDomainWrapper() {
        ProductDomain compiled = ProductCompiler.compile(model(), pool());
        DomainModel working =
                new domain.transform.ui.WorkingDomain(compiled);

        assertTrue(working.entityOrigin("Nomination", FieldPath.parse("forWork")),
                "a wrapper that drops this reports zero unnamed references everywhere");
        assertFalse(working.entityOrigin("Nomination", FieldPath.parse("won")));
    }

    @Test void ordinaryScalarDoesNotAcquireEntityProvenance() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        assertFalse(d.entityOrigin("Nomination", FieldPath.parse("won")));
    }

    @Test void qidScopedLabelRepairSurvivesCollapseOnTheNextLoad() {
        List<WikidataDynamicObject> first = unresolvedWorkPool();
        ProductCompiler.compile(model(), first);
        assertEquals("Q95709545", nomination(first).get("forWork"));

        // A new load starts from the snapshot graph again. Curation applies before
        // ProductCompiler, so collapse now sees the repaired entity display label.
        List<WikidataDynamicObject> reloaded = unresolvedWorkPool();
        Corrections.apply(reloaded, List.of(() -> List.of(
                Correction.entityLabel("Q95709545", "Mary Ramos", "wikidata"))));
        ProductCompiler.compile(model(), reloaded);

        assertEquals("Mary Ramos", nomination(reloaded).get("forWork"));
    }

    private static List<WikidataDynamicObject> unresolvedWorkPool() {
        WikidataDynamicObject work =
                new WikidataDynamicObject("Q95709545", "Q95709545");
        WikidataDynamicObject nomination =
                new WikidataDynamicObject("Q4-test", "Nomination");
        nomination.type("Nomination");
        nomination.put("forWork", work);
        return new java.util.ArrayList<>(List.of(nomination, work));
    }

    private static WikidataDynamicObject nomination(List<WikidataDynamicObject> pool) {
        return pool.stream().filter(o -> "Nomination".equals(o.typeName()))
                .findFirst().orElseThrow();
    }

    @Test void cardinalityComesFromTheModel() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        DomainField target = field(d, "Nomination", "target");
        assertNotNull(target);
        assertTrue(target.collection(), "target declared COLLECTION");
        assertTrue(target.reference());
        assertEquals("List<Category>",
                d.fieldTypes("Nomination").field("target").typeLabel());
    }

    @Test void datasourceSourceIsTheSameDeclaredFieldForEntitiesAndStatements() {
        List<WikidataDynamicObject> pool = pool();
        ProductDomain d = ProductCompiler.compile(model(), pool);

        // The reify `source` back-ref is the only structural field — plumbing.
        assertEquals(java.util.Set.of("source"), d.structuralFields("Nomination"));
        assertTrue(d.fieldTypes("Nomination").field("source").structural());
        assertNull(field(d, "Nomination", "source"), "not an operation argument");

        FieldTypeSource.FieldTypeInfo entitySource =
                d.fieldTypes("OscarNominations").field(InstanceSources.FIELD);
        FieldTypeSource.FieldTypeInfo statementSource =
                d.fieldTypes("Nomination").field(InstanceSources.FIELD);
        assertNotNull(entitySource);
        assertNotNull(statementSource);
        assertEquals("Sources", entitySource.label());
        assertEquals(objectview.field.FieldRole.PROVENANCE, entitySource.role());
        assertEquals(entitySource.label(), statementSource.label());
        assertEquals(entitySource.role(), statementSource.role());
        assertNull(d.fieldTypes("OscarNominations").field("Wikidata"),
                "TransformApp must not reconstruct the removed synthetic link");
        assertTrue(pool.stream().noneMatch(value ->
                        value.dynamicFieldValues().containsKey("wikidata")
                                || value.dynamicFieldValues().containsKey("Wikidata")),
                "the legacy embedded link must not survive as an undeclared extra");
    }

    @Test void configuredWikipediaSourceIsAReadableLinkedRuntimeField() throws Exception {
        GeneratedProjectModel project = new GeneratedProjectModel();
        GeneratedClassModel deity = new GeneratedClassModel("EgyptianDeity");
        ClassSourceBindings.wikipediaArticle(deity, true);
        project.rootClass(deity);
        WikidataDynamicObject amun = substantive("Q1268", "Amun");
        amun.type("EgyptianDeity");
        amun.enwikiTitle("Amun");

        ProductDomain domain = ProductCompiler.compile(
                project, new java.util.ArrayList<>(List.of(amun)));
        objectview.field.FieldSet fields = objectview.field.FieldSet.of(
                amun, domain.fieldSchema("EgyptianDeity"));

        domain.provenance.WikipediaSource source = assertInstanceOf(
                domain.provenance.WikipediaSource.class, InstanceSources.backing(amun).read("wikipediaSource"));
        assertEquals("https://en.wikipedia.org/wiki/Amun", source.url());
        assertTrue(objectview.field.FieldSet.of(source).displayField().link(),
                "the runtime value must retain its linked display declaration");
        assertFalse(amun.dynamicFieldValues().containsKey("wikipediaSource"),
                "derived provenance must not become duplicate persisted domain data");
    }

    @Test void aDeclaredStatementSourceFieldRemainsDomainData() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        model.rootClass(person);
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.statementSource(new StatementClassSource(
                "Person", "P39"));
        GeneratedFieldModel source = holding.addField(
                "source", FieldType.ENTITY, FieldCardinality.SINGLE);
        source.entityClassName("Person");
        source.mapping().productionKind(
                FieldProductionKind.STATEMENT_SUBJECT);
        model.addClass(holding);

        WikidataDynamicObject holder = substantive("Q1", "Holder");
        holder.type("Person");
        WikidataDynamicObject office = new WikidataDynamicObject("Q1$office", "Holding");
        office.type("OfficeHolding");
        office.put("source", holder);

        ProductCompiler.compile(model, new java.util.ArrayList<>(List.of(holder, office)));

        assertSame(holder, office.get("source"),
                "the declared statement subject is not legacy reification plumbing");
    }

    @Test void aDeclaredSourceFieldSurvivesWhenTheSubjectHasAnotherName() {
        GeneratedProjectModel model = new GeneratedProjectModel();
        GeneratedClassModel person = new GeneratedClassModel("Person");
        model.rootClass(person);
        GeneratedClassModel holding = new GeneratedClassModel("OfficeHolding");
        holding.statementSource(new StatementClassSource(
                "Person", "P39"));
        GeneratedFieldModel holderField = holding.addField(
                "holder", FieldType.ENTITY, FieldCardinality.SINGLE);
        holderField.entityClassName("Person");
        holderField.mapping().productionKind(
                FieldProductionKind.STATEMENT_SUBJECT);
        holding.addField("source", FieldType.STRING, FieldCardinality.SINGLE);
        model.addClass(holding);

        WikidataDynamicObject office = new WikidataDynamicObject("Q1$office", "Holding");
        office.type("OfficeHolding");
        office.put("source", "appointment gazette");

        ProductCompiler.compile(model, new java.util.ArrayList<>(List.of(office)));

        assertEquals("appointment gazette", office.get("source"),
                "a declared field is domain data whichever role the subject plays");
    }

    @Test void anUndeclaredStatementSourceIsRemoved() {
        List<WikidataDynamicObject> pool = pool();
        ProductCompiler.compile(model(), pool);
        WikidataDynamicObject nom = pool.stream()
                .filter(o -> "Nomination".equals(o.typeName())).findFirst().orElseThrow();

        assertFalse(nom.dynamicFieldValues().containsKey("source"),
                "the reify back-ref Nomination never declared is plumbing");
    }

    @Test void qidIsNeverAField() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        for (String type : d.types()) {
            for (DomainField f : d.fields(type)) {
                assertNotEquals("qid", f.field(), "qid must never surface as a field");
            }
        }
    }

    @Test void reifyForwardListIsDropped() {
        List<WikidataDynamicObject> pool = pool();
        ProductDomain d = ProductCompiler.compile(model(), pool);
        WikidataDynamicObject osc = pool.stream()
                .filter(o -> "OscarNominations".equals(o.typeName())).findFirst().orElseThrow();
        // One-directional (Constellation/Star): no auto-materialized inverse — not on
        // the instances, not in the schema.
        assertFalse(osc.dynamicFieldValues().containsKey("__Nomination"));
        assertFalse(osc.dynamicFieldValues().containsKey("nomination"));
        assertNull(d.fieldTypes("OscarNominations").field("nomination"));
    }

    @Test void anUnstampedReferentInADeclaredEntityFieldIsAbsent() {
        List<WikidataDynamicObject> pool = pool();
        ProductDomain d = ProductCompiler.compile(model(), pool);
        // The field remains modeled as an entity reference, but the unstamped value is
        // not permitted to become a chip with no compatible detail page.
        assertTrue(field(d, "Nomination", "presenter").reference());
        assertEquals("OscarNominations",
                d.fieldTypes("Nomination").field("presenter").typeLabel());
        WikidataDynamicObject nom = pool.stream()
                .filter(o -> "Nomination".equals(o.typeName())).findFirst().orElseThrow();
        assertFalse(nom.dynamicFieldValues().containsKey("presenter"));
    }

    @Test void aCompatibleStampedReferentNeedNotBeATopLevelPoolMember() {
        List<WikidataDynamicObject> pool = pool();
        WikidataDynamicObject nom = pool.stream()
                .filter(o -> "Nomination".equals(o.typeName())).findFirst().orElseThrow();
        WikidataDynamicObject presenter = new WikidataDynamicObject("Q900", "A Presenter");
        presenter.type("OscarNominations");
        nom.put("presenter", presenter);

        ProductCompiler.compile(model(), pool);

        assertSame(presenter, nom.get("presenter"));
        assertFalse(pool.contains(presenter),
                "type compatibility does not promote a nested referent to a top-level member");
    }

    @Test void referenceToAnEntityIsExpandableViaItsLink() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        FieldTypeSource ts = d.fieldTypes("Nomination");

        // target -> Category: a reference and therefore expandable.
        assertTrue(field(d, "Nomination", "target").reference());
        assertNotNull(ts.field("target").nested());
        assertNotNull(ts.field("target").nested().field(InstanceSources.FIELD));

        // nominee -> OscarNominations (fielded) stays expandable.
        assertNotNull(ts.field("nominee").nested());
    }

    @Test void extractionPlumbingStrippedAndNoiseFiltered() {
        List<WikidataDynamicObject> pool = pool();
        ProductCompiler.compile(model(), pool);
        WikidataDynamicObject osc = pool.stream()
                .filter(o -> "OscarNominations".equals(o.typeName())).findFirst().orElseThrow();

        // Extraction plumbing is stripped everywhere; provenance is read from the
        // declared wikidataSource property, not retained as a dynamic duplicate.
        for (WikidataDynamicObject o : pool) {
            assertFalse(o.dynamicFieldValues().containsKey("source"), o.getDisplayName());
            assertFalse(o.dynamicFieldValues().containsKey("wikidata"), o.getDisplayName());
            assertFalse(o.dynamicFieldValues().containsKey("Wikidata"), o.getDisplayName());
        }

        // Wikimedia-meta noise dropped from `type`; the real value survives.
        assertEquals("film", osc.dynamicFieldValues().get("type"));
    }

    @Test void instanceFieldsFollowTheClassOrderRegardlessOfInsertion() {
        WikidataDynamicObject cat = new WikidataDynamicObject("Q3", "Best Picture");
        cat.type("Category");
        WikidataDynamicObject nom = new WikidataDynamicObject("Q9-x", "N");
        nom.type("Nomination");
        // Inserted in REVERSE of the model order (nominee before won there).
        nom.put("won", Boolean.TRUE);
        nom.put("target", new java.util.ArrayList<>(List.of(cat)));
        nom.put("nominee", cat);

        List<WikidataDynamicObject> pool = new java.util.ArrayList<>(List.of(cat, nom));
        ProductCompiler.compile(model(), pool);

        List<String> order = new java.util.ArrayList<>(nom.dynamicFieldValues().keySet());
        assertTrue(order.indexOf("nominee") < order.indexOf("won"), order.toString());
        assertTrue(order.indexOf("nominee") < order.indexOf("target"), order.toString());
    }

    @Test void booleanFieldIsAScalar() {
        ProductDomain d = ProductCompiler.compile(model(), pool());
        DomainField won = field(d, "Nomination", "won");
        assertNotNull(won);
        assertTrue(won.scalar());
        assertEquals("Boolean", d.fieldTypes("Nomination").field("won").typeLabel());
    }
}
