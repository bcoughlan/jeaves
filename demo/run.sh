#!/usr/bin/env bash
# Builds and runs the Jeaves demo app with the agent, writing demo/build/recording.yaml.
set -euo pipefail

DEMO_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(dirname "$DEMO_DIR")"
BUILD_DIR="$DEMO_DIR/build"
REPO="${MAVEN_REPO:-https://repo1.maven.org/maven2}"

AGENT="$(ls "$ROOT_DIR"/opentelemetry-java-instrumentation/javaagent/build/libs/opentelemetry-javaagent-*-SNAPSHOT.jar 2>/dev/null | grep -v -- '-base\|-dontuse\|-javadoc\|-sources' | head -1 || true)"
if [[ -z "$AGENT" ]]; then
  echo "Build the agent first: (cd opentelemetry-java-instrumentation && ./gradlew :javaagent:assemble)" >&2
  exit 1
fi

mkdir -p "$BUILD_DIR/lib" "$BUILD_DIR/classes"
for artifact in \
  org/apache/tomcat/embed/tomcat-embed-core/10.1.34/tomcat-embed-core-10.1.34.jar \
  org/apache/tomcat/tomcat-annotations-api/10.1.34/tomcat-annotations-api-10.1.34.jar \
  com/h2database/h2/2.2.224/h2-2.2.224.jar \
  com/squareup/okhttp3/okhttp/3.14.9/okhttp-3.14.9.jar \
  com/squareup/okio/okio/1.17.6/okio-1.17.6.jar \
  org/apache/httpcomponents/httpclient/4.5.14/httpclient-4.5.14.jar \
  org/apache/httpcomponents/httpcore/4.4.16/httpcore-4.4.16.jar \
  commons-logging/commons-logging/1.2/commons-logging-1.2.jar \
  commons-codec/commons-codec/1.15/commons-codec-1.15.jar \
  org/apache/httpcomponents/client5/httpclient5/5.3.1/httpclient5-5.3.1.jar \
  org/apache/httpcomponents/core5/httpcore5/5.2.4/httpcore5-5.2.4.jar \
  org/apache/httpcomponents/core5/httpcore5-h2/5.2.4/httpcore5-h2-5.2.4.jar \
  org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar; do
  jar="$BUILD_DIR/lib/$(basename "$artifact")"
  [[ -f "$jar" ]] || curl -sSfL -o "$jar" "$REPO/$artifact"
done

javac -nowarn -d "$BUILD_DIR/classes" -cp "$BUILD_DIR/lib/*" "$DEMO_DIR/App.java"

cd "$BUILD_DIR"
# shellcheck disable=SC2086
java -javaagent:"$AGENT" \
  -Dotel.instrumentation.jeaves.output-file="$BUILD_DIR/recording.yaml" \
  -Dotel.traces.exporter=none -Dotel.metrics.exporter=none -Dotel.logs.exporter=none \
  ${JAVA_OPTS:-} \
  -cp "$BUILD_DIR/classes:$BUILD_DIR/lib/*" App

echo "Recording written to $BUILD_DIR/recording.yaml"
