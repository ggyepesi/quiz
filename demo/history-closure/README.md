# History Graph Closure

Run `Open-History-Graph.command` on macOS, or run it with Bash from a terminal. The app uses JDK 21 and the repository's shared Java launcher. The optional argument `--check` runs the closure without opening a window and prints the counts.

**Configuration** shows the graph from `history-closure.model.json`, an ordinary saved model with a Graph class and a starting population. It specifies the two holding steps, the sources of realm and office classifications, the dates to compare, and the scopes that stop or defer a candidate. The model selects **Prince** as an excluded head-of-state type. The app lets you vary that list for a run.

**Run closure** loads results from the saved evidence. Filter **Results** by decision and select a pair to see the path from the seed and clickable statements. The app uses `evidence.json.gz`, the retained History holdings and Wikidata evidence from the original experiment. It writes no changes to the model, evidence, or History project. The configured run reaches 98 rulers through nine realm–position pairs.

The Java app runs the qualified closure. ModelBuilder's ordinary linear graph run applies a class population, so it directs this graph to the read-only app.
