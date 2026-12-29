package domain.membership;

import com.fasterxml.jackson.annotation.JsonInclude;
import domain.datasource.evidence.ContentDigest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/** One decision over resolved, typed evidence. Neither the reviewer nor Build has a second rule. */
public final class CorroboratedMembership {
    private CorroboratedMembership() { }

    public enum Kind {
        GROUP_LIST("group-side list"),
        MEMBER_CLAIM("member-side claims");

        private final String label;
        Kind(String label) { this.label = label; }
        public String label() { return label; }
    }
    public enum Rule {
        AGREED_LISTS("Agreeing group-side lists"),
        SINGLE_LIST("Single group-side list"),
        CORROBORATED("Group-side list corroborates member claims"),
        MEMBER_CLAIMS("Member-side claims without a group-side list"),
        NO_CLAIMS("No retained membership claims"),
        REVIEWED("Reviewed membership"),
        CURATED("Kept saved curation");
        private final String label;
        Rule(String label) { this.label = label; }
        public String label() { return label; }
    }

    /** The class declaration, never a mutable display/type name. */
    public record Identity(String declaration, String id) { }
    public record Site(Identity owner, String field) { }
    public record SetAside(String label, String url) { }

    public record Evidence(String key, Kind kind, String origin, String contentKey, List<Identity> members,
                           List<String> sources, List<SetAside> setAside) {
        public Evidence(String key, Kind kind, String origin, String contentKey,
                        List<Identity> members, List<String> sources) {
            this(key, kind, origin, contentKey, members, sources, List.of());
        }

        public Evidence {
            origin = origin == null ? "" : origin;
            members = ordered(members);
            sources = List.copyOf(sources);
            setAside = setAside == null ? List.of() : List.copyOf(setAside);
        }
    }

    /** What a review choice does, so a presentation never infers it from the choice's position. */
    public enum ChoiceRole { USE_LIST, KEEP_LIST, ADD_CLAIMED_MEMBERS }

    public record Choice(ChoiceRole role, String label, List<Identity> members) {
        public Choice { members = ordered(members); }
    }

    public record Decision(Site site, String evidenceKey, Rule rule, List<Identity> members,
                           List<Evidence> evidence) {
        public Decision { members = ordered(members); evidence = List.copyOf(evidence); }
    }

    /** An explicit whole-field choice is reusable only for the evidence that was reviewed. */
    public record ReviewChoice(Site site, String evidenceKey, List<Identity> members) {
        public ReviewChoice { members = ordered(members); }
    }

    /** An exact source sentence, optionally narrowed to particular links in source order. */
    public record WikipediaSentenceList(Site site, String documentId, String contentKey,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Integer> approvedLinks) {
        public WikipediaSentenceList {
            approvedLinks = approvedLinks == null ? List.of() : approvedLinks.stream().distinct().sorted().toList();
            if (!approvedLinks.isEmpty() && approvedLinks.getFirst() < 0) {
                throw new IllegalArgumentException("A selected Wikipedia link needs a valid position.");
            }
        }

        public WikipediaSentenceList(Site site, String documentId, String contentKey) {
            this(site, documentId, contentKey, List.of());
        }
    }

    public enum Conflict {
        LISTS_DISAGREE("Group-side lists disagree."),
        MEMBER_NOT_LISTED("Some member-side claims are not in the group-side list.");

        private final String reason;
        Conflict(String reason) { this.reason = reason; }
    }

    public record Assessment(Site site, String evidenceKey, List<Evidence> evidence, Decision decision,
                             Conflict conflict, List<Choice> choices) {
        public boolean awaitingDecision() { return decision == null; }
        public String reason() { return conflict == null ? "" : conflict.reason; }
        public ReviewChoice choose(int index) {
            return new ReviewChoice(site, evidenceKey, choices.get(index).members());
        }
    }

    public static Assessment assess(Site site, List<Evidence> facts, ReviewChoice saved) {
        var evidence = facts.stream().sorted(Comparator.comparing(Evidence::key)).toList();
        var key = fingerprint(evidence);
        var lists = evidence.stream().filter(source -> source.kind() == Kind.GROUP_LIST).toList();
        var claims = evidence.stream().filter(source -> source.kind() == Kind.MEMBER_CLAIM).toList();
        var claimedMembers = ordered(claims.stream().flatMap(source -> source.members().stream()).toList());
        if (evidence.isEmpty()) return decide(site, key, evidence, Rule.NO_CLAIMS, List.of());
        var distinctLists = lists.stream().map(Evidence::members).distinct().toList();
        if (distinctLists.size() > 1) {
            return ask(site, key, evidence, saved, Conflict.LISTS_DISAGREE, distinctLists.stream()
                    .map(members -> new Choice(ChoiceRole.USE_LIST, lists.stream().filter(list -> list.members().equals(members))
                            .map(Evidence::key).reduce((a, b) -> a + "; " + b).orElseThrow(), members)).toList());
        }
        if (lists.isEmpty()) return decide(site, key, evidence, Rule.MEMBER_CLAIMS, claimedMembers);
        var members = distinctLists.getFirst();
        if (!members.containsAll(claimedMembers)) {
            var extra = claimedMembers.stream().filter(candidate -> !members.contains(candidate)).toList();
            var combined = new ArrayList<>(members);
            combined.addAll(extra);
            return ask(site, key, evidence, saved, Conflict.MEMBER_NOT_LISTED,
                    List.of(new Choice(ChoiceRole.KEEP_LIST, "Keep the group-side list", members),
                            new Choice(ChoiceRole.ADD_CLAIMED_MEMBERS,
                                    "Keep the group-side list and add the claimed members", combined)));
        }
        long origins = lists.stream().map(list -> list.origin().isBlank()
                ? List.of("unrecorded", list.key()) : List.of("recorded", list.origin())).distinct().count();
        boolean corroborated = claims.stream().anyMatch(claim -> !claim.members().isEmpty()
                && lists.stream().anyMatch(list -> claim.origin().isBlank() || !claim.origin().equals(list.origin())));
        Rule rule = origins > 1 ? Rule.AGREED_LISTS : corroborated ? Rule.CORROBORATED : Rule.SINGLE_LIST;
        return decide(site, key, evidence, rule, members);
    }

    /** Report that the field is owned by curation; the generated list must not be changed. */
    public static Assessment keptByCuration(Site site) {
        return decide(site, "", List.of(), Rule.CURATED, List.of());
    }

    private static Assessment ask(Site site, String key, List<Evidence> evidence, ReviewChoice saved,
                                  Conflict conflict, List<Choice> choices) {
        if (saved != null && site.equals(saved.site()) && key.equals(saved.evidenceKey())
                && choices.stream().anyMatch(choice -> choice.members().equals(saved.members()))) {
            return decide(site, key, evidence, Rule.REVIEWED, saved.members());
        }
        return new Assessment(site, key, evidence, null, conflict, List.copyOf(choices));
    }

    private static Assessment decide(Site site, String key, List<Evidence> evidence, Rule rule, List<Identity> members) {
        return new Assessment(site, key, evidence, new Decision(site, key, rule, members, evidence), null, List.of());
    }

    private static List<Identity> ordered(List<Identity> values) {
        return values.stream().distinct().sorted(Comparator.comparing(Identity::declaration)
                .thenComparing(Identity::id)).toList();
    }

    /** Fingerprint semantic evidence, not labels, whole-page revision IDs or retrieval times. */
    private static String fingerprint(List<Evidence> evidence) {
        var input = new StringBuilder();
        evidence.forEach(item -> {
            append(input, item.key(), item.kind().name(), item.origin(), item.contentKey(), String.valueOf(item.members().size()));
            item.members().forEach(member -> append(input, member.declaration(), member.id()));
        });
        return ContentDigest.sha256(input.toString()).encoded();
    }

    private static void append(StringBuilder input, String... parts) {
        for (String part : parts) input.append(part.length()).append(':').append(part);
    }
}
