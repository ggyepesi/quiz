# Corroborated membership: deciding between Wikidata and Wikipedia

Status: agreed 2026-11-29. Structured article acquisition (#595) and saved Build decisions
(#587) are implemented. The policy (#589) is enabled in Egyptian Gods. Discovery (#594)
has read-only inspection and saving an exact sentence as evidence; other promotions remain.
Two parts, agreed together:
**discovery**, which measures where each owner's member list lives and changes nothing, and the
**policy**, which decides between those sources. Directive 9 in `CLAUDE.md` now carries the
agreed wording quoted under [Proposed directive change](#proposed-directive-change).
The plan, in context, is in `docs/datasource-architecture.html`.

## Find gaps in saved instances

Open **Discovery → Wikidata → Find gaps** and select the cards to check. **Saved relation
routes** checks the targets already found by the selected cards' recorded routes. **Wikidata
statement** reads one outgoing property of the selected cards. Choose the **Target class**
and the **Field to compare** when a suitable field exists. **Find property…** shows the
properties of a selected card. The statement comparison keeps Wikidata's series ordinal
when it is present.

The **Findings** view shows missing cards, missing links and targets that need review.
Each row links to the item and its evidence. The reason distinguishes an unretained route
result, a missing field or link, and exclusions explained by the current population settings.
If the field targets another domain, Find gaps checks that domain's saved cards. An
unavailable linked domain is reported as needing review.

## Discovery from a page

Open **Discovery → Wikipedia → Discover groups from Wikipedia → From a page**.
Choose the **Group template**, enter a public HTTPS page under **Page URL**, and click **Open page…**.
Click a linked name or select text and choose **Mark selection…**. In the prompt, label it
**Group** or **Member**. Mark the page title when it identifies the group. To mark several names
in one drag, highlight the list and choose **Mark selection… → Members list**.
Leave out dates and surrounding text. If a linked name is repeated in a web passage and
appears as plain text, highlight it to mark it.

**Preview matches** opens **Members of …** when it finds members and shows the pattern
above the results. **Groups** also shows the pattern and its source. If individual member
marks bound consecutive links in one passage, the preview includes the links between them.
**Members list** uses the names inside the highlighted text. **Members of …** shows each name, its evidence, and
whether it has a saved card. Unresolved names stay visible for review.

When a marked name has no Wikipedia or Wikidata link, **Wikidata candidates** shows the
matching entries next to the cited passage. Each entry links to Wikidata and includes its
description when available. The candidates are for review only: an unlinked name is identified
only by the one saved card with that name in the group template's class, and stays unresolved
when Wikidata also has another entry with exactly that name.

On [The Eight](https://en.wikipedia.org/wiki/The_Eight_(painters)), mark the page title as
**Group**, then highlight Róbert Berény through Lajos Tihanyi and choose **Members list**. Choose
**Movements** in Painting. The preview cites the article revision and keeps the later links
to influences outside the selected list. The result uses the existing group card, missing
member card, and cited membership reviews when you choose to save.

## Discovery from saved class instances

In Unified Workbench, choose the saved class in **Datasource instance selection**, then open
**Discovery → Wikipedia → Discover groups from Wikipedia → From saved instances**. The action shows the full class scope.
Enter the phrases that must precede an article link and the required Wikidata **instance of** item.
It checks the English introductions, verifies candidate links in their cited article passages,
and groups the results by Wikidata identity. **Needs review** shows individual items with the
source links available for checking. When Unified Workbench reloads instances, Discovery keeps
the selected class if it is still available and refreshes the cards in that class.

Select a result and use **Read members** with a sentence prefix from the group's article.
Review the consecutive linked names, their sources, and which already have cards. The two
reads are previews. Review and save the group card and any missing member cards through
reviewed generation. Select loaded members from one passage and use **Use selected sentence
as group-side list**. This saves the approved links within that sentence for the group's
membership policy. The action saves evidence and does not change the member list. The pilot
does not add Build steps or enable the policy on a field.

For Painting choose **Painter** and **Movements**. Use **one of** as an introduction link phrase,
**Q4502119** as the group type, and **The members of** as the sentence prefix when reviewing The Eight.

**Suggest configuration…** can draft the introduction phrases and the Wikidata type. Choose
**OpenAI** or **Claude** as the provider in the dialog. For OpenAI, set `OPENAI_API_KEY` in the
environment that launches Unified Workbench. For Claude, run `ant auth login` before launching it, or
set `ANTHROPIC_API_KEY`. In **Discover groups from Wikipedia**, open **Select instances**, add
one to five example cards, and use **Back to Discover groups from Wikipedia**. The chooser uses the
shared selection and shows the class and selected cards in separate tabs. Open **Suggest configuration…** and enter your Discovery
goal. For Painting, try Dezső Czigány as an example and ask for groups the painters belonged to.
The chosen model receives the goal and linked passages from the selected public Wikipedia articles
with their Wikidata types. The dialog remembers the last goal during the session. If the model asks
for clarification, you can reply before it makes a proposal. Discovery keeps citations that match the proposed
type and follow a proposed phrase. It keeps only phrases supported by those citations. The suggested configuration
shows the supporting evidence and gives the reasons for any citations or phrases under **Dropped during validation**.
If no phrase has a valid citation, Discovery reports why the sample did not support a suggestion.
**Preview sample** runs the existing Discovery checks on the same cards.
**Apply suggestion** copies the settings into the editor for use in this session. A project refresh clears
the proposed result. Query logs show the proposed phrases, type, cited articles, and the reason a
proposal failed validation. OpenAI receives a request with response storage disabled (`store: false`). [#184](https://github.com/ggyepesi/quiz/issues/184)

Claude is asked at low effort (`claude-opus-5-5` by default). If Claude declines the request, Anthropic's
server-side fallback may answer with another model; the suggestion names the model that answered.
Anthropic has no per-request equivalent of `store: false`: retention follows the terms of the Claude
Console organization that the credentials belong to. [#185](https://github.com/ggyepesi/quiz/issues/185)

## Discovery from a linked web list

Open **Discovery → Wikipedia → Preview groups from a linked list**. Enter the **List URL**
and press Enter or **Map page links…**. Click one entry in the page preview and review the
highlighted matches. Click another example if needed or choose a different match set.
**Review sample profile** opens the last clicked entry. Click its Wikipedia link,
then choose **Use page map**. **Back to list** lets you try another profile. The preview
shows the fetched page's text and links without scripts or images. Hovering a link names its
destination. **Show link rules** shows the **Entry link rule** and **Profile link rule** that
Discovery will use, so you can inspect or edit them. A rule that would match more than 50
entries is not offered; click an entry inside a smaller part of the page.

Choose **Add page map…** to name the two reviewed link rules and add them to the open
model's **Page maps**. **Save domain** or **Save model** writes them to the model file.
A name or a pair of rules that another page map already has is refused. When the reviewed rules
already belong to a page map, Discovery names it and disables **Add page map…**. If the model file
contains duplicate maps, it still opens. Fix the problem shown under **Page maps** before saving.
In the configuration outline, **Page maps** lists each map; **Edit page map…** changes its
name or either rule, and **Remove page map** removes it. To reuse a page map, enter another **List URL**, select the name under **Saved page map**,
and choose **Preview page map…**. The preview highlights the matches and selects the first
entry for **Review sample profile**. After reviewing its Wikipedia link, choose **Use page map**.
You can then run **Preview groups from a linked list** with the group criteria for this run.

The group preview checks up to 50 entries using their explicit English Wikipedia links.
Set the same **Introduction link after phrase**, **Group instance of**, and
**Members sentence starts with** criteria used by Wikipedia group discovery.
Each group card gives its cited member list, the matching entries and the documented
members missing from the list. An entry can match several groups. **Needs review**
names entries with missing or ambiguous links, unresolved identities or no match in the
cited member lists.

Use **Additional cited list** for a group documented by another page, including a group without
its own Wikidata item. Enter a group name, a page URL and the exact text before and after the
comma-separated names in one passage. Discovery looks up those names as Wikipedia titles, then
compares the resolved IDs with the IDs from the list entries. The card keeps the cited passage
and leaves the group's identity for review.

| Setting | WikiArt pilot |
| --- | --- |
| List URL | [WikiArt Eight](https://www.wikiart.org/en/artists-by-painting-school/eight) |
| Entry link rule | Click an artist name, such as **Bela Czobel**, and review the matching artists. |
| Profile link rule | Click **Wikipedia** in the profile’s links. |
| Introduction link after phrase | `a member of \| association with \| group of painters called` |
| Group instance of | [art group (Q4502119)](https://www.wikidata.org/wiki/Q4502119) |
| Members sentence starts with | `The members of` |
| Group name | `American Eight` |
| Cited list URL | [Milwaukee Art Museum exhibition](https://mam.org/exhibitions/the-eight-and-american-modernisms/) |
| Text before names | `American artists` |
| Text after names | `—traveled` |

The page map saves only the two link rules. The list URL and group criteria are session inputs.
After Build, select an identified candidate and its
**Group template** in **Group candidates**. For the Hungarian Eight, select **Movements**.
Use **Review group card…** if its card is missing, then **Review missing member cards…** to
review and save any missing cards through reviewed generation. Both actions keep their sources.
**Review cited membership…** opens the same cited review used for publication passages. Select
the cards to approve from the full cited roster, including members absent from the source list.
**Accept and save** keeps the selected links and the citation in curation, updates the open group, and
preserves the approved links on reopen. A group with an unresolved identity, such as the
American Eight, remains in the preview for identity review. A later Build reuses the saved curation.

## The problem

A group's Members can be fed by several configured sources that
disagree. Today the reader settles each disagreement by hand with a curation correction. The
Egyptian gods project made two such decisions on 2026-11-28, and both followed one pattern:

| Group | Wikidata, on the group (P527 has part) | Wikidata, on the members (P361 part of) | Wikipedia infobox `Rendered.Members` | Decision |
|---|---|---|---|---|
| Ogdoad (Q265177) | the 8 | the same 8 | — | keep the 8 |
| Ennead (Q233458) | none | Nephthys, Mut | Atum, Shu, Tefnut, Geb, Nut, Osiris, Isis, Set, Nephthys | the infobox's 9; Mut out |

The question was never "is Wikidata or Wikipedia more reliable". The group-side lists and
member-side claims play different roles. Ogdoad's one group-side list agrees with its
member-side claims; it is not an example of two agreeing group-side lists. This note makes
those distinctions part of a stored, visible field policy.

## Two kinds of claim

Every route or recipe that feeds a membership field makes one of two kinds of claim. The kind is
**stored on the route or recipe** (directive 13), shown in the field editor, and never inferred
from a property number or a name.

- **Group-side list** — an authored statement of the whole membership, made on the owner:
  Wikidata P527 on the group; the infobox Members row on the group's own article; a configured
  table column on the group's article.
- **Member-side claim** — an assertion made by one member about the owner: P361 or P463 pointing
  at the group.

## Discovery: where each owner's member list lives

Before a policy can weigh sources, someone has to know which routes and rows state whole lists
and which owners they cover. The per-group fixes of 2026-11-28 (the Ennead's replace QID, the
Theban Triad's sentence recipe, the Nephthys-only admission) were that work done by hand for one
group at a time and then frozen into class configuration. Discovery does it once for every owner
of a class.

**Scope.** One configured member collection, such as Members on the Groups of Egyptian deities
template, over its loaded groups.

**What it measures**, from retained evidence only:

1. **Wikidata routes.** For each configured route, which owners it reached members for and which
   it reached nothing for. Route matches already carry their terminals, retained status and
   statement ids (#590); discovery reads them and re-derives nothing.
2. **Infobox rows.** Across all owners, which rendered infobox labels contain links that resolve
   to exactly one loaded compatible instance, and for how many owners: "Members resolves for 9
   of 12 groups; Consort for 1".
3. **Article structures.** Sections, sentences, lists and table columns whose links resolve to
   the target class, ranked by how many resolved links they hold, with their exact location and
   revision. The Triad's "The group consisted of" sentence appears here as a candidate rather
   than as a hand-typed recipe.
4. **Linked but not loaded.** Links from any of the above that resolve to an entity outside the
   loaded population, with what its retained P31 says. Nephthys appears here: linked from the
   Ennead's infobox and by her own P361, not an `EgyptianDeity`.
5. **Agreement per owner.** For each owner, whether its group-side lists agree, disagree or
   exist on one side only, and which member-side claims they corroborate. This is the policy's
   reliability report computed before the policy runs.

**Rules.**

- **Inspection only** (directives 10 and 23). Opening discovery, selecting a row or reading a
  measure changes no configuration, population or instance.
- **Retained evidence only.** Discovery never fetches. Owners without the needed artifact are
  counted and named, and sent to Enrich, as Find data already does for unread infoboxes.
- **Measures carry their instances.** Every count opens the owners and members it counts, as
  ordinary viewables in the Discovery workbench (the pattern of `RelationProfileRows`).
- **One question, one walk.** Discovery and `MembershipEvidence` resolve links with the same
  resolver over the same retained artifacts; discovery is that explanation over a whole class.

**Available in the first slice.** In Discovery, open **Membership evidence → Inspect
membership sources**, choose a declared group-member field and run the inspection. It reads
all loaded owners of that class, not the datasource sample. Owner and member links open the
original instances in ObjectView. The report shows saved Wikidata matches and claims, rendered
infobox coverage, retained sections/sentences/lists/table columns, and row-versus-route overlap
of known links. Overlap does not treat either source as authoritative. An unknown link is not
reported as an unloaded entity; identity and P31 are shown only where already retained. A section
counts only its own blocks' links; its subsections are separate locations.
`docs/membership-sources.txt` is the checked-in measurement for Egyptian Gods.

On **Wikipedia article structures**, select a sentence and use **Use selected sentence as
group-side list**. Choose the compatible links that actually name members. The action saves
the approved link positions with the source sentence in curation. Build and Membership review
resolve those links in the retained sentence and cite its revision. Older whole-sentence
selections still use all their links.
If neither the generated inputs nor the previous snapshot has the article, Build
fetches just the selected article through the shared acquisition step. The Membership
review preview never fetches it. An unrelated revision does not invalidate the selection; if the sentence or its links
change, Build asks the user to select it again rather than clearing the group's members.

**Promotions.** Each is an explicit, verb-labelled command that names its target and is saved
only by Save model/domain:

- **Declare claim kind** — mark a route or evidence recipe as a group-side list or a member-side
  claim (the stored fact the policy reads).
- **Use for the class** — add the measured infobox row, or a structural pattern found across
  owners, as an evidence recipe on the field. A single-owner location is never promoted as a
  per-owner recipe; it is shown as that owner's evidence.
- **Admit** — add selected linked-but-unloaded entities to a named `PopulationSelection`
  referenced by the member class's population, so the next Generate acquires them. Admission
  stays a separate construct and is never a side effect of membership.

**Prerequisite.** Measures 3 and 4 need structured articles retained for the owner class. That is
one Enrich-style acquisition through the shared batch executor (progress, retry, cancellation,
examined-empty kept apart from failure), replacing Build's single-owner article read.

## The policy

A membership field may opt into **Agreement and group-side lists decide; review the rest**. For
each owner, with links to unloaded entities set aside:

1. Two or more group-side lists that agree are accepted (see the Four Sons of Horus test below).
2. A single group-side list is accepted (Ennead's infobox).
3. A member-side claim corroborated by a group-side list is accepted (Ogdoad's `P361` claims and
   Nephthys's `P361` claim).
4. An uncorroborated member-side claim is not added automatically; it becomes a review item (Mut).
   The reviewer can keep the group-side list alone, or explicitly add the unmatched claims.
5. Group-side lists that disagree go to review. The decision is persisted (#587) and never asked
   again until one of the lists changes.
6. With no group-side list at all, member-side claims stand as today.

Without the opt-in, nothing changes: primary routes fill the field and evidence recipes propose.

**Evidence with a recorded shared origin counts once.** Rules 1 and 3
count agreement between pieces of evidence unless retained provenance records that they share
an origin. A DBpedia extract and the Wikipedia list it came from are one list; a MANTO assertion
and a Perseus passage of the same ancient account do not corroborate each other. Keep those
records separately inspectable, but count their shared origin only once, so retained provenance
must record what each derived piece was taken from. Unknown provenance does not stop evidence
from counting as agreement under this policy, and agreement is not proof of independence.
Ogdoad and Nephthys keep their rule 3 outcomes without needing proof about the sources behind
the Wikidata claims or the infobox row. Requiring proof of independence would be a stricter,
separately chosen opt-in. Rule 2 is unchanged.
See [Datasource evidence types and uses](datasource-evidence-types.md). Accepting new members and assigning their classes and identities is described in
[Accepting curated data](curation-acceptance-and-identity.md).

## What it reuses

- **Route coverage** records the owner, field, route ID, terminal entity, and whether the terminal
  survived in the acquired field. The policy reads those recorded matches and the route's declared
  claim kind. The saved group decision records which candidates became members.
- **Build-time infobox links** (`WikipediaBuildLinks`) already read the group-side
  Wikipedia list during Build through the shared acquisition and stop on conflicts. The policy
  generalises their conflict step rather than adding a second one.
- Build saves the applied decision, typed members and supporting links on the group. The
  configured field supplies evidence and keeps its own values. An explicit review choice lives
  in curation and is reusable for the same evidence. Remap and serving read the saved group.
- The snapshot preserves Build's direct members. Opening the project applies manual group additions
  and removals from the curation sidecar. Older authoritative field corrections still use
  **Kept saved curation**. Build leaves those groups under curation and continues with the others.
- **Persisted review decisions** (#587) make rule 5 repeatable in unattended builds. Build already
  saves rendered-infobox link choices and skips in the curation sidecar. It reuses them only for
  the same owner, field, row and link, with the same row text, linked entries and typed candidates.
  An unrelated article revision does not invalidate a decision. These are review records, not
  field corrections; the corroboration policy can build on that distinction. The Build plan's
  **Saved decisions** tab lists them, and **Forget decision** removes one so the next Build asks
  again.

## Boundaries

- **Admission stays separate.** The policy decides which loaded entities are members; a route
  links but never admits. An explicit, cited review in curation admits Nephthys to
  `EgyptianDeity` (#603). The final Generate step exposes **Reviewed admissions** as a
  population input, acquires those exact identities alongside its normal populations, and
  invalidates its checkpoint if the requested identities change. This does not decide the
  originating group's list: Ennead's saved membership decision remains separate.
- **Agreement is not truth.** Infoboxes are sometimes copied from Wikidata and the reverse.
  Rule 5 keeps a person on real disagreements, and the report below says when the policy should
  not run unattended.
- **Declared, never guessed.** No claim kind, precedence or policy is inferred from a source's
  name, a property number or sampled values.

## Reporting

Each run reports, per field and owner class: owners decided by agreement, by a single group-side
list, by corroboration, sent to review, and left to member-side claims only. Across the
population this is the source-reliability measure: a field whose sources disagree for a large
share of owners is a field to review by hand, not to automate.

## Proposed directive change

Directive 9 currently allows two Build-time exceptions by name (rendered infobox links and one
configured sentence). Proposed replacement for those sentences, to be agreed and then edited into
`CLAUDE.md` by the user:

> A membership field may opt into corroborated membership (`docs/corroborated-membership.md`).
> Its routes and evidence recipes then declare whether they state a group-side list or make a
> member-side claim. The policy may keep or add an already-loaded compatible member without a
> review card only when agreeing group-side lists, a single group-side list, or a group-side list
> corroborating a member-side claim supports it, and records each outcome as a curation decision
> with its sources and rule. Disagreeing group-side lists and uncorroborated member-side claims
> go to review, whose decisions are persisted. The policy never admits an entity. Discovery
> measures where member lists live from retained evidence and changes nothing; only its explicit
> promotions change configuration or populations.

## What it retires

The Egyptian Gods rollout removed its per-owner infobox replacement for Ennead and its
Build sentence recipe for Theban Triad (#592). The field now uses the same membership
policy for every group. Ennead reuses the saved Keep decision for matching evidence;
Theban Triad uses its sentence selected in curation. The staged live Build and the
promoted project had identical member identities in all 12 groups.

The membership-policy rollout initially kept both admission graphs. The #603 Ennead slice
replaced just its one-off graph and two selections with the reviewed admission. A clean
Build, reload, and offline Remap retained Nephthys and the saved Ennead decision. The
[typed membership baseline](../data/wikidata/egyptiangods/egyptiangods.membership.tsv) matches
all 12 groups after applying curation. Ogdoad's admission graph and the table review recipes
remain unchanged.

## Order of work

1. Agree this note and the directive wording.
2. Batched retention of structured articles for an owner class.
3. Persisted review decisions (#587).
4. Membership source discovery with its three promotions.
5. Declared claim kinds on routes and evidence recipes.
6. The corroboration policy and its report.
7. Retire the per-group constructs and regenerate.

## Forcing tests

- Discovery over the saved Egyptian Gods evidence reports the Ogdoad's `P527` group-side list
  agreeing with its `P361` member-side claims, and the Ennead's infobox list agreeing with
  Nephthys's `P361` claim but not Mut's. Before admission it reports Nephthys as linked but
  not loaded.
- Opening discovery and selecting any measure leaves the model, populations and snapshot
  byte-identical, and performs no request.
- An owner without the retained artifact is counted as unread and named, never as an empty list.

- Ogdoad and Ennead, from retained evidence, produce exactly today's hand decisions with no
  review item except Mut.
- **Rule 1 — Four Sons of Horus (`Q727053`).** Use two whole lists stated on the group:
  [the Wikidata item's `P527` claims](https://www.wikidata.org/wiki/Special:PermanentLink/2556093011#P527)
  and [the names enumerated in the Wikipedia lead](https://en.wikipedia.org/wiki/Special:PermanentLink/1387857680).
  Supply both as resolved group-side lists with the same four loaded members: Imsety (`Q1128502`),
  Hapy (`Q1141220`), Duamutef (`Q1164867`), and Qebehsenuef (`Q1344074`). Use fixed inputs,
  no member-side claims and no live requests; this
  tests the policy, not name resolution. With no recorded shared origin, assert that the decision
  accepts exactly the four under rule 1, records both lists, and creates no review item. In a
  second fixture, mark the two lists as having a shared origin: assert that they count as a single
  list under rule 2, not as agreement under rule 1.
- Disagreeing group-side lists stop an unattended build at `AWAITING_DECISION`; a persisted
  choice lets the next build pass without asking.
- A route without a declared claim kind cannot be used by the policy (validation error), and
  the policy never changes a field that did not opt in.

## First implementation slice

The offline acceptance fixture opts the group member field into `corroboratedMembership`.
Its Wikidata relation routes declare a `membershipClaimKind` of `GROUP_LIST` or `MEMBER_CLAIM`;
a retained rendered infobox row declares `GROUP_LIST` with the legacy per-owner Build mode off.
ModelBuilder exposes **Agreement and group-side lists decide; review the rest** on the
collection field selected as the template’s Members source. Build may add or remove group members.
The field’s **Explanation** tab and the Build plan show that effect beside the individual
sources’ acquisition effects.
In **Edit Wikidata relationships…**, set **Membership claim** on the first row of each route: **Group-side
list**, **Member-side claim**, or **Not set**. This is one authored choice for the whole route;
the property and direction do not infer it. The rendered Wikipedia infobox recipe exposes
its own **Membership claim** declaration. Use **Apply field source**, then save the project.
The Four Sons fixture supplies the already resolved Wikipedia lead list as a retained row. It
does not assert that the live article has such an infobox row, and this slice does not extract
lists from unstructured leads or switch on the policy in the shipped Egyptian Gods model.

Build and **Membership review** use the same evaluator and retained evidence. In Unified
Workbench, open **Build → Project → Membership review → Review saved membership…**. This
reads the saved evidence without running Build, even when the last Build was already up
to date. In ModelBuilder, **Membership review** is a tab in the planned build. When Build
has not yet prepared new inputs, it prepares them first and stops if a choice is needed. A
changed list reopens review without replacing the last successfully saved output. The acceptance
test checks the reopened choice, offline Remap, and the generic Java HTTP endpoint.
Links without a compatible loaded member are counted and shown under their evidence, for both
Wikidata and Wikipedia. They do not add a member or stop Build. This is distinct from a source
that could not be read, or a link with several compatible loaded targets.

### Local Egyptian Gods pilot

**Egyptian Gods Membership Pilot** is a disposable, non-serving model prepared in the local
checkout, not a shipped project. Its companion snapshot is ignored by Git and is required
for this replay; committing only the model and its metadata would not make the pilot runnable
on another checkout. This two-group replay is separate from the shipped **Egyptian Gods**
project, which now uses the policy over all groups.

The pilot tests one policy on two groups using evidence already saved from Egyptian Gods.
It does not fetch new data or add new deities. Ennead's Wikipedia **Members** row lists nine,
including Nephthys, while a member-side Wikidata claim points from Mut to Ennead. Build asks
whether to **Keep the listed 9 members** or add Mut. Ogdoad's Wikidata group-side list agrees with its
member-side claims, so Build accepts its eight members without asking.

The policy and sources belong to **Group templates → Groups of Egyptian deities → Members**.
The template has no description class and accepts `DeityGroupMember` instances. In the Keep
dialog, **View membership configuration…** shows the template's saved Members settings in
read-only **Configuration** and **Explanation** tabs.
The Wikidata relationships are listed in
**Configuration** with clickable properties, direction, and claim kind. Clicking again brings that window forward;
closing either window returns the editor to the workbench. **View sources and member
lists…** shows the evidence for the group being reviewed.

An unchanged rerun reuses the saved result and says **Already up to date — nothing
changed**. To test the Keep dialog again, use a separately named local copy of the pilot's
model and snapshot without copying its curation or Build manifest. In the copy, open
**Build project → Execute**. While Ennead is awaiting a choice, Build says **Awaiting
membership decision**. Use **Stop build** to leave that copy undecided for another test.
The original pilot's saved choice and instances stay intact.

The pilot census counts modeled members, not every record needed to resolve a reference.
The original pilot's 69 `WikidataDynamicObject` entries were unstamped reference targets
already present in the retained input, not candidates reached by either group's membership
routes. They remain usable reference targets but no longer count toward any class after reload.
