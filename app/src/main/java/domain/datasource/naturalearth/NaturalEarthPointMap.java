package domain.datasource.naturalearth;

import objectview.media.MediaValueData;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;

/** Draws a regional map around a representative point on a shared Natural Earth basemap. */
public final class NaturalEarthPointMap {
    private static final int WORLD_WIDTH = 4096;
    private static final int WORLD_HEIGHT = WORLD_WIDTH / 2;
    private static final int WIDTH = 264;
    private static final int HEIGHT = 172;
    private static final Color WATER = new Color(217, 234, 239);
    private static final Color LAND = new Color(238, 234, 221);
    private static final Color BORDER = new Color(128, 141, 132);
    private static final Color MARKER = new Color(155, 35, 44);
    // The full catalogue has thousands of points. Keep the saved thumbnails
    // indexed so the maps add only a few kilobytes per language.
    private static final int[] COLORS = {
            WATER.getRGB(), LAND.getRGB(), BORDER.getRGB(), Color.WHITE.getRGB(), MARKER.getRGB(),
            0xc3d2d3, 0xa9bab7, 0x94a39e, 0xdbdbcd, 0xc8cbbd, 0xb0b7a9,
            0x99a496, 0xce8790, 0xe7bac0, 0xf6e3e5, 0xe7eeee
    };
    private static final IndexColorModel PALETTE =
            new IndexColorModel(4, COLORS.length, COLORS, 0, false, -1, DataBuffer.TYPE_BYTE);

    private final BufferedImage world;

    public NaturalEarthPointMap(NaturalEarthOutlines.Shapes shapes) {
        world = new BufferedImage(WORLD_WIDTH, WORLD_HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = world.createGraphics();
        try {
            antialias(graphics);
            graphics.setColor(WATER);
            graphics.fillRect(0, 0, WORLD_WIDTH, WORLD_HEIGHT);
            graphics.setStroke(new BasicStroke(0.7f));
            for (var rings : shapes.byCode().values()) {
                var land = new Path2D.Double(Path2D.WIND_EVEN_ODD);
                for (var ring : rings) append(land, ring);
                graphics.setColor(LAND);
                graphics.fill(land);
                graphics.setColor(BORDER);
                graphics.draw(land);
            }
        } finally {
            graphics.dispose();
        }
    }

    public MediaValueData image(String label, double latitude, double longitude) throws IOException {
        if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180)) {
            throw new IllegalArgumentException("The map point is outside the latitude or longitude range.");
        }
        int x = (int) Math.round(x(longitude));
        int y = Math.min(WORLD_HEIGHT - 1, (int) Math.round(y(latitude)));
        int left = x - WIDTH / 2;
        int top = Math.clamp(y - HEIGHT / 2, 0, WORLD_HEIGHT - HEIGHT);
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            antialias(graphics);
            graphics.drawImage(world, -left, -top, null);
            if (left < 0) graphics.drawImage(world, -left - WORLD_WIDTH, -top, null);
            if (left + WIDTH > WORLD_WIDTH) graphics.drawImage(world, -left + WORLD_WIDTH, -top, null);
            int markerY = Math.clamp(y - top, 8, HEIGHT - 8);
            graphics.setColor(Color.WHITE);
            graphics.fillOval(WIDTH / 2 - 7, markerY - 7, 14, 14);
            graphics.setColor(MARKER);
            graphics.fillOval(WIDTH / 2 - 5, markerY - 5, 10, 10);
        } finally {
            graphics.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(indexed(image), "png", bytes);
        return new MediaValueData(label,
                "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray()), false);
    }

    private static void append(Path2D path, NaturalEarthOutlines.Ring ring) {
        if (ring.points().isEmpty()) return;
        double[] first = ring.points().getFirst();
        path.moveTo(x(first[0]), y(first[1]));
        for (int i = 1; i < ring.points().size(); i++) {
            double[] point = ring.points().get(i);
            path.lineTo(x(point[0]), y(point[1]));
        }
        path.closePath();
    }

    private static double x(double longitude) { return (longitude + 180) * WORLD_WIDTH / 360; }
    private static double y(double latitude) { return (90 - latitude) * WORLD_HEIGHT / 180; }

    private static BufferedImage indexed(BufferedImage source) {
        var result = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_INDEXED, PALETTE);
        int[] rgb = ((DataBufferInt) source.getRaster().getDataBuffer()).getData();
        byte[] indexes = ((DataBufferByte) result.getRaster().getDataBuffer()).getData();
        byte[] paletteEntry = new byte[1];
        for (int i = 0; i < indexes.length; i++) {
            int color = rgb[i] | 0xff000000;
            if (color == COLORS[0]) indexes[i] = 0;
            else if (color == COLORS[1]) indexes[i] = 1;
            else if (color == COLORS[2]) indexes[i] = 2;
            else {
                PALETTE.getDataElements(color, paletteEntry);
                indexes[i] = paletteEntry[0];
            }
        }
        return result;
    }

    private static void antialias(Graphics2D graphics) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    }
}
