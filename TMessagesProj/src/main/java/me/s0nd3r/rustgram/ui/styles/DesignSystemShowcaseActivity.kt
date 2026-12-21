package me.s0nd3r.rustgram.ui.styles

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import me.s0nd3r.rustgram.core.RustThemeController
import me.s0nd3r.rustgram.design.InterfaceStyle
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.Switch

/**
 * Interactive live showcase comparing Miuix (HyperOS) and Material 3 Expressive components
 * with real-time Light / Dark / Monet switching and zero per-frame allocations.
 */
class DesignSystemShowcaseActivity : BaseFragment() {

    private var previewMiuix = InterfaceStyle.isMiuix()
    private var previewDark = Theme.isCurrentThemeDark()
    private var previewMonet = false

    private lateinit var rootContainer: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var wavyProgress: M3EWavyProgressView

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setTitle("Design System Showcase")
        actionBar.setAllowOverlayTitle(true)
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) finishFragment()
            }
        })

        scrollView = ScrollView(context)
        rootContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(28f))
        }
        scrollView.addView(rootContainer, LayoutHelper.createScroll(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP))
        fragmentView = scrollView
        rebuildShowcase(context)
        return fragmentView
    }

    private fun rebuildShowcase(context: Context) {
        rootContainer.removeAllViews()

        val miuixColors = MiuixThemeController.resolve(
            when {
                previewMonet && previewDark -> ColorSchemeMode.MonetDark
                previewMonet -> ColorSchemeMode.MonetLight
                previewDark -> ColorSchemeMode.Dark
                else -> ColorSchemeMode.Light
            },
            context = context
        )
        val m3eColors = M3EThemeController.resolve(previewDark, context = context)

        val bg = if (previewMiuix) miuixColors.surface else m3eColors.surfaceContainerLowest
        val cardColor = if (previewMiuix) miuixColors.surfaceContainer else m3eColors.surfaceContainer
        val textPrimary = if (previewMiuix) miuixColors.onSurface else m3eColors.onSurface
        val textSecondary = if (previewMiuix) miuixColors.onSurfaceVariantSummary else m3eColors.onSurfaceVariant
        val accent = if (previewMiuix) miuixColors.primary else m3eColors.primary
        val accentContainer = if (previewMiuix) miuixColors.tertiaryContainer else m3eColors.primaryContainer
        val onAccent = if (previewMiuix) miuixColors.onPrimary else m3eColors.onPrimary

        scrollView.setBackgroundColor(bg)
        actionBar.setBackgroundColor(if (previewMiuix) miuixColors.surface else m3eColors.surfaceContainerHigh)
        actionBar.setTitleColor(textPrimary)
        actionBar.setItemsColor(textPrimary, false)

        // 1. Theme mode switchers (MIUIX removed: Material You + iOS only)
        val styleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10f))
        }
        styleRow.addView(makeChip(context, "iOS (Liquid Glass)", previewMiuix, accent, onAccent, cardColor, textPrimary) {
            previewMiuix = true
            rebuildShowcase(context)
        }, LayoutHelper.createLinear(0, 42, 1f, 0, 0, 6, 0))
        styleRow.addView(makeChip(context, "M3 Expressive", !previewMiuix, accent, onAccent, cardColor, textPrimary) {
            previewMiuix = false
            rebuildShowcase(context)
        }, LayoutHelper.createLinear(0, 42, 1f, 6, 0, 0, 0))
        rootContainer.addView(styleRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(16f))
        }
        modeRow.addView(makeChip(context, "Светлая", !previewDark && !previewMonet, accentContainer, textPrimary, cardColor, textSecondary) {
            previewDark = false
            previewMonet = false
            rebuildShowcase(context)
        }, LayoutHelper.createLinear(0, 38, 1f, 0, 0, 4, 0))
        modeRow.addView(makeChip(context, "Тёмная", previewDark && !previewMonet, accentContainer, textPrimary, cardColor, textSecondary) {
            previewDark = true
            previewMonet = false
            rebuildShowcase(context)
        }, LayoutHelper.createLinear(0, 38, 1f, 4, 0, 4, 0))
        modeRow.addView(makeChip(context, "Monet", previewMonet, accentContainer, textPrimary, cardColor, textSecondary) {
            previewMonet = true
            rebuildShowcase(context)
        }, LayoutHelper.createLinear(0, 38, 1f, 4, 0, 0, 0))
        rootContainer.addView(modeRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        // 2. Hero Card (Squircle vs M3E 28dp)
        val heroCard = makeCard(context, cardColor, previewMiuix, dp(20f))
        heroCard.addView(TextView(context).apply {
            text = if (previewMiuix) "MIUIX Squircle Surface" else "Material 3 Expressive"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
            typeface = Typeface.DEFAULT_BOLD
        })
        heroCard.addView(TextView(context).apply {
            text = if (previewMiuix) {
                "Непрерывный суперэллипс G2, плоский NavigationBar и капсульный Switch без лишних теней."
            } else {
                "Тональные поверхности, радиус 28dp, морфинг кнопок при нажатии и волнистый индикатор прогресса."
            }
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            setPadding(0, dp(6f), 0, 0)
        })
        rootContainer.addView(heroCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 14f))

        // 3. Switch & Controls card
        val switchCard = makeCard(context, cardColor, previewMiuix, dp(16f))
        val swRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        swRow.addView(TextView(context).apply {
            text = if (previewMiuix) "SuperSwitch (spring 0.6 / 330)" else "Expressive Toggle"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
        }, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))
        val demoSwitch = Switch(context).apply {
            setChecked(true, false)
            setOnClickListener { setChecked(!isChecked, true) }
        }
        swRow.addView(demoSwitch, LayoutHelper.createLinear(56, 36))
        switchCard.addView(swRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        rootContainer.addView(switchCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 14f))

        // 4. Slider + Wavy Progress card
        val progressCard = makeCard(context, cardColor, previewMiuix, dp(16f))
        progressCard.addView(TextView(context).apply {
            text = "WavyProgressIndicator"
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10f))
        })
        wavyProgress = M3EWavyProgressView(context).apply {
            activeColor = accent
            trackColor = accentContainer
            progress = 0.64f
        }
        progressCard.addView(wavyProgress, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 24, 0f, 0f, 0f, 10f))
        val seekBar = SeekBar(context).apply {
            max = 100
            progress = 64
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    wavyProgress.progress = p / 100f
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        progressCard.addView(seekBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        rootContainer.addView(progressCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 14f))

        // 5. Morphing action buttons + AlertDialog launcher
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val morphPrimary = TextView(context).apply {
            text = "Тест AlertDialog"
            gravity = Gravity.CENTER
            setTextColor(onAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            background = M3EMorphShapeDrawable(accent, dp(if (previewMiuix) 16f else 14f).toFloat())
            isClickable = true
            setOnClickListener {
                AlertDialog.Builder(context, resourceProvider)
                    .setTitle(if (previewMiuix) "MIUIX Диалог" else "M3 Expressive Диалог")
                    .setMessage("Предпросмотр живого нативного диалога без заглушек и с правильной геометрией.")
                    .setPositiveButton("Готово", null)
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        }
        btnRow.addView(morphPrimary, LayoutHelper.createLinear(0, 48, 1f, 0, 0, 8, 0))

        val applyBtn = TextView(context).apply {
            text = "Применить стиль"
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            background = M3EMorphShapeDrawable(accentContainer, dp(if (previewMiuix) 16f else 14f).toFloat())
            isClickable = true
            setOnClickListener {
                val target = if (previewMiuix) RustThemeController.UI_STYLE_AIOS else RustThemeController.UI_STYLE_MATERIAL3
                RustThemeController.applyUiStyle(target, this@DesignSystemShowcaseActivity)
            }
        }
        btnRow.addView(applyBtn, LayoutHelper.createLinear(0, 48, 1f, 8, 0, 0, 0))
        rootContainer.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
    }

    private fun makeCard(context: Context, color: Int, isMiuix: Boolean, padPx: Int): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padPx, padPx, padPx, padPx)
            background = if (isMiuix) {
                MiuixCardDrawable(color, dp(MiuixThemeController.CARD_CORNER_RADIUS_DP).toFloat())
            } else {
                M3EMorphShapeDrawable(color, dp(M3EThemeController.EXPRESSIVE_CARD_RADIUS_DP).toFloat())
            }
        }
    }

    private fun makeChip(
        context: Context,
        label: String,
        selected: Boolean,
        selectedBg: Int,
        selectedText: Int,
        normalBg: Int,
        normalText: Int,
        onClick: () -> Unit
    ): FrameLayout {
        return FrameLayout(context).apply {
            background = M3EMorphShapeDrawable(if (selected) selectedBg else normalBg, dp(14f).toFloat())
            isClickable = true
            setOnClickListener { onClick() }
            addView(TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(if (selected) selectedText else normalText)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))
        }
    }
}
