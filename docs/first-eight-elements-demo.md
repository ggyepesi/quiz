# First Eight Elements demo

Build a small chemistry domain in Unified Workbench, then play an eight-question quiz
from the saved result in QuizApp. The [demo model](../demo/firsteightelements.model.json)
names the eight Wikidata items from hydrogen to oxygen. It reads their English labels,
element symbols (P246), and atomic numbers (P1086).

## Open and build the domain

Use Java 21, Maven, and a graphical desktop with a Bash shell. Clone with
`git clone --recurse-submodules https://github.com/ggyepesi/quiz.git`, or run
`git submodule update --init --recursive` in an existing checkout. Maven downloads
dependencies on first use. Building the demo fetches live data from Wikidata.

From the checkout root, run:

```bash
./scripts/demo.sh workbench
```

If Maven is available only through your IDE, set `MAVEN` to the full path of its
`mvn` executable before running the launcher.

1. In the **Domain** list, select **First Eight Elements** and confirm that you want
   to open it.
2. In the **Project** tree, select **Element** to inspect its explicit population.
   Expand the class to see the **symbol** and **atomicNumber** field definitions.
3. In **Build**, select **Project → Build project**. Click **Plan build**, then **Execute**.
   The first execution generates the instances and saves the domain. Wait for the result to
   report eight saved instances. A later Build can reuse the saved result.
4. In **Actions and results**, select **Instances (8)** under **Build project**, then click
   **Show instances**. Check
   that hydrogen has symbol **H** and atomic number **1**, and oxygen has **O** and **8**.
   Expand an instance's **Sources** to open its Wikidata entry.

The launcher copies the model into `.quiz-demo/data/wikidata/firsteightelements/` the first
time, and the property name cache into `.quiz-demo/data/wikidata/`. The generated snapshot, build artifacts and counts stay in that workspace. To start
again with a fresh copy, set `QUIZ_DEMO_DIR` to an empty directory and use that same value
for both launch commands.

## Play the quiz

In another terminal at the checkout root, run:

```bash
./scripts/demo.sh quiz
```

1. Select **First Eight Elements**, click **Load selected domain**, and confirm. The
   class list shows **Element (8 instances)**. Keep **All Element** selected.
2. Select **ABCD**. In **Query fields**, tick only **symbol**. In **Answer fields**, tick
   only **Display name**. Ticking a field moves it off the other side if it was selected
   there.
3. Click **Create quiz**. Each round asks for the name that matches a symbol. For **He**,
   choose **helium**. A correct answer enables **Next**. After eight rounds, click **Finish**.

Once the domain is built, playing the quiz reads the saved snapshot locally.

## Verify the workflow

Run `./scripts/demo.sh verify '-Dtest=DesktopDemoTest#buildsTheCheckedInModelAndPlaysAllEightRounds'` to exercise the checked-in model in a temporary directory.
The test uses fixed Wikidata responses, clicks the workbench's Build controls, loads the
saved domain through the quiz catalogue, and plays all eight rounds. It needs a graphical
desktop and can run with `verify -o` once the Maven dependencies are installed.

For a live build without opening the workbench, run `./scripts/demo.sh build`.
The command uses the same workspace and build steps as the desktop walkthrough.
