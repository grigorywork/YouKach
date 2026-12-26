"""Read Gradle test and lint results and fail for any failed, skipped or missing suite."""
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import datetime

ROOT = Path(__file__).resolve().parents[1]
def collect(variant):
    app=ROOT/'app'
    folder=app/'build/test-results'/('test'+variant.capitalize()+'UnitTest')
    suites=[ET.parse(path).getroot() for path in sorted(folder.glob('TEST-*.xml'))]
    found={s.attrib['name'].split('.')[-1] for s in suites}
    expected={f.stem for f in (app/'src/test').rglob('*Test.kt')}
    assert expected and found==expected, (expected-found,found-expected)
    tests={name:sum(int(s.attrib[name]) for s in suites) for name in ['tests','skipped','failures','errors']}
    assert tests['tests']>0 and not any(tests[n] for n in ('skipped','failures','errors')), tests
    report=ET.parse(app/'build/reports'/f'lint-results-{variant}.xml').getroot()
    assert report.tag == 'issues', report.tag
    issues=report.findall('issue')
    errors=[i.attrib['id'] for i in issues if i.attrib['severity'] in ('Fatal', 'Error')]
    assert not errors, errors
    warnings=sum(i.attrib['severity']=='Warning' for i in issues)
    return dict(utc=datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='seconds'),
                variant=variant,**tests,lintErrors=0,lintWarnings=warnings,
                suites={s.attrib['name'].split('.')[-1]:int(s.attrib['tests']) for s in suites})

if __name__=='__main__':
    folder=ROOT/'verification/audit-1.0.1'/sys.argv[1]
    folder.mkdir(exist_ok=True,parents=True)
    data=collect(sys.argv[2] if len(sys.argv)>2 else 'debug')
    (folder/'tests.json').write_text(json.dumps(data,indent=2)+'\n')
    print(data)
