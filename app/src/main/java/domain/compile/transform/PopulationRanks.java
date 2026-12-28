package domain.compile.transform;

import domain.config.GeneratedProjectModel;
import domain.config.PopulationRankField;
import domain.runtime.PopulationRanking;
import domain.runtime.WikidataDynamicObject;
import domain.transform.app.ProductSchema;
import objectview.field.FieldSchema;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Projects ordinal ranks using the compiled field schema of each class. */
public final class PopulationRanks {
    private PopulationRanks() { }

    public static void apply(GeneratedProjectModel model, Collection<WikidataDynamicObject> pool,
            Supplier<ProductSchema> compiledSchema) {
        if (model == null) return;
        var owners = model.classes().stream()
                .filter(owner -> owner.fields().stream().anyMatch(PopulationRankField::isRank)).toList();
        if (owners.isEmpty()) return;

        var schema = compiledSchema.get();
        Map<String, FieldSchema> schemas = new HashMap<>();
        for (var owner : owners) {
            var fields = owner.fields().stream().filter(PopulationRankField::isRank).toList();
            var members = pool.stream().filter(card -> card != null && !card.isPart() && !card.isValueObject()
                    && card.directClassNames().stream().anyMatch(type -> model.isSameOrSubclass(type, owner.className())))
                    .toList();
            for (var field : fields) {
                if (field.mapping().rankBy().isBlank()) continue;
                var ranked = PopulationRanking.descending(members, field.mapping().rankBy(),
                        card -> schemas.computeIfAbsent(card.typeName(), schema::fieldSchema));
                members.forEach(card -> card.runtimeFieldValue(field.name(), null));
                for (int i = 0; i < ranked.size(); i++) {
                    ranked.get(i).runtimeFieldValue(field.name(), i + 1);
                }
            }
        }
    }
}
