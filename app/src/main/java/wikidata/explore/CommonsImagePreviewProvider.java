package wikidata.explore;

import objectview.media.ImagePreviewProvider;

import java.util.Locale;

/** Uses Commons' bounded raster renditions for desktop card images. */
public final class CommonsImagePreviewProvider implements ImagePreviewProvider {
    private static final int PREVIEW_WIDTH = 500;

    @Override public String previewUrl(String sourceUrl) {
        String file = CommonsMedia.commonsFileName(sourceUrl);
        String name = file.toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                || name.endsWith(".tif") || name.endsWith(".tiff")) {
            return CommonsMedia.filePathForName(file) + "?width=" + PREVIEW_WIDTH;
        }
        return "";
    }
}
