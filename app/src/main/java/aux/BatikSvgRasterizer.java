package aux;

import objectview.utils.swing.SvgRasterizer;
import wikidata.explore.CommonsMedia;

import org.apache.batik.bridge.UserAgent;
import org.apache.batik.transcoder.ErrorHandler;
import org.apache.batik.transcoder.Transcoder;
import org.apache.batik.transcoder.TranscoderException;
import org.apache.batik.transcoder.TranscoderInput;
import org.apache.batik.transcoder.TranscoderOutput;
import org.apache.batik.transcoder.image.JPEGTranscoder;
import org.apache.batik.transcoder.image.PNGTranscoder;
import org.apache.batik.transcoder.SVGAbstractTranscoder;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/**
 * Batik-backed {@link SvgRasterizer}: transcodes SVG bytes to PNG (or JPEG)
 * raster bytes. The host registers it with objectview (see {@code QuizFactory})
 * so the library renders SVG images without carrying a Batik dependency itself.
 */
public final class BatikSvgRasterizer implements SvgRasterizer {

    @Override
    public byte[] rasterize(byte[] svg, boolean jpeg) throws Exception {
        return rasterize(new TranscoderInput(new ByteArrayInputStream(svg)), jpeg, false);
    }

    @Override public String rasterFallbackUrl(String sourceUrl) {
        return CommonsMedia.svgPreviewUrl(sourceUrl);
    }

    public byte[] rasterizeOffline(byte[] svg) throws Exception {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(svg));
        return rasterize(new TranscoderInput(document), false, true);
    }

    private byte[] rasterize(TranscoderInput input, boolean jpeg, boolean offline) throws Exception {

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TranscoderOutput output = new TranscoderOutput(out);

        Transcoder transcoder;

        if (jpeg) {
            transcoder = new JPEGTranscoder() {
                @Override protected UserAgent createUserAgent() {
                    return new SVGAbstractTranscoderUserAgent() {
                        @Override public void displayError(Exception error) {
                            throw new RenderingFailure(error);
                        }
                    };
                }
            };
            transcoder.addTranscodingHint(JPEGTranscoder.KEY_QUALITY, 0.40f);
        } else {
            transcoder = offline ? new PNGTranscoder() : new PNGTranscoder() {
                @Override protected UserAgent createUserAgent() {
                    return new SVGAbstractTranscoderUserAgent() {
                        @Override public void displayError(Exception error) {
                            throw new RenderingFailure(error);
                        }
                    };
                }
            };
        }
        if (offline) {
            transcoder.addTranscodingHint(SVGAbstractTranscoder.KEY_ALLOW_EXTERNAL_RESOURCES, false);
            transcoder.addTranscodingHint(SVGAbstractTranscoder.KEY_EXECUTE_ONLOAD, false);
        } else {
            transcoder.setErrorHandler(ERROR_HANDLER);
        }

        try {
            transcoder.transcode(input, output);
        } catch (RenderingFailure failure) {
            throw new TranscoderException((Exception) failure.getCause());
        }
        return out.toByteArray();
    }

    /** Batik normally prints bridge diagnostics and continues with incomplete styling.
     * Report them as a failed local render so CachedImage can request the source preview. */
    private static final class RenderingFailure extends RuntimeException {
        private RenderingFailure(Exception problem) {
            super(problem);
        }
    }

    private static final ErrorHandler ERROR_HANDLER = new ErrorHandler() {
        @Override
        public void error(TranscoderException ex) throws TranscoderException {
            System.out.println("SVG transcode error: " + ex.getMessage());
        }

        @Override
        public void fatalError(TranscoderException ex) throws TranscoderException {
            throw ex;
        }

        @Override
        public void warning(TranscoderException ex) throws TranscoderException {
            System.out.println("SVG transcode warning: " + ex.getMessage());
        }
    };
}
