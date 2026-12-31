🎉 RustGram 0.2.8 — Стабильность, уведомления и модернизация

🔔 Исправление доставки уведомлений
• Устранён критический баг со статическим `CountDownLatch` в `PushListenerController`: после первого push-уведомления последующие могли обрываться до завершения обработки и показа; заменено на локальный latch с таймаутом 8 с и защитой от вызова на main/stage потоках
• Исправлена обрезка 64-битных Telegram user ID до `int` при разборе `user_id` в FCM-payload (`Long.parseLong` с защитой от `NumberFormatException`)
• Исправлена инвертированная проверка в `MessagesController.unregistedPush()` (ранее отписка отправлялась только при пустом токене)
• Исправлена регистрация `registerForPush`: проверка актуального `pushString`/`pushType`, поколение запросов для отмены устаревших ответов, сохранение токена в `SharedConfig`, экспоненциальные повторы получения FCM-токена и повторная проверка Google Play Services при временной недоступности
• Добавлена проверка целостности 256-байтного `pushAuthKey` (и 8-байтного `pushAuthKeyId`) при загрузке в `SharedConfig`, регистрации и расшифровке push-сообщений
• Выровнено чтение настроек `pushService` / `pushConnection` между `ApplicationLoader`, `NotificationsService`, `ConnectionsManager` и экраном настроек (`getNotificationsSettings(currentAccount)`) с единым значением по умолчанию `keepAliveService`
• Исправлено подавление уведомлений при свёрнутом приложении и включённом экране (`isChatVisible` учитывает `mainInterfacePaused` и `openedTopicId`), а также изоляция кэша настроек топиков форумов
• Удалена запись токенов, ключей и содержимого/ID сообщений в логи; добавлено безопасное логирование статусов без секретов

⚡ Производительность, медиа и стабильность
• Потоковая и ограниченная по объёму (16 МБ) распаковка TGS и виджетов через Rust (`inflate_widget_bytes` и потоковый `decompress_tgs_file`) с резервным ограниченным декодером в `ImageLoader` и `WidgetMedia`
• Перенесены точечные исправления из CherryGram 11.8.0: `ItemOptions` не скрывает статус-бар при отключённом размытии фона, `NativeLoader` сохраняет диагностику ошибок загрузки из APK, `VideoEditedInfo.canAutoPlaySourceVideo()` учитывает обрезку кружков
• Добавлены защиты от падений в `MediaActionDrawable` (`Theme.playPauseAnimator != null`) и `LoginActivity` (проверка длины `codeField`)
• Обновлена библиотека `com.google.zxing:core` до `3.6.0` (как в Telegram Android 13.5.0)

🧩 Плагины и настройки
• Улучшен поиск настроек, подтверждение включения сторонних плагинов с проверкой digest, кнопка перезагрузки активных плагинов и обновление локализации (RU/EN/UK)
