# Configuration Tree and Detail Editors

## Status

Agreed direction, reconciled with issue #557 on 2026-11-24. Issue #557 is the umbrella and
milestone tracker; this document is the repository design for its configuration projection and
neutral tree-and-detail shell. It supersedes the earlier proposal to add datasource-binding
children to ModelBuilder's main class tree.

The first unified-workbench slice (#560) includes this configuration refactor. ModelBuilderApp
remains runnable as the comparison baseline while both hosts use the same model-layer projection
and editor implementation. Executable operations and their results remain the separate
action/result tree of #558.

Milestones 1 through 9 are implemented. `ConfigurationReferenceInventory` is the typed model-layer
inventory: validation, `ClassDependencies`, class/selection rename discovery and datasource recipe
references consume it. Datasource operations declare references hidden inside their own recipe
grammar, and prepared input requirements are resolved to model sites such as an article
correspondence. `TreeAndDetailPanel` is the neutral shell, and the existing action/result navigator
uses it. Selecting a field opens its definition and primary source together. The Field settings
outline navigates production, fallback, category, candidate evidence, references and Refine, with
one set of editor controls and one field-level Apply. Provider operations supply relation-route
steps and Wikipedia table-row structure. The graph editor uses the same configuration-tree
presentation for its start, ordered path nodes, incoming and alternative edges, admission/output
references, evidence, identity and display name; its existing graph draft and single Apply remain
the only authoring path.

Source, Statement, Owned and Aggregate classes use the same local tree and existing
class editors. A class's population node reads the same membership decision generation uses (a
declared non-Wikidata population first, then `MembershipPattern`), so a subclass condition, seeds
or being referenced never appear as an empty slot. Optional sections with nothing set are `+ Add …`
lines. Unlike the graph tree, which projects the unapplied graph, a class tree shows the last
applied class: an edited triple or option reaches its caption on Apply. Selecting a class reveals
its declared fields in the project tree and opens its production settings. Its name, alias,
base class and group members field are shared class properties. The group members field is
shown when applicable and selects the collection that supplies group members. Identity and
display name have separate sections. Class references use the shared Uses and Used by
branches, including links to the exact graph node that produces a class. Transformation steps
are visible on their output class and remain editable in TransformApp.

Related: [ModelBuilder Constructs](modelbuilder-constructs.md),
[Effective Class Explanation and Uniform Sampling](effective-class-explanation-and-sampling.md),
[Discovery Workbench](discovery-workbench.md),
[Parameterized Generation Pipeline](parameterized-generation-pipeline.md).

## Problem

ModelBuilder's construct tree identifies projects, classes, fields, selections and other stored
constructs. The editor for one selected construct then presents one large conditional form. For
example, `FieldSourcePanel` combines the field definition, production kind, source, property and
qualifier filters, Wikipedia fallback, candidate evidence, ownership, relation routes and refine
settings. Most rows are irrelevant or disabled for any one field. `GraphConstraintsPanel` and the
class editors have the same problem.

A field may also have several independently meaningful stored bindings. `DeityGroupDescription.members` is
the forcing case: primary values come from Wikidata relation routes, while Wikipedia table and
infobox recipes propose candidate evidence. A rendered-infobox link recipe can explicitly opt
into **Add exact links during Build; review conflicts**. Build reads the configured row, reusing
retained evidence, and adds only uniquely resolved, compatible links to the loaded collection
before publication or Save. An absent row or an unloaded target adds nothing; a failed request
makes Build incomplete. A field decision or multiple compatible targets can require review:
unattended Build stops without replacing the last complete snapshot. Review-only remains the
default for existing recipes.

For a reference list bounded by a published population, **Add missing links to published
cards from retained rows** uses the saved infobox during Generate or Enrich. It applies to
direct instances of the field's declaring class. Existing links stay in the list. Article
titles resolve to Wikidata IDs in batches, unmatched links are listed for review with the
source revision, and the published target count stays the same.

**Replace from row for owner QID** optionally makes that same row authoritative for one
owner. Build replaces only that owner's list with the row's distinct links to already-loaded
compatible instances. A missing row, unresolvable or ambiguous link, or a competing saved
curation decision stops Build before it saves. Other owners keep the add-only behavior.

A flat form does not show at a glance what is stored,
what is still available, what the construct needs, or what uses it.

The unified workbench makes this more urgent. Every component sees one live project, so it needs
one answer to “what is configured here?” rather than another component-specific walk of the model.

## Two trees with different meanings

Configuration and execution use one neutral tree-and-detail shell but different typed projections:

- **Configuration tree (#557):** stored configuration, available slots, references and inventory
  summaries. Selecting a node only reveals configuration or an explicit add choice.
- **Action/result tree (#558):** context or datasource, explicit action, and views of the action's
  latest result. Only the action's verb-labelled button starts work.

Configuration nodes never become workflow actions, and workflow nodes never become stored model
constructs or `ViewableGroup`s. The shared shell owns tree selection, expansion, stable identity,
detail placement and navigation only. It does not inspect the model, execute work or interpret
results.

## Placement

The **Classes** outline lists every locally declared class at the same level. Each class
contains its declared fields. Its row and class settings name the declared **Superclass**.
**Uses** lists imported models and their read-only classes. Vocabularies, populations and text
sources keep their own branches. Selecting **Classes** opens project settings. The
**Class settings** and **Field settings** outlines show the selected declaration's sections.
The project tree supplies the declaration name, so the settings outline begins at the sections.

```text
Project tree | Class or Field settings | selected settings editor
Discovery | Build | Datasource | Transform (Unified Workbench)
```

Configuration sections do not become grandchildren of every field in the main tree; doing so
would swamp project navigation with fields × slots × steps. The local tree is rebuilt from the
current construct draft and uses the same projection in ModelBuilderApp and the unified workbench.
Membership discovery is in **Discovery** in the Unified Workbench and Explorer tools in
ModelBuilder. Selecting a discovery action exposes its controls. A run starts from its button.

## Configuration node contract

Every projected node has a stable identity, one of four explicit kinds, a caption, and a detail
target. Its kind controls appearance and allowed interaction.

1. **Stored configuration** — a construct or section backed by the selected construct draft.
   Selecting it opens its editor.
2. **Available slot** — a visible `+ Add …` line for an allowed but unconfigured slot. Selecting it
   reveals compatible choices and changes nothing until the user explicitly adds one.
3. **Reference** — a read-only `Uses` or `Used by` link to another configured site. Selecting it
   only names the target; its detail's **Open …** command (or Enter, or a double click) navigates
   there. Arrowing through the tree must never leave the construct being edited.
4. **Inventory summary** — a read-only count or status, such as curation decisions or last-run
   artifacts. Selecting it opens the existing inventory; decisions and run results do not become
   configuration.

Blank configuration is absent, not an empty form. Allowed blank slots remain discoverable through
their `+ Add …` nodes.

### Field example

```text
Field settings for birthDate
├ Produced by: datasource value  opens the field definition together with its source
│  ├ Primary: Wikidata › statement value (P569)
│  │  └ Filter: qualifier P… is one of …
│  ├ Fallback: + Add …
│  └ + Add category relation
├ Candidate evidence
│  └ Wikipedia table rows — Assessors of Maat
│     ├ Section / table / display column
│     └ Field mapping
├ Uses
│  └ EgyptianDeity article correspondence
├ Used by
│  └ canonical identity key …
└ Refine                         required · expectation · numeric filter
```

Relation routes, union paths and candidate-evidence recipes are nested stored configuration, not
encoded into one long caption or hidden behind a combo box.

### Advanced Field Source settings

Unified Workbench pilots one **Advanced settings** branch under **Produced by**. The ordinary
source controls remain in **Primary**. The provider declares optional settings in its parameter
descriptors and carries their captions and effective defaults through its configuration elements.
For Wikimedia Pageviews, the collapsed caption names **Complete months** and shows a value when
it differs from the default of 12. The Advanced detail edits the same recipe as Primary. The
existing acquisition plan reads the applied recipe.

Configured relation routes and production-site overrides remain named nodes. The Advanced branch
lists the available production sites for a new override and says how many are available.
Disclosure keeps the current field draft.
Selecting another production site uses **Apply / Discard / Stay**. Apply keeps its existing
validation feedback on the owning field. Exact-setting problem links require typed validation targets.

### Graph example

```text
Position replacement expansion
├ Start                          class or population
├ Path
│  ├ Node 1                      incoming edge · alternatives · admission · use as
│  └ Node 2                      …
├ Output                         class · additive/narrowing · repeat
├ Evidence
├ Identity
└ Display name
```

The graph tree edits one draft. Synchronizing that draft and its selection with
`GraphConfigurationDiagram` is follow-up work. Run, Clear draft and Apply are explicit commands.

## One draft and one Apply

One selected construct owns one draft, shared by all of its local configuration nodes. Switching
between Produced by, a fallback source and Refine does not apply partial edits to the project. Apply
commits the complete construct draft and rebuilds its projection from the model.

There are no per-node drafts. A half-edited route step or evidence recipe never reaches execution,
validation or another component. Inspecting sections of the current editor preserves its controls.

In the unified workbench a field's draft is resolved explicitly (#535). One method reads the
field controls onto a copy of the model. The editor compares the authored configuration even when
the model has validation errors. Apply checks the proposed change before writing it to the working
model. Invalid input stays in the editor for correction. Inspecting sections, expanding or
scrolling preserves the draft, and restoring an edited value leaves the field clean.

- **Leaving a dirty field** (another construct in the navigator, a reference's Open, or another
  production site of the same field) asks **Apply / Discard / Stay** for the whole field draft,
  shared definition included. Stay is the default and keeps the selection and the draft; Apply runs
  the field's Apply and its validation, and a refused Apply stays with the reason shown; Discard
  reloads the whole field from the working model.
- **Leaving a transformation with a draft** asks the same question. Moving between its filter steps
  keeps the draft. Previewing the population resolves the draft before reading the applied recipe.
- **Leaving a class or graph with a draft** asks the same question. The shared class editors keep
  their settings in the draft until Apply. Moving between graph path nodes keeps valid edits in
  the graph draft. If a node edit cannot be read, the editor keeps that node selected so the
  user can correct it. Applying a changed graph requires a new run before its results can be used.
- **Save** is enabled while the workbench is idle. With a draft it offers **Apply and save**, **Discard
  draft and save applied changes**, or **Stay**; the shared file confirmation comes first, so
  cancelling it keeps the draft. A failed write keeps the applied changes in memory.
- **Close** is one decision: with a draft **Apply, save and close / Discard changes and close /
  Stay**; with only applied changes **Save and close / Discard changes and close / Stay**. Stay is
  the default; a refused Apply or a failed save keeps the workbench open.

ModelBuilderApp keeps its existing editor workflow. The unified workbench's other components
read the last applied project configuration.

## One model-layer configuration inventory

The tree is a projection of one model-layer inventory. Editors do not independently walk legacy
mappings, source bindings, owned overrides or dependency strings. The same inventory supplies:

- the configuration tree;
- validation;
- dependency navigation;
- rename discovery and centralized rewrites;
- execution planning where the fact is executable.

### Typed configuration sites and references

A configuration site is identified by stable declaration identity plus its field/path and optional
production context. A typed reference identifies both source and target sites and its relation kind.
It covers at least:

- companion subject and match fields;
- qualifier-of references;
- inverse and union sources;
- relation-route terminals;
- population bounds and selections;
- table-row targets and mapped fields;
- resolved datasource-operation inputs.

`ClassDependencies` remains the class-to-class existence/reference graph. The typed inventory
projects its class-level edges there while retaining field-level `Uses` / `Used by` navigation.
Intra-class field references do not become fake class-cycle edges. Rename propagation uses typed
writable sites or one centralized rewrite operation; a display-only string is insufficient.

`DatasourceOperation.inputReferences()` describes source-native inputs. Preparing a configured
operation resolves those schemas into provider-neutral `SourceInputRequirement`s; the model-layer
inventory maps the requirements to concrete model sites, such as a class's article correspondence,
before they appear under `Uses`. The UI never guesses that mapping.

## Datasource binding-site inventory

The earlier datasource-binding design remains a required part of the model inventory. A field's
binding sites include:

- direct `sourceBindings()` in stored order; and
- every `OwnedFieldSource.sourceBindings()` configured at its owned-component production sites,
  in stored production-site and binding order.

Each item carries:

- the field editor that owns the configuration;
- the exact binding target and slot;
- the provider operation and stored recipe;
- for contextual owned fields, the owner-class declaration id and owner-field path.

A singular binding's stable key uses the target class declaration id, field path and slot.
Candidate evidence additionally uses its authored position because the model stores no hidden
recipe identity. Contextual sites include the owning production site's declaration id and path so
equal slots at two sites cannot collide and class renames do not orphan them.

Provider and operation captions, parameter labels, compatible choices and recipe summaries come
from `DatasourceRegistry`, `DatasourceOperation` and `ParameterDescriptor`. The projection never
switches on provider or operation IDs and never decodes a route recipe itself. An incomplete stored
recipe still has a stored-configuration node and its validation problem.

Apply must synchronize legacy-backed mappings with `FieldSourceBindings` immediately. Save is not
the moment at which the tree, validator and `ModelSourceExecutionPlan.compileStored` first agree.
The inventory does not compensate by mutating the model while rendering.

## Registry coverage and retiring the parallel source walk

The local tree eventually replaces the `FieldSourceType` combo and its parallel interpretation,
but only after coverage is explicit:

- every source type persisted by a checked-in model or supported by generation maps to exactly one
  registered provider operation;
- generic sources enter through registry-backed `DATASOURCE`, not new enum branches;
- unused placeholders are removed or explicitly refused;
- `MANUAL` means no datasource binding;
- category evidence and other candidate-evidence sites remain distinct from the primary source.

Saved models retain their current stored source type until a separately approved migration.

The retained legacy choices are classified at the migration boundary, not in the editor:

| Classification | `FieldSourceType` values | Meaning |
|---|---|---|
| Fixed registered operation | `SPARQL`, `DBPEDIA`, `WIKIPEDIA_INFOBOX`, the three Wikipedia article-text projections, and the three Wikidata computed counts | The type maps to exactly one registered `FIELD_VALUE` operation. |
| Binding-selected registry operation | `DATASOURCE` | The configured binding itself names the registered operation; new providers use this path. |
| No datasource | `MANUAL` | No source binding and no generated acquisition. Values come from explicit curation. |

The unused placeholders `WIKIDATA_API`, `BACKLINKS`, `WIKIPEDIA_CATEGORY`, `WIKIPROJECT` and
`COMMONS` were never persisted and had no distinct generation operation, so they were removed.
Wikipedia category evidence remains its existing separate binding site; Commons remains a discovery
source until a concrete field operation is configured through the registry.

## Unified-workbench ownership

Unified Workbench uses ModelBuilder's **Domain** and **Model** pickers and **New project**
form. A new project begins in memory with one root class. An existing project can be opened as
soon as its configuration is saved, including before its first Build.

Choose **Manage projects…** in the project picker to rename or delete a saved model or domain.
If the project is open, its usual close checks run first. Rename moves the project folder and renames every file named
after the project. Delete lists the files it will remove and asks for confirmation. A project
used by another project's imports or Build steps stays available until those references are updated.

The **Project** tree uses ModelBuilder's declaration commands. Add, rename, remove, copy and
import declarations there, and change a local class's kind in **Configuration**. These
commands resolve any open draft first. A field rename is available for scalar fields with
no configuration references and no saved curation entries, when no subclass already uses the
new name. Update dependants before removing a referenced field, and
rebuild to acquire values under a new field name. Text sources use **Apply text source**.
Vocabularies and hand-picked populations accept explicitly entered QIDs. Imported
declarations and populations published by a transformation are edited at their source.

The unified workbench owns one live project object (#560). Components edit only the declarations
they own on that object:

- model configuration edits source/class/field/graph declarations;
- transform edits transformations, groups and selections produced from them;
- datasource acquisition reviews and applies fetched values;
- discovery inspects bounded source structure and explicitly promotes reusable findings.

Every component can inspect the complete configuration projection. Ownership determines whether a
stored node's detail is editable, not whether the node exists. There are no private project copies
and no reconciliation step.

For a model-backed project, **Configuration…** in TransformApp and DataSourceApp opens the
ModelBuilder construct navigator and the same local class, field and graph trees over that
session's working model. **Uses** and **Used by** open the same referenced declarations. Inspection
uses cached Wikidata labels. Of the standalone apps, ModelBuilder edits source fields, class and
graph settings, and the project build list. DataSourceApp runs configured acquisitions and reviews values through its
action/result navigator. TransformApp edits local groups in the group view and can add or remove
members of a local hand-picked population in Configuration. Imported selections and populations
produced by a transformation are read-only there.

In Unified Workbench, **Transform → Classes** shows the field statistics and cards for the
selected class. Choose a field and use **Present** or **Missing** to inspect matching instances.
**Transform → Groups** uses the same class and field selection for the group outline and
the facet, filter, relation-closure, type-spec, manual group and removal commands. Choose a group
to narrow the class view, or select **Use all instances** there to restore the full class.
Group edits appear immediately, and Save writes them in the project snapshot. A Build keeps the
saved local groups and rebinds their members to the new instances. Model-configured groups are
derived from their declarations.

A group class may declare **generated groups**, which Build fills from configured member populations. To edit
one, select its group class: its settings list the class's **Generated groups**, and the selected
group's name, member class and member choice (all, a Wikidata statement, or selected items) are
edited below the list. Each group keeps a stored identity, so renaming it keeps the same group.
The Build plan automatically places **Fill generated groups** before **Save project**.
The step fills the group's members field. Only a Wikidata statement match sends requests.
For each named group, this rule supplies membership. Existing membership policies still
apply to other groups.

Select a field under **Classes** and click **Edit field…** to correct text, numbers or booleans
on loaded instances. You can also select a field in the **Project** tree and open **Curate field**
under **Transform → Classes**. Select a class and open **Transform → Wikidata
identities** to look up an instance directly or search and review matches for selected cards.
**Save model/domain** writes the corrections and approved links to the project's curation file.
Reopening or building the project reapplies that curation to the loaded instances.

**Transform → Merge duplicate instances** opens the shared merge editor. Select two
instances of the same class, choose the primary, then review and confirm the field values.
The merge takes effect immediately on the loaded instances and, like the other curation edits,
**Save model/domain** writes it to the project's curation file.

To inspect a relation-closure group, select one member in **Transform → Groups** and choose
**Show path to selected instance…**. The inspector shows the shortest retained path from
a seed, the connecting instances, and their timeline when dates are available.
**Open saved query log…** opens the shared Run Inspector in the project's directory. It
opens both structured run artifacts and plain-text logs.

The transformed class's population branch names the input class and shows the ordered filter
steps. TransformApp and the unified workbench can add, edit, remove and reorder the steps, then **Apply transformation**
to update the open model. **Save model/domain** persists the applied recipe and **Build project**
in ModelBuilder executes it to update the produced instances and publication. Inspecting another
filter in the same editor keeps the draft and starts no build or acquisition. ModelBuilder and
DataSourceApp show the same steps read-only.

During the first slice, ModelBuilderApp remains a baseline host of the same configuration component.
Separate entry points remain until #560 decides whether they become thin single-component launchers
or are retired. The cross-process save guard (#244, fixed) remains necessary while more than one process
can open the same project.

## Delivery order

Follow #557 as checked milestones:

1. Reconcile this design with the four node kinds and neutral shell contract. **Done.**
2. Add the typed configuration-reference inventory and projections; force validation, dependency
   navigation and rename discovery to read the same facts. **Done.**
3. Classify legacy `FieldSourceType` coverage against the datasource registry. **Done.**
4. Add the neutral tree-and-detail shell with a checked-in rendered artifact. **Done.**
5. Convert the field editor, covering a datasource field, relation-route field and table-row
   evidence field. **Done.**
6. Convert the graph editor. **Done.**
7. Convert the class editors. **Done.**
8. Complete the separate-process save guard before a second application exposes the complete tree.
   **Done** for model-backed projects. See [concurrent saves](datasource-app.md#concurrent-saves).
9. Let Transform and Datasource views adopt the same projection with ownership-based editability.
   **Done.**

The first unified-workbench slice is available in `domain.workbench.unified.app.UnifiedWorkbenchApp`.
Open a model or domain, select a field, and use the same field editor as ModelBuilder. **Apply field source** updates the working model and the **Field acquisition
plan** in the same window. The preview reads the plan compiler used by Generate and Enrich.
Selecting a field or reading its plan sends no datasource requests.
Leaving, saving or closing over unapplied edits asks first, as described under
[One draft and one Apply](#one-draft-and-one-apply).

The Unified Workbench keeps four action tabs below the shared configuration. **Discovery** uses
the same source exploration actions as DataSourceApp; **Datasource instance selection** supplies
their bounded selection. **Datasource** shows the configured acquisition plan, field loading
and evidence recipes. **Build** holds project builds, loading saved instances and graph runs and
review. Each uses the shared action/result navigator, and a result stays under its action
without switching the reader's active tab. Opening a source, an action, or a result does not
run a request. **Datasource** initially shows the selected field's acquisition plan. The
selected-field branch is provider-neutral: the plan and each evidence recipe name the actual
sources. The configuration and action areas start at about equal height; drag the divider or
use its arrows to give an action more room. In **Discovery**, **Datasource**, and **Build**,
**⇱ To window** moves the detail area to its own window. In **Transform**, it moves the whole
action and result navigator, so you can switch between filter groups, population preview,
and results in the detached window. **Back to panel** or closing the window returns the same
view with its selection, scroll position and results. The window closes with the project,
and its size is remembered for the session only.

In the **Enrich** plan, **Whole domain** is the default. Choose **Selected fields** and check
any number of configured fields to limit the run. The list shows each field’s class and what it
reads. The run uses those prepared field sources, including production-site overrides, over the
loaded instances. The plan names the sources and any relationship maps and backlinks
that the selected scope will refresh.

The **Remap** plan names configured backlinks and lists steps that require a
pre-reification pool when it is unavailable. Both **Remap** and **Enrich** show added
and removed instances and before-and-after values for changed fields.
**Accept** applies the whole staged result. Use **Save domain** to persist it.

Under **Datasource → Selected field → Configured field evidence**, each applied recipe for the selected field
appears as its own action. Selecting a recipe opens its instance cards. Its **Find** button
confirms the scope and runs the existing evidence review used by DataSourceApp. Applied recipes
appear immediately. If resolving an unapplied edit
changes the recipe list, the search continues when its recipe is still configured on the
unchanged field; otherwise it asks to select the recipe again. Accepting a proposal updates the loaded instances and writes
`.curation.json` through the shared review.

Fields configured with **Text from a selected section** are filled during Generate or Enrich.
The **Choose…** picker browses headings from articles already
retained for the field's owners and accepts manually entered paths. Generate and Enrich use
the first matching section from the retained revision when available. They fetch a temporary
copy if the article has yet to be read. The snapshot keeps the selected text and the article link.
**Save model** or **Save domain** writes the applied configuration to `.model.json` through the
shared save guard. Reopening shows the saved recipe and the accepted values with their provenance.

For a generated source class, **Population → Restrict population to a hierarchy** checks the
generated candidates before saving. Choose the ancestor QIDs and the fields that lead from a
hierarchy node to its parents. If the candidates are separate from the hierarchy, list their
entry fields in order. A later field is used only when the earlier field was read successfully
and had no values. Any value from the chosen field can qualify. An unread relationship leaves
the scope incomplete and stops Build before Save.

Open **Historical Positions — Spain** and select **Position → Population** for an example.
The source finds positions. The scope starts from each position's jurisdiction, or country
when there is no jurisdiction. It follows **located in** and **part of** to the configured
historical states. Those states are also the limit nodes, with a depth of two parent links.
Build for this pilot saves its own instances.

**Trees → Tree → Population** uses the same restriction. Tree candidates enter directly
on the taxon hierarchy. The scope follows **parent taxon** up to vascular plants, keeps
species and candidates within two links below a species, and loads their selected ancestors
as **Taxon** instances. These actions run within **Generate project**. The Wikidata and
Wikipedia sources for Tree candidates use their existing configuration.

To create a transformed class from a loaded project, choose the input class and field under
**Transform → Classes**. In **Transform → Groups**, set the condition and use **Add filter group**
to see the matching instances. Select that filter group, enter the output class name, and use
**Create transformed class**. The open configuration gains the class, its ordered filter
recipe and its named population publication immediately, without writing files or
reclassifying the loaded instances. The group is temporary; the recipe is what you save.
In the shared Build editor, place **Run transformation** and **Publish population** after
their input steps and before **Save project**. Keep **Generate project** upstream so the
build can refresh a snapshot produced under an older model. Creating the class does not
add or reorder build steps.

For a transformed class, select **Population: transformation** to edit its ordered filters. Then
choose **Transform → Preview population**. The explicit preview checks
the loaded input instances with the same membership and filter evaluator as **Build project**, and
shows the matching instance cards and the count examined. Preview makes no datasource requests and
writes no files. **Save model** or **Save domain** writes the applied recipe to `.model.json`.
In the project overview, the **Build** list is the same ordered editor as in ModelBuilder.
**Build → Project → Build project → Edit build steps** opens that overview. Add, remove and move actions
update the working model. **Generate project**, **Apply graph decisions** and **Run transformation**
can be added again after upstream steps change their inputs. Each occurrence has its own declaration
ID. The other operations are offered once per target, and **Save project** is offered once.
**Save model/domain** writes the order to `.model.json`.

Under **Build → Project → Build project**, **Plan build** shows the saved **Steps**, including when
Build stops. **Files it may read or write** lists the report path. Open **Configuration graph** to inspect classes, their fields and
datasource connections. [Graph controls and examples](configuration-contribution-graph.md).
Save configuration changes before building. **Execute** uses the same
build, progress view and report as ModelBuilder. A completed build reloads its saved model and
snapshot into the open workbench before publishing **Instances**, **Steps** and **Files written**
in the action tree. The results are for inspection.

In **Build → Project → Saved instances**, **Load instances** reads the saved project
snapshot and opens the shared
instances viewer in a separate window. It does not put the instances in the action pane.
A completed build refreshes that same viewer without opening it, as ModelBuilder does; its
**Instances** result offers **Show instances** rather than a second copy of the cards. The
window belongs to the project's workbench window and closes with it. **Show instances**
raises the existing viewer without resetting it. The window includes configured groups and
the saved graph annotations, partitioned as in ModelBuilder. Use **Review graph decisions**
to edit annotations.

The **Build** tab opens on **Build project**. In Unified Workbench, choose
**Build → Project → Run a single step** to generate or update instances without running the
saved build or saving the result. Choose the **Class** in **Run a single step** before
using **Generate class** or **Generate class to add**. ModelBuilder keeps its controls below
the class tree.
Both use `GenerationWorkflows` for **Generate class**, **Generate domain**, **Remap** and
**Enrich**, including their plans, execution settings and explicit **Accept** step. Both use
the run-backed `InstancesWindow` for ordinary instances, the toolbar and graph decisions.
With instances loaded, **Generate class to add** runs only the chosen class and shows the new
instances. **Add to loaded instances** preserves existing records and fills the configured
inverse links affected by the additions. Use **Save domain** to keep the result.
The host still settles drafts, starts the workflow and installs the accepted run. ModelBuilder's
separate Activity row is unchanged.

`ProjectLoad` reads and projects the saved snapshot to the execution run. Opening a project in
Unified Workbench also builds its curated inspection domain from that same read. Generate, Load,
Remap and Enrich keep their raw run for subsequent execution and Save; saved corrections, merges,
and accepted instances appear only in the inspection domain. That domain uses the same curation
application as the saved-domain catalog. Removing a sidecar entry therefore removes its effect
on the next load even if the project was saved in the meantime (#580).

Select a local graph class and open **Build → Project → Run graph** to run that graph on its own.
**Plan graph run** shows ModelBuilder's traversal diagram and scope. **Execute** uses that
plan's loaded class instances or configured population and the shared graph cache and query.
The result has the same candidate cards and manual decisions as ModelBuilder. **Keep
annotations** adds the reviewed result to the open project. **Save model/domain** writes the
named graph annotation file. A configured **Apply graph decisions** build step applies it
to the output population.

When a build stops for a graph decision in the open project, its **Graph decisions** result
offers to load the waiting graph's annotations for review. You can also select a local graph class and open
**Build → Project → Run graph → Review graph decisions** directly, without running the graph.
**Load graph annotations** reads the displayed
`.graph.snapshot.json` file. The review uses ModelBuilder's candidate cards and the
**All**, **Accepted**, **Review** and **Rejected** tabs. Accepting, rejecting or clearing a
manual decision updates the card while keeping it in its original tab.
**Save model** or **Save domain** writes the changed annotation files and names them in the
confirmation. The next **Build project** applies the saved decisions through its
**Apply graph decisions** step. The published instance snapshot stays in place until the
build reaches **Save project**.

## Forcing tests and checked artifacts

- **One projection:** every host receives the same node identities, kinds, captions and order for
  the same construct draft.
- **Inspection only:** selecting or expanding every node of every shipped model changes no model
  value and makes no request.
- **One inventory:** projected datasource nodes exactly equal the binding-site inventory, including
  contextual owned fields.
- **Both source roles visible:** `DeityGroupDescription.members` shows Wikidata primary routes and Wikipedia
  candidate evidence separately.
- **Allowed slots visible:** compatible unconfigured slots appear as `+ Add …` and do nothing on
  selection.
- **References agree:** validator, dependency navigation and rename discovery use the same typed
  references.
- **Apply before Save:** Apply makes the tree and execution plan report the same configuration
  without requiring Save.
- **Stable rename:** renaming a target or context class retains source nodes and selection.
- **Checked-in rendering:** `docs/tree-and-detail-layout.txt` records node kind, caption and nesting
  for the neutral configuration-shaped fixture and proves that the existing action/result navigator
  consumes the same shell. Milestone 5 extends the artifact with projected shipped constructs.
- **Host parity:** editing the forcing fields through ModelBuilderApp and the unified workbench
  produces the same serialized model.

## Non-goals

- Adding every configuration section beneath the main project/class tree.
- Treating configuration nodes as executable actions or action-result nodes as configuration.
- Starting discovery, preview, acquisition, generation or transformation by selecting a node.
- Persisting tree expansion, selection or status in `model.json`.
- Storing curation decisions or run results as configuration nodes.
- Reimplementing datasource compatibility or parameter interpretation in Swing.
- Building a graph workflow language or a second execution pipeline.
