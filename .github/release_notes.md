## <font color="#F48444">RustGram 0.1.1 — English</font>

### <font color="#3390EC">What's New</font>
- **Rich Changelog Support** — Release notes now render **bold**, *italic*, ~~strikethrough~~, `inline code`, custom <font color="#34C759">hex colors</font>, headings, bullet lists, clickable links, and `@mentions` right inside the in-app updater.
- **Unified Native Theme Screen** — Merged RustGram palettes and accent swatches directly into Telegram's native `ThemeActivity` with 1:1 mini-chat preview cards (`RustThemePresetsRowCell`).
- **Liquid Glass Hairlines** — Added a subtle cached `0.75dp` translucent hairline stroke in `MessageDrawable` whenever a bubble blends with the wallpaper (`contrast < 1.25`).
- **All 14 Built-in Themes Polished** — Audited WCAG contrast across every RustGram palette (`OLED Black`, `Tokyo Night`, `Catppuccin Mocha/Latte`, `Dracula`, `Nord`, `Gruvbox Dark`, `Kanagawa Wave`, `Rosé Pine`, `Monochrome Minimal`, `Paper White`, `Solarized Light`, `GitHub Light`, `Nord Snow`).

### <font color="#FF6B35">Fixes</font>
- **Video Notes Upload Fixed** — Round videos now record directly to external `MEDIA_DIR_DOCUMENT` (fallback `MEDIA_DIR_CACHE`) instead of internal app storage, eliminating instant upload failures caused by `AndroidUtilities.isInternalUri(fdint)`.
- **`.tgios-theme` Readability Guard** — Added automatic contrast rescue for ultra-dim dark iOS themes, Liquid Glass outline keys, and subtle shadow separation for blending bubbles and input panels.
- **Crash Fix (`didSetNewTheme`)** — Guarded `LaunchActivity` against missing notification arguments when switching custom fonts or control center settings.

**Links:** [Pull Request #32](https://github.com/s0nd3r-py/RustGram-Android/pull/32) · [Releases](https://github.com/s0nd3r-py/RustGram-Android/releases) · [Source Code](https://github.com/s0nd3r-py/RustGram-Android)

---

## <font color="#F48444">RustGram 0.1.1 — Русский</font>

### <font color="#3390EC">Что нового</font>
- **Красивый ченджлог** — Окно обновлений теперь поддерживает **жирный**, *курсив*, ~~зачёркнутый~~, `моноширинный код`, <font color="#34C759">кастомные цвета</font>, заголовки, списки, кликабельные ссылки и `@упоминания`.
- **Единый экран тем** — Настройки тем RustGram и пресеты объединены в штатный нативный `ThemeActivity` с 1:1 миниатюрами чатов и кружками акцентов (`RustThemePresetsRowCell`).
- **Обводка Liquid Glass** — В `MessageDrawable` добавлена тонкая кэшированная полупрозрачная обводка `0.75dp` для пузырей, которые сливаются с фоном чата (`contrast < 1.25`).
- **Полировка всех 14 тем** — Проверен и исправлен WCAG-контраст во всех встроенных палитрах (`OLED Black`, `Tokyo Night`, `Catppuccin Mocha/Latte`, `Dracula`, `Nord`, `Gruvbox Dark`, `Kanagawa Wave`, `Rosé Pine`, `Monochrome Minimal`, `Paper White`, `Solarized Light`, `GitHub Light`, `Nord Snow`).

### <font color="#FF6B35">Исправления</font>
- **Отправка кружочков** — Видеосообщения теперь пишутся во внешний каталог `MEDIA_DIR_DOCUMENT` (с fallback на `MEDIA_DIR_CACHE`) вместо внутреннего `/data/data/...`, из-за которого `FileUploadOperation` мгновенно отклонял файл через `isInternalUri(fdint)`.
- **Читаемость `.tgios-theme`** — Добавлена автоматическая защита контраста для слишком тусклых тёмных iOS-тем, ключи Liquid Glass и мягкое разделение сливающихся пузырей и панели ввода.
- **Фикс краша (`didSetNewTheme`)** — В `LaunchActivity` добавлена защита от отсутствующих аргументов уведомления при смене шрифта и настроек панели управления.

**Ссылки:** [Pull Request #32](https://github.com/s0nd3r-py/RustGram-Android/pull/32) · [Релизы](https://github.com/s0nd3r-py/RustGram-Android/releases) · [Исходный код](https://github.com/s0nd3r-py/RustGram-Android)
