"""Offline workloads for the 1.0.2 audit. Use only a dedicated emulator."""
from cycle102 import LOCAL, ROOT
from endurance import media, formats, run, test_device, unit
from pathlib import Path
from verify_release import verify
from video_sites import check_handlers
import json
import sys

def audit(index,folder,build):
    cases=['media','signatures','formats','debug','handlers','release','scale']
    if build != 'original':
        cases += ['mixed']
    if (LOCAL/'device').is_file():
        cases+=['QueueProbe','FolderProbe','EngineProbe','CatalogProbe','InputProbe','HistoryProbe']
    if (LOCAL/'device').is_file() and (LOCAL/'playback-ready').is_file():
        cases+=['PlayerProbe','LibraryProbe']
    case=cases[index%len(cases)]
    if case.endswith('Probe'):
        if case in ('InputProbe','PlayerProbe','LibraryProbe'):
            run('adb','shell','input','keyevent','KEYCODE_WAKEUP')
            run('adb','shell','wm','dismiss-keyguard')
        data=test_device(case)
    elif case=='media':
        data=media(index//len(cases))
    elif case=='signatures':
        actual=verify(folder)
        assert actual==json.loads((ROOT/'verification/1.0.2/release.json').read_text())
        data=len(actual)
    elif case=='formats':
        data=formats()
    elif case in ('debug','release'):
        data=unit(case)
    elif case=='handlers':
        data=check_handlers()
    elif case=='mixed':
        from compare102 import profile
        count=(1000,2500,5000,10000,25000)[(index//len(cases))%5]
        mixed=profile(build,count,7,index)
        data=dict(rows=count,seed=index,checks={k:v['result'] for k,v in mixed.items()})
    elif case=='scale':
        count=(1000,2500,5000,10000,25000,50000)[(index//len(cases))%6]
        result=json.loads(run('bash','qa/measure.sh',str(count),'15'))
        assert result['parse_rows']['result']==result['parse_links']['result']==count
        data=dict(rows=count)
    return dict(name=case,build=build,result=data)

if __name__=='__main__':
    stage, index, folder=sys.argv[1:]
    build=(LOCAL/'build').read_text().strip()
    if stage=='audit':
        result=audit(int(index),Path(folder),build)
    else:
        from compare102 import pair
        result=pair(int(index),build)
    print(json.dumps(result))
