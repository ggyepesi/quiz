# Contributing

Thanks for your interest. Quiz is working software under active development. Interfaces
still change without deprecation cycles, so a short conversation before you start saves
work on both sides.

## Before you start

- **Open an issue first** for anything beyond a small fix: a new construct, datasource,
  field kind, UI control or stored setting. Describe what the user would see and control.
  The project grows by agreeing each addition before it is built. Nothing is added just
  because it might be useful later.
- **Bugs:** say what you did, what you expected and what happened. Include the domain and
  class, and the run log or error text if there is one.
- Labels in use: `bug`, `enhancement`, `question`, `documentation`, `modelbuilder`,
  `webclient`.
- Issue numbers in older code comments and design notes refer to the project's earlier,
  private repository. Its open issues were moved here under new numbers. The table in
  [#131](https://github.com/ggyepesi/quiz/issues/131) maps old numbers to new ones.

## Setting up

You need Java 21, Maven, and Node.js for the web client. Clone with the ObjectView
submodule:

```bash
git clone --recurse-submodules https://github.com/ggyepesi/quiz.git
cd quiz
```

`./scripts/demo.sh workbench` opens the shipped offline demos (see the
[README](README.md#try-the-demo)). They are the quickest way to see the moving parts.

## Building and testing

Always build through the Maven reactor, so ObjectView is compiled from the submodule:

```bash
mvn -pl app -am test                      # ObjectView and app suites
mvn -pl app -am test -Dtest='SomeTest' -Dsurefire.failIfNoSpecifiedTests=false
```

`mvn -pl app` on its own resolves ObjectView from your local `~/.m2` jar, which may be
stale. The resulting "cannot find symbol" errors look like app bugs.

The web client:

```bash
cd web && npm install
npm run build
npx playwright test
```

CI runs the Java suites under a virtual display (xvfb), then checks the three offline demos
with no network access. A pull request needs a green CI run. Some tests read locally built
snapshots that are not in the repository, and skip themselves when those are missing.

## Where things live

- `app/`: everything domain-specific, including the Wikidata pipeline, transforms, Swing
  workbenches, curation and the quiz. `docs/package-structure.md` describes the packages.
- `objectview/`: the generic rendering library, a separate repository included as a git
  submodule. It must not learn anything about Wikidata or this app's concepts. App
  knowledge reaches it only through the annotations and contracts it already understands.
- `web/`: the SvelteKit client.
- `docs/`: guides and design notes. `docs/modelbuilder-constructs.md` is the conceptual
  anchor (Class, Statement and Selection, identity and membership).

## How changes are made

[`CLAUDE.md`](CLAUDE.md) is the project's engineering guidance, for people as much as for
AI assistants. Its architecture directives come from real mistakes. In short:

- **Look for the existing construct first.** Extend or fix the mechanism that owns a
  concept. Don't add a parallel path, and don't add an exception for one case.
- **Keep one source of truth per fact,** and store a decision rather than deriving it from
  something that merely agrees with it.
- **Inspection is not an action.** Selecting or browsing never changes the model. Every
  change is an explicit, labelled command with a visible result.
- **Follow the design notes.** If a doc describes how something works, read it before
  changing it. A different approach is fine, but raise it in the issue first.

The files in [`.claude/rules/`](.claude/rules) add rules for specific areas: models and
transforms, HTTP and batching, tests, and UI configuration and rendering.

### Tests

- A rule that matters gets a test that fails when it is broken.
- Test names are sentences about what is true, for example
  `aReadTimeoutIsNotReportedAsAnHttpOutcome`.
- When a bug reached a user, the test reproduces that exact case.
- Test the decision, not the network: no live Wikidata or Wikipedia requests in tests.
- A UI change also updates its checked-in layout file, such as `docs/panel-layout.txt`
  or `docs/disclosure-layout.txt`, which the tests compare against.

### Commits

A commit message is one declarative sentence about what is now true, then a body that says
what was wrong and why this is the answer:

```
A capital with none of a country's allowed settlement types stays out of its largest settlements.
```

Not "Fix capital bug". Keep unrelated changes in separate commits.

### ObjectView changes

ObjectView changes go to [ggyepesi/objectview](https://github.com/ggyepesi/objectview)
first. The pull request here then updates the submodule pointer, so a fresh checkout never
builds against a missing ObjectView commit.

## Data, media and licences

- **Wikidata** data is CC0. **Wikipedia** text is CC BY-SA 4.0: keep the saved revision
  and credit it. **Wikimedia Commons** files each have their own author and licence.
- Don't commit media files. Generated domains load images from Commons at runtime, so
  each image keeps its link to its author and licence.
- Snapshots (`*.snapshot.json`, `*.build.json`) are generated and gitignored. Only the
  demo snapshots in `demo/` are committed, each with a credits file.
- Never commit secrets or personal data, such as `quiz-editor-password.txt` or a personal
  contact address in an HTTP user agent.

## AI-assisted contributions

This project is developed with AI coding assistants, mainly **Claude Code** and
**ChatGPT** (Codex). Both read the same guidance: Claude Code loads `CLAUDE.md` and
`.claude/rules/`, and ChatGPT reads [`AGENTS.md`](AGENTS.md), which points it to `CLAUDE.md`.
AI-assisted contributions are welcome on the same terms as any other:

- You are responsible for the change. Review it, run the tests, and make sure you can
  explain it.
- Credit the assistant with a `Co-Authored-By:` line in the commit message.
- If you agree a new project-wide rule, add it to `CLAUDE.md`. Area-specific rules go in
  `.claude/rules/`. Don't create a separate copy for one assistant.

## Licence

The project is licensed under [Apache-2.0](LICENSE). By contributing, you agree that your
contribution is licensed under the same terms (section 5 of the licence).
