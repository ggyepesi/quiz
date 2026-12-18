package domain.build;

import domain.config.GeneratedClassModel;
import domain.config.GeneratedFieldModel;
import domain.config.GeneratedProjectModel;
import domain.datasource.SourceRef;
import domain.datasource.api.BindingScope;
import domain.datasource.api.SourceBindingSlot;
import domain.datasource.api.SourceBindingTarget;
import domain.datasource.api.SourceExecutionPlan;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.naturalearth.NaturalEarthOutlines;
import domain.runtime.GenerationLog;
import domain.runtime.WikidataDynamicObject;
import objectview.media.MediaValueData;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Fills configured image fields with Natural Earth country outlines.
 *
 * <p>Each instance's outline is chosen by the ISO code in the configured code field. The
 * drawing is stored in the value itself as an SVG {@code data:} URL. An instance without a
 * code gets no value; a code Natural Earth has no outline for is named in the log.</p>
 */
public final class NaturalEarthOutlineAcquisition {
    private NaturalEarthOutlineAcquisition() { }

    public static Result apply(GeneratedProjectModel model, List<WikidataDynamicObject> pool,
            GenerationLog log, NaturalEarthData data, SourceExecutionPlan plan) throws Exception {
        List<Declaration> declarations = declarations(model, plan);
        if (declarations.isEmpty() || pool == null || pool.isEmpty()) return new Result(0);
        GenerationLog sink = log == null ? GenerationLog.NOOP : log;
        if (data.downloads()) {
            sink.message("Natural Earth: downloading " + NaturalEarthData.URL + " to "
                    + data.cacheFile() + ".\n");
        }
        NaturalEarthOutlines.Shapes shapes = data.shapes();
        int values = 0;
        var unknown = new TreeSet<String>();
        for (WikidataDynamicObject object : pool) {
            if (object == null) continue;
            for (Declaration declaration : declarations) {
                if (!FieldSourceTargeting.applies(model, object, declaration.owner(), declaration.target())) {
                    continue;
                }
                String name = declaration.field().name();
                boolean fallback = declaration.target().slot() == SourceBindingSlot.FALLBACK_FIELD_VALUE;
                if (fallback && object.get(name) != null) continue;
                String code = code(object.get(declaration.codeField()));
                var rings = code == null ? null : shapes.byCode().get(code);
                object.recordFieldAnswer(name, true);
                if (rings == null) {
                    object.remove(name);
                    object.recordFieldSource(name, null);
                    if (code != null) unknown.add(code.toUpperCase(Locale.ROOT));
                    continue;
                }
                String svg = NaturalEarthOutlines.svg(rings);
                String url = "data:image/svg+xml;base64,"
                        + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
                object.put(name, new MediaValueData(
                        "Outline of " + code.toUpperCase(Locale.ROOT) + " (Natural Earth)", url, true));
                object.recordFieldSource(name, new SourceRef("Natural Earth",
                        code.toUpperCase(Locale.ROOT), NaturalEarthData.PAGE, NaturalEarthData.VERSION));
                values++;
            }
        }
        sink.message("Natural Earth: " + values + " outline(s)"
                + (unknown.isEmpty() ? "" : "; no outline for code(s) " + String.join(", ", unknown))
                + ".\n");
        return new Result(values);
    }

    /** The two-letter code a field holds, in lower case, or null when it holds none. */
    static String code(Object value) {
        Object first = value instanceof Collection<?> values
                ? values.stream().filter(Objects::nonNull).findFirst().orElse(null) : value;
        if (first == null) return null;
        String text = first.toString().strip();
        return text.length() == 2 && text.chars().allMatch(Character::isLetter)
                ? text.toLowerCase(Locale.ROOT) : null;
    }

    private static List<Declaration> declarations(GeneratedProjectModel model, SourceExecutionPlan plan) {
        if (model == null || plan == null) return List.of();
        List<Declaration> result = new ArrayList<>();
        for (SourceExecutionPlan.Step step : plan.steps(BindingScope.FIELD_VALUE)) {
            var spec = step.prepared().configuration(NaturalEarthDatasourceProvider.CountryOutlineSpec.class);
            if (spec == null) continue;
            GeneratedClassModel owner = model.findClass(step.target().className());
            GeneratedFieldModel field = domain.config.OwnedFieldSources.declaredField(
                    model, step.target().className(), step.target().fieldPath());
            if (owner == null || field == null) {
                throw new IllegalArgumentException("Datasource plan targets unknown field "
                        + step.target().className() + "." + step.target().fieldPath());
            }
            result.add(new Declaration(owner, field, step.target(), spec.codeField()));
        }
        return List.copyOf(result);
    }

    private record Declaration(GeneratedClassModel owner, GeneratedFieldModel field,
            SourceBindingTarget target, String codeField) { }

    public record Result(int values) { }
}
