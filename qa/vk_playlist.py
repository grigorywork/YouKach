"""Use the bundled VK extractor and the app's output template with local, paginated responses."""
import io
import json
import re
import sys
from unittest.mock import patch
from engine_check import ENGINE, ROOT

sys.path.insert(0, str(ENGINE))
from yt_dlp import YoutubeDL
from yt_dlp.extractor.vk import VKIE, VKUserVideosIE

def check():
    source = (ROOT / 'app/src/main/java/ru/youkach/app/DownloadRequests.kt').read_text()
    template = re.search(r'const val ROW = "([^"]+)"', source).group(1)
    ids = [[-901, 15], [702, 67], [-901, 15], [-12345, 6789]]
    offsets = []
    def payload(method, page, data):
        assert method == 'al_video' and page == '-901' and data['section'] == 'playlist_45'
        offset = data['offset']
        offsets.append(offset)
        assert offset in (0, 2)
        return [{'playlist_45': {'list': ids[offset:offset+2], 'count': 2, 'total': len(ids)}}]

    out = io.StringIO()
    options = dict(quiet=True, cachedir=False, nocheckcertificate=False, skip_download=True,
                   simulate=True, extract_flat='in_playlist', lazy_playlist=True, noplaylist=False,
                   forceprint={'video': [template]}, outtmpl={'default': '%(id)s'})
    url = 'https://vkvideo.ru/playlist/-901_45'
    assert VKUserVideosIE.suitable(url) and not VKIE.suitable(url)
    assert VKUserVideosIE.suitable('https://vk.com/video/playlist/-901_45')
    with patch('sys.stdout', out), YoutubeDL(options) as engine:
        handler = engine.get_info_extractor(VKUserVideosIE.ie_key())
        webpage = '<h1 class="VideoInfoPanel__title">VK Playlist</h1>'
        with patch.object(engine, 'urlopen', side_effect=AssertionError('unexpected network request')), \
             patch.object(handler, '_download_webpage', return_value=webpage), \
             patch.object(handler, '_download_payload', side_effect=payload):
            engine.extract_info(url)
    rows = [json.loads(line) for line in out.getvalue().splitlines() if line.startswith('{')]
    assert offsets == [0, 2]
    assert [row['id'] for row in rows] == [f'{user}_{video}' for user, video in ids]
    assert all(row['playlist_title'] == 'VK Playlist' for row in rows)
    assert all(VKIE.suitable(f"https://vkvideo.ru/video{row['id']}") for row in rows)
    return dict(handler=handler.IE_NAME, network=False, offsets=offsets, rows=len(rows),
                unique=len({r['id'] for r in rows}), video_handler=VKIE.IE_NAME)

if __name__ == '__main__':
    print(json.dumps(check(), indent=2))
