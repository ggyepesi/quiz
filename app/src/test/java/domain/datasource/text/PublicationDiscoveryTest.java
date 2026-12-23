package domain.datasource.text;

import com.fasterxml.jackson.databind.ObjectMapper;
import domain.enrichment.LoadedNameMatches;
import domain.transform.DynamicViewable;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PublicationDiscoveryTest {
    @Test void metadataRetainsTheRecordAndOnlyExplicitPdfLinks() throws Exception {
        var response = new ObjectMapper().readTree("""
                {"message":{"items":[
                  {"DOI":"10.1234/river","title":["River study"],"author":[{"given":"A","family":"Reader"}],
                   "link":[{"content-type":"text/html","URL":"https://example.org/article"},
                           {"content-type":"application/pdf","URL":"https://example.org/article.pdf"}]},
                  {"DOI":"10.1234/other","title":["Other work"],
                   "link":[{"content-type":"application/pdf","URL":"file:///tmp/private.pdf"}]}
                ]}}
                """);
        var results = PublicationSearch.parse(response, 2);
        assertEquals(2, results.size());
        assertEquals("https://doi.org/10.1234/river", results.getFirst().recordUrl());
        assertEquals("A Reader", results.getFirst().authors());
        assertEquals("https://example.org/article.pdf", results.getFirst().pdfUrl());
        assertEquals("", results.getLast().pdfUrl());
        assertThrows(IOException.class, () -> PublicationSearch.parse(response, 1));
    }

    @Test void onlyTheCitedPageCanNominateLoadedCards() throws Exception {
        byte[] pdf;
        try (var document = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            addPage(document, "Edinburgh");
            addPage(document, "Budapest, Vienna and Newcastle are named in the chapter.");
            document.save(bytes);
            pdf = bytes.toByteArray();
        }
        var excerpt = PublicationPdf.page("https://example.org/river.pdf", 2, "River study", pdf).fragment();
        assertEquals("https://example.org/river.pdf#page=2", excerpt.document().url());
        assertEquals("PDF page 2", excerpt.section());
        assertEquals("Budapest, Vienna and Newcastle are named in the chapter.", excerpt.excerpt());
        assertTrue(excerpt.document().versionId().startsWith("content:sha256:"));
        assertThrows(IOException.class, () -> PublicationPdf.page("https://example.org/river.pdf", 3, "", pdf));

        var budapest = new DynamicViewable("1", "Budapest");
        var newcastle = new DynamicViewable("2", "Newcastle");
        var otherNewcastle = new DynamicViewable("3", "Newcastle");
        var edinburgh = new DynamicViewable("4", "Edinburgh");
        var names = LoadedNameMatches.of(List.of(budapest, newcastle, otherNewcastle, edinburgh),
                LoadedNameMatches::labelAndAliases).find(excerpt.excerpt());
        assertEquals(List.of(budapest), names.hits().stream().map(LoadedNameMatches.Hit::candidate).toList());
        assertEquals(List.of(newcastle, otherNewcastle), names.ambiguous().getFirst().candidates());
    }

    private static void addPage(PDDocument document, String text) throws IOException {
        var page = new PDPage();
        document.addPage(page);
        try (var stream = new PDPageContentStream(document, page)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
            stream.newLineAtOffset(20, 700);
            stream.showText(text);
            stream.endText();
        }
    }
}
