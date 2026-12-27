"""Compare TLS trust sources on identical public metadata requests. Never disable verification."""
import json
import os
from pathlib import Path
import subprocess as sp
import sys
from platform_checks import cases, failure, ROOT

sys.path.insert(0,str(ROOT / 'desktop'))
from build import artifact, CACHE


def trial(tool, url, env, system):
    opts = ['--compat-options','no-certifi'] if system else []
    try:
        job = sp.run([tool, '--ignore-config', '--no-plugin-dirs', '--no-cache-dir',
                      '--no-playlist', '--skip-download', '--simulate', '--no-warnings',
                      '--socket-timeout','8','--retries','0','--extractor-retries','0',
                      '--dump-single-json', *opts, '--',url],
                     env=env,stdin=sp.DEVNULL, capture_output=True,timeout=40)
    except sp.TimeoutExpired:
        return 'timeout'
    if not job.returncode:
        return 'metadata' if json.loads(job.stdout).get('formats') else 'empty'
    message = job.stderr.lower()
    if b'unable to get local issuer' in message:
        return 'issuer_missing'
    if b'certificate has expired' in message:
        return 'expired'
    return failure(job.stderr)


def check():
    CACHE.mkdir(parents=True,exist_ok=True)
    windows = os.name == 'nt'
    tool = artifact('yt-dlp.exe' if windows else 'yt-dlp_linux')
    variants = {'system': (os.environ,True), 'bundled': (os.environ,False)}
    if not windows:
        tool.chmod(0o700)
        path=Path('/etc/ssl/certs/ca-certificates.crt')
        assert path.is_file() and os.access(path,os.R_OK)
        variants['explicit_system_bundle'] = (dict(os.environ,SSL_CERT_FILE=str(path)),True)
    rows = cases()
    for site in ('RUTUBE','VK Видео','Mail.ru'):
        url=rows[site]['video'][1]
        print('YKTrust '+json.dumps(dict(site=site,media=False,
              results={key:trial(tool,url,*opts) for key,opts in variants.items()}),ensure_ascii=False),flush=True)


if __name__ == '__main__':
    check()
