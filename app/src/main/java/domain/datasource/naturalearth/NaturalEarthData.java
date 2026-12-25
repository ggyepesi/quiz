package domain.datasource.naturalearth;

import com.fasterxml.jackson.databind.ObjectMapper;
import dataset.DomainStorage;
import objectview.utils.UrlOpener;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * The Natural Earth map subunits one run reads: downloaded once per release into a cache
 * beside the domain data, then read from disk. The release is pinned, so the same model
 * draws the same outlines.
 */
public class NaturalEarthData {
    public static final String VERSION = "v5.1.2";
    static final String FILE = "ne_10m_admin_0_map_subunits.geojson";
    public static final String URL = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/"
            + VERSION + "/geojson/" + FILE;
    /** Where an outline's source is described for a reader. */
    public static final String PAGE = "https://www.naturalearthdata.com/downloads/10m-cultural-vectors/";

    private final Path cache;
    private final NaturalEarthRasters rasters;
    private final NaturalEarthOverlays overlays;
    private NaturalEarthOutlines.Shapes shapes;

    public NaturalEarthData(Path cacheDirectory) {
        this.cache = cacheDirectory.resolve(VERSION).resolve(FILE);
        this.rasters = new NaturalEarthRasters(cacheDirectory);
        this.overlays = new NaturalEarthOverlays(cache.getParent());
    }

    /** The cache under the default domain data directory. */
    public static NaturalEarthData standard() {
        return in(DomainStorage.inDefaultLocation());
    }

    /** The map cache beside a project's registry. */
    public static NaturalEarthData in(DomainStorage storage) {
        return new NaturalEarthData(storage.registryFile().toPath().toAbsolutePath()
                .resolveSibling(".natural-earth-cache"));
    }

    public Path cacheFile() { return cache; }

    NaturalEarthRasters rasters() { return rasters; }
    NaturalEarthOverlays overlays() { return overlays; }

    /** Opens the existing cache for a read-only map, without downloading or repairing it. */
    public synchronized Optional<NaturalEarthOutlines.Shapes> cachedShapes() throws IOException {
        if (shapes == null && Files.isRegularFile(cache)) shapes = read(cache);
        return Optional.ofNullable(shapes);
    }

    /** Every outline, by lower-case ISO code, downloading the release first if it is not cached. */
    public synchronized NaturalEarthOutlines.Shapes shapes() throws IOException {
        try {
            var cached = cachedShapes();
            if (cached.isPresent()) return cached.get();
        } catch (IOException invalidCache) {
            // Older runs could publish an incomplete file. Replace it with a validated copy.
            try {
                shapes = download();
                return shapes;
            } catch (IOException failure) {
                failure.addSuppressed(invalidCache);
                throw failure;
            }
        }
        shapes = download();
        return shapes;
    }

    /** Whether reading the outlines will download the release first. */
    public boolean downloads() { return !Files.isRegularFile(cache); }

    protected InputStream open() throws Exception {
        return UrlOpener.open(URL);
    }

    private NaturalEarthOutlines.Shapes download() throws IOException {
        Files.createDirectories(cache.getParent());
        Path partial = Files.createTempFile(cache.getParent(), FILE + ".", ".part");
        try {
            try (InputStream in = open()) {
                Files.copy(in, partial, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new IOException("Natural Earth download failed: " + failure.getMessage(), failure);
            }
            var downloaded = read(partial);
            Files.move(partial, cache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return downloaded;
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static NaturalEarthOutlines.Shapes read(Path path) throws IOException {
        var document = new ObjectMapper().readTree(path.toFile());
        if (document == null || !"FeatureCollection".equals(document.path("type").asText())
                || !document.path("features").isArray()) {
            throw new IOException("Natural Earth returned an invalid GeoJSON feature collection.");
        }
        var outlines = NaturalEarthOutlines.shapes(document);
        if (outlines.byCode().values().stream().allMatch(java.util.List::isEmpty)) {
            throw new IOException("Natural Earth returned no country outlines.");
        }
        return outlines;
    }
}
