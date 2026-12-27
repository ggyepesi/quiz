package domain.curation;

import domain.provenance.TableRowEvidence;
import domain.provenance.CitedText;

import java.util.List;
import java.util.Objects;

/** Sourced corrections and explicit decisions for records attached to both ends of a table link. */
public final class TableRecordCuration {
    private TableRecordCuration() { }

    public record Record(String id, String firstItem, String firstValue, String secondItem, String secondValue,
                         String label, List<CitedText> citations) {
        public Record {
            citations = List.copyOf(citations);
            if (citations.isEmpty()) throw new IllegalArgumentException("A linked record needs source evidence.");
        }
    }

    public record SourcedRecord(String ownerDeclaration, String field, Record record) { }

    public enum Action { REVIEW, ACCEPT, REJECT }

    public record Decision(TableRowEvidence.Site site, TableRowEvidence.Proof proof, Action action,
                           String firstValue, String secondValue, boolean useRecordId, String note) {
        public Decision {
            Objects.requireNonNull(site);
            Objects.requireNonNull(proof);
            Objects.requireNonNull(action);
            if (action == Action.ACCEPT && (blank(firstValue) || blank(secondValue)
                    || useRecordId && blank(proof.recordId()))) {
                throw new IllegalArgumentException("Choose both endpoint cards and a supported record identity.");
            }
        }

        private static boolean blank(String text) {
            return text == null || text.isBlank();
        }

        public boolean matches(TableRowEvidence row) {
            if (!site.equals(row.site())) return false;
            // A decision to await review follows the same cited row, even when more cards become available.
            return action == Action.REVIEW ? proof.sourceUrl().equals(row.sourceUrl()) : proof.equals(row.proof());
        }
    }
}
