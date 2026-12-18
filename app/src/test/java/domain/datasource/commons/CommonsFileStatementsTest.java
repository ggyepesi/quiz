package domain.datasource.commons;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.runtime.GenerationLog;
import org.junit.jupiter.api.Test;
import work.CancellationToken;

import java.net.URLDecoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Match Commons answers to the saved file names even when MediaInfo omits the title. */
class CommonsFileStatementsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void normalizedAndRedirectedFilesKeepTheirOriginalKeysAndMissingStatementsAreEmpty() throws Exception {
        var reader = new CommonsFileStatements(request -> {
            String query = URLDecoder.decode(request.getRawQuery(), StandardCharsets.UTF_8);
            if (query.startsWith("action=query&")) {
                assertTrue(query.contains("redirects=1"));
                return JSON.readTree("""
                        {"query":{
                          "normalized":[{"from":"File:old_flag.svg","to":"File:Old flag.svg"}],
                          "redirects":[{"from":"File:Old flag.svg","to":"File:Intermediate flag.svg"},
                                       {"from":"File:Intermediate flag.svg","to":"File:Current flag.svg"}],
                          "pages":[{"pageid":33,"title":"File:Without structured data.svg"},
                                   {"pageid":44,"title":"File:Current flag.svg"},
                                   {"pageid":55,"title":"File:Without statements.svg"}]}}
                        """);
            }
            assertTrue(query.endsWith("ids=M44|M33|M55"), query);
            return JSON.readTree("""
                    {"entities":{
                      "M55":{"id":"M55","title":"File:Without statements.svg"},
                      "M33":{"id":"M33","missing":""},
                      "M44":{"id":"M44","title":"File:Current flag.svg","statements":{
                        "P180":[{"id":"M44$source","rank":"normal",
                                 "mainsnak":{"datavalue":{"type":"wikibase-entityid","value":{"id":"Q123"}}}}]}}
                    }}
                    """);
        });

        var result = reader.load(List.of("old_flag.svg", "Current flag.svg", "Without structured data.svg",
                "Without statements.svg"), List.of("P180"), GenerationLog.NOOP, new CancellationToken());

        assertEquals(Set.of("old_flag.svg", "Current flag.svg", "Without structured data.svg",
                "Without statements.svg"), result.keySet());
        assertEquals("M44$source", result.get("old_flag.svg").get("P180").getFirst().id());
        assertEquals(result.get("old_flag.svg"), result.get("Current flag.svg"));
        assertTrue(result.get("Without structured data.svg").isEmpty());
        assertTrue(result.get("Without statements.svg").isEmpty());
    }

    @Test void aTimedOutFileRemainsUnreadBesideAnAnsweredFile() throws Exception {
        var reader = new CommonsFileStatements(request -> {
            String query = URLDecoder.decode(request.getRawQuery(), StandardCharsets.UTF_8);
            if (query.startsWith("action=query&")) {
                var resolver = JSON.createObjectNode();
                var pages = resolver.putObject("query").putArray("pages");
                if (query.contains("Answered.svg")) pages.addObject().put("pageid", 1).put("title", "File:Answered.svg");
                if (query.contains("Slow.svg")) pages.addObject().put("pageid", 2).put("title", "File:Slow.svg");
                return resolver;
            }
            if (query.contains("M2")) throw new HttpTimeoutException("Commons did not finish the request");
            return JSON.readTree("""
                    {"entities":{"M1":{"id":"M1","missing":""}}}
                    """);
        });
        var result = reader.load(List.of("Answered.svg", "Slow.svg"), List.of("P180"),
                GenerationLog.NOOP, new CancellationToken());

        assertEquals(Set.of("Answered.svg"), result.keySet());
        assertTrue(result.get("Answered.svg").isEmpty());
    }

    @Test void aResponseThatOmitsTheResolvedIdDoesNotConfirmEmptyStatements() throws Exception {
        var reader = new CommonsFileStatements(request -> JSON.readTree(request.getRawQuery().startsWith("action=query&")
                ? """
                  {"query":{"pages":[{"pageid":42,"title":"File:Target.svg"}]}}
                  """
                : """
                  {"entities":{"M12":{"id":"M12","missing":""}}}
                  """));

        assertTrue(reader.load(List.of("Target.svg"), List.of("P180"),
                GenerationLog.NOOP, new CancellationToken()).isEmpty());
    }
}
