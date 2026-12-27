# SPARQL generation rules (WDQS)

Heuristics learned while tuning the Wikidata/DBpedia query generation. They are
written as **descriptions now**; the intent is to grow this list and later
encode it as a programmatic rule set applied/linted by `RuleNodeQueryBuilder`
(and friends) when it emits SPARQL.

Format per rule: **Trigger** (when it applies) · **Rule** (what to do) ·
**Why** (the evidence) · **Hook** (where it would be enforced in code).

---

## R1 — Limit DISTINCT entities, not result rows
- **Trigger:** a query returns up to N entities but also fetches a *multi-valued*
  field (e.g. `P1215` apparent magnitude — a star has several).
- **Rule:** aggregate the multi-valued field (`SAMPLE` = one value, `GROUP_CONCAT`
  = the list) and `GROUP BY` the entity; put the `LIMIT` on the grouped result.
  Never put `LIMIT` on the raw rows.
- **Why:** a row `LIMIT` cross-products: `LIMIT 6` over a star with 4 magnitudes
  + one with 2 = 6 rows = **2 stars** (Antlia "2 instead of 6").
- **Hook:** `childQueryForParent` (grouped + `SAMPLE`).

## R2 — Never inner-`DISTINCT` subquery + an outer pattern on the entity var
- **Trigger:** `SELECT * WHERE { { SELECT DISTINCT ?e … LIMIT n } <outer triple
  on ?e> }`.
- **Rule:** keep it **one** query (grouped). Don't re-fetch fields in an outer
  block, and don't wrap with anything that joins on `?e`.
- **Why:** Blazegraph **flattens** the subquery and re-scans the whole candidate
  set, discarding the inner `LIMIT` → timeout. Measured: inner alone ~1s; with an
  outer triple/SERVICE on `?e` ~60s.
- **Hook:** `childQueryForParent`, `valuesQueryForNode`.

## R3 — Label INLINE, not via `SERVICE`, for big-class subqueries with a `LIMIT`
- **Trigger:** labelling a subquery that has a `LIMIT` over a large class.
- **Rule:** use inline `?e rdfs:label ?l . FILTER(LANG(?l)="en")` inside the
  subquery. Reserve `SERVICE wikibase:label` for small/whole-result labelling.
- **Why:** `SERVICE` is a special form of R2 — it flattens the subquery and
  re-scans (Q523 ~3M → 60s). Inline label streams *with* the `LIMIT` (~1s).
  Also: `SERVICE` in **automatic** mode only emits `?xLabel` for vars named in
  `SELECT`; with `SELECT *` it emits **nothing** — must bind manually.
- **Hook:** `valuesQueryForNode` (`useService=false`), `labelService` (manual mode).

## R4 — A required label is a selectivity lever
- **Trigger:** a popular relation (e.g. `P59` → a constellation's ~20–30k catalog
  objects) where most targets are unnamed catalog dumps.
- **Rule:** when the node requires a label, enforce it **inline** as a hard
  `FILTER(LANG=…)`; it both restricts the scan to *named* entities and labels.
- **Why:** ~2s (named only) vs ~60s (all). Also fixes "renders as bare QID".
- **Hook:** `childQueryForParent` (inline label when `requireLabel`).

## R5 — Unhinted quantity filters scan their input
- **Trigger:** `FILTER(?v <= N)` on a quantity (magnitude, area) over a large set.
- **Rule:** don't rely on the filter to be selective — it scans. Bound the scan
  with another constraint (a selective relation, or a required label). Avoid
  `xsd:decimal(?v)` casts — they further defeat any index.
- **Why:** the root Star query over Q523 + `magnitude<=6` scans ~3M regardless of
  the threshold; only the label/relation bounds it.
- **Hook:** value-filter emission; a future "needs a bounding constraint" lint.
- **Ranked memberships:** `wikibase:sitelinks` has a single integer count per
  item. Ranked direct memberships with multiple targets use exact count bindings
  for small selective bands and a range-safe index hint for the open top band.
  The bands still cover every count, and the query returns members in rank order.

## R6 — Counterintuitive: a *looser* threshold can fill a `LIMIT` faster
- **Trigger:** scanning for the first N rows that pass a range filter.
- **Rule:** don't tighten a filter to "go faster". A looser bound means more rows
  qualify early, so the streaming `LIMIT` stops sooner.
- **Why:** `magnitude<=6` fills `LIMIT 200` faster than `<=4` (fewer qualify).
- **Hook:** guidance/recipe text, not codegen.

## R7 — Membership is the narrowest statement evidence that defines the class
- **Trigger:** `?e wdt:P31 wd:Qx` membership.
- **Rule:** prefer **specific** additional type QIDs (multi-QID `VALUES`) over a
  recursive `P31/P279*`. When membership is really a statement carrying a
  qualifier (for example `P528` catalog code qualified by `P972 = Bright Star
  Catalogue`), configure that statement evidence directly; do not approximate it
  with a broad entity type. Root generation and referenced-class edges compile the
  same membership. Bind allowed qualifier values with `VALUES` before the qualifier
  triple; a later `FILTER(... IN ...)` defeats the indexed lookup when the optimizer
  is disabled. A boolean membership test only asks whether one non-deprecated
  matching statement exists; apply preferred-over-normal rank selection only when
  the statement's main value is retained. Drop membership entirely on an edge only
  when another explicit constraint already defines the intended population.
- **Why:** `P31=Q8928` misses Aries (= *zodiacal constellation*); `P31=Q523`
  misses Alpha Antliae (= *variable star*). `P279*` is **over-broad** (Q8928 → 284,
  incl. Chinese/former/gamma-ray) AND **times out** over big classes (stars).
- **Hook:** `EntityBound` / `PopulationRequest` relation plus optional
  `QualifierCondition`, `additionalSourceQids` (root), `EdgeMembershipMode.NONE`
  (edge).
- **Explicit exception:** the datasource catalogue may offer an opt-in subclass
  closure. `RuleNode` cannot express it because its source QIDs are explicit
  alternatives, not roots to expand. That query therefore has its own
  `RuleNodeQueryBuilder.subclassMembershipBackboneQuery` entry point; callers do
  not assemble the `P279*` graph path or IRIs themselves. It remains label-free
  and should not replace the preferred explicit multi-QID model above.

## R8 — Per-parent vs one batched query
- **Trigger:** loading a child edge across many parents.
- **Rule:** use **per-parent** queries when each parent's candidate set is small
  and a per-parent `LIMIT` is needed. A single batched (`VALUES` of parents)
  query can't express a per-parent limit and pulls everything.
- **Why:** per-parent constellation→stars is ~7–18s each; the batched form over
  all constellations' stars times out.
- **Limits by parent rank:** for this configured lookup, batch candidate IDs and their
  sitelinks with `VALUES`, select each parent's slice in memory, then fetch the selected
  records' fields in batches. The query builder uses the same relationship and membership
  restrictions as the per-parent query.
- **Hook:** `RuleTreeExtractor.loadEdgeBatched`.

## R9 — Language fallback `"en,mul"`, but `mul` is overloaded
- **Trigger:** names that live only in the multilingual (`mul`) label.
- **Rule:** request `"en,mul"` so e.g. Q14044 → "Albaldah" resolves. BUT for a
  *"named entity"* filter prefer **en-only** — `mul` also holds catalog
  designations (e.g. `2MASS …`), so `en+mul` lets catalog junk back in.
- **Why:** Q14044 has no `en` label, only `mul` = "Albaldah"; but faint catalog
  stars also carry `mul` designations.
- **Hook:** `labelService` (fallback), inline label `FILTER` (en-only).

## R10 — A root over a huge class (≈3M) is inherently borderline on public WDQS
- **Trigger:** generating a root class whose membership is a very large type
  (Q523 "star").
- **Rule:** prefer reaching entities through a **selective relation** (e.g.
  Constellation→stars). Treat "all bright stars at once" as the hard case; expect
  ~40–60s even when correct, and consider a curated entry (WikiProject /
  sitelink) instead of `P31` membership.
- **Why:** no selective index for "magnitude range" over 3M; the streaming scan to
  find 200 named bright stars is ~40–60s cold.
- **Hook:** root membership; future WikiProject/sitelink source.

## R11 — An outer `ORDER BY` also flattens a big-class subquery
- **Trigger:** `SELECT * WHERE { { <subquery LIMIT n> } } ORDER BY ?x`.
- **Rule:** don't sort the extraction query over a large class. Drop the outer
  `ORDER BY` (let the inner `LIMIT` stream); sort downstream (the web
  `DomainModelSource` already sorts alphabetically). Or use a **named subquery**
  (`WITH … AS %r`) to keep the order without flattening.
- **Why:** same flatten as R2/R3 but triggered by `ORDER BY`: a notable-star root
  went **2s → 66s** purely from adding `ORDER BY ?valueLabel`.
- **Hook:** `sortAfterLimit` (now returns the subquery unsorted).

## R12 — A selective entry beats filtering a huge class (sitelink = "notable")
- **Trigger:** a root over a very large type where you want the *notable* subset.
- **Rule:** require an English Wikipedia article — `?a schema:about ?value ;
  schema:isPartOf <https://en.wikipedia.org/>` — as a selective entry. It bounds
  the class so the rest (magnitude, label) is cheap.
- **Why:** Q523 (~3M) → ~2886 notable; the notable-star root then completes in
  **~2s** (vs 38–66s) and returns famous named stars.
- **Hook:** `requireSitelink` (`appendSitelinkRequirement`); "Notable only" toggle.

## R13 — A named subquery prevents flattening but FORCES full materialization
- **Trigger:** wrapping a limited subquery in `WITH { … } AS %r` to keep an outer
  `ORDER BY` without flattening (the documented anti-flatten tool).
- **Rule:** only beneficial when the inner is **efficient**. The named subquery
  guarantees the inner runs to completion first — so it removes the early-stop
  streaming that hides a sloppy inner. Clean the inner first (no cross-product),
  else prefer streaming (R11).
- **Why:** notable-star root, ordered: **clean inner (constant membership, single
  `P1215`) = 2s; dirty inner (`BIND(…AS ?root)` + double `P1215` binding) = 51s**.
  The double-bind comes from one model field emitting BOTH a value filter and an
  included field on the same PID (e.g. `apparentMagnitude` ≤6 *and* the value).
- **Hook:** DONE — `sharedFilterVars` + `WikidataValueFilterSparql.appendWhereOnVar`
  dedupe the binding (root + child), so `sortAfterLimit` now uses
  `namedSubquerySort` (notable-star root: ordered, ~16s, flatten-free).
- **Corollary (done):** a value filter on the same property as an included field
  binds that field's var once — `?value wdt:Pxx ?f . FILTER(?f …)` — instead of a
  second binding.

## R14 — Put OPTIONAL/display joins in the OUTER part of a named subquery
- **Trigger:** a named subquery (`WITH { … LIMIT n } AS %r`) whose inner carries
  OPTIONAL display-only patterns (e.g. a `P18` image, optional scalar fields).
- **Rule:** keep only the SELECTIVE/required patterns (membership, sitelink,
  value filter, required label) in the inner; move OPTIONAL display patterns to
  the outer `WHERE { INCLUDE %r . OPTIONAL { … } }`, so they run over the `n`
  materialised rows, not the full inner scan.
- **Why:** one `OPTIONAL ?value wdt:P18 ?image` in the inner added ~24s over Q523
  (18s → 42s, timeout under load); moved outer it costs ~0 (the notable-star root
  with image stays ~1s).
- **Hook:** `valuesQueryForNode` (`outerFields`) + `namedSubquerySort(inner,
  outerPatterns, orderVar)`.

## R15 — Bind the membership constant directly, not via `BIND(… AS ?root)`
- **Trigger:** root membership emitted as `BIND(wd:Qxxx AS ?root) . ?value wdt:P31
  ?root`.
- **Rule:** for a single membership QID, emit the constant inline:
  `?value wdt:P31 wd:Qxxx`. (Multi-QID still needs `VALUES ?root { … }`.)
- **Why:** the `BIND` hid the constant from the optimizer so it didn't use it (or
  the sitelink) as the selective entry — ~18s vs ~1s for the notable-star root.
- **Hook:** `valuesQueryForNode` single-QID membership branch.

---

## R16 — Pin BOTH ends of a join with two `VALUES` (determinism)
- **Trigger:** a statement/qualifier join anchored on only one side (e.g. only
  the categories via `VALUES ?value` + a broad predicate `?e p:P1411 ?st`), so the
  intermediate spans all of Wikidata's P1411 subjects.
- **Rule:** when both the entity set (a pool batch) and the value set (allowed
  QIDs, e.g. the 59 Oscar categories) are known, emit `VALUES ?e { … }` AND
  `VALUES ?value { … }`. The two-sided bound shrinks the intermediate so the query
  reliably COMPLETES, and it only loads pool entities' statements. Replaces a
  broad `wdt:P31 <type>` value filter.
- **Why:** a one-sided heavy join soft-times-out on WDQS and returns a DIFFERENT
  partial row set each run (the 11076-vs-11142 drift). Bounding both ends removes
  the non-determinism at the source.
- **Hook:** `QualifierLoader.buildQuery` (entity-anchored + `cfg.hasValueQids()`);
  `QualifierLoadConfig.valueQids` plumbed from the value field's `allowedQids`.

## R17 — Split a light membership BACKBONE from heavy field enrichment
- **Trigger:** the root query fetches membership AND inlined fields
  (`GROUP_CONCAT` + labels) in one query over a large membership predicate.
- **Rule:** run a LIGHT membership query first (no fields → no `GROUP_CONCAT`) to
  get the COMPLETE member set, then enrich the same registry objects in a second
  query; roots = union by qid so a partial enrichment never drops a member.
- **Why:** the combined query soft-times-out and drops members; the light query
  reliably completes, so membership (what's served) no longer rides on the heavy
  query. `RuleNode.sampleCopy` already yields the fields-stripped backbone.
- **Hook:** `RuleTreeExtractor.load` inlined-fields branch (backbone + enrichment).

## R18 — A soft-timeout is an HTTP 200 with PARTIAL results (silent)
- **Trigger:** WDQS hits its deadline mid-stream and returns `200` with a
  truncated-but-valid result set; the client checks only `statusCode == 200` and
  parses the body, so it's treated as complete (a hard `500` timeout is retried,
  not silent). The extractor ALSO swallows per-parent child-query failures
  (`RuleTreeExtractor` parallel child load) and continues.
- **Rule:** a valid-JSON partial can't be detected from the body, so DON'T rely on
  the heavy query completing — apply R16/R17 to make queries light enough to
  finish. Make failures LOUD: retry (halve-and-retry) and surface an aggregate
  "N batches/parents failed" so a partial run is visible, not silent.
- **Complete population enumeration:** use bounded keyset pages ordered by the
  same expression used by the cursor. A short non-empty page is progress, not
  completion: continue after the actual last row received. Confirm an empty page
  with a separate one-row request. If a bounded page is too heavy, halve that
  page's size while preserving its cursor, and keep the proven smaller size for
  later pages. If even a one-row page fails, abort the population instead of
  accepting the prefix accumulated so far. Halving shrinks the rows returned, not
  the ordering WDQS performs over the population: when the population is a
  partition of VALUES targets, split the targets first and halve only a
  single-target page.
- **Hook:** `WikidataSparqlClient` (no truncation check); `RuleTreeExtractor`
  per-parent `catch … continue`; `WikidataKeysetPages` (the one keyset pager, each
  page its own logged batch unit), used by `RelationalObjectPopulationLoader` and
  incoming graph adjacency.

### Reusable assembly helper
`SparqlValues.clause(var, qids)` builds `VALUES ?var { wd:Q… }` (cleans + dedups
prefix handling) — the one place hand-assembled VALUES clauses go, used by
`QualifierLoader`, `DiscoverRecipientTypeQuery`, and the stratified sample.

---

## Cross-reference: the official WDQS optimization guide

[Wikidata:SPARQL_query_service/query_optimization](https://www.wikidata.org/wiki/Wikidata:SPARQL_query_service/query_optimization)
is the authoritative source; several of our rules rediscover it, and it offers
tools we should adopt:

- **Named subqueries** — `WITH { SELECT … } AS %r WHERE { INCLUDE %r }` —
  *guarantees execution order and prevents cross-query optimization*. This is the
  **direct fix for R2/R3 flattening**: rather than inlining everything to dodge
  the flatten, a named subquery forces the inner `LIMIT` to run first, which may
  even let us keep `SERVICE` labelling (with `mul` fallback). **Worth testing as
  a cleaner replacement for our inline-everything workarounds.**
- **`hint:Query hint:optimizer "None"`** (or `hint:SubQuery …`) — force written
  pattern order when the planner picks a bad plan (another lever for R2/R3/R5).
- **`hint:Prior hint:rangeSafe true`** — for type-safe range predicates (R5):
  prefer real range filters (`FILTER("…"^^xsd:dateTime <= ?d)`) over functions,
  and avoid `xsd:decimal()` casts.
- **Inverse property paths** (`?x ^wdt:P31/^wdt:P279* …`) and
  **`hint:Prior hint:gearing "forward"`** — selectivity for paths (relevant to R7
  if we ever need a path instead of multi-QID).
- **`SERVICE wikibase:mwapi`** (indexed search) instead of full-text label scans
  (relevant to R4/R10 — a possible alternative selective entry).
- **`COUNT(*)`** over `COUNT(?v)` for fast range counts; **`MINUS`** /
  **`OPTIONAL { } FILTER(!bound)`** over `FILTER NOT EXISTS` for set difference.

### Toward a programmatic rule set
Each rule has a **Hook** in `wikidata.query.template.rule`. The plan is a
small linter/optimizer over the emitted query (or the `RuleNode`) that:
asserts R1/R2 (no row-LIMIT on multi-valued; no outer-pattern-on-subquery),
chooses inline-vs-SERVICE labelling per R3/R4, warns on unbounded range filters
(R5), and prefers multi-QID over `P279*` (R7). See also the memory note
`sparql_limit_distinct_entities_pattern`.
