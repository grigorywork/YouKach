"""Feed the exact selector emitted by the Kotlin suite into the bundled engine, offline."""
from pathlib import Path
from engine_check import ENGINE
from timed_audit import ROOT
import json
import subprocess as sp
import sys
import tempfile

def sample(portrait, separated):
    dim = [(640,360),(1280,720),(1920,1080)]
    clip = dict(id='sample', title='Quality test', extractor='generic', extractor_key='Generic',
                webpage_url='http://127.0.0.1:1/sample')
    formats=[]
    if separated:
        formats.append(dict(format_id='a',url='http://127.0.0.1:1/audio.m4a',ext='m4a',acodec='mp4a',vcodec='none'))
    for w,h in dim:
        formats.append(dict(format_id=str(h), width=h if portrait else w, height=w if portrait else h,
                            ext='mp4', url=f'http://127.0.0.1:1/video{h}.mp4', vcodec='avc1',
                            acodec='none' if separated else 'mp4a'))
    clip['formats']=formats
    return clip

def select(portrait, separated):
    selector = (ROOT/'app/build/qa/selector-720.txt').read_text()
    with tempfile.TemporaryDirectory(dir=ROOT/'.gradle') as tmp:
        path=Path(tmp)/'test.json'
        path.write_text(json.dumps(sample(portrait,separated)))
        cmd=[sys.executable,str(ENGINE),'--ignore-config','--no-cache-dir','--simulate','--no-warnings',
             '--load-info-json',str(path),'-f',selector,'--print','format_id']
        value=sp.check_output(cmd,text=True,timeout=30).strip()
    return dict(portrait=portrait,separateAudio=separated,selected=value,
                correct=value==('720+a' if separated else '720'))

if __name__=='__main__':
    report=[select(p,a) for p in (False,True) for a in (True,False)]
    print(json.dumps(report,indent=2))
    if not all(item['correct'] for item in report):sys.exit(1)
