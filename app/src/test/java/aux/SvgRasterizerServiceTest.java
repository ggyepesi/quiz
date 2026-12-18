package aux;

import objectview.utils.swing.SvgRasterizer;
import org.apache.batik.transcoder.TranscoderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Batik SVG rasterizer must be discovered via ServiceLoader from the
 * classpath service file, so SVG images render from any entry point (e.g. the
 * ModelBuilder) without a bootstrap class having called setActive.
 */
class SvgRasterizerServiceTest {

    @Test
    void batikRasterizerIsDiscoveredOnClasspath() {
        SvgRasterizer active = SvgRasterizer.active();
        assertNotSame(SvgRasterizer.NONE, active,
                "expected the Batik rasterizer to be found via META-INF/services");
        assertInstanceOf(BatikSvgRasterizer.class, active);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void invalidSvgStylingSignalsFailureInsteadOfReturningAPartialImage(boolean jpeg) {
        var svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="32" height="24">
                  <rect width="32" height="24" fill=""/>
                </svg>
                """.getBytes(StandardCharsets.UTF_8);

        var failure = assertThrows(TranscoderException.class,
                () -> SvgRasterizer.active().rasterize(svg, jpeg));
        assertTrue(failure.getMessage().contains("invalid CSS value"), failure::getMessage);
    }

    @Test void aLegacySvgCanRequestItsCommonsPreviewWhenBatikRejectsFlowedText() {
        var svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="32" height="24" version="1.0">
                  <flowRoot><flowRegion><rect width="32" height="24"/></flowRegion></flowRoot>
                </svg>
                """.getBytes(StandardCharsets.UTF_8);
        var renderer = SvgRasterizer.active();
        var failure = assertThrows(TranscoderException.class, () -> renderer.rasterize(svg, false));
        assertTrue(failure.getMessage().contains("flowRoot"), failure::getMessage);
        var source = "https://commons.wikimedia.org/wiki/Special:FilePath/River%20Nile%20map.svg";
        assertEquals(source + "?width=640", renderer.rasterFallbackUrl(source));
        assertEquals(source + "?width=640", renderer.rasterFallbackUrl(
                "https://upload.wikimedia.org/wikipedia/commons/2/25/River_Nile_map.svg"));
        assertEquals("", renderer.rasterFallbackUrl("https://example.org/River_Nile_map.svg"));
    }
}
