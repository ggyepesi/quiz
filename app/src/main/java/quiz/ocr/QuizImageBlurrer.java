package quiz.ocr;

import aux.Constants;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves the quiz-display version of an entity's image, hiding the answer:
 * <ol>
 *   <li>a hand-authored mask at {@code data/masks/{type}/{name}.json}
 *       (from {@link LogoMaskBlurEditor}) → apply it;</li>
 *   <li>else, for a type in {@link #OCR_BLUR_TYPES}, detect-and-blur the name
 *       at runtime ({@link ChartTextBlurrer});</li>
 *   <li>else the original.</li>
 * </ol>
 * Keyed by entity name. Used by the desktop quizzes (via the panel) and the web
 * blur service. Best-effort: any failure returns the original.
 */
public final class QuizImageBlurrer {

    public static final String MASK_DIR = Constants.dataDirectory + "masks";

    /** Datasets whose image text is detected and blurred at runtime. */
    public static final Set<String> OCR_BLUR_TYPES = Set.of("Constellation");

    private static final int RADIUS = 8;

    private static final class ChartOcr {
        private static final ChartTextBlurrer INSTANCE = new ChartTextBlurrer(
                System.getProperty("tessdata.path", "/usr/local/share/tessdata"));
    }

    private static final ConcurrentHashMap<String, BufferedImage> CACHE = new ConcurrentHashMap<>();

    private QuizImageBlurrer() {}

    /** The mask file for a (type, name), whether or not it exists. */
    public static File maskFile(String type, String name) {
        return new File(MASK_DIR + File.separator + sanitize(type)
                + File.separator + sanitize(name) + ".json");
    }

    /** The filesystem-safe key for an entity name — name a staged image
     *  {@code maskKey(name) + ".png"} so the mask the editor saves (keyed by the
     *  opened file name) resolves to the same {@link #maskFile} used at serve
     *  time (which keys by entity name). sanitize is idempotent. */
    public static String maskKey(String name) {
        return sanitize(name);
    }

    /** Whether anything would blur this entity's image (mask or OCR type). */
    public static boolean blurs(String type, String name) {
        return maskFile(type, name).isFile() || OCR_BLUR_TYPES.contains(type);
    }

    /** Blurred version of an entity's image (cached by type+name). */
    public static BufferedImage blur(String type, String name, BufferedImage original) {
        if (original == null) {
            return null;
        }
        String key = type + "\0" + name;
        BufferedImage cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        BufferedImage result = original;
        try {
            File mf = maskFile(type, name);
            if (mf.isFile()) {
                result = MaskBlur.apply(original, MaskBlur.load(mf), RADIUS);
            } else if (OCR_BLUR_TYPES.contains(type)) {
                result = ocr(original, name, type + " / " + name);
            }
        } catch (Throwable e) {
            result = original; // best-effort
        }
        CACHE.put(key, result);
        return result;
    }

    private static BufferedImage ocr(BufferedImage src, String name, String context)
            throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(src, "png", bos);
        byte[] out = ChartOcr.INSTANCE.blurName(bos.toByteArray(), name, context);
        return ImageIO.read(new ByteArrayInputStream(out));
    }

    private static String sanitize(String s) {
        return s == null || s.isBlank() ? "_" : s.replaceAll("[/\\\\:]", "_");
    }
}
