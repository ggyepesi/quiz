package domain.curation.cli;

import domain.curation.Correction;
import domain.curation.CorrectionPolicy;
import domain.curation.CorrectionsSidecar;
import wikidata.WikidataIds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** Installs a local QID-to-SVG list as ordinary fill-if-empty media corrections. */
public final class LocalMediaFallbackMain {
    private static final String ORIGIN = "local-media-fallback";

    private LocalMediaFallbackMain() { }

    public static void main(String[] args) throws IOException {
        if (args.length != 5) {
            throw new IllegalArgumentException("Usage: LocalMediaFallbackMain snapshot.json class field qid-to-svg.tsv svg-directory");
        }
        install(Path.of(args[0]), args[1], args[2], Path.of(args[3]), Path.of(args[4]));
    }

    private static void install(Path snapshot, String type, String field, Path manifest, Path directory)
            throws IOException {
        Path saved = snapshot.toAbsolutePath().normalize();
        if (!Files.isRegularFile(saved)) throw new IOException("No saved snapshot at " + saved);
        var fallback = readManifest(type, field, manifest, directory);
        Path sidecar = CorrectionsSidecar.beside(saved.toFile(), ".autofix.json").toPath();
        var corrections = new ArrayList<>(CorrectionsSidecar.read(sidecar.toFile()));
        corrections.removeIf(entry -> ORIGIN.equals(entry.origin())
                && type.equals(entry.type()) && field.equals(entry.field()));
        corrections.addAll(fallback);

        Path temporary = Files.createTempFile(sidecar.getParent(), ".local-media-", ".json");
        try {
            CorrectionsSidecar.save(temporary.toFile(), corrections);
            Files.move(temporary, sidecar, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        System.out.println("Installed " + fallback.size() + " local image fallbacks in " + sidecar);
    }

    private static List<Correction> readManifest(String type, String field, Path manifest, Path directory)
            throws IOException {
        var entries = new ArrayList<Correction>();
        var qids = new HashSet<String>();
        for (String line : Files.readAllLines(manifest)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] parts = line.split("\t", -1);
            if (parts.length != 2 || !WikidataIds.isQid(parts[0]) || !qids.add(parts[0])) {
                throw new IOException("Expected a unique Wikidata QID and an SVG filename in " + manifest + ": " + line);
            }
            Path filename = Path.of(parts[1]);
            if (filename.isAbsolute() || filename.getNameCount() != 1
                    || !parts[1].toLowerCase(Locale.ROOT).endsWith(".svg")) {
                throw new IOException("Expected an SVG filename in " + manifest + ": " + parts[1]);
            }
            Path image = directory.resolve(filename).toAbsolutePath().normalize();
            if (!Files.isRegularFile(image)) throw new IOException("No local SVG at " + image);
            entries.add(new Correction(type, parts[0], field, image.toUri().toASCIIString(),
                    ORIGIN, Correction.MEDIA, CorrectionPolicy.FILL_IF_EMPTY, null));
        }
        return entries;
    }
}
