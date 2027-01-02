package domain.compile.transform;

import domain.config.FieldProductionKind;
import domain.config.GeneratedProjectModel;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;

import java.util.Collection;
import java.util.Map;

/** Register view-only flags so a saved inverse may be supplied after the card is compiled. */
public final class ReferencePresence {
    private ReferencePresence() { }

    public static void apply(GeneratedProjectModel model, Collection<WikidataDynamicObject> pool) {
        if (model == null) return;
        for (var owner : model.classes()) {
            var flags = owner.fields().stream().filter(field -> field.mapping().productionKind()
                    == FieldProductionKind.REFERENCE_PRESENT).toList();
            if (flags.isEmpty()) continue;
            for (var card : pool) {
                if (card == null || card.directClassNames().stream()
                        .noneMatch(type -> model.isSameOrSubclass(type, owner.className()))) continue;
                for (var flag : flags) {
                    String source = flag.mapping().presenceSourceField();
                    card.runtimeDerivedValue(flag.name(), () -> present(card.viewFieldValues().get(source)));
                }
            }
        }
    }

    private static boolean present(Object value) {
        return value instanceof Viewable
                || value instanceof Collection<?> values && !values.isEmpty()
                || value instanceof Map<?, ?> entries && !entries.isEmpty();
    }
}
