package quiz.web;

import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Reference;
import objectview.annotations.Role;
import objectview.field.FieldRole;
import objectview.render.ReferenceRow;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The web card uses the same executor as the desktop card. Selected fields follow
 * the empty-field choice, DISPLAY is the caption, a scalar reference to an object
 * with its own card navigates ("Open" without its DISPLAY), a displayed collection
 * carries its size, and a member fetched later renders under its
 * collection's config.
 */
class ViewableJsonFollowsTheTicksTest {

    private final Person lang = new Person("Fritz Lang", "1890-12-05");
    private final Person helm = new Person("Brigitte Helm", "1906-03-17");
    private final Film film = new Film(lang, List.of(helm, lang));

    @Test void provenanceIsMarkedByRoleForTheBrowserToggle() {
        var config = ViewConfig.leaf();
        config.addField("evidence", ViewConfig.leaf());
        config.addField("title", ViewConfig.leaf());
        var view = ViewableJson.of(new SourcedValue(), config);

        assertEquals(Boolean.TRUE, field(view, "evidence").sourceField());
        assertNull(field(view, "title").sourceField());
    }

    private static final class SourcedValue extends ViewableAdapter {
        @Role(FieldRole.PROVENANCE) final String evidence = "recorded by the archive";
        final String title = "ordinary text";
        @Override public String getIdentifier() { return "source-example"; }
        @Override public String getDisplayName() { return "Source example"; }
    }

    @Test void theDefaultShowsPopulatedTopLevelFieldsAndEachObjectsCaption() {
        ViewableView view = ViewableJson.of(film);

        assertEquals("Metropolis", view.name(), "DISPLAY is the caption");
        assertEquals(List.of("director", "cast"), names(view));

        ViewableView.Field director = field(view, "director");
        assertEquals("ref", director.kind());
        assertEquals("Fritz Lang", director.ref().id(), "a navigation chip");
        assertEquals("Fritz Lang", director.ref().name());

        ViewableView.Field cast = field(view, "cast");
        assertEquals(2, cast.size());
        assertEquals(Boolean.FALSE, cast.open(), "a collection starts folded");
        assertEquals(List.of("Brigitte Helm", "Fritz Lang"),
                cast.refs().stream().map(ViewableView.Ref::name).toList());
        assertTrue(cast.refs().stream().allMatch(ref -> ref.id() == null
                        && ref.inline() == null),
                "a member with only its caption ticked is the caption alone");
    }

    @Test void anUntickedDisplayLeavesNoCaptionAndTheReferenceReadsOpen() {
        ViewConfig director = ViewConfig.leaf();
        director.addField("birthDate", ViewConfig.leaf());
        ViewConfig config = ViewConfig.leaf();
        config.addField("director", director);

        ViewableView view = ViewableJson.of(film, config);

        assertEquals("", view.name());
        assertEquals(List.of("director"), names(view), "unticked fields are absent");
        assertEquals(ReferenceRow.NAVIGATION_LABEL,
                field(view, "director").ref().name());
    }

    @Test void aMissingCollectionIsCountedOnlyWhenEmptyFieldsAreShown() {
        var noCast = new Film(lang, null);
        ViewConfig config = ViewConfig.leaf();
        var display = ViewConfig.leaf();
        display.addField("name", ViewConfig.leaf());
        config.addField("cast", display);
        assertEquals(List.of(), names(ViewableJson.of(noCast, config)));

        ViewableView shown = ViewableJson.of(noCast, config.emptyFieldsVisible(true));
        assertEquals(0, field(shown, "cast").size());
        assertEquals(Boolean.FALSE, field(shown, "cast").open());
    }

    @Test void aMemberIsFetchedUnderItsCollectionsConfig() {
        ViewConfig member = ViewConfig.leaf();
        member.addField("name", ViewConfig.leaf());
        member.addField("birthDate", ViewConfig.leaf());
        ViewConfig config = ViewConfig.leaf();
        config.addField("cast", member);

        ViewableView.Ref first = field(ViewableJson.of(film, config), "cast").refs().get(0);

        assertEquals("Brigitte Helm", first.id(), "a member with a body is fetched by id");
        assertEquals(new ViewableView.Via("Movie", "Metropolis", "cast"), first.via());
        assertNull(first.inline());
    }

    @Test void theFetchedMemberShowsWhatItsCollectionTicks() {
        ViewConfig member = ViewConfig.leaf();
        member.addField("birthDate", ViewConfig.leaf());
        ViewConfig config = ViewConfig.leaf();
        config.addField("cast", member);
        ViewableView.Ref chip = field(ViewableJson.of(film, config), "cast").refs().get(0);

        assertEquals(new ViewableView.Via("Movie", "Metropolis", "cast"), chip.via());
        ViewableView fetched = ViewableJson.member(helm, film, config, chip.via().path());

        assertEquals(fetched, chip.inline(), "a member with no caption starts open");
        assertEquals("", fetched.name(), "the member's DISPLAY is not ticked");
        assertEquals(List.of("birthDate"), names(fetched));
    }

    @Test void aTickedScalarReferenceWithNothingUnderItShowsItsFieldName() {
        ViewConfig alone = ViewConfig.leaf();
        alone.addField("director", ViewConfig.leaf());
        ViewableView aloneView = ViewableJson.of(film, alone);
        assertEquals(List.of("director"), names(aloneView));
        assertEquals("ref", field(aloneView, "director").kind());
        assertEquals(ReferenceRow.NAVIGATION_LABEL,
                field(aloneView, "director").ref().name(),
                "without DISPLAY the terminal reference keeps navigation but leaks no value");

        ViewConfig birthDate = ViewConfig.leaf();
        birthDate.addField("birthDate", ViewConfig.leaf());
        ViewConfig config = ViewConfig.leaf();
        config.addField("director", birthDate);

        ViewableView view = ViewableJson.of(film, config);

        assertEquals("ref", field(view, "director").kind(),
                "the director still has its own card, so it navigates");
        assertEquals(ReferenceRow.NAVIGATION_LABEL, field(view, "director").ref().name(),
                "its DISPLAY is unticked, so the link names the action");
        assertEquals(List.of("director"), names(view));
    }

    @Test void aRepeatedInlineObjectTargetsItsContainingCard() {
        var parent = new NestedValue();
        var child = new NestedValue();
        parent.related = child;
        child.related = parent;

        ViewConfig leaf = ViewConfig.leaf();
        leaf.addField("text", ViewConfig.leaf());
        ViewConfig middle = ViewConfig.leaf();
        middle.addField("related", leaf);
        ViewConfig root = ViewConfig.leaf();
        root.addField("related", middle);

        ViewableView card = ViewableJson.of(parent, root, (key, initiallyOpen) -> true);
        ViewableView.Ref repeat = field(field(card, "related").nodes().getFirst(), "related").ref();
        assertEquals("Already shown", repeat.name());
        assertEquals(1, repeat.ancestorDepth());
        assertNull(repeat.id(), "the target is already rendered, even without a saved address");
    }

    private static final class NestedValue extends ViewableAdapter {
        private NestedValue related;
        @SuppressWarnings("unused") private final String text = "value";
        @Override public String getIdentifier() { return ""; }
        @Override public String getDisplayName() { return ""; }
    }

    @Test void bothBooleanValuesAreRenderedLiterally() {
        ViewConfig config = ViewConfig.leaf();
        config.addField("enabled", ViewConfig.leaf());
        config.addField("archived", ViewConfig.leaf());

        ViewableView view = ViewableJson.of(new Flags(), config);

        assertEquals("true", field(view, "enabled").value());
        assertEquals("false", field(view, "archived").value());
    }

    private static List<String> names(ViewableView view) {
        return view.fields().stream().map(ViewableView.Field::name).toList();
    }

    private static ViewableView.Field field(ViewableView view, String name) {
        return view.fields().stream().filter(f -> name.equals(f.name()))
                .findFirst().orElseThrow(() -> new AssertionError(name + " not rendered"));
    }

    /** A served domain type: its typeName differs from the Java class, so it has a
     *  card of its own on the web. */
    private static final class Person extends ViewableAdapter {
        @DisplayField private final String name;
        @SuppressWarnings("unused") private final String birthDate;

        private Person(String name, String birthDate) {
            this.name = name;
            this.birthDate = birthDate;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
        @Override public String typeName() { return "Human"; }
    }

    private static final class Film extends ViewableAdapter {
        @DisplayField private final String title = "Metropolis";
        @SuppressWarnings("unused") @Reference private final Person director;
        @SuppressWarnings("unused") private final List<Person> cast;
        @SuppressWarnings("unused") private final List<Person> crew = List.of();

        private Film(Person director, List<Person> cast) {
            this.director = director;
            this.cast = cast;
        }
        @Override public String getIdentifier() { return title; }
        @Override public String getDisplayName() { return title; }
        @Override public String typeName() { return "Movie"; }
    }

    private static final class Flags extends ViewableAdapter {
        @SuppressWarnings("unused") private final boolean enabled = true;
        @SuppressWarnings("unused") private final boolean archived = false;
        @Override public String getIdentifier() { return "flags"; }
        @Override public String getDisplayName() { return "flags"; }
    }
}
