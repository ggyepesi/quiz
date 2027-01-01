package domain.runtime;

import objectview.Viewable;
import objectview.field.FieldAccess;
import objectview.field.FieldSchema;
import objectview.field.NumericValues;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/** Orders the cards with a usable numeric value. Callers supply the population. */
public final class PopulationRanking {
    private PopulationRanking() { }

    private record Ranked<T extends Viewable>(T card, BigDecimal value) { }

    public static <T extends Viewable> List<T> descending(Collection<T> cards, String field,
            Function<Viewable, FieldSchema> schemas) {
        var ranked = new ArrayList<Ranked<T>>();
        for (T card : cards) {
            BigDecimal value = numericValue(FieldAccess.viewValue(card, field, schemas));
            if (value != null) ranked.add(new Ranked<>(card, value));
        }
        ranked.sort(Comparator.comparing(Ranked<T>::value).reversed()
                .thenComparing(item -> item.card().getIdentifier(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(item -> item.card().typeName()));
        return ranked.stream().map(Ranked::card).toList();
    }

    public static BigDecimal numericValue(Object raw) {
        if (raw == null) return null;
        try {
            if (raw instanceof Number) return new BigDecimal(raw.toString());
            if (raw instanceof Quantity quantity) return BigDecimal.valueOf(quantity.amount());
            var value = NumericValues.parse(raw.toString());
            return value.isPresent() ? BigDecimal.valueOf(value.getAsDouble()) : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
