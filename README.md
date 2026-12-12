<p align="center">
  <img src=".github/assets/banner.jpg" alt="RustGram for Android" width="100%">
</p>

# RustGram for Android

[![Build RustGram APK](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml/badge.svg)](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml)

RustGram — Android-клиент с Rust-ядром, оформлением в стиле iOS,
настраиваемыми темами и дополнительными модулями. Идентификатор приложения —
`me.s0nd3r.rustgram`.
Проект распространяется на условиях [GPL-2.0](LICENSE).

[Скачать](https://github.com/s0nd3r-py/RustGram-Android/releases) ·
[Сборка и проверки](docs/development.md) · [Изменения](CHANGELOG.md) ·
[Результаты проверок](docs/verification.md) · [Журнал работ](docs/marathon-progress.md)

## Скриншоты

<table>
  <tr>
    <th>Оформление</th>
    <th>Плагины</th>
    <th>Энергосбережение</th>
  </tr>
  <tr>
    <td><img src=".github/assets/screenshots/appearance.png" width="260" alt="Оформление RustGram в тёмной теме" /></td>
    <td><img src=".github/assets/screenshots/plugins.png" width="260" alt="Управление плагинами RustGram" /></td>
    <td><img src=".github/assets/screenshots/power-saving.png" width="260" alt="Энергосбережение и анимации RustGram" /></td>
  </tr>
</table>

## Возможности

- Темы, палитры, формы аватаров, настройки навигации и оформление в стиле iOS.
- Уведомления с жидким стеклом и системным fallback при недоступном размытии.
- Фото, GIF и видео в баннере профиля; музыка, игры и голосовые чаты в активности.
- Настройки RustGram, диагностика, экспорт и импорт пользовательской конфигурации.
- Компаньон в чате и синхронизация присутствия через отдельный Cloudflare Worker.
- Подключаемые GeckoView и Python-модули с отдельными контрактами Android.

Доступность активности зависит от разрешений Android и установленных приложений;
Worker-функциям нужен настроенный сервер. Настройки оформления и возможности
сохраняются при внутренних оптимизациях. Число герц дисплея не является гарантией
частоты кадров; результаты тестов и ограничения указаны отдельно.

## Архитектура

Android UI остаётся на Java/Kotlin и использует привычную структуру экранов. Rust
выполняет MTProto-сеть, криптографию, обработку данных и вычислительные циклы.
Связь идёт через JNI и сгенерированные UniFFI bindings. Сетевой менеджер
`rustgram-core/src/tgnet` обслуживает Android ConnectionsManager; наличие
старых C++-исходников tgnet в дереве не означает их использование в этом пути.
Медиакодеки и часть платформенных модулей продолжают использовать C/C++.

`rustgram-core` также содержит SQLite/FTS, обработку изображений, PCM/DSP,
сортировку диалогов и математику эффектов. Не каждый вызов JNI обходится без
копирования: прямые буферы применяются там, где это позволяет контракт.
Cloudflare Worker обслуживает присутствие, метаданные баннеров и комнаты
компаньона; это отдельный сервис, а не прокси MTProto.

| Каталог | Назначение |
| --- | --- |
| `TMessagesProj/` | Android UI, модули RustGram, JNI и нативные библиотеки |
| `TMessagesProj_App/`, `variants/` | Android application и варианты сборки |
| `rustgram-core/` | Rust cdylib, MTProto, JNI, UniFFI и вычисления |
| `feature_geckoview/`, `miniapp_contract/` | Подключаемый браузер и его контракт |
| `feature_bot_python/`, `bot_contract/` | Python runtime и контракт ботов |
| `TMessagesProj_Modules/`, `buildSrc/` | Media-модули и Gradle-плагин |
| `cloudflare-worker/` | TypeScript Worker и Durable Objects |
| `Tools/tests/`, `Tools/benchmarks/` | Проверки JNI/Java, device smoke и микробенчмарки |
| `docs/`, `.github/` | Документация, CI и сохранённый баннер README |

Историческая структура Android/vendor-модулей сохранена: её пути используются
Gradle, CMake и git submodules. Сгенерированные APK, target, node_modules и
локальные секреты не входят в исходники.

## Быстрый старт

Нужны JDK 17, Android SDK 36 / Build Tools 36.0.0, NDK 27.2.12479018,
CMake 3.22.1, Rust stable и cargo-ndk. Подробности для Windows/Linux и отдельной
проверки ядра — в [руководстве разработчика](docs/development.md).

```bash
git clone --recursive https://github.com/s0nd3r-py/RustGram-Android.git
cd RustGram-Android
rustup target add aarch64-linux-android armv7-linux-androideabi
cargo install cargo-ndk --locked
export TELEGRAM_APP_ID=<your_app_id>
export TELEGRAM_APP_HASH=<your_app_hash>
./gradlew :TMessagesProj_App:assembleAfatRelease -PABI_FILTERS=arm64-v8a,armeabi-v7a -PRUST_ABIS=arm64-v8a,armeabi-v7a --build-cache
```

Сборка Rust и генерация bindings запускаются Gradle. Для обновления установленной
сборки нужны тот же ключ подписи и возрастающий versionCode. Релизные секреты
задаются в окружении/CI, а не коммитятся в репозиторий.

## Проверки и публикация

CI выполняет Rust unit tests/check, JNI на host JVM, проверку перестановки
диалогов, TypeScript и пробную упаковку Worker, затем собирает ARM64/ARMv7 APK
и подключаемые модули. Проверки выполняются и при попадании в кэш native binaries.
Проверки PR запускаются для любой исходной ветки, APK доступны в артефактах Actions.
Они подписаны временным CI-ключом. Релиз с постоянной подписью публикуется
отдельным заданием после успешной сборки `main` и устанавливается как обновление.
Кошелёк пересобирается из закреплённых исходников с проверяемым патчем зависимостей
и соответствующими C++ bindings; происхождение архивов сохраняется в артефакте CI. Ветка
`main` защищена: PR и успешные Rust/Worker/APK-проверки обязательны, перезапись
истории и удаление запрещены.
Телефонная проверка и измерение энергопотребления не заменяются CI.

## Откат и сохранность

До автономного обслуживания 2026-12-12 сохранены удалённая ветка
`backup/pre-marathon-main` и тег `v-pre-marathon`. Ветка
`backup/pre-marathon-work` сохраняет предыдущие наработки этого цикла.
Используйте отдельную ветку/checkout для восстановления исходников. Данные
установленного приложения и его настройки не удаляйте ради отката APK.
См. [журнал и точные commit IDs](docs/marathon-progress.md).

## Лицензия

Исходники распространяются на условиях [GPL-2.0](LICENSE). Сведения об
авторстве и лицензиях компонентов сохранены [в отдельном документе](docs/credits.md)
и в соответствующих исходниках.
