# MANTO pilot: Jason and the Argonauts

Read-only comparison, 2026-11-30. Scope: Colchis and the return voyage around
Apollodorus, *Library* 1.9.23–25, not every record about Jason. This report is a review
artifact, not an import or a new datasource operation. No Build, model edits, curation,
or changes to `Episode` were made.

## Run the read-only pilot

In Unified Workbench or DiscoveryApp, open **Discovery → MANTO → Read Argonauts assertions**,
then press **Read Argonauts assertions**. No instance sample is needed: the input is the fixed
citation scope *Library* 1.9.23–25. Open **Assertions** under the action to see MANTO records,
their native role names, and exact Perseus links. A candidate link opens an original loaded
instance, of whatever class, only if MANTO publishes exactly one QID and that QID identifies
exactly one loaded instance; the candidate names its class. Missing and ambiguous mappings remain visible; nothing is accepted or saved.

The pilot checks three citation searches (at most 80 ties each) against up to 35 passage records
for *Library* 1.9. It reads up to 100 distinct referenced entities in batches of 25. The result
reports caps or missing responses rather than claiming complete coverage of the voyage. Check
**Query logs** for actual requests. The pilot neither fetches Perseus text nor serves MANTO data
through the web app.

## What the sources supplied

- [Perseus's Frazer edition](https://github.com/PerseusDL/canonical-greekLit/blob/master/data/tlg0548/tlg001/tlg0548.tlg001.perseus-eng2.xml)
  has 28 numbered sections in chapter 1.9. The text at the three selected sections gives
  the narrative, including details lost when it is reduced to a relation.
- [MANTO](https://www.manto-myth.org/manto) supplied 40 distinct **tie records**: 15 whose
  citation was exactly 1.9.23, 9 at 1.9.24, 14 at 1.9.25, and two citing overlapping ranges
  (1.9.17–23 and 1.9.24–26). These are 40 source records, not 40 distinct events. Two
  records identify Scheria as Corcyra at the same citation with identical assertion fields;
  the pilot keeps both source IDs. A range remains a range, not a claim about each section in it.
- The saved Mythology snapshot of 2026-11-30 00:37 (Budapest time) had 5,576 `Character`
  instances, 16 `Episode` instances and one `ClassicalWork`. It had no Argonaut voyage or
  Golden Fleece `Episode`. Jason was present with family and type fields, but without the
  actions and roles below. This is a gap in the **saved project**, not a claim that Wikidata
  has no information about the voyage.

## Assertions to review

Each row paraphrases a source-native assertion. Compare it with the cited passage before
deciding which domain field, if any, it should supply.

| MANTO record | Ancient evidence | What it adds, and what to review |
|---|---|---|
| [9414338](https://manto.unh.edu/viewer.p/60/2616/object/6582-9414338) | [*Library* 1.9.23](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.23/) | Jason overcomes the bulls in Colchis, aided by Medea and acting on Aeëtes' demand. The passage is more precise: he **yokes** the bulls. Preserve agent, helper, and issuer as different roles. |
| [9414343](https://manto.unh.edu/viewer.p/60/2616/object/6582-9414343) | [*Library* 1.9.23](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.23/) | MANTO gives Jason and Medea joint agency in taking the Fleece. The prose gives Medea the direct action of putting the guardian to sleep and taking the Fleece, with Jason accompanying her. Don't flatten the structured assertion into an unqualified `Jason took the Fleece`. |
| [9414348](https://manto.unh.edu/viewer.p/60/2616/object/6582-9414348) | [*Library* 1.9.24](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.24/) | Medea kills Absyrtus. Jason appears in a purpose role, not as the killer in this account. |
| [9414356](https://manto.unh.edu/viewer.p/60/2616/object/6582-9414356) | [*Library* 1.9.24](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.24/) | The Argo gives a prophecy near the Apsyrtides Islands. The actor here is a ship, not a `Character`. |
| [9587569](https://manto.unh.edu/viewer.p/60/2616/object/6582-9587569) | [*Library* 1.9.24](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.24/) | Circe purifies the travellers at Aeaea. Keep the place as the source's mythic location, rather than inventing a modern coordinate. |
| [9587583](https://manto.unh.edu/viewer.p/60/2616/object/6582-9587583), [11330856](https://manto.unh.edu/viewer.p/60/2616/object/6582-11330856) | [*Library* 1.9.25](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.25/) | Separate ties describe protecting Medea and Jason marrying her with Arete's aid. The prose makes Arete's intervention material to the tale; the ties give it an explicit role. |
| [9587598](https://manto.unh.edu/viewer.p/60/2616/object/6582-9587598) | [*Library* 1.9.24–26](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:1.9.24-1.9.26/) | A single route ties Colchis to Iolcos via 16 named places. Retain the source's range and the from/to/via roles; don't turn each waypoint into a new event. |

Perseus and MANTO's interpretation of **the same passage** are not independent corroboration.
A separate MANTO record, [11331496](https://manto.unh.edu/viewer.p/60/2616/object/6582-11331496),
attributes to Ovid, *Heroides* 12, an account in which Jason kills the guardian with Medea's
aid. That record is outside the 40 above. Keep both source claims; don't pick a universal
winner by provider priority or merge the agents.

## Candidate links to the saved snapshot

Join on a QID explicitly provided by MANTO, then require a loaded `Character` root with that
identity. The 67 distinct referenced MANTO entities yielded 16 single-QID character links,
one record with multiple QIDs, 21 single-QID records without a loaded `Character` of that
identity, and 29 without a MANTO QID. Those last categories include places, groups, and objects
that aren't supposed to link to `Character` at all. No links were applied.

- **Proposed:** Jason [Q176758](https://www.wikidata.org/wiki/Q176758), Medea [Q174278](https://www.wikidata.org/wiki/Q174278),
  Aeëtes [Q241971](https://www.wikidata.org/wiki/Q241971), Absyrtus [Q333658](https://www.wikidata.org/wiki/Q333658),
  Circe [Q187602](https://www.wikidata.org/wiki/Q187602), and Alcinous [Q496595](https://www.wikidata.org/wiki/Q496595).
  These cross transliterations without guessing from labels.
- **Ambiguous:** Athena has `Q37122` and `Q126916` on the MANTO record. `Q37122` is loaded;
  that alone doesn't resolve the two source mappings. Idmon has no MANTO QID here, and
  `Idmon` is the saved name of three `Character` instances. Don't choose one by spelling.
- **Not a character link:** Colchis has `Q183150`, but that is evidence for a place role,
  not a reason to create a `Character`. The Argonauts (`Q165510`) are a group; a mention of
  the group is not an assertion naming each crew member.

## How to repeat the comparison

The [MANTO release notes](https://www.manto-myth.org/blog/releasing-manto-data-into-the-wild)
describe the public API and downloads; the [data release](https://zenodo.org/records/22239985)
is CC BY-NC 4.0. Raw provider data was not added to the repository. Keep the reuse condition
visible when deciding whether and how this can be served.

1. Read the [live API schema](https://api.manto.unh.edu/project/2616/.openapi) and the `model/type`
   descriptions. Type `6582` is Tie; type `6581` is Passage; type `6580` is Entity.
2. Make three read-only `GET /data/type/6582/object/` searches, `search=Apollodoros 1.9.23`
   (then `.24` and `.25`), each with `limit=80&total=1`. The searches nominate records;
   the `Source` references (`32855`) identify the passage. Deduplicate by tie ID, check the
   passage against the chapter's returned passage records, and retain exact citations and
   overlapping ranges separately. Never use `search` labels alone to assert a relation.
3. Read the referenced Entity IDs in batches of at most 25, scoped to the `Wikidata`
   field (`32773`) and identifying information. Compare only published QIDs to the
   `Character` roots in `mythology.snapshot.json`. Review claims and links separately.

See [Datasource evidence types and uses](datasource-evidence-types.md) for why this read-only
assertion view is distinct from the Perseus passage reader and does not imply admission or
field automation.
