# quiz

A Wikidata-backed modelling and quiz platform. You build a domain model against Wikidata in a
Swing workbench (ModelBuilder), generate a snapshot of real instances from it, curate that
snapshot, and serve it to a web client.

Universal standards live here. Conventions that apply only to certain files live in
`.claude/rules/` and load when you edit a matching path.

## Modules

- `app/` — everything domain-specific: the Wikidata extraction/generation pipeline, the
  transform layer, the Swing workbench, the curation and quiz code. A plain directory.
- `objectview/` — a **git submodule** (`ggyepesi/objectview`, branch `main`): the generic
  object-rendering library (Viewable, Card, SearchPanel, SearchableView, virtualization,
  media). It knows nothing about Wikidata, and must stay that way — app concepts reach it
  through annotations and contracts it already understands.
- `web/` — the web client. A plain directory.
- `docs/` — design notes worth reading before changing the thing they describe, notably
  `sparql-generation-rules.md` (WDQS rules R1–R18), `modelbuilder-constructs.md` (the
  conceptual anchor: Class / Statement / Selection, identity regimes, membership) and
  `serving-the-web-app.md`.

## Package ownership

The product constructed by the modelling toolchain is a **domain**; `quiz` is one consumer
of that built runtime domain. Consequently `quiz.*` contains only quiz engine, quiz modes and
quiz-specific presentation. Domain configuration, compilation, datasource acquisition and
discovery, build, transformation, curation, enrichment, provenance, persistence and their
workbenches live under `domain.*`. Low-level source protocol clients and shared execution
infrastructure remain independent roots. See `docs/package-structure.md`.

Every desktop entry point lives in its owner's dedicated `.app` package and ends in `App`;
reusable Swing code lives in `.ui`. Command-line entry points live in `.cli` and end in
`Main`. Tests mirror production packages. Do not add compatibility launchers under retired
packages: update callers, documentation, service declarations and IDE configurations in the
same move.

Import domain-owned types and use their simple names in executable code; do not use a
package-qualified `domain.*` type inside a method where a local `domain` or `datasource` can
shadow the package. A headless owner exposes an intentional public seam to its UI rather than
co-locating UI with provider internals for package-private access. `.app` classes compose and
own window lifecycle only; reusable state and actions belong to the operation or `.ui` package.

## Build and test

Always build through the reactor, never `-pl app` alone:

```
mvn -o -pl app -am compile      # builds objectview from source first
mvn -o -pl app -am test         # app + objectview suites
mvn -o -pl app -am test -Dtest='SomeTest' -Dsurefire.failIfNoSpecifiedTests=false
```

`mvn -pl app compile` on its own resolves objectview from the installed `~/.m2` jar, which can
be weeks stale — you get "cannot find symbol" errors in `app` that look like app bugs but are a
stale dependency. Same trap in IntelliJ if it resolves objectview as an artifact rather than a
module.

## Committing objectview

The submodule is committed and pushed **separately**, before the superproject. A root
`git add -A` records only the submodule POINTER, so objectview edits can otherwise sit
uncommitted while app commits that depend on them are pushed — a fresh checkout then compiles
against stale objectview.

```
cd objectview && git add -A && git commit && git push origin main
cd .. && git add objectview && git commit    # "Bump objectview: …"
```

`git status --short` showing a leading ` m objectview` means the submodule has uncommitted
content. Push the submodule and bump the pointer in the same session as the app commits.

Commit messages are a single declarative sentence about what is now true — "A kind is settled
before the parts that depend on it are made", not "Fix ordering bug". The body says what was
wrong and why this is the answer.

## Architecture directives

Hard-won from the provenance/`source` refactor. Each fires at a decision point; the trigger is
the tell that you are about to make the mistake again.

**Rule number 1 — keep it simple.** Start with the smallest model that expresses what the user
can see and control. Do not introduce hidden identities, parallel names, versions, lifecycle
states or indirection until a concrete requirement forces each one. A simple concept must remain
simple in the UI, persistence and explanation. Implement the shortest direct path from the
existing input to the required result; do not add an intermediate state, abstraction, fallback,
decision point or lifecycle merely to make the implementation feel more complete. Before adding
anything, ask whether the existing owner can perform the required operation directly. If a simple
defect survives one attempted fix, stop layering fixes: trace the complete existing path from
input through mutation to visible result, find the missing boundary, and fix it there.

Choose the simplest configuration and view that express the construct's meaning. Reuse a
component when its behavior matches the user's task. A flat class list shows each class's
superclass in its settings. A group view shows groups with modeled or authored membership.
The shape of a hierarchy alone does not establish group membership.
*(Trigger: explaining an intrinsically simple construct requires a vocabulary of implementation
terms, or a fix introduces a new concept instead of removing the cause.)*

**Capstone — introduce nothing without a forcing reason.** The test is never "would this be
more complete, more honest, more future-proof" — it is "is there a forcing reason NOW". No
forcing reason, don't build it. Over-modelling, compatibility layers and speculative
abstraction are all symptoms of building past the forcing reason.

A "way to produce or derive something" is a **construct**. There should be ONE correct general
construct per thing produced:

1. **Fix the construct, don't except it.** When a general mechanism misbehaves for one case,
   improve the mechanism — never wrap it in a name- or type-specific exception. An exception is
   evidence the construct is wrong. *(Trigger: "I'll just special-case X here.")*
   **No domain-specific hacks.** Every domain-specific rule must be reproducible from
   persistent configuration that the user can see and edit in its owning editor. Save the
   datasource operation and its inputs, filters, ordering and limits. Shared code executes that
   configuration. When a rule selects the input for another operation, save the selection rule
   and bind its result as the input. Copying IDs from a preview records one run's result. An
   explicit list of IDs is valid when the user intends to choose those exact items. Preview
   and Build run the same configured operation. If the editor cannot express the rule, agree
   on a reusable configuration first or leave the feature out.
2. **A rename that relocates a symptom is not a fix.** Did this remove the cause or move it?
   *(Trigger: renaming to dodge a collision.)*
3. **One discovery path per concept.** The same fact must be derived one way. Two paths are a
   latent bug even while they agree. *(Trigger: "the schema comes from here, the rendering from
   there.")*
   A correspondence to another source (for example a Wikidata entity's English Wikipedia
   article) is class-level source configuration and renders as provenance; it is not a
   domain field and must not be rediscovered separately by each field or application.
   When an explicit acquisition retains that source document, its versioned structure is
   one source-evidence artifact on the correspondence. ObjectView inspects that artifact,
   snapshots persist it, and later field recipes consume it; they do not fetch or store a
   second interpretation of the same document. A Wikipedia article's introduction is one
   such artifact, retained from the batched lead acquisition; a separately fetched structured
   article is another (its sections, blocks and links) and is never a second source of the
   introduction. When the article authors a named item as a definition term followed by one
   or more descriptions, the retained source artifact keeps that as one titled block; a
   discovery view never reconstructs the relation from adjacent flattened text. Wikipedia
   lists are retained as ordered/unordered containers with their nested item hierarchy,
   and tables retain their authored caption, rows, header/data cells, links and spans;
   discovery views project those structures and never reparse their flattened text. Wikipedia
   article fields select generic projections of the introduction (the complete introduction,
   lead paragraph or lead sentence) or of the article (the prose directly under the first
   matching configured heading path). The target field assigns their domain meaning. A section
   field's picker inspects previously retained headings without fetching or writing data.
   Generate and Enrich reuse a retained revision when available and fetch a temporary article
   for an unread owner. The field stores the selected text and the instance keeps the article link.
   Full article retention belongs to explicitly configured evidence workflows.
   Parsed Wikipedia HTML uses one fragment
   interpretation for article content and rendered infobox values. Article projections consume
   its normalized text and links; rendered infobox rows retain its text, linked article targets
   and media together. A scalar field may project that row artifact's text, but acquisition and
   discovery must not reparse or flatten it into a competing fact.
   A configuration-defined datasource is still an ordinary registered
   `DatasourceProvider`/`DatasourceOperation`; configuration never starts a parallel runner.
   A datasource may also produce a bounded class population through an ordinary
   `CLASS_POPULATION` operation. It returns source identities plus explicitly named source
   records that could not be resolved; unresolved records never become invented members.
   A catalogue can supply a typed record under its own stable identity when the catalogue
   establishes the record itself. A cross-source match can fill in details or supply an
   already established identity, as in Glottolog languages matched to Wikidata.
   Preview and Generate execute that same acquisition query, then ordinary generation
   materializes the exact resolved identities. **Admit only** restricts the primary
   population before ranking and the cap. A completed empty admission yields no primary
   members. Failed admission leaves the run partial.
   A Wikipedia-category population means direct
   article members only unless recursive subcategory traversal is explicitly configured.
   A category can supply a group template's source records. Build reads the template's
   Members source and stores the resulting membership on the group. The model resolves
   the template's source record alongside other classes when it loads or the template changes.
   The template alone persists its source and member settings.
   Its first supported grammar is deliberately bounded JSON REST search → detail: exact
   selected source identities enter, explicit per-seed limits cap detail requests, configured
   source evidence proves which returned record relates to which seed, and the shared batch,
   retry, cancellation and query-log path executes it. Discovery renders those source-native
   records read-only through ObjectView. Turning one into a modeled class, population or field
   relation remains a separate explicit construct; a label match never makes that decision.
   External field acquisition distinguishes value supplied, source examined without the
   configured value, and provider failure. An examined-empty answer is durable source evidence;
   a provider failure remains retryable and makes the run partial, never an ordinary empty field.
   A datasource field may union explicitly authored finite relation routes. Each route is an
   ordered list of typed graph steps; there is no implicit repetition or closure. Execution batches
   each hop across the current frontier, retains the concrete paths that produced its terminal
   values, reports incomplete adjacency as a partial result, and then sends new entity references
   through the same semantic convergence used by ordinary generation. Preview, Generate and Enrich
   invoke that one staged acquisition path; a provider or domain never adds a second route runner.
   A route links; it never admits. Its terminal entities enter as bare references and the
   ordinary referent stamping decides their class, so on a reference cycle (Character.child)
   only an existing member keeps the link. A relation route can also explicitly **Link only to
   existing members**. In that case only matches to compatible, acquired instances fill the
   field, and unmatched candidates remain visible as route evidence. Admitting reached entities would be a separate,
   explicitly configured and type-checked construct. The statements that made a path true are
   kept as the owner's ordinary Wikidata statement provenance. An entity's QID source and those
   retained statements are separate in storage and identity. The card shows statement evidence
   and route matches beneath the Wikidata entry in Sources, with the same source visibility
   control. The original route paths remain available to Transform. Route coverage is retained from the
   executor's exact match — owner class, target field, configured route id and terminal entity —
   and finalization marks whether that terminal survived in the acquired field. Reporting and
   grouping consume that record without reconstructing the route from statement properties.
   A template group's saved decision and curation record its members and the claims that support them.
4. **Regenerate vs migrate is an explicit decision.** Don't default to compatibility. If the
   data is reproducible, regenerate clean; a translation layer is permanent pollution.
   *(Trigger: "but the old snapshots…".)*
5. **A reused mechanism must cover ALL its consumers.** Verify what it actually provides; a
   partial fit relocates the problem. *(Trigger: "we already have X, reuse it.")*
6. **Encode the principle as a forcing test.** A guard test that fails on new violations makes
   the rule self-enforcing (see `NameBasedRoleGuardTest`).
7. **Once the clean road is named, take it.** Intermediate shims are how a clean goal accretes
   a mess on the way. *(Trigger: "quick hack now, clean it up later.")*
8. **Survey what already exists BEFORE adding anything.** The structure is usually already
   there — go find it. Proactively, not as an after-the-fact check.
   *(Trigger: about to write a new class or mechanism.)*
9. **Source identity is constrained by configured type.** A shared datasource identifier
   unifies copies only when the consuming field accepts the entity's configured class: the
   same class, a subclass, or an explicit contextual representation. Merely occurring in a
   field must never retype an incompatible entity; incompatible values are absent from both
   the saved dynamic pool and its rendered materialization. *(Trigger: "the QID is the same".)*
   Source prose may nominate a reference only through a configured candidate-evidence
   binding, and its first bounded interpretation matches instances already admitted to the
   field's declared target class. A mention is a review candidate, never automatic class
   admission or field mutation. A member accepted from a member list on a cited web page is
   saved as a reviewed admission whose origin is that page. A linked group named in a cited
   member-side claim may also be proposed for reviewed admission. The article link must resolve
   to one source identity accepted by the configured group type. Admitting the group requires
   explicit approval and does not approve any membership. Every Build acquires reviewed admissions,
   and their cards keep the cited passages. A configured article-passage operation may retain bounded,
   versioned prose as a reviewable text value; it does not interpret that prose as entities,
   events, class membership or field relations. A separate configured passage-instance
   operation may propose one instance of a field's declared target class per bounded passage
   only when the model explicitly maps the passage text and source instance into fields of
   that target class. Each proposed instance is its own review card and is never accepted by
   default (it is not in Stage all safe results); the reader may stage any explicit selection
   of cards together, including all of them, and an instance enters the ordinary typed object
   graph only after acceptance.
   A configured table-row instance operation is the corresponding structural recipe: it
   names the exact retained section, table and display column, a concrete target class, the
   target fields for the row cells and source instance, and an optional field for resolved
   links. The target must be the field's declared target class or a subclass. One stable
   instance is proposed per row; its identity is the owner, field, configured table and
   display cell plus its occurrence among rows sharing that display cell, so an edit to
   another cell keeps the accepted instance. Those literal structural rows may be staged
   together. A row link may fill the optional
   reference field only when it resolves to an already-loaded compatible instance; an
   unresolved link never invents an entity. When one display-cell link resolves to an
   already-loaded instance accepted by the owner field, that instance is the member and no
   duplicate row object is created. An unlinked, ambiguous or incompatible row is represented
   by its configured target-class instance, with any resolved links retained in its configured
   reference field. Row-specific facts that must survive independently therefore require the
   row instance rather than a direct compatible-member mapping.
   A table may explicitly pair repeated display/context columns. The pair and any authored
   lettered entries project to contextual records, not new entity identities: a linked name must
   name the whole entry to identify a loaded instance. Keep the paired context even for
   identified entries; descriptions and ambiguous identities require individual review.
   An unlinked label may nominate a candidate only when it identifies one loaded target;
   when loaded targets share the label, retained source links must resolve the identity.
   A rendered infobox row may fill an empty statement relationship during Build when its recipe
   explicitly says **Fill a missing relationship during Build**; Country.capitals reads the
   Capital rows this way. It acts only on an owner whose relationship list is empty and that
   has no saved curation of that field. The row's links must resolve to exactly one Wikidata
   item through their article titles. If that item is not loaded, Build loads it through
   ordinary class acquisition as the relationship's object class, which must be a local source
   class. The statement record links both reciprocal fields and keeps the row and article as its
   evidence. A row that does not identify one compatible item fills nothing and is logged for review.
   A membership field may opt into corroborated membership (`docs/corroborated-membership.md`).
   Its routes and evidence recipes then declare whether they state a group-side list or make a
   member-side claim. The policy may keep or add an already-loaded compatible member without a
   review card only when agreeing group-side lists, a single group-side list, or a group-side
   list corroborating a member-side claim supports it, and records each automatic outcome with
   the saved snapshot, with its sources and rule; explicit review and source choices are
   curation. Disagreeing group-side lists and uncorroborated
   member-side claims go to review, whose decisions are persisted. An authoritative field
   correction keeps that field under curation rather than blocking Build or being overwritten.
   An explicitly selected retained sentence is instance evidence in curation, not an
   owner-specific Build recipe. The policy never admits an entity. Discovery measures where
   member lists live from retained evidence and changes nothing; only explicit promotions
   change curation, configuration or populations. The per-group Build recipes (rendered infobox
   links and one configured sentence, #592) remain only until each group is moved to the policy;
   no new one is added.
10. **Inspection is not an action.** Selecting, highlighting, hovering or navigating may change
   inspection state only; it must not silently configure another tool, mutate the model, or
   start expensive work. A mutation is an explicit, verb-labelled command that names its target
   (for example, “Use selected property as edge”), and every command produces an immediate
   visible result or explains why it had no effect. *(Trigger: a selection listener writes state
   outside the view that owns the selection.)*
11. **If the user cannot see and configure it in the UI, it does not exist as configuration.**
   Every supported setting must be inspectable and editable in its owning editor. A sidecar
   file, a hand-edited model entry or a rule in code cannot substitute for that editor.
   Show what each field holds, what any reference points to, and how its configured source
   supplies the value. `Object` and `Entity` alone do not describe the information a field
   holds. When a value keeps a source identity without a target class, say what identity and
   label it keeps. Apply this to summaries as well as editors.
   Use the declared field name in cards, pickers, charts, explanations and logs. A source
   qualifier's label belongs in the source configuration.
   **Use the same term for the same concept.** Reuse the established term in configuration,
   controls, results, logs, tests, documentation and explanations. Give different terms to
   concepts with different meanings. Name a reusable operation for what it reads or does,
   and describe a particular source or use case as an example. A member list can come from
   any applicable web page. Use **Subject**, **Property** and **Object** for the roles in a
   Wikidata statement, and let the selected property and items supply its meaning.
   An agent or background process must not make a configuration change on the user's behalf
   without explicit approval of that exact change. Inspection, validation and preview may not
   mutate configuration.
12. **Follow the design; a shortcut is a discussion, not a decision.** If a doc, a rule
   file or an explaining comment states how something works, read it before changing what
   it governs. Diverging is allowed and sometimes right — but it is raised explicitly and
   agreed, never taken quietly in the implementation. Every one of a recent run of UI
   defects was a design already written down and not read first: `MultiView` keeps
   sections side by side unless its owner opts into tabs; a tabbed owner uses the same
   top-level reveal registry as a group to make the target visible before focusing it;
   the pipeline design says a preview differs by scope and limits and never by dropped
   phases; `bounding-an-entity-end.md` says that construct carries population and never
   structure. *(Trigger: about to change something that has a design note or a comment
   explaining why it is as it is.)*
13. **Store the fact; do not derive it from something that merely agrees with it.** An
   implementation dependency the design does not state is a latent bug while it still
   agrees, and an unrepresentable state is its symptom — a class could not be a statement
   class until it had a property, because the kind was read off the property. If a
   decision can be made before its configuration is complete, it is stored. This sits
   beside rule 3 rather than replacing it: 3 forbids two routes to one fact, 13 forbids
   inventing a route where the fact should simply be kept. *(Trigger: "X is true whenever
   Y is", where nothing says X MEANS Y.)*
14. **Find the existing construct first — for small things too.** Not only classes and
   mechanisms: how a selection is handled, how a list and its chooser are built, which
   word the codebase already uses for the concept. Sharpens directive 8, which fires on
   new *mechanisms* and so let three hand-written copies of one list control through.
   *(Trigger: about to write a control, a phrase, or a name.)*

15. **When in the slightest doubt about what was agreed, ask — do not let the
   implementation settle it.** Directive 12 governs a design that is written down; this
   governs the gap where one is not. Reconstructing an agreement from memory and building
   it is how a design drifts without anyone deciding to change it, and the drift is
   invisible in review because each step looks reasonable on its own. Name the doubt,
   state the readings, and let the answer come back before the code does.
   *(Trigger: "I think we said…", or an implementation choice that no note, comment or
   message actually settles.)*

   The cost, measured: after a note that said every kind editor opens with its triple,
   the source editor shipped with the triple SEVENTH — behind a subtype control and a
   role list that both depend on it — the owned editor put it last, "Reifies statements
   of" survived as a free-text field that changes a class's kind by keystroke, and four
   panels ended in four different orders. No step of that was a decision; every one was a
   gap filled quietly.

16. **Give every kind of change an artifact that can see it, and look at the artifact.**
   A change is finished when something outside your own intent has confirmed it: for
   generated data the counts (`counts.tsv`), for an editor its rendered structure
   (`docs/panel-layout.txt`, enforced by `PanelLayoutIsCheckedInTest`). If no such
   artifact exists for what you are changing, build it FIRST — a change you cannot
   observe is a change you cannot claim, and a green suite is not observation when
   nothing in it can perceive the property you are designing.
   *(Trigger: about to report a UI or structural change as done with only a passing
   suite as evidence.)*

   The asymmetry that proves it: the same session verified a membership reshape against
   real data — 634 prizes, not 636 — while the panels drifted for a day, green
   throughout, because no test could see that the triple had landed seventh on one
   editor and last on another.

17. **Tell the user straight what is happening and what will happen next.** Do not
   reformulate, euphemize or substitute a more general description for the actual
   operation. Before work starts, name the work that will be done; while it runs,
   continuously name the work being done now and the work that follows. Loading and
   saving a domain, model, instances, cache or run log names the exact file being read
   or written. A running operation must not leave the user with only “Running…” or an
   unchanged log when the application knows the current stage. *(Trigger: the user has
   to ask whether a running operation is loading, downloading, recomputing, saving or
   stuck.)*

   User-facing text must make sense without knowing the code or the datasource's internals.
   Name the decision, the affected objects and what each action will do in the user's terms.
   A plan names its scope, sources and rules. A result shows what actually changed and
   what Accept will apply. Count each set once and label pool totals as context.
   Do not substitute internal names, identifiers or raw URLs for an explanation. When an
   exact identifier or citation is useful, keep it in clearly labelled evidence or technical
   details. Links must be clickable even in dialogs and use readable text that says what
   opens; the exact URL remains available as the link's destination.

   An action that continues after its click immediately disables its trigger and names
   the current work on the button or adjacent status. Expensive work runs off the Swing
   event thread so that state can actually be painted, and every success or failure path
   restores the action state.

18. **Same concept means the same processing and the same UI.** A preview, saved
   result and subsequently loaded domain are not three representations that may merely
   resemble one another: they use the same instances and the same declared model through
   the normal domain workflow. A result is applied to project state; **Save model/domain**
   is the single persistence boundary for configuration, generated instances and named
   run results. Closing a result does not secretly apply or save it.
   Class generation offers **Accept and save** at that same persistence boundary. Its
   result compares the proposed snapshot with the saved instances, preserves other classes,
   and keeps the review open when saving fails. Linked views refresh after a successful save.
   *(Trigger: introducing a special result renderer, inferred substitute schema, or a
   workflow verb that differs from the operation it performs.)*

   Enrich owns acquisition of configured field values for loaded instances. Its plan
   defaults to Whole domain and can select several fields. It executes the prepared
   sources for that scope and presents one result for Accept and Save. The Datasource
   tab describes configured sources and reviews candidate evidence.

   Workbenches render available operations through shared action components. An entry delegates
   to the operation's existing acquisition/execution process, logging and result/review
   presentation; an application may supply the current scope, but must not copy the fetch or
   invent another result path. Action-heavy work areas reuse the neutral shared
   source/context → explicit action → latest result-view navigator. A host may put distinct
   work areas in separate tabs rather than combine them in one tree; a crowded detail or a whole
   work area may be moved to a project-owned window and back (`DetachablePanel`, the same
   component, never a copy). In the Unified Workbench, Discovery, Datasource and Build detach
   their detail area; Transform detaches its whole tab. DataSourceApp keeps discovery
   and configured acquisition in one work area. A provider heading may appear in more than one
   work area as navigation context; it is not another provider definition or another route to
   the same action and result.

   Selection stays separate; the action's existing component and result-view deck stay on the
   right, but the deck's horizontal tab strip is hidden. The result nodes under the producing
   action mirror those exact views and are the only visible navigation for that result. Selecting
   a source, action or result only reveals it. ObjectView renders the workflow groups, and
   the actual records supplied by each result view are its group's members. These are session
   groups for browsing results. Domain membership comes from the domain's own groups.

   Save and Load are concepts, not local button implementations. Every save/load entry
   point uses the shared persistence confirmation UI and names the domain, instances,
   model/types and exact files that the specific operation will read or write. TransformApp
   shows the owning project's Domain/Model kind; saving a model-backed working domain keeps
   that kind and writes its semantic subclasses to the owning model and ordinary snapshot,
   never to a detached same-name transform dataset.
   A model-backed save checks the version opened by that session before writing and refuses
   when another writer changed those files. The same store lock covers the check, project
   writes and shared registry update. A successful save advances that session's version.

   **QuizApp and the web open saved configured domains only.** Their catalogue is the
   registry's saved `served` snapshots. The web publishes the loaded domain's `servedTypes`;
   desktop QuizApp lists only classes that allow quiz input and have saved instances,
   with their instance counts. Graph annotations are not quiz inputs. A model may hide
   a helper class from the quiz picker without changing its use in fields or groups.
   A class can use compatible base-class grouping; the shown members stay in the selected
   class. Neither client carries a second hard-coded domain/class list. Live hand-written
   domains remain available in TransformApp as conversion inputs, and enter QuizApp only
   after **Save domain**.
   A model snapshot is local working data: its registry entry stays, marked not served, so
   TransformApp can still load it; changing a domain to a model stops serving it without
   removing those local instances. Every save writes that one registry state.

19. **A reusable instance population is a `PopulationSelection`.** It stores one class
   name and the stable datasource identities of explicitly chosen instances, never copies
   of their mutable objects. Sampling and highlighting only edit the draft; saving is an
   explicit action that names the selection, count and model file. Graphs consume this same
   saved construct rather than owning another QID list. Statement subject/object bounds also
   consume it through the same named-selection reference used by vocabularies; they do not
   require the same QIDs to be copied into a second `VocabularySelection`.
   A publication may omit members named by one declared reference field on its own members.
   Publication only omits an in-scope member with one direct owner that is itself retained.
   Chains, cycles and multiple owners stay in the published population and are reported.
   References keep their original identities, classes and links. The saved selection supplies
   the imported role's members for classification, including on offline Remap. A typed
   reference alone gives no membership in that selection.

   A **transformed class is not a population selection and not an ordinary subclass**.
   Its saved `TransformationClassSource` is stored on that class, as the population-source
   sibling of `GraphClassSource`, `StatementClassSource` and `AggregateClassSource`; there is
   no project-level transformation construct, second name, second declaration id or output-class
   reference to keep in agreement. `populationMode` stores the class's authored population
   decision, while the source stores its input class and ordered steps. Build operations target
   the output class's declaration id, and that same id owns the artifact across class renames.
   Its typed instances are a
   separately materialized population artifact owned by the model. A base class contributes
   schema but never fallback membership. TransformApp edits/previews the shared headless
   transformation configuration; ModelBuilder may invoke the same executor through a
   datasource adapter, but neither application owns a second execution path or automates
   the other. See `docs/transformation-models-as-datasources.md`.

   Creating a subclass from a hand-picked TransformApp group stores the exact member QIDs in
   one `PopulationSelection` and gives the subclass an `IN_POPULATION` condition referencing
   it. The selection owns the frozen membership; the condition does not copy it. A reproducible
   filter group instead becomes a materialized transformation source. A rule-produced group
   whose headless step is not implemented (currently including a type-spec group) is refused
   with that reason; it never degrades silently into inherited base membership.

   **Imports cross the instance boundary only through a referenced population.** An
   imported class contributes its configuration and may be used as a field type, but its
   owner's class snapshot is not imported and its original population rule is not rerun
   by the consuming project. When one of the consuming project's own constructs names an
   ordinary imported `PopulationSelection`, generation materializes exactly those saved
   QIDs as instances of the population's class. A transformation-produced population also
   publishes one separate typed materialized artifact; consumers load exactly its selected
   members from that artifact, never the owner's complete snapshot and never a reacquired
   QID-only substitute. Unreferenced populations remain declarations, and several referenced
   populations of the same class contribute their union.

   **A link-only bound limits the targets of a cross-domain field.** The field names a
   published population of its target class. Build reads its selected QIDs from the owning
   model and stores links to those instances. It creates no local instances and reads
   no foreign snapshot. Check that the publication exists and has members before
   acquisition. An unavailable bound leaves the Build incomplete and names the input.

   A TransformApp relation-closure group is a saved produced-group rule over the loaded
   object graph. It names a bridge class, the bridge fields leading to group members and
   traversal entities, an admission `PopulationSelection`, and explicit seed entities.
   Seeds reach members even when outside the admission population; only admitted traversal
   entities may continue the walk. The group contains the reached members, renders through
   the ordinary ObjectView group panel, and performs no datasource requests.

   **A statement's subject-discovery objects and retained objects are separate bounds.**
   A saved population may answer “which objects do we use to find subjects?” without
   answering “which object values do we keep on those subjects?”; generation must not
   silently reuse one answer for both questions. This lets a controlled position population
   discover its complete holder population while retaining the first outside positions as
   the boundary. Such retained entities are classified through the ordinary subclass
   condition: a subclass may say that its base instances' datasource QIDs are inside or
   outside one saved `PopulationSelection`. It is local, idempotent classification over the
   generated object graph, not a second population query and not a special graph run.

20. **A graph constraint is a class of kind `GRAPH`; only its pipeline differs.** Its
   identity, its name, rename propagation, its place in the classes list, its editor and its
   persistence all come from the class construct, and its instances are its annotation set.
   Its configuration is a `GraphClassSource` — start node, next nodes, evidence condition —
   the sibling of `StatementClassSource` and `AggregateClassSource`. It is named where every
   class is named, so there is no name of its own beside the class's: the name that keys the
   annotation file and the name shown in the editor are one fact, and `declarationId`
   underneath it is what a rename does not move. **A project may declare several**, because a
   domain needs more than one discovery rule — one narrowing the offices worth asking about,
   another reaching their holders. Its ordered next-node path is authored and shown whole;
   earlier nodes are intermediate and its terminal node produces instances of exactly one
   configured class, which is never itself or another graph class. The annotation instances
   reference those candidates and the candidates carry a hidden reverse reference, so
   ObjectView/MultiInstance renders one connected object graph. Result tabs keep the graph's
   original Accepted/Review/Rejected classification; manual accept/reject is a separate
   override mark and never rewrites or moves that original result. **Those tabs render the
   exact output-class candidate as the card, with the original decision, manual override and
   per-candidate reason as decoration; graph configuration and traversal bookkeeping stay on
   the hidden annotation, not as a second user-facing object.** Applying NARROWS the output
   class to the accepted population, keeping the project's own instances whole — it never
   replaces them with candidate shells. Population selections are created from class
   instances, not from the graph editor. The annotation snapshot lives beneath the owning
   project and is written only by Save model/domain. **Show instances has one window and one
   ObjectView for ordinary classes and every named graph-annotation class; selecting a graph
   class does not switch to the run-results workflow. Each graph constraint is one class tab
   with `All`, `Accepted`, `Review`, and `Rejected` ObjectView subtabs; those partitions read
   the original graph decision, while manual overrides remain marks.** Saving unchanged graph configuration
   retains its completed result; only changing that graph's configuration invalidates it. A
   class graph input means all currently
   loaded instances of that class, while a saved population is one alternative input that
   already names its class.

   A hierarchy restriction on a source class belongs to its population configuration.
   Generate checks the generated class memberships with the shared hierarchy traversal.
   Optional entry fields are tried in order, and fallback requires a successfully read
   empty field. The scope may also load the ancestor paths of its accepted candidates
   as instances of the class that declares the parent fields. It loads only missing
   identities through ordinary class acquisition. Unread relationships or missing
   selected ancestors leave the scope incomplete. Remap and Enrich keep the last
   generated scope membership.

   A graph population result states whether it **narrows** its output class or **adds**
   memberships to it. Additive expansion preserves every existing member and stamps the
   reached generated instances with the output class; it never substitutes candidate
   shells. Accepted identities that have no generated instance remain pending on the applied
   annotation set; the next Generate run acquires them as a supplemental population through
   the ordinary class pipeline, unioned with rather than replacing the configured population.
   A build may continue past pending additive identities only when a later Generate step is
   configured to acquire that graph result; otherwise it stops `INCOMPLETE` before publication
   and Save and names the missing count.
   When the output is a transformation-produced class, acquisition targets that
   transformation's input/base carrier; the transformation and the later graph application
   remain the only operations that can assign the produced output class.
   Closing without Apply contributes nothing. A replacement-chain expansion may declare equivalent directed edge alternatives
   (for example outgoing `replaces` and incoming `replaced by`) and repeat them until no new
   identities are reached. A next node may name a `PopulationSelection` as its admission
   boundary: reached identities outside it remain Rejected annotations with the population
   failure and reachability bookkeeping, but are never expanded, including during a repeated closure.
   The selection is an ordinary referenced/importable population, not a graph-owned QID list.
   This is a separate named graph rule, not another meaning hidden inside the original
   population-discovery constraint.
   Each entry records what it was reached from; an entry counts toward the result only while a
   chain from the start reaches it through entries that are not rejected — by hand or by
   evidence — so rejecting one takes what was reached only through it out, without a rerun.
   Waiting for a decision is offered only on the output node, whose entries are the result.

   *(This supersedes the earlier rule that a graph constraint carries its own authored name.
   That name was at once the identity of its annotation set and a free-text field an editor
   rewrote, which is how a run saved as PositionFilter came to sit beside a model calling
   itself GraphConstraint with nothing able to notice. Refusing a silent default treated the
   symptom; the cause was a construct with no identity apart from its name.)*

21. **Model reuse and local execution are independent.** `MODEL` means its declarations
   and relevant selections may be imported; it does not mean the project cannot generate.
   A model whose acquisition configuration is complete may generate, load and save its own
   local instances for curation and graph work. Graph constraints are likewise runnable
   whenever their own configuration and instance/population input are ready. Imports read
   configuration and selections only — never another project's snapshot, graph annotations
   or other run results. An imported selection stays owned by its model and is read-only in
   the importer, just like an imported class; edit it in the model that owns it.

22. **Persist an expensive graph before fallible local materialization.** Once generation
   has finalized its shared object graph, write that exact graph to the named recovery file
   before mapping generated Java instances. Remove it only after the project save that
   persists that run succeeds: a mapping failure or a save the concurrency guard refuses
   keeps it. A later Generate action explicitly offers to load that file and resume
   materialization without repeating remote acquisition, and rejects it when the model
   fingerprint differs.
   *(Trigger: a local mapping/rendering defect would otherwise require another Wikidata run.)*

23. **A delivered project is a headlessly executable artifact build.** ModelBuilder and
   the interactive workbenches edit and inspect declarations; none is the execution boundary.
   Application ownership is explicit: ModelBuilder authors source configuration;
   DiscoveryApp inspects possible source structure without changing the project merely by
   browsing it, and may explicitly promote a discovered reusable source into that same
   ModelBuilder configuration;
   DataSourceApp runs external identity/field acquisition and review; TransformApp performs
   local grouping, transformation and manual edits over the loaded object graph. DataSourceApp
   and TransformApp currently reuse the same class/group/field scope implementation by opening
   one purpose-parameterized workbench panel; that is not yet an extracted scope component.
   A future unified workbench owns one live project configuration in memory. Its ModelBuilder,
   discovery, datasource, transform and curation components edit only the declarations they own
   on that same object; they do not load private copies or reconcile parallel configurations.
   They invoke the same headless processes; neither application drives the other and no
   acquisition or transformation runner is copied.
   Generation, graph run, graph-decision application, transformation, population publication
   and project save are elementary operations accepting compiled configuration and explicit
   typed inputs. A thin coordinator validates and runs every configured step in order,
   including declared dependency builds, then publishes the final servable result without
   loading UI classes. Review remains explicit persisted data: an unattended build
   either has complete decisions/a declared non-interactive policy or stops at
   `AWAITING_DECISION` without replacing the last complete output. A successful build has
   already written its artifacts: an editor that launched it synchronizes the complete saved
   project and snapshot as part of completion, before showing the inspection-only result;
   closing or pressing Apply is never required to make memory agree with disk. See
   `docs/transformation-models-as-datasources.md`.
   Saved decisions and explicitly supplied populations and snapshots remain inputs. Generate
   starts with its configured inputs and supplies its new result to the next step. Explicit
   generation recovery is a separate workflow. **Retry failed lookups** in Unified Workbench
   continues a saved Build with the same configuration. It reuses complete ranked Wikidata
   answers, including empty answers, from that unfinished Build. A retryable failed lookup
   that includes subclasses uses a subclass path with labels loaded after the limit. The
   configured priorities and limit still decide which rows are selected. Other steps run
   through the normal Build plan. A fresh Build starts without those answers.
   *(Trigger: a complete domain can only be reproduced by manually switching applications or
   by replaying UI actions.)*

24. **The current construct inventory owns every instance artifact.** Class, graph,
   population and vocabulary selection are one lifecycle concept: a construct with a
   stable declaration id. Load instances, Show instances and Save domain/model all use
   the same current in-memory inventory to project the object pool; no editor maintains a
   private list or deletes a snapshot. A confirmed edit changes memory only. Save makes
   the on-disk manifest exactly the current inventory, writes the projected instances and
   removes only files owned by declarations no longer present. Cancelling a later action
   cannot restore a previously removed construct, and closing without saving leaves disk
   unchanged. The manifest is written last so it never claims a partial save completed.
   *(Trigger: a class/graph/selection/population has its own load, show, removal or save
   rule, or a configuration edit deletes instance files before Save domain/model.)*

25. **Modularity: express a construct in simpler existing ones, immediately.** When a
   construct can be written in terms of simpler constructs that already exist, rewrite it
   into them once, at the boundary where it enters (creation, load, edit), and let every
   consumer see only the simpler form. A shorthand that survives past that boundary forces
   each consumer to interpret it, and each interprets it slightly differently: `allFields`,
   `allMinorFields` and an absent child config were read by the editor, Card, ValueRenderer,
   the table, the web serializer and quiz extraction, each with its own fallback, while the
   same config looked like a plain list of ticks to the person who wrote it. *(Trigger: a
   flag, alias or "absent means …" that more than one consumer branches on.)*

26. **An owned class has one schema and any number of production sites.** The owned
   class declares field type, cardinality and rendering once. Each owner field is a
   production site and may override only how those shared fields are acquired (for
   example, the same logical field may read `P1` from one owner kind and `P2` from
   another). Runtime identity is component class + production site + owner identity.
   Every owned class visibly declares the same derived, read-only, singular `owner`
   reference in that shared schema. Every owned instance stores the instance that
   produced it there. The reference value carries the
   concrete owner's logical type; multi-instance navigation resolves it only by the
   complete ⟨logical type, identifier⟩ identity, never by identifier alone.
   Sampling asks for one explicitly selected owner site or all sites; property discovery
   names the site it inspects. Never introduce an artificial subclass merely to give the
   same component schema a second owner, and never let a site override change schema or
   derivation semantics.
   *(Trigger: an owned component is useful on a second owner class.)*

27. **Polymorphic entity populations use one base-and-extension pattern.** A named base
   class supplies shared schema and the fallback representation. Population may be
   produced directly for a known extension, in which case ordinary inheritance makes it
   a base instance too, or it may enter through the base via an ordinary membership
   construct such as occurrence as an entity-field value or `item P31 type`. Explicit
   ordered contextual-representation rules refine only those base candidates whose
   extension was not already known. Representation never depends on which membership
   construct supplied the population. This is the same construct for source classes,
   ordinary fields, statement participants and the derived owner reference of an owned
   class. A reusable model may declare the base before it knows the consuming project's
   extensions; the importer adds them explicitly. Never expose the Java/ObjectView
   `Viewable` interface as the semantic class, and never create a second renderer-only or
   runtime-type-only polymorphism path. A field that directly targets an evidence-defined
   class may nominate its values for that class, but a field on a cycle of class references
   cannot produce members along that cycle: every edge on the cycle only links members
   supplied by another population construct. This includes a self-reference as the
   one-class case. Recursive population growth is an explicit graph/generation construct
   with a visible boundary, never a side effect of semantic field completion. A derived
   field may select that authored base as its target, but normalization must never create
   or remove the base class: missing vocabulary is a validation error, not configuration
   performed on the user's behalf.
   *(Trigger: an entity population is described as “any class”, `Viewable`, or “the
   runtime object decides”.)*

## Working agreements

- **Build features by assembling pieces that already exist.** Defer new automation until
  something really forces it.
- **Use curation as a last resort.** First check whether an existing configurable source
  can supply the fact during Build. Use sourced curation for gaps the configured sources
  cannot resolve reliably.
- **The quiz generator handles question and answer ambiguity.** Keep source values
  intact in Build and saved domain curation when they are unsuitable for a particular quiz.
- **Keep QuizApp and the web quiz in sync.** Implement shared configuration and gameplay
  behavior once, and verify changes in both clients.
- **Quiz types share selection semantics.** Question/answer indexing, correctness and
  exhaustion are common quiz-domain processing; a quiz type owns only its genuinely distinct
  layout and interaction. A fixed-size choice set is constructed once and rendering never
  filters it afterwards. Exhaustion may decide whether an answer is still owed as a correct
  response or how it is marked, but an exhausted value remains a valid distractor. Selected
  keys are also the content boundary: the quiz engine assembles the exact query and answer
  objects that produced each key and retains their source-instance identity for scoring. Each
  assembled object contains only the configured fields; an unselected display label is explicitly
  empty. The same query/answer `ViewConfig` is reused for field order and presentation — there is
  no second mapping — while the assembled object's absent fields enforce the selection. ObjectView
  must not rediscover the tuple. Selecting a collection keeps the whole selected collection in
  the assembled object. Key extraction may enumerate its members, and fields selected below an
  object collection stay correlated within the same member, but that enumeration never trims the
  collection presented by the assembled query or answer object. Selected
  object fields and their child fields are independent selections. Selecting an object field
  alone contributes its caption but no value path; its display or other nested fields enter the
  quiz key only when the user explicitly selects them, so selecting a
  self-reference such as `Person.spouse` never recursively selects another `Person` graph.
  Selected multi-value fields expose their Cartesian combinations as a lazy random-access view: the
  shared quiz index retains compact alternatives and materializes only a requested key, never
  the complete product or one copy of the same answer product per question key. If one
  instance still exceeds the indexable combination limit, quiz creation stops without a
  partial index and reports that instance together with the contributing fields and their
  value counts.
  A saved quiz can set a display maximum for each selected collection clue. It shows the
  first available values in presentation order before questions with the same clue are
  grouped. Answer values and the saved collections retain all of their items.
  A selected collection clue is required: an instance with no value for it produces no
  question. An empty single-value clue is left out and the remaining clues still show.
- **ObjectView DISPLAY is an ordinary field with one presentation role.** It is selected,
  hidden, searched, sorted and projected by the same `ViewConfig` rules as every other field.
  When selected, its one painted occurrence is that object's title/caption; it is not repeated
  as a body row. The caption carries the DISPLAY field path/value for search and highlighting.
  When unselected there is neither field value nor caption and no
  fallback through `getName`, `getDisplayName` or a reference label, while every other child
  still follows its own tick.
  Selecting an object field never selects DISPLAY (or any other child) implicitly. In a
  quiz key an object with no selected children contributes its field-name caption alone; in
  a View, search or sort config an object or object collection is a branch, present only
  while something below it is selected (or it inherits), so neither a caption alone nor
  `field name (size)` alone is a View state. An older config that ticked one alone is
  converted where it enters (`ViewConfigDesugar.connected`), never by a renderer. An
  explicit empty child config is not a legacy shorthand for a display-only or all-fields
  config. A newly created default View config is the one exception to that
  word "implicitly": it ticks every top-level field and the DISPLAY of each object they
  lead to (nothing deeper), and an `@Inline` object's own fields one level deep, since it
  is part of its owner — all as ordinary ticks a reader can untick (`ViewDefaults`). A
  field selection's default (search, sort, quiz key) ticks nothing below an object.
  An automatically created default may express a recursive projection by inheriting the
  nearest ancestor config of the same declared type (`ConfigChain`). An explicitly authored
  child config always wins and may continue to any finite depth along a cycle; disclosures
  materialize the next editor level lazily, and merely opening one never changes the config.
  Like every occurrence, an
  inherited one starts folded, so only the reader's clicks set the depth; an object already
  on the path ends it. Search and sort
  read through the same inheritance, each object once per level from a root; a quiz key
  never inherits. A sort compares a path's values one by one in the order it reads them
  (#368). A finite field selection records that fact on its `ViewConfig`; a renderer must
  not infer View recursion from the same literal field tree. This keeps one config usable
  for both quiz projection and presentation without reinterpreting its selected paths.
  Unticked means absent for every field and field role. View Config's **Show empty fields**
  is off by default. When off, selected blank text and collections/maps with no present member are absent.
  A declared collection with no stored value counts as an empty collection, so it shows only
  while the toggle is on; an absent scalar remains absent. With the toggle on, a ticked collection renders
  `field name (size)` for zero or multiple members and builds its members
  lazily on expansion. A single member renders directly under the field name with its own link
  or disclosure. Each member recursively follows the same config. What starts open
  is a presentation policy independent of selection, and it is one rule (`Disclosure.initiallyOpen`,
  #398): **each expand opens exactly one level.** An open object shows its plain values; every
  object and collection inside it starts folded under its caption or field name. Opening a
  collection shows its members folded under their captions — a member with no caption has
  nothing to fold under and shows itself. Plain `@Inline` decides placement. **Inline details**
  explicitly opens a modeled field with its owner and defaults to the nested detail fields,
  leaving its DISPLAY and owner reference unticked. For a typed map, the entry's key is
  its DISPLAY field and remains ticked by default so the details identify the linked instance.
  The key uses a reserved field name independent of the details class. A map shows its
  field name and count first, including with a single entry. Opening it shows
  the keys. Each key's link still navigates to its card, and its own disclosure opens the
  selected details. **Inline details** on a map selects those fields without opening the map.
  An **Inline details** map inside an object that opens with its owner keeps those entry defaults.
  Renderers use the executor's disclosure decision. A view may name config paths that open with their owner (`RenderContext.setOpensWithOwner`; the
  query log opens a run's `steps`) — an input to the rule, never an exception inside it.
  A card is the root occurrence of the same rule and the same choice store. In a view with
  the search bar every captioned root can fold, and whether roots start **open** or as
  **captions only** is the reader's setting: a presentation flag on the view's root
  `ViewConfig` (`rootsFolded`), chosen by **Top-level cards: captions only** in View Config
  and persisted with the config (#407). The view's code
  (`setCollapsibleCards`) only supplies its default, filled in where the config enters the
  view. Each card reads its own view config, so the sections of a coordinated view
  keep their own setting; switching forgets the open/closed choices made by hand on that
  view's cards. Opening more than one level at once is an explicit command on
  one node — **Expand all below** / **Collapse all below** on a chip or a card title — which
  writes the same choices a click writes. **Collapse all below** keeps that node's own
  state and closes its nested disclosures. Reopening one of those opens one level again.
  There is no panel-wide expand mode.
  `docs/disclosure-layout.txt` is the checked-in first render (`DisclosureIsCheckedInTest`).
  Render hints, backing type and card/table layout may change presentation, never these selection
  semantics. A scalar reference whose target already has a top-level card is navigation only and
  never repeats that target's configured fields inline; with its DISPLAY unticked the
  link reads “Open”, naming the action and never the object or its type. An explicitly
  expanded object collection is different: its members are the collection's configured
  projection, so top-level registration never suppresses their selected child fields. A
  member of a reference collection whose target has a top-level card keeps that projection
  and its caption navigates to the card; its separate disclosure glyph still expands or
  collapses the projection. A member whose projection has no field beyond its caption has
  nothing to expand, so it is navigation only. DISPLAY selection controls neither navigation
  nor whether those collection-member fields render. In Search, Sort and View configuration a scalar reference
  is consequently one terminal navigation value and has no disclosure control; an object
  collection still discloses the projection of each member.
  **The Search, Sort and View editors admit only connected nested selections.** A raw
  value or collection of raw values may be a terminal tick. Ticking a nested value
  activates every object/collection owner on its path; an object owner cannot be
  activated without a selected nested field. Unticking an owner suppresses its whole
  configured branch without erasing it: remembered descendant ticks stay visible but
  light grey, remain editable, are persisted, and return when the owner is reticked. Editing
  those descendants does not retick the owner; removing individual descendant ticks is what
  forgets them. A manual configuration may continue through any recursive object/collection
  branch to any requested depth; only an untouched automatic default inherits. Search
  may still find a field hidden by View; navigating to the current hit temporarily
  reveals that path without changing the saved View configuration.
- **A `ViewableGroup` is an ordinary ObjectView `Viewable`.** Every live, computed,
  synthetic and snapshot-backed group publishes the same shared field contract; rendering,
  search, sort, persistence and configuration never reflect an implementation class to
  rediscover a second shape. Membership, subgroups and an optional group-entity reference
  are ordinary visible fields; the parent link and group role are structural bookkeeping.
  A non-empty group's members also extend their unanimous ordinary fields to the group:
  a scalar/reference value extends only when every member has that same known value, and a
  collection contributes only values present on every member. Missing data is not agreement.
  These values are recomputed projections, never stored copies. Group A is a subgroup of B
  when A's effective members are a strict subset of B's; empty and equal member sets establish
  no direction.
  A group outline is a compact `JTree` navigation over those same objects, not a separate
  group-card renderer: each row counts the distinct members of its whole branch, including
  members held by that node, and retains native keyboard navigation. Its search and ordering
  act on group captions only, since one outline may hold several group classes. The parallel
  selected-members view keeps the ordinary full
  Search/Sort/View controls for the member class. An explicit disclosure renders the selected
  group's ordinary ObjectView fields in one shared details area. `GroupMembersView` is the sole production composition
  of that outline and its member content; applications and compatibility facades supply the
  member view and selected-node actions to it rather than constructing another group tree or
  flattening groups into instance cards. A host that owns its own detail area, such as a
  workbench action tree, uses the same outline through `GroupTreeView.navigation`. Selecting a modeled group node is already an explicit
  selection of that group instance: a discovery or field-action handoff preserves it and never
  asks the reader to select and add the same group again. Source inspection and configured field
  acquisition remain distinct named actions; both enter their existing shared workbench rather
  than adding a group-specific fetch path. A group is declared by a group template, never by a
  class setting. The template names the ordinary collection field that supplies members
  during Build. The records' configured population producer still decides which records exist. A template may also declare **generated groups**. Each has a stored identity: it reuses a loaded Wikidata item
  or is created under that identity, never under its name. Each also names a member class and a
  member choice: all, a Wikidata statement, or selected items. Build fills them in **Fill
  generated groups**, which the plan places before each **Save project**. For each generated
  group, that rule supplies its direct members. The corroboration policy and Wikipedia
  recipes also write their results to their groups. The ordinary input fields keep their values.
  A generated group's Wikidata statement choice queries Wikidata for the loaded candidates
  during Build and saves the resulting membership. Use **Saved reference values** when the
  candidate's saved field already supplies the membership fact. This group template reads that
  field when instances are opened, with no datasource request or saved copy of the memberships.
  Both choices accept several Wikidata item IDs. For a typed saved field, select loaded cards by
  their class and instance identity. Local identifiers work as well as Wikidata IDs. A card joins each
  group that matches one of its values, and every group links to that same card. An optional
  unmatched group collects cards with no match. The member class limits the candidate cards to
  direct assignments by default. **Include subclasses** also admits cards of its subclasses.
  **Saved text sets** also accepts a single text field, whose value supplies the group's name.
  **Add field from groups** can read memberships for the current card or for the keys of a
  configured map. If several keys share a group, the field links to it once.
  A group holds members. A subclass classifies instances.
  A project declares its group templates independently of its classes. The template supplies
  a fixed structure for members and child groups, and gives each group a separate identity and
  a class instance or text as its description, unless the record is the card. A template can
  also acquire groups directly with no description class. Their source identities supply names
  and evidence, and the template declares the member class, sources and review policy for the
  built-in Members field.
  A Wikipedia list template reads the same structured entries and links as Discovery and links
  existing members. It can name a Wikidata member property for a linked group article and an
  expected number of members. A group uses its Wikidata identity when known, otherwise the
  page, section and caption within the template identify it. Build saves the exact revision and
  any entries that need membership review. It publishes the resolved groups while retaining
  previously built membership for entries still under review. Preview and Build run the same
  registered Wikipedia operation. Accept or reject saves a membership review choice in curation,
  keyed by the group and the evidence shown. Review can select existing instances of the
  configured member class when the article does not identify them. Accept updates the group's
  members in the open project and on reopen, with no Build required. Build reuses the choice
  while that evidence matches. Build saves template groups with the same snapshot
  as the instances. Instance-backed nodes use the typed description's identity. Text-backed
  nodes use the caption and the identities of their in-scope parent groups.
  A template over a loaded class may instead declare **The group record is the card**.
  Each group is then its record's card: it has the record's class and identifier, has no
  separate description, and links to the group, including **Member of** links, open that
  card. The card shows the group's members at the template's Members field, labelled
  Members, read from the same group membership. The saved group graph still identifies each
  group within its template. Painting's Movements groups are Movement cards whose Members
  are their painters. The choice is refused for groups from saved reference values, a
  Wikipedia source, a description field or a direct acquisition. The saved graph
  stores Build's direct members and child links. Load resolves these links onto the loaded instances,
  replays the group edits in the curation sidecar, and derives parents and the configured descendant
  membership. A template that reads parent links instead derives its outline on Load from the
  loaded cards' parent field, leaving out any parent link the template sets aside for review. Accept saves reviewed member links and any new instances in curation, then updates
  the open group.
  A member class can declare a reverse **Member
  of** field for that template. Its links are derived from the same group members and open the
  corresponding group. In the group browser, the selected group's heading links to its ordinary
  description card. Text descriptions appear directly in the heading. The Members view shows
  the group's retained evidence for its membership beside the member list.
  A group with zero known members remains in the domain. A consumer that needs members, such
  as a quiz, may filter empty groups for that operation without changing the saved domain.
  Finding no members is not a reason to remove the group or invent a member.
- **Ask in prose.** Decisions come as a recommendation plus the trade-off, not a multiple-choice
  menu.
- **Confirm cancellation.** A user-facing Cancel action on running work defaults to keeping the
  process alive and stops it only after an explicit confirmation.
- **Guard application close.** Closing a workbench defaults to keeping it open when a process is
  running or configuration/generated results are unsaved. Cancelling work, saving, or discarding
  must be an explicit choice that names what will be lost.
- **Own dialogs consistently.** A decision/review dialog is document-modal to the workbench that
  opened it, is raised when opened, and blocks that workbench's mutating actions until it closes;
  unrelated applications remain usable. Inspection-only windows may be modeless. The saved
  Membership review browser stays open beside Show instances. Its member picker is modal,
  and decisions are checked against the open project and its saved files before writing.
  Both use the shared `Dialogs` lifecycle rather than choosing modality and focus locally.
  Show error details as selectable, copyable text using `Dialogs.showMessage`.
- **One user action completes one user intent.** Implement every command as the simplest complete
  user-visible operation named by its control. Pressing Accept/Stage in a review validates,
  updates the live domain, refreshes the existing result view and saves the accepted curation in
  that same action. Internal phases, record counts, transaction boundaries, retry buffers and
  implementation decisions stay internal: expose another control, state or message only when the
  user must make a genuinely new decision or take action after an error. Report the resulting
  domain change, never bookkeeping that tells the user nothing new.
- **Discuss and agree before adding anything.** Every addition to code, design or configuration
  requires the user's explicit agreement to that specific addition before implementation. This
  includes fields, stored data, source qualifiers, defaults and naming, even when the addition
  seems small or useful. Approval of a feature covers only its agreed scope. For example, an
  agreement to link countries to their currencies leaves start and end dates as a separate
  decision, even if those dates would appear only in source evidence. Before editing, state the
  agreed behavior in one sentence. If the proposed edit would change anything else the user
  sees, configures, or saves, pause and explain that specific change and its effect. Wait for
  the user's explicit agreement before editing the affected part.
- **Agree what is tested before running tests.** Run tests only against work that matches
  the agreement. Do not start long test runs on changes the user has not agreed to.
- **Name an open thread before switching.** If a new direction arrives while another is
  unfinished, say what is open and ask: finish, park, or run in parallel.
- **File a GitHub issue for every non-trivial agreement** — a design decision, a deferred
  feature, a bug found but not fixed:
  `gh issue create --repo ggyepesi/quiz --title … --label …` (labels in use: `bug`,
  `enhancement`, `question`, `modelbuilder`, `webclient`). For work resolved in the same
  session, file it and close it with how it was fixed, so there is an audit trail.
