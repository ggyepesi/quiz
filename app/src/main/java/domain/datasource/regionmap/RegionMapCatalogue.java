package domain.datasource.regionmap;

import com.fasterxml.jackson.databind.ObjectMapper;
import objectview.media.MediaValueData;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A map background and keyed, preprojected regions. Both layers share one view box. */
public record RegionMapCatalogue(int width, int height, String background, String sourceUrl, String revision,
        Map<String, Boundary> regions) {
    public static final String IAU_WHOLE_SKY = "IAU whole-sky map";
    private static final Map<String, String> RESOURCES = Map.of(IAU_WHOLE_SKY, "iau-whole-sky.json");

    public record Boundary(String fillPath, String boundaryPath) { }

    public static List<String> names() {
        return RESOURCES.keySet().stream().sorted().toList();
    }

    public static RegionMapCatalogue load(String name) throws IOException {
        String resource = RESOURCES.get(name);
        if (resource == null) throw new IOException("Unknown map catalogue " + name);
        try (var stream = RegionMapCatalogue.class.getResourceAsStream(resource)) {
            if (stream == null) throw new IOException("Missing map catalogue " + name);
            var catalogue = new ObjectMapper().readValue(stream, RegionMapCatalogue.class);
            if (catalogue.regions() == null || catalogue.regions().isEmpty()) {
                throw new IOException("No regions in map catalogue " + name);
            }
            return catalogue;
        }
    }

    public MediaValueData highlight(String code, String label) {
        if (code == null || code.isBlank()) return null;
        Boundary region = regions.get(code.strip().toUpperCase(Locale.ROOT));
        if (region == null) return null;

        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" viewBox="0 0 %d %d">
                %s
                <path d="%s" fill="#78bdf5"/>
                <path d="%s" fill="none" stroke="#1682c7" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/>
                </svg>
                """.formatted(width, height, width, height, background, region.fillPath(), region.boundaryPath());
        return new MediaValueData(label,
                "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8)),
                true);
    }
}
