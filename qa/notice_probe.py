"""Record the quick-share result on the isolated API 33 CI emulator, including disabled notifications."""
import json
import os
from two_hour import PACKAGE, probe, run

PERMISSION = 'android.permission.POST_NOTIFICATIONS'


def exercise():
    assert os.getenv('RUNNER_ENVIRONMENT') == 'github-hosted'
    assert run(['adb','shell','getprop','ro.kernel.qemu']).strip() == '1'
    assert run(['adb','shell','getprop','ro.build.version.sdk']).strip() == '33'
    def pm(action,*extra):
        run(['adb','shell','pm',action,PACKAGE,PERMISSION,*extra],timeout=30)
    def observe(scenario):
        data = probe('QuickShareProbe',scenario)
        print('QuickResult '+json.dumps(data,sort_keys=True),flush=True)
        assert data['downloads']=='1'
        assert data['choosers']==('0' if scenario=='closed' else '1')
        if scenario!='closed':
            assert data['readOnlyFile']=='PASS'
        return data
    try:
        pm('grant')
        foreground = observe('foreground')
        closed = observe('closed')
        pm('revoke')
        pm('set-permission-flags','user-set','user-fixed')
        denied = observe('denied')
        assert foreground['enabled']==closed['enabled']=='true'
        assert denied['enabled']=='false'
    finally:
        pm('clear-permission-flags','user-set','user-fixed')
        pm('grant')


if __name__ == '__main__':
    exercise()
