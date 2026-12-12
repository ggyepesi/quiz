package domain.curation;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads existing generated corrections from a {@code <name>.autofix.json}
 * sidecar beside a snapshot. The saved corrections apply alongside
 * {@link ManualCuration}.
 */
public final class CorrectionsSidecar {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private CorrectionsSidecar() { }

    /** The sidecar file {@code <snapshot-base><suffix>} (e.g. {@code .autofix.json}). */
    public static File beside(File snapshot, String suffix) {
        String base = snapshot.getName()
                .replaceFirst("\\.snapshot\\.json$", "")
                .replaceFirst("\\.json$", "");
        return new File(snapshot.getParentFile(), base + suffix);
    }

    private static List<Correction> load(File file) {
        try {
            return read(file);
        } catch (IOException ignored) {
            // A missing/unreadable sidecar is simply no overlay for domain readers.
            return List.of();
        }
    }

    private static List<Correction> read(File file) throws IOException {
        if (file == null || !file.exists()) return List.of();
        List<Correction> out = new ArrayList<>();
        Doc doc = MAPPER.readValue(file, Doc.class);
        if (doc.corrections != null) {
            for (Entry e : doc.corrections) {
                out.add(new Correction(e.type, e.qid, e.field, e.value, e.origin, e.valueKind,
                        null, null, e.referenceType));
            }
        }
        return out;
    }

    /** A {@link CorrectionSource} view of a sidecar file. */
    public static CorrectionSource source(File file) {
        List<Correction> loaded = load(file);
        return () -> loaded;
    }

    static final class Doc {
        public List<Entry> corrections = new ArrayList<>();
    }

    static final class Entry {
        public String type;
        public String qid;
        public String field;
        public Object value;
        public String origin;
        public String valueKind;
        public String referenceType;
    }
}
