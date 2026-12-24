package domain.datasource.api;

import domain.datasource.Datasources;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every registered datasource operation states what a binding of it reads, during which
 * activity it runs and what it may change (#596). The Build plan, Generate's phase details
 * and the configuration views render this one description, so an operation that cannot
 * give it would appear as an empty card. Checked for every slot of the operation's scope,
 * with an unconfigured recipe, which is what a newly added binding looks like.
 */
class EveryOperationStatesItsEffectTest {

    @Test void everyOperationDescribesWhatItReadsWhenItRunsAndWhatItMayChange() {
        List<String> missing = new ArrayList<>();
        for (DatasourceProvider provider : Datasources.standard().providers()) {
            for (DatasourceOperation operation : provider.operations()) {
                for (SourceBindingSlot slot : Arrays.stream(SourceBindingSlot.values())
                        .filter(slot -> slot.scope() == operation.scope()).toList()) {
                    var binding = new SourceBinding(target(slot),
                            new SourceRecipe(provider.id(), operation.id(), Map.of()));
                    SourceEffect effect = operation.effect(binding);
                    if (effect.reads().isBlank() || effect.runsDuring().isEmpty()
                            || effect.activities().stream().anyMatch(activity -> activity.changes().isEmpty())) {
                        missing.add(provider.id() + "/" + operation.id() + " in " + slot);
                    }
                }
            }
        }
        assertEquals(List.of(), missing, "operations that do not state their effect");
    }

    private static SourceBindingTarget target(SourceBindingSlot slot) {
        return switch (slot.scope()) {
            case FIELD_VALUE -> SourceBindingTarget.fieldValue("Owner", "field", slot);
            case ON_DEMAND_FIELD -> SourceBindingTarget.onDemand("Owner", "", "field");
            case CLASS_POPULATION -> SourceBindingTarget.classPopulation("Owner");
            default -> new SourceBindingTarget(slot.scope(), "Owner", "", slot, "", "", "", "");
        };
    }
}
