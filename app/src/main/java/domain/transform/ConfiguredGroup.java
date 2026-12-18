package domain.transform;

import objectview.Viewable;
import objectview.field.FieldPath;

import java.util.List;
import java.util.Optional;

/**
 * A read-only group supplied by the model. The authored group tree keeps it as
 * a reference. Template groups have their own records in the project snapshot.
 */
public interface ConfiguredGroup {
    /** The member field whose values produce this node's child groups, when defined. */
    default Optional<FieldPath> groupingField() { return Optional.empty(); }

    /** The primary input record used to describe this group's source. */
    default Viewable sourceRecord() { return null; }

    /** All input records that contribute to this group. */
    default List<Viewable> sourceRecords() {
        var record = sourceRecord();
        return record == null ? List.of() : List.of(record);
    }
}
