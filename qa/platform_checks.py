"""Bounded public metadata checks using the APK's bundled yt-dlp. No media downloads.

Run without arguments for local dispatch only or with --live for public checks.
Optional YOUKACH_SHORT holds a YouTube Shorts URL. The report contains no URLs,
film IDs, titles, user data or server responses. No third-party plugins or accounts.
"""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / 'app/src/main/res/raw/ytdlp'
FIXTURES = ROOT / 'app/src/test/resources/video-sites.tsv'
# Public examples from the bundled extractors' own fixtures.
COLLECTIONS = {
    'YouTube': {
        'channel': ('YoutubeTab', 'https://www.youtube.com/channel/UCTwECeGqMZee77BjdoYtI2Q/videos'),
        'playlist': ('YoutubeTab', 'https://www.youtube.com/playlist?list=PLt5yu3-wZAlSLRHmI1qNm0wjyVNWw1pCU'),
    },
    'VK Видео': {
        'channel': ('VKUserVideos', 'https://vkvideo.ru/@mobidevices'),
        'playlist': ('VKUserVideos', 'https://vkvideo.ru/playlist/-204353299_426'),
    },
    'RUTUBE': {
        'channel': ('RutubeChannel', 'https://rutube.ru/channel/639184/videos/'),
        'playlist': ('RutubePlaylist', 'https://rutube.ru/plst/308547/'),
        'shorts': ('RutubeChannel', 'https://rutube.ru/channel/25902603/shorts/'),
    },
    'Дзен': {
        'channel': ('ZenYandexChannel', 'https://dzen.ru/id/606fd806cc13cb3c58c05cf5'),
    },
    'Instagram': {
        'channel': ('InstagramUser', 'https://instagram.com/porsche'),
    },
    'TikTok': {
        'channel': ('TikTokUser', 'https://www.tiktok.com/@6820838815978423302'),
        'collection': ('TikTokCollection', 'https://www.tiktok.com/@imanoreotwe/collection/count-test-7371330159376370462'),
    },
}


# Additional URL forms beyond the first sample per single-video extractor.
VARIANTS = {
    'Яндекс Видео': {
        'video_preview': ('YandexVideoPreview', 'https://yandex.ru/video/preview/10682852472978372885'),
        'video_stream': ('YandexVideo', 'https://yandex.ru/portal/video?stream_id=v7a2dZ-v5mSI'),
    },
    'Яндекс Диск': {
        'video_disk360': ('YandexDisk', 'https://disk.360.yandex.ru/i/TM2xsIVsgjY4uw'),
        'video_public': ('YandexDisk', 'https://disk.yandex.ru/d/h3WAXvDS3Li3Ce'),
    },
    'TikTok': {
        'video_share': ('TikTok', 'https://www.tiktok.com/share/video/6742501081818877190'),
        'video_redirect': ('TikTokVM', 'https://www.tiktok.com/t/ZTRC5xgJp/'),
        'collection_encoded': ('TikTokCollection', 'https://www.tiktok.com/@imanoreotwe/collection/%F0%9F%98%82-7111887189571160875'),
    },
}


def cases():
    examples = {}
    seen = set()
    for line in FIXTURES.read_text().splitlines():
        key, platform, url, _ = line.split('\t')
        if key in seen:
            continue
        seen.add(key)
        site = examples.setdefault(platform, {})
        site['video' if not site else 'video_' + key] = (key, url)
    for platform, samples in VARIANTS.items():
        examples[platform].update(samples)
    for platform, catalog in COLLECTIONS.items():
        examples[platform].update(catalog)
    short = os.environ.get('YOUKACH_SHORT')
    if short:
        match = re.fullmatch(r'https://(?:www\.)?youtube\.com/shorts/([\w-]{11})(?:\?[^#\s]*)?', short, re.ASCII)
        if not match:
            raise ValueError('Expected a YouTube Shorts URL')
        examples['YouTube']['video_short'] = ('Youtube', 'https://www.youtube.com/watch?v=' + match[1])
    return examples


def failure(data):
    message = data.decode('utf-8', 'replace').lower()
    if 'tunnel connection failed' in message or 'proxyerror' in message:
        return 'proxy_refused'
    if 'certificate_verify_failed' in message:
        return 'tls_error'
    if 'timed out' in message or 'timeout' in message:
        return 'timeout'
    if 'temporary failure in name resolution' in message or 'name or service not known' in message:
        return 'dns_error'
    if 'network is unreachable' in message or 'connection reset' in message:
        return 'network_error'
    status = re.search(r'http error (\d{3})', message)
    if status:
        return 'http_' + status[1]
    if 'sign in' in message or 'login' in message:
        return 'account_requested'
    if 'unsupported url' in message or 'no suitable extractor' in message:
        return 'unsupported'
    if 'not available' in message or 'unavailable' in message:
        return 'unavailable'
    if 'cursor data' in message:
        return 'missing_channel_cursor'
    if 'unable to extract page id' in message:
        return 'missing_channel_id'
    if 'unable to download json' in message or 'failed to parse json' in message:
        return 'collection_json_error'
    if 'keyerror:' in message:
        return 'metadata_field_missing'
    if 'indexerror:' in message:
        return 'empty_metadata_array'
    if 'unable to extract' in message:
        return 'extraction_error'
    return 'metadata_error'


def live(url, collection, selector=None, *, extra=(), probe=None):
    opts = ['--yes-playlist', '--flat-playlist', '--lazy-playlist'] if collection else ['--no-playlist']
    if selector:
        opts.extend(['-f', selector, *extra])
    cmd = [sys.executable, str(ENGINE), '--ignore-config', '--no-plugin-dirs', '--no-cache-dir',
           '--use-extractors', 'default,-generic', '--simulate', '--skip-download', '--no-warnings',
           '--socket-timeout', '8', '--retries', '0', '--extractor-retries', '0',
           '--playlist-end', '2' if collection else '1', *opts, '--dump-json', '--', url]
    try:
        job = subprocess.run(cmd, capture_output=True, timeout=40, stdin=subprocess.DEVNULL)
    except subprocess.TimeoutExpired:
        return dict(status='timeout')
    if job.returncode:
        return dict(status=failure(job.stderr))
    try:
        rows = [json.loads(line) for line in job.stdout.splitlines() if line.strip()]
    except ValueError:
        return dict(status='bad_output')
    if not rows:
        return dict(status='empty')
    if collection:
        count = sum(bool(row.get('url') or row.get('id')) for row in rows)
        return dict(status='flat_entries' if count else 'empty', rows=count)
    formats = rows[0].get('formats') or []
    videos = sum(1 for f in formats if f.get('vcodec') != 'none' and not f.get('has_drm'))
    result = dict(status='metadata' if videos else 'no_clear_video_format', video_formats=videos)
    if selector and videos:
        selected = rows[0]
        result.update(selected_height=selected.get('height'), transport=selected.get('protocol'))
        if probe:
            result['file_headers'] = probe(selected.get('url') or '')
    return result


def vk_cards():
    """Compare extractor results with visible public links. Never follow redirects or run page scripts."""
    from html.parser import HTMLParser
    from http.client import HTTPSConnection

    class Cards(HTMLParser):
        def __init__(self):
            super().__init__()
            self.videos=set()
            self.video_list=False
            self.next_page=False

        def handle_starttag(self, tag, attrs):
            values=dict(attrs)
            if tag=='a' and (href:=values.get('href')):
                match=re.fullmatch(r'(?:https://(?:vkvideo\.ru|vk\.com))?/video(-?\d+_\d+)(?:\?.*)?',href)
                if match:
                    self.videos.add(match[1])
            if tag in ('a','link') and values.get('rel')=='next':
                self.next_page=True

        def handle_data(self,data):
            if '"ItemList"' in data and '"VideoObject"' in data:
                self.video_list=True

    result={}
    for kind,(_,url) in COLLECTIONS['VK Видео'].items():
        conn=HTTPSConnection('vkvideo.ru',timeout=10)
        value=result[kind]={}
        try:
            assert url.startswith('https://vkvideo.ru/')
            conn.request('GET',url.removeprefix('https://vkvideo.ru'),headers={'Accept':'text/html'})
            response=conn.getresponse()
            value['status']=response.status
            if response.status==200 and response.headers.get_content_type()=='text/html':
                limit=3*1024*1024
                body=response.read(limit+1)
                parser=Cards()
                parser.feed(body[:limit].decode('utf-8','replace'))
                value.update(truncated=len(body)>limit,visible_links=len(parser.videos),structured_list=parser.video_list,
                             next_page=parser.next_page)
        except Exception as error:
            value['error']=type(error).__name__
        finally:
            conn.close()
    return dict(downloaded_media=False,public_pages=result)


def check(use_network):
    sys.path.insert(0, str(ENGINE))
    from yt_dlp.extractor import gen_extractor_classes
    handlers = list(gen_extractor_classes())
    sites = {}
    todo = []
    for platform, samples in cases().items():
        site = sites[platform] = {}
        for kind, (key, url) in samples.items():
            handler = next(ie for ie in handlers if ie.suitable(url))
            if handler.ie_key() != key or key == 'Generic':
                raise ValueError(f'Unexpected handler on {platform}/{kind}: {handler.ie_key()}')
            result = site[kind] = dict(handler=key, marked_working=handler.working(), status='not_run')
            if use_network:
                todo.append((result, url, not kind.startswith('video')))
        for kind in ('channel', 'playlist'):
            if kind not in site:
                site[kind] = dict(status='no_bundled_test_case')
    with ThreadPoolExecutor(max_workers=2) as pool:
        jobs = [(entry, pool.submit(live, url, collection)) for entry, url, collection in todo]
        for entry, job in jobs:
            entry.update(job.result())
    return dict(utc=datetime.now(timezone.utc).isoformat(timespec='seconds'), live=use_network,
                downloaded_media=False, collection_sample_limit=2, metadata_attempts=len(todo),
                status_counts=Counter(item['status'] for site in sites.values() for item in site.values()),
                platforms=sites)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--live', action='store_true')
    print(json.dumps(check(parser.parse_args().live), indent=2, ensure_ascii=False))
