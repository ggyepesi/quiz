package domain.datasource.naturalearth;

import domain.datasource.SettlementMapPoints;
import domain.datasource.api.BindingScope;
import domain.datasource.api.DatasourceInstanceField;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.MapGeometryLayers;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.MapViewOperation.Appearance;
import domain.datasource.api.MapViewOperation.AppearanceOptions;
import domain.datasource.api.MapViewOperation.Area;
import domain.datasource.api.MapViewOperation.Background;
import domain.datasource.api.MapViewOperation.BackgroundChoice;
import domain.datasource.api.MapViewOperation.InstanceField;
import domain.datasource.api.MapViewOperation.Label;
import domain.datasource.api.MapViewOperation.Result;
import domain.datasource.api.MapViewOperation.ResultFieldKind;
import domain.datasource.api.MapViewOperation.Source;
import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.PreparedSourceOperation;
import domain.datasource.api.SourceBinding;
import domain.datasource.api.SourceValueKind;
import domain.datasource.api.SourceValueSchema;
import domain.provenance.InstanceSources;
import domain.runtime.WikidataDynamicObject;

import java.awt.Shape;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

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
            new CountryOutline(), new Country(null), new Settlement(List.of()), new River(List.of()), new WaterBody(List.of()),
            new Landform(NaturalEarthLandforms.Kind.PEAK, List.of()),
            new Landform(NaturalEarthLandforms.Kind.MOUNTAIN_RANGE, List.of()),
            new Landform(NaturalEarthLandforms.Kind.DESERT, List.of()),
            new NaturalEarthLandformPopulation(List.of()));

    @Override public String id() { return ID; }
    @Override public String displayName() { return "Natural Earth"; }
    @Override public List<? extends DatasourceOperation> operations() { return operations; }

    private static final DatasourceInstanceField LAND_FORM_SOURCE = new DatasourceInstanceField() {
        @Override public String name() { return "naturalEarthPopulationSources"; }
        @Override public String label() { return "Natural Earth population sources"; }
        @Override public boolean instanceOrigin() { return true; }
        @Override public Class<InstanceSources.Entry> referenceType() { return InstanceSources.Entry.class; }
        @Override public SourceValueSchema valueSchema() {
            return SourceValueSchema.collection(SourceValueKind.ENTITY_REFERENCE, ID);
        }
        @Override public Object value(Object source) {
            if (!(source instanceof WikidataDynamicObject item)) return List.of();
            return item.populationSources().stream().filter(origin -> ID.equals(origin.provenance()))
                    .map(InstanceSources::population).toList();
        }
    };

    @Override public List<DatasourceInstanceField> declaredInstanceFields() { return List.of(LAND_FORM_SOURCE); }

    @Override public List<DatasourceInstanceField> instanceFields(SourceBinding binding) {
        return binding.target().scope() == BindingScope.CLASS_POPULATION ? declaredInstanceFields() : List.of();
    }

    private static final String RELIEF_SOURCE = "reliefSource";
    private static final String PLACE_NAMES_SOURCE = "placeNamesSource";
    private static final AppearanceOptions APPEARANCE = new AppearanceOptions(java.util.stream.Stream.concat(
            java.util.stream.Stream.of(new BackgroundChoice(Appearance.PLAIN, "Plain")),
            NaturalEarthRasters.catalogue().stream().map(NaturalEarthRasters.RasterLayer::choice)).toList(), true);

    private record Frame(Result result, NaturalEarthOutlines.FrameGrid grid, MapGeometryLayers.Layer layer,
                         int maxPlaceRank, Shape excludedArea) {
        Frame(Result result, NaturalEarthOutlines.FrameGrid grid, MapGeometryLayers.Layer layer) {
            this(result, grid, layer, 8, null);
        }

        Result styled(Appearance appearance, NaturalEarthData data) throws IOException {
            var fields = new LinkedHashMap<>(result.values());
            Background background = null;
            if (!Appearance.PLAIN.equals(appearance.background())) {
                var layer = NaturalEarthRasters.layer(appearance.background());
                background = data.rasters().background(grid, layer);
                fields.put(RELIEF_SOURCE, layer.sourceUrl());
            }
            List<Label> places = List.of();
            if (appearance.placeNames()) {
                places = NaturalEarthPlaces.bundled().labels(grid, maxPlaceRank, excludedArea);
                fields.put(PLACE_NAMES_SOURCE, NaturalEarthPlaces.PAGE);
            }
            var overlay = appearance.overlay().isEmpty() ? null : data.overlays().render(appearance.overlay(), grid);
            return new Result(result.viewBox(), background, result.land(), result.area(), result.point(),
                    result.course(), result.outsideFrame(), result.source(), result.contextSource(),
                    result.context(), fields, result.labels(), places, overlay, layer.resource());
        }
    }

    private interface NaturalEarthMap extends MapViewOperation.Layered {
        @Override default AppearanceOptions appearanceOptions() { return APPEARANCE; }

        default List<MapGeometryLayers.Layer> declaredLayers(List<MapGeometryLayers.Layer> layers,
                Consumer<MapGeometryLayers.Layer> validate) {
            if (layers.isEmpty()) throw new IllegalArgumentException("Declare at least one geometry layer for " + displayName() + ".");
            var ordered = MapGeometryLayers.ordered(layers);
            ordered.forEach(validate);
            return ordered;
        }

        default List<InstanceField> featureFields() {
            return List.of(new InstanceField("source", ResultFieldKind.LINK),
                    new InstanceField("contextSource", ResultFieldKind.LINK));
        }

        @Override default List<InstanceField> instanceFields() {
            var fields = new ArrayList<InstanceField>();
            fields.add(new InstanceField("map", ResultFieldKind.IMAGE));
            fields.addAll(featureFields());
            fields.add(new InstanceField(RELIEF_SOURCE, ResultFieldKind.LINK));
            fields.add(new InstanceField(PLACE_NAMES_SOURCE, ResultFieldKind.LINK));
            return List.copyOf(fields);
        }

        Frame frame(String argument, String extent, List<LinkedCard> context, SourceRuntimeServices services,
                NaturalEarthOutlines.Shapes shapes, boolean blind);

        @Override default Result open(String argument, SourceRuntimeServices services) throws IOException {
            return open(argument, "", Appearance.DEFAULT, List.of(), services);
        }

        @Override default Result open(String argument, List<LinkedCard> context, SourceRuntimeServices services)
                throws IOException {
            return open(argument, "", Appearance.DEFAULT, context, services);
        }

        @Override default Result open(String argument, String extent, SourceRuntimeServices services) throws IOException {
            return open(argument, extent, Appearance.DEFAULT, List.of(), services);
        }

        @Override default Result open(String argument, String extent, Appearance appearance, List<LinkedCard> context,
                SourceRuntimeServices services) throws IOException {
            return openFrame(argument, extent, appearance, context, services, false);
        }

        @Override default List<OverlayChoice> overlayChoices() { return NaturalEarthOverlays.catalogue(); }

        @Override default Result openBlindMap(String argument, String extent, Appearance appearance,
                SourceRuntimeServices services) throws IOException {
            return openFrame(argument, extent, appearance, List.of(), services, true);
        }

        private Result openFrame(String argument, String extent, Appearance appearance, List<LinkedCard> context,
                SourceRuntimeServices services, boolean blind) throws IOException {
            APPEARANCE.validate(appearance);
            if (!extent.isBlank()) {
                boolean supported = blind ? supportsBlindExtent(argument, extent, services)
                        : extents(argument, services).stream().anyMatch(choice -> choice.id().equals(extent));
                if (!supported) return null;
            }
            var data = services.require(ID, NaturalEarthData.class);
            var shapes = data.cachedShapes().orElse(null);
            if (shapes == null) return null;
            var frame = frame(argument, extent, context, services, shapes, blind && appearance.placeNames());
            return frame == null ? null : frame.styled(appearance, data);
        }
    }

    private record Country(MapGeometryLayers.Layer geometryLayer) implements NaturalEarthMap {
        @Override public String id() { return COUNTRY; }
        @Override public String displayName() { return "NaturalEarth.country"; }
        @Override public String argumentName() { return "isoCode"; }
        @Override public Optional<ParameterDescriptor> fieldArgument() {
            return Optional.of(new ParameterDescriptor(CODE_FIELD, "ISO country code", ParameterDescriptor.Kind.MODEL_FIELD,
                    true, "", List.of(), "The saved two-letter ISO country code, such as HU."));
        }

        @Override public Country withGeometryLayers(List<MapGeometryLayers.Layer> layers) {
            return new Country(declaredLayers(layers, layer -> {
                if (!NaturalEarthData.FILE.equals(layer.resource())) {
                    throw new IllegalArgumentException("Choose the Natural Earth map subunits for " + displayName() + ".");
                }
            }).getFirst());
        }

        @Override public boolean available(String value, SourceRuntimeServices services) throws IOException {
            String code = countryCode(value);
            return geometryLayer != null && code != null && services.require(ID, NaturalEarthData.class).cachedShapes()
                    .filter(shapes -> !shapes.countryRings(code).isEmpty()).isPresent();
        }

        @Override public List<InstanceField> featureFields() {
            return List.of(new InstanceField("isoCode", ResultFieldKind.TEXT),
                    new InstanceField("name", ResultFieldKind.TEXT),
                    new InstanceField("latitude", ResultFieldKind.NUMBER),
                    new InstanceField("longitude", ResultFieldKind.NUMBER),
                    new InstanceField("bounds", ResultFieldKind.TEXT),
                    new InstanceField("source", ResultFieldKind.LINK));
        }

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
            if (geometryLayer == null) return List.of();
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
            if (geometryLayer == null) return false;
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

        @Override public Frame frame(String value, String extent, List<LinkedCard> context,
                SourceRuntimeServices services, NaturalEarthOutlines.Shapes shapes, boolean blind) {
            String code = countryCode(value);
            if (geometryLayer == null || code == null) return null;
            var map = switch (extent) {
                case "", "country" -> NaturalEarthOutlines.countryMap(shapes, code);
                case "world" -> NaturalEarthOutlines.worldMap(shapes, code);
                default -> {
                    String continent = continent(shapes, code, extent);
                    yield continent == null ? null : NaturalEarthOutlines.continentMap(shapes, code, continent);
                }
            };
            if (map == null) return null;
            var source = sourceOf(geometryLayer);
            var fields = new LinkedHashMap<String, Object>();
            fields.put("isoCode", code.toUpperCase(Locale.ROOT));
            fields.put("bounds", shapes.countryBounds(code));
            fields.put("source", sourceLink(source));
            var label = shapes.labels().get(code);
            if (label != null) {
                fields.put("name", label.name());
                fields.put("latitude", label.latitude());
                fields.put("longitude", label.longitude());
            }
            var result = new Result(map.viewBox(), null, map.land(), new Area(map.outline(), null),
                    null, null, map.outsideFrame(), source, null).withInstanceFields(fields, map.labels());
            int maxPlaceRank = switch (extent) {
                case "", "country" -> 8;
                case "world" -> 2;
                default -> 4;
            };
            var excluded = blind ? NaturalEarthOutlines.countryArea(shapes, code, map.grid()) : null;
            return new Frame(result, map.grid(), geometryLayer, maxPlaceRank, excluded);
        }
    }

    private record Settlement(List<MapGeometryLayers.Layer> geometryLayers) implements NaturalEarthMap {
        @Override public String id() { return SETTLEMENT; }
        @Override public String displayName() { return "NaturalEarth.settlement"; }
        @Override public String argumentName() { return "wikidataId"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }

        @Override public Settlement withGeometryLayers(List<MapGeometryLayers.Layer> layers) {
            return new Settlement(declaredLayers(layers, layer -> {
                if (!SettlementMapPoints.supports(layer.resource())) {
                    throw new IllegalArgumentException("Choose a bundled settlement coordinate source for " + layer.name() + ".");
                }
            }));
        }

        @Override public List<InstanceField> featureFields() {
            return pointFields();
        }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return point(qid, services) != null
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Frame frame(String qid, String extent, List<LinkedCard> context,
                SourceRuntimeServices services, NaturalEarthOutlines.Shapes shapes, boolean blind) {
            var match = point(qid, services);
            return match == null ? null : pointFrame(shapes, match.geometry().longitude(), match.geometry().latitude(),
                    match.layer(), source(match));
        }

        private MapGeometryLayers.Match<SettlementMapPoints.Point> point(String qid, SourceRuntimeServices services) {
            return geometryLayers.isEmpty() ? null : services.require(ID, SettlementMapPoints.class).match(geometryLayers, qid);
        }

        private static Source source(MapGeometryLayers.Match<SettlementMapPoints.Point> match) {
            var point = match.geometry();
            var layer = match.layer();
            String label = point.sourceLabel() == null ? layer.name() : layer.name() + " · " + point.sourceLabel();
            return new Source(label, point.sourceUrl() == null ? layer.sourceUrl() : point.sourceUrl(), null);
        }
    }

    private record River(List<MapGeometryLayers.Layer> geometryLayers) implements NaturalEarthMap {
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

        @Override public River withGeometryLayers(List<MapGeometryLayers.Layer> layers) {
            return new River(declaredLayers(layers, layer -> {
                if (!NaturalEarthRiverCourses.supports(layer.resource())) {
                    throw new IllegalArgumentException("Choose a bundled river course layer for " + layer.name() + ".");
                }
            }));
        }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return course(qid) != null
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Frame frame(String qid, String extent, List<LinkedCard> context,
                SourceRuntimeServices services, NaturalEarthOutlines.Shapes shapes, boolean blind) {
            var match = course(qid);
            if (match == null) return null;
            var map = NaturalEarthOutlines.courseMap(shapes, match.geometry());
            var source = sourceOf(match.layer());
            var features = new ArrayList<Feature>();
            for (var link : context) {
                var feature = feature(link, map, shapes, services);
                if (feature != null) features.add(feature);
            }
            var result = new Result(map.viewBox(), null, map.land(), null, null, map.course(),
                    List.of(), source, boundarySource(), List.copyOf(features))
                    .withInstanceFields(citedFields(source, Map.of()), List.of());
            return new Frame(result, map.grid(), match.layer());
        }

        private MapGeometryLayers.Match<NaturalEarthRiverCourses.Course> course(String qid) {
            if (geometryLayers.isEmpty()) return null;
            var course = NaturalEarthRiverCourses.bundled().courses().get(qid);
            // The retained course has one known source layer, even when the upstream files overlap.
            return course == null ? null : MapGeometryLayers.match(geometryLayers,
                    layer -> layer.resource().equals(course.layer()) ? course : null);
        }

        private static Feature feature(LinkedCard link, NaturalEarthOutlines.CourseFrame map,
                NaturalEarthOutlines.Shapes shapes, SourceRuntimeServices services) {
            if (link.method() instanceof Country) {
                String code = countryCode(link.argument());
                var area = code == null ? null : map.area(shapes.countryRings(code));
                return area == null ? null : new Feature(link.card(), link.name(), area.outline(), null,
                        area.viewBox(), null);
            }
            if (link.method() instanceof Settlement settlement) {
                var match = settlement.point(link.argument(), services);
                if (match == null) return null;
                var location = match.geometry();
                var point = map.point(location.longitude(), location.latitude());
                return point == null ? null : new Feature(link.card(), link.name(), null, point.point(),
                        point.viewBox(), Settlement.source(match));
            }
            return null;
        }
    }

    private record WaterBody(List<MapGeometryLayers.Layer> geometryLayers) implements NaturalEarthMap {
        @Override public String id() { return WATER_BODY; }
        @Override public String displayName() { return "NaturalEarth.waterBody"; }
        @Override public String argumentName() { return "wikidataId"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }

        @Override public WaterBody withGeometryLayers(List<MapGeometryLayers.Layer> layers) {
            return new WaterBody(declaredLayers(layers, NaturalEarthPolygonLayers::validate));
        }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return NaturalEarthPolygonLayers.match(geometryLayers, qid) != null
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Frame frame(String qid, String extent, List<LinkedCard> context,
                SourceRuntimeServices services, NaturalEarthOutlines.Shapes shapes, boolean blind) {
            var match = NaturalEarthPolygonLayers.match(geometryLayers, qid);
            return match == null ? null : areaFrame(shapes, match.geometry(), match.layer());
        }
    }

    private record Landform(NaturalEarthLandforms.Kind kind, List<MapGeometryLayers.Layer> geometryLayers)
            implements NaturalEarthMap {
        @Override public String id() { return kind.method; }
        @Override public String displayName() { return "NaturalEarth." + kind.method; }
        @Override public String argumentName() { return "wikidataId"; }
        @Override public String argumentLabel() { return "Saved Wikidata ID"; }

        @Override public Landform withGeometryLayers(List<MapGeometryLayers.Layer> layers) {
            return new Landform(kind, declaredLayers(layers, layer -> NaturalEarthLandforms.validate(kind, layer)));
        }

        @Override public List<InstanceField> featureFields() {
            return kind == NaturalEarthLandforms.Kind.PEAK ? pointFields() : NaturalEarthMap.super.featureFields();
        }

        @Override public boolean available(String qid, SourceRuntimeServices services) throws IOException {
            return NaturalEarthLandforms.match(kind, geometryLayers, qid) != null
                    && services.require(ID, NaturalEarthData.class).cachedShapes().isPresent();
        }

        @Override public Frame frame(String qid, String extent, List<LinkedCard> context,
                SourceRuntimeServices services, NaturalEarthOutlines.Shapes shapes, boolean blind) {
            var match = NaturalEarthLandforms.match(kind, geometryLayers, qid);
            if (match == null) return null;
            return switch (match.geometry()) {
                case NaturalEarthLandforms.Point point -> pointFrame(shapes, point.longitude(), point.latitude(),
                        match.layer(), sourceOf(match.layer()));
                case NaturalEarthLandforms.Area area -> areaFrame(shapes, area.rings(), match.layer());
            };
        }
    }

    private static List<InstanceField> pointFields() {
        return List.of(new InstanceField("latitude", ResultFieldKind.NUMBER),
                new InstanceField("longitude", ResultFieldKind.NUMBER),
                new InstanceField("source", ResultFieldKind.LINK),
                new InstanceField("contextSource", ResultFieldKind.LINK));
    }

    private static Frame pointFrame(NaturalEarthOutlines.Shapes shapes, double longitude, double latitude,
            MapGeometryLayers.Layer layer, Source source) {
        var map = NaturalEarthOutlines.pointMap(shapes, longitude, latitude);
        var result = new Result(map.viewBox(), null, map.land(), null, map.point(), null, List.of(), source, boundarySource())
                .withInstanceFields(citedFields(source, Map.of("latitude", latitude, "longitude", longitude)), List.of());
        return new Frame(result, map.grid(), layer);
    }

    private static Frame areaFrame(NaturalEarthOutlines.Shapes shapes, List<NaturalEarthOutlines.Ring> rings,
            MapGeometryLayers.Layer layer) {
        var map = NaturalEarthOutlines.areaMap(shapes, rings, null);
        if (map == null) return null;
        var source = sourceOf(layer);
        var result = new Result(map.viewBox(), null, map.land(), new Area(map.outline(), null),
                null, null, map.outsideFrame(), source, boundarySource())
                .withInstanceFields(citedFields(source, Map.of()), List.of());
        return new Frame(result, map.grid(), layer);
    }

    /** A method's own values plus its declared source and context-source links. */
    private static Map<String, Object> citedFields(MapViewOperation.Source source, Map<String, Object> values) {
        var fields = new LinkedHashMap<String, Object>(values);
        fields.put("source", sourceLink(source));
        fields.put("contextSource", boundarySource().url());
        return fields;
    }

    private static Source sourceOf(MapGeometryLayers.Layer layer) {
        return new Source(layer.name(), layer.sourceUrl(), null);
    }

    private static String sourceLink(Source source) {
        return source.label() + "|" + source.url();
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
