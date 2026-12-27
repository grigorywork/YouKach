"""One bounded metadata pass with the desktop runtime. No media downloads."""
from pathlib import Path
import tempfile
import subprocess as sp
import os
import sys
from build import ROOT, OUT

sys.path.insert(0,str(ROOT / 'qa'))
from platform_checks import cases, FIXTURES
from public_pages import pages

def inputs():
    seen = set()
    for platform, examples in cases().items():
        for key, (_, url) in examples.items():
            seen.add(url)
            yield platform + '/' + key, url
    for i, line in enumerate(FIXTURES.read_text(encoding='utf-8').splitlines(),1):
        _, platform, url, _ = line.split('\t')
        if url not in seen:
            seen.add(url)
            yield platform + '/fixture-' + str(i), url
    yield from pages.items()


if __name__ == '__main__':
    platform = 'windows' if os.name == 'nt' else 'linux'
    app = OUT / platform / 'YouKach'
    with tempfile.TemporaryDirectory() as work:
        (Path(work) / 'links.tsv').write_text(''.join(f'{key}\t{url}\n' for key,url in inputs()), encoding='utf-8')
        java = app / ('runtime/bin/java.exe' if os.name=='nt' else 'runtime/bin/java')
        sp.run([str(java),'-Xmx384m','-cp',os.pathsep.join([str(OUT/'probe.jar'),'lib/*']),
                'ru.youkach.app.SitesKt',work,str(OUT / ('sites-' + platform + '.json'))],cwd=app,check=True)
