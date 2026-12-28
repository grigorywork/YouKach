"""Two independent app processes for each age. Isolated Android emulator only."""
import json
import re
import subprocess as sp


def check():
    package = 'ru.youkach.app.debug'
    def shell(*args, timeout=90):
        return sp.check_output(['adb','shell',*args],timeout=timeout,text=True)
    assert shell('getprop','ro.kernel.qemu').strip()=='1'
    assert re.search(r'\bversionCode=(13|14|15|16|17|18) ', shell('dumpsys','package',package))
    cases = []
    for hours in (48,72):
        phases = []
        for phase in ('pause','resume'):
            shell('am','force-stop',package)
            log = shell('am','instrument','-w','-e','hours',str(hours),'-e','phase',phase,
                        package+'/ru.youkach.app.ResumeProbe',timeout=1850)
            fields = dict(re.findall(r'INSTRUMENTATION_RESULT: (\w+)=(.*)',log))
            if fields.get('check')!='PASS' or 'INSTRUMENTATION_CODE: -1' not in log:
                raise RuntimeError(log[-1350:])
            phases.append(fields)
        first,last = phases
        assert first['prefix']==last['prefix']
        assert 0 < int(first['partial']) == int(last['offset']) < int(last['bytes'])
        cases.append(dict(age_hours=hours,paused_bytes=int(first['partial']),actual_offset=int(last['offset']),
                          bytes=int(last['bytes']),sha256=last['sha256'],verified=True))
    return dict(system='android',cases=cases)


if __name__=='__main__':
    if not __debug__:
        raise RuntimeError('Assertions required')
    print(json.dumps(check(),indent=2))
