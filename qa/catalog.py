"""Model a channel with three tabs to check flat, lazy yt-dlp row streaming."""
import json
import subprocess as sp
import sys
import tempfile
from pathlib import Path
from urllib.parse import quote
from engine_check import ENGINE
from timed_audit import ROOT

def video(i):
    return {'_type':'url', 'id':f'v{i:010d}', 'url':f'http://127.0.0.1:1/{i}',
            'title':f'Ролик {i}', 'duration':17+i, 'availability':'public'}
def listing(title, rows):
    return {'_type':'playlist', 'title':title, 'id':title, 'entries':rows,
            'webpage_url':'http://127.0.0.1:1/channel/'+quote(title), 'extractor':'generic','extractor_key':'Generic'}
def run():
    data=listing('Канал',[listing('Видео',[video(1),video(2)]),
                           listing('Shorts',[video(3),video(1)]),listing('Эфиры',[video(4)])])
    with tempfile.TemporaryDirectory(dir=ROOT/'.gradle') as tmp:
        f=Path(tmp)/'info.json'
        f.write_text(json.dumps(data))
        command=[sys.executable,str(ENGINE),'--ignore-config','--no-cache-dir','--no-clean-info-json',
                 '--yes-playlist','--flat-playlist','--lazy-playlist','--skip-download',
                 '--print','%(.{id,title,duration,playlist_title,availability,live_status})j',
                 '--load-info-json',str(f)]
        lines=sp.check_output(command,text=True,timeout=30).splitlines()
    rows=[json.loads(line) for line in lines]
    assert [row['id'] for row in rows] == [video(i)['id'] for i in [1,2,3,1,4]], rows
    return {'tabs':list(dict.fromkeys(x['playlist_title'] for x in rows)),
            'rows':len(rows),'unique':len({row['id'] for row in rows})}

if __name__=='__main__': print(json.dumps(run(),ensure_ascii=False,indent=2))
