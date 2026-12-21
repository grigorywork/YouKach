#!/usr/bin/env bash
# Requires the Kotlin debug output and the same dependency versions as app/build.gradle.
set -euo pipefail
cd "$(dirname "$0")/.."
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
out=app/build/qa/profile
mkdir -p "$out"
stdlib=$(find "$cache/org.jetbrains.kotlin/kotlin-stdlib/2.1.21" -name 'kotlin-stdlib-2.1.21.jar' -print -quit)
json=$(find "$cache/org.json/json" -name 'json-20250107.jar' -print -quit)
jackson=$(find "$cache/com.fasterxml.jackson.core/jackson-core/2.18.3" -name 'jackson-core-2.18.3.jar' -print -quit)
cp="$out:${MEASURE_CLASSES:-app/build/tmp/kotlin-classes/debug}:$stdlib:$json:$jackson"
if [[ ! -e "$out/Measure.class" || qa/Measure.java -nt "$out/Measure.class" ]]; then
    javac -encoding UTF-8 -cp "$cp" -d "$out" qa/Measure.java
fi
java -Xms256m -Xmx768m -XX:ActiveProcessorCount=2 -cp "$cp" Measure "${1:-10000}" "${2:-11}"
