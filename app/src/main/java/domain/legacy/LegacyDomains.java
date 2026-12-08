package domain.legacy;

import flag.States;
import language.Languages;
import objectview.viewconfig.DomainViews;
import presidents.USPresidents;

import java.util.List;

/**
 * Hand-written domains that can be opened as conversion inputs.
 *
 * <p>They are not quiz products until TransformApp saves a configured snapshot. Keeping
 * this inventory with the domain boundary prevents either QuizFactory or TransformApp from
 * owning the same fact on behalf of the other.
 */
public final class LegacyDomains {
    public record Entry(String icon, String name, DomainViews views) { }

    private static final List<Entry> ENTRIES = List.of(
            new Entry("🏳️", "States", new States()),
            new Entry("🇺🇸", "US Presidents", new USPresidents()),
            new Entry("🗣️", "Languages", new Languages()));

    private LegacyDomains() { }

    public static List<Entry> entries() { return ENTRIES; }
}
