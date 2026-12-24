package domain.datasource.naturalearth;

import domain.datasource.api.MapViewOperation;
import objectview.utils.UrlOpener;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;

/** Projects the public-domain Natural Earth relief raster into the same frame as the outlines. */
final class NaturalEarthRelief {
    static final String PAGE = "https://www.naturalearthdata.com/downloads/10m-raster-data/10m-shaded-relief/";
    private static final String URL = "https://naturalearth.s3.amazonaws.com/10m_raster/SR_LR.zip";
    static final String FILE = "SR_LR-v3.2.0.zip";
    private static final int RENDER_WIDTH = 768;
    private final Path cache;
    private SoftReference<Raster> loaded = new SoftReference<>(null);
    private final Map<NaturalEarthOutlines.FrameGrid, SoftReference<MapViewOperation.Background>> frames = new HashMap<>();

    NaturalEarthRelief(Path cache) { this.cache = cache; }

    synchronized MapViewOperation.Background background(NaturalEarthOutlines.FrameGrid grid) throws IOException {
        var saved = frames.get(grid);
        var background = saved == null ? null : saved.get();
        if (background != null) return background;
        frames.values().removeIf(reference -> reference.get() == null);
        background = render(grid, raster());
        frames.put(grid, new SoftReference<>(background));
        return background;
    }

    private static MapViewOperation.Background render(NaturalEarthOutlines.FrameGrid grid, Raster source) throws IOException {
        int height = Math.max(1, (int) Math.round(RENDER_WIDTH * grid.height() / grid.width()));
        var image = new BufferedImage(RENDER_WIDTH, height, BufferedImage.TYPE_BYTE_GRAY);
        var pixels = image.getRaster();
        var original = source.image().getRaster();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < RENDER_WIDTH; x++) {
                var location = grid.location((x + 0.5) * grid.width() / RENDER_WIDTH,
                        (y + 0.5) * grid.height() / height);
                int column = (int) Math.round((location[0] - source.longitude()) / source.dx());
                int row = (int) Math.round((location[1] - source.latitude()) / source.dy());
                int gray = row < 0 || row >= original.getHeight() ? 225
                        : original.getSample(Math.clamp(column, 0, original.getWidth() - 1), row, 0);
                pixels.setSample(x, y, 0, gray);
            }
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return new MapViewOperation.Background("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray()),
                grid.width(), (int) Math.round(grid.height()), true);
    }

    private Raster raster() throws IOException {
        var raster = loaded.get();
        if (raster == null) {
            raster = Files.isRegularFile(cache) ? read(cache) : download();
            loaded = new SoftReference<>(raster);
        }
        return raster;
    }

    private Raster download() throws IOException {
        Files.createDirectories(cache.getParent());
        var partial = Files.createTempFile(cache.getParent(), FILE + ".", ".part");
        try {
            try (var stream = UrlOpener.open(URL)) {
                Files.copy(stream, partial, StandardCopyOption.REPLACE_EXISTING);
            }
            var raster = read(partial);
            Files.move(partial, cache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return raster;
        } catch (Exception failure) {
            throw new IOException("Could not load Natural Earth shaded relief: " + failure.getMessage(), failure);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static Raster read(Path path) throws IOException {
        try (var zip = new ZipFile(path.toFile())) {
            var imageEntry = zip.getEntry("SR_LR.tif");
            var gridEntry = zip.getEntry("SR_LR.tfw");
            if (imageEntry == null || gridEntry == null) throw new IOException("Natural Earth relief is missing its image or world file.");
            try (var imageStream = zip.getInputStream(imageEntry); var gridStream = zip.getInputStream(gridEntry)) {
                var grid = new String(gridStream.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII).strip().split("\\s+");
                if (grid.length != 6 || Double.parseDouble(grid[1]) != 0 || Double.parseDouble(grid[2]) != 0) {
                    throw new IOException("Natural Earth relief has an unsupported world file.");
                }
                var image = ImageIO.read(imageStream);
                double dx = Double.parseDouble(grid[0]), dy = Double.parseDouble(grid[3]);
                if (image == null || !(dx > 0) || !(dy < 0)) throw new IOException("Natural Earth relief could not be decoded.");
                return new Raster(image, dx, dy, Double.parseDouble(grid[4]), Double.parseDouble(grid[5]));
            }
        } catch (NumberFormatException failure) {
            throw new IOException("Natural Earth relief has an invalid world file.", failure);
        }
    }

    private record Raster(BufferedImage image, double dx, double dy, double longitude, double latitude) { }
}
