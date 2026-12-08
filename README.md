# quiz

A workbench for building typed knowledge domains from Wikidata and playing quizzes
with them on the desktop or web.

You build a domain model against Wikidata in a Swing workbench, generate a snapshot of
real instances from it, curate that snapshot, and serve it. Each of the domains below is
configuration — a saved model plus the snapshot it produced — rather than an extractor
written for it. (Older hand-built domains still live in the tree, and are being migrated
onto the same snapshot format.)

## Try the demo

On a graphical desktop with Java 21 and Maven, run the launcher from the checkout root.

1. Run `./scripts/demo.sh workbench`. Open **Periodic Table** and click **Show instances**
   to browse 118 elements and 11 element families.
2. Run `./scripts/demo.sh quiz`. Select **Periodic Table**, load the domain, and choose
   **Element** and **ABCD**. Set **Query fields** to **symbol** and **Answer fields** to
   **Display name**, then click **Create quiz**.

The launcher installs the saved snapshots in `.quiz-demo`. Once Maven has downloaded
the dependencies, add `-o` to either command to run offline. Both desktop apps read the
local snapshot directly. The Java web server is needed while using the browser client.
See the [Periodic Table source and licence credits](demo/periodictable-credits.md).

For **Cats**, open its saved instances in Unified Workbench and select **Felidae**
in the taxon outline. Click **Focus on group** to browse the family branch. In
QuizApp, load **Cats**, choose **MammalSpecies** and **ABCD**, and use
**scientificName** for the question and **Display name** for the answer.
The offline copy contains 46 species and omits the remote photographs and range
maps. See the [Cats source and licence credits](demo/cats-credits.md).

The separate **Mammals** project also includes a Canidae population selected
from the [Mammal Diversity Database v2.5](https://doi.org/10.5281/zenodo.21654811).
Its Wikidata records were matched by
[ASM Mammal Diversity Database ID](https://www.wikidata.org/wiki/Property:P12560),
species rank and a parent-taxon path to [Canidae](https://www.wikidata.org/wiki/Q25324).

For **Egyptian Gods**, open **Show instances** in Unified Workbench and find
**Anubis** to see its `symbol` and **Sources**. In the **DeityGroup** outline,
select **Ennead** or **Ogdoad**, open **Show group fields**, and expand
**Membership evidence**. Ennead links to the saved Wikipedia revision and
Ogdoad links to Wikidata claims. In QuizApp, choose **EgyptianDeity** and **ABCD**,
using **symbol** as the question and **Display name** as the answer.
See the [Egyptian Gods source and licence credits](demo/egyptiangods-credits.md).

Run `./scripts/demo.sh verify -o` on a graphical desktop with the dependencies cached
to check browsing and quiz generation from a fresh demo workspace. If you have an older
demo workspace, set `QUIZ_DEMO_DIR` to a new directory for both launch commands.

The [First Eight Elements walkthrough](docs/first-eight-elements-demo.html) covers live
Build. The [first release demo plan](https://github.com/ggyepesi/quiz/issues/605)
tracks the release checklist and image credits.

## The idea

Wikidata is a graph of statements, not of records. Most of what a domain needs — *"who
won which Nobel prize, in which year, for what"* — is a statement plus its qualifiers,
and has no item of its own. So the model is built from four kinds of class:

- **Source** — an entity with its own identity: a person, a star, an element.
- **Statement** — a reified statement and its qualifiers, identified by a natural key you
  declare. One Oscar nomination, one Nobel award.
- **Owned** — a component produced per owning instance, identified by its owner and the
  site that made it. A structured name belongs to its person.
- **Aggregate** — the group that records fall into, built offline from records already
  materialized. Nobel's 634 prizes exist only as the categories and years its 716 awards
  share.

Two more constructs carry the parts a graph does not hand you directly: a **vocabulary**
bounds a value domain to a named set of entities, and a **curated frontier** grows a
population one explicit decision at a time — the machine proposes what a relation
reaches, and the modeller decides whether it belongs. An automatic traversal grows into
regions the domain does not want; a fixed depth cannot express *"not that
neighbourhood"*.

Identity, provenance and coverage are first-class throughout. Every value knows which
source produced it, an acquisition records which entities it covered — including the ones
the source had no answer for, so they are not asked again — and a snapshot is
reproducible from the model that made it.

## Modules

- **`app/`** — everything domain-specific: the Wikidata extraction and generation
  pipeline, the transform layer, the Swing workbenches, curation and the quiz code.
- **`objectview/`** — a **git submodule**
  ([ggyepesi/objectview](https://github.com/ggyepesi/objectview)): the generic
  object-rendering library. `Viewable`, cards, search, virtualization, media. It knows
  nothing about Wikidata and must stay that way.
- **`web/`** — the client: SvelteKit + Vite.
- **`docs/`** — guides, worked examples, and design notes.

## Building

Java 21 and Maven. To try the current workbench development branch, clone with its
ObjectView submodule and build through the reactor.

<!-- Remove the branch option when the release is available on the default branch. -->

```bash
git clone --branch quizable-web-ui --recurse-submodules https://github.com/ggyepesi/quiz.git
cd quiz
mvn -pl app -am test            # app + objectview suites
```

`mvn -pl app` on its own resolves objectview from your installed `~/.m2` jar, which can be
weeks stale — you get "cannot find symbol" errors in `app` that look like app bugs but are
a stale dependency.

## Running

For development, run these entry points from your IDE against the `app` module.

For day-to-day domain work, start with `domain.workbench.unified.app.UnifiedWorkbenchApp`.
Open a **Domain** or **Model**, or choose **New project…**. Configure it in the **Project**
tree, then use **Build → Project → Build project**. Discovery, datasource review,
transformations and the instance viewer use the same open project.
Use **Manage projects…** in the project picker to rename or delete a saved project.
See the [Unified Workbench guide](docs/configuration-plan-tree.html#unified-workbench-ownership).

| | |
|---|---|
| `domain.workbench.modelbuilder.app.ModelBuilderApp` | generated Java inspection and standalone model editing |
| `domain.datasource.app.DataSourceApp` | load identities and field values from configured external sources, then review and apply them |
| `domain.transform.app.TransformApp` | relation analysis, manual field curation, and conversion of older built-in domains |
| `domain.datasource.discovery.app.DiscoveryApp` | bounded source discovery over one instance selection, with explicit promotion of reusable findings into ModelBuilder configuration |
| `quiz.app.QuizApp` | choose a built domain and start a desktop quiz |
| `quiz.web.cli.ViewableServerMain` | the API for the web client — port 7070, first argument overrides |

The client is a separate process:

```bash
cd web && npm install && npm run dev
```

See [docs/serving-the-web-app.md](docs/serving-the-web-app.md) for the order to start
things in, and for running it over a LAN or a tunnel.

### Local Sports Teams artwork

After saving Sports Teams, you can fill missing logos from the old Major League SVGs
for local use. Run `domain.curation.cli.LocalMediaFallbackMain` from the checkout root
with these arguments:

```text
data/wikidata/sportsteams/sportsteams.snapshot.json SportTeam logo
data/wikidata/sportsteams/legacy-logos.tsv app/src/main/resources/flag/logos/svg
```

Reopen Sports Teams to see the result. The command matches by Wikidata QID and writes a
local `.autofix.json` beside the snapshot. It leaves existing logos in place. The file
contains absolute paths, so rerun the command if you move the artwork. Removing this
sidecar disables the fallback. The public demo launcher leaves out local overlays,
and the Maven application build excludes the legacy SVGs. Any public Sports Teams
snapshot needs its own review of image reuse rights and credits.

When a quiz hides image text, the desktop and web use an available reviewed PNG from
`data/masks/reviewed/` keyed to the instance and source image URL. Domain browsing shows
the original image.

## Reading further

The [documentation index](docs/index.html) links to the ModelBuilder and datasource guides,
step-by-step examples, instructions for serving the web app, and architecture references.

## Status

Working software under active development, not a released product. The domains above are
generated from their saved models; which of them the web client sees is a separate
dataset registry, and the first release is still being finished. Interfaces change without
deprecation cycles.

## Licence

The software is licensed under [Apache-2.0](LICENSE). Wikidata’s structured data is [CC0](https://www.wikidata.org/wiki/Wikidata:Licensing).
Wikipedia material and Wikimedia Commons files have their own terms. Demo packaging needs
source and licence information for the media and text it includes. [Commons reuse guide](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia/en)

The shared request clients identify the project by its repository URL by default. Operators
can supply a public contact URL or address by setting the JVM option `-Dobjectview.http.contact=…`.
[Wikimedia User-Agent Policy](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy/en)
