#!/usr/bin/env bash
set -eu
demo_dir="$(cd "$(dirname "$0")" && pwd)"
repo_dir="$(cd "$demo_dir/../.." && pwd)"
if [[ "$(uname)" == Darwin ]]; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
fi
if ! command -v "${MAVEN:-mvn}" >/dev/null 2>&1 && [[ -x "$repo_dir/mvnw" ]]; then
  export MAVEN="$repo_dir/mvnw"
fi
source "$repo_dir/scripts/app-runtime.sh"
prepare_app_runtime "$repo_dir"
exec "$app_java" -cp "$app_classpath" domain.datasource.graphhistory.app.HistoryClosureApp \
  "$demo_dir/history-closure.model.json" "$demo_dir/evidence.json.gz" "$@"
