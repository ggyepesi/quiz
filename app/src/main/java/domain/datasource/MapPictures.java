package domain.datasource;

import aux.BatikSvgRasterizer;
import domain.datasource.api.MapViewOperation;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Renders the registered map geometry without card captions, links or source text. */
public final class MapPictures {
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

    private static byte[] rasterize(MapViewOperation.Result map, boolean showLabels, boolean showContext) throws Exception {
        return new BatikSvgRasterizer().rasterizeOffline(svg(map, showLabels, showContext).getBytes(StandardCharsets.UTF_8));
    }

    private static String svg(MapViewOperation.Result map, boolean showLabels, boolean showContext) {
        var svg = new StringBuilder("""
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                     width="880" height="520" viewBox="%s">
                  <rect x="-100000" y="-100000" width="200000" height="200000" fill="#e4effa"/>
                """.formatted(xml(map.viewBox())));
        var background = map.background();
        boolean terrain = background != null && background.terrain();
        if (background != null && background.url().startsWith("data:image/")) {
            svg.append("<image xlink:href=\"").append(xml(background.url())).append("\" width=\"")
                    .append(background.width()).append("\" height=\"").append(background.height())
                    .append("\" preserveAspectRatio=\"none\"/>");
        }
        for (String land : map.land()) path(svg, land, terrain ? "none" : "#f7f6f2", terrain ? "#777" : "#b7bab9");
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
