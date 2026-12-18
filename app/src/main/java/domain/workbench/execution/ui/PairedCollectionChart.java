package domain.workbench.execution.ui;

import domain.DomainModel;
import domain.config.CollectionChart;
import domain.config.GeneratedProjectModel;
import objectview.Viewable;
import objectview.field.FieldSet;
import objectview.field.NumericValues;
import objectview.field.ValueText;
import objectview.plan.ObjectPlan;
import objectview.render.FieldLabels;
import objectview.render.RenderContext;

import javax.swing.JPanel;
import javax.swing.plaf.basic.BasicGraphicsUtils;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** A read-only comparison of two saved measures on one scale. */
final class PairedCollectionChart extends JPanel {
    private static final Color LEFT_COLOR = new Color(0x327FB7);
    private static final Color RIGHT_COLOR = new Color(0x2A8D76);
    private static final int AXIS_INTERVALS = 4;
    private static final int TICK_HEIGHT = 4;

    private record Row(String label, Double left, Double right) { }

    private final List<Row> rows;
    private final double minimum;
    private final double maximum;
    private final CollectionChart chart;
    private final String minimumLabel;
    private final String maximumLabel;

    static RenderContext.CollectionPreview previews(GeneratedProjectModel model, DomainModel domain) {
        var charts = new HashMap<String, Map<String, CollectionChart>>();
        for (var type : model.classes()) {
            var fields = new HashMap<String, CollectionChart>();
            for (var field : type.effectiveFields(model)) {
                if (field.collectionChart() != null) fields.put(field.name(), field.collectionChart());
            }
            if (!fields.isEmpty()) charts.put(type.className(), fields);
        }
        return (owner, field, members) -> render(
                charts.getOrDefault(owner.typeName(), Map.of()).get(field.name()), field, members, domain);
    }

    private static PairedCollectionChart render(CollectionChart chart, ObjectPlan.FieldPlan field,
                                                Collection<?> members, DomainModel domain) {
        if (chart == null) return null;
        var view = field.child();
        if (view == null || !view.hasField(chart.labelField())
                || !view.hasField(chart.leftField()) || !view.hasField(chart.rightField())) return null;
        var rows = new ArrayList<Row>();
        for (Object member : members) {
            if (!(member instanceof Viewable value)) continue;
            var fields = FieldSet.of(value, domain.fieldSchema(value.typeName()));
            String label = ValueText.identity(fields.read(chart.labelField())).stream()
                    .filter(Objects::nonNull).findFirst().orElse("");
            if (label.isBlank()) continue;
            Double left = number(fields.read(chart.leftField()));
            Double right = number(fields.read(chart.rightField()));
            if (left != null || right != null) rows.add(new Row(label, left, right));
        }
        return rows.isEmpty() ? null : new PairedCollectionChart(field.label(), chart, rows);
    }

    private PairedCollectionChart(String title, CollectionChart chart, List<Row> rows) {
        this.rows = List.copyOf(rows);
        this.chart = chart;
        double low = 0;
        double high = 0;
        for (var row : rows) {
            double left = row.left() == null ? 0 : row.left();
            double right = row.right() == null ? 0 : row.right();
            low = Math.min(low, Math.min(left, right));
            high = Math.max(high, Math.max(left, right));
        }
        double magnitude = Math.max(-low, high);
        double step = magnitude == 0 ? 1 : Math.pow(10, Math.floor(Math.log10(magnitude)));
        minimum = Math.floor(low / step) * step;
        maximum = magnitude == 0 ? 1 : Math.ceil(high / step) * step;
        minimumLabel = axisValue(minimum);
        maximumLabel = withUnit(axisValue(maximum));
        setName("collection.comparisonChart");
        setOpaque(false);
        var metrics = getFontMetrics(getFont());
        int height = (metrics.getHeight() + 4) * (rows.size() + 4);
        setPreferredSize(new Dimension(420, height));
        setMinimumSize(new Dimension(216, height));
        getAccessibleContext().setAccessibleName(FieldLabels.humanize(title));
        getAccessibleContext().setAccessibleDescription(
                "Both axes run from " + minimumLabel + " to " + maximumLabel + ". "
                        + rows.stream().map(row -> row.label() + ", left " + accessibleValue(row.left())
                                + ", right " + accessibleValue(row.right())).collect(Collectors.joining(". ")));
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        var metrics = graphics.getFontMetrics();
        int rowHeight = metrics.getHeight() + 4;
        int middle = getWidth() / 2;
        int labelWidth = Math.min(getWidth() / 3,
                rows.stream().mapToInt(row -> metrics.stringWidth(row.label())).max().orElse(0) + 16);
        int leftOrigin = middle - labelWidth / 2;
        int rightOrigin = middle + labelWidth / 2;
        int valueWidth = rows.stream().mapToInt(row -> Math.max(
                metrics.stringWidth(label(row.left())), metrics.stringWidth(label(row.right()))))
                .max().orElse(0) + 6;
        int plotWidth = Math.max(0, leftOrigin - valueWidth - 4);
        int y = metrics.getAscent() + 2;
        graphics.setColor(getForeground());
        center(graphics, metrics, fit(metrics, FieldLabels.humanize(chart.leftField()), leftOrigin),
                leftOrigin / 2, y);
        center(graphics, metrics, fit(metrics, FieldLabels.humanize(chart.rightField()), getWidth() - rightOrigin),
                (rightOrigin + getWidth()) / 2, y);
        for (Row row : rows) {
            y += rowHeight;
            center(graphics, metrics, fit(metrics, row.label(), labelWidth - 8), middle, y);
            paintBar(graphics, row.left(), leftOrigin, -plotWidth, y, LEFT_COLOR);
            paintBar(graphics, row.right(), rightOrigin, plotWidth, y, RIGHT_COLOR);
            String left = label(row.left());
            graphics.drawString(left, valueWidth - 2 - metrics.stringWidth(left), y);
            graphics.drawString(label(row.right()), rightOrigin + plotWidth + 4, y);
        }
        int axisY = y + 9;
        paintAxis(graphics, metrics, leftOrigin, -plotWidth, axisY);
        paintAxis(graphics, metrics, rightOrigin, plotWidth, axisY);
        if (rows.stream().anyMatch(row -> row.left() == null || row.right() == null)) {
            graphics.drawString("— No value reported", 0,
                    axisY + TICK_HEIGHT + metrics.getAscent() + 3 + rowHeight);
        }
    }

    private void paintAxis(Graphics graphics, FontMetrics metrics, int origin, int extent, int y) {
        Color text = getForeground();
        graphics.setColor(new Color(text.getRed(), text.getGreen(), text.getBlue(), 145));
        graphics.drawLine(origin, y, origin + extent, y);
        for (int i = 0; i <= AXIS_INTERVALS; i++) {
            int x = origin + extent * i / AXIS_INTERVALS;
            graphics.drawLine(x, y, x, y + TICK_HEIGHT);
        }
        if (minimum < 0 && maximum > 0) {
            int zero = axisPosition(0, origin, extent);
            graphics.drawLine(zero, y - TICK_HEIGHT, zero, y + TICK_HEIGHT);
        }
        graphics.setColor(text);
        int baseline = y + TICK_HEIGHT + metrics.getAscent() + 3;
        center(graphics, metrics, minimumLabel, origin, baseline);
        int half = metrics.stringWidth(maximumLabel) / 2;
        int x = Math.max(half, Math.min(getWidth() - half, origin + extent));
        center(graphics, metrics, maximumLabel, x, baseline);
    }

    private void paintBar(Graphics graphics, Double value, int origin, int extent, int baseline, Color color) {
        if (value == null) return;
        int zero = axisPosition(0, origin, extent);
        int end = axisPosition(value, origin, extent);
        graphics.setColor(color);
        graphics.fillRect(Math.min(zero, end), baseline - 8, Math.abs(zero - end), 8);
        graphics.setColor(getForeground());
    }

    private int axisPosition(double value, int origin, int extent) {
        return origin + (int) Math.round(extent * ((value - minimum) / (maximum - minimum)));
    }

    private static void center(Graphics graphics, FontMetrics metrics, String text, int x, int y) {
        graphics.drawString(text, x - metrics.stringWidth(text) / 2, y);
    }

    private String fit(FontMetrics metrics, String text, int width) {
        return BasicGraphicsUtils.getClippedString(this, metrics, text, Math.max(0, width));
    }

    private static Double number(Object value) {
        var number = NumericValues.parse(value);
        return number.isPresent() && Double.isFinite(number.getAsDouble()) ? number.getAsDouble() : null;
    }

    private static String label(Double value) {
        return value == null ? "—" : BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String axisValue(double value) {
        var format = NumberFormat.getNumberInstance(Locale.ROOT);
        format.setMaximumFractionDigits(12);
        return format.format(value == 0 ? 0 : value);
    }

    private String withUnit(String value) {
        return chart.unit().isBlank() ? value : value + " " + chart.unit();
    }

    private String accessibleValue(Double value) {
        return value == null ? "no value reported" : withUnit(label(value));
    }
}
