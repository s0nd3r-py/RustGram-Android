<p align="center">
  <img src=".github/assets/banner.jpg" alt="RustGram — клиент на базе Telegram" width="100%">
</p>

<div align="center">

[![Build RustGram APK](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml/badge.svg)](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml)
[![Deploy Sync Worker](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/deploy-worker.yml/badge.svg)](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/deploy-worker.yml)
![Package](https://img.shields.io/badge/Package-me.s0nd3r.rustgram-dc2626?style=flat-square)
![Telegram Layer](https://img.shields.io/badge/Telegram%20API-Layer%20233-2481cc?style=flat-square)
![Rust](https://img.shields.io/badge/Rust-2021%20(Zero--GC)-dea584?style=flat-square&logo=rust)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-7f52ff?style=flat-square&logo=kotlin)
![Min SDK](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%E2%80%9336)-3ddc84?style=flat-square&logo=android)

<br/>

[Возможности](#-ключевые-возможности) •
[Архитектура](#-архитектура-rust-core--edge-sync) •
[Control Center](#-rustgram-control-center) •
[Cloudflare Sync](#-cloudflare-edge-sync) •
[Сборка](#-сборка-из-исходников) •
[Скачать APK](#-скачать-apk)

</div>

---

## О проекте

**RustGram** (`me.s0nd3r.rustgram`) — высокопроизводительный Android-клиент на базе Telegram с вынесением криптографических, поисковых, мультимедийных и интерфейсных подсистем из JVM в нативное ядро **`rustgram-core`** на **Rust** (`UniFFI 0.28`), а также собственным экономичным Edge-бэкендом на **Cloudflare Workers + KV + Durable Objects**.

Клиент устанавливается **независимо и параллельно** с официальным Telegram и любыми другими клиентами (уникальный `applicationId`, изолированные провайдеры, разрешения и сервисы).

---

## Ключевые возможности

### Нативное ядро на Rust (`rustgram-core`)
- **Zero-GC производительность на 120–144 Гц экранах:** вынос горячих циклов за пределы JVM, приоритезация потоков через `tokio` + `rayon` и троттлинг фонового I/O во время скролла списков и чатов.
- **Ускорение MTProto и локального поиска:** нативные `AES-IGE / CBC / CTR`, `SHA-256 / 512`, `PBKDF2`, `ModPow`, L1 кэш (`DashMap` + `Moka`) и L2 хранилище SQLite WAL с полнотекстовым индексом **FTS5**.
- **Мультимедиа и рендеринг:** целочисленный RGBA `StackBlur`, билинейный ресайз, декомпрессия TGS (`flate2`), аудио-миксер DSP и извлечение палитры.

### Интерактивный компаньон Clawd и Realtime-синхронизация
- **Физика и коллизии в чате:** питомец твёрдо опирается на `ChatActivityEnterView`, системную клавиатуру и границы экрана, поддерживает перетаскивание, броски и анимацию набора текста за ноутбуком.
- **Бесплатный Realtime-мультиплеер в ЛС:** оба собеседника в реальном времени видят захваты, перемещения, броски и взаимодействия своего и зелёного партнёрского питомца через **Cloudflare Durable Objects (`PetRoomDO`)** с **WebSocket Hibernation API** (ноль сообщений в покое, троттлинг 15–20 Гц, мгновенная авто-пауза при сворачивании).

### Нативные баннеры профиля и Live-активность
- **Edge-to-Edge баннеры в стиле Telegram / iOS:** 0.5x параллакс при скролле `ProfileActivity`, хранение изображений на **CDN Telegram** без стороннего файлового хостинга и автоматический fallback по цветам аватарки.
- **Live-активность в профиле в реальном времени:**
  - Публичные голосовые чаты и трансляции;
  - Активные игры (включая Roblox) через системный `UsageStats` без заглушек и муляжей;
  - Музыка через `MediaSession` / Notification Listener с исключениями и быстрым обновлением паузы;
  - Ручные статусы с настраиваемым таймером автоочистки (`15 мин` / `1 ч` / `4 ч` / вручную).

### Темы, стили и безопасность
- **Стили интерфейса `MUIUX` (HyperOS) и `AIOS` (Liquid Glass)** + **14 встроенных цветовых палитр** (`OLED Black`, `Tokyo Night`, `Catppuccin Mocha/Latte`, `Dracula`, `Nord`, `Kanagawa Wave`, `Rosé Pine`, `Paper White` и др.) с автоматической адаптацией под Светлую, Тёмную и OLED-темы.
- **Безопасность переписки и антифрод:** предохранитель в `MessagesController.deleteMessages` блокирует любые фоновые/неподтверждённые программные удаления сообщений, а `TL_initConnection` строго сохраняет корректную идентичность Android-устройства.

---

## RustGram Control Center

Встроенный модульный центр управления клиентом (**130+ параметров** с мгновенным поиском и диагностикой):

- **Vanilla Mode & 5 мгновенных пресетов:** `Stock`, `Ghost`, `Max`, `Eco`, `Custom`.
- **Ghost Mode:** гибкое скрытие статуса набора текста и прочтения сообщений с поддержкой **индивидуальных правил для каждого чата** (`per-chat overrides`).
- **Ускорители ввода и чатов:** текстовые макросы, быстрые сниппеты ответов, счётчик символов, защита от случайной отправки ночью или в крупные чаты, блокировка ввода в выбранных диалогах.
- **Автоматизация (`RustAutomationManager`):** автоматическое переключение режимов при низком заряде (`≤ 20%`), переходе на мобильную сеть, по ночному расписанию и во время Focus Timer.
- **Диагностика и резервные копии:** экран состояния ядра и кэшей (`RustDiagnosticsEntry`), а также экспорт/импорт конфигурации в JSON и выборочный сброс.

---

## Архитектура (Rust Core + Edge Sync)

```text
Android UI (Kotlin / Java Views, 120–144 Гц)
   │
   ├── me.s0nd3r.rustgram.core.RustEventDispatcher   (Zero-copy мост UniFFI 0.28)
   ├── me.s0nd3r.rustgram.core.RustThemeController     (MUIUX / AIOS + 14 тем)
   ├── ChatPetOverlayView ◄── WebSocket (15–20 Hz) ──► Cloudflare PetRoomDO (Hibernation)
   └── ProfileActivity / RustPresenceManager ◄─ HTTPS ─► Cloudflare Worker + RUSTGRAM_KV
   │
   ▼
rustgram-core (cdylib, opt-level = "z", LTO fat, panic = "abort", llvm-strip)
   ├── build.rs & tl.rs — кодогенерация TL-схемы Layer 233 (CRC32)
   ├── runtime.rs       — OnceLock<tokio::Runtime> + пул rayon + троттлинг скролла
   ├── mtproto.rs       — MTProto 2.0 KDF, AES-IGE / CBC / CTR, SHA-256 / 512, PBKDF2
   ├── storage.rs       — L1 кэш (DashMap + Moka) + L2 SQLite WAL + FTS5
   ├── file_loader.rs   — планировщик параллельной загрузки чанков с DC
   ├── updates.rs       — lock-free трекер pts/qts
   ├── media.rs         — декомпрессия TGS и stripped JPEG превью
   ├── dsp.rs           — аудио-миксер и PCM-анализатор
   ├── image_fx.rs      — целочисленный StackBlur и извлечение акцента палитры
   ├── text_engine.rs   — UTF-16 парсер сущностей и CRC32
   └── theme_engine.rs  — компилятор палитр и стилей
```

> **Почему в статистике GitHub Languages доля Rust кажется небольшой (~0.1%)?**
> GitHub Linguist считает размер исходных файлов в байтах. Базовая кодовая база Telegram для Android и вендорные библиотеки (`tgnet`, WebRTC, FFmpeg, BoringSSL, Skia/RLottie) весят свыше 120 МБ (`Java`, `C++`, `C`), тогда как плотное Rust-ядро `rustgram-core` занимает ~150+ КБ. В рантайме же именно Rust берёт на себя криптографию, кэш, FTS5-индекс, StackBlur, DSP и компиляцию тем.

---

## Cloudflare Edge Sync

Серверная часть (`cloudflare-worker/`) оптимизирована под бесплатные лимиты **Cloudflare Workers (`100 000 req/day`)** и **KV (`1 000 writes/day`)**:
- Запись в `RUSTGRAM_KV` происходит **только при реальном изменении** баннера или активности (продление TTL не чаще 1 раза в 45 сек при `expirationTtl: 90`).
- Клиент использует in-memory кэш профилей (`TTL 30–60 сек`), дедупликацию payload'ов и батч-запросы для списков чатов.
- Комнаты петов работают через **Durable Objects WebSocket Hibernation API** с нулевым расходом при отсутствии взаимодействия.
- Автодеплой воркера настроен через [`.github/workflows/deploy-worker.yml`](.github/workflows/deploy-worker.yml).

---

## Сборка из исходников

### Android-клиент
```bash
git clone --recursive https://github.com/s0nd3r-py/RustGram-Android.git
cd RustGram-Android
export TELEGRAM_APP_ID=<your_app_id>
export TELEGRAM_APP_HASH=<your_app_hash>
./gradlew :TMessagesProj_App:assembleAfatRelease --build-cache
```

**Требования:** JDK 17+, Android NDK `27.2.12479018`, CMake `3.22.1`, Rust `stable` (`aarch64-linux-android`, `armv7-linux-androideabi`), `cargo-ndk`.

### Проверка Rust-ядра и Cloudflare Worker
```bash
cd rustgram-core && cargo test --lib
cd ../cloudflare-worker && npm ci && npm run typecheck
```

---

## Скачать APK

Подписанные релизные APK (`arm64-v8a`, `armeabi-v7a` и `universal`) автоматически собираются в [GitHub Actions](.github/workflows/build_rustgram.yml) и публикуются в разделе **[Releases](https://github.com/s0nd3r-py/RustGram-Android/releases)**:
- Для современных устройств (Android 7+, 64-bit) выбирайте **`RustGram-...-arm64-v8a.apk`** (~49–51 МБ);
- Для старых 32-bit устройств — **`armeabi-v7a.apk`**;
- Универсальная сборка — **`universal.apk`**.
