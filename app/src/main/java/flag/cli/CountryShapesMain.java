package flag.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.datasource.naturalearth.NaturalEarthOutlines;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Writes the bundled country shapes ({@code shapes/svg/<code>/vector.svg}) that the legacy
 * States domain reads, using the same {@link NaturalEarthOutlines} as the Natural Earth
 * datasource.
 *
 * <pre>
 * curl -LO https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_10m_admin_0_map_subunits.geojson
 * CountryShapesMain ne_10m_admin_0_map_subunits.geojson app/src/main/resources/flag/txt/countrycodes.txt app/src/main/resources/shapes/svg
 * </pre>
 */
public final class CountryShapesMain {
    private CountryShapesMain() { }

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            System.err.println("Usage: CountryShapesMain <map_subunits.geojson> <countrycodes.txt> <output dir>");
            System.exit(2);
        }
        var shapes = NaturalEarthOutlines.shapes(new ObjectMapper().readTree(Path.of(args[0]).toFile()));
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
            Files.writeString(file, NaturalEarthOutlines.svg(rings), StandardCharsets.UTF_8);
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

}
