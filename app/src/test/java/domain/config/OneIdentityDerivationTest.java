package domain.config;

import canonical.KeyComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import domain.compile.CanonicalizationPlans;
import domain.runtime.WikidataDynamicObject;
import domain.testing.SavedDomainSnapshot;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What identifies an instance is worked out in one place.
 *
 * <p>It was worked out in two: {@code Canonicalizer} branched on the class kind to build
 * an identifier, and the plan compiler branched the same way to build a key. They agreed
 * — which is the dangerous state, because two derivations of one fact stay agreed only
 * until one of them learns something the other does not.
 */
class OneIdentityDerivationTest {

    @Test void theCompilerAsksTheModelRatherThanWorkingItOutAgain() {
        GeneratedClassModel person = new GeneratedClassModel("Person");
        person.classKind(ClassKind.SOURCE);

        assertEquals(Canonicalizer.keyComponents(person.classKind(), person.canonical()),
                CanonicalizationPlans.keyOf(person.classKind(), person.canonical()),
                "one derivation, reached from either side");
        assertEquals(List.of(KeyComponent.sourceIdentity()),
                CanonicalizationPlans.of(person).key());
    }

    /**
     * And the identifiers it produces are the ones already in the shipped snapshots.
     *
     * <p>Identity is joined from a key's values in order, so a change in how the key is
     * derived would show up as a changed identifier.
     */
    @ParameterizedTest
    @MethodSource("domain.testing.SavedDomainSnapshot#examples")
    void everySavedIdentifierStillFollowsFromItsKey(SavedDomainSnapshot snapshot, @TempDir Path workspace)
            throws Exception {
        List<String> wrong = new ArrayList<>();
        GeneratedProjectModel model = snapshot.loadModel(workspace);
        List<WikidataDynamicObject> all = snapshot.loadObjects();
        for (GeneratedClassModel clazz : model.classes()) {
            var key = CanonicalizationPlans.of(clazz).key();
            if (key.size() != 1 || key.get(0).kind() != KeyComponent.Kind.SOURCE_IDENTITY) continue;
            for (WikidataDynamicObject object : all) {
                if (object == null || !clazz.className().equals(object.typeKey())) continue;
                if (!object.getIdentifier().equals(object.qid()) && !object.qid().isBlank()) {
                    wrong.add(clazz.className() + ": " + object.getIdentifier() + " vs " + object.qid());
                }
            }
        }
        assertEquals(List.of(), wrong.stream().limit(5).toList(),
                "a source-identified instance is identified by its source id");
    }

    /**
     * Nothing else works out which identity regime applies.
     *
     * <p>Asking BOTH regimes is the signature of deriving one — a file that chooses
     * between source identity and owner identity is answering "what identifies this",
     * which now has one answer. Forwarding a single flag is not that:
     * {@code CompiledClass} and {@code ProductCompiler} each pass one along, and neither
     * builds a key. The first version of this guard flagged any mention and caught them,
     * which is a guard that would have to be relaxed at every unrelated accessor.
     */
    @Test void onlyOneFileChoosesBetweenTheIdentityRegimes() throws Exception {
        List<String> derivers = new ArrayList<>();
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = java.nio.file.Files.readString(file);
                if (source.contains("identityFromSource()")
                        && source.contains("identityFromOwner()")) {
                    derivers.add(file.getFileName().toString());
                }
            }
        }
        assertEquals(List.of("Canonicalizer.java", "ClassKind.java"),
                derivers.stream().sorted().toList(),
                "one file derives it, and the enum that defines the regimes; the plan "
                        + "compiler asks that file rather than choosing again");
    }
}
