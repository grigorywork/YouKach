"""Submit one public page per fixture to the Android parser. No redirects, media or stored HTML."""
import argparse
import re
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
import os
import json
import subprocess as sp
from platform_checks import ROOT, live

pages = {
    'ok_album': 'https://ok.ru/video/c43719662',
    'ok_group': 'https://ok.ru/video/g56162001158162',
    'mail_channel': 'https://my.mail.ru/corp/hitech/video',
    'mail_album': 'https://my.mail.ru/corp/hitech/video/725',
}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def mail_headers(url):
    # Only public HTTPS resources on the original provider. No body, cookies or redirects.
    try:
        address = urllib.parse.urlparse(url)
        if address.scheme != 'https' or not re.fullmatch(r'(?:[a-z0-9-]+\.)+mail\.ru', address.netloc):
            return {'status': 'skipped'}
        opener = urllib.request.build_opener(NoRedirect())
        with opener.open(urllib.request.Request(url, method='HEAD'), timeout=8) as response:
            return dict(status=response.status, video=response.headers.get_content_maintype() == 'video',
                        known_length=int(response.headers.get('Content-Length', 0)) > 0)
    except urllib.error.HTTPError as error:
        return {'status': error.code}
    except (OSError, ValueError):
        return {'status': 'unavailable'}


def main(sample=False, limit=False):
    sample = sample or limit
    selector = (ROOT / 'app/build/qa/selector-720.txt').read_text().strip() if limit else None
    cache = Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle'))/'caches/modules-2/files-2.1'
    libs = ['kotlin-stdlib-2.1.21.jar','json-20250107.jar','jackson-core-2.18.3.jar',
            'kotlinx-coroutines-core-jvm-1.10.2.jar']
    out = ROOT/'.gradle/public-check'
    out.mkdir(exist_ok=True,parents=True)
    cp = os.pathsep.join(map(str,[ROOT/'app/build/tmp/kotlin-classes/debug',out,
                                  *(next(cache.rglob(name)) for name in libs)]))
    sp.run(['javac','-cp',cp,'-d',str(out),str(ROOT/'qa/PublicPageCheck.java')],check=True)
    report = {}
    for case, url in pages.items():
        page=sp.run(['curl','-s','--max-time','20','--max-filesize','3145728',
                     '--write-out','%{http_code}',url],capture_output=True, timeout=25)
        status=page.stdout[-3:].decode(errors='ignore')
        result = report[case] = dict(http=status)
        if page.returncode or status!='200':
            result['unavailable']=True
            continue
        command = ['java', '-cp', cp, 'PublicPageCheck', url]
        if sample:
            command.append('--sample')
        parsed = json.loads(sp.check_output(command, input=page.stdout[:-3], timeout=30))
        candidates = parsed.pop('candidates', [])
        result.update(parsed)
        if sample:
            kwargs = {}
            if limit and case.startswith('mail_'):
                args = (ROOT / 'app/build/qa/mail-https.txt').read_text().splitlines()
                if args != ['--replace-in-metadata', 'video:url', '^http://', 'https://',
                            '--replace-in-metadata', 'video:protocol', '^http$', 'https']:
                    raise ValueError('Unexpected Mail.ru options')
                kwargs = dict(extra=args, probe=mail_headers)
            key = 'first_last_720' if limit else 'first_last_metadata'
            result[key] = [live(candidate, False, selector, **kwargs) for candidate in candidates]
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sample', action='store_true',
                        help='Check metadata of the first and last validated row of each page without downloading.')
    parser.add_argument('--limit-720', action='store_true',
                        help='Sample both rows with Android 720p selection and check HTTPS headers on Mail.ru.')
    args = parser.parse_args()
    print(json.dumps(main(args.sample, args.limit_720), indent=2))
