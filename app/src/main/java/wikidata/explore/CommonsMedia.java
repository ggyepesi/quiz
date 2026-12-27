package wikidata.explore;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

public final class CommonsMedia {

    private CommonsMedia() {}

    public static boolean isImageFilename(String s) {
        if (s == null || s.isBlank()) {
            return false;
        }

        String x = s.toLowerCase();

        return x.endsWith(".jpg")
                || x.endsWith(".jpeg")
                || x.endsWith(".png")
                || x.endsWith(".svg")
                || x.endsWith(".gif")
                || x.endsWith(".webp")
                || x.contains("/special:filepath/");
    }

    public static boolean isMediaProperty(String pid) {
        return "P18".equals(pid)      // image
                || "P41".equals(pid)  // flag image
                || "P94".equals(pid)  // coat of arms image
                || "P242".equals(pid) // locator map image
                || "P181".equals(pid) // taxon range map image
                || "P2716".equals(pid); // collage image
    }

    public static String filePathUrl(String filenameOrUrl) {
        if (filenameOrUrl == null || filenameOrUrl.isBlank()) {
            return filenameOrUrl;
        }

        return filePathForName(fileName(filenameOrUrl));
    }

    static String filePathForName(String fileName) {
        return "https://commons.wikimedia.org/wiki/Special:FilePath/"
                + URLEncoder.encode(fileName, StandardCharsets.UTF_8)
                            .replace("+", "%20");
    }

    /** Commons can render SVG features that the local renderer does not support. */
    public static String svgPreviewUrl(String sourceUrl) {
        String fileName = commonsFileName(sourceUrl);
        return isSvg(fileName) ? filePathForName(fileName) + "?width=640" : "";
    }

    /** The Commons description page of a file. */
    public static String filePageUrl(String filename) {
        return "https://commons.wikimedia.org/wiki/File:"
                + java.net.URLEncoder.encode(filename.replace(' ', '_'), java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    public static String fileName(String filenameOrUrl) {
        if (filenameOrUrl == null || filenameOrUrl.isBlank()) {
            return filenameOrUrl;
        }

        String s = filenameOrUrl;

        int slash = s.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < s.length()) {
            s = s.substring(slash + 1);
        }

        try {
            return java.net.URLDecoder.decode(
                    s,
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

    /** The original Commons file name, including when a page shows a thumbnail. */
    public static String commonsFileName(String url) {
        if (url == null || url.isBlank()) return "";
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            String path = uri.getRawPath();
            if (path == null) return "";
            String filename;
            if ("commons.wikimedia.org".equalsIgnoreCase(host)) {
                if (path.startsWith("/wiki/Special:FilePath/")) {
                    filename = path.substring("/wiki/Special:FilePath/".length());
                } else if (path.startsWith("/wiki/Special:Redirect/file/")) {
                    filename = path.substring("/wiki/Special:Redirect/file/".length());
                } else {
                    return "";
                }
            } else if (("upload.wikimedia.org".equalsIgnoreCase(host)
                    || "thumb.wikimedia.org".equalsIgnoreCase(host)) && path.startsWith("/wikipedia/commons/")) {
                String[] parts = path.split("/");
                int index = parts.length - (path.startsWith("/wikipedia/commons/thumb/") ? 2 : 1);
                if (index < 5) return "";
                filename = parts[index];
            } else {
                return "";
            }
            return URLDecoder.decode(filename.replace("+", "%2B"), StandardCharsets.UTF_8)
                    .replace('_', ' ').strip();
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    public static boolean isSvg(String s) {
        if (s == null) {
            return false;
        }

        String x = s.toLowerCase();

        int q = x.indexOf('?');
        if (q >= 0) {
            x = x.substring(0, q);
        }

        int hash = x.indexOf('#');
        if (hash >= 0) {
            x = x.substring(0, hash);
        }

        return x.endsWith(".svg");
    }
}
