package quiz.ocr;

import aux.BatikSvgRasterizer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

final class QuizArtworkFiles {
    private QuizArtworkFiles() { }

    static BufferedImage readImage(Path localFile) throws Exception {
        BufferedImage image;
        if (localFile.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".svg")) {
            byte[] png = new BatikSvgRasterizer().rasterizeOffline(Files.readAllBytes(localFile));
            image = ImageIO.read(new ByteArrayInputStream(png));
        } else {
            image = ImageIO.read(localFile.toFile());
        }
        if (image == null) throw new IOException("Could not read " + localFile.getFileName() + " as an image.");
        return image;
    }
}
