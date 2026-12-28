package quiz.web;

import domain.datasource.http.SharedHttpTransport;
import objectview.media.ImageRef;

import objectview.Viewable;
import objectview.ViewableAdapter;
import quiz.ocr.ChartTextBlurrer;
import quiz.ocr.QuizImageBlurrer;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serves quiz images with the answer text blurred out, on demand and cached.
 *
 * <p>Uses a hand-authored mask when one exists, else the constellation chart
 * cache and OCR; anything else is served unchanged.
 */
public class BlurredImageService {

    /** Datasets whose quiz images should have their name blurred. */
    public static final Set<String> BLUR_TYPES = Set.of("Constellation");

    // Pre-built charts produced by ChartBlurTool; served as-is (fast path).
    private final java.io.File chartsDir =
            new java.io.File(aux.Constants.constellationsDataDirectory + "charts");

    private final ViewableStore store;
    private final ChartTextBlurrer blurrer;
    // Commons Special:FilePath 302-redirects to upload.wikimedia.org.
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final ConcurrentHashMap<String, byte[]> blurredCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, byte[]> rawCache = new ConcurrentHashMap<>();

    public BlurredImageService(ViewableStore store) {
        this.store = store;
        this.blurrer = new ChartTextBlurrer(
                System.getProperty("tessdata.path", "/usr/local/share/tessdata"));
    }

    public static boolean shouldBlur(String type) {
        return BLUR_TYPES.contains(type);
    }

    static String maskType(String address, String name) {
        return QuizImageBlurrer.maskFile(address, name).isFile() ? address
                : address.substring(address.lastIndexOf(ViewableStore.Address.SEPARATOR) + 1);
    }

    /** The endpoint URL the quiz should point an image prompt at. */
    public static String blurUrl(String type, String id, String field) {
        return "/api/chart/" + enc(type) + "/" + enc(id) + "/" + enc(field);
    }

    /** Blurred PNG bytes for an image field, or null if it can't be produced. */
    public byte[] blurred(String type, String id, String field) throws Exception {
        Viewable mq = store.get(store.addressed(type), id);
        String key = type + "\0" + id + "\0" + field;
        byte[] cached = blurredCache.get(key);
        if (cached != null) {
            return cached;
        }

        // A hand-authored mask is authoritative — apply it even over a pre-built
        // OCR chart (cached in memory; chartsDir holds OCR output).
        String mName = mq == null ? null : mq.getDisplayName();
        String maskType = maskType(type, mName);
        java.io.File maskF = mName == null ? null : QuizImageBlurrer.maskFile(maskType, mName);
        if (maskF != null && maskF.isFile()) {
            byte[] mraw = rawBytes(field, mq);
            if (mraw == null) {
                return null;
            }
            java.awt.image.BufferedImage src =
                    javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(mraw));
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(
                    quiz.ocr.MaskBlur.apply(src, quiz.ocr.MaskBlur.load(maskF), 8), "png", bos);
            byte[] masked = bos.toByteArray();
            blurredCache.put(key, masked);
            return masked;
        }

        // Runtime OCR (constellation charts only).
        if (QuizImageBlurrer.OCR_BLUR_TYPES.contains(maskType)) {
            java.io.File stored = new java.io.File(chartsDir, id + ".png");
            if (stored.isFile()) {
                byte[] bytes = java.nio.file.Files.readAllBytes(stored.toPath());
                blurredCache.put(key, bytes);
                return bytes;
            }
            byte[] raw = rawBytes(field, mq);
            if (raw == null) {
                return null;
            }
            String context = type + " / " + mName + " — " + imageUrl(mq, field);
            byte[] out = blurrer.blurName(raw, mName, context);
            try {
                chartsDir.mkdirs();
                java.nio.file.Files.write(stored.toPath(), out);
            } catch (Exception ignored) {
            }
            blurredCache.put(key, out);
            return out;
        }

        // No mask, not an OCR type (e.g. an un-masked logo) - serve original.
        byte[] orig = rawBytes(field, mq);
        if (orig != null) {
            blurredCache.put(key, orig);
        }
        return orig;
    }

    /** Raw image bytes for a field: an external URL, else an in-model ImageRef
     *  (e.g. a logo) rendered to PNG. */
    private byte[] rawBytes(String field, Viewable q) {
        try {
            String url = imageUrl(q, field);
            if (url != null) {
                return download(QuizGenerator.previewUrl(url));
            }
            java.lang.reflect.Field f =
                    q == null ? null : ViewableAdapter.getField(q.getClass(), field);
            if (f != null) {
                f.setAccessible(true);
                if (f.get(q) instanceof ImageRef r) {
                    return r.pngBytes();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Warm the cache for an already-built blur URL (fire-and-forget). */
    public void prewarm(String blurUrlPath) {
        // /api/chart/{type}/{id}/{field}
        String tail = blurUrlPath.substring("/api/chart/".length());
        String[] p = tail.split("/", 3);
        if (p.length < 3) {
            return;
        }
        try {
            blurred(dec(p[0]), dec(p[1]), dec(p[2]));
        } catch (Exception ignored) {
        }
    }

    private static String imageUrl(Viewable q, String field) {
        if (q == null) {
            return null;
        }
        // Where the field is stored is not this service's question (#87): FieldSet picks
        // the backing, so a snapshot object and a hand-written one answer alike.
        Object v = objectview.field.FieldSet.of(q).read(field);
        // A media value (a P18 chart) carries its own Commons URL. Asked through the
        // generic media contract, so any backing's media type answers.
        if (v instanceof objectview.media.MediaValue m
                && m.mediaUrl() != null && !m.mediaUrl().isBlank()) {
            v = m.mediaUrl();
        }
        if (v instanceof String s && (s.startsWith("http://") || s.startsWith("https://"))) {
            return s.startsWith("http://") ? "https://" + s.substring(7) : s;
        }
        return null;
    }

    private byte[] download(String url) {
        return rawCache.computeIfAbsent(url, u -> {
            try {
                HttpResponse<byte[]> r = http.send(
                        HttpRequest.newBuilder(URI.create(u))
                                .header("User-Agent", SharedHttpTransport.userAgent("QuizProject/1.0"))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                return r.statusCode() == 200 ? r.body() : null;
            } catch (Exception e) {
                return null;
            }
        });
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String dec(String s) {
        return java.net.URLDecoder.decode(s, StandardCharsets.UTF_8);
    }
}
