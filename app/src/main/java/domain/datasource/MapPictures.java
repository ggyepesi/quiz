package domain.datasource;

import aux.BatikSvgRasterizer;
import domain.datasource.api.MapViewOperation;
import domain.datasource.evidence.ContentDigest;
import objectview.utils.swing.CachedImage;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/** Renders the registered map geometry without card captions, links or source text. */
public final class MapPictures {
    private static final ConcurrentHashMap<ContentDigest, SoftReference<CachedImage>> cardImages =
            new ConcurrentHashMap<>();

    private MapPictures() { }

    public static byte[] png(MapViewOperation.Result map) throws Exception {
        return png(map, false);
    }

    public static byte[] png(MapViewOperation.Result map, boolean showLabels) throws Exception {
        return rasterize(map, showLabels, false);
    }

    public static byte[] cardPng(MapViewOperation.Result map, boolean showLabels) throws Exception {
        return rasterize(map, showLabels, true);
    }

    /** Identical drawings share a decoded image. The card still owns its labels and source links. */
    public static CachedImage cardImage(MapViewOperation.Result map, boolean showLabels) throws Exception {
        return cardImage(map, showLabels, 100);
    }

    public static CachedImage cardImage(MapViewOperation.Result map, boolean showLabels, int zoomPercent) throws Exception {
        var drawing = svg(map, showLabels, true, zoomedFrame(map.viewBox(), zoomPercent))
                .getBytes(StandardCharsets.UTF_8);
        var key = ContentDigest.sha256(drawing);
        cardImages.entrySet().removeIf(entry -> entry.getValue().get() == null);
        var image = new CachedImage[1];
        try {
            cardImages.compute(key, (digest, cached) -> {
                var existing = cached == null ? null : cached.get();
                if (existing != null) {
                    image[0] = existing;
                    return cached;
                }
                try {
                    var png = new BatikSvgRasterizer().rasterizeOffline(drawing);
                    var decoded = ImageIO.read(new ByteArrayInputStream(png));
                    if (decoded == null) throw new IOException("The rendered map could not be decoded.");
                    image[0] = new CachedImage(decoded);
                    return new SoftReference<>(image[0]);
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            });
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
        return image[0];
    }

    private static byte[] rasterize(MapViewOperation.Result map, boolean showLabels, boolean showContext) throws Exception {
        return new BatikSvgRasterizer().rasterizeOffline(svg(map, showLabels, showContext).getBytes(StandardCharsets.UTF_8));
    }

    private static String svg(MapViewOperation.Result map, boolean showLabels, boolean showContext) {
        return svg(map, showLabels, showContext, map.viewBox());
    }

    private static String zoomedFrame(String frame, int zoomPercent) {
        if (zoomPercent == 100) return frame;
        var bounds = frame.trim().split("\\s+");
        double width = Double.parseDouble(bounds[2]);
        double height = Double.parseDouble(bounds[3]);
        double visibleWidth = width * 100 / zoomPercent;
        double visibleHeight = height * 100 / zoomPercent;
        double left = Double.parseDouble(bounds[0]) + (width - visibleWidth) / 2;
        double top = Double.parseDouble(bounds[1]) + (height - visibleHeight) / 2;
        return left + " " + top + " " + visibleWidth + " " + visibleHeight;
    }

    private static String svg(MapViewOperation.Result map, boolean showLabels, boolean showContext, String frame) {
        var svg = new StringBuilder("""
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                     width="880" height="520" viewBox="%s">
                  <rect x="-100000" y="-100000" width="200000" height="200000" fill="#e4effa"/>
                """.formatted(xml(frame)));
        var background = map.background();
        boolean terrain = background != null && background.terrain();
        raster(svg, background);
        for (String land : map.land()) path(svg, land, terrain ? "none" : "#f7f6f2", terrain ? "#777" : "#b7bab9");
        if (map.overlay() != null) raster(svg, map.overlay().drawing());
        if (showContext) {
            for (var feature : map.context()) path(svg, feature.outline(), "none", "#965127");
        }
        if (map.area() != null) {
            if (terrain) svg.append("<g fill-opacity=\"0.3\">");
            path(svg, map.area().fillPath(), "#edc0a3", "#965127");
            path(svg, map.area().boundaryPath(), "none", "#965127");
            if (terrain) svg.append("</g>");
        }
        path(svg, map.course(), "none", "#216fac");
        point(svg, map.point(), "#216fac");
        if (showContext) {
            for (var feature : map.context()) point(svg, feature.point(), "#965127");
        }
        if (showLabels) {
            svg.append("<g fill=\"#303134\" font-family=\"sans-serif\" font-size=\"10\" text-anchor=\"middle\">");
            for (var label : map.labels()) {
                svg.append("<text x=\"").append(label.x()).append("\" y=\"").append(label.y())
                        .append("\">").append(xml(label.text())).append("</text>");
            }
            svg.append("</g>");
        }
        if (!map.placeLabels().isEmpty()) {
            svg.append("<g fill=\"#252525\" font-family=\"sans-serif\" font-size=\"13\">");
            for (var label : map.placeLabels()) {
                point(svg, List.of(label.x(), label.y()), "#252525");
                svg.append("<text x=\"").append(label.x() + 5).append("\" y=\"").append(label.y() + 4)
                        .append("\">").append(xml(label.text())).append("</text>");
            }
            svg.append("</g>");
        }
        svg.append("</svg>");
        return svg.toString();
    }

    private static void raster(StringBuilder svg, MapViewOperation.Background background) {
        if (background == null || !background.url().startsWith("data:image/")) return;
        svg.append("<image xlink:href=\"").append(xml(background.url())).append("\" width=\"")
                .append(background.width()).append("\" height=\"").append(background.height())
                .append("\" preserveAspectRatio=\"none\"/>");
    }

    private static void path(StringBuilder svg, String path, String fill, String stroke) {
        if (path == null || path.isBlank()) return;
        svg.append("<path fill-rule=\"evenodd\" d=\"").append(xml(path)).append("\" fill=\"")
                .append(fill).append("\" stroke=\"").append(stroke).append("\"/>");
    }

    private static void point(StringBuilder svg, List<Double> point, String fill) {
        if (point == null || point.size() != 2) return;
        svg.append("<circle r=\"4\" fill=\"").append(fill).append("\" cx=\"").append(point.get(0))
                .append("\" cy=\"").append(point.get(1)).append("\"/>");
    }

    private static String xml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
    }
}
