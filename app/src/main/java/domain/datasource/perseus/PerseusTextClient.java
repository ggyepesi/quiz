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
        var locator = PerseusChapterUrn.parse(urn);
        if (locator == null) throw new IllegalArgumentException(
                "Perseus needs an English edition CTS URN ending in book.chapter: " + urn);
        String path = locator.author() + "/" + locator.work() + "/" + locator.author()
                + "." + locator.work() + "." + locator.version() + ".xml";
        URI uri = URI.create("https://raw.githubusercontent.com/PerseusDL/canonical-greekLit/master/data/" + path);
        return context.step("Read Perseus TEI for " + urn, "Perseus Digital Library", uri.toString(),
                Map.of("CTS chapter", urn), step -> {
                    context.cancellation().throwIfCancelled();
                    Fetcher fetcher = context.optional(Fetcher.class);
                    String xml = fetcher == null ? fetch(uri) : fetcher.read(uri);
                    context.cancellation().throwIfCancelled();
                    return extract(xml, locator.edition(), locator.book(), locator.chapter(), editionCredit);
                });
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

    private static List<EvidenceFragment> extract(String xml, String edition,
            String book, String chapter, String editionCredit) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new DefaultHandler());
        Element root = parser.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        String chapterUrn = edition + ":" + book + "." + chapter;
        Element body = requiredChild(requiredChild(root, "text"), "body");
        if (!edition.equals(body.getAttributeNS(XMLConstants.XML_NS_URI, "base"))) {
            throw new IOException("Perseus TEI does not identify the requested edition: " + edition);
        }
        Element editionDiv = requiredChild(body, "div");
        Element chapterDiv = division(division(editionDiv, "book", book), "chapter", chapter);
        if (chapterDiv == null) throw new IOException("Missing Perseus chapter: " + chapterUrn);

        ContentDigest digest = ContentDigest.sha256(xml);
        String retrievedAt = Instant.now().toString();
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

    private static Element division(Element parent, String type, String number) throws IOException {
        if (parent == null) return null;
        List<Element> matches = children(parent, "div").stream()
                .filter(div -> type.equals(div.getAttribute("subtype"))
                        && number.equals(div.getAttribute("n"))).toList();
        if (matches.size() > 1) throw new IOException("Duplicate TEI " + type + " " + number);
        return matches.isEmpty() ? null : matches.getFirst();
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
