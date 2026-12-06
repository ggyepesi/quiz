package domain.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Choosing a property-value condition and leaving its value empty is a draft. It is saved
 * as NONE, yet the property used to stay in the legacy discriminator mirror: Trees' Tree
 * class was saved with {@code discriminatorPid = P31} and no value beside a NONE condition.
 */
class IncompleteSubclassConditionLeavesNoDiscriminatorTest {

    @Test void aPropertyWithoutAValueIsNotMirroredIntoTheDiscriminator() {
        var clazz = new GeneratedClassModel();
        clazz.subclassCondition(SubclassCondition.propertyValue("P31", ""));

        assertEquals("", clazz.discriminatorPid());
        assertEquals("", clazz.discriminatorQid());
        assertEquals(SubclassCondition.Kind.NONE, clazz.subclassCondition().kind());
        assertFalse(clazz.hasSubclassCondition());
    }

    @Test void aCompleteConditionIsStillMirrored() {
        var clazz = new GeneratedClassModel();
        clazz.subclassCondition(SubclassCondition.propertyValue("P105", "Q7432"));

        assertEquals("P105", clazz.discriminatorPid());
        assertEquals("Q7432", clazz.discriminatorQid());
    }
}
