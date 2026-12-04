#!/usr/bin/env bash
set -euo pipefail

repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
workspace="${QUIZ_DEMO_DIR:-$repo_dir/.quiz-demo}"
maven="${MAVEN:-mvn}"

usage() {
  echo "Usage: scripts/demo.sh workbench|build|quiz|prepare|verify [Maven options]"
  echo "Use QUIZ_DEMO_DIR to choose a separate workspace."
}

if [ "$#" -eq 0 ]; then
  usage >&2
  exit 2
fi
action="$1"
shift
case "$action" in
  workbench|build|quiz|prepare|verify) ;;
  -h|--help) usage; exit 0 ;;
  *) usage >&2; exit 2 ;;
esac
if [ "$action" != prepare ] && ! command -v "$maven" >/dev/null 2>&1; then
  echo "Maven is required. Install it or set MAVEN to the path to mvn." >&2
  exit 1
fi

if [ "$action" = verify ]; then
  cd "$repo_dir"
  exec "$maven" -pl app -am test '-Dtest=DesktopDemoTest#aFreshWorkspaceBrowsesPeriodicTableAndPlaysAQuiz' \
    -Dsurefire.failIfNoSpecifiedTests=false "$@"
fi

copy_missing() {
  if [ ! -e "$2" ]; then
    cp "$1" "$2"
  fi
}

# Both applications use their ordinary data directory under this workspace.
store="$workspace/data/wikidata"
periodic="$store/periodictable"
first_eight="$store/firsteightelements"
mkdir -p "$periodic" "$first_eight"
for file in periodictable.model.json periodictable.ruletree.json; do
  copy_missing "$repo_dir/data/wikidata/periodictable/$file" "$periodic/$file"
done
copy_missing "$repo_dir/demo/periodictable.snapshot.json" "$periodic/periodictable.snapshot.json"
copy_missing "$repo_dir/demo/periodictable.constructs.json" "$periodic/periodictable.constructs.json"
copy_missing "$repo_dir/demo/datasets.json" "$store/datasets.json"
copy_missing "$repo_dir/demo/firsteightelements.model.json" "$first_eight/firsteightelements.model.json"
copy_missing "$repo_dir/data/wikidata/properties.tsv" "$store/properties.tsv"
copy_missing "$repo_dir/demo/periodictable-credits.md" "$periodic/periodictable-credits.md"
workspace="$(cd "$workspace" && pwd)"

if [ "$action" = prepare ]; then
  echo "Demo workspace: $workspace"
  exit 0
fi

echo "Preparing the demo application with Maven…"
(
  cd "$repo_dir"
  "$maven" -q -pl app -am package \
    org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
    -Dmaven.test.skip=true -DincludeScope=runtime -Dmdep.outputFile=target/demo-classpath.txt "$@"
)
classpath="$repo_dir/app/target/classes:$(cat "$repo_dir/app/target/demo-classpath.txt")"
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
cd "$workspace"
echo "Demo workspace: $workspace"
case "$action" in
  workbench) exec "$java" -cp "$classpath" domain.workbench.unified.app.UnifiedWorkbenchApp ;;
  build) exec "$java" -cp "$classpath" domain.build.cli.BuildMain "First Eight Elements" ;;
  quiz) exec "$java" -cp "$classpath" quiz.app.QuizApp ;;
esac
