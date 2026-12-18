package domain.enrichment;

import org.junit.jupiter.api.Test;
import work.LogKind;
import work.LogNode;
import work.QueryContext;
import work.WorkflowRecorder;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WikimediaEntityLookupTest {

    @Test void logsTitleTotalsAndProgressAcrossRequests() throws Exception {
        var lookup = new WikimediaEntityLookup(uri -> """
                {"query":{"pages":[{"title":"Page 1","pageprops":{"wikibase_item":"Q1"}}]}}
                """);
        var titles = IntStream.rangeClosed(1, 53).mapToObj(index -> "Page " + index).toList();
        var recorder = new WorkflowRecorder(new LogNode(LogKind.WORKFLOW, "Review Wikipedia"));
        var progress = new CopyOnWriteArrayList<String>();
        recorder.setListener((root, added, terminal) -> root.steps().forEach(step -> progress.add(step.summary())));

        assertEquals(java.util.Map.of("Page 1", "Q1"),
                lookup.qidsByWikipediaTitles(titles).execute(new QueryContext().withRecorder(recorder)));

        var group = recorder.root().steps().iterator().next();
        assertEquals("Resolve 53 Wikipedia titles · 2 planned batches", group.title());
        assertTrue(progress.contains("0 of 53 titles checked"));
        assertTrue(progress.contains("50 of 53 titles checked · 1 resolved"));
        assertTrue(progress.contains("53 of 53 titles checked · 1 resolved"));
        assertEquals(java.util.List.of("Batch 1 of 2 — titles 1–50", "Batch 2 of 2 — titles 51–53"),
                group.steps().stream().map(LogNode::title).toList());
        assertTrue(group.summary().startsWith("1 of 53"));
    }

    @Test void resolvesSeveralWikipediaRedirectsWithOneRequest() throws Exception {
        java.util.concurrent.atomic.AtomicInteger requests =
                new java.util.concurrent.atomic.AtomicInteger();
        WikimediaEntityLookup lookup = new WikimediaEntityLookup(uri -> {
            requests.incrementAndGet();
            assertTrue(uri.toString().contains("titles=Wesir%7CRe"), uri.toString());
            return """
                    {"query":{
                      "redirects":[
                        {"from":"Wesir","to":"Osiris"},
                        {"from":"Re","to":"Ra"}
                      ],
                      "pages":[
                        {"title":"Osiris","pageprops":{"wikibase_item":"Q46491"}},
                        {"title":"Ra","pageprops":{"wikibase_item":"Q2831"}}
                      ]
                    }}
                    """;
        });

        var resolved = lookup.qidsByWikipediaTitles(java.util.List.of("Wesir", "Re"))
                .execute(new QueryContext());

        assertEquals(1, requests.get(), "titles share one batch request");
        assertEquals("Q46491", resolved.get("Wesir"));
        assertEquals("Q2831", resolved.get("Re"));
    }

    @Test void readsSeveralEntitiesWithOneRequest() throws Exception {
        java.util.concurrent.atomic.AtomicInteger requests =
                new java.util.concurrent.atomic.AtomicInteger();
        String json = """
                {"entities": {
                  "Q1": {"labels":{"en":{"value":"One"}}, "claims":{}},
                  "Q2": {"labels":{"en":{"value":"Two"}}, "claims":{}}
                }}
                """;
        WikimediaEntityLookup lookup = new WikimediaEntityLookup(uri -> {
            requests.incrementAndGet();
            assertTrue(uri.toString().contains("ids=Q1%7CQ2"));
            return json;
        });

        var entities = lookup.byQids(java.util.List.of("Q1", "Q2"))
                .execute(new QueryContext());

        assertEquals(1, requests.get());
        assertEquals("One", entities.get("Q1").label());
        assertEquals("Two", entities.get("Q2").label());
    }

    @Test
    void parsesNeutralTypedClaimsSitelinksAndQualifiers()
            throws Exception {
        String json = """
                {
                  "entities": {
                    "Q42970": {
                      "labels": {"en": {"value": "Amnesty International"}},
                      "descriptions": {"en": {"value": "human-rights organization"}},
                      "aliases": {"en": [
                        {"value": "AI"}
                      ]},
                      "sitelinks": {
                        "enwiki": {"title": "Amnesty International"}
                      },
                      "claims": {
                        "P154": [{
                          "rank": "preferred",
                          "mainsnak": {
                            "datatype": "commonsMedia",
                            "datavalue": {
                              "value": "Amnesty international Logo.svg"
                            }
                          },
                          "qualifiers": {
                            "P582": [{
                              "datatype": "time",
                              "datavalue": {
                                "value": {
                                  "time": "+2010-00-00T00:00:00Z",
                                  "precision": 9
                                }
                              }
                            }]
                          }
                        }]
                      }
                    }
                  }
                }
                """;
        WikimediaEntityLookup lookup =
                new WikimediaEntityLookup(uri -> json);

        WikimediaEntityLookup.EntityRecord entity =
                lookup.byQid("Q42970").execute(new QueryContext());

        assertEquals("Amnesty International", entity.label());
        assertEquals("AI", entity.aliases().getFirst());
        assertEquals("Amnesty International", entity.sitelink("enwiki"));
        WikimediaEntityLookup.Claim logo = entity.claims("P154").getFirst();
        assertEquals("preferred", logo.rank());
        assertEquals("commonsMedia", logo.value().datatype());
        assertEquals("Amnesty international Logo.svg",
                logo.value().stringValue());
        assertFalse(logo.deprecated());
        assertEquals("time",
                logo.qualifiers().get("P582").getFirst().datatype());
    }
}
