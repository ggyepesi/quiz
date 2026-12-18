package domain.datasource.wikipedia;

import domain.datasource.SourceRef;
import domain.datasource.api.DatasourceOperation;
import domain.datasource.api.SourceRecipe;
import objectview.Viewable;
import work.Query;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A registered operation that reads a Wikipedia article into groups of already loaded members.
 * Preview and Build run the same query; uncertain entries carry the problems that send them to
 * Membership review.
 */
public interface WikipediaGroupSource extends DatasourceOperation {

    Query<Reading> query(SourceRecipe recipe, List<? extends Viewable> cards);

    /** Refuses an incomplete or contradictory recipe with a reason the editor can show. */
    void validate(SourceRecipe recipe);

    /** How many distinct members each entry should identify, or null when any number may. */
    default Integer membersPerEntry(SourceRecipe recipe) { return null; }

    /** The member image field the source matches against, or blank when it reads no images. */
    default String memberImageField(SourceRecipe recipe) { return ""; }

    /** The names of configured text fields saved on the groups this source produces. */
    default List<String> groupTextFields(SourceRecipe recipe) { return List.of(); }

    /**
     * One entry of the article. {@code linkedPages} names the Wikipedia pages the entry relied on:
     * articles it links, or the File pages of the images it matched.
     */
    record ListEntry(String caption, String section, String groupQid, SourceRef source,
                     List<Viewable> members, List<String> linkedPages, List<String> problems,
                     Map<String, List<String>> identities, Map<String, List<String>> textFields,
                     List<Viewable> confirmedMembers) {
        public ListEntry(String caption, String section, String groupQid, SourceRef source,
                List<Viewable> members, List<String> linkedPages, List<String> problems,
                Map<String, List<String>> identities) {
            this(caption, section, groupQid, source, members, linkedPages, problems, identities, Map.of(), List.of());
        }

        public boolean awaitingReview() { return !problems.isEmpty(); }
    }

    record Group(String id, List<ListEntry> entries) {
        public ListEntry first() { return entries.getFirst(); }

        public List<Viewable> matchedMembers() {
            return entries.stream().flatMap(entry -> entry.members().stream()).distinct().toList();
        }

        /** Include only memberships that every entry agrees can be published before review. */
        public List<Viewable> confirmedMembers() {
            return first().confirmedMembers().stream().filter(member -> entries.stream().skip(1)
                    .allMatch(entry -> entry.confirmedMembers().contains(member))).toList();
        }

        public List<String> linkedPages() {
            return entries.stream().flatMap(entry -> entry.linkedPages().stream()).distinct().toList();
        }

        public String reviewReason() {
            var first = first();
            boolean conflict = entries.stream().skip(1).anyMatch(other ->
                    other.awaitingReview() != first.awaitingReview()
                            || !Set.copyOf(other.members()).equals(Set.copyOf(first.members())));
            String details = conflict ? "Several list entries make different claims about this group. " : "";
            return (details + entries.stream().flatMap(entry -> entry.problems().stream()).distinct()
                    .collect(Collectors.joining(" "))).strip();
        }
    }

    record Reading(List<Group> groups) { }
}
