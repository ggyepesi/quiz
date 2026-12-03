package domain.transform;

import domain.curation.CuratedInstance;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore.LoadedGroupRoot;
import domain.runtime.WikidataObjectGraph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Authored group trees in a snapshot. Their rule arguments are not member field values. */
public final class SavedGroupRoots {
    static final String MEMBER_TYPE = "memberType";
    static final String BRIDGE_TYPE = "bridgeType";
    static final String TYPE_SPEC_CLASS = "typeSpecInstanceClass";

    private SavedGroupRoots() { }

    /** The group's records are presentation data; its members are ordinary instances. */
    public static List<WikidataDynamicObject> ordinaryObjects(
            List<WikidataDynamicObject> objects, List<WikidataDynamicObject> groupRoots) {
        if (groupRoots.isEmpty()) return objects;
        Set<WikidataDynamicObject> groups = groups(groupRoots);
        return objects.stream().filter(value -> !groups.contains(value)).toList();
    }

    /** Project the decoded group records, rather than deriving their rules from current members. */
    public static List<LoadedGroupRoot> projectClasses(
            List<LoadedGroupRoot> roots, Map<String, String> renames) {
        if (renames.isEmpty()) return roots;
        for (WikidataDynamicObject group : groups(roots.stream().map(LoadedGroupRoot::root).toList())) {
            for (String field : List.of(MEMBER_TYPE, BRIDGE_TYPE, TYPE_SPEC_CLASS)) {
                if (group.get(field) instanceof String type && renames.containsKey(type)) {
                    group.put(field, renames.get(type));
                }
            }
            String key = group.typeKey();
            String prefix = EditableGroup.GROUP_TYPE + "@";
            if (key.startsWith(prefix)) {
                String type = key.substring(prefix.length());
                if (renames.containsKey(type)) group.typeKey(prefix + renames.get(type));
            }
        }
        return roots.stream().map(binding -> new LoadedGroupRoot(
                renames.getOrDefault(binding.memberType(), binding.memberType()), binding.root())).toList();
    }

    /** Save the authored trees with the new pool, not copies of last run's members. */
    public static void rebindMembers(List<LoadedGroupRoot> roots, List<WikidataDynamicObject> members) {
        rebindMembers(roots, members, List.of());
    }

    /** Keep typed references to curated instances without saving their fields or class claims. */
    public static void rebindMembers(List<LoadedGroupRoot> roots, List<WikidataDynamicObject> members,
            Collection<CuratedInstance> curated) {
        if (roots.isEmpty()) return;
        Set<WikidataDynamicObject> groups = groups(roots.stream().map(LoadedGroupRoot::root).toList());
        Map<Identity, WikidataDynamicObject> current = new LinkedHashMap<>();
        for (WikidataDynamicObject value : WikidataObjectGraph.reachable(members)) {
            if (value.getIdentifier() != null) current.putIfAbsent(Identity.of(value), value);
        }
        for (var instance : curated) {
            current.computeIfAbsent(new Identity(instance.type(), instance.id()), key ->
                    WikidataDynamicObject.typedReference(key.id(), instance.displayName(), key.type()));
        }
        for (WikidataDynamicObject group : groups) {
            group.dynamicFields().replaceAll((field, value) -> rebind(value, groups, current));
            group.dynamicFields().values().removeIf(java.util.Objects::isNull);
        }
    }

    private record Identity(String type, String id) {
        static Identity of(WikidataDynamicObject value) {
            return new Identity(value.identityTypeName(), value.getIdentifier());
        }
    }

    private static Object rebind(Object value, Set<WikidataDynamicObject> groups,
            Map<Identity, WikidataDynamicObject> current) {
        if (value instanceof WikidataDynamicObject ref) {
            return groups.contains(ref) || ref.isValueObject() ? ref : current.get(Identity.of(ref));
        }
        if (value instanceof Collection<?> items) {
            List<Object> rebound = new ArrayList<>();
            for (Object item : items) {
                Object result = rebind(item, groups, current);
                if (result != null) rebound.add(result);
            }
            return rebound;
        }
        if (value instanceof Map<?, ?> fields) {
            Map<Object, Object> rebound = new LinkedHashMap<>();
            fields.forEach((key, item) -> {
                Object result = rebind(item, groups, current);
                if (result != null) rebound.put(key, result);
            });
            return rebound;
        }
        return value;
    }

    private static Set<WikidataDynamicObject> groups(List<WikidataDynamicObject> roots) {
        Set<WikidataDynamicObject> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var pending = new ArrayDeque<>(roots);
        while (!pending.isEmpty()) {
            WikidataDynamicObject group = pending.removeFirst();
            if (!seen.add(group)) continue;
            Object childrenField = group.get("children");
            Collection<?> children = childrenField instanceof Map<?, ?> indexed
                    ? indexed.values() : childrenField instanceof Collection<?> list ? list : List.of();
            if (!children.isEmpty()) {
                children.stream().filter(WikidataDynamicObject.class::isInstance)
                        .map(WikidataDynamicObject.class::cast).forEach(pending::add);
            }
        }
        return seen;
    }
}
