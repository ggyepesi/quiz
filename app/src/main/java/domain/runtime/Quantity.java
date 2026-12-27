package domain.runtime;

import objectview.plan.ScalarText;

/**
 * A measured value with its unit (e.g. {@code 1538 K}, {@code 7.874 g/cm³}).
 *
 * <p>Renders as "{amount} {unit}" (just the number when unit-less), but keeps
 * the numeric {@link #amount()} so it can sort/compare numerically. Wikidata's
 * truthy values drop the unit; in that case the field declaration can supply it for display.
 */
public final class Quantity implements Comparable<Quantity> {

    private final double amount;
    private final String unit;   // symbol, e.g. "K"; "" when dimensionless

    private final String unitId;

    public Quantity(double amount, String unit) {
        this(amount, unit, "");
    }

    public Quantity(double amount, String unit, String unitId) {
        this.amount = amount;
        this.unit = unit == null ? "" : unit.trim();
        this.unitId = unitId == null ? "" : unitId;
    }

    public double amount() {
        return amount;
    }

    public String unit() {
        return unit;
    }

    public String unitId() {
        return unitId;
    }

    /** Present an acquired numeric literal using its field's configured unit. */
    public static Quantity from(Object raw, String unit) {
        if (raw instanceof Quantity quantity) return quantity;
        if (raw instanceof Number number) return new Quantity(number.doubleValue(), unit);
        if (raw instanceof CharSequence text) {
            try {
                return new Quantity(Double.parseDouble(text.toString()), unit);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /** Drop a trailing ".0" and use the shared digit grouping for large integers. */
    public static String format(double v) {
        if (v == Math.rint(v) && v >= Long.MIN_VALUE && v < 0x1.0p63) {
            return ScalarText.of((long) v);
        }
        return Double.toString(v);
    }

    @Override
    public String toString() {
        String n = format(amount);
        return unit.isEmpty() ? n : n + " " + unit;
    }

    @Override
    public int compareTo(Quantity o) {
        return Double.compare(amount, o == null ? Double.NaN : o.amount);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Quantity q
                && Double.compare(q.amount, amount) == 0
                && unit.equals(q.unit)
                && unitId.equals(q.unitId);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(amount, unit, unitId);
    }
}
