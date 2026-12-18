package domain.testing;

import domain.provenance.ManualEntity;
import objectview.annotations.DisplayField;
import objectview.annotations.Numeric;

/** Reflected language fixture for field-role and nested sorting tests. */
public final class Language extends ManualEntity {
    @DisplayField private final String name;
    @Numeric private final String speakers;

    public Language(String name, String speakers) {
        this.name = name;
        this.speakers = speakers;
    }

    @Override public String getIdentifier() { return name; }
    @Override public String getDisplayName() { return name; }
}
