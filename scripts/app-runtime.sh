# Shared Maven build and runtime classpath for the shell launchers.
prepare_app_runtime() {
  local checkout="$1"
  shift
  local maven="${MAVEN:-mvn}"
  if ! command -v "$maven" >/dev/null 2>&1; then
    echo "Maven is required. Install it or set MAVEN to the path to mvn." >&2
    return 1
  fi
  (
    cd "$checkout" || exit
    "$maven" -q -pl app -am package \
      org.apache.maven.plugins:maven-dependency-plugin:3.7.0:build-classpath \
      -Dmaven.test.skip=true -DincludeScope=runtime -Dmdep.outputFile=target/app-runtime-classpath.txt "$@"
  ) || return
  app_classpath="$checkout/app/target/classes:$(cat "$checkout/app/target/app-runtime-classpath.txt")"
  app_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
}
