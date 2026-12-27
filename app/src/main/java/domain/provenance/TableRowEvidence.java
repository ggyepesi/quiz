package domain.provenance;

import java.util.List;

/** Evidence kept with the saved owner for a paired table row that needs a decision. */
public record TableRowEvidence(Site site, String caption, String reason, String sourceUrl, String recordId,
                               End first, End second, String appliedRecordId) {
    public TableRowEvidence(Site site, String caption, String reason, String sourceUrl, String recordId,
            End first, End second) {
        this(site, caption, reason, sourceUrl, recordId, first, second, null);
    }

    public TableRowEvidence withAppliedRecord(String id) {
        return new TableRowEvidence(site, caption, reason, sourceUrl, recordId, first, second, id);
    }

    public record Site(String ownerDeclaration, String field, String rowId) { }

    public record End(String ownerId, String text, List<String> linkedIds) {
        public End {
            linkedIds = List.copyOf(linkedIds);
        }
    }

    /** The reviewed facts and source link; a different revision or linked identity needs review again. */
    public record Proof(String sourceUrl, String recordId, End first, End second) { }

    public Proof proof() {
        return new Proof(sourceUrl, recordId, first, second);
    }
}
