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
        foreground = observe('headsUp')
        closed = observe('closed')
        pm('revoke')
        pm('set-permission-flags','user-set','user-fixed')
        denied = observe('denied')
        again = observe('deniedAgain')
        pm('clear-permission-flags','user-set','user-fixed')
        allowed = observe('allow')
        for data in (foreground,closed,allowed):
            assert data['enabled']=='true' and data['startAlerts']=='1'
            assert data['privateOneShot']=='PASS'
            assert data['progressImportance']==data['importance']=='2'
        for data in (denied,again):
            assert data['enabled']=='false' and data['startAlerts']==data['startNotices']=='0'
            assert data['asked']==data['settingsHint']=='true'
        assert again['permissionPrompts']=='0'
        assert allowed['systemPermission']=='true'
        assert foreground['systemBanner']=='true'
    finally:
        pm('clear-permission-flags','user-set','user-fixed')
        pm('grant')


if __name__ == '__main__':
    exercise()
