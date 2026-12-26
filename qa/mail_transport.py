"""Verify the bundled MailRu extractor up to HttpFD's request boundary, entirely offline.

Run DownloadRequestsTest first to generate app/build/qa/mail-https.txt.
"""
import io
import json
from pathlib import Path
import sys
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'app/src/main/res/raw/ytdlp'))
from yt_dlp import YoutubeDL, parse_options
from yt_dlp.downloader.http import HttpFD
from yt_dlp.extractor.mailru import MailRuIE

PAGE = 'https://my.mail.ru/video/embed/123456789'
AUTO = 'bv[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv+ba/b'
BASE = ['--ignore-config', '--no-plugin-dirs', '--no-cache-dir', '--no-warnings', '--quiet',
        '--no-playlist', '--retries', '0']


class RequestCaptured(BaseException):
    """Stop before network I/O without invoking yt-dlp's retry or re-extraction paths."""


def media_path(key):
    return f'cdn.example.invalid/files/A%20B/{key}.mp4?part=1&x=a%2Bb%3D%3D&part=2&ref=http://test.invalid/'


def inspect_cache():
    # Use the same JSON that inspection returns, including the originally selected format.
    options = parse_options([*BASE, '--dump-single-json', '--skip-download', PAGE])
    out = io.StringIO()
    with patch('sys.stdout', out), YoutubeDL(options.ydl_opts) as engine:
        assert engine.download(options.urls) == 0
    return out.getvalue()


def exercise(flags, scheme, keys, selector, target, cached, expected_scheme='https'):
    videos = [dict(key=key, url=f'{scheme}://{media_path(key)}') for key in keys]
    payload = dict(videos=videos, author={}, meta=dict(accId=123, itemId=9, title='Sample.mp4'))
    args = [*BASE, '--no-simulate', '-o', '-', *flags]
    if selector:
        args += ['-f', selector]
    args += ['--load-info-json', '-'] if cached else [PAGE]
    options = parse_options(args)
    with patch.object(MailRuIE, '_download_json', return_value=payload) as metadata, \
            patch.object(YoutubeDL, 'urlopen', side_effect=AssertionError('unexpected network request')):
        snapshot = inspect_cache() if cached else ''
        if cached:
            original = json.loads(snapshot)
            assert all(f['url'].startswith(scheme + '://') for f in original['formats'])
        with YoutubeDL(options.ydl_opts) as engine, patch('sys.stdin', io.StringIO(snapshot)), \
                patch.object(HttpFD, 'real_download', autospec=True, side_effect=HttpFD.real_download) as downloader, \
                patch.object(engine, 'urlopen', side_effect=RequestCaptured) as network:
            try:
                if cached:
                    engine.download_with_info_file(options.options.load_info_filename)
                else:
                    engine.download(options.urls)
            except RequestCaptured:
                pass
            assert metadata.call_count == 1, 'cached requests must not re-extract the source'
            assert downloader.call_count == network.call_count == 1
            info = downloader.call_args.args[2]
            expected = f'{expected_scheme}://{media_path(target)}'
            assert info['format_id'] == target
            assert info['protocol'] == expected_scheme
            assert info['url'] == network.call_args.args[0].url == expected


def check():
    flags = (ROOT / 'app/build/qa/mail-https.txt').read_text().splitlines()
    assert flags.count('--replace-in-metadata') == 2
    cases = [('manual', ['360p', '720p'], '360p', '360p'),
             ('automatic', ['360p', '720p'], AUTO, '720p'),
             ('default_key', ['default'], AUTO, 'default'),
             ('manual_default', ['default'], 'default', 'default'),
             ('default_selector', ['360p', '720p'], None, '720p')]
    exercise([], 'http', ['default'], AUTO, 'default', False, expected_scheme='http')
    report = []
    for case, keys, selector, target in cases:
        for cached in (False, True):
            for scheme in ('http', 'https'):
                exercise(flags, scheme, keys, selector, target, cached)
                report.append(dict(case=case, cached=cached, input=scheme, request='https'))
    return dict(network=False, downloader='HttpFD', unmodified_control='http', path_and_query_preserved=True,
                checks=len(report), cases=report)


if __name__ == '__main__':
    print(json.dumps(check(), indent=2))
