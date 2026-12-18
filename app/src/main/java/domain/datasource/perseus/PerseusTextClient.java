package domain.datasource.perseus;

import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import objectview.utils.UrlOpener;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import work.QueryContext;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The Canonical Greek Literature TEI editions with book/chapter/section CTS citations. */
public final class PerseusTextClient {
    private static final String TEI = "http://www.tei-c.org/ns/1.0";
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]*");
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    @FunctionalInterface
    public interface Fetcher {
        String read(URI uri) throws IOException;
    }

    public List<EvidenceFragment> chapter(String urn, String editionCredit, QueryContext context)
            throws Exception {
        var locator = requireChapter(urn);
        return context.step("Read Perseus TEI for " + urn, "Perseus Digital Library", teiUrl(locator),
                Map.of("CTS chapter", urn), step -> loadEdition(locator, context).chapter(urn, editionCredit));
    }

    /** Reads the edition named by an already configured chapter; the chapter need not be fetched separately. */
    public Edition edition(String configuredChapter, QueryContext context) throws Exception {
        var locator = requireChapter(configuredChapter);
        return context.step("Load Perseus chapters for " + locator.edition(), "Perseus Digital Library",
                teiUrl(locator), Map.of("CTS edition", locator.edition()), step -> loadEdition(locator, context));
    }

    private static PerseusChapterUrn requireChapter(String urn) {
        var locator = PerseusChapterUrn.parse(urn);
        if (locator == null) throw new IllegalArgumentException(
                "Perseus needs an English edition CTS URN ending in book.chapter: " + urn);
        return locator;
    }

    private static String teiUrl(PerseusChapterUrn locator) {
        String path = locator.author() + "/" + locator.work() + "/" + locator.author()
                + "." + locator.work() + "." + locator.version() + ".xml";
        return "https://raw.githubusercontent.com/PerseusDL/canonical-greekLit/master/data/" + path;
    }

    private static Edition loadEdition(PerseusChapterUrn locator, QueryContext context) throws Exception {
        context.cancellation().throwIfCancelled();
        URI uri = URI.create(teiUrl(locator));
        Fetcher fetcher = context.optional(Fetcher.class);
        String xml = fetcher == null ? fetch(uri) : fetcher.read(uri);
        context.cancellation().throwIfCancelled();
        return parseEdition(xml, locator.edition());
    }

    private static String fetch(URI uri) throws Exception {
        try (var input = UrlOpener.open(uri.toURL())) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new IOException("Perseus TEI exceeds " + MAX_BYTES + " bytes: " + uri);
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static Edition parseEdition(String xml, String edition) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new DefaultHandler());
        Element root = parser.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        Element body = requiredChild(requiredChild(root, "text"), "body");
        if (!edition.equals(body.getAttributeNS(XMLConstants.XML_NS_URI, "base"))) {
            throw new IOException("Perseus TEI does not identify the requested edition: " + edition);
        }
        Element editionDiv = requiredChild(body, "div");
        Map<String, Element> chapters = new LinkedHashMap<>();
        for (Element book : numberedDivisions(editionDiv, "book")) {
            for (Element chapter : numberedDivisions(book, "chapter")) {
                String citation = edition + ":" + book.getAttribute("n") + "." + chapter.getAttribute("n");
                if (chapters.putIfAbsent(citation, chapter) != null) {
                    throw new IOException("Duplicate Perseus chapter: " + citation);
                }
            }
        }
        if (chapters.isEmpty()) throw new IOException("No numbered chapters in Perseus edition: " + edition);
        return new Edition(chapters, ContentDigest.sha256(xml), Instant.now().toString());
    }

    /** One retrieved edition indexed in document order, shared by listing and passage projection. */
    public static final class Edition {
        private final Map<String, Element> chapters;
        private final ContentDigest digest;
        private final String retrievedAt;

        private Edition(Map<String, Element> chapters, ContentDigest digest, String retrievedAt) {
            this.chapters = chapters;
            this.digest = digest;
            this.retrievedAt = retrievedAt;
        }

        public List<String> chapterCitations() { return List.copyOf(chapters.keySet()); }

        public List<EvidenceFragment> chapter(String citation, String editionCredit) throws IOException {
            Element chapter = chapters.get(citation);
            if (chapter == null) throw new IOException("Missing Perseus chapter: " + citation);
            return extractChapter(chapter, citation, editionCredit, digest, retrievedAt);
        }
    }

    private static List<EvidenceFragment> extractChapter(Element chapterDiv, String chapterUrn,
            String editionCredit, ContentDigest digest, String retrievedAt) throws IOException {
        List<EvidenceFragment> result = new ArrayList<>();
        var seen = new HashSet<String>();
        for (Element section : children(chapterDiv, "div")) {
            if (!"section".equals(section.getAttribute("subtype"))) continue;
            String number = section.getAttribute("n");
            if (!NUMBER.matcher(number).matches() || !seen.add(number)) {
                throw new IOException("Invalid or duplicate section citation in " + chapterUrn
                        + ": " + number);
            }
            String citation = chapterUrn + "." + number;
            List<String> paragraphs = new ArrayList<>();
            for (Element paragraph : children(section, "p")) {
                StringBuilder text = new StringBuilder();
                appendText(paragraph, text);
                String clean = text.toString().replaceAll("\\s+", " ").trim();
                if (!clean.isEmpty()) paragraphs.add(clean);
            }
            if (paragraphs.isEmpty()) throw new IOException("No prose in Perseus section: " + citation);
            String url = "https://scaife.perseus.org/reader/" + citation + "/";
            SourceDocument document = new SourceDocument("Perseus Digital Library", citation,
                    editionCredit + " — Perseus Digital Library, Tufts University",
                    url, "", digest, retrievedAt);
            result.add(EvidenceFragment.excerpt(document, citation, String.join("\n\n", paragraphs)));
        }
        if (result.isEmpty()) throw new IOException("No sections in Perseus chapter: " + chapterUrn);
        return List.copyOf(result);
    }

    private static void appendText(Node parent, StringBuilder text) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                // Editorial footnotes (including their cross-references) are not the narrative.
                if (!"note".equals(element.getLocalName())) appendText(element, text);
            } else if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                text.append(node.getNodeValue());
            }
        }
    }

    private static Element requiredChild(Element parent, String name) throws IOException {
        List<Element> matches = children(parent, name);
        if (matches.size() != 1) throw new IOException("Expected one TEI " + name + " element");
        return matches.getFirst();
    }

    private static List<Element> numberedDivisions(Element parent, String type) {
        return children(parent, "div").stream()
                .filter(div -> type.equals(div.getAttribute("subtype"))
                        && NUMBER.matcher(div.getAttribute("n")).matches()).toList();
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> matches = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && TEI.equals(element.getNamespaceURI())
                    && name.equals(element.getLocalName())) matches.add(element);
        }
        return matches;
    }
}
