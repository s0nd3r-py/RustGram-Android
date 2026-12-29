package me.s0nd3r.rustgram.features

import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.BaseFragment
import uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramDebugConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramExperimentalConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig
import uz.unnarsx.cherrygram.preferences.CherrygramPreferencesNavigator

object RustFeatureCatalog {

    enum class Category(private val title: Int) {
        CORE_UI(R.string.RG_Category_CORE_UI),
        PETS(R.string.RG_Category_PETS),
        PRESENCE(R.string.RG_Category_PRESENCE),
        PRIVACY(R.string.RG_Category_PRIVACY),
        CHATS(R.string.RG_Category_CHATS),
        MEDIA(R.string.RG_Category_MEDIA),
        PERFORMANCE(R.string.RG_Category_PERFORMANCE),
        POWER(R.string.RG_Category_POWER);

        val localizedTitle: String get() = getString(title)
    }

    data class FeatureEntry(
        val id: String,
        val category: Category,
        val title: String,
        val subtitle: String = "",
        val keywords: String = "",
        val isToggle: Boolean = true,
        val getChecked: (() -> Boolean)? = null,
        val setChecked: ((Boolean) -> Unit)? = null,
        val getValueText: (() -> String)? = null,
        val onClick: ((BaseFragment) -> Unit)? = null
    )

    private fun toggle(
        id: String,
        cat: Category,
        title: String,
        sub: String,
        kw: String,
        getter: () -> Boolean,
        setter: (Boolean) -> Unit
    ): FeatureEntry = FeatureEntry(
        id = id,
        category = cat,
        title = title,
        subtitle = sub,
        keywords = kw,
        isToggle = true,
        getChecked = getter,
        setChecked = { next ->
            val old = getter()
            setter(next)
            RustControlCenterConfig.recordChange(id, title, old.toString(), next.toString())
            RustControlCenterConfig.notifyUiChanged()
        }
    )

    private fun action(
        id: String,
        cat: Category,
        title: String,
        sub: String = "",
        kw: String = "",
        valueProvider: (() -> String)? = null,
        handler: (BaseFragment) -> Unit
    ): FeatureEntry = FeatureEntry(
        id = id,
        category = cat,
        title = title,
        subtitle = sub,
        keywords = kw,
        isToggle = false,
        getValueText = valueProvider,
        onClick = handler
    )

    // Read-only shortcuts keep authentication, permission checks and consent in the owning screen.
    private fun settingLink(
        id: String, category: Category, title: Int, keywords: String, row: String, enabled: () -> Boolean
    ) = action(id, category, getString(title), kw = keywords, valueProvider = {
        getString(if (enabled()) R.string.NotificationsOn else R.string.NotificationsOff)
    }) { host ->
        val screen = if (category == Category.PRIVACY) CherrygramPreferencesNavigator.createPrivacy(host)
            else CherrygramPreferencesNavigator.createProfileCustomization(host)
        (screen as? BaseCGPreferencesEntry)?.scrollToRow(row, null)
    }

    @JvmStatic
    fun getAllFeatures(): List<FeatureEntry> {
        val list = ArrayList<FeatureEntry>(150)
        list += action(
            "chat_effects", Category.CHATS,
            "Локальный Premium и эффекты чата",
            "Эмодзи-статус для себя, анимация набора и 10 эффектов редактирования",
            "premium local typing edit animation премиум анимация набор редактирование"
        ) { it.presentFragment(uz.unnarsx.cherrygram.preferences.RustChatEffectsEntry()) }

        // 1. CORE & INTERFACE (22)
        list += toggle(
            "vanilla_mode", Category.CORE_UI,
            "Чистый Telegram (Vanilla Mode)",
            "Мгновенно отключает все кастомные оверлеи, баннеры и статусы без потери настроек",
            "vanilla clean telegram чистый сток bypass",
            { RustControlCenterConfig.vanillaModeEnabled },
            { RustControlCenterConfig.vanillaModeEnabled = it }
        )
        list += toggle(
            "minimalist_mode", Category.CORE_UI,
            "Минималистичный режим без визуального шума",
            "Убирает декоративный снег и лишние бейджи",
            "minimalist noise minimal минимализм",
            { RustControlCenterConfig.minimalistNoNoiseMode },
            { RustControlCenterConfig.minimalistNoNoiseMode = it }
        )
        list += toggle("main_tabs", Category.CORE_UI, "Нижние главные вкладки", "Панель навигации внизу экрана", "tabs bottom вкладки", { CherrygramAppearanceConfig.showMainTabs }, { CherrygramAppearanceConfig.showMainTabs = it })
        list += toggle("tabs_swipe_settings", Category.CORE_UI, "Свайп по вкладкам открывает настройки", "", "swipe settings вкладки", { CherrygramAppearanceConfig.openSettingsBySwipe }, { CherrygramAppearanceConfig.openSettingsBySwipe = it })
        list += toggle("tabs_search", Category.CORE_UI, "Поиск на главной панели вкладок", "", "search tabs поиск", { CherrygramAppearanceConfig.showSearchInTabs }, { CherrygramAppearanceConfig.showSearchInTabs = it })
        list += toggle("tabs_titles", Category.CORE_UI, "Подписи на нижних вкладках", "", "titles tabs подписи", { CherrygramAppearanceConfig.showMainTabsTitle }, { CherrygramAppearanceConfig.showMainTabsTitle = it })
        list += toggle("tabs_force_chats", Category.CORE_UI, "При запуске всегда открывать Чаты", "", "startup chats вкладка", { CherrygramAppearanceConfig.mainTabsForceOpenChats }, { CherrygramAppearanceConfig.mainTabsForceOpenChats = it })
        list += toggle("folders_bottom", Category.CORE_UI, "Панель папок внизу списка", "", "folders bottom папки", { CherrygramAppearanceConfig.foldersAtBottom }, { CherrygramAppearanceConfig.foldersAtBottom = it })
        list += toggle("folders_hide_all", Category.CORE_UI, "Скрыть вкладку «Все чаты»", "", "all chats hide папки", { CherrygramAppearanceConfig.tabsHideAllChats }, { CherrygramAppearanceConfig.tabsHideAllChats = it })
        list += toggle("folders_no_unread", Category.CORE_UI, "Скрыть счётчики непрочитанного на папках", "", "counter folders", { CherrygramAppearanceConfig.tabsNoUnread }, { CherrygramAppearanceConfig.tabsNoUnread = it })
        list += toggle("folders_include_muted", Category.CORE_UI, "Учитывать беззвучные чаты в счётчике", "", "muted counter", { CherrygramAppearanceConfig.tabsIncludeMutedInCounter }, { CherrygramAppearanceConfig.tabsIncludeMutedInCounter = it })
        list += toggle("folder_name_header", Category.CORE_UI, "Название папки в шапке", "", "folder header", { CherrygramAppearanceConfig.folderNameInHeader }, { CherrygramAppearanceConfig.folderNameInHeader = it })
        list += toggle("folder_stroke", Category.CORE_UI, "Обводка на вкладках папок", "", "tab stroke", { CherrygramAppearanceConfig.tabStyleStroke }, { CherrygramAppearanceConfig.tabStyleStroke = it })
        list += toggle("center_title", Category.CORE_UI, "Заголовок приложения по центру", "", "center title header", { CherrygramAppearanceConfig.centerTitle }, { CherrygramAppearanceConfig.centerTitle = it })
        list += toggle("hide_search_field", Category.CORE_UI, "Скрывать строку поиска при прокрутке", "", "search hide", { CherrygramAppearanceConfig.hideSearchFiled }, { CherrygramAppearanceConfig.hideSearchFiled = it })
        list += toggle("snow_actionbar", Category.CORE_UI, "Снег в шапке чатов", "", "snow эффект", { CherrygramAppearanceConfig.drawSnowInActionBar }, { CherrygramAppearanceConfig.drawSnowInActionBar = it })
        list += toggle("snow_chat", Category.CORE_UI, "Снег на фоне чата", "", "snow chat", { CherrygramChatsConfig.drawSnowInChat }, { CherrygramChatsConfig.drawSnowInChat = it })
        list += toggle("disable_dividers", Category.CORE_UI, "Скрыть разделители строк", "", "dividers линии", { CherrygramAppearanceConfig.disableDividers }, { CherrygramAppearanceConfig.disableDividers = it })
        list += toggle("new_profile_design", Category.CORE_UI, "Современный дизайн профиля", "", "profile design", { CherrygramAppearanceConfig.newProfileDesign }, { CherrygramAppearanceConfig.newProfileDesign = it })
        list += toggle("round_profile_actions", Category.CORE_UI, "Скруглённые кнопки действий в профиле", "", "profile buttons", { CherrygramAppearanceConfig.roundProfileActions }, { CherrygramAppearanceConfig.roundProfileActions = it })
        list += toggle("show_accounts_drawer", Category.CORE_UI, "Быстрые аккаунты в боковом меню", "", "accounts drawer аккаунты", { CherrygramAppearanceConfig.showAccounts }, { CherrygramAppearanceConfig.showAccounts = it })

        // 2. CLAWD & PIXEL PETS
        list += action("pixel_pets_picker", Category.PETS, "Pixel Pets", "Выбор питомца из claude-pets и Clawd с синхронизацией", "pixel pets cat dog frog bunny hamster penguin slime clawd питомцы", handler = {
            it.presentFragment(me.s0nd3r.rustgram.pet.PixelPetsActivity())
        })
        list += action("pixel_pets_settings", Category.PETS, "Настройки Pixel Pets", "Отображение, скорость анимации, экономный режим", "pixel pets settings animation eco настройки питомцы", handler = {
            it.presentFragment(me.s0nd3r.rustgram.pet.PixelPetsSettingsActivity())
        })
        list += settingLink("pet_realtime_sync", Category.PETS, R.string.RG_ClawdPet_RealtimeSync, "pet websocket sync clawd", "petRealtimeSync") { CherrygramAppearanceConfig.petRealtimeSync }
        list += toggle("pet_low_fps_guard", Category.PETS, "Авто-пауза пета при низком FPS / скролле", "", "pet fps battery", { RustControlCenterConfig.autoHidePetOnLowFps }, { RustControlCenterConfig.autoHidePetOnLowFps = it })
        list += toggle("pet_high_bounce", Category.PETS, "Усиленный отскок при броске пета", "Экспериментальный физический импульс", "pet bounce physics", { RustControlCenterConfig.expPetHighBounce }, { RustControlCenterConfig.expPetHighBounce = it })
        list += action("pet_mode_open", Category.PETS, "Режим отображения пета Clawd", "Везде / В чатах / Выключен", "pet mode clawd", handler = {
            (CherrygramPreferencesNavigator.createAppearance(it) as? uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry)?.scrollToRow("clawdPetMode", null)
        })
        list += action("pet_idle_opacity", Category.PETS, "Прозрачность спящего пета", "Ползунок 25% – 100%", "pet opacity прозрачность", { "${CherrygramAppearanceConfig.petIdleOpacityPct}%" }) { f ->
            val ctx = f.parentActivity ?: return@action
            val rp = f.resourceProvider
            var pending = CherrygramAppearanceConfig.petIdleOpacityPct.coerceIn(25, 100)
            val box = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val pad = org.telegram.messenger.AndroidUtilities.dp(20f)
                setPadding(pad, org.telegram.messenger.AndroidUtilities.dp(12f), pad, org.telegram.messenger.AndroidUtilities.dp(4f))
            }
            val label = android.widget.TextView(ctx).apply {
                text = "Прозрачность: $pending%"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f)
                typeface = org.telegram.messenger.AndroidUtilities.bold()
                setTextColor(org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_dialogTextBlack, rp))
                gravity = android.view.Gravity.CENTER_HORIZONTAL
            }
            val seek = org.telegram.ui.Components.SeekBarView(ctx, rp).apply {
                setReportChanges(true)
                setProgress((pending - 25) / 75f)
                setDelegate(object : org.telegram.ui.Components.SeekBarView.SeekBarViewDelegate {
                    override fun onSeekBarDrag(stop: Boolean, progress: Float) {
                        pending = (25 + Math.round(progress * 75f)).coerceIn(25, 100)
                        label.text = "Прозрачность: $pending%"
                    }
                    override fun onSeekBarPressed(pressed: Boolean) {}
                })
            }
            box.addView(label, org.telegram.ui.Components.LayoutHelper.createLinear(org.telegram.ui.Components.LayoutHelper.MATCH_PARENT, org.telegram.ui.Components.LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 8f))
            box.addView(seek, org.telegram.ui.Components.LayoutHelper.createLinear(org.telegram.ui.Components.LayoutHelper.MATCH_PARENT, 38))
            org.telegram.ui.ActionBar.AlertDialog.Builder(ctx, rp)
                .setTitle("Прозрачность спящего пета")
                .setView(box)
                .setPositiveButton(org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.Save)) { _, _ ->
                    CherrygramAppearanceConfig.petIdleOpacityPct = pending
                    RustControlCenterConfig.recordChange("pet_opacity", "Pet Idle Opacity", "", "$pending%")
                    RustControlCenterConfig.notifyUiChanged()
                    f.fragmentView?.invalidate()
                }
                .setNegativeButton(org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.Cancel), null)
                .show()
        }

        // 3. BANNER & LIVE PRESENCE (12)
        list += settingLink("show_other_banners", Category.PRESENCE, R.string.RG_Banner_ShowOthers, "banner profile баннер", "showOtherBanners") { CherrygramAppearanceConfig.showOtherBannersEnabled }
        list += settingLink("share_presence", Category.PRESENCE, R.string.RG_Presence_Share, "discord activity presence", "sharePresence") { CherrygramAppearanceConfig.sharePresenceEnabled }
        list += settingLink("presence_voice", Category.PRESENCE, R.string.RG_Presence_ShareVoice, "voice chat status", "shareVoice") { CherrygramAppearanceConfig.sharePresenceEnabled && CherrygramAppearanceConfig.presenceShareVoice }
        list += settingLink("presence_games", Category.PRESENCE, R.string.RG_Presence_ShareGames, "game roblox usage", "shareGames") { CherrygramAppearanceConfig.sharePresenceEnabled && CherrygramAppearanceConfig.presenceShareGames }
        list += settingLink("presence_music", Category.PRESENCE, R.string.RG_Presence_ShareMusic, "music spotify audio", "shareMusic") { CherrygramAppearanceConfig.sharePresenceEnabled && CherrygramAppearanceConfig.presenceShareMusic }
        list += toggle("profile_channel_preview", Category.PRESENCE, "Превью прикреплённого канала в профиле", "", "channel profile", { CherrygramAppearanceConfig.profileChannelPreview }, { CherrygramAppearanceConfig.profileChannelPreview = it })
        list += toggle("profile_birthdate", Category.PRESENCE, "Показывать дату рождения в профиле", "", "birthday profile", { CherrygramAppearanceConfig.profileBirthDatePreview }, { CherrygramAppearanceConfig.profileBirthDatePreview = it })
        list += toggle("profile_business", Category.PRESENCE, "Показывать бизнес-инфо в профиле", "", "business profile", { CherrygramAppearanceConfig.profileBusinessPreview }, { CherrygramAppearanceConfig.profileBusinessPreview = it })
        list += toggle("profile_bg_color", Category.PRESENCE, "Цветной фон обложки профиля Telegram", "", "profile color", { CherrygramAppearanceConfig.profileBackgroundColor }, { CherrygramAppearanceConfig.profileBackgroundColor = it })
        list += toggle("profile_bg_emoji", Category.PRESENCE, "Эмодзи-паттерн обложки профиля", "", "profile emoji", { CherrygramAppearanceConfig.profileBackgroundEmoji }, { CherrygramAppearanceConfig.profileBackgroundEmoji = it })
        list += toggle("show_id_dc", Category.PRESENCE, "Показывать ID и DC в профиле", "", "id dc datacenter", { CherrygramAppearanceConfig.showIDDC }, { CherrygramAppearanceConfig.showIDDC = it })
        list += action("open_banner_activity", Category.PRESENCE, getString(R.string.RG_CosmeticsProfile), "", "banner worker ping cosmetics avatar профиль шрифт имя", handler = { CherrygramPreferencesNavigator.createProfileCustomization(it) })

        // 4. PRIVACY & SECURITY (20)
        list += toggle("ghost_read", Category.PRIVACY, "Призрак: не читать сообщения", "Не отправляет галочку прочтения собеседнику", "ghost read не читать", { CherrygramPrivacyConfig.ghostDontReadMessages }, { CherrygramPrivacyConfig.ghostDontReadMessages = it })
        list += toggle("ghost_typing", Category.PRIVACY, "Призрак: скрыть «печатает…»", "Не отправляет статус набора текста", "ghost typing печатает", { CherrygramPrivacyConfig.ghostDontSendTyping }, { CherrygramPrivacyConfig.ghostDontSendTyping = it })
        list += toggle("ghost_online", Category.PRIVACY, "Призрак: не отправлять статус Online", "", "ghost online оффлайн", { CherrygramPrivacyConfig.ghostDontSendOnline }, { CherrygramPrivacyConfig.ghostDontSendOnline = it })
        list += toggle("hide_typing_dialogs", Category.PRIVACY, "Скрыть индикатор набора в списке диалогов", "", "typing dialogs", { CherrygramCoreConfig.hideTypingInDialogs }, { CherrygramCoreConfig.hideTypingInDialogs = it })
        list += toggle("anti_recall", Category.PRIVACY, "Анти-удаление (сохранять удалённые сообщения)", "", "deleted messages антиудаление", { CherrygramPrivacyConfig.saveDeletedMessages }, { CherrygramPrivacyConfig.saveDeletedMessages = it })
        list += toggle("edit_history", Category.PRIVACY, "Сохранять историю правок сообщений", "", "edit history история", { CherrygramPrivacyConfig.saveEditHistory }, { CherrygramPrivacyConfig.saveEditHistory = it })
        list += toggle("strip_utm", Category.PRIVACY, "Очищать UTM и трекеры в ссылках", "", "utm trackers url", { CherrygramPrivacyConfig.stripUrlTrackers }, { CherrygramPrivacyConfig.stripUrlTrackers = it })
        list += toggle("url_safety_guard", Category.PRIVACY, "Предупреждение о подозрительных доменах", "", "phishing url safety", { CherrygramCoreConfig.urlSafetyGuard }, { CherrygramCoreConfig.urlSafetyGuard = it })
        list += toggle("streamer_privacy", Category.PRIVACY, "Режим стримера (скрывать приватные данные)", "Маскирует чувствительные элементы при демонстрации", "streamer screen recording", { RustControlCenterConfig.streamerPrivacyMode }, { RustControlCenterConfig.streamerPrivacyMode = it })
        list += toggle("confirm_large_chat", Category.PRIVACY, "Подтверждать отправку в больших чатах", "Запрос при >50 участников", "confirm send large group", { RustControlCenterConfig.confirmSendLargeChat }, { RustControlCenterConfig.confirmSendLargeChat = it })
        list += toggle("night_send_guard", Category.PRIVACY, "Ночной страж отправки (23:00–07:00)", "Предлагает отложить сообщение или отправить тихо", "night send quiet", { RustControlCenterConfig.nightSendGuard }, { RustControlCenterConfig.nightSendGuard = it })
        list += toggle("confirm_calls", Category.PRIVACY, "Подтверждение исходящих звонков", "", "call confirm звонок", { CherrygramCoreConfig.confirmOutgoingCalls }, { CherrygramCoreConfig.confirmOutgoingCalls = it })
        list += toggle("hide_phone_profile", Category.PRIVACY, "Скрыть номер телефона в профилях", "", "phone hide", { CherrygramAppearanceConfig.profileHidePhoneNumber }, { CherrygramAppearanceConfig.profileHidePhoneNumber = it })
        list += toggle("hide_proxy_sponsor", Category.PRIVACY, "Скрыть спонсорский канал прокси", "", "proxy sponsor", { CherrygramPrivacyConfig.hideProxySponsor }, { CherrygramPrivacyConfig.hideProxySponsor = it })
        list += settingLink("hide_archive", Category.PRIVACY, R.string.SP_HideArchive, "archive hide", "hideArchive") { CherrygramPrivacyConfig.hideArchiveFromChatsList }
        list += settingLink("bio_archive", Category.PRIVACY, R.string.RG_CompactLockArchive, "biometrics archive биометрия", "lockArchivedChats") { CherrygramPrivacyConfig.askBiometricsToOpenArchive }
        list += settingLink("bio_encrypted", Category.PRIVACY, R.string.RG_CompactLockSecret, "biometrics secret биометрия", "lockSecretChats") { CherrygramPrivacyConfig.askBiometricsToOpenEncrypted }
        list += settingLink("bio_chat", Category.PRIVACY, R.string.RG_CompactLockChats, "biometrics chat биометрия", "lockChats") { CherrygramPrivacyConfig.askBiometricsToOpenChat }
        list += settingLink("pin_delete", Category.PRIVACY, R.string.SP_AskPinBeforeDelete, "pin delete", "askPasscodeToDelete") { CherrygramPrivacyConfig.askPasscodeBeforeDelete }
        list += settingLink("allow_sys_passcode", Category.PRIVACY, R.string.SP_AllowUseSystemPasscode, "system passcode", "useSystemPin") { CherrygramPrivacyConfig.allowSystemPasscode }

        // 5. CHATS, COMPOSE & SHORTCUTS (30)
        list += toggle("ios_input", Category.CHATS, "Поле ввода сообщений в стиле iOS", "", "ios input compose", { CherrygramChatsConfig.iOSMessageInputField }, { CherrygramChatsConfig.iOSMessageInputField = it })
        list += toggle("center_chat_title", Category.CHATS, "Центрировать имя собеседника в шапке чата", "", "chat title center", { CherrygramChatsConfig.centerChatTitle }, { CherrygramChatsConfig.centerChatTitle = it })
        list += toggle("adaptive_chat_title", Category.CHATS, "Адаптивная ширина заголовка чата", "", "adaptive title", { CherrygramChatsConfig.centerChatTitle_AdaptiveWidth }, { CherrygramChatsConfig.centerChatTitle_AdaptiveWidth = it })
        list += toggle("unread_back_badge", Category.CHATS, "Счётчик непрочитанного на кнопке Назад", "", "unread back badge", { CherrygramChatsConfig.unreadBadgeOnBackButton }, { CherrygramChatsConfig.unreadBadgeOnBackButton = it })
        list += toggle("char_counter", Category.CHATS, "Счётчик символов при вводе сообщения", "", "character counter length", { RustControlCenterConfig.showCharCounter }, { RustControlCenterConfig.showCharCounter = it })
        list += toggle("text_macros", Category.CHATS, "Текстовые макросы (;shrug, ;ty, ;ok)", "Автозамена сокращений при вводе", "macros snippets expand", { RustControlCenterConfig.enableTextMacros }, { RustControlCenterConfig.enableTextMacros = it })
        list += toggle("auto_quote", Category.CHATS, "Автоцитирование при ответе на текст", "", "quote reply", { CherrygramChatsConfig.autoQuoteReplies }, { CherrygramChatsConfig.autoQuoteReplies = it })
        list += toggle("hide_send_as", Category.CHATS, "Скрыть выбор отправки «От имени канала»", "", "send as channel", { CherrygramChatsConfig.hideSendAsChannel }, { CherrygramChatsConfig.hideSendAsChannel = it })
        list += toggle("hide_mute_btn", Category.CHATS, "Скрыть кнопку Вкл/Выкл звук в каналах", "", "mute channel", { CherrygramChatsConfig.hideMuteUnmuteButton }, { CherrygramChatsConfig.hideMuteUnmuteButton = it })
        list += toggle("confirm_stickers", Category.CHATS, "Подтверждать отправку стикеров", "", "sticker confirm", { CherrygramChatsConfig.confirmSendStickers }, { CherrygramChatsConfig.confirmSendStickers = it })
        list += toggle("disable_swipe_next", Category.CHATS, "Отключить переход к следующему каналу", "", "swipe next channel", { CherrygramChatsConfig.disableSwipeToNext }, { CherrygramChatsConfig.disableSwipeToNext = it })
        list += toggle("wide_msgs", Category.CHATS, "Широкие пузыри сообщений в чате", "", "wide bubbles", { CherrygramMessagesConfig.wideMessagesLayout }, { CherrygramMessagesConfig.wideMessagesLayout = it })
        list += toggle("fwd_msg_date", Category.CHATS, "Дата оригинального пересланного сообщения", "", "forward date", { CherrygramAppearanceConfig.msgForwardDate }, { CherrygramAppearanceConfig.msgForwardDate = it })
        list += toggle("pencil_edited", Category.CHATS, "Иконка карандаша для «изменено»", "", "edited pencil", { CherrygramAppearanceConfig.showPencilIcon }, { CherrygramAppearanceConfig.showPencilIcon = it })
        list += toggle("replace_edited_icon", Category.CHATS, "Заменить слово «изменено» компактной иконкой", "", "edited icon", { CherrygramChatsConfig.replaceEditedWithIcon }, { CherrygramChatsConfig.replaceEditedWithIcon = it })
        list += toggle("show_seconds", Category.CHATS, "Показывать секунды во времени сообщений", "", "seconds timestamp", { CherrygramAppearanceConfig.showSeconds }, { CherrygramAppearanceConfig.showSeconds = it })
        list += toggle("hide_date_scroll", Category.CHATS, "Скрывать плавающую дату при прокрутке", "", "date scroll", { CherrygramChatsConfig.hideDateOnScroll }, { CherrygramChatsConfig.hideDateOnScroll = it })
        list += toggle("copy_msg_id", Category.CHATS, "Ярлык копирования ID сообщения", "", "copy message id", { CherrygramChatsConfig.copyMessageIdShortcut }, { CherrygramChatsConfig.copyMessageIdShortcut = it })
        list += toggle("filter_zalgo", Category.CHATS, "Фильтровать Zalgo-спам и сбивающие символы", "", "zalgo spam", { CherrygramCoreConfig.filterZalgo }, { CherrygramCoreConfig.filterZalgo = it })
        list += toggle("unarchive_swipe", Category.CHATS, "Разархивировать свайпом в списке", "", "unarchive swipe", { CherrygramChatsConfig.unarchiveOnSwipe }, { CherrygramChatsConfig.unarchiveOnSwipe = it })
        list += toggle("archive_pull", Category.CHATS, "Открывать Архив потягиванием вверх", "", "archive pull", { CherrygramCoreConfig.archiveOnPull }, { CherrygramCoreConfig.archiveOnPull = it })
        list += toggle("sort_unread", Category.CHATS, "Сортировать чаты по непрочитанным", "", "sort unread", { CherrygramChatsConfig.sortByUnread }, { CherrygramChatsConfig.sortByUnread = it })
        list += toggle("shortcut_jump_begin", Category.CHATS, "В меню чата: В начало переписки", "", "shortcut begin", { CherrygramChatsConfig.shortcut_JumpToBegin }, { CherrygramChatsConfig.shortcut_JumpToBegin = it })
        list += toggle("shortcut_delete_self", Category.CHATS, "В меню чата: Удалить все свои", "", "shortcut delete self", { CherrygramChatsConfig.shortcut_DeleteAll }, { CherrygramChatsConfig.shortcut_DeleteAll = it })
        list += toggle("shortcut_saved", Category.CHATS, "В меню чата: Избранное", "", "shortcut saved", { CherrygramChatsConfig.shortcut_SavedMessages }, { CherrygramChatsConfig.shortcut_SavedMessages = it })
        list += toggle("shortcut_browser", Category.CHATS, "В меню чата: Telegram Браузер", "", "shortcut browser", { CherrygramChatsConfig.shortcut_Browser }, { CherrygramChatsConfig.shortcut_Browser = it })
        list += toggle("blur_behind_msg", Category.CHATS, "Размытие под выделенным сообщением", "", "blur message menu", { CherrygramMessagesConfig.blurBehindMessage }, { CherrygramMessagesConfig.blurBehindMessage = it })
        list += toggle("menu_native_blur", Category.CHATS, "Нативный системный blur меню сообщений", "", "native blur menu", { CherrygramMessagesConfig.msgMenuNativeBlur }, { CherrygramMessagesConfig.msgMenuNativeBlur = it })
        list += toggle("menu_compact", Category.CHATS, "Компактный вид меню сообщения", "", "compact menu", { CherrygramMessagesConfig.msgMenuItemsCompactView }, { CherrygramMessagesConfig.msgMenuItemsCompactView = it })
        list += toggle("msg_filters", Category.CHATS, "Фильтры слов и спама в чатах", "", "message filter", { CherrygramMessagesConfig.enableMsgFilters }, { CherrygramMessagesConfig.enableMsgFilters = it })

        // 6. MEDIA, VOICE & CACHE (18)
        list += toggle("videos_max_q", Category.MEDIA, "Отправлять видео в максимальном качестве", "", "video max quality", { CherrygramDebugConfig.sendVideosAtMaxQuality }, { CherrygramDebugConfig.sendVideosAtMaxQuality = it })
        list += toggle("gif_as_video", Category.MEDIA, "Воспроизводить GIF как плавное видео", "", "gif video", { CherrygramDebugConfig.playGIFsAsVideos }, { CherrygramDebugConfig.playGIFsAsVideos = it })
        list += toggle("hide_video_time", Category.MEDIA, "Скрыть таймкод на миниатюрах видео", "", "video timestamp", { CherrygramDebugConfig.hideVideoTimestamp }, { CherrygramDebugConfig.hideVideoTimestamp = it })
        list += toggle("multi_mic", Category.MEDIA, "Запись с нескольких микрофонов", "", "mic audio", { CherrygramChatsConfig.recordMultiMic }, { CherrygramChatsConfig.recordMultiMic = it })
        list += toggle("record_stereo", Category.MEDIA, "Запись голосовых в стерео", "", "stereo record", { CherrygramChatsConfig.recordInStereo }, { CherrygramChatsConfig.recordInStereo = it })
        list += toggle("mute_sys_sounds", Category.MEDIA, "Отключить системные звуки записи", "", "mute record sound", { CherrygramChatsConfig.muteSystemSounds }, { CherrygramChatsConfig.muteSystemSounds = it })
        list += toggle("voice_autoplay", Category.MEDIA, "Автопереход на следующее голосовое", "", "voice autoplay", { CherrygramChatsConfig.voiceMessagesAutoPlay }, { CherrygramChatsConfig.voiceMessagesAutoPlay = it })
        list += toggle("remember_voice_speed", Category.MEDIA, "Запоминать скорость голосовых сообщений", "", "voice speed", { RustControlCenterConfig.rememberVoiceSpeed }, { RustControlCenterConfig.rememberVoiceSpeed = it })
        list += toggle("auto_pause_call", Category.MEDIA, "Пауза медиа при входящем звонке", "", "call pause music", { RustControlCenterConfig.autoPauseMusicOnCall }, { RustControlCenterConfig.autoPauseMusicOnCall = it })
        list += toggle("confirm_large_dl", Category.MEDIA, "Предупреждать перед скачиванием >50 МБ", "", "large file download", { RustControlCenterConfig.confirmLargeMediaDownload }, { RustControlCenterConfig.confirmLargeMediaDownload = it })
        list += toggle("play_video_vol", Category.MEDIA, "Включать звук видео кнопкой громкости", "", "volume button video", { CherrygramChatsConfig.playVideoOnVolume }, { CherrygramChatsConfig.playVideoOnVolume = it })
        list += toggle("auto_pause_video", Category.MEDIA, "Пауза видео при сворачивании чата", "", "auto pause video", { CherrygramChatsConfig.autoPauseVideo }, { CherrygramChatsConfig.autoPauseVideo = it })
        list += toggle("larger_voice_ui", Category.MEDIA, "Увеличенная волна голосовых сообщений", "", "voice layout", { CherrygramMessagesConfig.largerVoiceMessagesLayout }, { CherrygramMessagesConfig.largerVoiceMessagesLayout = it })
        list += toggle("upload_boost", Category.MEDIA, "Ускорение выгрузки медиафайлов", "", "upload boost speed", { CherrygramCoreConfig.uploadSpeedBoost }, { CherrygramCoreConfig.uploadSpeedBoost = it })
        list += toggle("slow_net", Category.MEDIA, "Режим экономии при медленном интернете", "", "slow network", { CherrygramCoreConfig.slowNetworkMode }, { CherrygramCoreConfig.slowNetworkMode = it })
        list += toggle("photo_sticker", Category.MEDIA, "Кнопка отправки фото как стикер", "", "photo sticker", { CherrygramMessagesConfig.photoAsSticker }, { CherrygramMessagesConfig.photoAsSticker = it })
        list += toggle("gif_spoilers", Category.MEDIA, "Скрытие GIF под спойлер", "", "gif spoiler", { CherrygramMessagesConfig.gifSpoilers }, { CherrygramMessagesConfig.gifSpoilers = it })
        list += toggle("camera_dual", Category.MEDIA, "Двойная камера в видеосообщениях", "", "dual camera round", { CherrygramCameraConfig.useDualCamera }, { CherrygramCameraConfig.useDualCamera = it })

        // 7. MOTION, THEMES & ENGINE (18)
        list += toggle("rust_perf", Category.PERFORMANCE, "Rust Native Acceleration (JNI/NDK)", "", "rust boost engine", { CherrygramCoreConfig.rustPerformanceBoost }, { CherrygramCoreConfig.rustPerformanceBoost = it })
        list += toggle("high_fps", Category.PERFORMANCE, "Разблокировка 120 / 144 Hz", "", "120hz 144hz fps", { CherrygramCoreConfig.highRefreshRateUnlock }, { CherrygramCoreConfig.highRefreshRateUnlock = it })
        list += toggle("scroll_throttle", Category.PERFORMANCE, "Троттлинг фоновой прокрутки", "", "scroll battery", { CherrygramCoreConfig.scrollThrottleBackground }, { CherrygramCoreConfig.scrollThrottleBackground = it })
        list += toggle("fts_index", Category.PERFORMANCE, "Полнотекстовый поиск Rust FTS", "", "search fts sqlite", { CherrygramCoreConfig.ftsSearchIndexing }, { CherrygramCoreConfig.ftsSearchIndexing = it })
        list += toggle("rust_crypto", Category.PERFORMANCE, "Rust Crypto ускорение", "", "crypto mtproto", { CherrygramCoreConfig.rustCryptoAccel }, { CherrygramCoreConfig.rustCryptoAccel = it })
        list += toggle("predictive_back", Category.PERFORMANCE, "Системный жест «Назад» (Predictive Back)", "", "predictive back", { CherrygramCoreConfig.predictiveBack }, { CherrygramCoreConfig.predictiveBack = it })
        list += toggle("actionbar_crossfade", Category.PERFORMANCE, "Плавный кроссфейд шапки при навигации", "", "crossfade transition", { CherrygramCoreConfig.actionbarCrossfade }, { CherrygramCoreConfig.actionbarCrossfade = it })
        list += toggle("no_rounding", Category.PERFORMANCE, "Не округлять большие числа (подписчики)", "", "rounding numbers", { CherrygramCoreConfig.noRounding }, { CherrygramCoreConfig.noRounding = it })
        list += toggle("system_emoji", Category.PERFORMANCE, "Системные эмодзи устройства", "", "system emoji", { CherrygramCoreConfig.systemEmoji }, { CherrygramCoreConfig.systemEmoji = it })
        list += toggle("system_fonts", Category.PERFORMANCE, "Системные шрифты Android", "", "system fonts шрифт", { CherrygramCoreConfig.systemFonts }, { CherrygramCoreConfig.systemFonts = it })
        list += toggle("disable_prem_statuses", Category.PERFORMANCE, "Скрыть премиум-эмодзи статусы", "", "premium emoji status", { CherrygramAppearanceConfig.disablePremiumStatuses }, { CherrygramAppearanceConfig.disablePremiumStatuses = it })
        list += toggle("disable_react_overlay", Category.PERFORMANCE, "Скрыть панель быстрых реакций", "", "reactions overlay", { CherrygramMessagesConfig.disableReactionsOverlay }, { CherrygramMessagesConfig.disableReactionsOverlay = it })
        list += toggle("disable_react_anim", Category.PERFORMANCE, "Отключить тяжёлую анимацию реакций", "", "reaction anim", { CherrygramMessagesConfig.disableReactionAnim }, { CherrygramMessagesConfig.disableReactionAnim = it })
        list += toggle("disable_prem_stick_anim", Category.PERFORMANCE, "Отключить анимацию Premium-стикеров", "", "premium sticker anim", { CherrygramMessagesConfig.disablePremStickAnim }, { CherrygramMessagesConfig.disablePremStickAnim = it })
        list += toggle("disable_prem_autoplay", Category.PERFORMANCE, "Отключить автовоспроизведение стикеров", "", "sticker autoplay", { CherrygramMessagesConfig.disablePremStickAutoPlay }, { CherrygramMessagesConfig.disablePremStickAutoPlay = it })
        list += toggle("hide_stories", Category.PERFORMANCE, "Скрыть панель Историй полностью", "", "stories hide истории", { CherrygramCoreConfig.hideStories }, { CherrygramCoreConfig.hideStories = it })
        list += toggle("archive_stories_users", Category.PERFORMANCE, "Скрывать истории контактов в архив", "", "stories users", { CherrygramCoreConfig.archiveStoriesFromUsers }, { CherrygramCoreConfig.archiveStoriesFromUsers = it })
        list += toggle("archive_stories_ch", Category.PERFORMANCE, "Скрывать истории каналов в архив", "", "stories channels", { CherrygramCoreConfig.archiveStoriesFromChannels }, { CherrygramCoreConfig.archiveStoriesFromChannels = it })

        // 8. AUTOMATION, DIAGNOSTICS & POWER-USER TOOLS (14)
        list += toggle("auto_eco_battery", Category.POWER, "Эконом-режим (заряд <= 20%)", "Отключает петов и фон при разряде без зарядки", "automation battery 20%", { RustControlCenterConfig.autoEcoOnLowBattery }, { RustControlCenterConfig.autoEcoOnLowBattery = it; RustAutomationManager.evaluate(org.telegram.messenger.ApplicationLoader.applicationContext) })
        list += toggle("auto_pause_cell", Category.POWER, "Пауза Live-статуса в моб. сети", "Экономия трафика и батареи вне Wi-Fi", "cellular mobile data traffic", { RustControlCenterConfig.pausePresenceOnCellular }, { RustControlCenterConfig.pausePresenceOnCellular = it; RustAutomationManager.evaluate(org.telegram.messenger.ApplicationLoader.applicationContext) })
        list += toggle("auto_quiet_night", Category.POWER, "Ночное тихое расписание (23:00–07:00)", "Скрывает статус активности ночью", "schedule quiet night", { RustControlCenterConfig.quietScheduleEnabled }, { RustControlCenterConfig.quietScheduleEnabled = it; RustAutomationManager.evaluate(org.telegram.messenger.ApplicationLoader.applicationContext) })
        list += toggle("exp_verbose_diag", Category.POWER, "Расширенный лог диагностики Rust/WS", "Песочница: больше телеметрии в окне диагностики", "experimental debug log", { RustControlCenterConfig.expVerboseDiagnostics }, { RustControlCenterConfig.expVerboseDiagnostics = it })
        list += toggle("show_rpc_errors", Category.POWER, "Показывать ошибки Telegram RPC", "", "rpc errors debug", { CherrygramDebugConfig.showRPCErrors }, { CherrygramDebugConfig.showRPCErrors = it })
        list += toggle("oom_handler", Category.POWER, "Перехватчик переполнения памяти (OOM)", "", "oom memory crash", { CherrygramExperimentalConfig.use_CG_OOMHandler }, { CherrygramExperimentalConfig.use_CG_OOMHandler = it })
        list += toggle("silence_non_contacts", Category.POWER, "Беззвучный режим для не-контактов", "", "silence non contacts", { CherrygramCoreConfig.silenceNonContacts }, { CherrygramCoreConfig.silenceNonContacts = it })
        list += toggle("ignore_mentions", Category.POWER, "Игнорировать уведомления с @упоминаниями", "", "mentions ignore", { CherrygramCoreConfig.ignoreMentions }, { CherrygramCoreConfig.ignoreMentions = it })
        list += toggle("old_notif_icon", Category.POWER, "Классическая иконка уведомлений", "", "notification icon", { CherrygramCoreConfig.oldNotificationIcon }, { CherrygramCoreConfig.oldNotificationIcon = it })
        list += toggle("reply_bg_custom", Category.POWER, "Кастомные цвета фона цитат", "", "reply background", { CherrygramAppearanceConfig.replyBackground }, { CherrygramAppearanceConfig.replyBackground = it })
        list += toggle("open_links_iv", Category.POWER, "Открывать статьи в Instant View", "", "instant view links", { CherrygramChatsConfig.openLinksInIV }, { CherrygramChatsConfig.openLinksInIV = it })
        list += toggle("forward_authorship", Category.POWER, "Сохранять авторство при быстрой пересылке", "", "forward author", { CherrygramChatsConfig.forwardAuthorship }, { CherrygramChatsConfig.forwardAuthorship = it })
        list += toggle("forward_captions", Category.POWER, "Сохранять подписи при пересылке медиа", "", "forward captions", { CherrygramChatsConfig.forwardCaptions }, { CherrygramChatsConfig.forwardCaptions = it })
        list += toggle("forward_notify", Category.POWER, "Звук уведомления при прямой пересылке", "", "forward notify", { CherrygramChatsConfig.forwardNotify }, { CherrygramChatsConfig.forwardNotify = it })

        return list
    }
}
