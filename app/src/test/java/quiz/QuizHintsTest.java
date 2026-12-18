package quiz;

import org.junit.jupiter.api.Test;
import objectview.ViewableAdapter;
import objectview.field.FieldPath;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuizHintsTest {
    @Test void aClueSharedByEveryAnswerIsShownWithoutAnExampleLabel() {
        var clue = QuizHints.choose(Stream.of("European", "European").iterator(), Function.identity());
        assertEquals("European", clue.field());
        assertFalse(clue.example());
    }

    @Test void aMissingOrDifferentClueDoesNotSuppressAnAvailableExample() {
        var clue = QuizHints.choose(Stream.of(null, "European", "Asian").iterator(), Function.identity());
        assertEquals("European", clue.field());
        assertTrue(clue.example());
        assertNull(QuizHints.choose(Stream.of((String) null).iterator(), Function.identity()));
    }

    @Test void aValueAlreadyShownInACollectionIsNotOfferedAsAHint() {
        var owner = new ViewableAdapter() {
            private final List<String> shown = List.of("European", "Asian");
            private final String repeated = "Asian";
            private final List<String> additional = List.of("Asian", "African");
            @Override public String getIdentifier() { return "example"; }
            @Override public String getDisplayName() { return "Example"; }
        };
        var visible = List.of(FieldPath.of("shown"));
        assertNull(QuizHints.newValue(owner, FieldPath.of("repeated"), visible, ignored -> null));
        assertEquals(List.of("Asian", "African"),
                QuizHints.newValue(owner, FieldPath.of("additional"), visible, ignored -> null));
    }
}
