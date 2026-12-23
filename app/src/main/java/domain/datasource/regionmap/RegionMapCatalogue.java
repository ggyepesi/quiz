package domain.datasource.regionmap;

import dataset.DomainStorage;
import domain.config.GeneratedProjectModelStore;
import domain.runtime.WikidataDynamicObject;
import domain.runtime.WikidataDynamicObjectJsonStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** A map background and keyed, preprojected regions. Both layers share one view box. */
public record RegionMapCatalogue(int width, int height, String background, String sourceUrl, String revision,
        String regionClass, Map<String, Boundary> regions) {
    public static final String IAU_WHOLE_SKY = "IAU whole-sky map";

    public record Boundary(String id, String fillPath, String boundaryPath, String sourceUrl) { }

    public RegionMapCatalogue {
        regions = regions == null ? Map.of() : Map.copyOf(regions);
    }

    /** Loads the ordinary saved domain and keeps its map projection within one consumer. */
    public static final class Loader {
        private final DomainStorage storage;
        private final Map<String, RegionMapCatalogue> loaded = new HashMap<>();

        public Loader(DomainStorage storage) { this.storage = storage; }

        public synchronized RegionMapCatalogue load(String name) throws IOException {
            var cached = loaded.get(name);
            if (cached != null) return cached;
            var catalogue = read(storage, name);
            loaded.put(name, catalogue);
            return catalogue;
        }
    }

    private static RegionMapCatalogue read(DomainStorage storage, String name) throws IOException {
        var model = new GeneratedProjectModelStore().load(storage.modelFileOf(name));
        if (!model.isStaticDatasource()) throw new IOException(name + " is not a static datasource.");
        String regionClass = model.rootClass().className();
        var snapshot = storage.snapshotFileOf(name);
        var records = new WikidataDynamicObjectJsonStore().load(snapshot).stream()
                .filter(object -> regionClass.equals(object.typeName())).toList();
        if (records.isEmpty() || !(records.getFirst().get("background") instanceof WikidataDynamicObject background)) {
            throw new IOException("No regions with a shared background in " + snapshot);
        }
        var regions = new LinkedHashMap<String, Boundary>();
        for (var record : records) {
            String code = key(text(record, "abbreviation"));
            if (record.get("background") != background || !code.equals(key(record.getIdentifier()))) {
                throw new IOException("Invalid region identity or background on " + record.getIdentifier());
            }
            var boundary = new Boundary(record.getIdentifier(), text(record, "fillPath"),
                    text(record, "boundaryPath"), sourceUrl(record));
            if (regions.putIfAbsent(code, boundary) != null) throw new IOException("Duplicate region code " + code);
        }
        return new RegionMapCatalogue(dimension(background, "width"), dimension(background, "height"),
                text(background, "svg"), sourceUrl(background), text(background, "revision"), regionClass, regions);
    }

    private static String text(WikidataDynamicObject record, String field) throws IOException {
        if (record.get(field) instanceof String value && !value.isBlank()) return value;
        throw new IOException(record.getIdentifier() + " has no " + field);
    }

    private static int dimension(WikidataDynamicObject record, String field) throws IOException {
        if (record.get(field) instanceof Number value && value.intValue() > 0) return value.intValue();
        throw new IOException(record.getIdentifier() + " has no positive " + field);
    }

    private static String sourceUrl(WikidataDynamicObject record) throws IOException {
        return record.populationSources().stream().map(source -> source.url()).filter(url -> !url.isBlank())
                .findFirst().orElseThrow(() -> new IOException(record.getIdentifier() + " has no source URL"));
    }

    public Boundary region(String code) {
        if (code == null || code.isBlank()) return null;
        return regions.get(key(code));
    }

    private static String key(String code) { return code.strip().toUpperCase(Locale.ROOT); }

    public String backgroundImage() { return imageUrl(svg(background)); }

    private String svg(String layers) {
        return """
                <svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" viewBox="0 0 %d %d">
                %s
                </svg>
                """.formatted(width, height, width, height, layers);
    }

    private static String imageUrl(String svg) {
        return "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
    }
}
