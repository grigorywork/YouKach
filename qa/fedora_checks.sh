#!/usr/bin/env bash
# Run only inside a fresh, disposable Fedora container on a GitHub-hosted runner.
set -euo pipefail
test -f /.dockerenv && test -f /etc/fedora-release || exit 2
test "$(id -u)" = 0 && test -d /src/desktop/build || exit 2
rpm_file=/src/desktop/build/youkach-1.0-1.x86_64.rpm
test -f "$rpm_file"
cat /etc/fedora-release
dnf -y -q --setopt=install_weak_deps=False install "$rpm_file" python3 desktop-file-utils diffutils which \
    xorg-x11-server-Xvfb xorg-x11-xauth xdotool procps-ng shadow-utils util-linux
rpm -V youkach
evr=$(rpm -q --qf '%{EPOCHNUM}:%{VERSION}-%{RELEASE}' youkach)
test "$evr" = '1:1.0-1'
test "$(rpm --eval "%{lua:print(rpm.ver('$evr') > rpm.ver('0:1.0.2-17'))}")" = true
cmp /src/desktop/build/youkach.jar /opt/youkach/lib/youkach.jar
useradd --create-home ykcheck
work=/home/ykcheck/project
mkdir -p "$work"/{qa,app/src/debug/assets,app/src/test/resources,desktop/build/{cache,linux}}
cp /src/qa/*.py "$work/qa/"
cp /src/desktop/*.py /src/desktop/artifacts.lock "$work/desktop/"
cp /src/app/src/debug/assets/check.mp4 "$work/app/src/debug/assets/"
cp /src/app/src/test/resources/video-sites.tsv "$work/app/src/test/resources/"
cp /src/desktop/build/{probe,youkach}.jar "$work/desktop/build/"
cp /src/desktop/build/cache/openjfx-monocle-*.jar "$work/desktop/build/cache/"
chown -R ykcheck:ykcheck "$work"
ln -s /opt/youkach "$work/desktop/build/linux/YouKach"
cd "$work"
export LANG=C.UTF-8
runuser -u ykcheck -- xvfb-run -a -s '-screen 0 1280x920x24' python3 qa/fedora_smoke.py
if [[ "${SHARED_FIVE:-false}" == true ]]; then
    runuser -u ykcheck -- python3 -u qa/two_hour.py linux --shared-five
else
    runuser -u ykcheck -- python3 desktop/test.py --headless --audio --rows 500
    runuser -u ykcheck -- python3 desktop/resume.py --audio
fi
rpm -V youkach
# Seed the disposable user's real default paths before removing the package.
profile=/home/ykcheck/.local/share/YouKach
downloads=/home/ykcheck/Downloads/YouKach
runuser -u ykcheck -- mkdir -p "$profile" "$downloads"
runuser -u ykcheck -- python3 - "$profile/library.db" <<'PY'
import sqlite3, sys
with sqlite3.connect(sys.argv[1]) as db:
    db.execute("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    db.execute("INSERT INTO settings VALUES('folder', '/home/ykcheck/Downloads/YouKach')")
PY
runuser -u ykcheck -- cp app/src/debug/assets/check.mp4 "$downloads/check.mp4"
checksums=$(sha256sum "$profile/library.db" "$downloads/check.mp4")
rpm -e youkach
test ! -L /usr/bin/youkach && test ! -e /opt/youkach && test ! -e /usr/share/applications/youkach.desktop
test ! -e /usr/share/pixmaps/youkach.png
runuser -u ykcheck -- sha256sum --check - <<< "$checksums"
echo "YKFedora profile-downloads-preserved PASS"
echo "YKFedora install-launch-verify-uninstall PASS"
