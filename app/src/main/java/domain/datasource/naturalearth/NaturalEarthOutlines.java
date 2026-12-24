package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.JsonNode;
import domain.datasource.api.MapViewOperation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * Country outlines drawn from Natural Earth's 1:10m admin-0 map subunits (public domain).
 *
 * <p>One outline is the union of the subunits ISO 3166 assigns to a code, drawn whole:
 * distant islands that belong to a country stay in its data. Natural Earth files a few
 * parts under another code or under none; {@link #ISO_PARTS} assigns those by subunit name,
 * and parts ISO assigns to nobody are reported rather than dropped silently.</p>
 *
 * <p>The drawing is framed on the land, not on every speck: the largest parts holding
 * {@link #CORE_AREA} of the area set the frame, widened by {@link #NEARBY} of its larger
 * side so coastal islands stay. A part outside that is not drawn, and the SVG comment names
 * it, so France is not shrunk to a dot by Clipperton Island. An archipelago needs most of
 * its islands to reach that area, so it stays whole, its specks drawn as dots.</p>
 */
public final class NaturalEarthOutlines {
    private NaturalEarthOutlines() { }

    static final int SIZE = 1024;
    private static final double MARGIN = 16;
    /** Douglas–Peucker tolerance in output pixels. */
    private static final double TOLERANCE = 0.35;
    /** A part smaller than this many square pixels is below the drawing's resolution. */
    private static final double DOT_AREA = 6;
    private static final double DOT_RADIUS = 12;
    /**
     * A shape whose largest part covers less than this many square pixels is sparse: an
     * archipelago of specks. Its parts smaller than a dot are drawn as dots so the shape is
     * visible; in a shape with a real main body such specks are simply below resolution.
     */
    private static final double SPARSE_AREA = 4 * Math.PI * DOT_RADIUS * DOT_RADIUS;
    /** The share of the land area whose parts set the frame. */
    static final double CORE_AREA = 0.9;
    /** How far beyond the core frame a part may lie, as a share of the frame's larger side. */
    static final double NEARBY = 0.5;

    /** Subunits Natural Earth files under another code or under none, by their ISO 3166-1 code. */
    static final Map<String, String> ISO_PARTS = Map.ofEntries(
            Map.entry("Crimea", "ua"), Map.entry("Northern Cyprus", "cy"), Map.entry("Cyprus No Mans Area", "cy"),
            Map.entry("Somaliland", "so"), Map.entry("Melilla", "es"),
            Map.entry("Korean Demilitarized Zone (south)", "kr"), Map.entry("Korean Demilitarized Zone (north)", "kp"),
            Map.entry("US Naval Base Guantanamo Bay", "cu"),
            Map.entry("Saint Helena", "sh"), Map.entry("Ascension", "sh"), Map.entry("Tristan da Cunha", "sh"),
            Map.entry("South Georgia", "gs"), Map.entry("South Sandwich Islands", "gs"),
            Map.entry("Diego Garcia Naval Support Facility", "io"),
            Map.entry("Jan Mayen", "sj"),
            Map.entry("Johnston Atoll", "um"), Map.entry("Jarvis Island", "um"), Map.entry("Baker Island", "um"),
            Map.entry("Howland Island", "um"), Map.entry("Wake Atoll", "um"), Map.entry("Midway Islands", "um"),
            Map.entry("Navassa Island", "um"), Map.entry("Palmyra Atoll", "um"), Map.entry("Kingman Reef", "um"));

    /** One ring of [longitude, latitude] points; the first ring of a polygon is its outline.
     *  {@code part} names the Natural Earth feature it comes from. */
    public record Ring(List<double[]> points, boolean hole, String part, String continent) {
        public Ring(List<double[]> points, boolean hole, String part) {
            this(points, hole, part, "");
        }
    }

    static final List<String> CONTINENTS = List.of(
            "Africa", "Antarctica", "Asia", "Europe", "North America", "Oceania", "South America");

    /** The rings of each code, and the subunits that carry no ISO code. */
    public record CountryLabel(String name, double longitude, double latitude) { }

    public record Shapes(Map<String, List<Ring>> byCode, List<String> uncoded, Map<String, CountryLabel> labels) {
        public Shapes(Map<String, List<Ring>> byCode, List<String> uncoded) {
            this(byCode, uncoded, Map.of());
        }

        List<Ring> countryRings(String code) { return byCode.getOrDefault(code, List.of()); }

        /** Geographic west, south, east and north in degrees for the saved geometry. */
        String countryBounds(String code) {
            double[] box = bounds(ringPoints(countryRings(code)));
            return number(box[0]) + ", " + number(box[1]) + ", " + number(box[2]) + ", " + number(box[3]);
        }
    }

    /** Every subunit's rings, grouped by the ISO code it belongs to. */
    public static Shapes shapes(JsonNode collection) {
        var shapes = new TreeMap<String, List<Ring>>();
        var uncoded = new ArrayList<String>();
        var labels = new TreeMap<String, CountryLabel>();
        var labelAreas = new TreeMap<String, Double>();
        for (JsonNode feature : collection.path("features")) {
            String code = code(feature.path("properties"));
            if (code.isEmpty()) {
                uncoded.add(feature.path("properties").path("SUBUNIT").asText());
                continue;
            }
            String part = feature.path("properties").path("SUBUNIT").asText();
            String continent = feature.path("properties").path("CONTINENT").asText();
            var rings = geometryRings(feature.path("geometry"), part, continent);
            shapes.computeIfAbsent(code, ignored -> new ArrayList<>()).addAll(rings);
            var properties = feature.path("properties");
            var longitude = properties.path("LABEL_X");
            var latitude = properties.path("LABEL_Y");
            String name = properties.path("NAME").asText();
            if (!name.isBlank() && longitude.isNumber() && latitude.isNumber()) {
                double area = rings.stream().filter(ring -> !ring.hole())
                        .mapToDouble(ring -> Math.abs(area(ring.points()))).sum();
                if (area > labelAreas.getOrDefault(code, 0.0)) {
                    labelAreas.put(code, area);
                    labels.put(code, new CountryLabel(name, longitude.asDouble(), latitude.asDouble()));
                }
            }
        }
        return new Shapes(shapes, List.copyOf(uncoded), Collections.unmodifiableMap(labels));
    }

    public static String code(JsonNode properties) {
        String part = ISO_PARTS.get(properties.path("SUBUNIT").asText());
        if (part != null) return part;
        for (String field : List.of("ISO_A2_EH", "ISO_A2")) {
            String value = properties.path(field).asText("");
            if (value.length() == 2 && Character.isLetter(value.charAt(0))) return value.toLowerCase(Locale.ROOT);
        }
        return "";
    }

    static List<Ring> geometryRings(JsonNode geometry, String part, String continent) {
        var rings = new ArrayList<Ring>();
        switch (geometry.path("type").asText()) {
            case "Polygon" -> addPolygon(rings, geometry.path("coordinates"), part, continent);
            case "MultiPolygon" -> geometry.path("coordinates")
                    .forEach(polygon -> addPolygon(rings, polygon, part, continent));
            default -> { }
        }
        return rings;
    }

    private static void addPolygon(List<Ring> rings, JsonNode polygon, String part, String continent) {
        boolean outline = true;
        for (JsonNode ring : polygon) {
            var points = new ArrayList<double[]>();
            ring.forEach(point -> points.add(new double[]{point.get(0).asDouble(), point.get(1).asDouble()}));
            rings.add(new Ring(points, !outline, part, continent));
            outline = false;
        }
    }

    /** The shape projected onto a square canvas, with its aspect ratio kept. */
    public static String svg(List<Ring> rings) {
        var framed = frame(project(rings));
        var projected = framed.drawn();
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (var ring : projected) {
            for (double[] p : ring.points()) {
                minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]);
                minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]);
            }
        }
        double scale = (SIZE - 2 * MARGIN) / Math.max(Math.max(maxX - minX, maxY - minY), 1e-9);
        double offsetX = (SIZE - (maxX - minX) * scale) / 2, offsetY = (SIZE - (maxY - minY) * scale) / 2;
        var canvas = new ArrayList<List<double[]>>();
        double largest = 0;
        for (var ring : projected) {
            var points = new ArrayList<double[]>();
            for (double[] p : ring.points()) {
                points.add(new double[]{offsetX + (p[0] - minX) * scale, offsetY + (p[1] - minY) * scale});
            }
            canvas.add(points);
            if (!ring.hole()) largest = Math.max(largest, Math.abs(area(points)));
        }
        boolean sparse = largest < SPARSE_AREA;
        double dotArea = Math.PI * DOT_RADIUS * DOT_RADIUS;
        var path = new StringBuilder();
        var dots = new StringBuilder();
        for (int r = 0; r < canvas.size(); r++) {
            var points = canvas.get(r);
            double size = Math.abs(area(points));
            if (sparse && size < dotArea) {
                if (!projected.get(r).hole()) dot(dots, points);
                continue;
            }
            if (size < DOT_AREA) continue;
            var simple = simplify(points);
            if (simple.size() < 3) continue;
            appendRing(path, simple);
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!-- Made with Natural Earth (public domain), 1:10m admin-0 map subunits. "
                + "Natural Earth country outline."
                + (framed.omitted().isEmpty() ? "" : " Outside the frame, not drawn: "
                        + String.join("; ", framed.omitted()) + ".")
                + " -->\n"
                + "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"" + SIZE + "\" height=\"" + SIZE
                + "\" viewBox=\"0 0 " + SIZE + " " + SIZE + "\">\n"
                + (path.isEmpty() ? "" : "<path fill=\"#000\" fill-rule=\"evenodd\" stroke=\"#000\" "
                        + "stroke-width=\"0.6\" stroke-linejoin=\"round\" d=\"" + path + "\"/>\n")
                + (dots.isEmpty() ? "" : "<path fill=\"#000\" d=\"" + dots + "\"/>\n")
                + "</svg>\n";
    }

    /**
     * Polar shapes use an azimuthal projection centred on the pole; everything else an
     * equirectangular one corrected for the shape's middle latitude. A shape that crosses
     * the antimeridian is moved onto one continuous longitude range first.
     */
    public static List<Ring> project(List<Ring> rings) {
        return project(rings, projection(ringPoints(rings)));
    }

    private static List<double[]> ringPoints(List<Ring> rings) {
        return rings.stream().flatMap(ring -> ring.points().stream()).toList();
    }

    private static Projection projection(List<double[]> points) {
        double minLon = 180, maxLon = -180, minLat = 90, maxLat = -90;
        for (double[] p : points) {
            minLon = Math.min(minLon, p[0]); maxLon = Math.max(maxLon, p[0]);
            minLat = Math.min(minLat, p[1]); maxLat = Math.max(maxLat, p[1]);
        }
        boolean wraps = maxLon - minLon > 180;
        boolean south = minLat < -85, north = maxLat > 85;
        double midLat = 0;
        if (!south && !north) {
            double sumLat = 0;
            for (double[] p : points) sumLat += p[1];
            midLat = points.isEmpty() ? 0 : sumLat / points.size();
        }
        return new Projection(wraps, south, north, Math.cos(Math.toRadians(midLat)));
    }

    private record Projection(boolean wraps, boolean south, boolean north, double cos)
            implements UnaryOperator<double[]> {
        @Override public double[] apply(double[] p) {
            double lon = wraps && p[0] < 0 ? p[0] + 360 : p[0];
            if (south || north) {
                double r = south ? 90 + p[1] : 90 - p[1];
                double theta = Math.toRadians(lon);
                return new double[]{r * Math.sin(theta), south ? -r * Math.cos(theta) : r * Math.cos(theta)};
            }
            return new double[]{lon * cos, -p[1]};
        }

        double[] location(double x, double y) {
            if (south || north) {
                double latitude = south ? Math.hypot(x, y) - 90 : 90 - Math.hypot(x, y);
                return new double[]{Math.toDegrees(Math.atan2(x, south ? -y : y)), latitude};
            }
            double longitude = x / cos;
            return new double[]{Math.IEEEremainder(longitude, 360), -y};
        }
    }

    private static List<Ring> project(List<Ring> rings, UnaryOperator<double[]> projection) {
        return rings.stream().map(ring -> new Ring(
                ring.points().stream().map(projection).toList(), ring.hole(), ring.part(), ring.continent())).toList();
    }

    /** A country outline and its surrounding boundaries in the same viewport. */
    public record MapFrame(String viewBox, String outline, List<String> land, List<String> outsideFrame,
                           List<MapViewOperation.Label> labels, FrameGrid grid) { }

    /** One geographic transform for the outlines, raster background and labels in a frame. */
    record FrameGrid(Projection projection, double left, double top, double scale, double height)
            implements UnaryOperator<double[]> {
        @Override public double[] apply(double[] point) { return fromProjected(projection.apply(point)); }

        double[] fromProjected(double[] point) {
            return new double[]{(point[0] - left) * scale, (point[1] - top) * scale};
        }

        double[] location(double x, double y) {
            return projection.location(left + x / scale, top + y / scale);
        }

        int width() { return SIZE; }
    }

    /** A local view in which the source point is centered. */
    public record PointFrame(String viewBox, List<Double> point, List<String> land, FrameGrid grid) { }

    /** River lines and surrounding boundaries in the same viewport. */
    record CourseFrame(String viewBox, String course, List<String> land,
                       UnaryOperator<double[]> toCanvas, double height) {
        CourseArea area(List<Ring> rings) {
            var visible = project(rings, toCanvas).stream().filter(ring -> {
                var box = bounds(ring.points());
                return box[2] >= 0 && box[0] <= SIZE && box[3] >= 0 && box[1] <= height;
            }).toList();
            var outline = mapPath(visible, UnaryOperator.identity(), height, false);
            if (outline.isEmpty()) return null;
            var box = bounds(ringPoints(visible));
            box[0] = Math.max(0, box[0]);
            box[1] = Math.max(0, box[1]);
            box[2] = Math.min(SIZE, box[2]);
            box[3] = Math.min(height, box[3]);
            return new CourseArea(outline, focusViewBox(box));
        }

        CoursePoint point(double longitude, double latitude) {
            var point = toCanvas.apply(new double[]{longitude, latitude});
            double x = point[0], y = point[1];
            if (x < 0 || x > SIZE || y < 0 || y > height) return null;
            return new CoursePoint(List.of(x, y), focusViewBox(new double[]{x, y, x, y}));
        }

        private String focusViewBox(double[] bounds) {
            double ratio = SIZE / height;
            double width = Math.max(128, Math.max(bounds[2] - bounds[0], (bounds[3] - bounds[1]) * ratio) * 1.15);
            double frameWidth = Math.min(width, SIZE);
            double frameHeight = frameWidth / ratio;
            double left = Math.clamp((bounds[0] + bounds[2] - frameWidth) / 2, 0, SIZE - frameWidth);
            double top = Math.clamp((bounds[1] + bounds[3] - frameHeight) / 2, 0, height - frameHeight);
            return number(left) + " " + number(top) + " " + number(frameWidth) + " " + number(frameHeight);
        }
    }

    record CourseArea(String outline, String viewBox) { }

    record CoursePoint(List<Double> point, String viewBox) { }

    static CourseFrame courseMap(Shapes shapes, NaturalEarthRiverCourses.Course course) {
        var projection = projection(course.lines().stream().flatMap(List::stream).toList());
        var lines = course.lines().stream().map(line -> line.stream().map(projection).toList()).toList();
        double[] focus = bounds(lines.stream().flatMap(List::stream).toList());
        double width = focus[2] - focus[0], height = focus[3] - focus[1];
        double canvasHeight = 640;
        double padding = 48;
        double scale = 1 / Math.max(width / (SIZE - 2 * padding), height / (canvasHeight - 2 * padding));
        double centerX = (focus[0] + focus[2]) / 2, centerY = (focus[1] + focus[3]) / 2;
        UnaryOperator<double[]> canvas = p -> new double[]{
                SIZE / 2.0 + (p[0] - centerX) * scale,
                canvasHeight / 2 + (p[1] - centerY) * scale};
        var path = new StringBuilder();
        for (var line : lines) appendPoints(path, line.stream().map(canvas).toList());
        var land = new ArrayList<String>();
        for (var rings : shapes.byCode().values()) {
            String boundary = mapPath(project(rings, projection), canvas, canvasHeight, false);
            if (!boundary.isEmpty()) land.add(boundary);
        }
        return new CourseFrame("0 0 " + SIZE + " " + number(canvasHeight), path.toString(),
                List.copyOf(land), point -> canvas.apply(projection.apply(point)), canvasHeight);
    }

    public static PointFrame pointMap(Shapes shapes, double longitude, double latitude) {
        double height = 640;
        double scale = SIZE / 3.0;
        double longitudeFactor = Math.max(0.25, Math.cos(Math.toRadians(latitude)));
        double halfLongitude = SIZE / 2.0 / (scale * longitudeFactor);
        double halfLatitude = height / 2 / scale;
        boolean wraps = longitude - halfLongitude < -180 || longitude + halfLongitude > 180;
        double centerLongitude = wraps && longitude < 0 ? longitude + 360 : longitude;
        var grid = new FrameGrid(new Projection(wraps, false, false, longitudeFactor),
                (centerLongitude - halfLongitude) * longitudeFactor, -latitude - halfLatitude, scale, height);
        var land = new ArrayList<String>();
        for (var rings : shapes.byCode().values()) {
            var nearby = new ArrayList<Ring>();
            for (var ring : rings) {
                double[] box = bounds(ring.points());
                if (box[3] < latitude - halfLatitude || box[1] > latitude + halfLatitude) continue;
                for (int shift = -360; shift <= 360; shift += 360) {
                    if (box[2] + shift < longitude - halfLongitude
                            || box[0] + shift > longitude + halfLongitude) continue;
                    double offset = centerLongitude - longitude + shift;
                    var points = ring.points().stream().map(p ->
                            grid.fromProjected(new double[]{(p[0] + offset) * longitudeFactor, -p[1]})).toList();
                    nearby.add(new Ring(points, ring.hole(), ring.part(), ring.continent()));
                }
            }
            String boundary = mapPath(nearby, UnaryOperator.identity(), height, false);
            if (!boundary.isEmpty()) land.add(boundary);
        }
        return new PointFrame("0 0 " + SIZE + " " + number(height),
                List.of(SIZE / 2.0, height / 2), List.copyOf(land), grid);
    }

    public static MapFrame countryMap(Shapes shapes, String code) {
        return areaMap(shapes, shapes.countryRings(code), code);
    }

    /** Frames any sourced area over the shared basemap. */
    static MapFrame areaMap(Shapes shapes, List<Ring> outline, String excludedCountry) {
        if (outline.isEmpty()) return null;
        var projection = projection(ringPoints(outline));
        var framed = frame(project(outline, projection));
        double[] focus = bounds(framed.drawn().stream().flatMap(ring -> ring.points().stream()).toList());
        double width = focus[2] - focus[0], height = focus[3] - focus[1];
        double frameWidth = 1.36 * Math.max(width, height * 1.15);
        double frameHeight = 1.36 * Math.max(height, width * 0.55);
        double left = (focus[0] + focus[2] - frameWidth) / 2;
        double top = (focus[1] + focus[3] - frameHeight) / 2;
        double scale = SIZE / frameWidth;
        double canvasHeight = frameHeight * scale;
        var grid = new FrameGrid(projection, left, top, scale, canvasHeight);
        boolean sparse = framed.drawn().stream().filter(ring -> !ring.hole())
                .mapToDouble(ring -> Math.abs(area(ring.points())) * scale * scale)
                .max().orElse(0) < SPARSE_AREA;
        var land = new ArrayList<String>();
        shapes.byCode().forEach((other, rings) -> {
            if (other.equals(excludedCountry)) return;
            String boundary = mapPath(project(rings, projection), grid::fromProjected, canvasHeight, false);
            if (!boundary.isEmpty()) land.add(boundary);
        });
        return new MapFrame("0 0 " + SIZE + " " + number(canvasHeight),
                mapPath(framed.drawn(), grid::fromProjected, canvasHeight, sparse), List.copyOf(land), framed.omitted(),
                labels(shapes, grid, canvasHeight), grid);
    }

    /** The answer's geographic rings in the map frame, including holes. */
    static java.awt.Shape countryArea(Shapes shapes, String code, FrameGrid grid) {
        var area = new java.awt.geom.Path2D.Double(java.awt.geom.Path2D.WIND_EVEN_ODD);
        for (var ring : shapes.countryRings(code)) {
            var points = ring.points();
            if (points.size() < 3) continue;
            var first = grid.apply(points.getFirst());
            area.moveTo(first[0], first[1]);
            for (int i = 1; i < points.size(); i++) {
                var point = grid.apply(points.get(i));
                area.lineTo(point[0], point[1]);
            }
            area.closePath();
        }
        return area;
    }

    static List<String> continents(Shapes shapes, String code) {
        return shapes.countryRings(code).stream().filter(ring -> !ring.hole())
                .map(Ring::continent).filter(CONTINENTS::contains).distinct().sorted().toList();
    }

    static MapFrame continentMap(Shapes shapes, String code, String continent) {
        var selected = shapes.countryRings(code).stream().filter(ring -> continent.equals(ring.continent())).toList();
        if (selected.isEmpty()) return null;

        var continentRings = shapes.byCode().values().stream().flatMap(List::stream)
                .filter(ring -> continent.equals(ring.continent())).toList();
        var projection = projection(ringPoints(continentRings));
        var envelope = bounds(ringPoints(project(continentRings, projection)));
        double width = envelope[2] - envelope[0], height = envelope[3] - envelope[1];
        double margin = Math.max(width, height) * 0.06;
        return wideCountryMap(shapes, code, selected, projection, envelope[0] - margin, envelope[1] - margin,
                width + 2 * margin, height + 2 * margin);
    }

    static MapFrame worldMap(Shapes shapes, String code) {
        var selected = shapes.countryRings(code);
        return selected.isEmpty() ? null : wideCountryMap(shapes, code, selected,
                new Projection(false, false, false, 1), -180, -90, 360, 180);
    }

    private static MapFrame wideCountryMap(Shapes shapes, String code, List<Ring> selected,
            Projection projection, double left, double top, double width, double height) {
        double scale = SIZE / width;
        double canvasHeight = height * scale;
        var canvas = new FrameGrid(projection, left, top, scale, canvasHeight);
        var land = new ArrayList<String>();
        // Keep the basemap continuous, including the rest of a transcontinental country.
        shapes.byCode().values().forEach(rings -> {
            String boundary = mapPath(rings, canvas, canvasHeight, false);
            if (!boundary.isEmpty()) land.add(boundary);
        });
        String outline = mapPath(selected, canvas, canvasHeight, 2.5);
        var outside = shapes.countryRings(code).stream().filter(ring -> !selected.contains(ring))
                .map(Ring::part).distinct().toList();
        return new MapFrame("0 0 " + SIZE + " " + number(canvasHeight), outline, List.copyOf(land), outside,
                labels(shapes, canvas, canvasHeight), canvas);
    }

    private static List<MapViewOperation.Label> labels(Shapes shapes, UnaryOperator<double[]> canvas, double height) {
        var visible = new ArrayList<MapViewOperation.Label>();
        shapes.labels().values().forEach(label -> {
            var point = canvas.apply(new double[]{label.longitude(), label.latitude()});
            if (point[0] >= 0 && point[0] <= SIZE && point[1] >= 0 && point[1] <= height) {
                visible.add(new MapViewOperation.Label(label.name(), point[0], point[1]));
            }
        });
        return List.copyOf(visible);
    }

    private static String mapPath(List<Ring> rings, UnaryOperator<double[]> canvas, double height, boolean sparse) {
        return mapPath(rings, canvas, height, sparse ? DOT_RADIUS : 0);
    }

    private static String mapPath(List<Ring> rings, UnaryOperator<double[]> canvas, double height, double dotRadius) {
        var path = new StringBuilder();
        for (var ring : rings) {
            var points = ring.points().stream().map(canvas).toList();
            double[] box = bounds(points);
            if (box[2] < 0 || box[0] > SIZE || box[3] < 0 || box[1] > height) continue;
            if (dotRadius > 0 && Math.abs(area(points)) < Math.PI * dotRadius * dotRadius) {
                if (!ring.hole() && !points.isEmpty()) dot(path, points, dotRadius);
                continue;
            }
            var simple = simplify(points);
            if (simple.size() < 3) continue;
            appendRing(path, simple);
        }
        return path.toString();
    }

    private static void appendRing(StringBuilder path, List<double[]> points) {
        appendPoints(path, points);
        path.append('Z');
    }

    private static void appendPoints(StringBuilder path, List<double[]> points) {
        for (int i = 0; i < points.size(); i++) {
            double[] point = points.get(i);
            path.append(i == 0 ? 'M' : 'L').append(number(point[0])).append(' ').append(number(point[1]));
        }
    }

    /** The projected rings that are drawn, and the parts left outside the frame. */
    public record Framed(List<Ring> drawn, List<String> omitted) { }

    /**
     * Keeps the polygons that make up the land and those near it. A polygon is its outline
     * ring and the holes that follow it.
     */
    public static Framed frame(List<Ring> projected) {
        var polygons = new ArrayList<List<Ring>>();
        for (var ring : projected) {
            if (!ring.hole() || polygons.isEmpty()) polygons.add(new ArrayList<>());
            polygons.getLast().add(ring);
        }
        double total = 0;
        var areas = new double[polygons.size()];
        for (int i = 0; i < areas.length; i++) {
            areas[i] = Math.abs(area(polygons.get(i).getFirst().points()));
            total += areas[i];
        }
        var bySize = new ArrayList<Integer>();
        for (int i = 0; i < areas.length; i++) bySize.add(i);
        bySize.sort((a, b) -> Double.compare(areas[b], areas[a]));
        double[] core = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        double covered = 0;
        for (int index : bySize) {
            if (covered >= CORE_AREA * total && covered > 0) break;
            covered += areas[index];
            double[] box = bounds(polygons.get(index).getFirst().points());
            core[0] = Math.min(core[0], box[0]); core[1] = Math.min(core[1], box[1]);
            core[2] = Math.max(core[2], box[2]); core[3] = Math.max(core[3], box[3]);
        }
        double reach = NEARBY * Math.max(core[2] - core[0], core[3] - core[1]);
        var drawn = new ArrayList<Ring>();
        var keptParts = new java.util.LinkedHashSet<String>();
        var leftParts = new java.util.LinkedHashSet<String>();
        for (var polygon : polygons) {
            double[] box = bounds(polygon.getFirst().points());
            double x = (box[0] + box[2]) / 2, y = (box[1] + box[3]) / 2;
            boolean near = x >= core[0] - reach && x <= core[2] + reach
                    && y >= core[1] - reach && y <= core[3] + reach;
            String part = polygon.getFirst().part();
            if (near) {
                drawn.addAll(polygon);
                if (part != null) keptParts.add(part);
            } else if (part != null) {
                leftParts.add(part);
            }
        }
        var omitted = leftParts.stream()
                .map(part -> keptParts.contains(part) ? "outlying islands of " + part : part).toList();
        return new Framed(drawn, omitted);
    }

    private static double[] bounds(List<double[]> points) {
        double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] p : points) {
            box[0] = Math.min(box[0], p[0]); box[1] = Math.min(box[1], p[1]);
            box[2] = Math.max(box[2], p[0]); box[3] = Math.max(box[3], p[1]);
        }
        return box;
    }

    private static void dot(StringBuilder path, List<double[]> points) {
        dot(path, points, DOT_RADIUS);
    }

    private static void dot(StringBuilder path, List<double[]> points, double radius) {
        double x = 0, y = 0;
        for (double[] p : points) { x += p[0]; y += p[1]; }
        x /= points.size(); y /= points.size();
        String r = number(radius);
        path.append('M').append(number(x - radius)).append(' ').append(number(y))
                .append('a').append(r).append(' ').append(r).append(" 0 1 0 ").append(number(2 * radius)).append(" 0")
                .append('a').append(r).append(' ').append(r).append(" 0 1 0 ").append(number(-2 * radius)).append(" 0Z");
    }

    static double area(List<double[]> points) {
        double sum = 0;
        for (int i = 0, j = points.size() - 1; i < points.size(); j = i++) {
            sum += points.get(j)[0] * points.get(i)[1] - points.get(i)[0] * points.get(j)[1];
        }
        return sum / 2;
    }

    static List<double[]> simplify(List<double[]> points) {
        if (points.size() < 4) return points;
        var keep = new boolean[points.size()];
        keep[0] = keep[points.size() - 1] = true;
        var stack = new ArrayList<int[]>();
        stack.add(new int[]{0, points.size() - 1});
        while (!stack.isEmpty()) {
            int[] span = stack.removeLast();
            double worst = -1;
            int at = -1;
            for (int i = span[0] + 1; i < span[1]; i++) {
                double d = distance(points.get(i), points.get(span[0]), points.get(span[1]));
                if (d > worst) { worst = d; at = i; }
            }
            if (worst > TOLERANCE) {
                keep[at] = true;
                stack.add(new int[]{span[0], at});
                stack.add(new int[]{at, span[1]});
            }
        }
        var simple = new ArrayList<double[]>();
        for (int i = 0; i < points.size() - 1; i++) {
            if (keep[i]) simple.add(points.get(i));
        }
        return simple;
    }

    private static double distance(double[] p, double[] a, double[] b) {
        double dx = b[0] - a[0], dy = b[1] - a[1];
        double length = dx * dx + dy * dy;
        if (length == 0) return Math.hypot(p[0] - a[0], p[1] - a[1]);
        double t = Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / length));
        return Math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy);
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
