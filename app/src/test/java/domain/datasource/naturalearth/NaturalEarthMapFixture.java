package domain.datasource.naturalearth;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** A small world raster for map appearance tests that run offline. */
public final class NaturalEarthMapFixture {
    private NaturalEarthMapFixture() { }

    public static void writeRelief(Path cache) throws Exception {
        var image = new java.awt.image.BufferedImage(360, 180, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setSample(199, 42, 0, 175);
        writeRaster(cache.resolve("SR_LR-v3.2.0.zip"), "SR_LR", image);
    }

    public static void writeRaster(Path file, String name, java.awt.image.BufferedImage image) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(image, "tiff", bytes));
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new java.util.zip.ZipEntry(name + ".tif"));
            bytes.writeTo(zip);
            zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry(name + ".tfw"));
            zip.write("1\n0\n0\n-1\n-179.5\n89.5\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
    }
}
