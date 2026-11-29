package domain.datasource.perseus;

import java.util.regex.Pattern;

/** The English book/chapter locator shared by declaration validation and the TEI reader. */
public record PerseusChapterUrn(String edition, String author, String work, String version,
                                String book, String chapter) {
    private static final Pattern CHAPTER = Pattern.compile(
            "(urn:cts:greekLit:(tlg[0-9]{4})\\.(tlg[0-9]{3})\\.(perseus-eng[0-9]+)):"
                    + "([1-9][0-9]*)\\.([1-9][0-9]*)");

    public static PerseusChapterUrn parse(String urn) {
        if (urn == null) return null;
        var match = CHAPTER.matcher(urn);
        return match.matches() ? new PerseusChapterUrn(match.group(1), match.group(2), match.group(3),
                match.group(4), match.group(5), match.group(6)) : null;
    }
}
