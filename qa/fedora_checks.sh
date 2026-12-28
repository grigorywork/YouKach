#!/usr/bin/env bash
# Run only inside a fresh, disposable Fedora container on a GitHub-hosted runner.
set -euo pipefail
test -f /.dockerenv && test -f /etc/fedora-release || exit 2
test "$(id -u)" = 0 && test -d /src/desktop/build || exit 2
rpm_file=(/src/desktop/build/youkach-*.x86_64.rpm)
test "${#rpm_file[@]}" = 1
cat /etc/fedora-release
dnf -y -q --setopt=install_weak_deps=False install "${rpm_file[0]}" python3 desktop-file-utils diffutils which \
    xorg-x11-server-Xvfb xorg-x11-xauth xdotool procps-ng shadow-utils util-linux
rpm -V youkach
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
rpm -e youkach
test ! -L /usr/bin/youkach && test ! -e /opt/youkach && test ! -e /usr/share/applications/youkach.desktop
echo "YKFedora install-launch-verify-uninstall PASS"
