<p align="center">
  <img src=".github/assets/banner.png" alt="RustGram Android" width="100%">
</p>

<div align="center">

[![Build RustGram APK](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml/badge.svg)](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml)
![Package](https://img.shields.io/badge/Package-me.s0nd3r.rustgram-ea580c?style=flat-square)
![Telegram Layer](https://img.shields.io/badge/Telegram%20API-Layer%20233-2481cc?style=flat-square)
![Rust](https://img.shields.io/badge/Rust-2021%20(Zero--GC)-dea584?style=flat-square&logo=rust)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7f52ff?style=flat-square&logo=kotlin)
![Min SDK](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%E2%80%9336)-3ddc84?style=flat-square&logo=android)

</div>

---

## Что было сделано в RustGram

**RustGram** (`me.s0nd3r.rustgram`) — Android-клиент Telegram с вынесением тяжёлых вычислительных, криптографических, дисковых, мультимедийных и интерфейсных подсистем из JVM в нативное ядро **`rustgram-core`** на языке **Rust** через **UniFFI 0.28**.

Цель проекта — убрать давление на сборщик мусора JVM (Zero-GC pressure), исключить микрофризы при прокрутке на 120–144 Гц экранах, ускорить криптографию MTProto, локальный полнотекстовый поиск, обработку изображений и аудио, а также добавить гибкую систему стилей интерфейса (**MUIUX / AIOS**) и цветовых тем, сохранив полную совместимость с протоколом Telegram.

---

## Архитектура (`Strangler Fig` + `UniFFI 0.28`)

```text
Android UI (Kotlin / Java Views, 120–144 Гц RecyclerListView)
   │
   ├── me.s0nd3r.rustgram.core.RustEventDispatcher   (Zero-copy мост UniFFI)
   ├── me.s0nd3r.rustgram.core.RustThemeController     (MUIUX / AIOS + 14 цветовых тем)
   │
   ▼
rustgram-core (cdylib, opt-level = "z", LTO fat, panic = "abort", llvm-strip)
   ├── build.rs & tl.rs — кодогенерация TL-схемы Layer 233 (CRC32 magic-конструкторы) во время сборки
   ├── runtime.rs       — OnceLock<tokio::Runtime> + пул rayon + очереди приоритетов и троттлинг скролла
   ├── mtproto.rs       — MTProto 2.0 KDF, AES-IGE / CBC / CTR, SHA-256 / 512, PBKDF2, BigUint modpow
   ├── storage.rs       — L1 кэш (DashMap + Moka) и L2 SQLite WAL + полнотекстовый индекс FTS5
   ├── file_loader.rs   — планировщик параллельной загрузки чанков с DC и безопасная запись на диск
   ├── updates.rs       — lock-free трекер pts/qts и устранение разрывов последовательности обновлений
   ├── media.rs         — нативная декомпрессия TGS (zlib-ng / flate2) и генерация stripped JPEG превью
   ├── dsp.rs           — аудио-миксер (stereo → mono beamforming) и PCM-анализатор бита в реальном времени
   ├── image_fx.rs      — целочисленный RGBA StackBlur, билинейный ресайз и извлечение акцента палитры
   ├── text_engine.rs   — UTF-16 сканер сущностей (URL, @упоминания, #теги, код) и CRC32
   └── theme_engine.rs  — 14 тёмных/светлых палитр и компилятор стилей MUIUX / AIOS
```

> **Почему в статистике GitHub Languages у Rust ~0.1%?**
> GitHub Linguist считает **объём исходного текста в байтах**, а не нагрузку в рантайме. Базовый код Telegram для Android вместе с вендорными нативными библиотеками (UI, `tgnet`, WebRTC, FFmpeg, BoringSSL, Skia/RLottie bindings) занимает более **122 МБ** (`Java ~77.3 МБ`, `C++ ~28.7 МБ`, `C ~12.6 МБ`), тогда как компактный и плотный код `rustgram-core` весит **~153 КБ** (~0.12%). При этом именно Rust-ядро берёт на себя криптографию, L1/L2-кэширование, FTS5-индексацию, расчёт чанков, StackBlur, DSP и компиляцию тем.

---

## Возможности клиента и кастомизации

### Стили интерфейса (`MUIUX` и `AIOS`)
Переключение работает мгновенно в **Настройки → Настройки RustGram → Внешний вид** или **Чаты**:
- **MUIUX (HyperOS):** чистые отступы карточек, скруглённые пузыри `18dp`, отключённые разделители (`disableDividers`), переключатели OneUI, анимации переходов Pixel.
- **AIOS (Liquid Glass):** центрированные заголовки шапки и чата, эффекты стеклянных бликов (`glareEffects`), поле ввода и бейджи непрочитанного в стиле iOS, плавная физика переходов.
- **По умолчанию:** классическая эргономика без модификаторов.

### 14 встроенных цветовых схем
Живой цветовой движок в Rust (`theme_engine.rs` + `RustThemeController`) с автоматическим переключением светлой/тёмной полярности и балансировкой токенов интерфейса:

| Тёмные схемы | Светлые схемы |
| :--- | :--- |
| **OLED Black (AMOLED)** | **Paper White (AIOS Light)** |
| **Tokyo Night** | **Catppuccin Latte** |
| **Catppuccin Mocha** | **Solarized Light** |
| **Dracula** | **GitHub Light** |
| **Nord** | **Nord Snow** |
| **Gruvbox Dark** | |
| **Kanagawa Wave** | |
| **Rosé Pine** | |
| **Monochrome Minimal** | |

### Функции ядра и настройки RustGram
- **Автообновление компонентов:** тумблер в разделе **Основные → Обновления**, управляющий проверками обновлений и фоновой синхронизацией.
- **Ускорение Rust (Zero-GC Performance Boost):** приоритизация рабочих потоков Rust и параллельной обработки файлов.
- **Троттлинг фона при скролле 144 Гц:** приостановка тяжёлого фонового I/O на время прокрутки списков и чатов.
- **Полнотекстовая индексация SQLite FTS5:** быстрый оффлайн-поиск по сообщениям + отображение статистики L1/L2 кэша и сброс в один тап.
- **Ускорение криптографии и StackBlur в Rust:** вынос AES-IGE/CBC/SHA-256/PBKDF2/ModPow и размытия обложек в нативный Rust-код.
- **Чаты и приватность:** слайдер радиуса углов пузырей сообщений (`4dp–24dp`), подтверждение отправки стикеров/GIF, скрытие плавающей даты при скролле, быстрое копирование ID сообщения, подтверждение исходящих звонков, скрытие статуса набора текста в списке диалогов.

---

## Оптимизация APK и облачная сборка (GitHub Actions)

1. **Уникальный пакет `me.s0nd3r.rustgram`:** собственные провайдеры, манифесты и сервисы — приложение ставится параллельно с официальным Telegram и любыми другими клиентами без конфликта `INSTALL_FAILED_CONFLICTING_PROVIDER`.
2. **Снижение веса APK в 4+ раза (с ~214 МБ до ~46 МБ):**
   - ABI split (`arm64-v8a`, `armeabi-v7a`, а также `universal`);
   - Оптимизация Rust-библиотеки (`opt-level = "z"`, `lto = "fat"`, `codegen-units = 1`, `panic = "abort"`);
   - Принудительный `llvm-strip --strip-unneeded` для всех `.so` (NDK и Rust) в CI.
3. **Быстрый параллельный CI (`.github/workflows/build_rustgram.yml`):**
   - `warm-rust`: кросс-компиляция `rustgram-core` (`cargo-ndk`) с `sccache` + генерация биндингов `uniffi-bindgen`;
   - `warm-ndk` (`arm64-v8a` / `armeabi-v7a`): параллельная сборка C/C++ библиотек с `ccache`;
   - `build-android`: сборка подписанных Release APK без повторной перекомпиляции CMake (`SKIP_CMAKE_BUILD=true`) и публикация в **GitHub Releases**.

---

## Сборка из исходников

```bash
git clone --recursive https://github.com/s0nd3r-py/RustGram-Android.git
cd RustGram-Android
export TELEGRAM_APP_ID=33113944
export TELEGRAM_APP_HASH=<your_app_hash>
./gradlew :TMessagesProj_App:assembleAfatRelease --build-cache
```

Требования: JDK 17+, Android NDK `27.2.12479018`, CMake `3.22.1`, Rust stable (`aarch64-linux-android`, `armv7-linux-androideabi`), `cargo-ndk`.

---

## Скачать APK

Готовые подписанные релизные APK (`arm64-v8a` ~46.4 MiB, `armeabi-v7a` ~45.1 MiB, `universal` ~58.6 MiB) автоматически публикуются в разделе **[Releases](https://github.com/s0nd3r-py/RustGram-Android/releases)** после каждой успешной сборки GitHub Actions.
