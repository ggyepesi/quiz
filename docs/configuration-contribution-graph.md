# The configuration graph

In Unified Workbench, open a saved project and choose **Build → Project → Build project →
Plan build → Configuration graph**. This read-only diagram shows how the saved classes,
fields and datasource rules connect. It uses the same inputs as the Build plan. Inspecting
the diagram does not execute a build or fetch from a datasource.

## Use the graph

| To do this | Use this control |
|---|---|
| Read what a box or arrow means | Click it. Click **Open configuration path** in the explanation when available to inspect the exact rule or field. |
| Focus on a class's fields | Click **+** on the class box. The diagram shows that class, its fields and their direct connections. Use **+** on a connected class to follow its fields. Click **−** on the focused class to return to the previous diagram and its zoom and position. |
| Read connections when fields are folded | Click a summary arrow in the overview to see the individual connections. |
| Move around the diagram | Drag the background to pan, scroll to zoom, or choose **Fit graph** to restore the full view. |
| Give the diagram more room | Choose **To window** inside the **Configuration graph** tab. **Back to panel** docks the same view. |
| Find a specific datasource recipe | Choose **Datasource contributions**, open a datasource and class, then select a rule and choose **Open configuration path**. **Back** returns to the selected link. |

**Graph controls…** shows the gestures in the workbench. Use the left mouse button for graph controls.
Right-click leaves the view in place. Boxes marked **Field** belong to classes. The arrow key
uses blue for datasource contributions, green for field relationships, dashed orange for
inheritance and dotted gray for other relationships. The arrow captions say what actually happens.
Boxes marked **Selection** supply starting instances to a graph. In Egyptian Gods, **Ogdoad only**
feeds **OgdoadMemberAdmission**. Click its arrow to inspect the admission rule.

## What the overview should explain

Start with what the project produces. For Egyptian Gods, that means deities, deity groups, the
members of each group, and useful fields on those records. The reader should be able to follow a
path from any output to the rule that produces it and from that rule to its inputs. To find out
when the rule runs, follow it into the Build plan. To find out why a rule was added, follow its
saved evidence where available.

A datasource name alone is too coarse. Wikidata supplies items, and specific properties determine
which items are deities or group candidates. Wikipedia supplies both an editorial category
used to find groups and individual articles used to fill fields. The item-to-article connection
is worth showing in its own right.

**Drawing 1 — Egyptian Gods at project scale**

```text
Wikidata items
  │ instance of Egyptian deity, including subclasses
  │ with an English Wikipedia article
  ▼
EgyptianDeity ── seeds Wikidata relation paths ───┐
                 and a group type check           │
                                                  ▼
Wikipedia category articles ── resolve QIDs ──► DeityGroupDescription
                                                  │
                                                  ▼
                                        Corresponding group articles
                                                  │ membership evidence
                                                  ▼
EgyptianDeity ─── supplies compatible targets ──► Group members
                                                  ▲
Saved table-row decisions ── supply assessor links┘
```

In the category branch, the articles supply identities via their recorded QIDs. In the Wikidata
branch, **DeityGroupDiscovery** starts from deities, follows **has part** in reverse or **part of**
or **member of** forward, then checks **instance of** and the **subclass of** hierarchy for
**group of mythical characters**. Both branches can produce instances of the declared
`DeityGroupDescription`. Their exact predicates, category name, scope, and limits remain available one
step down. [Egyptian Gods model](../data/wikidata/egyptiangods/egyptiangods.model.json)

Drawing 1 illustrates the intended reading order by hand. The workbench diagram projects the
saved model into class, field and datasource boxes with short labels on their connections.
Click a connection to see its configured method and Build placement. The configuration tree
remains the way into the declarations and editors.

## One rule with visible inputs and outputs

Each configured rule answers the same questions. Show these answers in the selected step's
details. The graph only needs the names that let the reader follow the path.

| Question | What the graph shows |
|---|---|
| Where do we start? | A source selection, class population, particular instance, saved selection, or retained document. Show the applicable scope and any configured bound. |
| How do we find or read the result? | The actual configured method, such as a property and its direction, a named category, an infobox row, a table column, or a local filter. |
| How do we identify it? | The source's own identifier and the correspondence used to resolve it. Under the agreed #603 design, each instance has one stable internal identity that joins its source identities in a stored register. [Identity per datasource](curation-acceptance-and-identity.md#identity-per-datasource) |
| Where does it go? | The class, field, or evidence that receives it. Show each output if an operation does more than one thing. |
| What may it change and when? | The matching execution phase and policy, such as filling a value during Generate, linking a compatible instance, or proposing a record for review. |
| Where can I inspect or edit it? | The original setting, with links to evidence or saved decisions where they exist. |

For **Population**, list every configured producer of the class. For **Source** on a field, list
the rules that can supply its values or evidence. If one rule produces a record and proposes a link
to it, both destinations point to that same rule. A label, predicate, or matching name on its own
does not grant permission to add a member.

**Drawing 2 — Show the correspondence before the article rule**

```text
EgyptianDeity instance
        │ has Wikidata identity
        ▼
Wikidata item (QID)
        │ follow the item's sitelink for English Wikipedia
        ▼
Corresponding Wikipedia article
        ├─ read the lead sentence ───► summary on the same deity
        └─ read the Symbol row ──────► symbol on the same deity
```

The QID and sitelink determine which article corresponds to the instance. The label is for
display. Build reuses a retained correspondence without asking Wikidata again and shares that
answer across all in-memory copies of the item. In the category workflow, resolution starts
with the Wikipedia page and reads its recorded Wikidata QID. Both directions should name
the lookup they use. The class-level correspondence is shared by all the article rules that need it.

For other providers, the graph can show a different explicit lookup. For example, the MANTO
pilot can use the published QID on a record to suggest a matching loaded character. A recorded
correspondence identifies the source record for the instance. The citation or revision identifies
the evidence used for a particular claim. Once the agreed identity register is implemented,
instance details can show the Wikidata QID, Wikipedia page, or other source identifiers beside
the internal identity that joins them. This is a later addition to the graph.
[MANTO pilot](manto-argonauts-pilot.md) · [Identity per datasource](curation-acceptance-and-identity.md#identity-per-datasource)

Show the outcome of each source step:

| Outcome | Example |
|---|---|
| Unresolved | A category article has no recorded QID. |
| Examined empty | We read the article successfully and found no **Symbol** row. |
| Provider failure | The request failed before we could read the article. |
| Not applicable | A Wikidata field source cannot serve a Wikipedia-only instance. This outcome is agreed under #603 and still to be implemented. |

[Curation and source identity agreement](https://github.com/ggyepesi/quiz/issues/603)

## What a contribution can do

Use the effect on the project to name the contribution. The same source can support several
effects. For schema changes, **propose** describes the discovery result and **create** or
**change** describes the authorized configuration change. The user can authorize a change
individually or configure a visible, editable pattern in advance. The resulting declaration
should identify the authorizing pattern when one was used.
[Configuration approval rules](curation-acceptance-and-identity.md#configuration-is-the-users)

| Contribution | Destination | Example |
|---|---|---|
| Identify or name an instance | The identity, display name, or aliases of a declared class | Use the Wikidata QID as identity and its English label as the display name. |
| Find a corresponding source record | A class-level correspondence, visible on individual instances as provenance | Follow the English Wikipedia sitelink so several fields can read the same article. |
| Discover and admit instances of a declared class | The class's population | Admit Wikipedia category articles with resolved QIDs as `DeityGroupDescription` instances. The configured population rule authorizes admission. |
| Classify existing instances | The chosen class or subclass population | Use an authored subclass condition to assign compatible base instances to the subclass. |
| Propose a new class | A draft declaration with a proposed population or producer | A numbered source edition can motivate a class such as `ClassicalPassage`, one instance per cited section. |
| Propose a new field or mapping | A draft field definition or an existing field's source setting | The **Symbol** infobox row motivates a text field. The class declares its meaning, type, cardinality, and source. |
| Fill a field value | An existing instance's declared field | Read **Symbol** into a text field, or read Wikidata **child** statements into a declared collection of compatible references. |
| Link loaded instances | A reference or collection on an existing instance | Resolve a group article's member links to loaded deities and use the configured policy for `members`. |
| Produce a record and propose a link to it | A declared class's population and a receiving reference field | The Perseus recipe proposes a cited `ClassicalPassage` and a link from the owning work's `passages` collection. |
| Supply evidence or a review decision | A named decision about an admission, field, or relationship | Keep a group's **Members** row at its exact revision, or reuse a saved choice about a competing membership claim. |
| Derive a class population from existing instances | The declared output class and its materialized population | A transformation filters historical positions to produce `PositionWithHolders`. Its input and filter belong in the same graph as datasource reads. |

An article can suggest a class other than a group. A useful reason to propose a class is that
the source describes distinct records we need to identify, reference, or give their own
fields. The proposal should say what **one instance** represents, suggest a name, link to the
evidence, and show any suggested superclass, identity rule, producer, and fields. Inheritance
follows what the records represent. A class of individual members can extend
`DeityGroupMember`. Egyptian Gods acquires its groups through a group template with
`Void` as its description type. The template supplies the group's built-in Members field.

## Follow a contribution through real configurations

### 1. Find group instances from a category

**Drawing 3 — `DeityGroupDescription → Population`**

```text
Category: Groups of Egyptian deities
        │ read direct articles, up to 100
        ▼
Wikipedia articles
        │ read each page's recorded Wikidata QID
        ├─ resolved ───► DeityGroupDescription instances
        └─ unresolved ► Report the article
```

The user supplied the category after investigating Wikidata group results. Build reads the
saved category. A group can remain in the population with zero known members. Its admission
and the filling of its members collection are separate decisions.
[Category and group modeling](configuration-plan-tree.md)

### 2. Read fields on an already identified deity

Starting from a deity such as Anubis, follow the explicit English Wikipedia correspondence,
then select a part of that article. The **Symbol** rule projects the configured infobox value to
`EgyptianDeity.symbol`. The **Summary** rule projects the lead sentence to
`EgyptianDeity.summary`. Opening either field's path shows the article lookup and which part of
the article supplies that field. Opening the correspondence shows both fields as consumers.
[Datasource evidence by operation](datasource-evidence-types.md)

### 3. Decide group membership from more than one source

**Drawing 4 — `DeityGroupDescription.members` has several inputs**

```text
Wikidata has part (P527) ───────────► Group-side list ────┐
Wikidata part of or member of ───────► Member-side claims ┤
Article's Members infobox row ───────► Group-side list ────┤
Already loaded compatible instances ────────────────────┤
Applicable saved decisions ─────────────────────────────┤
                                                         ▼
                                    Policy on DeityGroupDescription.members
                                      ├─► members
                                      └─► Review conflicts
```

**Ennead** illustrates a Wikipedia group-side list and competing Wikidata member-side claims.
The saved outcome contains nine members, including Nephthys and excluding Mut. Nephthys's
admission to `EgyptianDeity` and her membership in Ennead are separate steps. **Ogdoad**
illustrates agreement between Wikidata's listed members and member-side evidence and has eight
saved members. Opening **Membership evidence** on the group shows the sources for actual
members. Following the policy in configuration shows how the decision is made for all groups
in scope.
[Membership policy and Egyptian Gods examples](corroborated-membership.md) ·
[Saved membership baseline](../data/wikidata/egyptiangods/egyptiangods.membership.tsv)

The diagram explains the membership policy on the group's **uses as members** arrow to
`DeityGroupDescription.members`, and **Open configuration path** from there selects the policy under that
field in the configuration paths. Datasource contributions to the field reach the same policy.
Use the same policy explanation in both places. The datasource rows describe which evidence
each source supplies. The policy explanation describes how those inputs decide the list and
when Build asks for review.

### 4. A discovered table and a class pending re-review

The first group result linked only the assessors that could be matched to loaded deities.
The article's Wilkinson table lists 42 names and details. An agent session created
`MaatAssessorRecord` and `CavernDeityEntry` outside the user-confirmed configuration path.
The saved baseline preserves four existing deity links and 38 assessor records. It shows
the Cavern deities of the underworld with zero members. Under #603, the table material is
pending re-review. The user decides the class and identity for accepted candidates. Account
for the saved records and references before retiring either class, and keep a class if the
user explicitly chooses to keep it. Contextual details such as a cave or deed can stay as
cited evidence until the user decides how to model them.
[#603 re-review and authorization](https://github.com/ggyepesi/quiz/issues/603) ·
[Saved membership baseline](../data/wikidata/egyptiangods/egyptiangods.membership.tsv)

**Drawing 5 — How the table should be reviewed**

```text
Initial result → Inspect Assessors of Maat → Find the Wilkinson table
                                              │ cited candidates
                                              ▼
                                 Review proposed memberships
                                   ├─ link a compatible existing deity
                                   ├─ confirm admission with class and identity
                                   └─ reject the proposed membership

If a new class or field is useful → Propose configuration → User confirmation
```

The current table recipe selects **Name of the deity** for the caption, keeps the row cells in
`rowDetails`, and maps the group reference to `groups`. A compatible loaded deity may be
reused. The recipe can propose a separate row record where appropriate and optionally retain
resolved deity links. A row record has its own identity within the source table and keeps
its evidence. The graph can reveal those details from the actual rule.

**Drawing 6 — Two destinations and one rule, illustrated by the existing table recipe**

```text
Wikipedia table-row recipe
  ├─ propose typed record ──► Population of the selected row class
  └─ propose member reference ──► DeityGroupDescription.members
```

Today the recipe is authored under `DeityGroupDescription.members`. For a user-approved recipe, the
proposed class view exposes that same setting under **Population → Produced by**. Editing it
from either end should open the existing editor. The class can link to the discovery evidence
that motivated its declaration wherever that evidence has been saved.
[Table-row workflow](wikipedia-structure-discovery.md#configured-table-row-instances) ·
[Saved assessor records](../data/wikidata/egyptiangods/egyptiangods.curation.json)

### 5. Use a configured document and an exact citation

In Mythology, the user-approved `ClassicalPassage` class models one numbered section of a
configured Perseus edition. **ClassicalWork → passages** declares that class as its field
type. The field's review recipe starts with Apollodorus's edition and chapter citation, then proposes
passage records with exact citations and links them to the owning work on acceptance. The
recipe also suggests references to compatible loaded characters for review.

**Drawing 7 — A user-approved producer visible from the class and receiving field**

```text
Perseus edition → Chapter citation → Numbered sections
                                           │
                                           ▼
                                  Text passages as instances
                  ┌────────────────────────┴────────────────────┐
                  ▼                                             ▼
     Proposes ClassicalPassage records       Proposes links in ClassicalWork.passages
```

Both destinations can open the same review recipe. This example demonstrates the two links
using an agreed class.
[Perseus passage pilot](perseus-passage-pilot.md)

### 6. Produce new instances through a local transformation

`PositionWithHolders` in Historical Positions is a separate example of a class producer.
The path starts from an already generated class population and runs a saved transformation.
The output class's declaration owns that producer and its materialization. A consuming
project follows a referenced population to get the selected materialized instances.
The same graph vocabulary shows the input, rule, output, and where the output is used.
[Transformation models and materialized populations](transformation-models-as-datasources.md)

## Where a rule sits in the pipeline

The **configuration path** shows dependencies. The **Build plan** shows the order in which
those dependencies are satisfied in this run. The same rule may be used in both the first and
final **Generate project** steps. A review-only recipe can contribute accepted data to the
project through saved curation even when its proposal action has no scheduled Build step.

**Drawing 8 — Pipeline placement in Egyptian Gods, abbreviated**

```text
Generate project
  ├─ Wikidata rules acquire deity instances
  └─ Category rule acquires group instances
        │
        ▼
Run and apply configured population graphs
        │
        ▼
Generate project
  ├─ Acquire pending identities and applicable reviewed admissions
  └─ Acquire configured values and evidence
        │
        ▼
Apply membership policy and available saved decisions
  ├─ decisions complete ─────► Save project
  └─ decision needed ────────► Awaiting membership decision

Find data review → Save accepted curation
                     ├─► Apply saved values and references
                     └─► Reviewed admissions feed final Generate
```

The exact Build placement comes from the current plan. For any rule, show each step that uses
it and whether this run will execute or reuse its result. Applied curation belongs with the
outputs it changes and the evidence it relies on. Selecting the path or Build step is
inspection. An explicit action starts execution or changes state.
[Build and artifact dependencies](transformation-models-as-datasources.md) ·
[Curation and identity](curation-acceptance-and-identity.md)

## How to explore it in Unified Workbench

**Drawing 9 — One project graph at three useful levels**

```text
Project overview             Selected path                 Step details
─────────────────────        ───────────────────────       ─────────────────────
Egyptian Gods                Article correspondence        Reads
  EgyptianDeity    ─────►        ↓                         Identifies
    Fields → symbol          Wikipedia Symbol row          Fills
  DeityGroupDescription                     ↓                         Runs during
    Fields → members         EgyptianDeity.symbol          Open configuration
                                                           Show in Build plan
```

The diagram is the structural overview. When fields are folded, the class carries their
external connections so the overview stays readable. Selecting a box or arrow opens its
explanation. The configuration paths show the detailed rules and their **Uses** and **Used by**
links. The drawings in this note illustrate how to read those paths.

- Put field paths under **Fields** and keep class settings such as **Population** at the
  class level. Expand only the path being inspected. Use
  **Uses** and **Used by** to follow shared inputs, and show the name of the destination class
  or field in any view that combines contributions.
- Expose the explicit cross-source lookup even in a short path. Show one link to the shared
  correspondence when several rules consume it.
- Put operation settings in the existing **Configuration** editor and put explanations in
  **Explanation**. Give the graph an **Open configuration** link to the original setting.
- Keep **Datasource contributions** inside **Configuration graph** as a navigation tree.
  Each datasource has class branches, then destinations and links to the exact rules.
  The links use the same configuration paths as the diagram.
- Show named saved decisions on the relevant output. Show the particular instance, citation,
  or source revision when inspecting why a saved value or admission was chosen.

## Implementation starting point

Make the first slice a read-only projection of the applied Egyptian Gods configuration. Reuse
the existing configuration reference inventory for stable sites and references, the compiled
source plan for what an operation reads and may change, and the Build plan for scheduling and
reuse. Use `BuildSources` rows for the **Datasource contributions** index and reuse their
items and descriptions to identify each rule. Link to the existing membership setting for the
policy explanation. Follow existing evidence and curation references for actual instance
outcomes.

Start with **DeityGroupDescription → Population**, **EgyptianDeity → symbol**, and
**DeityGroupDescription → members**. Use **ClassicalPassage → Population** and
**ClassicalWork → passages** to demonstrate the two links to a shared producer in a follow-up.
Use the current Assessors and Cavern records as the baseline for #603 re-review. Once an
approved class addition needs to preserve its origin, decide what evidence reference is
needed. Older declarations can still show their configured producers.

The checked-in `docs/configuration-paths.txt` shows the initial Egyptian Gods paths using
the same projection, descriptions and order as the view; `ConfigurationPaths.report` writes
it. Properties are named from the local property cache as in the graph editor, with their ids
kept beside the names. Review changes there and regenerate it with
`-Dconfiguration.paths.write=true`. The checked-in `docs/configuration-graph.txt` lists the
diagram's boxes and arrows for the whole Egyptian Gods model as it opens, then the focused
views for **DeityGroupDescription** and **MaatAssessorRecord**. Arrow endpoints include qualified names so
fields that share a caption remain distinct. Review changes there and regenerate it with
`-Dconfiguration.graph.write=true`.

### What would demonstrate that it works

- The checked-in rendering matches the projection of the saved Egyptian Gods model, and its
  difference after a configuration change is the intended one.
- From the project overview, trace both group population paths and see the difference
  between finding groups and finding group members.
- Open a contribution link from **Datasource contributions**. The path view selects the exact
  rule. Choose **Back** and confirm the tree kept the selection.
- Open **Symbol** and see the English Wikipedia sitelink before the infobox projection.
  An examined-empty result and a provider failure are visibly different. Once #603's
  applicability outcome is implemented, verify it separately.
- Open **ClassicalPassage → Population** and **ClassicalWork → passages** and reach the same
  recipe through both. Its path shows what the recipe proposes and where acceptance adds
  the record and link.
- Follow **Ennead** and **Ogdoad** to the inputs that support their saved memberships.
  Follow a membership contribution in **Datasource contributions** to the same policy
  node as **DeityGroupDescription → members**, and from there to the setting where it is authored.
- Edit and save a source setting in the existing editor, then plan the build again. The
  graph and the rule’s Build placement reflect the saved change. Navigating the graph makes
  no requests and changes no declarations or curation.

Related reading.
[Configuration tree and detail editors](configuration-plan-tree.md) ·
[Datasource evidence types and uses](datasource-evidence-types.md) ·
[Corroborated membership](corroborated-membership.md)
