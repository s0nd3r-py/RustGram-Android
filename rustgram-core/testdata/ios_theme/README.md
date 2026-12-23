# Telegram iOS theme fixtures

These files are unmodified public exports. Git keeps their original bytes. The
Rust unit tests and the disposable Android instrumentation APK share
`expectations.json`. The production APK does not package these files.

| Sample | Source at the tested revision | License |
| --- | --- | --- |
| DarkShell.tgios-theme | [iOS/DarkShell.tgios-theme](https://github.com/maximilionus/telegram-dark-shell/blob/4970f5cef438f57772133eb18021a03388baadab/iOS/DarkShell.tgios-theme) | [MIT](LICENSE.dark-shell.txt) |
| roveliese-light.tgios-theme | [dist/ios/roveliese-light.tgios-theme](https://github.com/roveliese/telegram/blob/9d919de23932668a461d62a121c5b01ed525070c/dist/ios/roveliese-light.tgios-theme) | [MIT](LICENSE.roveliese.txt) |
| roveliese-storm.tgios-theme | [dist/ios/roveliese-storm.tgios-theme](https://github.com/roveliese/telegram/blob/9d919de23932668a461d62a121c5b01ed525070c/dist/ios/roveliese-storm.tgios-theme) | [MIT](LICENSE.roveliese.txt) |

The [Dark Shell preview](https://github.com/maximilionus/telegram-dark-shell/wiki/Preview#ios)
is the author's visual reference. It does not establish an exact client version.
Light has a two-stop outgoing bubble. Storm repeats the same color at both
ends, so it must not leave an active gradient. Dark Shell has translucent time
labels. All three authors specified solid wallpapers. Separate cases exercise
patterns, photo slugs, rotation and incoming and outgoing multi-stop fills.

Expected ARGB values come from the source fields for the active wallpaper
variant. For these fixtures a zero gradient entry means that the key must be
absent in the converted file and resolve to zero in Android. Static bubble
stops run in reverse storage order in MessageDrawable. Animated fills retain
their original order. The instrumentation checks prepared colors and the live
theme and captures both pages of Telegram's preview.

## Updating the palette

Run `python3 Tools/generate_ios_theme.py` at the repository root. The generator
uses seven SHA-256 pinned files from
[Telegram-iOS](https://github.com/TelegramMessenger/Telegram-iOS/tree/4334a025cfdfcbf10ed5d98d5f07914797e7c19f/submodules/TelegramPresentationData/Sources)
in a temporary directory. An offline copy of those seven files can be supplied
with `--source-dir`. CI runs `--check` and verifies each serialized Android key
against ThemeColors.java and Theme.java. Changes to the Swift constructors or
CodingKeys require review before updating the pin.

The wire references are `classic`, `day`, `night` and `nighttinted`. Decoding
applies an explicit field first, its explicit fallback second, then the same
field of the reference. The spellings `dayClassic` and `nightAccent`, color
suffixes like `:0.5`, JSON and flat paths are compatibility extensions.
The iOS decoder uses `clear` or hex, with alpha in the high byte. Android's
linear wallpaper angle is shifted by 180 degrees. A four-color pattern or a
photo remains a Telegram wallpaper link. Android resolves the slug through
its existing wallpaper loader.

## Additional wallpaper samples

The regression tests also use the two literal `chat.defaultWallpaper` fields from
[Psalms and -TATA-](https://github.com/extratone/t/tree/63df51b4896f06914c9f23289560cbb925692a11/ios-themes).
Psalms exports two ARGB stops followed by a zero rotation. -TATA- refers to a
photo by its case-sensitive Telegram slug. The offline emulator stages a small
local image for that slug using the production wallpaper writer. No remote
photo, Telegram credentials or additional full theme files are bundled.
