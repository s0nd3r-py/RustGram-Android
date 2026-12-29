package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/**
 * Native Telegram/Apple-styled Pixel Pets picker & manager.
 *
 * Allows previewing real animations across all supported states before confirming,
 * saving immediately per account, and monitoring Cloudflare Worker sync state.
 */
class PixelPetsActivity : BaseFragment(), NotificationCenter.NotificationCenterDelegate {

    private var previewPetId: String = PetRegistry.DEFAULT_PET_ID
    private var savedPetId: String = PetRegistry.DEFAULT_PET_ID
    private var previewState: PetAnimState = PetAnimState.IDLE
    private var hostResumed: Boolean = false

    private var heroPetView: PixelPetView? = null
    private var heroTitleView: TextView? = null
    private var heroDescView: TextView? = null
    private var heroDefaultBadge: TextView? = null
    private var heroStage: FrameLayout? = null
    private var stateChipsRow: LinearLayout? = null
    private var syncDot: View? = null
    private var syncLabel: TextView? = null
    private var syncRetryBtn: TextView? = null
    private var confirmBtn: TextView? = null
    private var galleryContainer: LinearLayout? = null
    private var statusBox: LinearLayout? = null
    private var statusProgress: ProgressBar? = null
    private var statusText: TextView? = null
    private var statusRetryBtn: TextView? = null
    private val galleryPetViews = ArrayList<PixelPetView>()
    private val cardViews = LinkedHashMap<String, CardHolder>()

    private class CardHolder(
        val root: LinearLayout,
        val petView: PixelPetView,
        val checkBadge: ImageView
    )

    private val syncListener: (Long, PetSyncState, String?) -> Unit = { ownerUid, state, error ->
        if (ownerUid == getUserConfig().clientUserId || ownerUid == 0L) {
            updateSyncUi(state, error)
        }
    }

    override fun onFragmentCreate(): Boolean {
        super.onFragmentCreate()
        val self = PetSyncManager.getSelfPet(currentAccount)
        savedPetId = self.id
        previewPetId = self.id
        previewState = if (self.supports(PetAnimState.BLINK)) PetAnimState.BLINK else PetAnimState.IDLE
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.rustGramPetsUpdated)
        PetSyncManager.addSyncListener(syncListener)
        PetRegistry.loadAsync(force = false) {
            if (fragmentView != null) {
                refreshCatalogUi()
            }
        }
        PetSyncManager.refreshSelfPetAsync(currentAccount, force = false)
        return true
    }

    override fun onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.rustGramPetsUpdated)
        PetSyncManager.removeSyncListener(syncListener)
        setPetsActive(false)
        galleryPetViews.clear()
        cardViews.clear()
        super.onFragmentDestroy()
    }

    override fun onResume() {
        super.onResume()
        hostResumed = true
        val self = PetSyncManager.getSelfPet(currentAccount)
        savedPetId = self.id
        setPetsActive(true)
        refreshHero()
        refreshCardSelectionStyles()
        updateSyncUi(PetSyncManager.getSyncState(), PetSyncManager.getLastSyncError())
    }

    override fun onPause() {
        hostResumed = false
        setPetsActive(false)
        super.onPause()
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.rustGramPetsUpdated) {
            val self = PetSyncManager.getSelfPet(currentAccount)
            val prevSaved = savedPetId
            savedPetId = self.id
            if (prevSaved == previewPetId && prevSaved != savedPetId) {
                previewPetId = savedPetId
            }
            refreshCatalogUi()
        }
    }

    private fun setPetsActive(active: Boolean) {
        heroPetView?.setHostActive(active)
        for (v in galleryPetViews) {
            v.setHostActive(active)
        }
    }

    private fun dp(v: Float): Int = AndroidUtilities.dp(v)

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setAllowOverlayTitle(true)
        actionBar.setTitle(getString(R.string.RG_Pets_Title))
        actionBar.setBackgroundColor(getThemedColor(Theme.key_actionBarDefault))
        actionBar.setTitleColor(getThemedColor(Theme.key_actionBarDefaultTitle))
        actionBar.setItemsColor(getThemedColor(Theme.key_actionBarDefaultIcon), false)
        actionBar.setItemsBackgroundColor(getThemedColor(Theme.key_actionBarDefaultSelector), false)

        val menu = actionBar.createMenu()
        menu.addItem(1, R.drawable.msg_settings)

        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) {
                    finishFragment()
                } else if (id == 1) {
                    presentFragment(PixelPetsSettingsActivity())
                }
            }
        })

        val root = FrameLayout(context).apply {
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray))
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(28f))
        }

        content.addView(buildHeroCard(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 18f))

        val sectionLabel = TextView(context).apply {
            text = getString(R.string.RG_Pets_Available)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader))
            setPadding(dp(6f), 0, dp(6f), dp(8f))
        }
        content.addView(sectionLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20f), dp(28f), dp(20f), dp(28f))
            background = cardBg(getThemedColor(Theme.key_windowBackgroundWhite), dp(16f).toFloat(), getThemedColor(Theme.key_divider))
            visibility = View.GONE
        }
        val progress = ProgressBar(context)
        val stText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            gravity = Gravity.CENTER
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
        }
        val stRetry = TextView(context).apply {
            text = getString(R.string.RG_Pets_Retry)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4))
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            background = Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), 2)
            setOnClickListener {
                PetRegistry.loadAsync(force = true) { refreshCatalogUi() }
                refreshCatalogUi()
            }
        }
        box.addView(progress, LayoutHelper.createLinear(32, 32, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 10))
        box.addView(stText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 8))
        box.addView(stRetry, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        statusBox = box
        statusProgress = progress
        statusText = stText
        statusRetryBtn = stRetry
        content.addView(box, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        val gallery = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        galleryContainer = gallery
        content.addView(gallery, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 16f))

        content.addView(buildSettingsLinkRow(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val footer = TextView(context).apply {
            text = getString(R.string.RG_Pets_Hint_Sync)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText4))
            setPadding(dp(8f), dp(12f), dp(8f), 0)
            setLineSpacing(dp(2f).toFloat(), 1f)
        }
        content.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))
        fragmentView = root

        refreshCatalogUi()
        updateSyncUi(PetSyncManager.getSyncState(), PetSyncManager.getLastSyncError())
        return root
    }

    private fun buildHeroCard(context: Context): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(18f))
            background = cardBg(getThemedColor(Theme.key_windowBackgroundWhite), dp(18f).toFloat(), getThemedColor(Theme.key_divider))
        }

        // Top sync status bar
        val syncRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
            }
        }
        val sLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val sRetry = TextView(context).apply {
            text = getString(R.string.RG_Pets_Retry)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4))
            setPadding(dp(8f), dp(2f), dp(4f), dp(2f))
            visibility = View.GONE
            setOnClickListener {
                PetSyncManager.flushPendingSync(currentAccount)
            }
        }
        syncRow.addView(dot, LayoutHelper.createLinear(8, 8, Gravity.CENTER_VERTICAL, 0, 0, 7, 0))
        syncRow.addView(sLabel, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL))
        syncRow.addView(sRetry, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        syncDot = dot
        syncLabel = sLabel
        syncRetryBtn = sRetry
        card.addView(syncRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        // Preview stage
        val stage = FrameLayout(context)
        val petView = PixelPetView(context, preferMini = false, ignoreConcurrencyLimit = true).apply {
            setHostActive(hostResumed)
            setTapToReact(true)
        }
        stage.addView(petView, LayoutHelper.createFrame(112, 92, Gravity.CENTER))
        heroStage = stage
        heroPetView = petView
        card.addView(stage, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 132, 0f, 0f, 0f, 14f))

        // Title + default badge row
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
        }
        val defBadge = TextView(context).apply {
            text = getString(R.string.RG_Pets_DefaultBadge)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
            typeface = AndroidUtilities.bold()
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            visibility = View.GONE
        }
        titleRow.addView(title, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        titleRow.addView(defBadge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 8, 0, 0, 0))
        heroTitleView = title
        heroDefaultBadge = defBadge
        card.addView(titleRow, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 4))

        val desc = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            gravity = Gravity.CENTER
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
        }
        heroDescView = desc
        card.addView(desc, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        // State chips strip (strictly populated with pet.supportedStates)
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        stateChipsRow = chips
        chipScroll.addView(chips, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(chipScroll, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 14))

        // Confirm button
        val btn = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            setPadding(dp(24f), dp(12f), dp(24f), dp(12f))
            setOnClickListener { confirmSelection() }
        }
        confirmBtn = btn
        card.addView(btn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46))

        return card
    }

    private fun buildSettingsLinkRow(context: Context): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(14f), dp(14f))
            background = cardBg(getThemedColor(Theme.key_windowBackgroundWhite), dp(16f).toFloat(), getThemedColor(Theme.key_divider))
            foreground = Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), 2)
            setOnClickListener { presentFragment(PixelPetsSettingsActivity()) }
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.msg_settings)
            colorFilter = PorterDuffColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlueIcon), PorterDuff.Mode.SRC_IN)
        }
        val label = TextView(context).apply {
            text = getString(R.string.RG_Pets_Settings)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
        }
        val arrow = ImageView(context).apply {
            setImageResource(R.drawable.msg_arrowright)
            colorFilter = PorterDuffColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteGrayIcon), PorterDuff.Mode.SRC_IN)
        }
        row.addView(icon, LayoutHelper.createLinear(24, 24, Gravity.CENTER_VERTICAL, 0, 0, 14, 0))
        row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL))
        row.addView(arrow, LayoutHelper.createLinear(20, 20, Gravity.CENTER_VERTICAL))
        return row
    }

    private fun confirmSelection() {
        if (previewPetId == savedPetId) return
        val ok = PetSyncManager.selectPet(currentAccount, previewPetId)
        if (ok) {
            savedPetId = previewPetId
            refreshHero()
            refreshCardSelectionStyles()
            (parentActivity as? LaunchActivity)?.refreshGlobalPetOverlay()
        }
    }

    private fun refreshCatalogUi() {
        val ctx = context ?: return
        val pets = PetRegistry.available()
        val box = statusBox
        val gallery = galleryContainer ?: return

        if (!PetRegistry.isLoaded() && pets.size <= 1) {
            box?.visibility = View.VISIBLE
            if (PetRegistry.hasLoadError()) {
                statusProgress?.visibility = View.GONE
                statusText?.text = getString(R.string.RG_Pets_LoadError)
                statusRetryBtn?.visibility = View.VISIBLE
            } else {
                statusProgress?.visibility = View.VISIBLE
                statusText?.text = getString(R.string.RG_Pets_Loading)
                statusRetryBtn?.visibility = View.GONE
            }
        } else if (pets.isEmpty()) {
            box?.visibility = View.VISIBLE
            statusProgress?.visibility = View.GONE
            statusText?.text = getString(R.string.RG_Pets_Empty)
            statusRetryBtn?.visibility = View.VISIBLE
        } else {
            box?.visibility = View.GONE
        }

        // Rebuild gallery only when pet list actually changes.
        if (cardViews.keys != pets.mapTo(LinkedHashSet()) { it.id }) {
            gallery.removeAllViews()
            galleryPetViews.forEach { it.setHostActive(false) }
            galleryPetViews.clear()
            cardViews.clear()

            val screenDp = AndroidUtilities.displaySize.x / AndroidUtilities.density
            val cols = if (screenDp < 340f) 2 else 3
            val gap = dp(10f)

            var idx = 0
            while (idx < pets.size) {
                val rowLayout = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                for (c in 0 until cols) {
                    val pet = pets.getOrNull(idx + c)
                    val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c > 0) leftMargin = gap
                    }
                    if (pet != null) {
                        val holder = createPetCard(ctx, pet)
                        cardViews[pet.id] = holder
                        galleryPetViews.add(holder.petView)
                        rowLayout.addView(holder.root, lp)
                    } else {
                        rowLayout.addView(View(ctx), lp)
                    }
                }
                val rLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx + cols < pets.size) bottomMargin = gap
                }
                gallery.addView(rowLayout, rLp)
                idx += cols
            }
        }

        refreshHero()
        refreshCardSelectionStyles()
    }

    private fun createPetCard(context: Context, pet: PetDefinition): CardHolder {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8f), dp(12f), dp(8f), dp(10f))
            setOnClickListener {
                if (previewPetId != pet.id) {
                    previewPetId = pet.id
                    previewState = if (pet.supports(previewState)) previewState
                    else if (pet.supports(PetAnimState.BLINK)) PetAnimState.BLINK
                    else PetAnimState.IDLE
                    refreshHero()
                    refreshCardSelectionStyles()
                } else {
                    heroPetView?.triggerReaction()
                }
            }
        }

        val frame = FrameLayout(context)
        val petView = PixelPetView(context, preferMini = true, ignoreConcurrencyLimit = false).apply {
            setPet(pet, if (pet.supports(PetAnimState.WALK)) PetAnimState.IDLE else PetAnimState.IDLE)
            setHostActive(hostResumed)
        }
        val check = ImageView(context).apply {
            setImageResource(R.drawable.round_check2)
            colorFilter = PorterDuffColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlueIcon), PorterDuff.Mode.SRC_IN)
            visibility = View.GONE
        }
        frame.addView(petView, LayoutHelper.createFrame(52, 46, Gravity.CENTER))
        frame.addView(check, LayoutHelper.createFrame(18, 18, Gravity.TOP or Gravity.RIGHT))
        card.addView(frame, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 54, 0f, 0f, 0f, 6f))

        val name = TextView(context).apply {
            text = PetRegistry.localizedName(pet)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        card.addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        return CardHolder(card, petView, check)
    }

    private fun refreshHero() {
        val ctx = context ?: return
        val pet = PetRegistry.getOrDefault(previewPetId)
        if (!pet.supports(previewState)) {
            previewState = if (pet.supports(PetAnimState.IDLE)) PetAnimState.IDLE else pet.supportedStates.first()
        }
        heroPetView?.setPet(pet, previewState)
        heroTitleView?.text = PetRegistry.localizedName(pet)
        heroDescView?.text = PetRegistry.localizedDesc(pet)

        val stageTint = ColorUtils.setAlphaComponent(pet.accentColor, 26)
        val stageStroke = ColorUtils.setAlphaComponent(pet.accentColor, 60)
        heroStage?.background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(stageTint)
            setStroke(dp(1f), stageStroke)
        }

        heroDefaultBadge?.apply {
            visibility = if (pet.isDefault) View.VISIBLE else View.GONE
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4))
            background = GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat()
                setColor(ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlueIcon), 28))
            }
        }

        // Rebuild interactive state chips strictly from real supported states.
        stateChipsRow?.let { chips ->
            chips.removeAllViews()
            val accent = getThemedColor(Theme.key_windowBackgroundWhiteBlueIcon)
            val surface = getThemedColor(Theme.key_windowBackgroundGray)
            val activeText = Color.WHITE
            val inactiveText = getThemedColor(Theme.key_windowBackgroundWhiteGrayText)
            for (st in pet.supportedStates) {
                val active = st == previewState
                val chip = TextView(ctx).apply {
                    text = PetRegistry.localizedStateName(st)
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
                    typeface = if (active) AndroidUtilities.bold() else AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
                    setTextColor(if (active) activeText else inactiveText)
                    setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12f).toFloat()
                        setColor(if (active) accent else surface)
                    }
                    setOnClickListener {
                        previewState = st
                        heroPetView?.setAnimState(st)
                        refreshHero()
                    }
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(6f)
                }
                chips.addView(chip, lp)
            }
        }

        val isSaved = pet.id == savedPetId
        confirmBtn?.apply {
            if (isSaved) {
                text = getString(R.string.RG_Pets_Selected)
                isEnabled = false
                setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14f).toFloat()
                    setColor(getThemedColor(Theme.key_windowBackgroundGray))
                }
            } else {
                text = getString(R.string.RG_Pets_Select)
                isEnabled = true
                val accent = getThemedColor(Theme.key_featuredStickers_addButton)
                setTextColor(Color.WHITE)
                background = Theme.createSimpleSelectorRoundRectDrawable(
                    dp(14f), accent, ColorUtils.blendARGB(accent, Color.BLACK, 0.14f)
                )
            }
        }
    }

    private fun refreshCardSelectionStyles() {
        val surface = getThemedColor(Theme.key_windowBackgroundWhite)
        val divider = getThemedColor(Theme.key_divider)
        val accent = getThemedColor(Theme.key_windowBackgroundWhiteBlueIcon)
        for ((id, holder) in cardViews) {
            val isPreview = id == previewPetId
            val isSaved = id == savedPetId
            holder.root.background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(surface)
                setStroke(if (isPreview) dp(2f) else 1, if (isPreview) accent else divider)
            }
            holder.checkBadge.visibility = if (isSaved) View.VISIBLE else View.GONE
            holder.petView.refreshSettings()
        }
    }

    private fun updateSyncUi(state: PetSyncState, error: String?) {
        val selfSettings = PetSyncManager.getSelfPetSettings(currentAccount)
        val pending = CherrygramAppearanceConfig.forOwnerUid(
            getUserConfig().clientUserId.coerceAtLeast(1L)
        ).petSyncPending
        val effective = when {
            state == PetSyncState.IDLE && pending -> PetSyncState.OFFLINE
            state == PetSyncState.IDLE && selfSettings.version > 0 -> PetSyncState.SYNCED
            else -> state
        }
        val (textRes, dotColor, showRetry) = when (effective) {
            PetSyncState.LOADING -> Triple(R.string.RG_Pets_Sync_Loading, 0xFF8E8E93.toInt(), false)
            PetSyncState.SAVING -> Triple(R.string.RG_Pets_Sync_Saving, 0xFFF5A623.toInt(), false)
            PetSyncState.SYNCING -> Triple(R.string.RG_Pets_Sync_Syncing, 0xFF3390EC.toInt(), false)
            PetSyncState.SYNCED -> Triple(R.string.RG_Pets_Sync_Synced, 0xFF34C759.toInt(), false)
            PetSyncState.OFFLINE -> Triple(R.string.RG_Pets_Sync_Offline, 0xFFF5A623.toInt(), true)
            PetSyncState.ERROR -> Triple(R.string.RG_Pets_Sync_Error, 0xFFFF3B30.toInt(), true)
            PetSyncState.IDLE -> Triple(R.string.RG_Pets_Sync_Idle, 0xFF8E8E93.toInt(), pending)
        }
        (syncDot?.background as? GradientDrawable)?.setColor(dotColor)
        syncLabel?.text = if (effective == PetSyncState.ERROR && !error.isNullOrBlank()) {
            "${getString(textRes)} ($error)"
        } else {
            getString(textRes)
        }
        syncRetryBtn?.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private fun cardBg(fill: Int, radius: Float, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill)
            setStroke(1, stroke)
        }
}
