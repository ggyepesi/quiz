# Constraining Discovered Graph Relations

## Status

Executable endpoint and node-evidence evaluators, Wikidata outgoing- and incoming-adjacency
acquisition, a persisted linear discovery configuration, a first ModelBuilder graph
configuration editor with explicit read-only execution, a plan diagram drawn from that same
configuration, and a standalone discovery experiment; generation integration remains (issue
#184). The neutral node evaluator follows
alternative direct evidence paths, applies alternative existence/equality tests, and
retains its three-valued verdict, Review disposition, witnesses and both-hop coverage.
The Wikidata adapter batches both hops; outgoing claims reuse the raw fact store, and
failed requests are marked unavailable rather than absent. The endpoint evaluator
compares direct values and nearest qualifying ancestors from a covered local graph. The
existing shared-population demo now previews one frontier step at a time and profiles
its sample for possible constraints. It extends the candidate paths and curated frontier described in
[Configurable Knowledge-Graph Discovery](configurable-knowledge-graph-discovery.md);
it does not introduce a second graph-discovery mechanism.

## Problem

A graph path can discover a valid but irrelevant connection. In History, the existing
path connects two Positions through a Person who held both:

```text
Position A <- position held - Person - position held -> Position B
```

That relation is factually useful but semantically broad. A holder of Apostolic King
of Hungary may also have held Ban of Croatia; sharing a holder alone does not make the
two positions part of the same useful expansion.

The model needs to constrain a discovered candidate by facts about its two endpoints.
The constraint must not know about History, Positions, Wikidata QIDs or PIDs. Those
meanings belong to visible configuration and datasource bindings.

## Core distinction

Discovery and admission are separate operations:

```text
candidate path
    discovers A -> B

endpoint compatibility constraints
    accept, reject or defer A -> B
```

The candidate path explains why the nodes are connected. A constraint explains why
that connection belongs in this model. Rejecting a candidate does not deny the source
fact and does not remove either endpoint from acquired evidence.

## Find matching nodes in a hierarchy

Start with a saved population or the loaded instances of a class. Choose the relation
and direction to follow, then where a branch matches. A match can be an exact node QID
from a configured list or a property value such as “taxon rank is subspecies”.

**Steps after match** is zero to stop at the match, one to visit its immediate neighbors
in the configured direction, or more to continue that many steps. Use **Unlimited**
to follow the reachable part of the graph. The walk expands a node at most once in
each phase, including when a link leads back to an earlier node. The first matching
node on a path starts that count. **Keep** chooses whether the output receives only
matches or also the nodes reached in those extra steps. Starting nodes can be kept
separately. Nodes traversed before a match remain in the graph evidence.

## Scope candidates to a hierarchy

In Trees, open **Uses → Taxonomy → AncestorTaxonDiscovery → Hierarchy scope → Edit local
graph inputs…**. The editor shows the relationship and its source declaration first.
`Taxonomy → Taxon → parentTaxa` supplies Wikidata's parent taxon (P171).

- **Candidate population** is the Tree class's Wikidata population rule, subclass of
  tree (P279 to Q10884, including indirect subclasses), plus the links in the
  **Scientific name** column of Wikipedia's *List of trees and shrubs by taxonomic family*.
  Wikipedia links are resolved to Wikidata QIDs before generation. On **Tree → Population**, **Ancestor
  QIDs** sets the hierarchy boundary. Trees uses Tracheophyta (Q27133). Both hierarchy
  passes read that boundary from the population setting.
- **Limit nodes** can be selected by QID or by the value of a configured field. Trees uses
  species (Q7432) in `Tree.taxonomicRanks`, inherited from Taxon and sourced from P105.
  Any one of the selected values qualifies.
- **Depth beyond each limit node** counts downward links. Zero keeps candidates at a limit
  node. Trees uses two. Unlimited visits each reachable node once per walk.

Build reads each candidate's parent paths up to one of the configured ancestors. It computes the limit
and depth from those paths in memory. **Load missing graph instances** adds the selected Taxon
ancestors that the current build has yet to load. It keeps the Tree candidates and their fetched
values. The final pass applies the same scope to the Tree population. Both graph passes read the generated
class memberships, including a Tree that also serves as a Taxon group. A parent path
that was fully read and reaches none of the configured ancestors is outside the scope. Unread relationships make the
build incomplete. The Build window shows these passes under **Apply the Trees hierarchy
scope**. Select the step to see the individual passes and where the run stopped.

## Stop a hierarchy slice at an ordered level

A repeating node can read its levels from a saved vocabulary of explicitly ordered QIDs. Pick the
property that supplies the level, the stopping value, and the order in which the graph encounters
levels. Reverse the vocabulary for the opposite traversal direction. Set a first level when the
graph should consider only part of the shared order.

The strict cutoff keeps a node at the stopping level and ends that branch. It excludes nodes past
the cutoff or with missing or unlisted levels. Two separate choices let a branch stop at the first
listed level at or beyond the cutoff, or continue through missing or unlisted levels. An unread
level makes the result incomplete under either policy.

Taxonomy's descendant graph uses **Taxonomic rank order** from class through its configured
cutoff, currently subspecies. A match can use that same order to rule out branches below the
target rank before expanding them. Additional steps after a match count links. The shared
order is editable in Taxonomy's vocabulary editor.

## General form: compare values reached from both endpoints

The smallest general construct is a comparison between two bounded paths:

```text
Endpoint compatibility constraint
  left path:       A -> values
  right path:      B -> values
  comparison:      how the two value sets must relate
  missing policy:  reject or send to review
```

The first useful comparison is `INTERSECTS`: accept when the paths from A and B reach
at least one node with the same datasource identity.

### Shared jurisdiction

```text
left path:   A - jurisdiction -> jurisdiction values
right path:  B - jurisdiction -> jurisdiction values
comparison:  INTERSECTS
```

The property called `jurisdiction` and its provider relation are configuration. The
constraint engine sees only two labelled paths and two sets of entity references.

### Shared abstract ancestor

```text
left path:   A - hierarchy relation* -> qualifying ancestors
right path:  B - hierarchy relation* -> qualifying ancestors
comparison:  INTERSECTS
```

For the first History experiment:

```text
hierarchy relation:  subclass of
maximum depth:       configurable
qualifying ancestor: jurisdiction is absent
selection:           nearest qualifying ancestor on each branch
```

Here “abstract” is not a built-in node kind. It is the configured predicate
`jurisdiction is absent`. Another domain may use a different property or predicate.

Choosing the nearest qualifying ancestor matters. Comparing every ancestor eventually
admits unrelated endpoints through a very broad common node such as “political
position”. A depth bound remains mandatory even with the nearest-match rule.

Exhausting the depth bound without a qualifying ancestor is a **rejection**, not a
review. The two are different facts and the evaluator already separates them:

| what happened | outcome |
| --- | --- |
| the traversal completed within the bound and nothing qualified | **rejected** — the graph was read and gave an answer |
| adjacency was incomplete or unavailable, so the traversal could not complete | **review** — the graph could not be read |

Only the second is the coverage problem the datasource-boundary section describes.
Reporting a complete traversal as review would send every unrelated endpoint pair to a
person; reporting an incomplete one as rejected would let missing acquisition look like
a decided fact.

## General form: admit or block a node by evidence reached from it

The section above constrains a discovered *edge* by comparing its two endpoints. The
same machinery answers a different question — whether a *node* belongs in a population
at all — and the History work forced it before edge constraints were needed.

### The measured case

`Historical Positions` acquires `?position wdt:P31 wd:Q4164871`: 145,708 entities, of
which 39,158 are mayors of French communes. The 28 positions History actually holds are
Apostolic King of Hungary, Ban of Croatia, Holy Roman Emperor and the like. Two
selectors were tried against those 28:

| selector | keeps | why it fails |
| --- | --- | --- |
| jurisdiction (P1001) is a country | 18 of 28 | P1001 is missing on 10, including Emperor of Austria; absent on 61% of the domain |
| nearest P279 ancestor is a chosen kind | 25 of 28 | needs hand-picked anchors; P279 is absent on a fifth of the domain; `P279+` reaches *baryonic matter* in three steps |

The hypothesis is that what these 28 share is not a level of government but a polity
that no longer exists. What Wikidata can be made to *establish* is narrower: reading
three properties any-of — `P1001` jurisdiction, `P17` country, `P2389` organization
directed by the office — and testing whether what they reach is dissolved accepts
**26 of the 28**. `P2389` alone recovers King of Sardinia and Corsica and Margrave of
Moravia, which name nothing through the other two. The remaining two, Count Palatine of
the Rhine and Head of the House of Habsburg, name no polity at all: the hypothesis may
still hold of them, and no available evidence decides it. That gap is the reason the
outcome below is three-valued rather than a boolean.

Applied to the whole population: **8,449 of 92,709** snapshot entities (9.1%), and
**15,388 of 145,708** live. Of 75,587 distinct polities the population reaches, 6,718
are dissolved. Domain-wide the sparse property carries most of the verdict —
jurisdiction 6,417, country 2,093, directs-organization 1,066 — the reverse of the
28-position sample, where country had the best coverage.

The positive counts are reliable because they came from positive witnesses. The old
classification also called 79,604 nodes rejected, but it treated every polity omitted
from a WDQS chunk response as “not dissolved”. That number therefore mixes genuine
contradiction with missing acquisition and is not a valid rejected count. Rejected and
Review must be measured again by the coverage-aware evaluator below.

### The construct

```text
evidence condition
  name       historical polity
  evidence   this -(P1001 | P17 | P2389)-> node      one or more labeled edges, any-of
  test       evidence -P576-> EXISTS                 an edge that exists
          or evidence -P31-> Q3024240                an edge reaching a constant
  outcome    satisfied -> accepted | contradicted -> rejected | undecidable -> review
```

A test is itself a bounded path plus a comparison, so the construct nests: what a
condition compares against may be another traversal rather than a constant. That is
the only recursion required.

### The reached node is Evidence, in the sense this design already defines

[Configurable Knowledge-Graph Discovery](configurable-knowledge-graph-discovery.md)
already names this expansion policy: **Evidence** — "use it for classification or
validation without adding a served domain object". A condition is the first configured
consumer of that policy, and it needs no new role.

The Kingdom of Hungary is reached under it. It is not a position, it never becomes a
served domain object, and no field of any instance holds it — but whether it is
dissolved decides whether Apostolic King of Hungary is acquired.

**The verdict alone is not enough to keep.** A stored boolean cannot be explained,
audited, reproduced or re-evaluated when the rule changes, and "8,449 accepted" without
the witness is the same defect as the exclusions this note already says must be
recorded rather than silently filtered. What acquisition retains for an evaluated node
is therefore the verdict *and* its evidence:

```text
node        Q6412254   Apostolic King of Hungary
verdict     accepted   by condition "historical polity"
witness     P1001 -> Q171150 (Kingdom of Hungary) + Q171150 -P576-> 1946
            P17   -> Q171150 (Kingdom of Hungary) + Q171150 -P576-> 1946
coverage    P1001, P17, P2389 answered for Q6412254;
            P576 and P31 answered for Q171150
```

A witness is a PAIR — the evidence edge that reached a node and the test edge that
satisfied it — because Apostolic King of Hungary reaches the Kingdom of Hungary through
both jurisdiction and country, and a flat list of test edges cannot say which relation
carried the verdict. That attribution is the per-relation measurement quoted above
(6,417 / 2,093 / 1,066, counted with overlap for exactly this reason), so evaluation
tests every reached evidence node rather than stopping at the first match: an early
exit decides the same outcome for less work and loses the attribution the record
exists to support.

An acceptance need not have a witness at all. An absence test matches by there being
no edge, so it accepts with an empty witness list and its coverage observation as the
record — acceptance is the test's verdict, never the presence of a witness.

This stays in the acquisition layer, beside the run's other provenance. It does not
become a served field, which is exactly what the Evidence policy means; and it is not
discarded, which is what makes a verdict defensible later.

The reusable cache stores the facts and their coverage, not a global “dissolved”
verdict. P576 and P31 adjacency are datasource facts; “dissolved” is the result of this
condition's particular alternatives and truthy/statement semantics. Another domain or
a changed condition may interpret the same facts differently. A derived-verdict cache
is justified only if later measurement forces it, and must then be keyed by the exact
condition and fact revision.

Graph execution now keeps that adjacency in a machine-local append-only store, keyed by
provider, relation, direction and node rather than by domain or condition. Each completed
bounded request commits its returned edges and coverage in one checksummed frame before
the answer becomes visible in memory. After cancellation or restart, another run reads
the saved frames and requests only adjacency whose coverage is still unknown. Empty but
completely answered adjacency is saved too; otherwise entities without a property would
be downloaded on every experiment. An interrupted trailing frame is discarded without
losing the preceding completed batches. Incoming WDQS adjacency remains explicitly
`INCOMPLETE` until its acquisition is paged, so persistence never upgrades a possibly
partial query into proof of absence.

When several outgoing relations are required for the same node set at one graph stage,
the provider acquires them as one entity-document pass and commits separate adjacency
and coverage for every relation. For example, `P1001` and `P17` over the same position
population are one set of `wbgetentities` requests, not two downloads of every position.
Partially cached relations remain independent: a later run asks only for the relation and
nodes whose coverage is still unknown.

### Accept and reject are one construct with a polarity

`excludedTypeQids` is already the rejecting form, at one hop with an equality test: it
compiles to `PredicateObjectExclusion(P31, qid)` and is emitted as `FILTER NOT EXISTS`.
The predicate this note needs is expressible in the same backbone — verified live,
15,388 of 145,708:

```sparql
?value wdt:P31 wd:Q4164871 .
FILTER EXISTS {
  ?value (wdt:P1001|wdt:P17|wdt:P2389) ?polity .
  { ?polity wdt:P576 [] } UNION { ?polity wdt:P31 wd:Q3024240 }
}
```

**That query is an optimisation, not the acquisition shape.** It returns accepted nodes
only, so it cannot tell a node that named a present-day polity from one that named
none, and it discards both the 4,656 unknowns and the witness that justified every
acceptance. Used as the acquisition query it would contradict the section below before
it was implemented.

The acquisition contract is the classified result, not one large SPARQL query. Joining
145,708 members to three potentially multi-valued evidence relations and then to P576
and P31 would cross-product the rows and expose the membership result to a silent WDQS
partial response. The provider therefore follows the existing R17/R18 shape:

1. acquire the complete light membership backbone;
2. acquire P1001, P17 and P2389 adjacency in bounded batches for those members;
3. acquire P576 and P31 adjacency in bounded batches for the reached polity nodes;
4. evaluate locally, retaining the evidence edges and coverage used by each verdict.

This path is now executable for outgoing Wikidata claims. Its graph value retains the
Wikibase datavalue type as well as the decoded lexical value: P576 therefore produces a
literal test edge, while P31 produces an entity edge that may be compared or traversed.
A literal whose text happens to look like a QID cannot become an entity. Only entity
targets enter the second-hop frontier. Incoming claims require a different provider
operation and are rejected before acquisition begins in this first slice.

The measured population reaches 75,587 distinct polity QIDs. At the existing
50-entity entity-document batch size, the second hop is about **1,512 batches** before
cache hits. This is a first-class acquisition phase, not a cheap predicate check. It
must go through the existing fact store, which reuses already fetched entity documents
and records exact adjacency coverage, so later conditions pay only for facts the store
does not already know.

A positive witness is sufficient for acceptance even if another alternative was
unavailable, because the condition is `ANY`. Rejection requires a non-empty evidence
set and complete test coverage for every reached evidence node. An empty evidence set
does not contradict the condition even when first-hop acquisition completed: it means
the configured evidence cannot decide, so the node goes to Review. Incomplete
first-hop or test coverage also goes to Review when no positive witness already decides
the result.

A provider may push the predicate down to the `FILTER EXISTS` form **only** when the
caller asked for accepted nodes alone — a preview count, say. The default must classify,
because a condition that cannot report what it excluded is not reviewable.

### The outcome is three-valued

A condition reports the same three outcomes the endpoint evaluator already reports —
**accepted**, **rejected**, **review** — and a rejected node is excluded from the
population, which is what the existing exclusions call blocking.

4,656 positions (5%) name no polity at all. Collapsing that into rejected loses Count
Palatine of the Rhine; collapsing it into accepted readmits the noise. It is the same
`REVIEW` requirement the first-slice decisions already state for absence, and for the
same reason: an unreturned property is not a property that does not exist, so review is
a visible set and not a rounding of a boolean.

The evaluator must distinguish an empty evidence set from contradicted evidence, and
both from acquisition that could not complete:

| what happened | outcome |
| --- | --- |
| at least one reached evidence node satisfies a test | **accepted** — a positive witness decides an `ANY` condition |
| no evidence node was reached, with or without complete first-hop coverage | **review** — the configured evidence says nothing about this node |
| evidence nodes were reached, every test relation was answered for all of them, and none satisfied a test | **rejected** — available evidence contradicts the condition |
| first-hop or test coverage was incomplete and no positive witness was found | **review** — acquisition cannot decide the condition |

Coverage is nevertheless retained in both Review cases: “the datasource contains no
configured evidence edge” and “the datasource could not answer the request” are
different explanations even though neither supplies a verdict.

Review also has an explicit, stored population disposition:

```text
On Review: include and report | exclude and report
Default:   include and report
```

The default preserves members when evidence cannot decide; it never turns missing data
into exclusion. Either choice keeps the Review members, reasons and coverage visible in
the run result. The modeller may explicitly choose `exclude and report` when a domain
prefers a narrow population, and a later evidence condition or hierarchy-based rule may
reduce Review before that disposition is applied.

The presence form must compile through the same graph-predicate contract as
`GraphRelationAbsent`. One is coverage-aware absence and the other coverage-aware
presence; a second `has property` boolean on `FieldSourceMapping` would repeat the
mistake that section forbids.

### Deliberately not in this construct: propagating a verdict along the hierarchy

A kind can be judged by its members and lend that verdict to members with no evidence
of their own. Measured over 61 kinds and 2,190 sampled positions, scoring each kind by
the share of its judged members that name a dissolved polity separates cleanly:

```text
100%  Member of Parliament in the Parliament of England (40 judged)
100%  emperor · Ban · margrave · count palatine
 89%  king          88%  duke          76%  monarch
 39%  head of state 32%  prefect
  8%  member of parliament · minister
  0%  mayor · town mayor · village mayor · ambassador of a country
```

Any threshold from 60% to 75% selects the same nine kinds, so the number is not
delicate. Three findings matter more than the threshold:

- **`mayor` scores 0% of 40.** The feared failure — a few historical mayors admitting
  all 48,175 under `mayor` — does not occur.
- **Specificity carries the signal.** `member of parliament` is 8% while `Member of
  Parliament in the Parliament of England` is 100%, so only the NEAREST qualifying
  ancestor may be consulted. A rule reading any ancestor judges the England members by
  the general kind and drops them.
- **The rescue is small.** At two-thirds the nine kinds recover 22 of 217 Review
  sampled members. Direct evidence decides thousands; propagation decides tens.

It is therefore a refinement to add after evidence conditions are in use, not with
them — and it is the only part of this with tunable numbers in it (a threshold, a floor
on the judged denominator, and nearest-not-any).

## Candidate configuration vocabulary

The initial concept needs only:

- a bounded, directed path from each endpoint, or from the single node being admitted;
- an optional predicate selecting reached values, including `EXISTS` on a further edge;
- `INTERSECTS` as the comparison;
- `NEAREST_MATCHING` for hierarchical paths;
- `ACCEPT`, `REJECT` and `REVIEW` as the three outcomes;
- `ANY` for alternative evidence relations and alternative tests.

Composition is in the first vocabulary rather than deferred, because the measured
condition needs it twice over: any-of across three evidence properties
(`P1001 | P17 | P2389`) and any-of across two tests (`P576` exists or
`P31 = Q3024240`). Deferring it would mean the selector that motivates this note
cannot be expressed by the construct the note proposes. General `ALL` and `NOT`
composition wait for a concrete condition that requires them. Accepting or rejecting a
condition is its outcome polarity and does not itself require a Boolean `NOT` operator.
Likewise, composing multiple endpoint constraints waits for a configured domain that
needs it. More operators should be added only when a concrete domain forces them.

## Datasource boundary

The graph layer owns paths, bounded traversal, set comparison and the decision result.
A datasource provider owns how configured relations and predicates are acquired. For
example, a Wikidata binding may map the hierarchy relation to `subclass of` and the
endpoint attribute to `jurisdiction`; another provider may use category-parent and
regional-classification edges.

Absence needs special care. In an open knowledge graph, “the property was not returned”
is not automatically proof that the property does not exist. A predicate such as
`jurisdiction is absent` is usable only when acquisition coverage says that property
was answered for the node. Otherwise the configured missing policy applies.

## Explanation and preview

The configuration UI should show the candidate path and its gate together:

```text
[A] <- position held - [Person] - position held -> [B]

Accept only when

[A] - subclass of, max 2 -> [nearest node without jurisdiction]
                              = same entity
[B] - subclass of, max 2 -> [nearest node without jurisdiction]
```

A preview should show accepted, rejected and unresolved examples with their reason:

```text
King of Bohemia
  accepted — common qualifying ancestor: King

Ban of Croatia
  rejected — qualifying ancestors King and Ban do not match

Unknown position
  review — subclass adjacency became incomplete before a qualifying ancestor was found
```

Discovery and preview are inspection only. Adding the constraint to the model remains
an explicit action.

### Configuration starts as a bounded graph form

Graph constraints have their own model-level configuration panel. They do not appear in
field configuration. The first bounded editor shows a Start node, the incoming property
edge of the next node, and the Next node as separate boxes. The edge label is the property
plus `in` or `out`, relative to the preceding node.

The graph owns no second QID list. Its Start node selects a configured class and reads that
class's explicit QIDs. Whether those identities join the class population or remain
Intermediate is independent of being the start. Each reached node likewise says either
`Intermediate only` or `Members of configured class`; the latter declares which class would
receive accepted identities when generation integration is added. The current **Run graph**
action classifies and displays them but changes no class population or snapshot. A Next node
may follow one or more evidence relations and apply one or more coverage-aware tests to the
reached evidence entities. Review is always reported, and the node explicitly says whether
Review members continue to the next step. Apply is explicit, and Run executes only the last
applied graph. This first slice edits one step in either direction; the neutral record is a linear list
so another node can be added without changing its meaning.

The later presentation is not a sequence of field-form rows. A condition is already a
small graph — nodes have roles, edges have properties and statement edges may have
qualifiers — and hiding that shape behind unrelated controls makes the configured meaning
harder to see than the source query.

That presentation shows one of a small number of supported templates in the same separate
graph-constraint tab or window. For node admission the template is:

```text
[candidate] -(one or more evidence properties)-> [evidence]
                                                  |
                                                  +-(one or more tests)-> [value]
```

Selecting an empty edge slot discovers properties against the bounded sample currently
occupying its source node. The edge shows the chosen property label, direction, sample
coverage and examples. A node says whether it is the population candidate, Evidence,
a configured constant, or a produced value; it may explicitly bind to an existing
domain field or remain `Not stored — evidence only`. Storage is a materialization
choice, not a consequence of using a node as evidence.

A qualifier belongs to a statement edge, not to an entity node. Expanding an edge to
its statement form exposes qualifier edges whose values may be bound to fields on a
reified statement class:

```text
[subject] -- property --> [object]
                 |
                 +-- qualifier --> [qualifier value]
```

The visual graph is only an editor for the persisted `GraphEvidenceCondition`, endpoint
constraint and existing graph plan. It is not a second model, and preview executes the
same provider adapter and evaluator as generation. The standalone demo's temporary
constraint record must disappear when this shared editor replaces it.

Templates stay bounded to the shapes a configured domain has forced: node admission,
endpoint comparison and the shared-population frontier. This decision does not bring a
free-form graph canvas or arbitrary graph-pattern language into scope.

As elsewhere in ModelBuilder, selecting a node, edge, property or example only inspects
or edits the unsaved draft. Persisting the condition is a separate, verb-labelled Apply
action naming the population or graph plan it will change.

## Controlled discovery demo

`FrontierConstraintDiscoveryDemo` is the demo entry point. It is separate from the
console closure engine, and each iteration is deliberately separated:

1. Select the incoming and outgoing relations from the same downloaded-property
   catalogue used by Explorer, or enter their PIDs.
2. Preview one bounded `source <- relation - bridge - relation -> candidate` step.
3. Inspect the candidate nodes and witness edges.
4. Profile only that bounded sample for candidate ancestors, candidate properties,
   bridge properties and qualifiers on the candidate statement.
5. Explicitly apply a selected constraint and preview the same frontier again.
6. Explicitly select admitted candidates as the next frontier.

Selection itself changes neither the frontier nor the active constraints. The demo is
a proving ground for which discovered constraints are semantically useful; it does not
persist another graph plan or wire experimental behavior into ModelBuilder.

## Using a downloaded hierarchy in TransformApp

TransformApp can classify an already-downloaded domain without extending its graph.
For a recursive reference field, **Nearest selected ancestor** creates a normal
persisted transform group whose rule contains that field and the explicitly selected
entity anchors. Each instance is placed under its closest reachable anchor. An
equal-distance match is placed in **Review** and a member reaching no selected anchor
is placed in **Unclassified**, so classification never silently removes instances.

The operation indexes the stored graph once and walks it in reverse from all selected
anchors. It performs no datasource query. This is deliberately separate from frontier
discovery: discovery decides which graph to acquire; the transform group gives the
downloaded graph a domain-meaningful classification such as King versus Writer.

The chooser offers each candidate with two sizes: how many nodes it reaches through
any number of steps, and how many name it directly. Both are needed, because an anchor
is chosen on what it would classify and neither number says that alone. In the
Wikidata position hierarchy `mayor` names 668 children and reaches 48 175, while
`mayor of a place in France` names and reaches the same 39 158 — so the reach ranks
the layer anyone would group by above the flat bucket, and the direct count says which
of the two a candidate is. The counts are discovery evidence: the group rule persists
the anchors, never the sizes.

## Implemented endpoint-evaluator slice

These decisions describe the already-built endpoint evaluator. They are its historical
scope line, not the scope of the node-admission slice below.

1. One endpoint constraint is enough. Composition waits for a configured case that
   cannot be expressed by one comparison.
2. Shared jurisdiction compares direct values. A hierarchy is already expressible as
   a separate bounded endpoint path if a domain later requires it.
3. `REVIEW` is necessary now: absence without complete adjacency coverage is unknown,
   not false.
4. The first predicate is `GraphRelationAbsent`. The name is deliberate: it asks a
   coverage-aware question about a directed graph relation. It is neither a numeric
   filter over field values nor a requirement that source metadata such as a label or
   sitelink exist.

   There are three superficially similar call sites, but merging them by syntax would
   erase important semantics:

   - a field-value filter compares already-bound values;
   - `requireLabel` and `requireSitelink` require source metadata;
   - a graph condition asks whether covered adjacency contains a directed relation.

   The declaration must nevertheless have one execution path for every place it is
   used. When frontier-side pruning is added, its provider adapter must compile the
   same `GraphRelationAbsent` declaration that local endpoint evaluation consumes; it
   must not add a second `lacks property` boolean to `FieldSourceMapping`.

   The measured frontier case still forces reuse between remote pruning and local
   evaluation: `lacks P1001` takes the `P279` closure under public office from 91,884
   nodes to 9,682, which is the abstract skeleton this note's
   nearest-qualifying-ancestor rule selects. Two details belong in that one graph
   predicate contract:

   - **Truthy or statement-level.** `wdt:` sees only best-ranked, non-deprecated
     statements and no *no value* snak, so an explicitly-no-jurisdiction office reads
     as `lacks` — which is right here, since asserting an office has no jurisdiction is
     the strongest evidence it is abstract. Measured, the choice moves 9 nodes of
     91,884, so it is safe to default to truthy and say so where it is configured.

     That measurement is the frontier case only. Choosing truthy in the shared
     `parseStatements` VALUE_ONLY path also changed the OTHER consumer of
     `getStatementsByPropertyPartial`: `ReferentFieldLoad`, which loads literal
     referent fields. Those fields previously took every non-deprecated statement and
     now take best-rank, which is what the SPARQL path already did through `wdt:` —
     one discovery path per fact rather than two that disagreed. It is nevertheless a
     data change, and a measured one: 61,354 entities Wikidata-wide carry both a
     preferred and a normal `P18`, and image is a field in five shipped models (348
     entities for `P1477`; `P569`/`P570` are too broad for WDQS to count). Existing
     snapshots keep their extra values until regenerated, and a regeneration will drop
     a non-preferred image wherever a preferred one exists. That is the intended
     reading of the rank, not a loss — but it is a regenerate decision and belongs
     here rather than in a reader's surprise at a changed count.
   - **Absence needs coverage.** As the datasource-boundary section says, an unreturned
     property is not a property that does not exist. A predicate is only usable where
     acquisition coverage answered it for that node. This is the sharper of the two
     absence problems. The local evaluators now consult coverage; provider acquisition
     must populate it rather than infer it from an empty result.

   Exclusions should be recorded rather than silently filtered: filter in the query so
   the wave stays cheap — a row limit spent on nodes that will be discarded truncates
   into the population being looked for — and record the count and the rule, so "the
   graph ends here" stays distinguishable from "82,202 nodes were excluded".

## Next implementation slice

**Node admission, not endpoint comparison.** The forced case is `Historical Positions`:
145,708 acquired entities where 15,388 are wanted, and no way to say which. No
configured domain yet needs two endpoints compared, so the endpoint evaluator — which
already exists as a core — waits for one.

The datasource-neutral core and Wikidata adapter now cover #182 and the common execution
part of #183/#184. `GraphDiscoveryExecutor` compiles the persisted linear configuration to
the existing `GraphTraversalStep`/`GraphWave` path, asks one adapter for missing incoming or
outgoing adjacency, acquires the same node's evidence relations and evidence tests through that
adapter, and reports accepted, rejected and Review nodes with their classifications. The Review
disposition determines the next frontier; it never hides the Review result. ModelBuilder exposes
this as an explicit **Run graph** action whose searchable, linked results do not mutate generation.
`GraphEvidenceCondition` declares direct alternative paths, `ANY` existence/equality tests and
Review disposition; `GraphEvidenceConditions` returns the decision with evidence edges, test
edges, positive witnesses and exact coverage. There is no second evidence-acquisition path.

A repeating node can **stop a branch** when its current entity has a configured relation to
an exact item. The matching entity remains reached and can be added to the output population.
Its outgoing traversal edge is never followed in that repeat. A branch also ends when its
relation has no further value. An entity whose boundary cannot be read is not expanded and is
reported as incomplete, like any other adjacency the run could not read. Build withholds a
repeating graph's result when any required adjacency is unread.
See [Scope candidates to a hierarchy](#scope-candidates-to-a-hierarchy) for the Trees workflow. Taxon groups use direct Taxon instances as group nodes and reverse the parent links
to list their loaded direct children. A Tree can appear as a member of its parent group.

Taxonomy also declares **TaxonDescendantDiscovery**. It follows incoming `parent taxon`
links. The shared model lists taxonomic ranks from broader to narrower. The selected cutoff
keeps taxa at that rank and stops before visiting their children. When a branch skips the
cutoff rank, taxa below it are excluded and their children are left unexplored. A taxon with
no comparable rank is also excluded once its rank claims have been read. Unread claims still
make the run incomplete. A project that
imports it can set its starting class or saved population, stopping rank and output class
in **Start → Edit local graph inputs**. Cats and Canidae start from their own
`MammalSpecies` and add subspecies to `Taxon`.

The shared **Taxonomy** model builds the **Felidae and Canidae taxonomy** publication.
Its **Felidae and Canidae starting taxa** population contains the two families. Both are
generated as `Taxon`. The ancestor graph follows parent taxon upwards from the two families
to connect their ancestry. The descendant graph starts from the same two families and follows
incoming parent taxon links through subspecies. Build adds both graphs' results to `Taxon` and
publishes that population for Mammals. Mammals builds Taxonomy as a dependency and uses the
saved ranks to represent species and subspecies as `Mammal`. The parent links place each
subspecies under its species in the Taxon outline.

Incoming Wikidata adjacency uses R18 keyset paging over the statement IRI, through the shared
`WikidataKeysetPages`. Each bounded target partition keeps reading ordered pages even when a page
is shorter than the requested limit; an empty page is confirmed with a separate one-row probe
before the partition is stamped `COMPLETE`. A heavy page of a several-target partition splits the
targets; only a single target retries at the same cursor with a smaller page size. Edges stay local to the partition
until every page succeeds, so a later timeout cannot publish a successful prefix as complete; that
partition is instead `UNAVAILABLE` and the route result is partial.

Bounded relation routes used as field sources also retain a small, ordinary side-output per exact
match: owner class, target field, configured route id and label, and reached terminal entity.
Finalization compares each terminal with the completed target field and marks it `Retained` or
`Not retained`. This is deliberately not inferred later from the route's PIDs: two routes may use
the same properties, and one qualified route may contain several statements. The side-output is
declared only on classes that configure relation routes, survives snapshot save/load, and is an
ObjectView field. TransformApp can therefore facet the original owner instances by
`Wikidata relation route matches → Route`, or by the correlated `Route coverage` value such as
`Child by father — Not retained`, without a route-specific results UI.

The remaining slice is:

1. **#183** — the linear discovery graph is now persisted on the project and edited in
   the separate graph-configuration panel without a parallel field-source representation.
   The Start node's QIDs still belong to class configuration.
2. **#184** — consume the already executable graph result from population generation, retain per-run
   decisions in the acquisition result, and report all three counts. Review disposition already
   controls graph execution's next frontier; generation must consume that same result rather than
   re-evaluate it.

The classified-result acquisition contract above governs all three: a run must be
able to say, for every entity it evaluated, which outcome it reached and on what
evidence. Pushing the predicate into a `FILTER EXISTS` is an optimisation available
only where the caller asked for accepted nodes alone.

Then attach an optional endpoint constraint to the existing graph plan, compile its
relation demands through the datasource provider, and preview accepted, rejected and
unresolved candidate edges before any configuration is saved. The plan remains the
owner; the evaluator is execution machinery, not another persisted model.
