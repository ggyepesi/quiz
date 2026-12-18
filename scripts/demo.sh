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
  exec "$maven" -pl app -am test '-Dtest=DesktopDemoTest#aFreshWorkspaceBrowses*' \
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
cats="$store/cats"
egyptian="$store/egyptiangods"
mkdir -p "$periodic" "$first_eight" "$cats" "$egyptian"
# Each demo ships the model that produced its frozen snapshot, so later project edits cannot split them.
for file in periodictable.model.json periodictable.ruletree.json periodictable.snapshot.json \
    periodictable.constructs.json periodictable-credits.md; do
  copy_missing "$repo_dir/demo/$file" "$periodic/$file"
done
for file in cats.model.json cats.ruletree.json cats.snapshot.json cats.constructs.json cats-credits.md; do
  copy_missing "$repo_dir/demo/$file" "$cats/$file"
done
# Install the versions of the imports used to build the Cats snapshot.
for model in taxonomy discovery person; do
  mkdir -p "$store/$model"
  copy_missing "$repo_dir/demo/$model.model.json" "$store/$model/$model.model.json"
done
for file in egyptiangods.model.json egyptiangods.ruletree.json egyptiangods.curation.json \
    egyptiangods.snapshot.json egyptiangods.constructs.json egyptiangods-credits.md; do
  copy_missing "$repo_dir/demo/$file" "$egyptian/$file"
done
copy_missing "$repo_dir/demo/datasets.json" "$store/datasets.json"
copy_missing "$repo_dir/demo/firsteightelements.model.json" "$first_eight/firsteightelements.model.json"
copy_missing "$repo_dir/data/wikidata/properties.tsv" "$store/properties.tsv"
workspace="$(cd "$workspace" && pwd)"

if [ "$action" = prepare ]; then
  echo "Demo workspace: $workspace"
  exit 0
fi

echo "Preparing the demo application with Maven…"
source "$repo_dir/scripts/app-runtime.sh"
prepare_app_runtime "$repo_dir" "$@"
cd "$workspace"
echo "Demo workspace: $workspace"
case "$action" in
  workbench) exec "$app_java" -cp "$app_classpath" domain.workbench.unified.app.UnifiedWorkbenchApp ;;
  build) exec "$app_java" -cp "$app_classpath" domain.build.cli.BuildMain "First Eight Elements" ;;
  quiz) exec "$app_java" -cp "$app_classpath" quiz.app.QuizApp ;;
esac
