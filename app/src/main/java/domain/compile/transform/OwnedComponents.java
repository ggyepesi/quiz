package domain.compile.transform;

import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.FieldProductionKind;
import domain.config.OwnedClassSemantics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Materializes field-owned component objects. An edge such as
 * {@code Person.structuredName -> Name [OWNED_COMPONENT]} is the production site:
 * one Name is made per Person, with the Person identifier, and wired into the field.
 * The site is part of the stable type key so two component fields never collapse.
 */
public final class OwnedComponents {

    private OwnedComponents() {}

    /**
     * @param components      every component this owner set has, made or reused — what
     *                        {@link #addTo} folds into the pool
     * @param createdComponents only the ones this pass MANUFACTURED. The distinction is
     *                        the interesting one: composition is meant to find the parts
     *                        it made last time and reuse them, so a pass that keeps
     *                        creating is a pass that cannot recognise its own work —
     *                        which is precisely how a Remap came to add 6863 duplicate
     *                        Names on every press while reporting nothing unusual.
     */
    public record Result(int created, List<WikidataDynamicObject> components,
                         List<WikidataDynamicObject> createdComponents) {

        public Result {
            createdComponents = List.copyOf(
                    createdComponents == null ? List.of() : createdComponents);
        }

        /** Back-compat for a caller that only counts. */
        public Result(int created, List<WikidataDynamicObject> components) {
            this(created, components, List.of());
        }
        /** Adds each component not already present as the same object. Remap pools can
         * already contain a component reached through an owner; identity is the right
         * boundary because equality is not the persistence identity contract. */
        public void addTo(Collection<WikidataDynamicObject> pool) {
            if (pool == null || components == null || components.isEmpty()) return;
            java.util.Set<WikidataDynamicObject> present =
                    Collections.newSetFromMap(new IdentityHashMap<>());
            present.addAll(pool);
            for (WikidataDynamicObject component : components) {
                if (component != null && present.add(component)) pool.add(component);
            }
        }
    }

    public static Result apply(
            GeneratedProjectModel project,
            Collection<WikidataDynamicObject> roots,
            Collection<WikidataDynamicObject> evidenceRoots,
            GenerationLog log) {
        if (project == null || roots == null) return new Result(0, List.of(), List.of());

        Map<String, WikidataDynamicObject> evidence = new LinkedHashMap<>();
        if (evidenceRoots != null) {
            for (WikidataDynamicObject value
                    : domain.runtime.WikidataObjectGraph.reachable(evidenceRoots)) {
                if (value != null) evidence.put(key(value.typeKey(), value.getIdentifier()), value);
            }
        }

        List<WikidataDynamicObject> objects =
                domain.runtime.WikidataObjectGraph.reachable(roots);
        Map<String, WikidataDynamicObject> current = new LinkedHashMap<>();
        for (WikidataDynamicObject value : objects) {
            if (value != null) current.put(key(value.typeKey(), value.getIdentifier()), value);
        }
        List<WikidataDynamicObject> made = new ArrayList<>();
        List<WikidataDynamicObject> manufactured = new ArrayList<>();
        java.util.Set<WikidataDynamicObject> reported =
                Collections.newSetFromMap(new IdentityHashMap<>());
        int created = 0;
        // A component can own a component in turn (Person.structuredName -> Name,
        // Name.pronunciation -> Pronunciation), so what one round materializes are the
        // owners of the next; rounds stop when one adds nothing. Reaching the fixed point
        // is what keeps a nested component from appearing only on the NEXT generation,
        // when the previous run's pool happens to already hold its owner.
        //
        // This terminates even for a model the validator would reject as cyclic: a
        // component takes its OWNER's identifier, so the identity is invariant along a
        // chain, and a site yields at most one component per identity — coming round
        // again, a site finds its own work already done and creates nothing.
        List<WikidataDynamicObject> owners = objects;
        while (!owners.isEmpty()) {
            List<WikidataDynamicObject> materialized = new ArrayList<>();
            for (GeneratedClassModel ownerClass : project.classes()) {
                if (ownerClass == null) continue;
                // A production site belongs to the class that DECLARES the field.
                // Subclass instances match that owner below; inherited fields must not
                // manufacture a second site under the subclass name.
                for (GeneratedFieldModel field : ownerClass.fields()) {
                    if (!isSite(field, project)) continue;
                    GeneratedClassModel target = project.findClass(field.entityClassName());
                    if (target == null) continue; // validator reports the model error
                    String typeKey = siteKey(
                            target.className(), ownerClass.className(), field.name());
                    for (WikidataDynamicObject owner : owners) {
                        if (owner == null
                                || !isInstanceOf(owner, ownerClass.className(), project)) {
                            continue;
                        }
                        String identity = key(typeKey, owner.getIdentifier());
                        WikidataDynamicObject component = current.get(identity);
                        if (component == null) {
                            // The owner's identifier and, by default, its display name.
                            // The target class and production site already identify what
                            // kind of component this is; neither belongs in instance text.
                            component = newPart(owner, target.className(), ownerClass.className(), field);
                            current.put(identity, component);
                            created++;
                            manufactured.add(component);
                            materialized.add(component);
                        } else {
                            // A reused component was named from the owner's label as it
                            // stood when the component was MADE. Labels get repaired, so
                            // recompose it: the name is derived from the owner, and a
                            // derived value that never refreshes is stale
                            // data wearing the appearance of current data.
                            component.name(partName(owner, field));
                        }

                        WikidataDynamicObject prior = evidence.get(identity);
                        if (prior != null) copyTargetFields(target, prior, component, project);

                        // Ownership is a declared field on every owned class, not a
                        // Discovery- or Name-specific rendering convention. Keep the
                        // actual producer instance as the value: its complete
                        // ⟨typeKey, identifier⟩ identity lets a shared multi-instance
                        // view resolve this reference to the owner's generated card.
                        component.put(
                                OwnedClassSemantics.OWNER_FIELD,
                                owner);
                        owner.put(field.name(), component);
                        // The same site/component may be encountered from more than one
                        // reachable owner copy or fixed-point round. Result is a set-like
                        // list in deterministic discovery order; callers must not need a
                        // second defensive de-duplication just to consume it.
                        if (reported.add(component)) made.add(component);
                    }
                }
            }
            owners = materialized;
        }
        // Composition says where candidates come from; the common engine says what
        // identifies them. OWNER_SITE_IDENTITY currently leaves every produced part in
        // its own partition, but running the same coordinator is load-bearing: a future
        // second projection of a part cannot introduce another owned-only dedup path.
        made = canonicalize(project, made, roots);
        if (log != null && created > 0) {
            log.message("Owned components: materialized " + created + " object(s).\n");
        }
        return new Result(created, List.copyOf(made), List.copyOf(manufactured));
    }

    private static List<WikidataDynamicObject> canonicalize(
            GeneratedProjectModel project,
            List<WikidataDynamicObject> components,
            Collection<WikidataDynamicObject> roots) {
        if (components.isEmpty()) return components;
        List<WikidataDynamicObject> canonical = new ArrayList<>();
        Map<WikidataDynamicObject, WikidataDynamicObject> aliases = new IdentityHashMap<>();
        for (GeneratedClassModel target : project.classes()) {
            if (target == null || target.classKind()
                    != domain.config.ClassKind.OWNED) continue;
            List<WikidataDynamicObject> candidates = components.stream()
                    .filter(value -> value != null && value.isPart()
                            && value.directClassNames().contains(target.className()))
                    .toList();
            if (candidates.isEmpty()) continue;
            WikidataCanonicalization.Result result = WikidataCanonicalization.apply(
                    domain.compile.CanonicalizationPlans.of(target),
                    candidates, null);
            canonical.addAll(result.carriers());
            aliases.putAll(result.canonicalByCandidate());
        }
        // Components whose model was incomplete still belong to validation, not to a
        // destructive cleanup here.
        for (WikidataDynamicObject component : components) {
            if (!aliases.containsKey(component)) canonical.add(component);
        }
        if (!aliases.isEmpty()) {
            for (WikidataDynamicObject owner
                    : domain.runtime.WikidataObjectGraph.reachable(roots)) {
                for (var field : owner.dynamicFields().entrySet()) {
                    if (field.getValue() instanceof WikidataDynamicObject part) {
                        WikidataDynamicObject replacement = aliases.get(part);
                        if (replacement != null && replacement != part) {
                            owner.put(field.getKey(), replacement);
                        }
                    }
                }
            }
        }
        return canonical;
    }

    /** Whether this object's class says how to name it, rather than taking the default. */
    private static boolean namesItself(
            GeneratedProjectModel project, WikidataDynamicObject component) {
        GeneratedClassModel model = component.typeName() == null
                ? null : project.findClass(component.typeName());
        return model != null && model.canonical().displayNameMode()
                != domain.config.CanonicalSpec.DisplayNameMode.LABEL;
    }

    /** Create the same typed part for a presentation that derives its contents from saved links. */
    public static WikidataDynamicObject newPart(WikidataDynamicObject owner, String type,
            String ownerClass, GeneratedFieldModel site) {
        var component = new WikidataDynamicObject(owner.getIdentifier(), partName(owner, site));
        component.part(true);
        component.type(type);
        component.directClasses(List.of(type));
        component.typeKey(siteKey(type, ownerClass, site.name()));
        component.put(OwnedClassSemantics.OWNER_FIELD, owner);
        return component;
    }

    /** The owner's display name is the neutral default. The component's class and its
     *  production site are structural facts carried by {@code type} and {@code typeKey};
     *  repeating the field name here leaks them into domain data. */
    private static String partName(
            WikidataDynamicObject owner, GeneratedFieldModel field) {
        String ownerName = owner.getDisplayName();
        return ownerName == null || ownerName.isBlank() ? field.name() : ownerName;
    }

    /**
     * Renames every owned component from its owner as the owner NOW stands, and answers
     * how many disagreed.
     *
     * <p>{@link #apply} already recomposes a component it reuses, for exactly this
     * reason. But it runs in the semantic worklist, and an owner's label can still be
     * resolved two phases later, in final label hydration — after which nothing composes
     * again and the part keeps the QID it was named for. Ten Oscars parts carried names
     * like {@code "Q312674"} while their owner read "Giorgio Moroder"
     * (#115).
     *
     * <p>This is the same derivation, not a second rule about what a part is called:
     * whatever {@link #apply} would name it, applied once its inputs have stopped
     * moving. Run it after canonicalization, which can move an owner's name too.
     */
    public static int recomposeNames(
            GeneratedProjectModel project, Collection<WikidataDynamicObject> roots) {
        if (project == null || roots == null) return 0;
        int renamed = 0;
        for (WikidataDynamicObject owner
                : domain.runtime.WikidataObjectGraph.reachable(roots)) {
            if (owner == null) continue;
            for (GeneratedClassModel ownerClass : project.classes()) {
                if (ownerClass == null
                        || !isInstanceOf(owner, ownerClass.className(), project)) continue;
                for (GeneratedFieldModel field : ownerClass.fields()) {
                    if (!isSite(field, project)) continue;
                    if (!(owner.get(field.name())
                            instanceof WikidataDynamicObject component)) continue;
                    // The owner label is the DEFAULT name, not a rule outranking the
                    // model. A part is an instance of its class like any other and takes
                    // nothing from its owner; ownership says only how it is produced. It
                    // needs a default because it is produced on the owner's QID and so
                    // has no label of its own to take. A class that
                    // names itself by a field or a template had that name applied by
                    // canonicalization and overwritten here, two lines later in the same
                    // finalization: authorable and silently discarded, the two rules
                    // agreeing only because nobody had configured one.
                    if (namesItself(project, component)) continue;
                    String settled = partName(owner, field);
                    if (settled.equals(component.getDisplayName())) continue;
                    component.name(settled);
                    renamed++;
                }
            }
        }
        return renamed;
    }

    /**
     * Parts in the pool whose owner is not in it (#117).
     *
     * <p>A part is a view OF its owner — "whose view this is, and which view" — so
     * serving one whose owner is absent offers a card about somebody the dataset does
     * not contain. Ten Oscars parts were in that state: entities reached as bare QID
     * references, stamped Person by kind classification, given a part by composition,
     * and then never served themselves. It is also why {@code Name} reported more
     * colliding labels than {@code Person}.
     *
     * <p>Checked after the prunes rather than at composition, because composition is not
     * the only way to get here: a prune that removes an owner orphans its part just as
     * effectively, and one rule covering both beats two covering one each.
     *
     * <p>The site is derived from the MODEL, exactly as {@link #apply} derives it when
     * composing — never by reading the type key apart, which would make the shape of a
     * name load-bearing.
     */
    public static List<WikidataDynamicObject> orphanedParts(
            GeneratedProjectModel project, Collection<WikidataDynamicObject> pool) {
        if (project == null || pool == null) return List.of();
        Map<String, String> ownerClassBySite = new LinkedHashMap<>();
        for (GeneratedClassModel ownerClass : project.classes()) {
            if (ownerClass == null) continue;
            for (GeneratedFieldModel field : ownerClass.fields()) {
                if (!isSite(field, project)) continue;
                GeneratedClassModel target = project.findClass(field.entityClassName());
                if (target == null) continue;
                ownerClassBySite.put(
                        siteKey(target.className(), ownerClass.className(), field.name()),
                        ownerClass.className());
            }
        }
        if (ownerClassBySite.isEmpty()) return List.of();

        Map<String, List<WikidataDynamicObject>> candidates = new LinkedHashMap<>();
        for (WikidataDynamicObject value : pool) {
            if (value == null || value.isPart() || value.getIdentifier() == null) continue;
            candidates.computeIfAbsent(value.getIdentifier(), id -> new ArrayList<>())
                    .add(value);
        }

        List<WikidataDynamicObject> orphans = new ArrayList<>();
        for (WikidataDynamicObject part : pool) {
            if (part == null || !part.isPart()) continue;
            // A site this model does not declare is not this rule's to judge.
            String ownerClass = ownerClassBySite.get(part.typeKey());
            if (ownerClass == null) continue;
            boolean owned = candidates
                    .getOrDefault(part.getIdentifier(), List.of()).stream()
                    // The owner may be an instance of a SUBCLASS of the declaring class,
                    // which is the class the site — and so the type key — names.
                    .anyMatch(owner -> isInstanceOf(owner, ownerClass, project));
            if (!owned) orphans.add(part);
        }
        return List.copyOf(orphans);
    }

    /**
     * Removes owned components for which acquisition populated no configured,
     * non-owner field, and unlinks them from their owners.
     *
     * <p>Composition deliberately creates a component before acquisition: without the
     * component there is nowhere to load fields such as {@code Discovery.date}. The
     * derived owner reference is therefore construction context, not evidence that the
     * component exists. Once acquisition and the other semantic work have settled, a
     * component survives only when one of its other configured fields has a value.
     *
     * <p>Nested owned components are evaluated as one graph. A component containing
     * only another valueless component is valueless too; a cycle of components with no
     * terminal value does not keep itself alive. Conversely, a populated nested
     * component keeps every configured owning component on the path to it.
     *
     * @return the removed components, in pool order
     */
    public static List<WikidataDynamicObject> pruneValuelessParts(
            GeneratedProjectModel project, Collection<WikidataDynamicObject> pool) {
        if (project == null || pool == null || pool.isEmpty()) return List.of();

        Map<String, GeneratedClassModel> targetBySite = new LinkedHashMap<>();
        for (GeneratedClassModel ownerClass : project.classes()) {
            if (ownerClass == null) continue;
            for (GeneratedFieldModel field : ownerClass.fields()) {
                if (!isSite(field, project)) continue;
                GeneratedClassModel target = project.findClass(field.entityClassName());
                if (target != null) {
                    targetBySite.put(siteKey(target.className(), ownerClass.className(),
                            field.name()), target);
                }
            }
        }
        if (targetBySite.isEmpty()) return List.of();

        Map<WikidataDynamicObject, Collection<String>> candidates =
                new IdentityHashMap<>();
        for (WikidataDynamicObject value : pool) {
            if (value == null || !value.isPart()) continue;
            GeneratedClassModel target = targetBySite.get(value.typeKey());
            if (target != null) {
                candidates.put(value, target.effectiveFields(project).stream()
                        .filter(field -> field != null && field.mapping().productionKind()
                                != FieldProductionKind.OWNER_REFERENCE)
                        .map(GeneratedFieldModel::name)
                        .toList());
            }
        }
        return ConstructedInstanceContent.prune(pool, candidates);
    }

    private static boolean isSite(
            GeneratedFieldModel field, GeneratedProjectModel project) {
        return OwnedClassSemantics.isOwnerQidField(field, project);
    }

    private static void copyTargetFields(
            GeneratedClassModel target, WikidataDynamicObject source,
            WikidataDynamicObject destination, GeneratedProjectModel project) {
        for (GeneratedFieldModel field : target.effectiveFields(project)) {
            if (field == null || field.isNameField()) continue;
            Object value = source.get(field.name());
            if (value != null) {
                destination.put(field.name(), value);
                destination.citedText(field.name(), source.citedText(field.name()));
            }
        }
    }

    private static boolean isInstanceOf(
            WikidataDynamicObject value, String expected, GeneratedProjectModel project) {
        for (String direct : value.directClassNames()) {
            if (project.isSameOrSubclass(direct, expected)) return true;
        }
        return false;
    }

    /** A part's type key: the class it is, at the owner field that produces it. This is
     *  the one composition of that key, and {@link #renamedSiteKey} its one inverse. */
    static String siteKey(String targetClass, String ownerClass, String fieldName) {
        return new domain.config.OwnedComponentSite(
                targetClass, ownerClass, fieldName).key();
    }

    /**
     * The site key with renamed classes at both ends, or the key unchanged when it is
     * not a site key. Class names are sanitized identifiers, so neither carries the
     * separators.
     */
    public static String renamedSiteKey(String key, Map<String, String> renames) {
        if (key == null || renames == null || renames.isEmpty()) return key;
        domain.config.OwnedComponentSite site =
                domain.config.OwnedComponentSite.parse(key);
        if (site == null) return key;
        return siteKey(renames.getOrDefault(site.targetClass(), site.targetClass()),
                renames.getOrDefault(site.ownerClass(), site.ownerClass()),
                site.ownerField());
    }

    private static String key(String typeKey, String id) {
        return (typeKey == null ? "" : typeKey) + "\u0000" + (id == null ? "" : id);
    }
}
