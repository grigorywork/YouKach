"""Paginated fixture test of the actual Android engine's flat catalog template."""
import io
import json
import re
import sys
from unittest.mock import patch
from engine_check import ENGINE, ROOT

sys.path.insert(0, str(ENGINE))
from yt_dlp import YoutubeDL
from yt_dlp.extractor import gen_extractor_classes

TEMPLATE = re.search(r'const val ROW = "([^"]+)"',
    (ROOT / 'app/src/main/java/ru/youkach/app/DownloadRequests.kt').read_text()).group(1)
HANDLERS = list(gen_extractor_classes())


def handler(url):
    return next(ie.ie_key() for ie in HANDLERS if ie.suitable(url))


def run(url, expected, single):
    assert handler(url) == expected
    output = io.StringIO()
    options = dict(quiet=True, no_warnings=True, cachedir=False, skip_download=True,
                   simulate=True, extract_flat='in_playlist', lazy_playlist=True,
                   noplaylist=False, forceprint={'video': [TEMPLATE]}, outtmpl={'default': '%(id)s'})
    with patch('sys.stdout', output), YoutubeDL(options) as engine:
        extractor = engine.get_info_extractor(expected)
        with patch.object(engine, 'urlopen', side_effect=AssertionError('unexpected network')):
            if expected.startswith('Rutube'):
                ids = ['a'*32, 'b'*32]
                pages = [dict(results=[dict(id=i, title='Demo', video_url=f'https://rutube.ru/video/{i}/')],
                              has_next=n==0, next='https://rutube.ru/fixture?page=2') for n,i in enumerate(ids)]
                with patch.object(extractor, '_download_json', side_effect=pages) as fetch:
                    engine.extract_info(url)
            elif expected == 'VKUserVideos':
                ids = ['-42_123', '-42_456']
                def payload(method, page, data):
                    assert data['section']=='uploaded' and page=='-42'
                    assert data['offset'] in (0,1)
                    return [{'uploaded':dict(list=[[-42,[123,456][data['offset']]]],count=1,total=2)}]
                with patch.object(extractor, '_download_webpage', return_value='var newCur = {"oid": -42};'), \
                     patch.object(extractor, '_download_payload', side_effect=payload) as fetch:
                    engine.extract_info(url)
            else:
                ids = ['a'*24,'b'*24]
                pages = [dict(items=[dict(id=i, link='https://dzen.ru/video/watch/'+i, title='Demo')],
                              more={'link':'https://dzen.ru/fixture?next_page_id=2'} if n==0 else {})
                         for n,i in enumerate(ids)]
                ssr = {'exportResponse':dict(feedData=pages[0], channel={'source':{'title':'Demo'}})}
                with patch.object(extractor, '_fetch_ssr_data', return_value=('fixture', ssr)), \
                     patch.object(extractor, '_download_json', return_value=pages[1]) as fetch:
                    engine.extract_info(url)
    assert fetch.call_count == (1 if expected == 'ZenYandexChannel' else 2)
    rows = [json.loads(line) for line in output.getvalue().splitlines() if line.startswith('{')]
    assert [row['id'] for row in rows] == ids, rows
    assert all(handler(row['url'])==single for row in rows)
    return dict(pages=2, rows=len(rows), single=single)


if __name__ == '__main__':
    cases = [('https://rutube.ru/plst/12/', 'RutubePlaylist', 'Rutube'),
             ('https://rutube.ru/channel/42/', 'RutubeChannel', 'Rutube'),
             ('https://rutube.ru/channel/42/shorts/', 'RutubeChannel', 'Rutube'),
             ('https://rutube.ru/video/person/42/', 'RutubePerson', 'Rutube'),
             ('https://rutube.ru/tags/video/42/', 'RutubeTags', 'Rutube'),
             ('https://dzen.ru/id/'+'a'*24, 'ZenYandexChannel', 'ZenYandex'),
             ('https://vkvideo.ru/@demo?section=uploaded', 'VKUserVideos', 'VK')]
    print(json.dumps(dict(network=False, handlers={
        name + ('Shorts' if '/shorts/' in url else ''): run(url, name, single)
        for url,name,single in cases}),indent=2))
