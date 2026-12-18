package domain.datasource.glottolog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

/** Language and family records from a pinned Glottolog catalogue release. */
final class GlottologCatalogue {
    record Entry(String id, String parent, String name, String level, String iso, boolean bookkeeping,
                 Double latitude, Double longitude) {
        boolean language() { return "language".equals(level); }
        boolean family() { return "family".equals(level); }
        boolean hasLocation() { return latitude != null && longitude != null; }
    }

    private GlottologCatalogue() { }

    static Map<String, Entry> read(InputStream input) throws IOException {
        try (var zip = new ZipInputStream(input)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().equals("languoid.csv")) {
                    return readRows(new PushbackReader(new BufferedReader(
                            new InputStreamReader(zip, StandardCharsets.UTF_8)), 1));
                }
            }
        }
        throw new IOException("Glottolog archive has no languoid.csv");
    }

    private static Map<String, Entry> readRows(PushbackReader reader) throws IOException {
        var header = row(reader);
        var columns = List.of("id", "parent_id", "name", "level", "iso639P3code", "bookkeeping");
        if (header == null || !header.containsAll(columns)) throw new IOException("Incomplete Glottolog catalogue header");
        int[] positions = columns.stream().mapToInt(header::indexOf).toArray();
        int latitude = header.indexOf("latitude");
        int longitude = header.indexOf("longitude");
        var entries = new LinkedHashMap<String, Entry>();
        for (var row = row(reader); row != null; row = row(reader)) {
            if (row.size() != header.size()) throw new IOException("Incomplete Glottolog catalogue row");
            var entry = new Entry(row.get(positions[0]), row.get(positions[1]), row.get(positions[2]),
                    row.get(positions[3]), row.get(positions[4]), "true".equalsIgnoreCase(row.get(positions[5])),
                    coordinate(row, latitude, 90), coordinate(row, longitude, 180));
            if (!entry.id().matches("[a-z0-9]{4}[0-9]{4}") || entry.name().isBlank()
                    || entries.putIfAbsent(entry.id(), entry) != null) {
                throw new IOException("Invalid or repeated Glottocode " + entry.id());
            }
        }
        if (entries.values().stream().noneMatch(entry -> entry.language() && !entry.bookkeeping())) {
            throw new IOException("Glottolog catalogue has no languages");
        }
        return entries;
    }

    private static Double coordinate(List<String> row, int column, int limit) {
        if (column < 0 || row.get(column).isBlank()) return null;
        try {
            double value = Double.parseDouble(row.get(column));
            return Math.abs(value) <= limit ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    /** CSV fields can contain commas, doubled quotes and newlines. */
    private static List<String> row(PushbackReader reader) throws IOException {
        var result = new ArrayList<String>();
        var field = new StringBuilder();
        boolean quoted = false;
        int next;
        while ((next = reader.read()) != -1) {
            if (next == '"') {
                if (!quoted) {
                    quoted = true;
                } else {
                    int following = reader.read();
                    if (following == '"') field.append('"');
                    else {
                        quoted = false;
                        if (following != -1) reader.unread(following);
                    }
                }
            } else if (!quoted && (next == ',' || next == '\n' || next == '\r')) {
                result.add(field.toString());
                field.setLength(0);
                if (next == ',') continue;
                if (next == '\r') {
                    int following = reader.read();
                    if (following != '\n' && following != -1) reader.unread(following);
                }
                return result;
            } else {
                field.append((char) next);
            }
        }
        if (quoted) throw new IOException("Unclosed quoted field in Glottolog catalogue");
        if (result.isEmpty() && field.isEmpty()) return null;
        result.add(field.toString());
        return result;
    }

    static Entry parentFamily(Entry entry, Map<String, Entry> catalogue) throws IOException {
        var seen = new HashSet<String>();
        seen.add(entry.id());
        for (String parent = entry.parent(); !parent.isBlank();) {
            if (!seen.add(parent)) throw new IOException("Cycle in the Glottolog classification at " + parent);
            var record = catalogue.get(parent);
            if (record == null) throw new IOException("Missing Glottolog parent " + parent + " for " + entry.id());
            if (record.family() && !record.bookkeeping()) return record;
            parent = record.parent();
        }
        return null;
    }
}
