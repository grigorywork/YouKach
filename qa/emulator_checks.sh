#!/usr/bin/env bash
# Only a new throwaway AVD on the hosted runner. Never reuse someone's phone.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
cd "$(dirname "$0")/.."
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export ANDROID_AVD_HOME="$RUNNER_TEMP/yk-avd"
mkdir -p "$ANDROID_AVD_HOME"
export ANDROID_SERIAL=emulator-5564
image='system-images;android-33;google_apis;x86_64'
if ! command -v ffmpeg >/dev/null; then
  sudo apt-get -qq update
  sudo apt-get -qq install --no-install-recommends -y ffmpeg
fi
if [[ ! -w /dev/kvm ]]; then
  sudo setfacl -m "u:$(id -un):rw" /dev/kvm
fi
sdkmanager --install "$image" "emulator"
echo no | avdmanager create avd --name yk33 --package "$image" --device pixel_5
emulator -avd yk33 -port 5564 -no-boot-anim -no-window -no-snapshot -no-audio -gpu swiftshader_indirect -cores 2 -memory 3072 >"$RUNNER_TEMP/yk-avd.log" 2>&1 &
emulator_pid=$!
trap 'adb emu kill >/dev/null 2>&1 || true' EXIT
for n in {1..120}; do
  kill -0 "$emulator_pid" || { tail -30 "$RUNNER_TEMP/yk-avd.log"; exit 1; }
  if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]]; then break; fi
  sleep 3
done
test "$(adb shell getprop sys.boot_completed)" = 1
test "$(adb shell getprop ro.kernel.qemu)" = 1
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put system screen_off_timeout 86400000
adb install -g app/build/outputs/apk/debug/app-debug.apk
package=ru.youkach.app.debug
# Probes use a marker set only on this disposable AVD. Storage still uses Android MediaStore.
adb shell run-as "$package" mkdir -p shared_prefs
printf '%s\n' '<map><string name="name">YouKachQA</string></map>' | adb shell -T "run-as $package sh -c 'cat > shared_prefs/download_location.xml'"
adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
# Check fresh link input and playlist states before any engine warm-up.
PYTHONPATH=qa python3 -u - <<'PYINPUT'
from two_hour import probe
import json
result=probe('InputProbe')
assert result['vkEmpty']==result['vkStreaming']==result['vkPasteSelection']=='PASS'
print("YKInput "+json.dumps(result,separators=(',',':')),flush=True)
PYINPUT
adb shell am force-stop "$package"
python3 -u qa/notice_probe.py
PYTHONPATH=qa python3 -u - <<'PYTEST'
from two_hour import execute
import json
for name in ('QueueProbe','LibraryProbe','audio','AudioQueueProbe','PlayerProbe'):
    print("YKPreflight "+json.dumps(execute('android', name),separators=(',',':')),flush=True)
PYTEST
if [[ "${MOTION_AUDIT:-false}" == true ]]; then
  python3 -u qa/two_hour.py android --motion-audit
elif [[ "${SHARED_FIVE:-false}" == true ]]; then
  python3 -u qa/two_hour.py android --shared-five
elif [[ "${FULL_CHECK:-false}" == true ]]; then
  python3 -u qa/two_hour.py android --hours "$AUDIT_HOURS"
fi
