# quiz

A workbench for building typed knowledge domains from Wikidata, Wikipedia and other
configured sources, and playing quizzes with them on the desktop or web.

In Unified Workbench, you configure a domain model, build and curate its instances,
and browse the resulting cards and groups. A saved domain pairs its model with the
snapshot produced from it. The desktop and web quiz players use those saved instances.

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
Build. The [first release demo plan](https://github.com/ggyepesi/quiz/issues/131)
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

Java 21 and Maven. Clone with the ObjectView submodule and build through the reactor.

```bash
git clone --recurse-submodules https://github.com/ggyepesi/quiz.git
cd quiz
mvn -pl app -am test            # app + objectview suites
```

`mvn -pl app` on its own resolves objectview from your installed `~/.m2` jar, which can be
weeks stale — you get "cannot find symbol" errors in `app` that look like app bugs but are
a stale dependency.

## Running

### Unified Workbench

Run `domain.workbench.unified.app.UnifiedWorkbenchApp` from the `app` module in your
IDE. Open a saved **Domain** or **Model**, or choose **New project…**. The tabs share
the open project.

| Tab | What you can do |
|---|---|
| **Configuration** | Edit classes, fields, populations, groups and datasource bindings. |
| **Discovery** | Inspect source data and review findings for use in the model. |
| **Build** | Build the project, generate a class, enrich selected fields, or open saved instances. To browse a saved domain, choose **Project → Saved instances → Show instances** here. |
| **Datasource** | Inspect the acquisition plan for the selected field. |
| **Transform** | Preview populations, inspect classes and groups, and curate values or identities. |

Use **Manage projects…** in the picker to rename or delete a saved project.
See the [Unified Workbench guide](docs/configuration-plan-tree.html#unified-workbench-ownership).

### Standalone tools

These entry points also run from the `app` module in an IDE.

| Entry point | Purpose |
|---|---|
| `domain.workbench.modelbuilder.app.ModelBuilderApp` | Edit a model and inspect generated Java. |
| `domain.datasource.app.DataSourceApp` | Review and apply acquisition from configured sources. |
| `domain.datasource.discovery.app.DiscoveryApp` | Explore external sources for a selected set of instances. |
| `domain.datasource.discovery.app.PublicationDiscoveryApp` | Search publications and review cited passages against loaded cards. |
| `domain.transform.app.TransformApp` | Analyze relationships and curate saved instances. |
| `domain.workbench.execution.app.RunInspectorApp` | Inspect saved query logs and pipeline steps. |
| `quiz.app.QuizApp` | Choose a saved domain, select question and answer fields, and play a desktop quiz. |

### Web app

In the browser, you can browse saved cards and groups, and configure, try, save and
play quizzes.
Its Java API entry point is `quiz.web.cli.ViewableServerMain`. The default port is
7070 and the first argument overrides it.

Run `./scripts/serve.sh` to start the API. Put the quiz editor password in the local
`quiz-editor-password.txt` file in the checkout root.
The client is a separate process:

```bash
cd web && npm install && npm run dev
```

See [docs/serving-the-web-app.md](docs/serving-the-web-app.md) for the order to start
things in, and for running it over a LAN or a tunnel.

## Reading further

The [documentation index](docs/index.html) links to the ModelBuilder and datasource guides,
step-by-step examples, instructions for serving the web app, and architecture references.

## Projects in this repository

Only the three demos ship with their instances. Every other project under `data/wikidata`
is configuration: its model, rule tree, curation and saved counts. You build it against
live Wikidata and Wikipedia yourself.

- **Demos:** Periodic Table, Cats and Egyptian Gods (saved snapshots in `demo/`).
- **Live Build walkthrough:** First Eight Elements.
- **Work in progress:** Countries, Languages, Geography, Mammals, Canidae, Taxonomy,
  Trees, Solar System, Constellations, Nobel Prizes, Oscar nominations, Movies,
  Mythology, Norse Mythology, Sports Teams, US Presidents, History and Historical
  Positions. Their models and results still change. Large ones such as History take
  a long time to build.
- **Shared models** imported by other projects: Person, Discovery, Astronomy,
  Mythology Core and Historical Positions Spain.

## Status

0.1.0 is the first public release. This is working software under active development,
and interfaces still change without deprecation cycles. The domains above are generated
from their saved models; which of them the web client sees is a separate dataset registry.

## Licence

The software is licensed under [Apache-2.0](LICENSE). Wikidata’s structured data is [CC0](https://www.wikidata.org/wiki/Wikidata:Licensing).
Wikipedia material and Wikimedia Commons files have their own terms. Demo packaging needs
source and licence information for the media and text it includes. [Commons reuse guide](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia/en)

The shared request clients identify the project by its repository URL by default. Operators
can supply a public contact URL or address by setting the JVM option `-Dobjectview.http.contact=…`.
[Wikimedia User-Agent Policy](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy/en)
