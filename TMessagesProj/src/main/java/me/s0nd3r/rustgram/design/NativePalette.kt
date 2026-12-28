package me.s0nd3r.rustgram.design

import android.util.SparseIntArray
import androidx.core.graphics.ColorUtils.blendARGB
import androidx.core.graphics.ColorUtils.calculateContrast
import androidx.core.graphics.ColorUtils.setAlphaComponent
import org.telegram.ui.ActionBar.Theme.*

/** Applied after InterfaceStyle. The renderer owns glass, wallpaper and media overlays. */
internal fun applyNativePalette(colors: SparseIntArray, r: StylePalettes.Roles, dark: Boolean, style: Int) {
    fun put(color: Int, vararg keys: Int) {
        for (key in keys) colors.put(key, color)
    }

    // Keep pressed labels legible even on mid-tone fills. Computed only on palette changes.
    fun pressedFill(fill: Int, ink: Int): Int {
        var amount = .12f
        repeat(3) {
            val candidate = blendARGB(fill, ink, amount)
            if (calculateContrast(ink, candidate) >= 4.5) return candidate
            amount *= .5f
        }
        return fill
    }
    val pressed = pressedFill(r.primary, r.onPrimary)
    val selector = setAlphaComponent(r.onSurface, if (dark) 31 else 22)
    val track = blendARGB(r.surface, r.primary, .22f)
    val successPressed = pressedFill(r.tertiaryContainer, r.onTertiaryContainer)
    // Muted badges, archive actions and call banners share ink with their active state.
    val muted = blendARGB(r.primary, r.onSurfaceVariant, .80f)
    val accentText = colors.get(key_windowBackgroundWhiteBlueText, r.primary)
    // InterfaceStyle has already calculated the readable accent for the outgoing bubble.
    val outgoingAccent = colors.get(key_chat_outReplyLine, r.primary)
    val outFill = r.onOutgoing

    // Forms, menus, dialogs and buttons.
    put(r.onSurfaceVariant, key_dialogTextGray4, key_dialogTextHint, key_dialogEmptyText,
        key_dialogEmptyImage, key_emptyListPlaceholder, key_pollCreateIcons, key_stickers_menu,
        key_actionBarDefaultArchivedSearchPlaceholder, key_groupcreate_hintText, key_groupcreate_sectionText,
        key_picker_disabledButton, key_actionBarActionModeReactionText)
    put(accentText, key_telegram_color_dialogsLogo, key_dialogTextBlue4, key_picker_enabledButton, key_featuredStickers_removeButtonText,
        key_share_linkText, key_share_icon)
    put(r.surfaceVariant, key_buttonNeutral, key_actionBarActionModeReaction, key_share_linkBackground,
        key_dialog_inlineProgressBackground, key_sharedMedia_linkPlaceholder, key_sharedMedia_photoPlaceholder,
        key_dialogTopBackground)
    put(r.onSurfaceVariant, key_buttonNeutralText, key_sharedMedia_linkPlaceholderText)
    put(r.outlineVariant, key_dialogGrayLine, key_actionBarDefaultSubmenuSeparator, key_dialogInputField,
        key_dialogCheckboxSquareDisabled, key_checkboxSquareDisabled, key_checkboxDisabled,
        key_dialogLineProgressBackground, key_actionBarActionModeReactionDot)
    put(r.outline, key_dialogCheckboxSquareUnchecked, key_checkboxSquareUnchecked, key_windowBackgroundUnchecked,
        key_switchTrackBlue, key_fastScrollInactive)
    put(r.surface, key_switchTrackBlueThumb)
    put(r.primary, key_dialogInputFieldActivated, key_dialogCheckboxSquareBackground, key_dialogRoundCheckBox,
        key_dialogFloatingButton, key_windowBackgroundChecked, key_checkboxSquareBackground,
        key_switchTrackBlueChecked, key_fastScrollActive, key_groupcreate_cursor, key_picker_badge,
        key_chats_actionBackground, key_featuredStickers_addButton, key_featuredStickers_addButton2,
        key_featuredStickers_addedIcon, key_featuredStickers_unread, key_passport_authorizeBackground,
        key_chat_messagePanelCursor, key_windowBackgroundWhiteInputFieldActivated, key_windowBackgroundWhiteBlueButton)
    put(r.onPrimary, key_dialogCheckboxSquareCheck, key_dialogRoundCheckBoxCheck, key_dialogFloatingIcon,
        key_windowBackgroundCheckText, key_checkboxSquareCheck, key_switchTrackBlueThumbChecked, key_fastScrollText,
        key_picker_badgeText, key_chats_actionIcon, key_featuredStickers_buttonText, key_featuredStickers_buttonProgress,
        key_passport_authorizeText, key_groupcreate_spanDelete)
    put(pressed, key_chats_actionPressedBackground, key_featuredStickers_addButtonPressed,
        key_passport_authorizeBackgroundSelected)
    put(selector, key_dialogFloatingButtonPressed, key_actionBarDefaultArchivedSelector, key_profile_tabSelector,
        key_actionBarActionModeDefaultSelector, key_stickers_menuSelector, key_switchTrackBlueSelector,
        key_player_actionBarSelector, key_avatar_actionBarSelectorBlue)
    put(setAlphaComponent(r.primary, 40), key_dialogLinkSelection, key_switchTrackBlueSelectorChecked,
        key_chats_tabletSelectedOverlay, key_chat_selectedBackground)
    put(r.error, key_text_RedRegular, key_text_RedBold, key_fill_RedNormal, key_chats_draft, key_chats_sentError,
        key_chat_sentError, key_chat_attachPermissionMark, key_dialogSwipeRemove, key_calls_callReceivedRedIcon,
        key_chat_recordedVoiceDot)
    put(r.onError, key_chats_sentErrorIcon, key_chat_sentErrorIcon)
    put(r.errorContainer, key_dialogReactionMentionBackground)
    // Preserve Telegram's green online, answered-call and correct-answer indicators.
    put(r.tertiary, key_location_sendLiveLocationBackground, key_location_sendLiveLocationText)
    put(r.onTertiary, key_location_sendLiveLocationIcon)
    put(r.error, key_chat_inPollWrongAnswer, key_chat_outPollWrongAnswer)
    put(r.primary, key_progressCircle, key_dialogLineProgress, key_dialog_inlineProgress, key_dialogScrollGlow,
        key_contextProgressOuter1, key_login_progressOuter, key_sharedMedia_startStopLoadIcon)
    put(track, key_contextProgressInner1, key_login_progressInner)
    put(blendARGB(r.surface, r.primary, .35f), key_contextProgressInner2)
    put(r.onPrimary, key_contextProgressOuter2)
    put(r.outlineVariant, key_contextProgressInner3)
    put(r.onSurfaceVariant, key_contextProgressOuter3)
    put(r.onSurface, key_contextProgressOuter4)
    put(r.outlineVariant, key_contextProgressInner4)

    // Lists, folders and navigation drawer.
    put(r.unread, key_chats_unreadCounter, key_topics_unreadCounter, key_chats_tabUnreadActiveBackground,
        key_chat_goDownButtonCounterBackground)
    put(r.onUnread, key_chats_unreadCounterText, key_chats_mentionIcon, key_chat_goDownButtonCounter)
    put(muted, key_chats_unreadCounterMuted, key_topics_unreadCounterMuted, key_chats_tabUnreadUnactiveBackground,
        key_chats_archivePinBackground, key_chats_archivePullDownBackground, key_returnToCallMutedBackground)
    put(r.primary, key_chats_archiveBackground, key_chats_archivePullDownBackgroundActive, key_returnToCallBackground,
        key_chats_menuItemCheck, key_chats_secretIcon, key_chats_menuTopBackground, key_chats_menuTopBackgroundCats)
    put(r.onPrimary, key_chats_archiveIcon, key_chats_archiveText, key_returnToCallText, key_chats_menuName,
        key_chats_menuPhone, key_chats_menuPhoneCats)
    put(accentText, key_chats_nameMessage, key_chats_actionMessage, key_chats_attachMessage, key_chat_status)
    put(r.onSurface, key_chats_nameMessage_threeLines, key_chats_date_bold, key_avatar_actionBarIconBlue)
    put(r.onSurfaceVariant, key_chats_nameMessageArchived, key_chats_nameMessageArchived_threeLines,
        key_chats_sentClock, key_chat_muteIcon, key_chat_lockIcon)
    put(r.selected, key_groupcreate_spanBackground, key_chat_unreadMessagesStartBackground)
    put(r.onSelected, key_groupcreate_spanText, key_chat_unreadMessagesStartArrowIcon, key_chat_unreadMessagesStartText)

    // Attachments and contacts. Keep category illustrations and live-location status colors.
    put(r.primary, key_chat_attachCheckBoxBackground, key_chat_attachActiveTab, key_chat_inlineResultIcon,
        key_contacts_inviteBackground, key_files_folderIconBackground, key_location_sendLocationBackground,
        key_location_actionActiveIcon, key_location_liveLocationProgress, key_dialog_liveLocationProgress,
        key_location_placeLocationBackground)
    put(r.onPrimary, key_chat_attachCheckBoxCheck, key_contacts_inviteText, key_files_folderIcon, key_files_iconText,
        key_location_sendLocationIcon)
    put(accentText, key_location_sendLocationText, key_chat_addContact, key_chat_attachContactText)
    put(r.surface, key_location_actionBackground, key_chat_goDownButton, key_chat_stickersHintPanel)
    put(r.surfaceVariant, key_location_actionPressedBackground, key_chat_emojiSearchBackground)
    put(r.onSurface, key_location_actionIcon, key_chat_attachPermissionImage)
    put(r.onSurfaceVariant, key_chat_attachUnactiveTab, key_chat_attachPermissionText, key_chat_attachEmptyImage)
    put(setAlphaComponent(r.onSurface, 18), key_chat_attachPhotoBackground)

    // Player, voice recording and the message composer.
    put(r.surface, key_player_background, key_inappPlayerBackground, key_chat_messagePanelVoiceLockBackground)
    put(r.onSurface, key_player_actionBarTitle, key_player_actionBarItems, key_player_button, key_inappPlayerPerformer,
        key_chat_searchPanelText, key_chat_topPanelMessage, key_chat_emojiPanelTrendingTitle)
    put(r.onSurfaceVariant, key_player_actionBarSubtitle, key_player_time, key_inappPlayerTitle, key_inappPlayerClose,
        key_chat_messagePanelVoiceLock, key_chat_messagePanelVoiceDelete, key_chat_recordTime, key_chat_topPanelClose,
        key_chat_replyPanelClose, key_chat_searchPanelIcons, key_chat_messagePanelCancelInlineBot, key_chat_emojiSearchIcon,
        key_chat_emojiPanelEmptyText, key_chat_emojiBottomPanelIcon, key_chat_emojiPanelBackspace,
        key_chat_emojiPanelStickerSetName, key_chat_emojiPanelStickerSetNameIcon, key_chat_emojiPanelTrendingDescription)
    put(r.outlineVariant, key_player_progressBackground)
    put(blendARGB(r.surface, r.primary, .42f), key_player_progressCachedBackground)
    put(r.primary, key_player_progress, key_player_buttonActive, key_inappPlayerPlayPause, key_chat_messagePanelVoiceBackground,
        key_chat_recordedVoiceBackground, key_chat_replyPanelIcons, key_chat_replyPanelLine, key_chat_topPanelLine,
        key_chat_emojiPanelStickerPackSelectorLine, key_chat_emojiPanelNewTrending)
    put(r.onPrimary, key_chat_messagePanelVoicePressed, key_chat_messagePanelVoiceDuration,
        key_chat_recordedVoicePlayPause, key_chat_recordedVoiceProgressInner)
    put(pressed, key_chat_recordedVoiceDarkerBackground)
    put(blendARGB(r.primary, r.onPrimary, .45f), key_chat_recordedVoiceProgress)
    put(accentText, key_chat_recordVoiceCancel, key_chat_replyPanelName, key_chat_topPanelTitle, key_chat_fieldOverlayText,
        key_chat_botSwitchToInlineText, key_chat_emojiPanelStickerSetNameHighlight)
    put(r.selected, key_chat_emojiPanelStickerPackSelector, key_chat_botKeyboardButtonBackgroundPressed)
    put(r.surface, key_chat_botKeyboardButtonBackground)
    put(r.onSurface, key_chat_botKeyboardButtonText)

    // Inline message buttons retain the same neutral / primary / danger / success semantics
    // in both bubble directions; only their container is changed for an outgoing bubble.
    val neutralPressed = blendARGB(r.surfaceVariant, r.onSurface, .12f)
    val dangerPressed = blendARGB(r.errorContainer, r.error, .12f)
    put(r.surfaceVariant, key_chat_msgIvButtonDefaultIn, key_chat_msgIvButtonDefaultInlineIn)
    put(neutralPressed, key_chat_msgIvButtonDefaultInPressed, key_chat_msgIvButtonDefaultInlineInPressed)
    put(r.onSurface, key_chat_msgIvButtonDefaultInText)
    put(r.primary, key_chat_msgIvButtonPrimaryIn)
    put(pressed, key_chat_msgIvButtonPrimaryInPressed)
    put(r.onPrimary, key_chat_msgIvButtonPrimaryInText)
    put(r.errorContainer, key_chat_msgIvButtonDangerIn)
    put(dangerPressed, key_chat_msgIvButtonDangerInPressed)
    put(r.onErrorContainer, key_chat_msgIvButtonDangerInText)
    put(r.tertiaryContainer, key_chat_msgIvButtonSuccessIn)
    put(successPressed, key_chat_msgIvButtonSuccessInPressed)
    put(r.onTertiaryContainer, key_chat_msgIvButtonSuccessInText)
    put(if (calculateContrast(accentText, neutralPressed) >= 4.5) accentText else r.onSurface,
        key_chat_msgIvButtonDefaultInlineInText)

    val outgoingNeutral = blendARGB(r.outgoing, outgoingAccent, .06f)
    put(outgoingNeutral, key_chat_msgIvButtonDefaultOut, key_chat_msgIvButtonDefaultInlineOut)
    put(pressedFill(outgoingNeutral, outFill), key_chat_msgIvButtonDefaultOutPressed,
        key_chat_msgIvButtonDefaultInlineOutPressed)
    put(outFill, key_chat_msgIvButtonDefaultOutText, key_chat_msgIvButtonDefaultInlineOutText)
    put(outgoingAccent, key_chat_msgIvButtonPrimaryOut)
    put(pressedFill(outgoingAccent, r.outgoing), key_chat_msgIvButtonPrimaryOutPressed)
    put(r.outgoing, key_chat_msgIvButtonPrimaryOutText)
    put(r.errorContainer, key_chat_msgIvButtonDangerOut)
    put(dangerPressed, key_chat_msgIvButtonDangerOutPressed)
    put(r.onErrorContainer, key_chat_msgIvButtonDangerOutText)
    put(r.tertiaryContainer, key_chat_msgIvButtonSuccessOut)
    put(successPressed, key_chat_msgIvButtonSuccessOutPressed)
    put(r.onTertiaryContainer, key_chat_msgIvButtonSuccessOutText)

    // The selected reaction uses the solid fill. Telegram applies alpha itself when unselected.
    val inSelected = blendARGB(r.incoming, r.primary, .14f)
    val inDetail = blendARGB(r.incoming, r.onIncoming, .76f)
    put(r.incoming, key_chat_inBubble)
    put(inSelected, key_chat_inBubbleSelected)
    put(r.onIncoming, key_chat_messageTextIn, key_chat_inReplyMessageText, key_chat_inContactPhoneText,
        key_chat_inContactPhoneSelectedText, key_chat_inAudioPerformerText, key_chat_inAudioPerformerSelectedText,
        key_chat_inTimeSelectedText)
    put(inDetail, key_chat_inTimeText, key_chat_inSentClock, key_chat_inSentClockSelected, key_chat_inViews,
        key_chat_inViewsSelected, key_chat_inMenu, key_chat_inMenuSelected, key_chat_inAdminText, key_chat_inAdminSelectedText,
        key_chat_inAudioDurationText, key_chat_inAudioDurationSelectedText, key_chat_inFileInfoText,
        key_chat_inFileInfoSelectedText, key_chat_inVenueInfoText, key_chat_inVenueInfoSelectedText,
        key_chat_inReplyMediaMessageText, key_chat_inReplyMediaMessageSelectedText)
    put(accentText, key_chat_inReactionButtonText, key_chat_inInstant, key_chat_inInstantSelected, key_chat_inPreviewInstantText,
        key_chat_inForwardedNameText, key_chat_inPsaNameText, key_chat_inViaBotNameText, key_chat_inContactNameText,
        key_chat_inAudioTitleText, key_chat_inFileNameText, key_chat_inQuote, key_chat_inLocationIcon)
    put(r.primary, key_chat_inReactionButtonBackground, key_chat_inContactBackground, key_chat_inLoader, key_chat_inLoaderSelected,
        key_chat_inAudioSeekbarFill, key_chat_inVoiceSeekbarFill, key_chat_TextSelectionCursor)
    put(r.onPrimary, key_chat_inReactionButtonTextSelected, key_chat_inContactIcon, key_chat_inMediaIcon,
        key_chat_inMediaIconSelected, key_chat_inAudioProgress, key_chat_inAudioSelectedProgress,
        key_chat_inFileProgress, key_chat_inFileProgressSelected)
    put(blendARGB(r.incoming, r.primary, .28f), key_chat_inVoiceSeekbar, key_chat_inAudioSeekbar)
    put(blendARGB(r.incoming, r.primary, .42f), key_chat_inVoiceSeekbarSelected, key_chat_inAudioSeekbarSelected)
    put(setAlphaComponent(r.primary, 85), key_chat_inAudioCacheSeekbar, key_chat_inTextSelectionHighlight, key_chat_textSelectBackground)
    put(setAlphaComponent(r.primary, 52), key_chat_linkSelectBackground)
    put(blendARGB(r.incoming, r.primary, .09f), key_chat_inFileBackground, key_chat_inLocationBackground,
        key_chat_inBubbleLocationPlaceholder, key_chat_inTableBackground, key_chat_inArticleCodeBackground)
    put(inSelected, key_chat_inFileBackgroundSelected)
    put(blendARGB(r.incoming, r.onIncoming, .20f), key_chat_inTableBorder, key_chat_inDivider,
        key_chat_inArticleDetailsLine, key_chat_inArticleCodeScrollbarBackground)
    put(inDetail, key_chat_inArticleDetailsArrow, key_chat_inArticleCodeScrollbar)
    put(blendARGB(r.incoming, r.onIncoming, .08f), key_chat_inCodeBackground)

    // iOS fills the outgoing bubble with solid primary; the other styles use their tonal
    // outgoing container. Keep the readable bubble accent for links, checks and loaders.
    val outDetail = blendARGB(r.outgoing, outFill, if (style == 2) .86f else .76f)
    val outSelected = blendARGB(r.outgoing, outFill, .10f)
    put(r.outgoing, key_chat_outBubble, key_chat_compact_outBackground)
    put(outSelected, key_chat_outBubbleSelected)
    put(r.onOutgoing, key_chat_messageTextOut, key_chat_outReplyMessageText, key_chat_outContactPhoneText,
        key_chat_outContactPhoneSelectedText, key_chat_outAudioPerformerText, key_chat_outAudioPerformerSelectedText,
        key_chat_outTimeSelectedText, key_chat_compact_outReplyText)
    put(outDetail, key_chat_outTimeText, key_chat_outSentClock, key_chat_outSentClockSelected, key_chat_outViews,
        key_chat_outViewsSelected, key_chat_outMenu, key_chat_outMenuSelected, key_chat_outAdminText, key_chat_outAdminSelectedText,
        key_chat_outAudioDurationText, key_chat_outAudioDurationSelectedText, key_chat_outFileInfoText,
        key_chat_outFileInfoSelectedText, key_chat_outVenueInfoText, key_chat_outVenueInfoSelectedText,
        key_chat_outReplyMediaMessageText, key_chat_outReplyMediaMessageSelectedText,
        key_chat_compact_outTimeText, key_chat_compact_outSecondaryText)
    put(outgoingAccent, key_chat_outReactionButtonText, key_chat_outInstant, key_chat_outInstantSelected, key_chat_outPreviewInstantText,
        key_chat_outForwardedNameText, key_chat_outPsaNameText, key_chat_outViaBotNameText, key_chat_outContactNameText,
        key_chat_outAudioTitleText, key_chat_outFileNameText, key_chat_outQuote, key_chat_outLocationIcon,
        key_chat_outReplyNameText, key_chat_outReplyLine, key_chat_outReplyLine2, key_chat_outPreviewLine,
        key_chat_outSiteNameText, key_chat_messageLinkOut, key_chat_outSentCheck, key_chat_outSentCheckRead,
        key_chat_outSentCheckSelected, key_chat_outSentCheckReadSelected, key_chat_outReactionButtonBackground,
        key_chat_outContactBackground, key_chat_outLoader, key_chat_outLoaderSelected, key_chat_outAudioSeekbarFill,
        key_chat_outVoiceSeekbarFill, key_chat_outTextSelectionCursor, key_chat_compact_outAccent,
        key_chat_compact_outAccentFill, key_chat_compact_outCheck, key_chat_compact_outReplyLine)
    put(r.outgoing, key_chat_outReactionButtonTextSelected)
    put(r.outgoing, key_chat_outContactIcon, key_chat_outMediaIcon,
        key_chat_outMediaIconSelected, key_chat_outAudioProgress, key_chat_outAudioSelectedProgress,
        key_chat_outFileProgress, key_chat_outFileProgressSelected, key_chat_compact_outAccentIcon)
    put(blendARGB(r.outgoing, outFill, .26f), key_chat_outVoiceSeekbar, key_chat_outAudioSeekbar)
    put(blendARGB(r.outgoing, outFill, .38f), key_chat_outVoiceSeekbarSelected, key_chat_outAudioSeekbarSelected)
    put(setAlphaComponent(outFill, 76), key_chat_outAudioCacheSeekbar, key_chat_outTextSelectionHighlight)
    put(setAlphaComponent(outFill, 48), key_chat_outLinkSelectBackground, key_chat_compact_outAccentBorder)
    put(outSelected, key_chat_outFileBackground, key_chat_outBubbleLocationPlaceholder,
        key_chat_outTableBackground, key_chat_outArticleCodeBackground)
    put(blendARGB(r.outgoing, outFill, .20f), key_chat_outFileBackgroundSelected, key_chat_outTableBorder,
        key_chat_outDivider, key_chat_outArticleDetailsLine, key_chat_outArticleCodeScrollbarBackground)
    put(outDetail, key_chat_outArticleDetailsArrow, key_chat_outArticleCodeScrollbar)
    put(blendARGB(r.outgoing, outFill, .08f), key_chat_outCodeBackground)

    // Compact mode composites the translucent accents over its own background.
    val canvas = colors.get(key_chat_compact_background, r.background)
    put(canvas, key_chat_compact_fadeEdge)
    put(setAlphaComponent(canvas, 163), key_chat_compact_fadeMiddle)
    put(setAlphaComponent(outFill, 30), key_chat_compact_outAccentLight, key_chat_compact_outReplyBackground)
    put(setAlphaComponent(r.onBackground, if (dark) 28 else 15), key_chat_compact_actionBackground)
    put(r.onBackground, key_chat_compact_actionText, key_chat_compact_actionIcon, key_chat_compact_topicSeparatorText,
        key_chat_compact_botButtonText, key_chat_compact_pullingDownText, key_chat_compact_sideButtonIcon)
    put(r.onSurfaceVariant, key_chat_compact_inTimeText, key_chat_compact_inAudioDuration,
        key_chat_compact_replyText, key_chat_compact_topicEmptyText)
    put(r.primary, key_chat_compact_progress, key_chat_compact_inWaveform, key_chat_compact_inTranscribeButton,
        key_chat_compact_reactionBackgroundSelected, key_chat_reactionServiceButtonBackgroundSelected)
    put(r.onPrimary, key_chat_compact_reactionTextSelected, key_chat_reactionServiceButtonTextSelected)
    put(setAlphaComponent(r.primary, 80), key_chat_compact_inWaveformBackground)
    put(r.selected, key_chat_compact_reactionBackground)
    put(r.onSelected, key_chat_compact_reactionText)

    val serviceInk = colors.get(key_chat_serviceText, r.onSurface)
    put(serviceInk, key_chat_serviceIcon, key_chat_serviceLink, key_chat_botButtonText)
    put(setAlphaComponent(serviceInk, 30), key_chat_serviceBackgroundSelector)
    put(blendARGB(colors.get(key_chat_serviceBackground, r.container), serviceInk, .12f), key_chat_serviceBackgroundSelected)
}
