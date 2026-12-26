package me.s0nd3r.rustgram.cosmetics

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ImageLocation
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.HeaderCell
import org.telegram.ui.Cells.RadioCell
import org.telegram.ui.Cells.ThemePreviewMessagesCell
import org.telegram.ui.Components.AvatarDrawable
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Stories.recorder.ButtonWithCounterView

object RustCosmeticsSheets {
    @JvmStatic fun fontLabel(id: String): String = CosmeticsDefaults.catalog.fonts
        .firstOrNull { it.id == id && id != "default" }?.name ?: getString(R.string.Default)

    @JvmStatic fun effectLabel(id: String): String = getString(when (id) {
        "snow" -> R.string.RG_CosmeticsSnow
        "sparks" -> R.string.RG_CosmeticsSparks
        "stars" -> R.string.RG_CosmeticsStars
        "ash" -> R.string.RG_CosmeticsAsh
        "petals" -> R.string.RG_CosmeticsPetals
        else -> R.string.RG_CosmeticsNone
    })

    @JvmStatic fun showSync(fragment: BaseFragment, onApplied: (() -> Unit)? = null) =
        CosmeticsVerification(fragment, onApplied).sync()

    @JvmStatic fun showSupportSheet(fragment: BaseFragment, onApplied: (() -> Unit)? = null) =
        CosmeticsVerification(fragment, onApplied).support()

    /** Read the latest snapshot on Apply. A batch may have delivered the other fields while editing. */
    private class Picker(val fragment: BaseFragment, val context: Context, title: Int, val onApplied: (() -> Unit)?) {
        val account = fragment.currentAccount
        val provider = fragment.resourceProvider
        val sheet = BottomSheet(context, false, provider)
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val initial: UserCosmetics
        var nested: AlertDialog? = null

        init {
            RustCosmeticsManager.prepareAccount(account)
            initial = RustCosmeticsManager.getSelfCosmetics(account)
            sheet.setTitle(getString(title), true)
            sheet.setAllowNestedScroll(false)
            sheet.setCustomView(ScrollView(context).apply { addView(root) })
        }

        fun color(key: Int) = Theme.getColor(key, provider)

        fun choices(label: Int): LinearLayout {
            root.addView(HeaderCell(context, Theme.key_dialogTextBlue2, 20, 7, false, provider).apply {
                setText(getString(label))
            }, MATCH_PARENT, WRAP_CONTENT)
            val row = LinearLayout(context).apply { setPadding(dp(8f), 0, dp(8f), 0) }
            root.addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                isHorizontalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(12f))
                addView(row)
                addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                                oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                        if (r <= l) return
                        v.removeOnLayoutChangeListener(this)
                        for (i in 0 until row.childCount) {
                            val child = row.getChildAt(i)
                            if (child.isSelected) {
                                scrollTo((child.left + child.right - width) / 2, 0)
                                break
                            }
                        }
                    }
                })
            }, MATCH_PARENT, WRAP_CONTENT)
            return row
        }

        fun show(change: (UserCosmetics) -> UserCosmetics) {
            if (initial.uid <= 0L) return
            val submit = ButtonWithCounterView(context, provider).apply {
                setText(getString(R.string.Apply), false)
                setOnClickListener {
                    if (fragment.isFinished || fragment.isPaused() || UserConfig.selectedAccount != account ||
                        fragment.currentAccount != account || fragment.userConfig.clientUserId != initial.uid) {
                        sheet.dismiss()
                        return@setOnClickListener
                    }
                    val current = RustCosmeticsManager.getSelfCosmetics(account)
                    val data = change(current)
                    if (data == current) {
                        sheet.dismiss()
                        return@setOnClickListener
                    }
                    if (RustCosmeticsManager.saveLocal(account, data)) {
                        me.s0nd3r.rustgram.presence.RustPresenceSync.syncCosmeticsAsync(account, data)
                        sheet.dismiss()
                        onApplied?.invoke()
                    }
                }
            }
            root.addView(submit, LinearLayout.LayoutParams(MATCH_PARENT, dp(48f)).apply {
                setMargins(dp(16f), dp(14f), dp(16f), dp(16f))
            })
            fragment.showDialog(sheet) { nested?.dismiss() }
        }
    }

    @JvmStatic
    fun showAvatarShapePicker(fragment: BaseFragment, onApplied: (() -> Unit)? = null) {
        val context = fragment.parentActivity ?: return
        val user = fragment.userConfig.currentUser ?: return
        val picker = Picker(fragment, context, R.string.RG_AvatarShape, onApplied)
        val location = ImageLocation.getForUser(user, ImageLocation.TYPE_SMALL)
        var selected = picker.initial.avatarShape
        var shapeChosen = false
        val title = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(picker.color(Theme.key_dialogTextBlack))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            setPadding(0, dp(8f), 0, 0)
        }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = picker.color(Theme.key_dialogButton)
            style = Paint.Style.STROKE
            strokeWidth = dp(2f).toFloat()
        }
        val tiles = mutableMapOf<String, View>()
        fun select(id: String) {
            tiles[selected]?.isSelected = false
            selected = id
            val tile = tiles[id]
            tile?.isSelected = true
            title.text = tile?.contentDescription
        }
        for (group in RustCosmeticsManager.currentCatalog.shapes.chunked(4)) {
            val row = LinearLayout(context).apply {
                weightSum = 4f
                setPadding(dp(8f), 0, dp(8f), 0)
            }
            for (shape in group) {
                val shapeId = RustAvatarShapeHelper.shapeIdFromKey(shape.id)
                val tile = object : BackupImageView(context) {
                    private val crop = Path()
                    private val outline = Path()

                    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                        super.onSizeChanged(w, h, oldw, oldh)
                        val inset = dp(8f)
                        val side = (minOf(w, h) - 2 * inset).coerceAtLeast(0)
                        setSize(side, side)
                        // Match the receiver's integer-centred bounds, including odd column widths.
                        val left = ((w - side) / 2).toFloat()
                        val top = ((h - side) / 2).toFloat()
                        val gap = (inset - dp(3f)).toFloat()
                        val outer = side + 2f * gap
                        RustAvatarShapeHelper.buildShapePath(crop, shapeId, left, top, side.toFloat(), side.toFloat())
                        RustAvatarShapeHelper.buildShapePath(outline, shapeId, left - gap, top - gap, outer, outer)
                    }

                    override fun onDraw(canvas: Canvas) {
                        if (isSelected) {
                            canvas.drawPath(outline, ring)
                        }
                        val save = canvas.save()
                        if (canvas.clipPath(crop)) super.onDraw(canvas)
                        canvas.restoreToCount(save)
                    }
                }
                tile.contentDescription = RustAvatarShapeHelper.getShapeTitle(shapeId)
                tile.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                tile.background = Theme.getSelectorDrawable(false)
                val placeholder = AvatarDrawable().apply {
                    setInfo(picker.account, user)
                    setRoundRadius(1)
                    setForcePlainRect(true)
                }
                tile.imageReceiver.setCurrentAccount(picker.account)
                tile.setRoundRadius(0)
                tile.setImage(location, "50_50", placeholder, user)
                tile.setOnClickListener {
                    shapeChosen = true
                    if (selected != shape.id) select(shape.id)
                }
                tiles[shape.id] = tile
                row.addView(tile, LinearLayout.LayoutParams(0, dp(68f), 1f))
            }
            picker.root.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        picker.root.addView(title, MATCH_PARENT, WRAP_CONTENT)
        select(selected)
        picker.show { if (shapeChosen) it.copy(avatarShape = selected) else it }
    }

    @JvmStatic
    fun showNicknameStylePicker(fragment: BaseFragment, onApplied: (() -> Unit)? = null) {
        val context = fragment.parentActivity ?: return
        val picker = Picker(fragment, context, R.string.RG_CosmeticsName, onApplied)
        val catalog = RustCosmeticsManager.currentCatalog
        var style = picker.initial
        var fontChosen = false
        var colorsChosen = false
        val preview = ThemePreviewMessagesCell(context, fragment.parentLayout, style, picker.provider, picker.account)
        picker.root.addView(preview, MATCH_PARENT, WRAP_CONTENT)
        val fonts = picker.choices(R.string.RG_CosmeticsFont)
        val colors = picker.choices(R.string.RG_CosmeticsGradient)
        val fontViews = mutableMapOf<String, TextView>()
        val colorViews = mutableMapOf<String, View>()
        val selectedInk = picker.color(Theme.key_dialogButton)
        val normalInk = picker.color(Theme.key_dialogTextBlack)
        val chipBg = ColorUtils.setAlphaComponent(normalInk, 14)
        val chipSelectedBg = ColorUtils.setAlphaComponent(selectedInk, 34)
        fun chipDrawable(selected: Boolean) = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(18f).toFloat()
            setColor(if (selected) chipSelectedBg else chipBg)
            if (selected) {
                setStroke(dp(1.5f), selectedInk)
            }
        }
        fun TextView.markFont(selected: Boolean) {
            isSelected = selected
            setTextColor(if (selected) selectedInk else normalInk)
            background = chipDrawable(selected)
        }
        fun colorKey() = catalog.colors.firstOrNull {
            it.id != "custom" && style.color.equals(it.color, true) && style.color2.equals(it.color2, true)
        }?.id ?: "custom"
        var selectedColor = colorKey()
        fun chooseColors(first: String, second: String) {
            colorsChosen = true
            if (style.color.equals(first, true) && style.color2.equals(second, true)) return
            style = style.copy(color = first, color2 = second)
            val next = colorKey()
            if (selectedColor != next) {
                colorViews[selectedColor]?.isSelected = false
                selectedColor = next
                colorViews[next]?.isSelected = true
            }
            preview.setPreviewNameStyle(style)
        }
        for (font in catalog.fonts) {
            val sample = TextView(context).apply {
                text = fontLabel(font.id)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setPadding(dp(16f), 0, dp(16f), 0)
                typeface = RustNameStyleHelper.cachedTypeface(font.id) ?: AndroidUtilities.bold()
                markFont(style.font == font.id)
                setOnClickListener {
                    fontChosen = true
                    if (style.font == font.id) return@setOnClickListener
                    fontViews[style.font]?.markFont(false)
                    markFont(true)
                    style = style.copy(font = font.id)
                    preview.setPreviewNameStyle(style)
                }
            }
            fontViews[font.id] = sample
            fonts.addView(sample, LinearLayout.LayoutParams(WRAP_CONTENT, dp(36f)).apply {
                setMargins(dp(4f), dp(6f), dp(4f), dp(6f))
            })
        }
        for (color in catalog.colors) {
            val view = Swatch(context, color, picker.provider)
            view.isSelected = color.id == selectedColor
            view.setOnClickListener {
                if (color.id == "custom") {
                    pickHex(picker, style, ::chooseColors)
                } else {
                    chooseColors(color.color, color.color2)
                }
            }
            colorViews[color.id] = view
            colors.addView(view, dp(52f), dp(52f))
        }
        picker.show { it.applyNameEdit(style, fontChosen, colorsChosen) }
        RustNameStyleHelper.preload(fontViews.keys) { ready ->
            if (picker.sheet.isShowing) {
                for (id in ready) fontViews[id]?.typeface = RustNameStyleHelper.cachedTypeface(id)
                if (style.font in ready) preview.setPreviewNameStyle(style)
            }
        }
    }

    private class Swatch(context: Context, asset: ColorAsset, provider: Theme.ResourcesProvider?) : View(context) {
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Theme.getColor(Theme.key_dialogButton, provider)
            strokeWidth = dp(2f).toFloat()
        }
        private val label = when (asset.id) { "none" -> "Aa"; "custom" -> "#"; else -> "" }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            val first = RustNameStyleHelper.parseHexOrNull(asset.color)
            val end = RustNameStyleHelper.parseHexOrNull(asset.color2)
            color = if (label.isNotEmpty() || first == null) Theme.getColor(Theme.key_dialogBackgroundGray, provider) else first
            if (first != null && end != null) {
                shader = LinearGradient(dp(8f).toFloat(), 0f, dp(44f).toFloat(), 0f, first, end, Shader.TileMode.CLAMP)
            }
        }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.getColor(Theme.key_dialogTextBlack, provider)
            textSize = dp(15f).toFloat()
            typeface = AndroidUtilities.bold()
            textAlign = Paint.Align.CENTER
        }

        init {
            background = Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, provider),
                Theme.RIPPLE_MASK_CIRCLE_TO_BOUND_EDGE)
            contentDescription = when (asset.id) {
                "none" -> getString(R.string.Default)
                "custom" -> getString(R.string.RG_CosmeticsHex)
                else -> asset.name.ifBlank { asset.color }
            }
        }

        override fun onDraw(canvas: Canvas) {
            val x = width * 0.5f
            val y = height * 0.5f
            canvas.drawCircle(x, y, dp(17f).toFloat(), fill)
            if (isSelected) canvas.drawCircle(x, y, dp(21f).toFloat(), edge)
            if (label.isNotEmpty()) canvas.drawText(label, x, y - (ink.ascent() + ink.descent()) / 2f, ink)
        }
    }

    private fun pickHex(picker: Picker, style: UserCosmetics, apply: (String, String) -> Unit) {
        val context = picker.context
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), 0, dp(22f), 0)
        }
        fun field(value: String, label: String) = EditTextBoldCursor(context).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            // Keep one extra character so a pasted 8-digit value cannot become valid by truncation.
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(8))
            background = Theme.createEditTextDrawable(context, true)
            setHintText(label)
            setHintColor(picker.color(Theme.key_dialogTextGray2))
            setTextColor(picker.color(Theme.key_dialogTextBlack))
            setText(value)
            setSelection(length())
            box.addView(this, MATCH_PARENT, dp(52f))
        }
        val first = field(style.color, "#3390EC")
        val end = field(style.color2, getString(R.string.RG_CosmeticsSecond))
        val dialog = AlertDialog.Builder(context, picker.provider)
            .setTitle(getString(R.string.RG_CosmeticsHex)).setView(box)
            .setNegativeButton(getString(R.string.Cancel)) { d, _ -> d.dismiss() }
            .setPositiveButton(getString(R.string.Apply)) { d, _ ->
                val a = RustNameStyleHelper.normalizeHex(first.text?.toString())
                val b = RustNameStyleHelper.normalizeHex(end.text?.toString())
                val invalid = when {
                    first.length() > 7 || a.isEmpty() -> first
                    end.length() > 7 || !end.text.isNullOrBlank() && b.isEmpty() -> end
                    else -> null
                }
                if (invalid != null) {
                    invalid.requestFocus()
                    invalid.error = getString(R.string.RG_CosmeticsInvalidHex)
                } else {
                    apply(a, b)
                    d.dismiss()
                }
            }.create()
        dialog.setDismissDialogByButtons(false)
        picker.nested = dialog
        dialog.setOnDismissListener { picker.nested = null }
        dialog.show()
        first.requestFocus()
        AndroidUtilities.showKeyboard(first)
    }

    @JvmStatic
    fun showEffectPicker(fragment: BaseFragment, onApplied: (() -> Unit)? = null) {
        val context = fragment.parentActivity ?: return
        val picker = Picker(fragment, context, R.string.RG_CosmeticsParticles, onApplied)
        var selected = picker.initial.bannerEffect
        var effectChosen = false

        // Native rounded Telegram-style profile header preview card (avatar + styled name + live sprites).
        val account = fragment.currentAccount
        val user = UserConfig.getInstance(account).currentUser
        val headerBgTop = if (Theme.isCurrentThemeDark()) 0xFF1E222B.toInt() else picker.color(Theme.key_actionBarDefault)
        val headerBgBottom = picker.color(Theme.key_dialogBackground)
        val previewCard = FrameLayout(context).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(headerBgTop, headerBgBottom)
            ).apply { cornerRadius = dp(18f).toFloat() }
            clipToOutline = true
        }
        val particles = RustBannerParticlesView(context).apply { setEffect(selected) }
        previewCard.addView(particles, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(18f), dp(16f), dp(16f))
        }
        val avatar = org.telegram.ui.Components.BackupImageView(context).apply {
            val ad = org.telegram.ui.Components.AvatarDrawable()
            if (user != null) {
                ad.setInfo(account, user)
                setForUserOrChat(user, ad)
            } else {
                setImageDrawable(ad)
            }
            setRoundRadius(dp(34f))
        }
        col.addView(avatar, LayoutHelper.createLinear(68, 68, Gravity.CENTER_HORIZONTAL))
        val nameView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
            typeface = org.telegram.messenger.AndroidUtilities.bold()
            gravity = Gravity.CENTER
            maxLines = 1
            text = org.telegram.messenger.UserObject.getUserName(user) ?: "RustGram"
            RustNameStyleHelper.applyToTextView(
                this,
                picker.initial,
                picker.color(Theme.key_dialogTextBlack),
                org.telegram.messenger.AndroidUtilities.bold()
            )
        }
        col.addView(nameView, LayoutHelper.createLinear(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 10, 0, 0))
        previewCard.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        picker.root.addView(previewCard, LayoutHelper.createLinear(MATCH_PARENT, 152, 16f, 8f, 16f, 8f))

        val effects = RustCosmeticsManager.currentCatalog.effects
        val cells = mutableMapOf<String, RadioCell>()
        for (effect in effects) {
            val cell = RadioCell(context, true, 20, picker.provider).apply {
                setText(effectLabel(effect.id), effect.id == selected, effect != effects.last())
                background = Theme.getSelectorDrawable(false)
                setOnClickListener {
                    effectChosen = true
                    if (selected == effect.id) return@setOnClickListener
                    cells[selected]?.setChecked(false, true)
                    selected = effect.id
                    setChecked(true, true)
                    particles.setEffect(selected)
                }
            }
            cells[effect.id] = cell
            picker.root.addView(cell, MATCH_PARENT, WRAP_CONTENT)
        }
        picker.show { if (effectChosen) it.copy(bannerEffect = selected) else it }
    }
}
