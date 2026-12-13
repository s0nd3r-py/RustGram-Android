<h1 align="center">RustGram</h1>

<p align="center">Неофициальный клиент Telegram для Android с ядром на Rust.</p>

<p align="center">
  <strong><a href="https://github.com/s0nd3r-py/RustGram-Android/releases/latest">Скачать APK</a></strong> ·
  <a href="CHANGELOG.md">Что нового</a> ·
  <a href="docs/development.md">Собрать из исходников</a>
</p>

<p align="center">
  <img src=".github/assets/screenshots/appearance.png" width="30%" alt="Выбор темы и настройка оформления">
  <img src=".github/assets/screenshots/plugins.png" width="30%" alt="Управление плагинами">
  <img src=".github/assets/screenshots/power-saving.png" width="30%" alt="Настройки энергосбережения и анимаций">
</p>

## Установка

Откройте [последний релиз](https://github.com/s0nd3r-py/RustGram-Android/releases/latest) и скачайте APK из раздела **Assets**. Если не знаете архитектуру устройства, выберите файл `universal.apk`. Для большинства современных смартфонов подойдёт `arm64-v8a.apk`, для 32-битных ARM-устройств — `armeabi-v7a.apk`.

## Что можно настроить

- **Интерфейс.** Выберите тему, палитру, форму аватаров и расположение навигации.
- **Профиль.** Поставьте фото, GIF или видео на баннер. Покажите друзьям, что слушаете или во что играете.
- **Анимации.** Отключите отдельные эффекты в настройках энергосбережения.
- **Плагины.** Подключите браузер на GeckoView или модуль для ботов на Python.

Настройки можно экспортировать и перенести на другое устройство. Для отображения активности нужны разрешения Android, для синхронизации статуса — настроенный Cloudflare Worker.

## Разработка

Интерфейс написан на [Java и Kotlin](TMessagesProj/). [Ядро на Rust](rustgram-core/) отвечает за MTProto, поиск и обработку медиа. Android обращается к нему через JNI и UniFFI. [Cloudflare Worker](cloudflare-worker/) обслуживает статусы, метаданные баннеров и комнаты компаньона.

[Сборка и тесты](docs/development.md) · [Результаты проверок](docs/verification.md) · [Журнал работ](docs/marathon-progress.md) · [GitHub Actions](https://github.com/s0nd3r-py/RustGram-Android/actions/workflows/build_rustgram.yml)

[GPL-2.0](LICENSE) · [Авторы и лицензии компонентов](docs/credits.md)
