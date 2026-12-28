"""Bundle the same verified Linux application for system-wide installation on Fedora."""
import argparse
from hashlib import file_digest
from pathlib import Path
import shutil
import subprocess as sp
import tempfile

HERE = Path(__file__).resolve().parent


def package(root, dest, staging=None):
    root, dest = root.resolve(), dest.resolve()
    dest.mkdir(parents=True, exist_ok=True)
    for name in ('YouKach','lib/youkach.jar','runtime/bin/java','YouKach.png','licenses/artifacts.lock',
                 'bin/ffmpeg','bin/ffprobe','bin/deno','bin/yt-dlp'):
        if not (root/name).is_file():
            raise ValueError(f'Missing {name}')
    for file in root.rglob('*'):
        if file.is_symlink() and (file.readlink().is_absolute() or not file.resolve(strict=True).is_relative_to(root)):
            raise ValueError(f'Unexpected external symlink {file}')
        if file.name == 'probe.jar' or file.suffix in ('.jks','.apk','.keystore','.p12'):
            raise ValueError(f'Unexpected payload file {file}')
    desktop = HERE/'youkach.desktop'
    sp.run(['desktop-file-validate',str(desktop)],check=True)
    with tempfile.TemporaryDirectory(dir=staging) as tmp:
        # Keep the source tree read-only. Work and output directories can be on different volumes.
        sp.run(['rpmbuild','-bb','--define',f'_topdir {Path(tmp).resolve()}',
                '--define','_binary_payload w6T2.zstdio','--define',f'yk_root {root}',
                '--define',f'yk_desktop {desktop}',str(HERE/'youkach.spec')],check=True)
        rpm, = (Path(tmp)/'RPMS/x86_64').glob('youkach-*.rpm')
        database = Path(tmp)/'rpmdb'
        database.mkdir()
        sp.run(['rpmdb','--dbpath',str(database),'--initdb'],check=True)
        sp.run(['rpmkeys','--dbpath',str(database),'--checksig',str(rpm)],check=True)
        result = dest/rpm.name
        shutil.copyfile(rpm, result)
    with result.open('rb') as binary:
        print(file_digest(binary,'sha256').hexdigest(),result.name)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root',type=Path,default=HERE.parent/'build/linux/YouKach')
    parser.add_argument('--dest',type=Path,default=HERE.parent/'build')
    parser.add_argument('--staging',type=Path)
    args = parser.parse_args()
    package(args.root,args.dest,args.staging)
