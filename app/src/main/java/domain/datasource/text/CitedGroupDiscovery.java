package domain.datasource.text;

import domain.datasource.evidence.ContentDigest;
import domain.datasource.evidence.EvidenceFragment;
import domain.datasource.evidence.SourceDocument;
import domain.enrichment.LoadedNameMatches;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import objectview.utils.UrlOpener;
import org.jsoup.Jsoup;
import wikidata.WikidataBinding;
import wikidata.WikidataIds;
import wikidata.query.WikidataQueryBuilder;
import wikidata.query.core.Datasource;
import wikidata.query.core.WikidataAccess;
import work.Query;
import work.QueryContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Reviews group names and member lists in supplied web pages. */
public record CitedGroupDiscovery(List<String> urls, List<String> groupTypes)
        implements Query<CitedGroupDiscovery.Result> {
    private static final int MAX_RECORDS = 8;
    private static final int MAX_NAMES = 12_000;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern PARENTHETICAL = Pattern.compile("\\s*\\(([^()]+)\\)");
    private static final Pattern INCLUDING = Pattern.compile("(?i)^including\\s+");
    private static final Pattern MEMBERS_OF = Pattern.compile("(?i)\\bmembers of\\s+$");
    private static final Pattern PERSON_NAME = Pattern.compile("[\\p{L}\\p{M}.'’\\-]+(?: +[\\p{L}\\p{M}.'’\\-]+)+");

    public CitedGroupDiscovery {
        urls = urls.stream().map(String::strip).distinct().toList();
        groupTypes = groupTypes.stream().map(String::strip).distinct().toList();
        if (urls.isEmpty() || urls.size() > MAX_RECORDS || urls.stream().anyMatch(url -> !PublicationSearch.https(url))) {
            throw new IllegalArgumentException("Enter between one and eight HTTPS page links.");
        }
        if (groupTypes.isEmpty() || groupTypes.size() > 8
                || groupTypes.stream().anyMatch(type -> !WikidataIds.isQid(type))) {
            throw new IllegalArgumentException("Choose between one and eight Wikidata item types for groups.");
        }
    }

    public record Identity(String qid, String label, String description) { }
    public record MemberMatch(String name, String qid, List<String> statements) { }
    public record RosterReview(Identity group, EvidenceFragment evidence, List<String> names,
                               boolean partial, List<MemberMatch> matches) { }
    public record Candidate(Identity group, List<EvidenceFragment> mentions, List<RosterReview> rosters) { }
    public record Ambiguous(String phrase, SourceDocument source, List<Identity> options, String reason,
                            List<RosterReview> rosters) { }
    public record Result(List<Candidate> candidates, List<Ambiguous> ambiguous, int sourcesRead) { }

    private record NameInRecord(String documentId, String name) { }
    private record Roster(EvidenceFragment evidence, List<String> names, boolean partial) { }
    private record NamedRoster(NameInRecord key, EvidenceFragment mention, List<Identity> groups, Roster roster) { }
    private record Mentions(Map<String, Identity> identities, Map<String, Map<String, EvidenceFragment>> byGroup,
                            Map<NameInRecord, Ambiguous> ambiguous, List<NamedRoster> rosters) { }

    @Override public String purpose() { return "Read member lists from supplied web pages"; }
    @Override public String queryType() { return "Cited text"; }
    @Override public String skeleton() { return "Web pages → member lists → Wikidata membership matches"; }
    @Override public Map<String, String> parameters() {
        return Map.of("Web pages", String.join("\n", urls), "Group types", String.join(", ", groupTypes));
    }

    @Override public Result execute(QueryContext context) throws Exception {
        var passages = new ArrayList<EvidenceFragment>();
        for (String url : urls) {
            passages.addAll(context.step("Read web page", "Cited web record", url, Map.of(), step -> {
                byte[] bytes = readPage(url);
                context.cancellation().throwIfCancelled();
                return paragraphs(url, bytes);
            }));
        }
        String sparql = WikidataQueryBuilder.namesOfDirectInstances(groupTypes, MAX_NAMES + 1);
        var names = context.step("Read names for the selected group types", "Wikidata", sparql, Map.of(), step -> {
            var rows = WikidataAccess.sparql(context, Datasource.WIKIDATA).query(sparql);
            if (rows.size() > MAX_NAMES) {
                throw new IOException("The group types have too many names for this preview. Choose narrower types.");
            }
            return rows;
        });
        var mentions = scan(names, passages);
        var groups = mentions.rosters().stream().flatMap(roster -> roster.groups().stream())
                .map(Identity::qid).distinct().toList();
        List<WikidataBinding> members = new ArrayList<>();
        for (int start = 0; start < groups.size(); start += 40) {
            context.cancellation().throwIfCancelled();
            var batch = groups.subList(start, Math.min(start + 40, groups.size()));
            String memberQuery = WikidataQueryBuilder.groupMemberNames(batch, MAX_NAMES + 1);
            members.addAll(context.step("Read Wikidata members for cited groups", "Wikidata", memberQuery,
                    Map.of("Groups", String.join(", ", batch)), step -> {
                        var rows = WikidataAccess.sparql(context, Datasource.WIKIDATA).query(memberQuery);
                        if (rows.size() > MAX_NAMES) {
                            throw new IOException("Too many Wikidata member names to compare. Choose narrower group types.");
                        }
                        return rows;
                    }));
        }
        return review(mentions, members, urls.size());
    }

    @Override public int rowCount(Result result) {
        return result.candidates().size() + result.ambiguous().size();
    }

    static byte[] readPage(String url) throws Exception {
        try (var input = UrlOpener.open(url)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("This page exceeds the 4 MB limit.");
            return bytes;
        }
    }

    static List<EvidenceFragment> paragraphs(String url, byte[] bytes) throws IOException {
        return paragraphs(url, bytes, false);
    }

    static List<EvidenceFragment> paragraphs(String url, byte[] bytes, boolean includeLinks) throws IOException {
        var page = Jsoup.parse(new ByteArrayInputStream(bytes), null, url);
        String title = page.title().isBlank() ? url : page.title();
        var document = new SourceDocument("cited-web-record", url, title, url, "",
                ContentDigest.sha256(bytes), Instant.now().toString());
        var content = page.selectFirst("main, [role=main], article");
        if (content == null) {
            content = page.body();
            content.select("body > header").remove();
        }
        content.select("footer, nav, aside, script, style, form, [hidden]").remove();
        List<EvidenceFragment> passages = new ArrayList<>();
        int number = 0;
        for (var element : content.select("h1, h2, h3, h4, p, li")) {
            if (element.children().stream().anyMatch(child -> !child.select("h1,h2,h3,h4,p,li").isEmpty())) continue;
            String text = element.text().strip();
            if (text.isEmpty()) continue;
            String section = "Text block " + (++number);
            var links = includeLinks ? element.select("a[href]").stream()
                    .filter(link -> PublicationSearch.https(link.absUrl("href")) && !link.text().isBlank())
                    .map(link -> new EvidenceFragment.Link(link.text(), link.absUrl("href"))).toList()
                    : List.<EvidenceFragment.Link>of();
            passages.add(new EvidenceFragment(document, section, 0, text.length(), text, links));
        }
        if (passages.isEmpty()) throw new IOException("No readable text on page " + url);
        return passages;
    }

    static Result match(List<WikidataBinding> names, List<EvidenceFragment> passages,
                        List<WikidataBinding> members, int sourcesRead) {
        return review(scan(names, passages), members, sourcesRead);
    }

    private static Mentions scan(List<WikidataBinding> names, List<EvidenceFragment> passages) {
        var items = new LinkedHashMap<String, WikidataDynamicObject>();
        var identities = new LinkedHashMap<String, Identity>();
        var aliases = new LinkedHashMap<String, Set<String>>();
        for (var row : names) {
            String id = row.qid("item");
            String label = row.value("label");
            if (!WikidataIds.isQid(id) || label == null || label.isBlank()) continue;
            items.computeIfAbsent(id, key -> new WikidataDynamicObject(key, label));
            identities.putIfAbsent(id, new Identity(id, label, row.value("description")));
            var groupNames = aliases.computeIfAbsent(id, key -> new LinkedHashSet<>());
            groupNames.add(label);
            String alias = row.value("alias");
            if (alias != null && !alias.isBlank()) groupNames.add(alias);
        }
        var matcher = LoadedNameMatches.of(items.values(), group ->
                List.copyOf(aliases.get(group.getIdentifier())));
        var mentions = new LinkedHashMap<String, Map<String, EvidenceFragment>>();
        var ambiguities = new LinkedHashMap<NameInRecord, Ambiguous>();
        var rosters = new ArrayList<NamedRoster>();
        for (var passage : passages) {
            var namesInPassage = matcher.find(passage.excerpt());
            for (var hit : namesInPassage.hits()) {
                String qid = hit.candidate().getIdentifier();
                var evidence = mention(passage, hit.offset(), hit.phrase());
                String wording = evidence.excerpt();
                var key = nameInRecord(evidence);
                var options = List.of(identities.get(qid));
                collectRoster(rosters, key, passage, evidence, options);
                // Ordinary single words can occur in completely unrelated prose. Keep
                // those hits reviewable, including their item details and citations.
                boolean singleWord = hit.phrase().codePoints().allMatch(Character::isLetterOrDigit);
                if (singleWord && !wording.matches("[A-Z]{2,}")) {
                    ambiguities.putIfAbsent(key, new Ambiguous(wording, passage.document(), options,
                            "Single-word match. Check what the page is referring to.", List.of()));
                    continue;
                }
                mentions.computeIfAbsent(qid, ignored -> new LinkedHashMap<>())
                        .putIfAbsent(passage.document().documentId(), evidence);
            }
            for (var hit : namesInPassage.ambiguous()) {
                var evidence = mention(passage, hit.offset(), hit.phrase());
                var key = nameInRecord(evidence);
                var options = hit.candidates().stream().map(Viewable::getIdentifier).map(identities::get).toList();
                collectRoster(rosters, key, passage, evidence, options);
                ambiguities.putIfAbsent(key, new Ambiguous(evidence.excerpt(), passage.document(), options,
                        "Several group items share this name.", List.of()));
            }
        }
        return new Mentions(identities, mentions, ambiguities, rosters);
    }

    private static EvidenceFragment mention(EvidenceFragment passage, int offset, String phrase) {
        return EvidenceFragment.positioned(passage.document(), passage.section(), offset,
                passage.excerpt().substring(offset, offset + phrase.length()));
    }

    private static NameInRecord nameInRecord(EvidenceFragment evidence) {
        return new NameInRecord(evidence.document().documentId(), normalize(evidence.excerpt()));
    }

    private static void collectRoster(List<NamedRoster> into, NameInRecord key, EvidenceFragment passage,
                                      EvidenceFragment mention, List<Identity> groups) {
        String text = passage.excerpt();
        int start = mention.startOffset();
        var parenthetical = PARENTHETICAL.matcher(text).region(mention.endOffset(), text.length());
        if (!parenthetical.lookingAt()) return;
        var inclusion = INCLUDING.matcher(parenthetical.group(1).strip());
        boolean partial = inclusion.find();
        var membership = MEMBERS_OF.matcher(text.substring(0, start));
        if (!partial && !membership.find()) return;
        String list = partial ? inclusion.replaceFirst("") : parenthetical.group(1);
        var names = Arrays.stream(list.split(",\\s*(?i:and\\s+)?|\\s+(?i:and)\\s+"))
                .map(String::strip).distinct().toList();
        if (names.size() < 2 || names.stream().anyMatch(name -> !PERSON_NAME.matcher(name).matches())) return;
        int citationStart = partial ? start : membership.start();
        var evidence = EvidenceFragment.positioned(passage.document(), passage.section(), citationStart,
                text.substring(citationStart, parenthetical.end()));
        into.add(new NamedRoster(key, mention, groups, new Roster(evidence, names, partial)));
    }

    private static Result review(Mentions mentions, List<WikidataBinding> members, int sourcesRead) {
        var rowsByGroup = new LinkedHashMap<String, List<WikidataBinding>>();
        for (var row : members) {
            rowsByGroup.computeIfAbsent(row.qid("group"), ignored -> new ArrayList<>()).add(row);
        }
        var comparisons = new LinkedHashMap<NameInRecord, List<RosterReview>>();
        var firstMention = new LinkedHashMap<NameInRecord, EvidenceFragment>();
        for (var named : mentions.rosters()) {
            firstMention.putIfAbsent(named.key(), named.mention());
            var roster = named.roster();
            var reviews = comparisons.computeIfAbsent(named.key(), ignored -> new ArrayList<>());
            for (var group : named.groups()) {
                var matched = overlap(group.qid(), roster.names(), rowsByGroup.getOrDefault(group.qid(), List.of()));
                reviews.add(new RosterReview(group, roster.evidence(), roster.names(), roster.partial(), matched));
            }
        }
        var groupRosters = new LinkedHashMap<String, List<RosterReview>>();
        comparisons.forEach((key, reviews) -> {
            var supported = reviews.stream().filter(value -> !value.matches().isEmpty())
                    .map(value -> value.group().qid()).distinct().toList();
            var ambiguity = mentions.ambiguous().get(key);
            if (ambiguity == null || supported.size() == 1) {
                String qid = ambiguity == null ? reviews.getFirst().group().qid() : supported.getFirst();
                mentions.ambiguous().remove(key);
                mentions.byGroup().computeIfAbsent(qid, ignored -> new LinkedHashMap<>())
                        .putIfAbsent(key.documentId(), firstMention.get(key));
                var rosters = groupRosters.computeIfAbsent(qid, ignored -> new ArrayList<>());
                reviews.stream().filter(value -> value.group().qid().equals(qid)).forEach(rosters::add);
            } else {
                String reason = supported.isEmpty() ? "No names uniquely match members of these Wikidata groups."
                        : "Names in the member list match members of more than one Wikidata group.";
                mentions.ambiguous().put(key,
                        new Ambiguous(ambiguity.phrase(), ambiguity.source(), ambiguity.options(), reason, List.copyOf(reviews)));
            }
        });
        var candidates = mentions.byGroup().entrySet().stream().sorted(
                Comparator.<Map.Entry<String, Map<String, EvidenceFragment>>>comparingInt(
                        entry -> entry.getValue().size()).reversed().thenComparing(Map.Entry::getKey))
                .map(entry -> new Candidate(mentions.identities().get(entry.getKey()),
                        List.copyOf(entry.getValue().values()),
                        List.copyOf(groupRosters.getOrDefault(entry.getKey(), List.of())))).toList();
        return new Result(candidates, List.copyOf(mentions.ambiguous().values()), sourcesRead);
    }

    private static List<MemberMatch> overlap(String group, List<String> names, List<WikidataBinding> members) {
        var byName = new LinkedHashMap<String, Map<String, Set<String>>>();
        for (var row : members) {
            String person = row.qid("person");
            if (!WikidataIds.isQid(person)) continue;
            String statement = switch (row.value("property")) {
                case "P463" -> person + "#P463";
                case "P527" -> group + "#P527";
                case null, default -> null;
            };
            if (statement == null) continue;
            for (String name : List.of(normalize(row.value("label")), normalize(row.value("alias")))) {
                if (!name.isEmpty()) byName.computeIfAbsent(name, ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(person, ignored -> new LinkedHashSet<>())
                        .add("https://www.wikidata.org/wiki/" + statement);
            }
        }
        var matches = new ArrayList<MemberMatch>();
        for (String name : names) {
            var people = byName.getOrDefault(normalize(name), Map.of());
            if (people.size() == 1) {
                var person = people.entrySet().iterator().next();
                matches.add(new MemberMatch(name, person.getKey(), List.copyOf(person.getValue())));
            }
        }
        return List.copyOf(matches);
    }

    private static String normalize(String text) {
        return text == null ? "" : Normalizer.normalize(text.strip(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }
}
