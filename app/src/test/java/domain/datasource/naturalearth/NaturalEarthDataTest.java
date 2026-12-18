package domain.datasource.naturalearth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaturalEarthDataTest {
    private static final String GEOJSON = """
            {"type":"FeatureCollection","features":[
             {"type":"Feature","properties":{"SUBUNIT":"Hungary","ISO_A2_EH":"HU"},
              "geometry":{"type":"Polygon","coordinates":[[[16,46],[22,46],[22,48.5],[16,48.5],[16,46]]]}}]}
            """;

    @TempDir Path cache;

    @Test void concurrentDownloadsHaveIndependentTemporaryFiles() throws Exception {
        var firstStarted = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var finishFirst = new CountDownLatch(1);
        var finishSecond = new CountDownLatch(1);
        var first = delayedDownload(firstStarted, finishFirst);
        var second = delayedDownload(secondStarted, finishSecond);
        try (var executor = Executors.newFixedThreadPool(2)) {
            try {
                var firstResult = executor.submit(first::shapes);
                assertTrue(firstStarted.await(10, TimeUnit.SECONDS));
                var secondResult = executor.submit(second::shapes);
                assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
                finishFirst.countDown();
                assertEquals(Set.of("hu"), firstResult.get(10, TimeUnit.SECONDS).byCode().keySet());
                finishSecond.countDown();
                assertEquals(Set.of("hu"), secondResult.get(10, TimeUnit.SECONDS).byCode().keySet());
            } finally {
                finishFirst.countDown();
                finishSecond.countDown();
            }
        }
        assertEquals(Set.of("hu"), new NaturalEarthData(cache).shapes().byCode().keySet());
        try (var files = Files.list(first.cacheFile().getParent())) {
            assertEquals(Set.of(first.cacheFile()), Set.copyOf(files.toList()));
        }
    }

    @Test void anInvalidDownloadIsNeverPublishedAndAnIncompleteCacheCanBeReplaced() throws Exception {
        var invalid = download("{\"type\":\"FeatureCollection\",\"features\":[]}");
        assertThrows(IOException.class, invalid::shapes);
        assertFalse(Files.exists(invalid.cacheFile()));
        Files.writeString(invalid.cacheFile(), "{");
        var repaired = download(GEOJSON);
        assertEquals(Set.of("hu"), repaired.shapes().byCode().keySet());
        assertEquals(GEOJSON, Files.readString(repaired.cacheFile()));
    }

    private NaturalEarthData download(String payload) {
        return new NaturalEarthData(cache) {
            @Override protected InputStream open() {
                return new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    private NaturalEarthData delayedDownload(CountDownLatch started, CountDownLatch finish) {
        return new NaturalEarthData(cache) {
            @Override protected InputStream open() {
                return new InputStream() {
                    private final InputStream content = new ByteArrayInputStream(GEOJSON.getBytes(StandardCharsets.UTF_8));

                    @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                        started.countDown();
                        try {
                            if (!finish.await(10, TimeUnit.SECONDS)) throw new IOException("Download did not resume");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IOException(interrupted);
                        }
                        return content.read(bytes, offset, count);
                    }

                    @Override public int read() throws IOException {
                        return content.read();
                    }
                };
            }
        };
    }
}
