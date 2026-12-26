"""Complete the single-video metadata matrix using only fixtures not already in platform_checks."""
from collections import Counter
import json
from platform_checks import FIXTURES, cases, live


def run():
    tested = {url for site in cases().values() for _, url in site.values()}
    rows = []
    for line, item in enumerate(FIXTURES.read_text().splitlines(), 1):
        handler, platform, canonical, _ = item.split('\t')
        if canonical in tested:
            continue
        tested.add(canonical)
        rows.append(dict(fixture_line=line, platform=platform, handler=handler, **live(canonical, False)))
    return dict(downloaded_media=False, attempts=len(rows), statuses=Counter(r['status'] for r in rows), rows=rows)


if __name__ == '__main__':
    print(json.dumps(run(), ensure_ascii=False, indent=2))
