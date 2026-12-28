"""Read back the manifest from each signed update APK, including merged permissions."""
import json
from pathlib import Path
import re
import subprocess as sp
import sys
from launcher import launcher_report
from verify_release import inspect, ARCHES

EXPECTED = {'INTERNET','WRITE_EXTERNAL_STORAGE','POST_NOTIFICATIONS',
            'FOREGROUND_SERVICE','FOREGROUND_SERVICE_DATA_SYNC'}

def storage_policy(apk, manifest, provider):
    """Inspect what the release actually references, even after resource path shortening."""
    resources = sp.check_output(['aapt2', 'dump', 'resources', str(apk)], text=True)

    def compiled(name, owner, attribute):
        resource, path = re.search(
            rf'(?m)^\s*resource (0x[0-9a-f]+) xml/{name}\s*\n\s*\(\) \(file\) (\S+)', resources
        ).groups()
        assert re.search(rf'android:{attribute}\(.*?\)=@{resource}$', owner, re.M), name
        return sp.check_output(['aapt', 'dump', 'xmltree', str(apk), path], text=True)

    assert '"ru.youkach.app.files"' in provider and '"android.support.FILE_PROVIDER_PATHS"' in provider
    paths = compiled('paths', provider, 'resource')
    assert re.findall(r'^\s*E: (\S+)', paths, re.M) == ['paths', 'external-path']
    assert 'A: name="videos"' in paths and 'A: path="Download/YouKach/"' in paths
    assert re.search(r'android:fullBackupContent\(.*?\)=\(type 0x12\)0x0$', manifest, re.M)
    rules = compiled('extraction_rules', manifest, 'dataExtractionRules')
    groups = re.split(r'^  E: (\S+) ', rules, flags=re.M)
    assert groups[1::2] == ['cloud-backup', 'device-transfer']
    for section in groups[2::2]:
        assert re.findall(r'^    E: (\S+)', section, re.M) == ['exclude'] * 3
        assert set(re.findall(r'A: domain="([^"]+)"', section)) == {'root', 'database', 'sharedpref'}
        assert section.count('A: path="."') == 3
    return dict(legacyPath='Download/YouKach/', cloudBackupExcluded=True, deviceTransferExcluded=True)


def manifest_report(apk, code):
    xml = sp.check_output(['aapt','dump','xmltree',str(apk),'AndroidManifest.xml'],text=True)
    for attribute in ('allowBackup','usesCleartextTraffic'):
        assert re.search(fr'android:{attribute}\(.*?\)=\(type 0x12\)0x0$',xml,re.M), attribute
    permissions=set(re.findall(r'android:name\(.*?\)="android.permission\.([A-Z_]+)"',xml))
    assert permissions == EXPECTED, permissions
    write=re.search(r'(?ms)^    E: uses-permission [^\n]*\n(?:      [^\n]*\n)*?      A: android:name[^\n]*"android.permission.WRITE_EXTERNAL_STORAGE".*?(?=^    E:)',xml)
    assert write and '0x1c' in write.group(0) and 'maxSdkVersion' in write.group(0)
    components = re.findall(r'(?ms)^      E: (?:activity(?:-alias)?|receiver|service|provider) .*?(?=^      E:|^    E:|\Z)',xml)
    exported=set()
    protected=[]
    hidden=set()
    for block in components:
        name=re.search(r'android:name\(.*?\)="([^"]+)"',block).group(1)
        if re.search(r'android:exported\(.*?\)=\(type 0x12\)0xffffffff',block):
            if 'android.permission.DUMP' in block:
                protected.append(name)
            else:
                exported.add(name)
        else:
            assert re.search(r'android:exported\(.*?\)=\(type 0x12\)0x0$',block,re.M)
            hidden.add(name)
    public={'ru.youkach.app.MainActivity','ru.youkach.app.ShareActivity'}
    if code >= 9:
        quick='ru.youkach.app.QuickShareActivity'
        public.add(quick)
        block=next(c for c in components if quick in c)
        assert 'ru.youkach.app.quickshare' in block
        assert 'android.intent.action.SEND' in block and 'android.intent.action.VIEW' not in block
        assert 'text/plain' in block and 'text/uri-list' in block
    assert exported == public, exported
    assert {'ru.youkach.app.PlayerActivity','ru.youkach.app.TransferService','androidx.core.content.FileProvider'} <= hidden, hidden
    assert not set(protected)-{'androidx.profileinstaller.ProfileInstallReceiver'}
    report = dict(permissions=sorted(permissions), writeThroughApi=28, public=sorted(exported),
                systemProtected=sorted(protected), private=sorted(hidden),backup=False,cleartext=False)
    if code >= 18:
        provider = next(block for block in components if 'androidx.core.content.FileProvider' in block)
        report['storage'] = storage_policy(apk, xml, provider)
    return report

def verify_update(folder):
    report={}
    if (folder / 'YouKach-1.0.apk').is_file():
        code, version, base = 18, '1.0', 'YouKach-1.0'
    else:
        code, = [v for v in range(4, 18) if (folder / f'YouKach-1.0.2-r{v-2}.apk').is_file()]
        version, base = '1.0.2', f'YouKach-1.0.2-r{code-2}'
    for suffix in ('','-arm64'):
        file=folder/f'{base}{suffix}.apk'
        entry=inspect(file, {'arm64-v8a'} if suffix else ARCHES, version, code)
        entry['manifest']=manifest_report(file, code)
        if code >= 11:
            entry['launcher'] = launcher_report(file)
        report[file.name]=entry
    return report

if __name__=='__main__':
    print(json.dumps(verify_update(Path(sys.argv[1])),indent=2))
