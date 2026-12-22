package me.s0nd3r.rustgram.cosmetics

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController
import org.telegram.messenger.UserObject
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ThemePreviewMessagesCell
import org.telegram.ui.Components.AvatarDrawable
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/**
 * Native Telegram-styled bottom sheets for:
 *  - Avatar shape picker (all 12 existing shapes, live shaped avatar preview)
 *  - Nickname font & color/gradient picker (live ThemePreviewMessagesCell preview)
 *  - Pro support verification sheet (100 UAH / 200 stars reaction / 250 stars gift / NFT)
 */
object RustCosmeticsSheets {

    @JvmStatic
    fun showAvatarShapePicker(fragment: BaseFragment, onApplied: (() -> Unit)? = null) {
        val context = fragment.parentActivity ?: return
        val account = fragment.currentAccount
        val user = fragment.userConfig.currentUser ?: return
        val catalog = RustCosmeticsManager.currentCatalog
        val self = RustCosmeticsManager.getSelfCosmetics(account)
        val isPro = RustCosmeticsManager.isSelfPro()
        var selectedKey = self.avatarShape.ifEmpty { "circle" }

        val sheet = BottomSheet(context, false, fragment.resourceProvider)
        sheet.setTitle("Форма аватарки", true)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(16f))
        }

        // Live shaped avatar preview
        val previewBox = FrameLayout(context)
        val previewAvatar = BackupImageView(context)
        val previewDrawable = AvatarDrawable().apply { setInfo(account, user) }
        previewAvatar.setRoundRadius(dp(84f))
        previewAvatar.setForUserOrChat(user, previewDrawable, true)
        previewBox.addView(previewAvatar, LayoutHelper.createFrame(84, 84, Gravity.CENTER))
        root.addView(previewBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 98, Gravity.CENTER_HORIZONTAL, 0, 4, 0, 12))

        val selectedLabel = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, fragment.resourceProvider))
        }
        root.addView(selectedLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))

        val grid = GridLayout(context).apply {
            columnCount = 4
            useDefaultMargins = false
        }
        val itemViews = ArrayList<ShapeTileView>(catalog.shapes.size)

        fun updateSelection(key: String) {
            selectedKey = key
            val shapeId = RustAvatarShapeHelper.shapeIdFromKey(key)
            val asset = catalog.shapes.firstOrNull { it.id == key }
            selectedLabel.text = if (asset?.isPro == true && !isPro) {
                "${RustAvatarShapeHelper.getShapeTitle(shapeId)} • PRO"
            } else {
                RustAvatarShapeHelper.getShapeTitle(shapeId)
            }
            previewAvatar.invalidate()
            // Temporarily preview locally using a wrapper override drawable invalidation via local shape.
            itemViews.forEach { it.setSelectedState(it.shapeKey == key) }
        }

        for (shape in catalog.shapes) {
            val shapeId = RustAvatarShapeHelper.shapeIdFromKey(shape.id)
            val tile = ShapeTileView(
                context = context,
                shapeKey = shape.id,
                shapeId = shapeId,
                title = RustAvatarShapeHelper.getShapeTitle(shapeId),
                locked = shape.isPro && !isPro,
                rp = fragment.resourceProvider
            )
            tile.setOnClickListener {
                if (shape.isPro && !isPro) {
                    sheet.dismiss()
                    showSupportSheet(fragment)
                    return@setOnClickListener
                }
                updateSelection(shape.id)
            }
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = dp(78f)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(4f), dp(4f), dp(4f), dp(4f))
            }
            grid.addView(tile, lp)
            itemViews.add(tile)
        }
        root.addView(grid, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        // Live preview override on BackupImageView draw
        previewBox.removeAllViews()
        val innerImg = BackupImageView(context)
        innerImg.setRoundRadius(0)
        innerImg.setForUserOrChat(user, previewDrawable, true)
        val previewHost = object : FrameLayout(context) {
            private val clipPath = Path()
            override fun dispatchDraw(canvas: Canvas) {
                val sid = RustAvatarShapeHelper.shapeIdFromKey(selectedKey)
                val p = RustAvatarShapeHelper.obtainOriginPath(sid, width.toFloat(), height.toFloat())
                clipPath.set(p)
                val save = canvas.save()
                canvas.clipPath(clipPath)
                super.dispatchDraw(canvas)
                canvas.restoreToCount(save)
            }
        }
        previewHost.addView(innerImg, LayoutHelper.createFrame(84, 84, Gravity.CENTER))
        previewBox.addView(previewHost, LayoutHelper.createFrame(84, 84, Gravity.CENTER))
        itemViews.forEach { tile ->
            tile.setOnClickListener {
                val shapeAsset = catalog.shapes.firstOrNull { it.id == tile.shapeKey }
                if (shapeAsset?.isPro == true && !isPro) {
                    sheet.dismiss()
                    showSupportSheet(fragment)
                    return@setOnClickListener
                }
                updateSelection(tile.shapeKey)
                previewHost.invalidate()
            }
        }
        updateSelection(selectedKey)

        val saveBtn = createPrimaryButton(context, "Сохранить", fragment.resourceProvider)
        saveBtn.setOnClickListener {
            saveBtn.isEnabled = false
            val targetShape = selectedKey
            RustCosmeticsManager.saveMyCosmeticsAsync(
                account = account,
                fontId = self.font,
                color1 = self.color,
                color2 = self.color2,
                avatarShapeKey = targetShape,
                bannerEffectId = self.bannerEffect
            ) { result ->
                saveBtn.isEnabled = true
                when (result) {
                    is SaveCosmeticsResult.Success -> {
                        sheet.dismiss()
                        onApplied?.invoke()
                        BulletinFactory.of(fragment).createSimpleBulletin(
                            org.telegram.messenger.R.raw.done,
                            "Форма аватарки обновлена"
                        ).show()
                    }
                    is SaveCosmeticsResult.Locked -> {
                        sheet.dismiss()
                        showSupportSheet(fragment)
                    }
                    is SaveCosmeticsResult.Error -> {
                        // Safe offline fallback: apply locally so UI stays responsive.
                        RustCosmeticsManager.applyLocalSelfCache(self.copy(avatarShape = targetShape))
                        sheet.dismiss()
                        onApplied?.invoke()
                        BulletinFactory.of(fragment).createSimpleBulletin(
                            org.telegram.messenger.R.raw.info,
                            "Сохранено локально (сервер недоступен)"
                        ).show()
                    }
                }
            }
        }
        root.addView(saveBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 0f, 14f, 0f, 4f))

        val scroll = ScrollView(context).apply { addView(root) }
        sheet.setCustomView(scroll)
        sheet.show()
    }

    @JvmStatic
    fun showNicknameStylePicker(fragment: BaseFragment, onApplied: (() -> Unit)? = null) {
        val context = fragment.parentActivity ?: return
        val account = fragment.currentAccount
        val user = fragment.userConfig.currentUser ?: return
        val displayName = UserObject.getUserName(user).ifEmpty { "RustGram" }
        val catalog = RustCosmeticsManager.currentCatalog
        val self = RustCosmeticsManager.getSelfCosmetics(account)
        val isPro = RustCosmeticsManager.isSelfPro()

        var selectedFont = self.font.ifEmpty { "default" }
        var selectedColor1 = self.color
        var selectedColor2 = self.color2

        val sheet = BottomSheet(context, false, fragment.resourceProvider)
        sheet.setTitle("Стиль и шрифт ника", true)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4f), 0, dp(16f))
        }

        // Native Telegram chat preview (ThemePreviewMessagesCell) + live styled name header.
        val previewContainer = FrameLayout(context)
        val messagesPreview = ThemePreviewMessagesCell(
            context,
            fragment.parentLayout,
            ThemePreviewMessagesCell.TYPE_PEER_COLOR,
            user.id,
            fragment.resourceProvider
        )
        previewContainer.addView(messagesPreview, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))

        val nameBadge = TextView(context).apply {
            text = displayName
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(Theme.multAlpha(Theme.getColor(Theme.key_windowBackgroundWhite, fragment.resourceProvider), 0.90f))
                setStroke(dp(0.75f), Theme.multAlpha(Theme.getColor(Theme.key_divider, fragment.resourceProvider), 0.65f))
            }
        }
        previewContainer.addView(nameBadge, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.TOP or Gravity.CENTER_HORIZONTAL, 16f, 10f, 16f, 0f))
        root.addView(previewContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))

        val defaultTextColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, fragment.resourceProvider)
        fun refreshPreview() {
            RustNameStyleHelper.applyToTextView(
                nameBadge,
                selectedFont,
                selectedColor1,
                selectedColor2,
                defaultTextColor,
                AndroidUtilities.bold()
            )
        }
        refreshPreview()

        // Font selector row
        root.addView(createSectionLabel(context, "Шрифт (кириллица)", fragment.resourceProvider),
            LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16f, 2f, 16f, 6f))
        val fontScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val fontRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12f), 0, dp(12f), 0)
        }
        val fontChips = ArrayList<TextView>(catalog.fonts.size)
        fun updateFontChips() {
            fontChips.forEachIndexed { idx, tv ->
                val f = catalog.fonts[idx]
                val active = f.id == selectedFont
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(12f).toFloat()
                    setColor(
                        if (active) Theme.multAlpha(Theme.getColor(Theme.key_featuredStickers_addButton, fragment.resourceProvider), 0.16f)
                        else Theme.getColor(Theme.key_windowBackgroundGray, fragment.resourceProvider)
                    )
                    if (active) {
                        setStroke(dp(1.5f), Theme.getColor(Theme.key_featuredStickers_addButton, fragment.resourceProvider))
                    }
                }
            }
        }
        for (font in catalog.fonts) {
            val chip = TextView(context).apply {
                text = if (font.isPro && !isPro) "${font.name} • PRO" else font.name
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, fragment.resourceProvider))
                RustNameStyleHelper.resolveTypeface(font.id)?.let { typeface = it }
                setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                setOnClickListener {
                    if (font.isPro && !isPro) {
                        sheet.dismiss()
                        showSupportSheet(fragment)
                        return@setOnClickListener
                    }
                    selectedFont = font.id
                    updateFontChips()
                    refreshPreview()
                }
            }
            fontChips.add(chip)
            fontRow.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 4f, 0f, 4f, 0f))
        }
        updateFontChips()
        fontScroll.addView(fontRow)
        root.addView(fontScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        // Color & gradient selector row
        root.addView(createSectionLabel(context, "Цвет и градиент", fragment.resourceProvider),
            LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16f, 2f, 16f, 6f))
        val colorScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val colorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12f), 0, dp(12f), 0)
        }
        val colorViews = ArrayList<ColorSwatchView>(catalog.colors.size)
        fun updateColorSwatches() {
            colorViews.forEach { sw ->
                val isMatch = when {
                    sw.asset.id == "none" -> selectedColor1.isEmpty()
                    sw.asset.id == "custom" -> false
                    else -> selectedColor1.equals(sw.asset.color, ignoreCase = true) &&
                        selectedColor2.equals(sw.asset.color2, ignoreCase = true)
                }
                sw.setSelectedState(isMatch)
            }
        }
        for (color in catalog.colors) {
            val swatch = ColorSwatchView(context, color, color.isPro && !isPro, fragment.resourceProvider)
            swatch.setOnClickListener {
                if (color.isPro && !isPro) {
                    sheet.dismiss()
                    showSupportSheet(fragment)
                    return@setOnClickListener
                }
                if (color.id == "custom") {
                    showCustomHexDialog(context, selectedColor1, selectedColor2, fragment.resourceProvider) { c1, c2 ->
                        selectedColor1 = c1
                        selectedColor2 = c2
                        updateColorSwatches()
                        refreshPreview()
                    }
                    return@setOnClickListener
                }
                selectedColor1 = if (color.id == "none") "" else color.color
                selectedColor2 = if (color.id == "none") "" else color.color2
                updateColorSwatches()
                refreshPreview()
            }
            colorViews.add(swatch)
            colorRow.addView(swatch, LayoutHelper.createLinear(56, 56, 4f, 0f, 4f, 0f))
        }
        updateColorSwatches()
        colorScroll.addView(colorRow)
        root.addView(colorScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 14f))

        val saveBtn = createPrimaryButton(context, "Сохранить", fragment.resourceProvider)
        saveBtn.setOnClickListener {
            saveBtn.isEnabled = false
            RustCosmeticsManager.saveMyCosmeticsAsync(
                account = account,
                fontId = selectedFont,
                color1 = selectedColor1,
                color2 = selectedColor2,
                avatarShapeKey = self.avatarShape,
                bannerEffectId = self.bannerEffect
            ) { result ->
                saveBtn.isEnabled = true
                when (result) {
                    is SaveCosmeticsResult.Success -> {
                        sheet.dismiss()
                        onApplied?.invoke()
                        BulletinFactory.of(fragment).createSimpleBulletin(
                            org.telegram.messenger.R.raw.done,
                            "Стиль ника обновлён"
                        ).show()
                    }
                    is SaveCosmeticsResult.Locked -> {
                        sheet.dismiss()
                        showSupportSheet(fragment)
                    }
                    is SaveCosmeticsResult.Error -> {
                        RustCosmeticsManager.applyLocalSelfCache(
                            self.copy(font = selectedFont, color = selectedColor1, color2 = selectedColor2)
                        )
                        sheet.dismiss()
                        onApplied?.invoke()
                        BulletinFactory.of(fragment).createSimpleBulletin(
                            org.telegram.messenger.R.raw.info,
                            "Сохранено локально (сервер недоступен)"
                        ).show()
                    }
                }
            }
        }
        root.addView(saveBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 16f, 4f, 16f, 4f))

        val scroll = ScrollView(context).apply { addView(root) }
        sheet.setCustomView(scroll)
        sheet.show()
    }

    @JvmStatic
    fun showSupportSheet(fragment: BaseFragment) {
        val context = fragment.parentActivity ?: return
        val account = fragment.currentAccount
        val pricing = RustCosmeticsManager.currentCatalog.pricing
        val sheet = BottomSheet(context, false, fragment.resourceProvider)
        sheet.setTitle("RustGram Pro", true)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(6f), dp(20f), dp(18f))
        }

        val info = TextView(context).apply {
            text = "Доступ ко всем шрифтам, градиентам, формам аватарок и эффектам баннера.\n\n" +
                "Условие поддержки (от ${pricing.minUahEquivalent} грн):\n" +
                "• Реакция ${pricing.reactionStarsMin} ⭐ на пост в канале\n" +
                "• Подарок на ${pricing.giftStarsMin} ⭐\n" +
                "• Улучшенный NFT-подарок (флор от ${pricing.nftFloorStarsMin} ⭐)"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            setLineSpacing(dp(2f).toFloat(), 1.0f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, fragment.resourceProvider))
        }
        root.addView(info, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        val methodTitles = arrayOf("Реакция (${pricing.reactionStarsMin} ⭐)", "Подарок (${pricing.giftStarsMin} ⭐)", "NFT-подарок")
        val methodKeys = arrayOf("reaction", "gift", "nft")
        var selectedMethod = 0
        val methodRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val methodBtns = ArrayList<TextView>(3)
        fun updateMethods() {
            methodBtns.forEachIndexed { idx, tv ->
                val active = idx == selectedMethod
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(
                        if (active) Theme.multAlpha(Theme.getColor(Theme.key_featuredStickers_addButton, fragment.resourceProvider), 0.16f)
                        else Theme.getColor(Theme.key_windowBackgroundGray, fragment.resourceProvider)
                    )
                    if (active) setStroke(dp(1.2f), Theme.getColor(Theme.key_featuredStickers_addButton, fragment.resourceProvider))
                }
            }
        }
        methodTitles.forEachIndexed { idx, label ->
            val btn = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, fragment.resourceProvider))
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                setOnClickListener {
                    selectedMethod = idx
                    updateMethods()
                }
            }
            methodBtns.add(btn)
            methodRow.addView(btn, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 3, 0, 3, 0))
        }
        updateMethods()
        root.addView(methodRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))

        val txInput = EditTextBoldCursor(context).apply {
            hint = "ID транзакции или ссылка (tx_ref)"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, fragment.resourceProvider))
            setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText, fragment.resourceProvider))
            setSingleLine(true)
        }
        root.addView(txInput, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46, 0f, 0f, 0f, 14f))

        val verifyBtn = createPrimaryButton(context, "Проверить оплату", fragment.resourceProvider)
        verifyBtn.setOnClickListener {
            val txRef = txInput.text?.toString()?.trim().orEmpty()
            if (txRef.length < 4) {
                BulletinFactory.of(fragment).createSimpleBulletin(
                    org.telegram.messenger.R.raw.info,
                    "Укажите ID транзакции"
                ).show()
                return@setOnClickListener
            }
            verifyBtn.isEnabled = false
            verifyBtn.text = "Проверяем..."
            RustCosmeticsManager.verifySupportAsync(account, methodKeys[selectedMethod], txRef) { res ->
                verifyBtn.isEnabled = true
                verifyBtn.text = "Проверить оплату"
                if (res.ok) {
                    sheet.dismiss()
                    BulletinFactory.of(fragment).createSimpleBulletin(
                        org.telegram.messenger.R.raw.done,
                        "RustGram Pro активирован"
                    ).show()
                } else {
                    val msg = when (res.error) {
                        "payment_not_found_yet" -> "Оплата пока не найдена"
                        "tx_already_used" -> "Эта транзакция уже активирована"
                        else -> "Ошибка проверки (${res.error})"
                    }
                    BulletinFactory.of(fragment).createSimpleBulletin(
                        org.telegram.messenger.R.raw.info,
                        msg
                    ).show()
                }
            }
        }
        root.addView(verifyBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48))

        sheet.setCustomView(root)
        sheet.show()
    }

    private fun showCustomHexDialog(
        context: Context,
        cur1: String,
        cur2: String,
        rp: Theme.ResourcesProvider?,
        onPicked: (String, String) -> Unit
    ) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), 0)
        }
        val hexFilter = arrayOf(InputFilter.LengthFilter(7))
        val ed1 = EditTextBoldCursor(context).apply {
            hint = "#FF6B35"
            setText(cur1)
            filters = hexFilter
            setSingleLine(true)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
        }
        val ed2 = EditTextBoldCursor(context).apply {
            hint = "#F7C948 (второй цвет, необязательно)"
            setText(cur2)
            filters = hexFilter
            setSingleLine(true)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
        }
        box.addView(ed1, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44))
        box.addView(ed2, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0f, 8f, 0f, 0f))

        AlertDialog.Builder(context, rp)
            .setTitle("Свой цвет (HEX)")
            .setView(box)
            .setPositiveButton(LocaleController.getString(org.telegram.messenger.R.string.Save)) { _, _ ->
                val c1 = RustNameStyleHelper.normalizeHex(ed1.text?.toString())
                val c2 = RustNameStyleHelper.normalizeHex(ed2.text?.toString())
                if (c1.isNotEmpty()) {
                    onPicked(c1, c2)
                }
            }
            .setNegativeButton(LocaleController.getString(org.telegram.messenger.R.string.Cancel), null)
            .show()
    }

    private fun createPrimaryButton(context: Context, label: String, rp: Theme.ResourcesProvider?): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText, rp))
            background = Theme.createSimpleSelectorRoundRectDrawable(
                dp(12f),
                Theme.getColor(Theme.key_featuredStickers_addButton, rp),
                Theme.getColor(Theme.key_featuredStickers_addButtonPressed, rp)
            )
        }
    }

    private fun createSectionLabel(context: Context, label: String, rp: Theme.ResourcesProvider?): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader, rp))
        }
    }

    private class ShapeTileView(
        context: Context,
        val shapeKey: String,
        private val shapeId: Int,
        private val title: String,
        private val locked: Boolean,
        private val rp: Theme.ResourcesProvider?
    ) : View(context) {

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(10.5f).toFloat()
            textAlign = Paint.Align.CENTER
        }
        private val rect = RectF()
        private var selected = false

        fun setSelectedState(sel: Boolean) {
            if (selected != sel) {
                selected = sel
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            rect.set(0f, 0f, w, h)
            val accent = Theme.getColor(Theme.key_featuredStickers_addButton, rp)
            bgPaint.color = if (selected) Theme.multAlpha(accent, 0.14f)
            else Theme.getColor(Theme.key_windowBackgroundGray, rp)
            canvas.drawRoundRect(rect, dp(12f).toFloat(), dp(12f).toFloat(), bgPaint)
            if (selected) {
                strokePaint.color = accent
                strokePaint.strokeWidth = dp(1.6f).toFloat()
                rect.inset(dp(1f).toFloat(), dp(1f).toFloat())
                canvas.drawRoundRect(rect, dp(11f).toFloat(), dp(11f).toFloat(), strokePaint)
            }

            val size = dp(38f).toFloat()
            val path = RustAvatarShapeHelper.obtainOriginPath(shapeId, size, size)
            shapePaint.color = if (selected) accent else Theme.multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, rp), 0.72f)
            val save = canvas.save()
            canvas.translate((w - size) * 0.5f, dp(10f).toFloat())
            canvas.drawPath(path, shapePaint)
            canvas.restoreToCount(save)

            textPaint.color = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, rp)
            val label = if (locked) "$title •" else title
            val short = if (label.length > 10) label.take(9) + "…" else label
            canvas.drawText(short, w * 0.5f, h - dp(10f), textPaint)
        }
    }

    private class ColorSwatchView(
        context: Context,
        val asset: ColorAsset,
        private val locked: Boolean,
        private val rp: Theme.ResourcesProvider?
    ) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(11f).toFloat()
            textAlign = Paint.Align.CENTER
            typeface = AndroidUtilities.bold()
        }
        private var selected = false

        fun setSelectedState(sel: Boolean) {
            if (selected != sel) {
                selected = sel
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = minOf(width, height) * 0.40f
            val c1 = RustNameStyleHelper.parseHexOrNull(asset.color)
            val c2 = RustNameStyleHelper.parseHexOrNull(asset.color2)
            if (asset.id == "none") {
                paint.shader = null
                paint.color = Theme.getColor(Theme.key_windowBackgroundGray, rp)
                canvas.drawCircle(cx, cy, r, paint)
                textPaint.color = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, rp)
                canvas.drawText("Aa", cx, cy + dp(4f), textPaint)
            } else if (asset.id == "custom") {
                paint.shader = null
                paint.color = Theme.getColor(Theme.key_windowBackgroundGray, rp)
                canvas.drawCircle(cx, cy, r, paint)
                textPaint.color = Theme.getColor(Theme.key_featuredStickers_addButton, rp)
                canvas.drawText("HEX", cx, cy + dp(4f), textPaint)
            } else if (c1 != null && c2 != null) {
                paint.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, intArrayOf(c1, c2), null, Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, paint)
                paint.shader = null
            } else if (c1 != null) {
                paint.shader = null
                paint.color = c1
                canvas.drawCircle(cx, cy, r, paint)
            }

            if (locked) {
                textPaint.color = Color.WHITE
                paint.color = 0x77000000
                canvas.drawCircle(cx + r * 0.65f, cy - r * 0.65f, dp(7f).toFloat(), paint)
                canvas.drawText("★", cx + r * 0.65f, cy - r * 0.65f + dp(3.8f), textPaint)
            }
            if (selected) {
                strokePaint.color = Theme.getColor(Theme.key_featuredStickers_addButton, rp)
                strokePaint.strokeWidth = dp(2.2f).toFloat()
                canvas.drawCircle(cx, cy, r + dp(4f), strokePaint)
            }
        }
    }
}
