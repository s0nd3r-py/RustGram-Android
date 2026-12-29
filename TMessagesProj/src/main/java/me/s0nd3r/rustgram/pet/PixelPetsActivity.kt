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
 * Clean Telegram-native Pixel Pets picker.
 * Shows live animated pets with full behavior parity — no telemetry bars or state-picker chips.
 */
class PixelPetsActivity : BaseFragment(), NotificationCenter.NotificationCenterDelegate {

    private var previewPetId: String = PetRegistry.DEFAULT_PET_ID
    private var savedPetId: String = PetRegistry.DEFAULT_PET_ID
    private var hostResumed: Boolean = false

    private var heroStage: FrameLayout? = null
    private var heroPetView: PixelPetView? = null
    private var heroTitleView: TextView? = null
    private var heroDescView: TextView? = null
    private var confirmBtn: TextView? = null

    private var errorBar: LinearLayout? = null
    private var errorText: TextView? = null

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
        val checkBadge: FrameLayout,
        val checkIcon: ImageView,
        val nameView: TextView
    )

    private val syncListener: (Long, PetSyncState, String?) -> Unit = { ownerUid, state, error ->
        if (ownerUid == getUserConfig().clientUserId || ownerUid == 0L) {
            updateErrorBar(state, error)
        }
    }

    override fun onFragmentCreate(): Boolean {
        super.onFragmentCreate()
        val self = PetSyncManager.getSelfPet(currentAccount)
        savedPetId = self.id
        previewPetId = self.id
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
        updateErrorBar(PetSyncManager.getSyncState(), PetSyncManager.getLastSyncError())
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
            setPadding(dp(16f), dp(12f), dp(16f), dp(28f))
        }

        // Subtle retry bar — hidden unless an actual sync failure or offline queue exists
        content.addView(buildErrorBar(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        // Clean Telegram-native preview card (no status dot, no state chips)
        content.addView(buildHeroCard(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 20f))

        val sectionLabel = TextView(context).apply {
            text = getString(R.string.RG_Pets_Available)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader))
            setPadding(dp(6f), 0, dp(6f), dp(8f))
        }
        content.addView(sectionLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20f), dp(28f), dp(20f), dp(28f))
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(getThemedColor(Theme.key_windowBackgroundWhite))
            }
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
        content.addView(gallery, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val footer = TextView(context).apply {
            text = getString(R.string.RG_Pets_Hint_Sync)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText4))
            setPadding(dp(6f), dp(14f), dp(6f), 0)
            setLineSpacing(dp(2f).toFloat(), 1f)
        }
        content.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))
        fragmentView = root

        refreshCatalogUi()
        updateErrorBar(PetSyncManager.getSyncState(), PetSyncManager.getLastSyncError())
        return root
    }

    private fun buildErrorBar(context: Context): View {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(10f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(getThemedColor(Theme.key_windowBackgroundWhite))
            }
            visibility = View.GONE
        }
        val msgView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val retry = TextView(context).apply {
            text = getString(R.string.RG_Pets_Retry)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4))
            setPadding(dp(10f), dp(4f), dp(6f), dp(4f))
            background = Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), 2)
            setOnClickListener {
                PetSyncManager.flushPendingSync(currentAccount)
            }
        }
        bar.addView(msgView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL))
        bar.addView(retry, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 8, 0, 0, 0))
        errorBar = bar
        errorText = msgView
        return bar
    }

    private fun buildHeroCard(context: Context): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
            background = GradientDrawable().apply {
                cornerRadius = dp(16f).toFloat()
                setColor(getThemedColor(Theme.key_windowBackgroundWhite))
            }
        }

        // Quiet borderless animated stage — tap the pet for a playful reaction
        val stage = FrameLayout(context)
        val petView = PixelPetView(context, preferMini = false, ignoreConcurrencyLimit = true).apply {
            setHostActive(hostResumed)
            setTapToReact(true)
        }
        stage.addView(petView, LayoutHelper.createFrame(108, 92, Gravity.CENTER))
        heroStage = stage
        heroPetView = petView
        card.addView(stage, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 132, 0f, 0f, 0f, 14f))

        val title = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        heroTitleView = title
        card.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 4))

        val desc = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            gravity = Gravity.CENTER
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        heroDescView = desc
        card.addView(desc, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 16f))

        val btn = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            setOnClickListener { confirmSelection() }
        }
        confirmBtn = btn
        card.addView(btn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46))

        return card
    }

    private fun confirmSelection() {
        if (previewPetId == savedPetId) return
        val ok = PetSyncManager.selectPet(currentAccount, previewPetId)
        if (ok) {
            savedPetId = previewPetId
            heroPetView?.triggerReaction()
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

        if (cardViews.keys != pets.mapTo(LinkedHashSet()) { it.id }) {
            gallery.removeAllViews()
            galleryPetViews.forEach { it.setHostActive(false) }
            galleryPetViews.clear()
            cardViews.clear()

            val screenDp = AndroidUtilities.displaySize.x / AndroidUtilities.density
            val cols = if (screenDp < 340f) 2 else 3
            val gap = dp(8f)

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
                    refreshHero()
                    refreshCardSelectionStyles()
                }
                heroPetView?.triggerReaction()
            }
        }

        val frame = FrameLayout(context)
        val petView = PixelPetView(context, preferMini = true, ignoreConcurrencyLimit = false).apply {
            setPet(pet, PetAnimState.IDLE)
            setHostActive(hostResumed)
        }
        val checkBadge = FrameLayout(context).apply {
            visibility = View.GONE
        }
        val checkIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageResource(R.drawable.round_check2)
        }
        checkBadge.addView(checkIcon, LayoutHelper.createFrame(14, 14, Gravity.CENTER))

        frame.addView(petView, LayoutHelper.createFrame(52, 46, Gravity.CENTER))
        frame.addView(checkBadge, LayoutHelper.createFrame(20, 20, Gravity.TOP or Gravity.RIGHT))
        card.addView(frame, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 54, 0f, 0f, 0f, 6f))

        val name = TextView(context).apply {
            text = PetRegistry.localizedName(pet)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        card.addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        return CardHolder(card, petView, checkBadge, checkIcon, name)
    }

    private fun refreshHero() {
        val pet = PetRegistry.getOrDefault(previewPetId)
        val defaultState = if (pet.supports(PetAnimState.BLINK)) PetAnimState.BLINK else PetAnimState.IDLE
        heroPetView?.setPet(pet, defaultState)
        heroTitleView?.text = PetRegistry.localizedName(pet)
        heroDescView?.text = PetRegistry.localizedDesc(pet)

        val stageTint = ColorUtils.setAlphaComponent(pet.accentColor, 26)
        heroStage?.background = GradientDrawable().apply {
            cornerRadius = dp(12f).toFloat()
            setColor(stageTint)
        }

        val isSaved = pet.id == savedPetId
        confirmBtn?.apply {
            if (isSaved) {
                text = getString(R.string.RG_Pets_Selected)
                isEnabled = false
                setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12f).toFloat()
                    setColor(getThemedColor(Theme.key_windowBackgroundGray))
                }
            } else {
                text = getString(R.string.RG_Pets_Select)
                isEnabled = true
                val accent = getThemedColor(Theme.key_featuredStickers_addButton)
                setTextColor(Color.WHITE)
                background = Theme.createSimpleSelectorRoundRectDrawable(
                    dp(12f), accent, ColorUtils.blendARGB(accent, Color.BLACK, 0.14f)
                )
            }
        }
    }

    private fun refreshCardSelectionStyles() {
        val surface = getThemedColor(Theme.key_windowBackgroundWhite)
        val accent = getThemedColor(Theme.key_featuredStickers_addButton)
        for ((id, holder) in cardViews) {
            val isPreview = id == previewPetId
            val isSaved = id == savedPetId
            holder.root.background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(surface)
                if (isPreview) {
                    setStroke(dp(2f), accent)
                }
            }
            holder.checkBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accent)
            }
            holder.checkIcon.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            holder.checkBadge.visibility = if (isSaved) View.VISIBLE else View.GONE
            holder.petView.refreshSettings()
            holder.nameView.text = PetRegistry.localizedName(PetRegistry.getOrDefault(id))
        }
    }

    private fun updateErrorBar(state: PetSyncState, error: String?) {
        val pending = CherrygramAppearanceConfig.forOwnerUid(
            getUserConfig().clientUserId.coerceAtLeast(1L)
        ).petSyncPending
        val show = state == PetSyncState.ERROR || state == PetSyncState.OFFLINE || (state == PetSyncState.IDLE && pending)
        errorBar?.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            errorText?.text = when (state) {
                PetSyncState.ERROR -> getString(R.string.RG_Pets_Sync_Error)
                else -> getString(R.string.RG_Pets_Sync_Offline)
            }
        }
    }
}
