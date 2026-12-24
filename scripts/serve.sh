#!/usr/bin/env bash
set -euo pipefail

repo_dir="$(cd "$(dirname "$0")/.." && pwd)"
port="${1:-7070}"

if [[ "$port" == --help || "$port" == -h ]]; then
  echo "Usage: scripts/serve.sh [port]"
  echo "Starts the quiz API. The default port is 7070."
  exit 0
fi

if [[ $# -gt 1 || ! "$port" =~ ^[0-9]{1,5}$ ]] || (( 10#$port > 65535 )); then
  echo "Choose a port from 0 to 65535. The default is 7070." >&2
  exit 2
fi

if command -v lsof >/dev/null 2>&1 && lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
  echo "Port $port is already in use. Stop the running Java server, then run this launcher again." >&2
  exit 1
fi

echo "Preparing the Java quiz server…"
source "$repo_dir/scripts/app-runtime.sh"
prepare_app_runtime "$repo_dir"
cd "$repo_dir"
echo "Starting the Java quiz server on port ${port}…"
exec "$app_java" -cp "$app_classpath" quiz.web.cli.ViewableServerMain "$port"
