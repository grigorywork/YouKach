# The payload contains upstream prebuilt tools with checked digests.
# Stripping or rewriting them would invalidate the verified distribution.
%global __os_install_post %{nil}
%global _build_id_links none
%global debug_package %{nil}

Name:           youkach
# Keep the epoch for future releases so DNF can upgrade installations from the previous series.
Epoch:          1
Version:        1.0
Release:        1
Summary:        Save video and audio from links
Summary(ru):    Загрузка видео и аудио по ссылке
License:        LicenseRef-YouKach AND GPL-3.0-only AND (GPL-2.0-only WITH Classpath-exception-2.0) AND Apache-2.0 AND MIT
URL:            https://github.com/grigorywork/YouKach
ExclusiveArch:  x86_64
AutoReqProv:    no
Requires:       /bin/sh, coreutils, gtk3, libXtst, libXi, libXrender, libX11, libXext
Requires:       glibc, libgcc, libz.so.1()(64bit), pango
Requires:       alsa-lib, fontconfig, freetype, dejavu-sans-fonts, xdg-utils, ca-certificates
Recommends:     xorg-x11-server-Xwayland, libglvnd-glx, libXxf86vm

%description
YouKach saves files from supported video services and plays them using
the default media player. Includes its own Java runtime and media tools.

%description -l ru
YouKach сохраняет файлы по ссылке и открывает их в системном плеере.
Среда Java и инструменты обработки видео входят в комплект.

%install
install -d -m 0755 %{buildroot}/opt/youkach
cp -a "%{yk_root}/." %{buildroot}/opt/youkach/
chmod -R u+rwX,go+rX,go-w %{buildroot}/opt/youkach
install -d -m 0755 %{buildroot}/usr/bin
ln -s ../../opt/youkach/YouKach %{buildroot}/usr/bin/youkach
install -Dpm 0644 "%{yk_desktop}" %{buildroot}/usr/share/applications/youkach.desktop
install -Dpm 0644 "%{yk_root}/YouKach.png" %{buildroot}/usr/share/pixmaps/youkach.png

%files
%defattr(-,root,root,-)
/opt/youkach
/usr/bin/youkach
/usr/share/applications/youkach.desktop
/usr/share/pixmaps/youkach.png
