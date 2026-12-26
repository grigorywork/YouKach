"""Exercise the bundled public feed extractors with synthetic responses and no HTTP."""
import io
import json
import re
import sys
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'app/src/main/res/raw/ytdlp'))
from yt_dlp import YoutubeDL
from yt_dlp.extractor import gen_extractor_classes

SOURCE = ROOT / 'app/src/main/java/ru/youkach/app/DownloadRequests.kt'
ROW = re.search(r'const val ROW = "([^"]+)"', SOURCE.read_text()).group(1)
TIKTOK = 'https://www.tiktok.com/@demo'
INSTAGRAM = 'https://www.instagram.com/'
COLLECTION = TIKTOK + '/collection/Sample-7200000000000000001'


def tiktok_fixture(user):
    profile = {'stats': {'videoCount': 2}, 'user': {'secUid': 'sample'}}
    data = {'__DEFAULT_SCOPE__': {'webapp.user-detail': {'userInfo': profile}}}
    page = '<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">' + json.dumps(data) + '</script>'
    author = 'demo' if user else 'another.author'
    videos = [
        dict(id=str(7200000000000000100 + n), desc=f'Example {n}', createTime=1700000000 - n,
             author={'uniqueId': author}, video={'duration': 8 + n}) for n in range(2)]
    pages = [{'itemList': [item], 'hasMorePrevious' if user else 'hasMore': n == 0}
             for n, item in enumerate(videos)]
    expected = [(item['id'], f'https://www.tiktok.com/@{author}/video/{item["id"]}') for item in videos]
    return page, pages, expected


def instagram_fixture(user):
    profile = {'ProfilePage': [{'graphql': {'user': {'id': '123'}}}]}
    tag = {'TagPage': [{'graphql': {'hashtag': {'name': 'demo'}}}]}
    data = {'config': {'csrf_token': 'sample'}, 'entry_data': profile if user else tag}
    page = '<script>window._sharedData = ' + json.dumps(data) + ';</script>'
    key, timeline = ('user', 'edge_owner_to_timeline_media') if user else ('hashtag', 'edge_hashtag_to_media')
    pages, expected = [], []
    for n in range(2):
        code = f'Sample_{n}'
        image = dict(__typename='GraphImage', shortcode=f'Image_{n}', is_video=False)
        video = dict(__typename='GraphVideo', shortcode=code, title=f'Example {n}', video_duration=8 + n)
        media = {'edges': [{'node': image}, {'node': video}], 'page_info': {'has_next_page': n == 0, 'end_cursor': 'next'}}
        pages.append({'data': {key: {timeline: media}}})
        expected.append((code, f'https://instagram.com/p/{code}'))
    return page, pages, expected


def check():
    handlers = list(gen_extractor_classes())

    def selected(url):
        return next(ie.ie_key() for ie in handlers if ie.suitable(url))

    cases = [
        (TIKTOK, 'TikTokUser', 'TikTok', tiktok_fixture(True)),
        (COLLECTION, 'TikTokCollection', 'TikTok', tiktok_fixture(False)),
        (INSTAGRAM + 'example.user/', 'InstagramUser', 'Instagram', instagram_fixture(True)),
        (INSTAGRAM + 'explore/tags/demo/', 'InstagramTag', 'Instagram', instagram_fixture(False)),
    ]
    report = {}
    for url, name, single, (page, pages, expected) in cases:
        assert selected(url) == name
        output = io.StringIO()
        options = dict(quiet=True, no_warnings=True, cachedir=False, skip_download=True, simulate=True,
                       extract_flat='in_playlist', lazy_playlist=True, noplaylist=False,
                       forceprint={'video': [ROW]}, outtmpl={'default': '%(id)s'})
        with patch('sys.stdout', output), YoutubeDL(options) as engine:
            handler = engine.get_info_extractor(name)
            with patch.object(engine, 'urlopen', side_effect=AssertionError('unexpected network request')), \
                    patch.object(handler, '_download_webpage', return_value=page), \
                    patch.object(handler, '_download_json', side_effect=pages) as fetch:
                engine.extract_info(url)
        assert fetch.call_count == len(pages)
        rows = [json.loads(line) for line in output.getvalue().splitlines() if line.startswith('{')]
        assert [(row['id'], row['url']) for row in rows] == expected, rows
        assert all(selected(row['url']) == single for row in rows)
        assert [row['duration'] for row in rows] == [8, 9]
        report[name] = dict(pages=len(pages), videos=len(rows), marked_working=handler.working())
    return dict(network=False, handlers=report)


if __name__ == '__main__':
    print(json.dumps(check(), indent=2))
