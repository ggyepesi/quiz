package quiz.ocr;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuizArtworkFilesTest {
    @Test void localSvgArtworkCanUseItsOwnDefinitionsButCannotFetchAnExternalImage(@TempDir Path folder)
            throws Exception {
        Path flag = Files.writeString(folder.resolve("flag.svg"), """
                <svg xmlns="http://www.w3.org/2000/svg" width="32" height="24">
                  <defs><linearGradient id="stripes"><stop stop-color="#ff0000"/></linearGradient></defs>
                  <rect width="32" height="24" fill="url(#stripes)"/>
                </svg>
                """);
        var flagImage = QuizArtworkFiles.readImage(flag);
        assertEquals(32, flagImage.getWidth());
        assertEquals(0xffff0000, flagImage.getRGB(16, 12));

        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            Path crest = Files.writeString(folder.resolve("crest.svg"), """
                    <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                         width="32" height="24">
                      <image width="32" height="24" xlink:href="http://127.0.0.1:%s/remote.png"/>
                    </svg>
                    """.formatted(server.getAddress().getPort()));
            Exception rejection = assertThrows(Exception.class, () -> QuizArtworkFiles.readImage(crest));
            assertTrue(rejection.toString().contains("external"), rejection.toString());
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }
}
