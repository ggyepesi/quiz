package domain.transform;

import domain.datasource.SourceRef;
import objectview.field.FieldKind;
import objectview.field.LinkedTextSequence;
import objectview.field.FieldRef;
import objectview.field.FieldRole;
import objectview.field.FieldSchema;

import java.util.List;

/** Group provenance shown by ObjectView's membership evidence card. */
public final class GroupSource {
    public static final FieldRef FIELD = FieldRef.described(
            "@group-source", "Group source", FieldRole.NONE, FieldKind.TEXT,
            FieldKind.TEXT, "Linked text", false, false, null, false, false,
            false, true, "", false);
    public static final FieldSchema SCHEMA = () -> List.of(FIELD);

    public static LinkedTextSequence link(SourceRef source) {
        return LinkedTextSequence.of(LinkedTextSequence.link(source.sourceId(), source.recordUrl()));
    }

    private GroupSource() { }
}
