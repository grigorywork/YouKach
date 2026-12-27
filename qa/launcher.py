"""Follow compiled Android resources to check the launcher icon in the actual APK."""
import re
import subprocess as sp


def launcher_report(apk):
    def dump(kind, *args):
        return sp.check_output(['aapt2', 'dump', kind, str(apk), *args], text=True)

    def xml(path):
        return dump('xmltree', '--file', path)

    def values(tree, attribute):
        return re.findall(r'android:' + attribute + r'\(0x[0-9a-f]+\)=(\S+)', tree)

    table = dump('resources')

    def variants(ref):
        block = re.search(r'^    resource ' + re.escape(ref.removeprefix('@')) +
                          r' [^\n]+\n((?:      [^\n]+\n)+)', table, re.M)
        assert block, f'Missing compiled resource {ref}'
        return dict(re.findall(r'\(([^)]*)\) \(file\) (\S+) type=XML', block[1]))

    def layer(ref):
        path, = variants(ref).values()
        return xml(path)

    icon = values(xml('AndroidManifest.xml'), 'icon')[0]
    entries = variants(icon)
    # A v33-only result can pass lint and leave older phones without an icon.
    base = [k for k in entries if re.fullmatch(r'anydpi(?:-v26)?', k)]
    assert len(base) == 1, f'Missing launcher variant: {sorted(entries)}'
    regular = xml(entries[base[0]])
    themed = xml(entries['anydpi-v33']) if 'anydpi-v33' in entries else regular
    for tree in (regular, themed):
        assert 'E: adaptive-icon ' in tree
    layers = ['adaptive-icon', 'background', 'foreground']
    if 'anydpi-v33' not in entries:
        layers.append('monochrome')
    assert re.findall(r'E: (\S+)', regular) == layers
    assert re.findall(r'E: (\S+)', themed) == ['adaptive-icon', 'background', 'foreground', 'monochrome']
    background, foreground = values(regular, 'drawable')[:2]
    assert values(themed, 'drawable') == [background, foreground, foreground]
    mark = layer(foreground)
    assert values(mark, 'fillColor') == ['#ff835af0', '#ff36c9ed']
    assert values(mark, 'fillType') == ['1']  # Transparent play symbol.
    for axis, origin in [('X', -54.522726), ('Y', -54.25)]:
        centre, offset = map(float, values(mark, 'translate' + axis))
        assert centre == 81 and abs(offset - origin) < 0.0001
        scale, = values(mark, 'scale' + axis)
        assert abs(float(scale) - 0.956 * 1.05) < 0.00001
    for side in ('Width', 'Height'):
        assert values(mark, 'viewport' + side) == ['162']
    solid, glow = values(layer(background), 'fillColor')
    assert solid == '#ff14192d'
    gradient = layer(glow)
    assert values(gradient, 'startColor') == ['#806576ef']
    assert values(gradient, 'endColor') == ['#006576ef']
    assert values(gradient, 'gradientRadius') == ['48.6']
    return dict(variants=sorted(entries), scale=1.0038, themed=True)
