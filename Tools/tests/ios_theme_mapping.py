#!/usr/bin/env python3
"""Check both sides of the iOS -> .attheme -> Android color contract."""
from pathlib import Path
import hashlib
import json
import re

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'TMessagesProj/src/main/java/org/telegram/ui/ActionBar'
core = ROOT / 'rustgram-core'
source = (core / 'src/ios_theme.rs').read_text(encoding='utf8').split('#[cfg(test)]')[0]
fields = set(re.findall(r'public static final int (key_\w+)\s*=', (JAVA / 'Theme.java').read_text(encoding='utf8')))
wire = {name: field for field, name in re.findall(
    r'colorKeysMap\.put\((key_\w+),\s*"(\w+)"\)', (JAVA / 'ThemeColors.java').read_text(encoding='utf8'))}
# Include the special-case output paths (wallpaper, bubbles, service, surfaces)
# in addition to the static table. Input paths have dots. The few bare names
# below are Swift variants, directions and suffixes of dynamically built paths.
body = source[source.index('fn apply_wallpaper('):source.index('fn relative_luminance(')]
outputs = set(re.findall(r'"(\w+)"', body)) - {
    'incoming', 'outgoing', 'withWp', 'withoutWp', 'withDefaultWp', 'withCustomWp', 'true',
    'highlightedBg', 'reactionInactiveBg', 'reactionInactiveFg', 'reactionActiveFg',
}
missing = {key for key in outputs if wire.get(key) not in fields}
if missing:
    raise SystemExit(f'Unknown serialized Android colors: {sorted(missing)}')

fixtures = core / 'testdata/ios_theme'
manifest = json.loads((fixtures / 'expectations.json').read_text(encoding='utf8'))['fixtures']
assert {x['file'] for x in manifest} == {p.name for p in fixtures.glob('*.tgios-theme')}
for theme in manifest:
    raw = (fixtures / theme['file']).read_bytes()
    assert hashlib.sha256(raw).hexdigest() == theme['sha256'], theme['file']
    for key, value in theme['colors'].items():
        field = 'key_' + key + ('1' if key in {'chat_inBubbleGradient', 'chat_outBubbleGradient'} else '')
        assert field in fields and field in wire.values(), (theme['file'], key)
        assert re.fullmatch('[a-f0-9]{8}', value), (theme['file'], key, value)
print(f'{len(outputs)} Android theme keys, {len(manifest)} pinned public samples')
