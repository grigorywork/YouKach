"""Portable x64 builds, using pinned artifacts and a local user-owned cache."""
import argparse
import filecmp
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess as sp
import tarfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
ANDROID = ROOT / 'app/src/main/java/ru/youkach/app'
CACHE = Path(os.environ.get('YOUKACH_CACHE', HERE / 'build/cache')).resolve()
OUT = HERE / 'build'
VERSION = '1.0'
ICON = ROOT / 'verification/motion-1.0.2/launcher-system.png'
SHARED = ('Links', 'VkLinks', 'VideoSites', 'VideoCollections', 'PublicCollections',
          'SocialCollections', 'VideoInfoReader', 'Media', 'Catalog', 'Transfers', 'DownloadProgress', 'Resume')
LOCK = {url.split('/')[-1]: (digest, url) for digest, url in
        (line.split() for line in (HERE / 'artifacts.lock').read_text(encoding='utf-8').splitlines())}


def artifact(prefix):
    name, = (key for key in LOCK if key.startswith(prefix))
    expected, url = LOCK[name]
    file = CACHE / name
    if not file.exists():
        part = file.with_suffix('.partial')
        sp.run(['curl', '--fail', '--location', '--retry', '2', '--proto', '=https',
                '-sS', '--output', str(part), url], check=True)
        part.replace(file)
    with file.open('rb') as binary:
        if hashlib.file_digest(binary, 'sha256').hexdigest() != expected:
            raise RuntimeError(f'Checksum mismatch for {name}')
    return file


def libraries():
    return [artifact(n) for n in LOCK if n.endswith('.jar') and 'monocle' not in n]


def compile_code():
    source = [ANDROID / (name + '.kt') for name in SHARED]
    compiler = CACHE / 'kotlinc'
    if not compiler.is_dir():
        with zipfile.ZipFile(artifact('kotlin-compiler')) as z:
            z.extractall(CACHE)
    deps = libraries()
    for test in (False, True):
        inputs = sorted((HERE / ('test' if test else 'src')).glob('*.kt'))
        if not inputs:
            continue
        target = OUT / ('probe.jar' if test else 'youkach.jar')
        prod = OUT / 'youkach.jar'
        flags = ['-Xfriend-paths=' + str(prod)] if test else ['-include-runtime']
        cp = deps + ([prod] if test else [])
        sp.run(['java', '-Xmx1g', '-cp', str(compiler / 'lib/*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                '-kotlin-home', str(compiler), '-jvm-target', '21', '-cp', os.pathsep.join(map(str, cp)),
                *flags, '-d', str(target), *map(str, inputs if test else source + inputs)], check=True)
        if not test:
            text = (ANDROID / 'DownloadRequests.kt').read_text(encoding='utf-8')
            with zipfile.ZipFile(target, 'a', zipfile.ZIP_DEFLATED) as jar:
                jar.writestr('row.txt', re.search(r'const val ROW = "([^"]+)"', text)[1])
                jar.write(ICON, 'icon.png')
                for file in (HERE / 'resources').iterdir():
                    jar.write(file, file.name)


def prepare(platform):
    win = platform == 'windows'
    root = OUT / platform / 'YouKach'
    root.mkdir(exist_ok=True, parents=True)
    lib, bin_dir = root / 'lib', root / 'bin'
    for folder in (lib, bin_dir, root / 'licenses'):
        folder.mkdir(exist_ok=True)
    zulu = artifact(next(key for key in LOCK if key.startswith('zulu') and ('win_x64' in key) == win))
    if not (root / 'runtime').exists():
        if win:
            with zipfile.ZipFile(zulu) as z:
                z.extractall(root)
        else:
            with tarfile.open(zulu) as z:
                z.extractall(root, filter='data')
        next(root.glob('zulu*')).rename(root / 'runtime')
    for jar in libraries():
        if not jar.name.startswith('javafx-'):
            shutil.copyfile(jar, lib / jar.name)
    shutil.copyfile(ICON, root / 'YouKach.png')
    shutil.copytree(ROOT / 'licenses', root / 'licenses', dirs_exist_ok=True)
    ext = '.exe' if win else ''
    def put(stream, name):
        path = bin_dir / (name + ext)
        with stream, path.open('wb') as dst:
            shutil.copyfileobj(stream, dst)
        path.chmod(0o755)
    put(artifact('yt-dlp' + ('.exe' if win else '_linux')).open('rb'), 'yt-dlp')
    with zipfile.ZipFile(artifact('deno-x86_64-' + ('pc' if win else 'unknown'))) as z:
        put(z.open('deno' + ext), 'deno')
    suffix = '-win64-gpl.zip' if win else '-linux64-gpl.tar.xz'
    archive, = [key for key in LOCK if key.startswith('ffmpeg-') and key.endswith(suffix)]
    ffmpeg = artifact(archive)
    name = archive.removesuffix('.zip' if win else '.tar.xz')
    if win:
        with zipfile.ZipFile(ffmpeg) as z:
            for tool in ('ffmpeg', 'ffprobe'):
                put(z.open(name + '/bin/' + tool + ext), tool)
            (root / 'licenses/FFmpeg.txt').write_bytes(z.read(name + '/LICENSE.txt'))
        launcher(root)
    else:
        with tarfile.open(ffmpeg, 'r|xz') as z:
            for member in z:
                if member.name in (name + '/bin/ffmpeg', name + '/bin/ffprobe'):
                    put(z.extractfile(member), Path(member.name).name)
                elif member.name == name + '/LICENSE.txt':
                    (root / 'licenses/FFmpeg.txt').write_bytes(z.extractfile(member).read())
        for file in (HERE / 'linux').iterdir():
            shutil.copyfile(file, root / file.name)
            (root / file.name).chmod(0o755)


def launcher(root):
    # The Go toolchain cross-compiles only the small Windows GUI launcher.
    folder = OUT / 'launcher'
    folder.mkdir(exist_ok=True)
    shutil.copyfile(HERE / 'windows/main.go', folder / 'main.go')
    native = os.name == 'nt'
    go = 'go' if native else str(CACHE / 'go/bin/go')
    if not native and not Path(go).exists():
        with tarfile.open(artifact('go1.')) as z:
            z.extractall(CACHE, filter='data')
    resource = CACHE / ('go-winres.exe' if native else 'go-winres')
    if not resource.is_file():
        sp.run([go, 'install', 'github.com/tc-hib/go-winres@v0.3.3'],
               env=dict(os.environ, GOBIN=str(CACHE)), check=True)
    windows_version = VERSION + '.0.0'
    sp.run([str(resource), 'simply', '--arch', 'amd64', '--manifest', 'gui', '--icon', str(ICON),
            '--product-name', 'YouKach', '--file-description', 'YouKach',
            '--file-version', windows_version, '--product-version', windows_version],
           cwd=folder, check=True)
    sp.run([go, 'build', '-trimpath', '-ldflags=-H=windowsgui -s -w', '-o', str(root / 'YouKach.exe'), '.'],
           cwd=folder, env=dict(os.environ, GOOS='windows', GOARCH='amd64', GO111MODULE='off', CGO_ENABLED='0'), check=True)


def package(platform):
    root = OUT / platform / 'YouKach'
    if not (root / 'runtime').is_dir():
        prepare(platform)
    target_jar = root / 'lib/youkach.jar'
    if not target_jar.is_file() or not filecmp.cmp(OUT / 'youkach.jar', target_jar, shallow=False):
        shutil.copyfile(OUT / 'youkach.jar', target_jar)
    shutil.copyfile(HERE / 'README.md', root / 'README.txt')
    shutil.copyfile(HERE / 'THIRD-PARTY.md', root / 'THIRD-PARTY.md')
    shutil.copytree(HERE / 'licenses', root / 'licenses', dirs_exist_ok=True)
    shutil.copyfile(HERE / 'artifacts.lock', root / 'licenses/artifacts.lock')
    name = OUT / f'YouKach-{VERSION}-{platform}-x64'
    if platform == 'windows':
        target = Path(str(name) + '.zip')
        with zipfile.ZipFile(target, 'w', compression=zipfile.ZIP_DEFLATED, compresslevel=5) as z:
            for file in root.rglob('*'):
                if file.is_file():
                    z.write(file, file.relative_to(root.parent))
    else:
        target = Path(str(name) + '.tar.gz')
        with tarfile.open(target, 'w:gz', compresslevel=5) as z:
            z.add(root, 'YouKach')
    with target.open('rb') as binary:
        print(hashlib.file_digest(binary, 'sha256').hexdigest(), target.name)


if __name__ == '__main__':
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument('action', choices=['compile','prepare','package','all'])
    args.add_argument('platform', choices=['windows','linux'], nargs='?', default='windows')
    options = args.parse_args()
    CACHE.mkdir(parents=True, exist_ok=True)
    OUT.mkdir(exist_ok=True)
    if options.action in ('prepare', 'all'):
        prepare(options.platform)
    if options.action in ('compile', 'all'):
        compile_code()
    if options.action in ('package', 'all'):
        package(options.platform)
