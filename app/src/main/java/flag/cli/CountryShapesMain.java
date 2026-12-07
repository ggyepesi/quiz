package flag.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Generates the country shapes ({@code shapes/svg/<code>/vector.svg}) from Natural Earth.
 *
 * <p>The shapes used to be a copy of the mapsicon set, whose terms ("mention me, don't
 * resell") are not an open licence (#605). Natural Earth is public domain. Its 1:10m
 * admin-0 map subunits layer separates every territory that has its own ISO 3166-1 code,
 * so one shape is the union of the subunits carrying that code, drawn whole: distant
 * islands that belong to a country stay in its shape.</p>
 *
 * <p>The drawing is framed on the land, not on every speck: the largest parts holding
 * {@link #CORE_AREA} of the area set the frame, widened by {@link #NEARBY} of its larger
 * side so coastal islands stay. A part outside that is not drawn, and the SVG comment names
 * it, so France is not shrunk to a dot by Clipperton Island. An archipelago needs most of
 * its islands to reach that area, so it stays whole.</p>
 *
 * <p>ISO 3166 decides which code a part belongs to. Natural Earth files a few parts under
 * their administering country although ISO gives them a code of their own, and leaves a
 * few others without any code; {@link #ISO_PARTS} assigns those by subunit name. Parts
 * that ISO assigns to no listed code (disputed or unclaimed areas, and codes absent from
 * the list) are drawn nowhere, and the run names every one of them.</p>
 *
 * <pre>
 * curl -LO https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_10m_admin_0_map_subunits.geojson
 * CountryShapesMain ne_10m_admin_0_map_subunits.geojson app/src/main/resources/flag/txt/countrycodes.txt app/src/main/resources/shapes/svg
 * </pre>
 */
public final class CountryShapesMain {
    private CountryShapesMain() { }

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
     *  {@code part} is the Natural Earth subunit it comes from. */
    record Ring(List<double[]> points, boolean hole, String part) { }

    /** The rings of each code, and the subunits that carry no ISO code. */
    record Shapes(Map<String, List<Ring>> byCode, List<String> uncoded) { }

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            System.err.println("Usage: CountryShapesMain <map_subunits.geojson> <countrycodes.txt> <output dir>");
            System.exit(2);
        }
        var shapes = shapes(new ObjectMapper().readTree(Path.of(args[0]).toFile()));
        var codes = codes(Path.of(args[1]));
        var missing = new ArrayList<String>();
        int written = 0;
        for (String code : codes) {
            var rings = shapes.byCode().get(code);
            if (rings == null) {
                missing.add(code);
                continue;
            }
            Path file = Path.of(args[2], code, "vector.svg");
            Files.createDirectories(file.getParent());
            Files.writeString(file, svg(rings), StandardCharsets.UTF_8);
            written++;
        }
        System.out.println("Wrote " + written + " shapes to " + args[2]);
        if (!missing.isEmpty()) System.out.println("No Natural Earth shape for " + missing);
        var unlisted = shapes.byCode().keySet().stream().filter(code -> !codes.contains(code)).toList();
        if (!unlisted.isEmpty()) System.out.println("Not drawn, code not in the list: " + unlisted);
        if (!shapes.uncoded().isEmpty()) System.out.println("Not drawn, no ISO code: " + shapes.uncoded());
    }

    static List<String> codes(Path countryCodes) throws IOException {
        var codes = new ArrayList<String>();
        for (String line : Files.readAllLines(countryCodes, StandardCharsets.UTF_8)) {
            int comma = line.indexOf(',');
            if (comma > 0) codes.add(line.substring(0, comma).strip().toLowerCase(Locale.ROOT));
        }
        return codes;
    }

    /** Every subunit's rings, grouped by the ISO code it belongs to. */
    static Shapes shapes(JsonNode collection) {
        var shapes = new TreeMap<String, List<Ring>>();
        var uncoded = new ArrayList<String>();
        for (JsonNode feature : collection.path("features")) {
            String code = code(feature.path("properties"));
            if (code.isEmpty()) {
                uncoded.add(feature.path("properties").path("SUBUNIT").asText());
                continue;
            }
            var rings = shapes.computeIfAbsent(code, ignored -> new ArrayList<>());
            String part = feature.path("properties").path("SUBUNIT").asText();
            JsonNode geometry = feature.path("geometry");
            switch (geometry.path("type").asText()) {
                case "Polygon" -> addPolygon(rings, geometry.path("coordinates"), part);
                case "MultiPolygon" -> geometry.path("coordinates")
                        .forEach(polygon -> addPolygon(rings, polygon, part));
                default -> { }
            }
        }
        return new Shapes(shapes, List.copyOf(uncoded));
    }

    static String code(JsonNode properties) {
        String part = ISO_PARTS.get(properties.path("SUBUNIT").asText());
        if (part != null) return part;
        for (String field : List.of("ISO_A2_EH", "ISO_A2")) {
            String value = properties.path(field).asText("");
            if (value.length() == 2 && Character.isLetter(value.charAt(0))) return value.toLowerCase(Locale.ROOT);
        }
        return "";
    }

    private static void addPolygon(List<Ring> rings, JsonNode polygon, String part) {
        boolean outline = true;
        for (JsonNode ring : polygon) {
            var points = new ArrayList<double[]>();
            ring.forEach(point -> points.add(new double[]{point.get(0).asDouble(), point.get(1).asDouble()}));
            rings.add(new Ring(points, !outline, part));
            outline = false;
        }
    }

    /** The shape projected onto a square canvas, with its aspect ratio kept. */
    static String svg(List<Ring> rings) {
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
            for (int i = 0; i < simple.size(); i++) {
                path.append(i == 0 ? 'M' : 'L').append(number(simple.get(i)[0])).append(' ')
                        .append(number(simple.get(i)[1]));
            }
            path.append('Z');
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!-- Made with Natural Earth (public domain), 1:10m admin-0 map subunits. "
                + "Generated by flag.cli.CountryShapesMain."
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
    static List<Ring> project(List<Ring> rings) {
        double minLon = 180, maxLon = -180, minLat = 90, maxLat = -90;
        for (var ring : rings) {
            for (double[] p : ring.points()) {
                minLon = Math.min(minLon, p[0]); maxLon = Math.max(maxLon, p[0]);
                minLat = Math.min(minLat, p[1]); maxLat = Math.max(maxLat, p[1]);
            }
        }
        boolean wraps = maxLon - minLon > 180;
        boolean south = minLat < -85, north = maxLat > 85;
        double midLat = 0;
        if (!south && !north) {
            double sumLat = 0;
            int count = 0;
            for (var ring : rings) {
                for (double[] p : ring.points()) { sumLat += p[1]; count++; }
            }
            midLat = count == 0 ? 0 : sumLat / count;
        }
        double cos = Math.cos(Math.toRadians(midLat));
        var projected = new ArrayList<Ring>();
        for (var ring : rings) {
            var points = new ArrayList<double[]>();
            for (double[] p : ring.points()) {
                double lon = wraps && p[0] < 0 ? p[0] + 360 : p[0];
                if (south || north) {
                    double r = 90 - Math.abs(p[1]);
                    double theta = Math.toRadians(lon);
                    points.add(new double[]{r * Math.sin(theta), south ? -r * Math.cos(theta) : r * Math.cos(theta)});
                } else {
                    points.add(new double[]{lon * cos, -p[1]});
                }
            }
            projected.add(new Ring(points, ring.hole(), ring.part()));
        }
        return projected;
    }

    /** The projected rings that are drawn, and the parts left outside the frame. */
    record Framed(List<Ring> drawn, List<String> omitted) { }

    /**
     * Keeps the polygons that make up the land and those near it. A polygon is its outline
     * ring and the holes that follow it.
     */
    static Framed frame(List<Ring> projected) {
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
        double x = 0, y = 0;
        for (double[] p : points) { x += p[0]; y += p[1]; }
        x /= points.size(); y /= points.size();
        String r = number(DOT_RADIUS);
        path.append('M').append(number(x - DOT_RADIUS)).append(' ').append(number(y))
                .append('a').append(r).append(' ').append(r).append(" 0 1 0 ").append(number(2 * DOT_RADIUS)).append(" 0")
                .append('a').append(r).append(' ').append(r).append(" 0 1 0 ").append(number(-2 * DOT_RADIUS)).append(" 0Z");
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
