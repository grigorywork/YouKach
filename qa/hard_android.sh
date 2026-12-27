#!/usr/bin/env bash
# Standalone offline test APK. No read/write access to the user's YouKach data.
set -euo pipefail
cd "$(dirname "$0")/.."
runner="${GRADLE_COMMAND:-$PWD/gradlew}"
package=ru.youkach.lab.history
work=$(mktemp -d)
installed=0
function cleanup_history_lab() {
    if [[ "$installed" == 1 ]]; then adb uninstall "$package" >&2; fi
    rm -rf "$work"
}
trap cleanup_history_lab EXIT
cp settings.gradle build.gradle gradle.properties "$work/"
mkdir -p "$work/app/src/main/java"
cp app/src/main/java/ru/youkach/app/{TransferDatabase,Transfers,DownloadProgress}.kt qa/HardHistoryProbe.kt "$work/app/src/main/java/"
cat > "$work/app/src/main/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:allowBackup="false"/>
    <instrumentation android:name="ru.youkach.app.HardHistoryProbe" android:targetPackage="$package"/>
</manifest>
XML
cat > "$work/app/build.gradle" <<GRADLE
plugins {
    id 'com.android.application'
    id 'org.jetbrains.kotlin.android'
}
android {
    namespace '$package'
    compileSdk 35
    defaultConfig { minSdk 26; targetSdk 35 }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_17
        targetCompatibility JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = '17' }
}
dependencies {
    $(grep -m1 "implementation 'androidx.core:core-ktx:" app/build.gradle)
    implementation "androidx.lifecycle:lifecycle-runtime:2.8.7"
    implementation "androidx.collection:collection:1.5.0"
    implementation "androidx.profileinstaller:profileinstaller:1.4.0"
    implementation "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2"
}
GRADLE
"$runner" -p "$work" :app:assembleDebug --offline --max-workers=2 >&2
[[ "$(adb shell getprop ro.kernel.qemu)" == 1 ]]
adb shell pm list packages "$package" > "$work/packages"
if grep -Fxq "package:$package" "$work/packages"; then
    echo "Test package already installed. Use an empty emulator." >&2
    exit 2
fi
adb install "$work/app/build/outputs/apk/debug/app-debug.apk" >&2
installed=1
timeout 3600 adb shell am instrument -w -r -e count "${1:-50000}" "$package/ru.youkach.app.HardHistoryProbe" > "$work/device.log"
python3 - "$work/device.log" "${1:-50000}" <<'PY'
import json
import re
import sys
from pathlib import Path

log = Path(sys.argv[1]).read_text()
data = {key: int(val) if val.isdecimal() else val
        for key, val in re.findall(r'^INSTRUMENTATION_RESULT: (\w+)=(.*)$', log, re.M)}
n = int(sys.argv[2])
if data.get('check') != 'PASS' or 'INSTRUMENTATION_CODE: -1' not in log:
    raise SystemExit(log[-800:])
assert data['rows'] == n and data['deleted'] == (n + 3)//4
assert data['remaining'] + data['deleted'] == n
assert data['recovered_as_interrupted'] == n//2 - len(range(1, n, 10))
assert data['first_file_bytes'] > 2**32 and data['db_bytes'] > 0
print(json.dumps(data, indent=2, sort_keys=True))
PY
