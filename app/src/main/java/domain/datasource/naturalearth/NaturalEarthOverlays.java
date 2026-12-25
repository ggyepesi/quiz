package domain.datasource.naturalearth;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.api.MapViewOperation.Background;
import domain.datasource.api.MapViewOperation.Overlay;
import domain.datasource.api.MapViewOperation.OverlayChoice;
import domain.datasource.api.MapViewOperation.Source;
import objectview.utils.UrlOpener;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/** Projects the selected release dataset into the loaded map's coordinate frame. */
final class NaturalEarthOverlays {
    private static final String RELEASE = "https://github.com/nvkelso/natural-earth-vector/blob/"
            + NaturalEarthData.VERSION + "/geojson/";
    private static final String DATA = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/"
            + NaturalEarthData.VERSION + "/geojson/";
    private static final Color STROKE = new Color(93, 53, 126, 212);
    private static final Color FILL = new Color(158, 109, 178, 80);

    private final Path cache;

    NaturalEarthOverlays(Path cache) { this.cache = cache; }

    static List<OverlayChoice> catalogue() { return Catalogue.CHOICES; }

    Overlay render(String choiceId, NaturalEarthOutlines.FrameGrid grid) throws IOException {
        var choice = catalogue().stream().filter(entry -> entry.id().equals(choiceId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choose a Natural Earth overlay from the catalogue."));
        var path = cache.resolve(choice.id());
        var drawing = Files.isRegularFile(path) ? draw(path, grid) : download(choice.id(), grid, path);
        return new Overlay(drawing, new Source(choice.toString(), choice.sourceUrl(), null));
    }

    private synchronized Background download(String name, NaturalEarthOutlines.FrameGrid grid, Path target)
            throws IOException {
        if (Files.isRegularFile(target)) return draw(target, grid);
        Files.createDirectories(cache);
        var partial = Files.createTempFile(cache, name + ".", ".part");
        try {
            try (var stream = UrlOpener.open(DATA + name)) {
                Files.copy(stream, partial, StandardCopyOption.REPLACE_EXISTING);
            }
            var drawing = draw(partial, grid);
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
            return drawing;
        } catch (Exception failure) {
            throw new IOException("Could not load Natural Earth overlay " + name, failure);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static Background draw(Path path, NaturalEarthOutlines.FrameGrid grid) throws IOException {
        int height = Math.max(1, (int) Math.round(grid.height()));
        var image = new BufferedImage(grid.width(), height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
            graphics.setStroke(new BasicStroke(1.25f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            var mapper = new ObjectMapper();
            try (var parser = mapper.createParser(path.toFile())) {
                if (parser.nextToken() != JsonToken.START_OBJECT) throw new IOException("Invalid GeoJSON overlay.");
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String field = parser.currentName();
                    var token = parser.nextToken();
                    if ("features".equals(field) && token == JsonToken.START_ARRAY) {
                        while (parser.nextToken() == JsonToken.START_OBJECT) {
                            JsonNode feature = mapper.readTree(parser);
                            paint(graphics, feature.path("geometry"), grid);
                        }
                        if (!parser.hasToken(JsonToken.END_ARRAY)) throw new IOException("Invalid GeoJSON feature array.");
                        var pixels = (DataBufferInt) image.getRaster().getDataBuffer();
                        if (Arrays.stream(pixels.getData()).noneMatch(color -> color != 0)) return null;
                        var png = new ByteArrayOutputStream();
                        ImageIO.write(image, "png", png);
                        return new Background("data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray()),
                                grid.width(), height);
                    }
                    parser.skipChildren();
                }
                throw new IOException("The Natural Earth overlay has no GeoJSON features array.");
            }
        } finally {
            graphics.dispose();
        }
    }

    private static void paint(Graphics2D graphics, JsonNode geometry, NaturalEarthOutlines.FrameGrid grid) {
        var coordinates = geometry.path("coordinates");
        switch (geometry.path("type").asText()) {
            case "Point" -> point(graphics, coordinates, grid);
            case "MultiPoint" -> coordinates.forEach(point -> point(graphics, point, grid));
            case "LineString" -> line(graphics, coordinates, grid);
            case "MultiLineString" -> coordinates.forEach(line -> line(graphics, line, grid));
            case "Polygon" -> polygon(graphics, coordinates, grid);
            case "MultiPolygon" -> coordinates.forEach(polygon -> polygon(graphics, polygon, grid));
            case "GeometryCollection" -> geometry.path("geometries").forEach(child -> paint(graphics, child, grid));
            default -> { }
        }
    }

    private static void point(Graphics2D graphics, JsonNode coordinates, NaturalEarthOutlines.FrameGrid grid) {
        if (coordinates.size() < 2) return;
        var location = location(coordinates, grid);
        graphics.setColor(STROKE);
        graphics.fill(new Ellipse2D.Double(location[0] - 2, location[1] - 2, 4, 4));
    }

    private static void line(Graphics2D graphics, JsonNode coordinates, NaturalEarthOutlines.FrameGrid grid) {
        var path = new Path2D.Double();
        append(path, coordinates, grid);
        graphics.setColor(STROKE);
        graphics.draw(path);
    }

    private static void polygon(Graphics2D graphics, JsonNode rings, NaturalEarthOutlines.FrameGrid grid) {
        var path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (var ring : rings) {
            if (ring.isEmpty()) continue;
            append(path, ring, grid);
            path.closePath();
        }
        graphics.setColor(FILL);
        graphics.fill(path);
        graphics.setColor(STROKE);
        graphics.draw(path);
    }

    private static void append(Path2D path, JsonNode coordinates, NaturalEarthOutlines.FrameGrid grid) {
        boolean first = true;
        for (var coordinate : coordinates) {
            var location = location(coordinate, grid);
            if (first) path.moveTo(location[0], location[1]);
            else path.lineTo(location[0], location[1]);
            first = false;
        }
    }

    private static double[] location(JsonNode coordinate, NaturalEarthOutlines.FrameGrid grid) {
        return grid.apply(new double[]{coordinate.path(0).asDouble(), coordinate.path(1).asDouble()});
    }

    private static final class Catalogue {
        private static final List<OverlayChoice> CHOICES = read();

        private static List<OverlayChoice> read() {
            var input = Objects.requireNonNull(NaturalEarthOverlays.class.getResourceAsStream("vector-catalogue.tsv"));
            try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                var choices = new ArrayList<OverlayChoice>();
                for (String line; (line = reader.readLine()) != null; ) {
                    if (line.isBlank() || line.startsWith("#")) continue;
                    var row = line.split("\\t", 2);
                    String id = row[0];
                    String scale = "1:" + id.split("_")[1];
                    choices.add(new OverlayChoice(id, row[1], scale, RELEASE + id));
                }
                return List.copyOf(choices);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not read the Natural Earth overlay catalogue.", failure);
            }
        }
    }
}
