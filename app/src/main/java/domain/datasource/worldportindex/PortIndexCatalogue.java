package domain.datasource.worldportindex;

import domain.datasource.csv.CsvRows;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipInputStream;

/** Source rows from NGA's archived World Port Index export. */
final class PortIndexCatalogue {
    record Port(String number, String name, String size, String use) {
        String caption() { return name + " (WPI " + number + ")"; }
    }

    private PortIndexCatalogue() { }

    static List<Port> read(InputStream input) throws IOException {
        try (var zip = new ZipInputStream(input)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals("UpdatedPub150.csv")) {
                    return readRows(new PushbackReader(new BufferedReader(
                            new InputStreamReader(zip, StandardCharsets.UTF_8)), 1));
                }
            }
        }
        throw new IOException("World Port Index archive has no UpdatedPub150.csv");
    }

    private static List<Port> readRows(PushbackReader reader) throws IOException {
        var header = CsvRows.read(reader);
        var columns = List.of("World Port Index Number", "Main Port Name", "Harbor Size", "Harbor Use");
        if (header != null && !header.isEmpty()) {
            header.set(0, header.getFirst().replace("\uFEFF", ""));
        }
        if (header == null || !header.containsAll(columns)) {
            throw new IOException("Incomplete World Port Index header");
        }
        int[] positions = columns.stream().mapToInt(header::indexOf).toArray();
        var ports = new ArrayList<Port>();
        for (var row = CsvRows.read(reader); row != null; row = CsvRows.read(reader)) {
            if (row.size() != header.size()) throw new IOException("Incomplete World Port Index row");
            // NGA's CSV exports identifiers as either integers or decimals ending in .0.
            String number = row.get(positions[0]).strip().replaceFirst("\\.0+$", "");
            String name = row.get(positions[1]).strip();
            if (!number.matches("[1-9][0-9]*") || name.isEmpty()) {
                throw new IOException("Invalid World Port Index row for " + name + " (" + number + ")");
            }
            ports.add(new Port(number, name, row.get(positions[2]).strip(), row.get(positions[3]).strip()));
        }
        if (ports.isEmpty()) throw new IOException("World Port Index archive has no ports");
        return List.copyOf(ports);
    }
}
