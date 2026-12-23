package domain.datasource.naturalearth;

import domain.datasource.SettlementMapPoints;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Natural Earth: public-domain map data for saved outlines and map views.
 *
 * <p>The outline is keyed by the instance's ISO 3166-1 alpha-2 code, read from another
 * configured field of the same class, so the code is acquired the way every other value
 * is and this source adds no second route to it. The drawing is stored inside the value
 * as an SVG {@code data:} URL, so a saved domain shows its outlines offline and on the
 * web without depending on files bundled with the application.</p>
 */
public final class NaturalEarthDatasourceProvider implements DatasourceProvider {
    public static final String ID = "natural-earth";
    public static final String COUNTRY_OUTLINE = "country-outline";
    public static final String COUNTRY = "country";
    public static final String SETTLEMENT = "settlement";
    public static final String RIVER = "river";
    public static final String CODE_FIELD = "codeField";
    public static final String FAMILY_FIELD = "natural-earth-outline-field";

    /** The two-letter code a configured field holds, in lower case. */
    public static String countryCode(Object value) {
        Object first = value instanceof Collection<?> values
                ? values.stream().filter(Objects::nonNull).findFirst().orElse(null) : value;
        if (first == null) return null;
        String text = first.toString().strip();
        return text.length() == 2 && text.chars().allMatch(Character::isLetter)
                ? text.toLowerCase(Locale.ROOT) : null;
    }

    private final List<DatasourceOperation> operations = List.of(
            new CountryOutline(), new Country(), new Settlement(), new River());

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Natural Earth"; }
    @Override public List<? extends DatasourceOperation> operations() { return operations; }

    private record Country() implements MapViewOperation {
        @Override public String id() { return COUNTRY; }
        @Override public String displayName() { return "NaturalEarth.country"; }
        @Override public Optional<ParameterDescriptor> fieldArgument() {
            return Optional.of(new ParameterDescriptor(CODE_FIELD, "ISO country code", ParameterDescriptor.Kind.MODEL_FIELD,
                    true, "", List.of(), "The saved two-letter ISO country code, such as HU."));
        }

        @Override public boolean available(String value, SourceRuntimeServices services) throws IOException {
            String code = countryCode(value);
            return code != null && services.require(ID, NaturalEarthData.class).cachedShapes()
                    .filter(shapes -> !shapes.countryRings(code).isEmpty()).isPresent();
        }

        @Override public Result open(String value, SourceRuntimeServices services) throws IOException {
            String code = countryCode(value);
            if (code == null) return null;
            var data = services.require(ID, NaturalEarthData.class);
            var shapes = data.cachedShapes().orElse(null);
            var map = shapes == null ? null : NaturalEarthOutlines.countryMap(shapes, code);
            if (map == null) return null;
            return new Result(map.viewBox(), null, map.land(), new Area(map.outline(), null),
                    null, null, map.outsideFrame(), boundarySource(), null);
        }
    }

    private record Settlement() implements MapViewOperation {
        @Override public String id() { return SETTLEMENT; }
        @Override public String displayName() { return "NaturalEarth.settlement"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }

        @Override public boolean available(String qid, SourceRuntimeServices services) {
            var data = services.require(ID, NaturalEarthData.class);
            return !data.downloads() && services.require(ID, SettlementMapPoints.class).match(qid) != null;
        }

        @Override public Result open(String qid, SourceRuntimeServices services) throws IOException {
            var point = services.require(ID, SettlementMapPoints.class).match(qid);
            if (point == null) return null;
            var shapes = services.require(ID, NaturalEarthData.class).cachedShapes().orElse(null);
            if (shapes == null) return null;
            var map = NaturalEarthOutlines.pointMap(shapes, point.longitude(), point.latitude());
            var source = new Source(point.sourceLabel(), point.sourceUrl(), null);
            return new Result(map.viewBox(), null, map.land(), null, map.point(), null, List.of(), source, boundarySource());
        }
    }

    private record River() implements MapViewOperation {
        private static final List<ParameterDescriptor> CONTEXT_ARGUMENTS = List.of(
                new ParameterDescriptor("countryLinksField", "Country links", ParameterDescriptor.Kind.MODEL_FIELD,
                        false, "", List.of(), "Saved links to country cards to show on the river map."),
                new ParameterDescriptor("settlementLinksField", "Settlement links", ParameterDescriptor.Kind.MODEL_FIELD,
                        false, "", List.of(), "Saved links to settlement cards to show on the river map."));

        @Override public String id() { return RIVER; }
        @Override public String displayName() { return "NaturalEarth.river"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }
        @Override public List<ParameterDescriptor> contextArguments() { return CONTEXT_ARGUMENTS; }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return NaturalEarthRiverCourses.bundled().courses().containsKey(qid)
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Result open(String qid, SourceRuntimeServices services) throws IOException {
            return open(qid, List.of(), services);
        }

        @Override public Result open(String qid, List<LinkedCard> context, SourceRuntimeServices services) throws IOException {
            var course = NaturalEarthRiverCourses.bundled().courses().get(qid);
            if (course == null) return null;
            var data = services.require(ID, NaturalEarthData.class);
            var shapes = data.cachedShapes().orElse(null);
            if (shapes == null) return null;
            var map = NaturalEarthOutlines.courseMap(shapes, course);
            var source = new Source("River course", course.sourceUrl(), null);
            var features = new ArrayList<Feature>();
            for (var link : context) {
                var feature = feature(link, map, shapes, services);
                if (feature != null) features.add(feature);
            }
            return new Result(map.viewBox(), null, map.land(), null, null, map.course(),
                    List.of(), source, boundarySource(), List.copyOf(features));
        }

        private static Feature feature(LinkedCard link, NaturalEarthOutlines.CourseFrame map,
                NaturalEarthOutlines.Shapes shapes, SourceRuntimeServices services) {
            if (link.method() instanceof Country) {
                String code = countryCode(link.argument());
                var area = code == null ? null : map.area(shapes.countryRings(code));
                return area == null ? null : new Feature(link.card(), link.name(), area.outline(), null,
                        area.viewBox(), null);
            }
            if (link.method() instanceof Settlement) {
                var location = services.require(ID, SettlementMapPoints.class).match(link.argument());
                if (location == null) return null;
                var point = map.point(location.longitude(), location.latitude());
                return point == null ? null : new Feature(link.card(), link.name(), null, point.point(),
                        point.viewBox(), new Source(location.sourceLabel(), location.sourceUrl(), null));
            }
            return null;
        }
    }

    private static MapViewOperation.Source boundarySource() {
        return new MapViewOperation.Source("Natural Earth 1:10m · " + NaturalEarthData.VERSION + " · Public domain",
                NaturalEarthData.URL, null);
    }

    /** What one binding asks for: the field holding the instance's ISO code. */
    public record CountryOutlineSpec(String codeField) {
        public CountryOutlineSpec {
            codeField = codeField == null ? "" : codeField.strip();
            if (codeField.isEmpty()) {
                throw new IllegalArgumentException("Choose the field that holds the ISO country code.");
            }
        }
    }

    private record CountryOutline() implements DatasourceOperation {
        @Override public String id() { return COUNTRY_OUTLINE; }
        @Override public String displayName() { return "Country outline"; }
        @Override public BindingScope scope() { return BindingScope.FIELD_VALUE; }
        @Override public List<ParameterDescriptor> parameters() {
            return List.of(new ParameterDescriptor(CODE_FIELD, "ISO code field",
                    ParameterDescriptor.Kind.MODEL_FIELD, true, "", List.of(),
                    "The field of this class holding the two-letter ISO 3166-1 code, such as HU."));
        }
        @Override public SourceValueSchema outputSchema() {
            return new SourceValueSchema(SourceValueKind.MEDIA, false, "");
        }
        @Override public PreparedSourceOperation prepare(SourceBinding binding) {
            if (binding == null) throw new IllegalArgumentException("binding is required");
            var spec = new CountryOutlineSpec(binding.recipe().parameter(CODE_FIELD));
            return new PreparedSourceOperation(FAMILY_FIELD, "Natural Earth",
                    PreparedSourceOperation.Execution.ACQUIRE,
                    binding.target().className() + "." + binding.target().fieldPath()
                            + " ← Natural Earth outline for the code in " + spec.codeField(),
                    Map.of("input", "ISO 3166-1 alpha-2 code in " + spec.codeField(),
                            "operation", "Draw the country's outline from Natural Earth "
                                    + NaturalEarthData.VERSION + " (1:10m map subunits)",
                            "output", "Store the outline as an SVG image in the field"),
                    spec);
        }
    }
}
