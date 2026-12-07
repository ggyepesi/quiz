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
import java.util.stream.Collectors;

/** Includes field-derived populations in the same pool as queried populations. */
public final class ReferencedClassMembers {
    private ReferencedClassMembers() { }

    public static void include(GeneratedProjectModel model, List<WikidataDynamicObject> pool) {
        var roles = RoleSelections.roleClassNames(model);
        var classes = model.classes().stream()
                .filter(clazz -> MembershipPattern.of(clazz, model) == MembershipPattern.REFERENCED)
                .map(GeneratedClassModel::className)
                .filter(name -> !roles.contains(name))
                .collect(Collectors.toSet());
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
}
