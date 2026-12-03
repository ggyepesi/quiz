#!/usr/bin/env bash
set -euo pipefail

repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
workspace="${QUIZ_DEMO_DIR:-$repo_dir/.quiz-demo}"
maven="${MAVEN:-mvn}"

usage() {
  echo "Usage: scripts/demo.sh workbench|build|quiz|verify [Maven options]"
  echo "Use QUIZ_DEMO_DIR to choose a separate workspace."
}

if [ "$#" -eq 0 ]; then
  usage >&2
  exit 2
fi
action="$1"
shift
case "$action" in
  workbench|build|quiz|verify) ;;
  -h|--help) usage; exit 0 ;;
  *) usage >&2; exit 2 ;;
esac
if ! command -v "$maven" >/dev/null 2>&1; then
  echo "Maven is required. Install it or set MAVEN to the path to mvn." >&2
  exit 1
fi

if [ "$action" = verify ]; then
  cd "$repo_dir"
  exec "$maven" -pl app -am test -Dtest=FirstEightElementsDemoTest \
    -Dsurefire.failIfNoSpecifiedTests=false "$@"
fi

# Both applications use their ordinary data directory under this workspace.
project_dir="$workspace/data/wikidata/firsteightelements"
mkdir -p "$project_dir"
model="$project_dir/firsteightelements.model.json"
if [ ! -e "$model" ]; then
  cp "$repo_dir/demo/firsteightelements.model.json" "$model"
fi
# The workbench names properties from this cache, read relative to the working directory.
properties="$workspace/data/wikidata/properties.tsv"
if [ ! -e "$properties" ] && [ -f "$repo_dir/data/wikidata/properties.tsv" ]; then
  cp "$repo_dir/data/wikidata/properties.tsv" "$properties"
fi
workspace="$(cd "$workspace" && pwd)"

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
