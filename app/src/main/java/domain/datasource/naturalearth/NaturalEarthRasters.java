package domain.datasource.naturalearth;

import domain.datasource.api.MapViewOperation;
import objectview.utils.UrlOpener;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipFile;

/** Projects georeferenced Natural Earth rasters into the same frame as the outlines. */
final class NaturalEarthRasters {
    private static final String DOWNLOADS = "https://naturalearth.s3.amazonaws.com/";
    private static final int RENDER_WIDTH = 768;
    private static final int DECODE_SIZE = RENDER_WIDTH * 3;
    private final Path cache;
    private final Map<Frame, SoftReference<MapViewOperation.Background>> frames = new HashMap<>();

    NaturalEarthRasters(Path cache) { this.cache = cache; }

    static List<RasterLayer> catalogue() { return Catalogue.LAYERS; }

    static RasterLayer layer(String id) {
        return catalogue().stream().filter(layer -> layer.choice().id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choose a supported Natural Earth background."));
    }

    synchronized MapViewOperation.Background background(NaturalEarthOutlines.FrameGrid grid, RasterLayer layer) throws IOException {
        var key = new Frame(layer, grid);
        var saved = frames.get(key);
        var background = saved == null ? null : saved.get();
        if (background != null) return background;
        frames.values().removeIf(reference -> reference.get() == null);
        var archive = cache.resolve(layer.cacheFile());
        background = Files.isRegularFile(archive) ? render(grid, archive) : download(grid, layer, archive);
        frames.put(key, new SoftReference<>(background));
        return background;
    }

    private MapViewOperation.Background download(NaturalEarthOutlines.FrameGrid grid, RasterLayer layer, Path archive)
            throws IOException {
        Files.createDirectories(cache);
        var partial = Files.createTempFile(cache, layer.cacheFile() + ".", ".part");
        try {
            try (var stream = UrlOpener.open(DOWNLOADS + layer.path())) {
                Files.copy(stream, partial, StandardCopyOption.REPLACE_EXISTING);
            }
            var background = render(grid, partial);
            Files.move(partial, archive, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return background;
        } catch (Exception failure) {
            throw new IOException("Could not load Natural Earth background " + layer.choice().label(), failure);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static MapViewOperation.Background render(NaturalEarthOutlines.FrameGrid grid, Path archive) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            var images = zip.stream().filter(entry -> !entry.isDirectory() && !entry.getName().startsWith("__MACOSX/"))
                    .filter(entry -> entry.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".tif")).toList();
            for (var entry : images) {
                String name = entry.getName();
                var worldFile = zip.getEntry(name.substring(0, name.length() - 4) + ".tfw");
                if (worldFile == null) continue;
                try (var imageStream = ImageIO.createImageInputStream(zip.getInputStream(entry));
                     var worldStream = zip.getInputStream(worldFile)) {
                    var readers = ImageIO.getImageReaders(imageStream);
                    if (!readers.hasNext()) throw new IOException("Could not decode the Natural Earth TIFF.");
                    var reader = readers.next();
                    try {
                        reader.setInput(imageStream, true, true);
                        var world = WorldFile.read(new String(worldStream.readAllBytes(), StandardCharsets.US_ASCII));
                        return render(grid, reader, world);
                    } finally {
                        reader.dispose();
                    }
                }
            }
            throw new IOException("Natural Earth background is missing its TIFF or world file.");
        }
    }

    private static MapViewOperation.Background render(NaturalEarthOutlines.FrameGrid grid, ImageReader reader, WorldFile world)
            throws IOException {
        int height = Math.max(1, (int) Math.round(RENDER_WIDTH * grid.height() / grid.width()));
        int sourceWidth = reader.getWidth(0), sourceHeight = reader.getHeight(0);
        // Keep the sampled raster coordinates so the TIFF can decode only the part this map uses.
        var columns = new int[RENDER_WIDTH * height];
        var rows = new int[columns.length];
        int left = sourceWidth, top = sourceHeight, right = -1, bottom = -1;
        for (int y = 0, index = 0; y < height; y++) {
            for (int x = 0; x < RENDER_WIDTH; x++, index++) {
                var location = grid.location((x + 0.5) * grid.width() / RENDER_WIDTH,
                        (y + 0.5) * grid.height() / height);
                int column = world.column(location[0]);
                int row = world.row(location[1]);
                if (column < 0 || column >= sourceWidth || row < 0 || row >= sourceHeight) {
                    columns[index] = -1;
                    continue;
                }
                columns[index] = column;
                rows[index] = row;
                left = Math.min(left, column);
                right = Math.max(right, column);
                top = Math.min(top, row);
                bottom = Math.max(bottom, row);
            }
        }
        if (right < left) throw new IOException("The Natural Earth background has no coverage in this map frame.");
        var region = new Rectangle(left, top, right - left + 1, bottom - top + 1);
        int stride = Math.max(1, Math.max(region.width, region.height) / DECODE_SIZE);
        var options = reader.getDefaultReadParam();
        options.setSourceRegion(region);
        options.setSourceSubsampling(stride, stride, 0, 0);
        var source = reader.read(0, options);
        var pixels = new int[columns.length];
        for (int i = 0; i < columns.length; i++) {
            pixels[i] = columns[i] < 0 ? 0xFFE1E1E1 : source.getRGB((columns[i] - left) / stride, (rows[i] - top) / stride);
        }
        var image = new BufferedImage(RENDER_WIDTH, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, RENDER_WIDTH, height, pixels, 0, RENDER_WIDTH);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return new MapViewOperation.Background("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray()),
                grid.width(), (int) Math.round(grid.height()), true);
    }

    record RasterLayer(MapViewOperation.BackgroundChoice choice, String path, String sourceUrl) {
        String cacheFile() {
            if ("shaded-relief".equals(choice.id())) return "SR_LR-v3.2.0.zip";
            return path.replace('/', '-');
        }
    }

    private record Frame(RasterLayer layer, NaturalEarthOutlines.FrameGrid grid) { }

    private record WorldFile(double dx, double dy, double longitude, double latitude) {
        static WorldFile read(String text) throws IOException {
            var grid = text.strip().split("\\s+");
            try {
                if (grid.length == 6 && Double.parseDouble(grid[1]) == 0 && Double.parseDouble(grid[2]) == 0) {
                    double dx = Double.parseDouble(grid[0]), dy = Double.parseDouble(grid[3]);
                    if (dx > 0 && dy < 0) return new WorldFile(dx, dy, Double.parseDouble(grid[4]), Double.parseDouble(grid[5]));
                }
            } catch (NumberFormatException failure) {
                throw new IOException("Natural Earth background has an invalid world file.", failure);
            }
            throw new IOException("Natural Earth background has an unsupported world file.");
        }

        int column(double x) { return (int) Math.round((x - longitude) / dx); }
        int row(double y) { return (int) Math.round((y - latitude) / dy); }
    }

    private static final class Catalogue {
        private static final List<RasterLayer> LAYERS = read();

        private static List<RasterLayer> read() {
            var input = Objects.requireNonNull(NaturalEarthRasters.class.getResourceAsStream("raster-catalogue.tsv"));
            try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                var layers = new ArrayList<RasterLayer>();
                for (String line; (line = reader.readLine()) != null; ) {
                    if (line.isBlank() || line.startsWith("#")) continue;
                    var row = line.split("\\t", 4);
                    layers.add(new RasterLayer(new MapViewOperation.BackgroundChoice(row[0], row[1]), row[2], row[3]));
                }
                return List.copyOf(layers);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not read the Natural Earth raster catalogue.", failure);
            }
        }
    }
}
