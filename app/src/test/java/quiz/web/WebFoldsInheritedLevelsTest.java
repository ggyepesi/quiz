package quiz.web;

import objectview.ViewableAdapter;
import objectview.annotations.DisplayField;
import objectview.annotations.Reference;
import objectview.plan.TypeShape;
import objectview.plan.ViewDefaults;
import objectview.viewconfig.ViewConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The web renders a field that inherits an ancestor's config as the desktop card does
 * (#368). Reported: History's position → replaces, a list of Position under a Position,
 * opened to nothing, because its members followed their own empty ticks. On the web a
 * member is a chip fetched under the config at its path; that config is now the
 * inherited one. A singleton offers its member's disclosure directly, and opening that
 * member shows the inherited fields one level at a time.
 */
class WebFoldsInheritedLevelsTest {

    static final class Office extends ViewableAdapter {
        @DisplayField private final String name;
        private final String country;
        @Reference Office predecessor;
        @Reference final List<Office> replaces = new ArrayList<>();

        Office(String name, String country) {
            this.name = name;
            this.country = country;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
        /** A pooled entity of a served type, so its chip fetches it by id. */
        @Override public String typeName() { return "Position"; }
    }

    static final class LocalOffice extends ViewableAdapter {
        @DisplayField private final String name;
        private final String country;
        @Reference LocalOffice predecessor;

        LocalOffice(String name, String country) {
            this.name = name;
            this.country = country;
        }
        @Override public String getIdentifier() { return name; }
        @Override public String getDisplayName() { return name; }
    }

    private final Office president = new Office("President", "Germany");
    private final Office emperor = new Office("Emperor", "German Empire");
    private final Office king = new Office("King of Prussia", "Prussia");

    WebFoldsInheritedLevelsTest() {
        president.replaces.add(emperor);
        emperor.replaces.add(king);
    }

    private static ViewConfig automaticConfig() {
        return ViewDefaults.newView(TypeShape.ofClass(Office.class));
    }

    @Test void anOpenedInheritedMemberShowsTheAncestorsFieldsOneLevelAtATime() {
        ViewableView card = ViewableJson.of(president, automaticConfig());

        ViewableView.Field replaces = field(card, "replaces");
        assertNull(replaces.size(), "the singleton needs no collection disclosure");
        ViewableView.Ref member = replaces.ref();
        assertNotNull(member);
        assertEquals("Emperor", member.name(), "the member's caption, ticked above");
        assertNotNull(member.via(), "fetched under the config at its path");

        ViewableView opened = ViewableJson.member(emperor, president, automaticConfig(),
                member.via().path());
        assertEquals("German Empire", field(opened, "country").value(),
                "the opened member renders by the inherited config");
        ViewableView.Field next = field(opened, "replaces");
        assertNull(next.size());
        assertEquals("King of Prussia", next.ref().name());
        assertNotNull(next.ref().via(), "the next member still has its own disclosure");
    }

    @Test void aScalarReferenceWithNoSelectedDisplayIsOnlyItsFieldName() {
        LocalOffice head = new LocalOffice("Head", "Here");
        LocalOffice predecessor = new LocalOffice("Predecessor", "There");
        head.predecessor = predecessor;
        ViewConfig config = ViewConfig.leaf();
        config.addField("name", ViewConfig.leaf());
        config.addField("country", ViewConfig.leaf());
        config.addField("predecessor", ViewConfig.leaf());

        ViewableView card = ViewableJson.of(head, config);
        ViewableView.Field predecessorField = field(card, "predecessor");

        assertEquals("empty", predecessorField.kind(),
                "a scalar reference is a terminal value, not a nested config branch");
        assertNull(predecessorField.ref());
    }

    private static ViewableView.Field field(ViewableView card, String name) {
        return card.fields().stream().filter(f -> f.name().equals(name))
                .findFirst().orElseThrow(() -> new AssertionError(name + " in " + card));
    }
}
