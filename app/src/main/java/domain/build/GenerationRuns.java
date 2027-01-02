package domain.build;

import domain.compile.codegen.GeneratedViewableRuntime;
import domain.compile.transform.ModelFieldUnions;
import domain.compile.transform.ModelInverts;
import domain.compile.transform.PoolCopy;
import domain.config.GeneratedProjectModel;
import domain.datasource.api.acquisition.PopulationSource;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;
import objectview.Viewable;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Handing the workbench from one generation run to the next.
 *
 * <p>A run owns a compiled runtime — class loaders for the classes it generated — and when a
 * new run replaces it, that runtime has to be closed or the loaders leak. Except when the
 * incoming run is the outgoing one with a detail changed and carries the SAME runtime, which
 * is what happens when a fetched declaration is forgotten: closing there would shut a runtime
 * still in use. Per {@link GeneratedViewableRuntime#close()} that is not fatal — instances
 * already loaded keep working — but further class lookups through those loaders stop, so a
 * run that later maps a new type fails for no visible reason.
 *
 * <p>Both halves of the rule existed and neither was stated: one place closed and one place
 * pointedly did not, each correct, with nothing to consult when writing a third.
 */
public final class GenerationRuns {

    private GenerationRuns() { }

    /** The runtime that nothing will use once {@code next} takes over, or null. */
    public static GeneratedViewableRuntime superseded(GenerationRun previous, GenerationRun next) {
        if (previous == null || previous == next || previous.runtime() == null) return null;
        GeneratedViewableRuntime carriedOver = next == null ? null : next.runtime();
        return previous.runtime() == carriedOver ? null : previous.runtime();
    }

    /**
     * Closes whatever {@code next} supersedes and returns it, for {@code
     * lastRun = GenerationRuns.handOver(lastRun, run)} — so a caller states the handover
     * rather than remembering the rule.
     */
    public static GenerationRun handOver(GenerationRun previous, GenerationRun next) {
        GeneratedViewableRuntime finished = superseded(previous, next);
        if (finished != null) finished.close();
        return next;
    }

    /** Add the selected class's generated graph to the loaded run. This is a local
     * materialization, not a regeneration or replay of the loaded graph. */
    public static GenerationRun appendClass(GeneratedProjectModel snapshot,
            GenerationRun loaded, GenerationRun generated) throws Exception {
        var pool = PoolCopy.appending(loaded.dynamicObjects(), generated.dynamicObjects());
        var added = pool.subList(loaded.dynamicObjects().size(), pool.size());
        var newClasses = added.stream().flatMap(object -> object.directClassNames().stream())
                .collect(Collectors.toSet());
        return combinedClassRun(snapshot, loaded, generated, pool, newClasses);
    }

    /** Add just the reviewed roots. Their acquired field values retain their own references. */
    public static GenerationRun appendReviewedMembers(GeneratedProjectModel snapshot, String type,
            GenerationRun loaded, GenerationRun generated,
            Map<String, List<PopulationSource>> citations) throws Exception {
        var existing = loaded.dynamicObjects().stream().filter(object -> object.directClassNames().stream()
                .anyMatch(clazz -> snapshot.isSameOrSubclass(clazz, type)))
                .map(WikidataDynamicObject::qid).filter(citations::containsKey).distinct().toList();
        if (!existing.isEmpty()) {
            throw new IllegalStateException("Already saved as " + type + ": " + String.join(", ", existing)
                    + ". Open Review member list again.");
        }
        var accepted = new java.util.LinkedHashMap<String, WikidataDynamicObject>();
        for (var object : generated.dynamicObjects()) {
            if (citations.containsKey(object.qid()) && object.directClassNames().contains(type)) {
                accepted.putIfAbsent(object.qid(), object);
            }
        }
        var missing = citations.keySet().stream().filter(id -> !accepted.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Could not generate these reviewed " + type + " cards: "
                    + String.join(", ", missing));
        }
        var roots = List.copyOf(accepted.values());
        roots.forEach(object -> object.addPopulationSources(citations.get(object.qid())));
        // A linked reference may already carry the id without being a saved card.
        // The acquired root then becomes the target of those existing links.
        var replace = Set.copyOf(roots);
        var pool = PoolCopy.combining(loaded.dynamicObjects(), roots, replace::contains);
        return combinedClassRun(snapshot, loaded, generated, pool, Set.of(type));
    }

    /** Replace the selected class's direct population and keep the rest of the loaded graph. */
    public static GenerationRun replaceClass(GeneratedProjectModel snapshot, String selected,
            GenerationRun loaded, GenerationRun generated) throws Exception {
        var old = PoolCopy.deepCopy(loaded.dynamicObjects());
        var incoming = PoolCopy.deepCopy(generated.dynamicObjects());
        var oldByIdentity = new java.util.HashMap<WikidataDynamicObject, WikidataDynamicObject>();
        old.forEach(value -> oldByIdentity.put(value, value));
        var selectedFields = snapshot.findClass(selected).effectiveFields(snapshot).stream()
                .map(domain.config.GeneratedFieldModel::name).collect(Collectors.toSet());
        var replacements = new LinkedHashSet<WikidataDynamicObject>();
        for (var value : incoming) {
            if (!value.directClassNames().contains(selected)) continue;
            replacements.add(value);
            var before = oldByIdentity.get(value);
            if (before == null) continue;
            var classes = new LinkedHashSet<>(value.directClassNames());
            classes.addAll(before.directClassNames());
            value.directClasses(classes);
            if (classes.size() > 1) {
                before.dynamicFields().forEach((field, oldValue) -> {
                    if (!selectedFields.contains(field) && value.get(field) == null) value.put(field, oldValue);
                });
            }
        }
        var removed = new LinkedHashSet<WikidataDynamicObject>();
        for (var value : old) {
            if (value.directClassNames().contains(selected) && !replacements.contains(value)) {
                value.retractClassMembership(selected);
                if (value.directClassNames().isEmpty()) removed.add(value);
            }
        }
        var pool = PoolCopy.combining(old, incoming, value -> replaces(value, replacements));
        pool.removeIf(removed::contains);
        var affected = incoming.stream().flatMap(value -> value.directClassNames().stream())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        affected.add(selected);
        return combinedClassRun(snapshot, loaded, generated, pool, affected);
    }

    private static boolean replaces(WikidataDynamicObject value, Set<WikidataDynamicObject> replacements) {
        if (replacements.contains(value)) return true;
        return value.isPart()
                && value.get(domain.config.OwnedClassSemantics.OWNER_FIELD) instanceof WikidataDynamicObject owner
                && replaces(owner, replacements);
    }

    private static GenerationRun combinedClassRun(GeneratedProjectModel snapshot, GenerationRun loaded,
            GenerationRun generated, List<WikidataDynamicObject> pool, Set<String> newClasses) throws Exception {
        var affectedInverses = ModelInverts.derive(snapshot).stream()
                .filter(inverse -> newClasses.stream().anyMatch(type ->
                        snapshot.isSameOrSubclass(type, inverse.sourceType())
                                || snapshot.isSameOrSubclass(type, inverse.targetType())))
                .toList();
        if (!affectedInverses.isEmpty()) {
            ModelInverts.applyReferencedSources(snapshot, affectedInverses, WikidataObjectGraph.reachable(pool));
        }
        ModelFieldUnions.apply(snapshot, pool, null, null);
        var pipeline = new GenerationPipeline();
        var runtime = pipeline.buildRuntime(snapshot);
        var quality = new GenerationRun.Quality(loaded.quality().complete() && generated.quality().complete(),
                java.util.stream.Stream.concat(loaded.quality().warnings().stream(),
                        generated.quality().warnings().stream()).distinct().toList(),
                java.util.stream.Stream.concat(loaded.quality().unavailableQids().stream(),
                        generated.quality().unavailableQids().stream()).toList());
        try {
            // The two settled graphs are not a shared pre-construction checkpoint.
            // Keep the loaded coverage (it is still true); Enrich can check new members.
            return new GenerationRun(snapshot, loaded.depth(), pipeline.plan(snapshot), pool, runtime,
                    pipeline.materialize(runtime, pool), null, loaded.loadedDeclarations(), quality)
                    .producedLike(loaded);
        } catch (Exception | Error failure) {
            runtime.close();
            throw failure;
        }
    }

    record InstanceIdentity(String type, String id) {
        static InstanceIdentity of(Viewable card) {
            return new InstanceIdentity(card.identityTypeName(), card.getIdentifier());
        }
    }

    /** What {@link #narrowedTo} produced: the new pool, and what the ids accounted for. */
    public record NarrowedPool(List<WikidataDynamicObject> pool, Set<String> kept,
                               Set<String> ungenerated) { }

    /**
     * Restricts one class's instances to a population given as identities, leaving every
     * other class untouched.
     *
     * <p>A population says WHICH entities belong; it never says what they contain. So the
     * instances that survive are the pool's own — kept whole, with everything acquisition
     * gave them — and an id with no instance behind it stays an id. Building a stand-in
     * object for it would put something in the pool that is indistinguishable from an
     * instance whose acquisition failed, and no later pass can tell the two apart.
     *
     * <p>An instance outside the population leaves that class but stays in the pool as
     * the entity it was generated as (same identity type), so a later additive graph can
     * still classify it. Any other class memberships remain untouched; Save writes an
     * otherwise unclassed entity only while something references it.
     */
    public static NarrowedPool narrowedTo(
            List<WikidataDynamicObject> pool, String outputClass, Set<String> accepted) {
        List<WikidataDynamicObject> narrowed = new java.util.ArrayList<>();
        Set<String> kept = new LinkedHashSet<>();
        Set<String> population = accepted == null ? Set.of() : accepted;
        String className = outputClass == null ? "" : outputClass.trim();
        for (WikidataDynamicObject value : pool == null ? List.<WikidataDynamicObject>of() : pool) {
            if (value == null) continue;
            if (className.isBlank() || !value.directClassNames().contains(className)) {
                narrowed.add(value);
                continue;
            }
            String id = value.getIdentifier();
            if (id != null && population.contains(id)) {
                kept.add(id);
            } else {
                // Narrowing changes membership, never the pool: a member outside the
                // accepted population stays the entity it was generated as. Deleting it
                // threw away what a Generate had just acquired for an additive graph
                // applied later in the same build (#423).
                value.retractClassMembership(className);
            }
            narrowed.add(value);
        }
        Set<String> ungenerated = new LinkedHashSet<>(population);
        ungenerated.removeAll(kept);
        return new NarrowedPool(List.copyOf(narrowed), Set.copyOf(kept),
                Set.copyOf(ungenerated));
    }

    /**
     * Adds accepted identities to a class without removing its existing members.
     *
     * <p>The identity alone is not enough: a graph annotation and the entity it annotates
     * intentionally share the QID. Only an object whose carrier type {@code carries} the
     * output class can receive the membership — the carrier class or a subclass of it,
     * including the output class itself: an identity acquired for the output class arrives
     * typed as that class and is as much a member as a stamped carrier (directive 9).
     * Retracting it from other carriers also repairs snapshots written by the former
     * identity-only implementation.
     */
    public static NarrowedPool addedTo(
            List<WikidataDynamicObject> pool, String outputClass,
            java.util.function.Predicate<String> carries, Set<String> accepted) {
        List<WikidataDynamicObject> expanded = new java.util.ArrayList<>();
        Set<String> kept = new LinkedHashSet<>();
        Set<String> population = accepted == null ? Set.of() : accepted;
        for (WikidataDynamicObject value : pool == null ? List.<WikidataDynamicObject>of() : pool) {
            if (value == null) continue;
            boolean eligible = carries != null && value.typeKey() != null
                    && carries.test(value.typeKey());
            if (!eligible) {
                value.removeClass(outputClass);
                expanded.add(value);
                continue;
            }
            String id = value.getIdentifier();
            if (id != null && population.contains(id)) {
                value.type(outputClass);
                kept.add(id);
            }
            expanded.add(value);
        }
        Set<String> ungenerated = new LinkedHashSet<>(population);
        ungenerated.removeAll(kept);
        return new NarrowedPool(List.copyOf(expanded), Set.copyOf(kept), Set.copyOf(ungenerated));
    }

    /**
     * The run as the current model names it: every class the model renamed since the run
     * was stamped is restamped on the instances, their owned parts' site keys and the
     * fetched-declaration records, and the run is materialized again against the current
     * model. Returns {@code run} itself when nothing was renamed.
     *
     * <p>A rename keeps a class's declaration id, and nothing reached the instances: they
     * kept claiming the old name, which Save took for a removed class and retracted, so a
     * renamed class's members vanished from the snapshot (#309).
     */
    public static GenerationRun renamedTo(
            GenerationRun run, domain.config.GeneratedProjectModel current)
            throws Exception {
        if (run == null || current == null) return run;
        Map<String, String> renames = domain.config.ConstructInventory.of(current)
                .renamesSince(domain.config.ConstructInventory.of(run.modelSnapshot()));
        if (renames.isEmpty()) return run;
        renameClasses(run.dynamicObjects(), renames);
        List<domain.runtime.LoadedDeclaration> declarations =
                renamedDeclarations(run.loadedDeclarations(), renames);
        domain.config.GeneratedProjectModel snapshot = current.copy();
        GenerationPipeline pipeline = new GenerationPipeline();
        GeneratedViewableRuntime runtime = pipeline.buildRuntime(snapshot);
        return new GenerationRun(snapshot, run.depth(),
                domain.compile.rule.RuleTreeCompiler.compileProject(snapshot),
                run.dynamicObjects(), runtime,
                pipeline.materialize(runtime, run.dynamicObjects()), run.remapState(),
                declarations, run.quality(), run.fieldCoverage(), run.selfReferenceAudit(),
                run.ownedCompositionAudit(), run.kindClassificationAudit(),
                run.projectionAudit()).producedLike(run);
    }

    /**
     * The graph-discovery ledger after {@code run}: what it observed, reconciled with what
     * was known before. The desktop and a build take this one rule.
     */
    public static domain.datasource.graph.GraphDiscoveryState ledgerAfter(
            domain.datasource.graph.GraphDiscoveryState previous, GenerationRun run) {
        domain.datasource.graph.GraphDiscoveryState before = previous == null
                ? domain.datasource.graph.GraphDiscoveryState.EMPTY : previous;
        if (run == null) return before;
        return before.reconcile(
                WikidataGraphDiscoveryState.compute(run.modelSnapshot(), run.dynamicObjects()),
                WikidataGraphExpansionPlan.compile(run.modelSnapshot()).edges(),
                run.quality().complete());
    }

    /** Fetched-declaration records name their class; they follow it like instances do. */
    public static List<domain.runtime.LoadedDeclaration> renamedDeclarations(
            List<domain.runtime.LoadedDeclaration> declarations,
            Map<String, String> renames) {
        if (declarations == null) return List.of();
        if (renames == null || renames.isEmpty()) return declarations;
        return declarations.stream()
                .map(value -> new domain.runtime.LoadedDeclaration(
                        renames.getOrDefault(value.className(), value.className()),
                        value.fieldName(), value.propertyPid(), value.covered(),
                        value.coveredQids()))
                .toList();
    }

    /**
     * Restamps every object reachable from {@code roots} — class claims, and an owned
     * part's site key at both of its ends. One walk for every holder of instances, the
     * generated pool and a graph result's annotations alike.
     */
    public static void renameClasses(
            Collection<WikidataDynamicObject> roots, Map<String, String> renames) {
        if (roots == null || renames == null || renames.isEmpty()) return;
        for (WikidataDynamicObject value
                : domain.runtime.WikidataObjectGraph.reachable(roots)) {
            String siteKey = value.isPart() ? value.typeKey() : null;
            value.renameClasses(renames);
            if (siteKey != null) {
                value.typeKey(domain.compile.transform.OwnedComponents
                        .renamedSiteKey(siteKey, renames));
            }
        }
    }
}
