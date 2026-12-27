"""Install a temporary synthetic video in the dedicated Android debug package and verify its two-track merge."""
import json
from pathlib import Path
import re
import subprocess as sp
import tempfile


def run():
    model = sp.check_output(['adb','shell','getprop','ro.kernel.qemu'], text=True).strip()
    if model != '1':
        raise RuntimeError('A dedicated, isolated Android emulator is required')
    package = 'ru.youkach.app.debug'
    fixture = 'cache/youkach-test-8k.mp4'
    with tempfile.TemporaryDirectory() as folder:
        path=Path(folder)/'probe.mp4'
        sp.run(['ffmpeg','-nostdin','-v','error','-f','lavfi','-i','testsrc2=size=7680x4320:rate=3:duration=1',
            '-an','-threads','2','-preset','ultrafast','-c:v','libx264','-pix_fmt','yuv420p',str(path)],check=True)
        assert 0 < path.stat().st_size <= 16*1024*1024
        try:
            command=f"run-as {package} sh -c 'cat > {fixture} && wc -c < {fixture}'"
            received=sp.check_output(['adb','shell','-T',command],input=path.read_bytes(),timeout=240)
            if int(received.strip()) != path.stat().st_size:
                raise RuntimeError('Incomplete 8K fixture transfer to the Android emulator')
            out=sp.check_output(['adb','shell','am','instrument','-w','-e','resolution','8k',
                package+'/ru.youkach.app.EngineProbe'],timeout=1600,text=True)
            fields=dict(re.findall(r'INSTRUMENTATION_RESULT: (\w+)=(.*)',out))
            if fields.get('check')!='PASS' or fields.get('resolution')!='7680x4320' or 'INSTRUMENTATION_CODE: -1' not in out:
                raise RuntimeError(out[-1400:])
            assert int(fields['received_bytes'])>path.stat().st_size
            return fields
        finally:
            sp.run(['adb','shell','run-as',package,'rm','-f',fixture],check=True)


if __name__=='__main__':
    print(json.dumps(run(),indent=2))
