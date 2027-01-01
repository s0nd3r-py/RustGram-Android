<h1 align="center">
  <img src="assets/banner.png" width="960" alt="RustGram">
</h1>

<p align="center">
  RustGram — неофициальный клиент Telegram для Android с нативным ядром на Rust. В нём можно менять стиль интерфейса, оформлять профиль и расширять возможности клиента плагинами.
</p>

<p align="center">
  <a href="https://github.com/s0nd3r-py/RustGram-Android/releases/latest"><img alt="Последний релиз" src="https://img.shields.io/github/v/release/s0nd3r-py/RustGram-Android?label=%D0%A0%D0%B5%D0%BB%D0%B8%D0%B7&amp;color=884817&amp;style=flat-square&amp;labelColor=1b1f27"></a>
  <a href="https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml"><img alt="Сборка основной ветки" src="https://img.shields.io/github/actions/workflow/status/s0nd3r-py/RustGram-Android/build_rustgram.yml?branch=main&amp;label=%D0%A1%D0%B1%D0%BE%D1%80%D0%BA%D0%B0&amp;style=flat-square&amp;labelColor=1b1f27"></a>
  <a href="LICENSE"><img alt="Лицензия GNU GPLv3" src="https://img.shields.io/badge/%D0%9B%D0%B8%D1%86%D0%B5%D0%BD%D0%B7%D0%B8%D1%8F-GPLv3-303a49?style=flat-square&amp;labelColor=1b1f27"></a>
  <a href="#установка"><img alt="Android 7.0 и новее" src="https://img.shields.io/badge/%D0%9F%D0%BB%D0%B0%D1%82%D1%84%D0%BE%D1%80%D0%BC%D0%B0-Android%207.0%2B-303a49?style=flat-square&amp;labelColor=1b1f27"></a>
  <a href="#архитектура"><img alt="Rust, Kotlin и C++" src="https://img.shields.io/badge/%D0%A1%D1%82%D0%B5%D0%BA-Rust%20%2F%20Kotlin%20%2F%20C%2B%2B-303a49?style=flat-square&amp;labelColor=1b1f27"></a>
</p>

<p align="center">
  <strong><a href="https://github.com/s0nd3r-py/RustGram-Android/releases/latest">Скачать APK</a></strong>
</p>

<p align="center">
  <a href="#возможности">Возможности</a> · <a href="#архитектура">Архитектура</a> · <a href="#сборка">Сборка</a> · <a href="#плагины">Плагины</a> · <a href="#контрибьюторам">Контрибьюторам</a>
</p>

## Возможности

- **Интерфейс.** Четыре стиля — стандартный, iOS Liquid Glass, MIUIX и Material You. Поддерживаются импорт тем `.tgios-theme` и языковых пакетов iOS, выбор формы аватаров и настройка отдельных анимаций.
- **Профили и аккаунты.** Баннер профиля с изображением, GIF или видео, переключение между аккаунтами и поддержка до 20 аккаунтов в клиенте.
- **Медиа и хранение.** В ядро на Rust вынесены операции с SQLite и отдельные задачи обработки медиа. В частности, клиент распаковывает TGS потоково и ограничивает объём распакованных данных.
- **Расширения.** Импорт Python-плагинов `.plugin`, настройки установленных плагинов и расширение меню клиента.

### Интерфейс

| Внешний вид | Энергосбережение |
| :---: | :---: |
| <img src=".github/assets/screenshots/appearance.png" width="248" alt="Выбор стиля интерфейса, палитры и шрифта"> | <img src=".github/assets/screenshots/power-saving.png" width="248" alt="Настройки энергосбережения и анимаций"> |

## Архитектура

- [Android-клиент](TMessagesProj/) на Java и Kotlin отвечает за экраны, взаимодействие с пользователем и состояние приложения.
- [Нативный слой](TMessagesProj/jni/) на C/C++ подключает компоненты Telegram, включая сетевой слой `tgnet`, и библиотеки обработки медиа.
- [`rustgram-core`](rustgram-core/) использует Tokio для асинхронных задач, `rusqlite` для SQLite и реализует часть сетевой и медиалогики. Android-код вызывает Rust через JNI и сгенерированные привязки Kotlin (UniFFI).

## Установка

В [последнем выпуске](https://github.com/s0nd3r-py/RustGram-Android/releases/latest) откройте список файлов и скачайте APK с номером версии из заголовка выпуска. Для большинства современных устройств подойдёт `arm64-v8a`, для 32-разрядных ARM-устройств — `armeabi-v7a`. Если архитектура неизвестна, выберите `universal`. Требуется Android 7.0 или новее.

## Сборка

1. Клонируйте репозиторий вместе с подмодулями.

   ```bash
   git clone --recurse-submodules https://github.com/s0nd3r-py/RustGram-Android.git
   cd RustGram-Android
   ```

2. Установите JDK 17, Android SDK 36, Build Tools 36.0.0, NDK 27.2.12479018 и CMake 3.22.1. Задайте `ANDROID_HOME` или `sdk.dir` в локальном `local.properties`. Для `cargo-ndk` укажите путь к этому NDK через `ANDROID_NDK_HOME`.
3. Установите стабильный Rust через `rustup`, `cargo-ndk` и цели для двух архитектур. Задайте свои учётные данные Telegram API через `TELEGRAM_APP_ID` и `TELEGRAM_APP_HASH`.

   ```bash
   cargo install cargo-ndk --locked
   rustup target add aarch64-linux-android armv7-linux-androideabi
   ```

4. Соберите APK через Gradle Wrapper. В Windows запустите ту же команду из Git Bash.

   ```bash
   ./gradlew :TMessagesProj_App:assembleAfatRelease \
     -PABI_FILTERS=arm64-v8a,armeabi-v7a \
     -PRUST_ABIS=arm64-v8a,armeabi-v7a --build-cache
   ```

   APK появится в `TMessagesProj_App/build/outputs/apk/`. Дополнительные требования к нативным компонентам и подписи описаны в [руководстве по сборке](docs/development.md#android).

Сборка в CI запускается для запросов на слияние. В своём форке её также можно запустить вручную через [Build RustGram APK](.github/workflows/build_rustgram.yml) и скачать результат из артефактов прогона. Для обновления установленной версии используйте APK с той же подписью. [GitHub Actions](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml)

## Плагины

В настройках плагинов можно импортировать файл `.plugin`, загрузить его по ссылке или вставить код. Поддерживается часть API exteraGram, в том числе обработчики исходящих сообщений и пункты меню. Совместимость зависит от методов и модулей, которые использует плагин. Включайте плагины, исходному коду которых доверяете.

Доступные методы описаны в [модулях совместимости](TMessagesProj/plugin-runtime/sdk). Примеры плагинов есть в [проверках Python-среды](Tools/tests/isolated_plugins.py).

## Контрибьюторам

Проверьте открытые [обращения и предложения](https://github.com/s0nd3r-py/RustGram-Android/issues), чтобы найти задачу или обсудить идею. Перед изменениями прочитайте [правила участия](.github/CONTRIBUTING.md). Для уязвимостей используйте [приватный канал](.github/SECURITY.md).

Текущие направления работы — стабильность уведомлений и медиа, согласованность стилей интерфейса и совместимость плагинов. Ход работы отражают [открытые задачи](https://github.com/s0nd3r-py/RustGram-Android/issues) и [журнал изменений](CHANGELOG.md).

## Лицензия и благодарности

Репозиторий распространяется по [GNU GPLv3](LICENSE). Для отдельных компонентов действуют их лицензии и [дополнительные условия Cherrygram](ADDITIONAL_TERMS.md).

RustGram — независимый проект без связи с командой Telegram. Спасибо авторам [Telegram for Android](https://github.com/DrKLO/Telegram), [Cherrygram](https://github.com/arsLan4k1390/Cherrygram) и других компонентов, перечисленных в [сведениях об авторах и лицензиях](docs/credits.md).
