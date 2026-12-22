package domain.compile.transform;

import domain.config.ConstructInventory;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedProjectModel;
import domain.config.MembershipPattern;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataObjectGraph;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Includes field-derived populations in the same pool as queried populations. */
public final class ReferencedClassMembers {
    private ReferencedClassMembers() { }

    public static void include(GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        var classes = referencedClasses(model);
        if (classes.isEmpty()) return;

        var present = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        present.addAll(pool);
        var roots = ConstructInventory.of(model).memberRoots(pool);
        for (var member : WikidataObjectGraph.reachable(roots)) {
            if (!member.isPart() && !member.isValueObject()
                    && member.directClassNames().stream().anyMatch(classes::contains)
                    && present.add(member)) {
                pool.add(member);
            }
        }
    }

    /**
     * The counterpart of {@link #include} for links that change after members were included:
     * removes referenced-only instances that no member of an independently populated
     * class or reviewed admission can reach.
     *
     * @return the removed instances, in pool order
     */
    public static List<WikidataDynamicObject> retainReachable(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        return retainReachable(model, pool, Map.of());
    }

    public static List<WikidataDynamicObject> retainReachable(
            GeneratedProjectModel model, List<WikidataDynamicObject> pool, Map<String, Set<String>> admitted) {
        return retainReachable(model, pool, admitted, referencedClasses(model));
    }

    /** Limit removal to the classes whose inputs an operation has just replaced. */
    public static List<WikidataDynamicObject> retainReachable(GeneratedProjectModel model,
            List<WikidataDynamicObject> pool, Map<String, Set<String>> admitted, Set<String> targets) {
        var classes = referencedClasses(model);
        classes.retainAll(targets);
        if (classes.isEmpty()) return List.of();

        var roots = ConstructInventory.of(model).memberRoots(pool).stream()
                .filter(member -> !referencedOnly(member, classes) || member.directClassNames().stream()
                        .anyMatch(type -> admitted.getOrDefault(type, Set.of()).contains(member.qid())))
                .toList();
        var reached = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        reached.addAll(WikidataObjectGraph.reachable(roots));
        var removed = pool.stream()
                .filter(member -> member != null && !member.isPart() && !member.isValueObject()
                        && referencedOnly(member, classes) && !reached.contains(member))
                .toList();
        if (removed.isEmpty()) return removed;
        var gone = Collections.newSetFromMap(new IdentityHashMap<WikidataDynamicObject, Boolean>());
        gone.addAll(removed);
        pool.removeIf(gone::contains);
        return removed;
    }

    private static Set<String> referencedClasses(GeneratedProjectModel model) {
        var roles = RoleSelections.roleClassNames(model);
        return model.classes().stream()
                .filter(clazz -> MembershipPattern.of(clazz, model) == MembershipPattern.REFERENCED)
                .map(GeneratedClassModel::className)
                .filter(name -> !roles.contains(name))
                .collect(Collectors.toSet());
    }

    private static boolean referencedOnly(WikidataDynamicObject member, Set<String> classes) {
        var direct = member.directClassNames();
        return !direct.isEmpty() && classes.containsAll(direct);
    }
}
