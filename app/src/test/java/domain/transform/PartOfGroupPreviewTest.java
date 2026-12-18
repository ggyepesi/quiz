package domain.transform;

import domain.config.GeneratedProjectModelStore;
import domain.runtime.WikidataDynamicObject;
import objectview.Viewable;
import org.junit.jupiter.api.Test;
import wikidata.FakeWikidataSparqlClient;
import wikidata.api.FactDemand;
import wikidata.api.WikidataApiClient;
import wikidata.explore.query.logical.ConfiguredGraphDiscoveryQuery;
import wikidata.query.core.WikidataAccess;

import java.io.File;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartOfGroupPreviewTest {
    @Test void groupsLoadedCharactersByAcceptedPartOfTargetWithoutMergingOverlaps() throws Exception {
        var model = new GeneratedProjectModelStore().load(
                new File("../data/wikidata/mythology/mythology.model.json"));
        var savedGraph = model.findClass("DeityGroupDiscovery").graphSource();
        var originalEdges = savedGraph.nextNodes().getFirst().edges();
        var configurations = PartOfGroupPreview.configurations(model, "Character");
        assertEquals(1, configurations.size());
        var preview = configurations.getFirst();
        var step = preview.nextNodes().getFirst();
        assertEquals(List.of("P361"), step.edges().stream().map(edge -> edge.property().relationId()).toList());
        assertSame(savedGraph.nextNodes().getFirst().evidenceCondition(), step.evidenceCondition());
        assertTrue(PartOfGroupPreview.configurations(model, "DeityGroup").isEmpty());

        Viewable philemon = character("Q23034982", "Philemon");
        Viewable baucis = character("Q23034980", "Baucis");
        var loaded = List.of(philemon, baucis);
        WikidataApiClient api = new WikidataApiClient("test") {
            @Override public PartialStatements getStatementsByPropertyPartial(
                    List<String> qids, List<String> pids, BatchLog log,
                    StatementBatchCommitter committer) throws Exception {
                assertTrue(Set.of("P361", "P31", "P279").containsAll(pids));
                var facts = new java.util.LinkedHashMap<String, Map<String, List<ApiStatement>>>();
                for (String pid : pids) {
                    var values = new java.util.LinkedHashMap<String, List<ApiStatement>>();
                    for (String qid : qids) {
                        List<String> targets = switch (pid + " " + qid) {
                            case "P361 Q23034982" -> List.of("Q637209", "Q2", "Q3");
                            case "P361 Q23034980" -> List.of("Q637209");
                            case "P31 Q637209", "P31 Q2" -> List.of("Q28061934");
                            case "P279 Q28061934" -> List.of("Q20830276");
                            case "P31 Q3" -> List.of("Q5");
                            default -> List.of();
                        };
                        values.put(qid, targets.stream().map(target -> new ApiStatement(
                                qid + "$" + target, target, Map.of())).toList());
                    }
                    facts.put(pid, values);
                }
                committer.commit(qids, facts);
                return new PartialStatements(facts, 0, List.of());
            }

            @Override public Map<String, ApiEntity> getEntities(List<String> qids, List<String> pids,
                    Collection<FactDemand.EntityMetadata> metadata, BatchLog log) {
                return Map.of();
            }
        };
        var result = ConfiguredGraphDiscoveryQuery.preview(model, preview, loaded)
                .execute(WikidataAccess.of(new FakeWikidataSparqlClient(), api).bind());
        var groups = PartOfGroupPreview.groups(result, loaded).stream().collect(Collectors.toMap(
                PartOfGroupPreview.Group::qid, PartOfGroupPreview.Group::members));
        assertEquals(Set.of("Q637209", "Q2"), groups.keySet());
        assertEquals(List.of(baucis, philemon), groups.get("Q637209"));
        assertSame(baucis, groups.get("Q637209").getFirst());
        assertSame(philemon, groups.get("Q2").getFirst());
        assertEquals(originalEdges, savedGraph.nextNodes().getFirst().edges());
    }

    private static Viewable character(String qid, String label) {
        var member = new WikidataDynamicObject(qid, label);
        member.assignClass("Character");
        return member;
    }
}
