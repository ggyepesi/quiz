package aux;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Objects;

public class Constants {
    public static final String wiki = "https://en.wikipedia.org/wiki/";

    public static final String languageDirectory = "language/";

    public static final String dataDirectory = "data/";
    public static final String languageDataDirectory = dataDirectory + "language/";
    public static final String wikidataDataDirectory = dataDirectory + "wikidata/";
    public static final String constellationsDataDirectory = wikidataDataDirectory + "constellations/";

    public static float fontSizeMultiplier = 1.5F;

    public static float getFontSizeMultiplier() {
        return fontSizeMultiplier;
    }

    public static void setFontSizeMultiplier(float multiplier) {
        fontSizeMultiplier = multiplier;
    }

    public static BufferedReader getBufferedReaderForResource(String resource) {
        return new BufferedReader(new InputStreamReader(
                Objects.requireNonNull(Constants.class.getClassLoader().getResourceAsStream(resource))));
    }
}
