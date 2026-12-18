package domain.workbench.execution.ui;

import domain.DomainModel;
import domain.build.NameCollisions.InstanceIdentity;
import domain.workbench.execution.NameCollision;
import objectview.Viewable;
import objectview.field.FieldRole;
import objectview.field.FieldSet;
import objectview.render.FieldLabels;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Direct references to the ambiguous instances through the loaded domain's fields. */
final class NameCollisionReferences {
    record Use(Viewable owner, String field) { }

    private NameCollisionReferences() { }

    static InstanceIdentity identity(Viewable instance) {
        return new InstanceIdentity(instance.identityTypeName(), instance.getIdentifier());
    }

    static Map<InstanceIdentity, List<Use>> find(DomainModel domain, Collection<NameCollision> collisions) {
        Set<InstanceIdentity> participants = collisions.stream().flatMap(collision -> collision.entities().stream())
                .map(NameCollisionReferences::identity).collect(Collectors.toSet());
        if (domain == null || participants.isEmpty()) return Map.of();

        var matches = new LinkedHashMap<InstanceIdentity, List<Use>>();
        for (Viewable owner : domain.instances()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (owner == null || owner.navigationOnly()) continue;
            InstanceIdentity origin = identity(owner);
            var fields = FieldSet.of(owner, domain.fieldSchema(owner.typeName()));
            for (var field : fields.fields()) {
                if (field.structural() || field.role() != FieldRole.NONE) continue;
                var targets = new LinkedHashSet<InstanceIdentity>();
                visitReferences(fields.read(field.name()), target -> {
                    if (target.navigationOnly()) return;
                    InstanceIdentity key = identity(target);
                    if (!key.equals(origin) && participants.contains(key)) targets.add(key);
                });
                for (InstanceIdentity target : targets) {
                    String label = field.label().equals(field.name()) ? FieldLabels.humanize(field.name()) : field.label();
                    matches.computeIfAbsent(target, ignored -> new ArrayList<>()).add(new Use(owner, label));
                }
            }
        }
        matches.replaceAll((ignored, uses) -> uses.stream()
                .sorted(Comparator.comparing((Use use) -> use.owner().getDisplayName(),
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)).thenComparing(Use::field))
                .toList());
        return Map.copyOf(matches);
    }

    private static void visitReferences(Object value, Consumer<Viewable> visit) {
        if (value instanceof Viewable reference) {
            visit.accept(reference);
        } else if (value instanceof Map<?, ?> map) {
            map.forEach((key, details) -> {
                visitReferences(key, visit);
                visitReferences(details, visit);
            });
        } else if (value instanceof Iterable<?> values) {
            values.forEach(item -> visitReferences(item, visit));
        } else if (value != null && value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) visitReferences(Array.get(value, i), visit);
        }
    }
}
