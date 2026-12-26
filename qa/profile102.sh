#!/usr/bin/env bash
# Run with a stable set of Kotlin app classes and a matching test classpath.
set -euo pipefail
cd "$(dirname "$0")/.."
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
if [[ "${HOME_PROFILE:-0}" == 1 ]]; then
    out=.gradle/home8/jvm
    main=MeasureHome
else
    out=.gradle/cycle102/jvm
    main=Measure102
fi
mkdir -p "$out"
stdlib=$(find "$cache/org.jetbrains.kotlin/kotlin-stdlib/2.1.21" -name 'kotlin-stdlib-2.1.21.jar' -print -quit)
json=$(find "$cache/org.json/json" -name 'json-20250107.jar' -print -quit)
jackson=$(find "$cache/com.fasterxml.jackson.core/jackson-core/2.18.3" -name 'jackson-core-2.18.3.jar' -print -quit)
cp="$out:${MEASURE_CLASSES:?}:$stdlib:$json:$jackson"
if [[ ! -e "$out/$main.class" || qa/$main.java -nt "$out/$main.class" || qa/Measure.java -nt "$out/Measure.class" ]]; then
    javac -encoding UTF-8 -cp "$cp" -d "$out" qa/Measure.java qa/$main.java
fi
java -Xms256m -Xmx768m -XX:ActiveProcessorCount=2 -cp "$cp" "$main" "$@"
