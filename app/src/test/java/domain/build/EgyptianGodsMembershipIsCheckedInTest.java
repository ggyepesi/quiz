package domain.build;

import dataset.DomainStorage;
import domain.curation.ManualCuration;
import domain.transform.app.ConfiguredGroups;
import domain.transform.app.DomainCatalog;
import objectview.Viewable;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** #603: A population refactor must not silently change which typed instances belong to a group. */
class EgyptianGodsMembershipIsCheckedInTest {
    private static final String PROJECT = "Egyptian Gods";
    private static final DomainStorage STORAGE = DomainStorage.in(Path.of("../data/wikidata").toFile());
    private static final Path BASELINE = STORAGE.directory(PROJECT).toPath().resolve("egyptiangods.membership.tsv");
    private static final String HEADER = """
            # Egyptian Gods — effective membership after loading the saved domain and its curation
            # One row per typed member; a group with no members has one row with empty member columns.
            groupType	groupId	groupName	memberType	memberId
            """;

    @Test void allSavedGroupsKeepTheirExactTypedMembershipIncludingCuration() throws Exception {
        String comparisonRoot = System.getProperty("egyptian.membership.data");
        var storage = comparisonRoot == null ? STORAGE : DomainStorage.in(Path.of(comparisonRoot).toFile());
        var snapshot = storage.snapshotFile(PROJECT);
        if (comparisonRoot == null) {
            assumeTrue(snapshot.isFile(), "Build Egyptian Gods to compare the local snapshot; it is not checked in");
        } else {
            assertTrue(snapshot.isFile(), "No Egyptian Gods snapshot under " + comparisonRoot);
        }
        var domain = DomainCatalog.open(snapshot, storage.modelFile(PROJECT), storage);
        var binding = ConfiguredGroups.bindingForGroupClass(domain.groupRootBindings(), "EgyptianDeityGroup");
        assertNotNull(binding, "The loaded project must expose its configured groups");

        List<String> rows = new ArrayList<>();
        var groups = binding.root().getChildren().stream()
                .sorted(Comparator.comparing(group -> group.getKeyRef().getIdentifier())).toList();
        for (var group : groups) {
            assertTrue(group.description() == null, "Egyptian groups have no description class");
            String prefix = group.typeName() + "\t" + group.getKeyRef().getIdentifier()
                    + "\t" + group.getDisplayName() + "\t";
            List<String> members = group.getMembers().stream()
                    .map(EgyptianGodsMembershipIsCheckedInTest::typedKey).sorted().toList();
            assertEquals(members.size(), members.stream().distinct().count(), group.getDisplayName());
            if (members.isEmpty()) rows.add(prefix + "\t");
            else members.forEach(member -> rows.add(prefix + member));
        }
        String actual = HEADER + String.join("\n", rows) + "\n";
        if (Boolean.getBoolean("egyptian.membership.write")) Files.writeString(BASELINE, actual);
        assertEquals(Files.readString(BASELINE), actual,
                "Compare the typed membership, not just totals; only rewrite the baseline for an approved change");
    }

    @Test void theCheckedInBaselineIncludesSavedEnneadAndAssessorCurationWithoutASnapshot() throws Exception {
        assertTrue(Files.readString(BASELINE).startsWith(HEADER));
        var entries = Files.readAllLines(BASELINE).stream()
                .skip(3).map(line -> line.split("\t", -1)).toList();
        assertTrue(entries.stream().allMatch(row -> row.length == 5));
        assertEquals(12, entries.stream().map(row -> row[0] + "\t" + row[1]).distinct().count());
        assertEquals(7, entries.stream().filter(row -> row[3].isBlank() && row[4].isBlank()).count());
        var curation = ManualCuration.forSnapshot(STORAGE.snapshotFile(PROJECT));
        var kept = curation.membershipReviewChoices().stream()
                .filter(choice -> "Q233458".equals(choice.site().owner().id())).findFirst().orElseThrow();
        assertEquals(kept.members().stream().map(member -> "EgyptianDeity\t" + member.id()).sorted().toList(),
                baselineMembers(entries, "Q233458"));
        var assessorMembers = new ArrayList<>(curation.instances().stream()
                .filter(member -> "MaatAssessorRecord".equals(member.type()))
                .map(member -> member.type() + "\t" + member.id()).toList());
        var retainedDeities = curation.corrections().stream()
                .filter(correction -> "Q9133532".equals(correction.qid())
                        && "members".equals(correction.field()))
                .map(correction -> String.valueOf(correction.value()))
                .filter(id -> id.matches("Q[0-9]+"))
                .map(id -> "EgyptianDeity\t" + id).toList();
        assertEquals(38, assessorMembers.size());
        assertEquals(4, retainedDeities.size());
        assessorMembers.addAll(retainedDeities);
        assertEquals(assessorMembers.stream().sorted().toList(), baselineMembers(entries, "Q9133532"));
    }

    private static List<String> baselineMembers(List<String[]> entries, String ownerId) {
        return entries.stream().filter(row -> ownerId.equals(row[1]))
                .map(row -> row[3] + "\t" + row[4]).sorted().toList();
    }

    private static String typedKey(Viewable value) {
        return value.typeName() + "\t" + value.getIdentifier();
    }
}
