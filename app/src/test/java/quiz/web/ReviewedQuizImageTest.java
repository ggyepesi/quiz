package quiz.web;

import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.field.FieldPath;
import objectview.field.FieldSet;
import objectview.media.MediaValue;
import objectview.media.MediaValueData;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import quiz.data.ViewableKeyExtractor;
import quiz.ocr.QuizImageBlurrer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ReviewedQuizImageTest {
    @Test void theReviewedArtworkIsUsedOnlyForTheQuizAndOnlyForTheExactImage(@TempDir Path temp) throws Exception {
        var owner = new WikidataDynamicObject("Q169138", "Miami Heat");
        owner.type("SportTeam");
        var original = new MediaValueData("Original", temp.resolve("team.svg").toUri().toASCIIString(), true);
        owner.put("logo", original);
        var prepared = QuizImageBlurrer.reviewedDirectory().resolve(QuizImageBlurrer.reviewedName(owner, original));
        Files.createDirectories(prepared.getParent());
        Files.createFile(prepared);
        try {
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", prepared.toFile());
            var flags = ViewConfig.leaf();
            flags.addField("logo", ViewConfig.leaf());
            var extractor = new ViewableKeyExtractor();
            var paths = List.of(FieldPath.of("logo"));
            var key = List.<Object>of(original);
            var plain = extractor.contentObject(owner, flags, paths, key).object();
            var prompt = extractor.contentObject(owner, flags.copy().setBlurImages(true), paths, key).object();
            assertEquals("", prompt.getDisplayName());
            assertSame(original, FieldSet.of(plain).read("logo"));
            var masked = assertInstanceOf(MediaValue.class, FieldSet.of(prompt).read("logo"));
            assertEquals(prepared.toAbsolutePath().toUri().toASCIIString(), masked.mediaUrl());
            assertSame(original, FieldSet.of(owner).read("logo"));
            var updated = new MediaValueData("Different logo", temp.resolve("new.svg").toUri().toASCIIString(), true);
            assertNull(QuizImageBlurrer.reviewedImage(owner, updated));

            var store = new ViewableStore();
            store.register(new ViewableSource() {
                @Override public String type() { return "SportTeam"; }
                @Override public List<Viewable> load() { return List.of(owner); }
            }, "Sports Teams");
            String type = new ViewableStore.Address("Sports Teams", "SportTeam").toString();
            var direct = ViewableView.Field.image("logo", "/api/image/regular");
            var quiz = QuizGenerator.blurredIfNeeded(type, owner, "logo", direct);
            assertEquals(ViewableView.Field.image("logo", BlurredImageService.blurUrl(type, "Q169138", "logo")), quiz);
            assertArrayEquals(Files.readAllBytes(prepared), new BlurredImageService(store).blurred(type, "Q169138", "logo"));
            owner.put("logo", updated);
            assertSame(direct, QuizGenerator.blurredIfNeeded(type, owner, "logo", direct));
        } finally {
            Files.deleteIfExists(prepared);
        }
    }
}
