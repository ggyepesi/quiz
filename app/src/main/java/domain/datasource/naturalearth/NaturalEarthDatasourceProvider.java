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
    public static final String WATER_BODY = "waterBody";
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
            new CountryOutline(), new Country(), new Settlement(), new River(), new WaterBody());

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Natural Earth"; }
    @Override public List<? extends DatasourceOperation> operations() { return operations; }

    private record Country() implements MapViewOperation {
        @Override public String id() { return COUNTRY; }
        @Override public String displayName() { return "NaturalEarth.country"; }
        @Override public String argumentName() { return "isoCode"; }
        @Override public Optional<ParameterDescriptor> fieldArgument() {
            return Optional.of(new ParameterDescriptor(CODE_FIELD, "ISO country code", ParameterDescriptor.Kind.MODEL_FIELD,
                    true, "", List.of(), "The saved two-letter ISO country code, such as HU."));
        }

        @Override public boolean available(String value, SourceRuntimeServices services) throws IOException {
            String code = countryCode(value);
            return code != null && services.require(ID, NaturalEarthData.class).cachedShapes()
                    .filter(shapes -> !shapes.countryRings(code).isEmpty()).isPresent();
        }

        @Override public List<InstanceField> instanceFields() {
            return List.of(new InstanceField("map", ResultFieldKind.IMAGE),
                    new InstanceField("isoCode", ResultFieldKind.TEXT),
                    new InstanceField("name", ResultFieldKind.TEXT),
                    new InstanceField("latitude", ResultFieldKind.NUMBER),
                    new InstanceField("longitude", ResultFieldKind.NUMBER),
                    new InstanceField("bounds", ResultFieldKind.TEXT),
                    new InstanceField("source", ResultFieldKind.LINK),
                    new InstanceField("reliefSource", ResultFieldKind.LINK),
                    new InstanceField("placeNamesSource", ResultFieldKind.LINK));
        }

        private static final String RELIEF = "shaded-relief";
        private static final AppearanceOptions APPEARANCE = new AppearanceOptions(List.of(
                new BackgroundChoice(Appearance.PLAIN, "Plain"), new BackgroundChoice(RELIEF, "Shaded relief")), true);

        @Override public AppearanceOptions appearanceOptions() { return APPEARANCE; }

        private static final Extent COUNTRY_FRAME = new Extent("country", "Country");
        private static final Extent CONTINENT_FRAME = new Extent("continent", "Continent");
        private static final Extent WORLD_FRAME = new Extent("world", "World");
        private static final String NAMED_CONTINENT = "continent:";
        private static final List<Extent> BLIND_EXTENTS = java.util.stream.Stream.concat(
                java.util.stream.Stream.of(COUNTRY_FRAME, CONTINENT_FRAME, WORLD_FRAME),
                NaturalEarthOutlines.CONTINENTS.stream().map(Country::continentExtent)).toList();

        private static Extent continentExtent(String name) {
            return new Extent(NAMED_CONTINENT + name, name);
        }

        @Override public List<Extent> extents(String value, SourceRuntimeServices services) throws IOException {
            String code = countryCode(value);
            var shapes = services.require(ID, NaturalEarthData.class).cachedShapes().orElse(null);
            if (code == null || shapes == null || shapes.countryRings(code).isEmpty()) return List.of();
            var continents = NaturalEarthOutlines.continents(shapes, code);
            var result = new ArrayList<Extent>();
            result.add(COUNTRY_FRAME);
            if (continents.size() == 1) result.add(CONTINENT_FRAME);
            else continents.stream().map(Country::continentExtent).forEach(result::add);
            result.add(WORLD_FRAME);
            return List.copyOf(result);
        }

        @Override public List<Extent> blindExtents() { return BLIND_EXTENTS; }

        @Override public boolean supportsBlindExtent(String value, String extent, SourceRuntimeServices services)
                throws IOException {
            String code = countryCode(value);
            var shapes = services.require(ID, NaturalEarthData.class).cachedShapes().orElse(null);
            if (code == null || shapes == null || shapes.countryRings(code).isEmpty()) return false;
            if (extent.equals(COUNTRY_FRAME.id()) || extent.equals(WORLD_FRAME.id())) return true;
            return continent(shapes, code, extent) != null;
        }

        private static String continent(NaturalEarthOutlines.Shapes shapes, String code, String extent) {
            var continents = NaturalEarthOutlines.continents(shapes, code);
            if (extent.equals(CONTINENT_FRAME.id())) return continents.size() == 1 ? continents.getFirst() : null;
            if (!extent.startsWith(NAMED_CONTINENT)) return null;
            String name = extent.substring(NAMED_CONTINENT.length());
            return continents.contains(name) ? name : null;
        }

        @Override public Result open(String value, SourceRuntimeServices services) throws IOException {
            return open(value, COUNTRY_FRAME.id(), services);
        }

        @Override public Result open(String value, String extent, SourceRuntimeServices services) throws IOException {
            return open(value, extent, Appearance.DEFAULT, List.of(), services);
        }

        @Override public Result open(String value, String extent, Appearance appearance, List<LinkedCard> context,
                SourceRuntimeServices services) throws IOException {
            return openCountry(value, extent, appearance, services, false);
        }

        @Override public Result openBlindMap(String value, String extent, Appearance appearance,
                SourceRuntimeServices services) throws IOException {
            return openCountry(value, extent, appearance, services, true);
        }

        private Result openCountry(String value, String extent, Appearance appearance,
                SourceRuntimeServices services, boolean blind) throws IOException {
            APPEARANCE.validate(appearance);
            String code = countryCode(value);
            if (code == null) return null;
            var data = services.require(ID, NaturalEarthData.class);
            var shapes = data.cachedShapes().orElse(null);
            if (shapes == null) return null;
            var map = switch (extent) {
                case "", "country" -> NaturalEarthOutlines.countryMap(shapes, code);
                case "world" -> NaturalEarthOutlines.worldMap(shapes, code);
                default -> {
                    String continent = continent(shapes, code, extent);
                    yield continent == null ? null : NaturalEarthOutlines.continentMap(shapes, code, continent);
                }
            };
            if (map == null) return null;
            var fields = new java.util.LinkedHashMap<String, Object>();
            fields.put("isoCode", code.toUpperCase(Locale.ROOT));
            fields.put("bounds", shapes.countryBounds(code));
            fields.put("source", boundarySource().url());
            Background background = null;
            if (RELIEF.equals(appearance.background())) {
                background = data.relief().background(map.grid());
                fields.put("reliefSource", NaturalEarthRelief.PAGE);
            }
            List<Label> places = List.of();
            if (appearance.placeNames()) {
                int maxRank = switch (extent) {
                    case "", "country" -> 8;
                    case "world" -> 2;
                    default -> 4;
                };
                var excluded = blind ? NaturalEarthOutlines.countryArea(shapes, code, map.grid()) : null;
                places = NaturalEarthPlaces.bundled().labels(map.grid(), maxRank, excluded);
                fields.put("placeNamesSource", NaturalEarthPlaces.PAGE);
            }
            var label = shapes.labels().get(code);
            if (label != null) {
                fields.put("name", label.name());
                fields.put("latitude", label.latitude());
                fields.put("longitude", label.longitude());
            }
            return new Result(map.viewBox(), background, map.land(), new Area(map.outline(), null),
                    null, null, map.outsideFrame(), boundarySource(), null).withInstanceFields(fields, map.labels(), places);
        }
    }

    private record Settlement() implements MapViewOperation {
        @Override public String id() { return SETTLEMENT; }
        @Override public String displayName() { return "NaturalEarth.settlement"; }
        @Override public String argumentName() { return "wikidataId"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }

        @Override public List<InstanceField> instanceFields() {
            return List.of(new InstanceField("map", ResultFieldKind.IMAGE),
                    new InstanceField("latitude", ResultFieldKind.NUMBER),
                    new InstanceField("longitude", ResultFieldKind.NUMBER),
                    new InstanceField("source", ResultFieldKind.LINK),
                    new InstanceField("contextSource", ResultFieldKind.LINK));
        }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return services.require(ID, SettlementMapPoints.class).match(qid) != null
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Result open(String qid, SourceRuntimeServices services) throws IOException {
            var point = services.require(ID, SettlementMapPoints.class).match(qid);
            if (point == null) return null;
            var shapes = services.require(ID, NaturalEarthData.class).cachedShapes().orElse(null);
            if (shapes == null) return null;
            var map = NaturalEarthOutlines.pointMap(shapes, point.longitude(), point.latitude());
            var source = new Source(point.sourceLabel(), point.sourceUrl(), null);
            return new Result(map.viewBox(), null, map.land(), null, map.point(), null, List.of(), source, boundarySource())
                    .withInstanceFields(citedFields(source, Map.of("latitude", point.latitude(),
                            "longitude", point.longitude())), List.of());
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
        @Override public String argumentName() { return "wikidataId"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }
        @Override public List<ParameterDescriptor> contextArguments() { return CONTEXT_ARGUMENTS; }

        @Override public List<InstanceField> instanceFields() {
            return List.of(new InstanceField("map", ResultFieldKind.IMAGE),
                    new InstanceField("source", ResultFieldKind.LINK),
                    new InstanceField("contextSource", ResultFieldKind.LINK));
        }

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
                    List.of(), source, boundarySource(), List.copyOf(features))
                    .withInstanceFields(citedFields(source, Map.of()), List.of());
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

    private record WaterBody() implements MapViewOperation {
        @Override public String id() { return WATER_BODY; }
        @Override public String displayName() { return "NaturalEarth.waterBody"; }
        @Override public String argumentName() { return "wikidataId"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }

        @Override public List<InstanceField> instanceFields() {
            return List.of(new InstanceField("map", ResultFieldKind.IMAGE),
                    new InstanceField("source", ResultFieldKind.LINK),
                    new InstanceField("contextSource", ResultFieldKind.LINK));
        }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return NaturalEarthWaterBodies.match(qid) != null
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Result open(String qid, SourceRuntimeServices services) throws IOException {
            var body = NaturalEarthWaterBodies.match(qid);
            if (body == null) return null;
            var shapes = services.require(ID, NaturalEarthData.class).cachedShapes().orElse(null);
            if (shapes == null) return null;
            var map = NaturalEarthOutlines.areaMap(shapes, body.rings(), null);
            if (map == null) return null;
            var source = new Source("Water body outline", body.sourceUrl(), null);
            return new Result(map.viewBox(), null, map.land(), new Area(map.outline(), null),
                    null, null, map.outsideFrame(), source, boundarySource())
                    .withInstanceFields(citedFields(source, Map.of()), List.of());
        }
    }

    /** A method's own values plus its declared source and context-source links. */
    private static Map<String, Object> citedFields(MapViewOperation.Source source, Map<String, Object> values) {
        var fields = new java.util.LinkedHashMap<String, Object>(values);
        if (source.url() != null) fields.put("source", source.url());
        fields.put("contextSource", boundarySource().url());
        return fields;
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
