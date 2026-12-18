package domain.compile.transform;

import objectview.Viewable;
import domain.runtime.WikidataDynamicObject;
import domain.datasource.schema.FieldType;
import domain.config.EntityRepresentationRule;
import domain.config.EntityRepresentations;
import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.config.MembershipPattern;
import domain.config.RoleSelection;
import domain.config.Selection;
import domain.config.StatementFieldSemantics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Defines and materializes field-derived semantic roles over canonical entities. */
public final class RoleSelections {
    private RoleSelections() {}

    /** Explicit ROLE selections plus a compatibility inference for statement fields
     * targeting referenced-only classes (Nominee, ForWork, Ceremony, ...). */
    public static List<RoleSelection> definitions(GeneratedProjectModel model) {
        LinkedHashMap<String, RoleSelection> out = new LinkedHashMap<>();
        if (model == null) return List.of();
        for (Selection selection : model.selections()) {
            if (selection instanceof RoleSelection role && role.isConfigured()) {
                out.put(role.key().toLowerCase(Locale.ROOT), role.copy());
            }
        }
        for (RoleSelection role : inferred(model)) {
            out.putIfAbsent(role.key().toLowerCase(Locale.ROOT), role);
        }
        return List.copyOf(out.values());
    }

    private static List<RoleSelection> inferred(GeneratedProjectModel model) {
        Set<String> entityClasses = new LinkedHashSet<>(
                EntityRepresentations.representationClassNames(model));
        for (var inverse : ModelInverts.derive(model)) {
            GeneratedClassModel statement = model.findClass(inverse.sourceType());
            // An authored inverse of a statement end is a field on the endpoint card.
            // Its class has the ordinary field-derived population of those endpoints.
            if (inverse.refField().equals(StatementFieldSemantics.statementSubjectFieldName(statement))
                    || inverse.refField().equals(StatementFieldSemantics.statementValueFieldName(statement))) {
                entityClasses.add(inverse.targetType());
            }
        }
        List<RoleSelection> inferred = new ArrayList<>();
        for (GeneratedClassModel owner : model.classes()) {
            if (owner == null || !owner.reifiesStatements()) continue;
            for (GeneratedFieldModel field : owner.fields()) {
                if (field == null || field.type() != FieldType.ENTITY) continue;
                GeneratedClassModel target = model.findClass(field.entityClassName());
                if (target == null || MembershipPattern.of(target, model)
                        != MembershipPattern.REFERENCED
                        || entityClasses.contains(target.className())) continue;
                inferred.add(new RoleSelection(target.className(), owner.className(), field.name()));
            }
        }
        return inferred;
    }

    public static Map<String, List<Viewable>> materialize(
            GeneratedProjectModel model, Collection<WikidataDynamicObject> pool) {
        LinkedHashMap<String, List<Viewable>> result = new LinkedHashMap<>();
        if (pool == null) return result;
        for (RoleSelection role : definitions(model)) {
            LinkedHashMap<String, Viewable> members = new LinkedHashMap<>();
            for (WikidataDynamicObject owner : pool) {
                if (owner == null || !owner.directClassNames().contains(role.ownerClassName())) {
                    continue;
                }
                add(owner.get(role.fieldName()), members);
            }
            result.put(role.key(), List.copyOf(members.values()));
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    /**
     * Class names used as contextual roles rather than final representations.
     *
     * <p>The statement-field inference predates explicit ROLE selections, but a role
     * explicitly named by an entity-representation rule is a role regardless of its
     * population declaration. Requiring it to look REFERENCED made an UNBOUNDED role
     * such as History's PositionHolder get stamped back onto a Person after kind
     * classification had deliberately retracted it.</p>
     */
    public static Set<String> roleClassNames(GeneratedProjectModel model) {
        Set<String> names = new LinkedHashSet<>();
        if (model == null) return names;
        for (EntityRepresentationRule rule : model.entityRepresentationRules()) {
            if (rule != null && rule.isConfigured()) names.add(rule.roleClassName());
        }
        inferred(model).forEach(role -> names.add(role.name()));
        return java.util.Collections.unmodifiableSet(names);
    }

    private static void add(Object value, Map<String, Viewable> into) {
        if (value instanceof Viewable member) {
            String id = member.getIdentifier();
            if (id != null && !id.isBlank()) {
                into.putIfAbsent(member.identityTypeName() + "\0" + id, member);
            }
        } else if (value instanceof Collection<?> values) {
            values.forEach(item -> add(item, into));
        }
    }
}
