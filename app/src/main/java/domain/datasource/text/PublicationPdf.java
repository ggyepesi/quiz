package domain.datasource.text;

import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import objectview.utils.UrlOpener;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import work.QueryContext;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.Map;

/** Reads one selected page of a text PDF, retaining a citation to that exact PDF. */
final class PublicationPdf {
    private static final int MAX_BYTES = 20 * 1024 * 1024;

    private PublicationPdf() { }

    static TextSourceReader.Passage read(String url, int page, String title, QueryContext context) throws Exception {
        String pdf = url.split("#", 2)[0];
        if (!PublicationSearch.https(pdf) || page < 1) {
            throw new IllegalArgumentException("Enter an HTTPS PDF link and a positive PDF page number.");
        }
        return context.step("Read PDF page " + page, "Publication", pdf, Map.of(), ignored -> {
            byte[] data;
            try (var input = UrlOpener.open(pdf)) {
                data = input.readNBytes(MAX_BYTES + 1);
            }
            if (data.length > MAX_BYTES) throw new IOException("This PDF exceeds the 20 MB limit.");
            context.cancellation().throwIfCancelled();
            return page(pdf, page, title, data);
        });
    }

    static TextSourceReader.Passage page(String pdf, int page, String title, byte[] data) throws IOException {
        try (var document = Loader.loadPDF(data)) {
            if (page < 1 || page > document.getNumberOfPages()) {
                throw new IOException("Choose a PDF page from 1 to " + document.getNumberOfPages() + ".");
            }
            var reader = new PDFTextStripper();
            reader.setSortByPosition(true);
            reader.setStartPage(page);
            reader.setEndPage(page);
            String wording = reader.getText(document).strip();
            if (wording.isBlank()) throw new IOException("This PDF page has no selectable text.");
            String caption = title.isBlank() ? document.getDocumentInformation().getTitle() : title;
            if (caption == null || caption.isBlank()) {
                var uri = URI.create(pdf);
                String path = uri.getPath();
                caption = path == null || path.endsWith("/") ? uri.getHost() : path.substring(path.lastIndexOf('/') + 1);
            }
            String locator = "PDF page " + page;
            var source = new SourceDocument("publication", pdf, caption, pdf + "#page=" + page,
                    "", ContentDigest.sha256(data), Instant.now().toString());
            return new TextSourceReader.Passage(pdf + "#page=" + page, locator, locator,
                    caption + " · " + locator, EvidenceFragment.positioned(source, locator, 0, wording));
        }
    }
}
