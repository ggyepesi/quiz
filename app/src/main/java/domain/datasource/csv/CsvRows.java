package domain.datasource.csv;

import java.io.IOException;
import java.io.PushbackReader;
import java.util.ArrayList;
import java.util.List;

/** Quoted CSV rows from a datasource catalogue. */
public final class CsvRows {
    private CsvRows() { }

    /** CSV fields can contain commas, doubled quotes and newlines. */
    public static List<String> read(PushbackReader reader) throws IOException {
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
        if (quoted) throw new IOException("Unclosed quoted field");
        if (result.isEmpty() && field.isEmpty()) return null;
        result.add(field.toString());
        return result;
    }
}
