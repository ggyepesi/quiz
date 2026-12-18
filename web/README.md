# quiz web

SvelteKit frontend for the Viewable JSON API. It renders any `Viewable` as a
card from `/api/viewable/...`, with references shown as chips that expand in
place (fetching the child on demand) — the web counterpart of the desktop
`ViewablePanel`.

## Run

1. Start the Java API (from the repo root):

   ```
   mvn -o exec:java -Dexec.mainClass=quiz.web.cli.ViewableServerMain
   ```

   It serves on `http://localhost:7070` and opens the saved domains in the registry.

2. Start the frontend:

   ```
   cd web
   npm install
   npm run dev
   ```

   Open the printed URL (default `http://localhost:5173`).

To point at a different API base, set `VITE_API` (e.g. in `web/.env`):

```
VITE_API=http://localhost:7070
```

## Configure and play quizzes

Open **Configure quiz** from Browse. Choose a domain, class, optional group, quiz type, and query
and answer fields. **Check and save quiz** generates a quiz with those settings and saves the
definition only if it yields a playable result.

For **Six Degrees**, select card fields and the top-level references to follow. In Mythology,
choose **Character** with **father** and **mother** as the connection fields. Each round uses a
shortest path of two to six links. The group limits the starting and ending cards, and paths may
pass through other loaded instances of the class. Play can reveal one step or the full path.

**Connected? (Yes/No)** uses the same card and connection fields. Follow links in either
direction with no step limit. After you answer, Play shows the shortest path when one exists.

Set `MODELBUILDER_PASSWORD` when starting the API to enable saves. Configure uses the existing
editor credentials, with `MODELBUILDER_USER` defaulting to `builder`. Use the default same-origin
frontend proxy and TLS when serving the editor remotely.

**Play quizzes** lists the saved definitions per domain and starts each quiz against the
loaded domain. Definitions live in `quizzes.json` in the owning domain folder and survive
server restarts. Saved domains and their snapshots are managed in Unified Workbench.
Use **Show answer** to see the current solution and continue without earning credit for it.
Choose an optional field in the **Hint** column to let players reveal that value on request.
When a prompt can take several answers, Play prefers a shared clue and labels a clue that
describes one possible answer.

## How it maps to the API

| field `kind` | rendered as                                   |
|--------------|-----------------------------------------------|
| `text`       | inline value                                  |
| `list`       | comma-joined scalars                          |
| `link`       | anchor (`@Link`, opens in a new tab)          |
| `ref`/`refs` | collapsible chip(s); expand fetches the child |
| `inline`     | nested card(s) shown expanded (`@ViewableInline`) |

## Structure

```
src/lib/api.js            fetch helpers
src/lib/ViewableCard.svelte  renders a ViewableView (recursive for inline)
src/lib/ViewableChip.svelte  a reference chip with lazy expand/collapse
src/routes/+page.svelte   type tabs + searchable list + selected card
```
