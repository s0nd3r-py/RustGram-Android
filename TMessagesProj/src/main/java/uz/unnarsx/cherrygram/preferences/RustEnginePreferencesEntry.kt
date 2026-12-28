package uz.unnarsx.cherrygram.preferences

import android.view.View
import me.s0nd3r.rustgram.botstudio.ui.ModuleDownloadSheet
import me.s0nd3r.rustgram.core.RustEventDispatcher
import me.s0nd3r.rustgram.web.GeckoModuleManager
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

class RustEnginePreferencesEntry : BaseCGPreferencesEntry() {

    private val highRefreshRow = 1
    private val voiceStudioRow = 2
    private val urlShieldRow = 3
    private val pingDcRow = 4
    private val deletedVaultRow = 5
    private val miniAppEngineRow = 6
    private val geckoModuleRow = 7
    private val rustPerfBoostRow = 8
    private val scrollThrottleBgRow = 9
    private val ftsIndexingRow = 10
    private val rustCryptoAccelRow = 11
    private val rustFlushCacheRow = 12

    private var dcPingSummary = getString(R.string.RG_Engine_PingStart)
    private var lastGeckoProgressStep = -1

    private val geckoDownloadListener = object : GeckoModuleManager.DownloadListener {
        override fun onStateChanged(
            state: Int,
            progressPercent: Int,
            downloadedBytes: Long,
            totalBytes: Long,
            errorMessage: String?
        ) {
            if (state == GeckoModuleManager.STATE_DOWNLOADING && totalBytes > 0L) {
                val step = progressPercent / 5
                if (step == lastGeckoProgressStep && progressPercent in 1..99) return
                lastGeckoProgressStep = step
            } else {
                lastGeckoProgressStep = -1
            }
            listView?.adapter?.update(true)
            if (state == GeckoModuleManager.STATE_READY) {
                BulletinFactory.of(this@RustEnginePreferencesEntry)
                    .createSuccessBulletin(getString(R.string.RG_GeckoModule_Ready))
                    .show()
            } else if (!errorMessage.isNullOrEmpty()) {
                BulletinFactory.of(this@RustEnginePreferencesEntry)
                    .createErrorBulletin(errorMessage)
                    .show()
            }
        }
    }

    override fun onFragmentCreate(): Boolean {
        GeckoModuleManager.addListener(geckoDownloadListener)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        GeckoModuleManager.removeListener(geckoDownloadListener)
        super.onFragmentDestroy()
    }

    override fun getTitle(): CharSequence = getString(R.string.RG_Engine_Title)

    override fun getKey(): String = "rg_engine"

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val vaultText = getVaultSummaryText(UserConfig.selectedAccount)

        items.add(UItem.asHeader(getString(R.string.RG_Engine_Exclusive)))
        items.add(
            SettingsHelper.asSwitchCG(highRefreshRow, getString(R.string.RG_HighRefreshUnlock))
                .setChecked(CherrygramCoreConfig.highRefreshRateUnlock)
                .slug("highRefresh")
        )
        items.add(
            UItem.asButton(voiceStudioRow, getString(R.string.RG_VoiceStudio), getVoiceProfileName())
                .slug("voiceStudio")
        )
        items.add(
            SettingsHelper.asSwitchCG(urlShieldRow, getString(R.string.RG_UrlShield_Title))
                .setChecked(CherrygramCoreConfig.urlSafetyGuard)
                .slug("urlShield")
        )
        items.add(UItem.asButton(pingDcRow, R.drawable.msg_channel, getString(R.string.RG_Engine_PingDC), dcPingSummary)
            .slug("pingDc"))
        items.add(UItem.asButton(deletedVaultRow, R.drawable.msg_archive, getString(R.string.RG_Vault_Title), vaultText)
            .slug("openVault"))
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.RG_RustOptimizations)))
        items.add(
            SettingsHelper.asSwitchCG(rustPerfBoostRow, getString(R.string.RG_RustPerfBoost))
                .setChecked(CherrygramCoreConfig.rustPerformanceBoost)
                .slug("rustPerfBoost")
        )
        items.add(
            SettingsHelper.asSwitchCG(scrollThrottleBgRow, getString(R.string.RG_ScrollThrottleBg))
                .setChecked(CherrygramCoreConfig.scrollThrottleBackground)
                .slug("scrollThrottleBg")
        )
        items.add(
            SettingsHelper.asSwitchCG(ftsIndexingRow, getString(R.string.RG_FtsIndexing))
                .setChecked(CherrygramCoreConfig.ftsSearchIndexing)
                .slug("ftsIndexing")
        )
        items.add(
            SettingsHelper.asSwitchCG(rustCryptoAccelRow, getString(R.string.RG_RustCryptoAccel))
                .setChecked(CherrygramCoreConfig.rustCryptoAccel)
                .slug("rustCryptoAccel")
        )
        items.add(
            UItem.asButton(rustFlushCacheRow, R.drawable.msg2_data, getString(R.string.RG_RustFlushCache), getRustStatsSummary())
                .slug("rustFlushCache")
        )
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.RG_MiniAppEngine)))
        items.add(UItem.asButton(miniAppEngineRow, getString(R.string.RG_MiniAppEngine), getMiniAppEngineName())
            .slug("miniAppEngine"))
        items.add(UItem.asButton(geckoModuleRow, getString(R.string.RG_GeckoModule_Title), getGeckoModuleStatus())
            .slug("geckoModule"))
        items.add(UItem.asShadow(null))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            highRefreshRow -> {
                CherrygramCoreConfig.highRefreshRateUnlock = !CherrygramCoreConfig.highRefreshRateUnlock
                SettingsHelper.updateCheckState(view, CherrygramCoreConfig.highRefreshRateUnlock)
                val ctx = context
                if (ctx != null) {
                    AndroidUtilities.checkDisplaySize(ctx, ctx.resources.configuration)
                }
                showRestartBulletin()
            }
            voiceStudioRow -> {
                val ctx = context ?: return
                val opts = arrayListOf(
                    getString(R.string.AutoDownloadOff),
                    getString(R.string.RG_VoiceStudio_Studio),
                    getString(R.string.RG_VoiceStudio_Gate),
                    getString(R.string.RG_VoiceStudio_Podcast)
                )
                PopupHelper.show(opts, getString(R.string.RG_VoiceStudio), CherrygramCoreConfig.voiceEnhanceProfile, ctx) { idx ->
                    CherrygramCoreConfig.voiceEnhanceProfile = idx
                    SettingsHelper.updateButtonValue(view, getVoiceProfileName())
                }
            }
            urlShieldRow -> {
                CherrygramCoreConfig.urlSafetyGuard = !CherrygramCoreConfig.urlSafetyGuard
                SettingsHelper.updateCheckState(view, CherrygramCoreConfig.urlSafetyGuard)
            }
            miniAppEngineRow -> {
                val ctx = context ?: return
                val opts = arrayListOf(
                    getString(R.string.RG_MiniAppEngine_Gecko),
                    getString(R.string.RG_MiniAppEngine_WebView)
                )
                PopupHelper.show(opts, getString(R.string.RG_MiniAppEngine), CherrygramCoreConfig.miniAppEngineMode, ctx) { idx ->
                    CherrygramCoreConfig.miniAppEngineMode = idx
                    SettingsHelper.updateButtonValue(view, getMiniAppEngineName())
                    if (idx == CherrygramCoreConfig.MINIAPP_ENGINE_GECKOVIEW &&
                        GeckoModuleManager.getState(ctx) == GeckoModuleManager.STATE_NOT_INSTALLED
                    ) {
                        openGeckoDownloadSheet(autoStart = true)
                    }
                }
            }
            geckoModuleRow -> handleGeckoModuleClick()
            pingDcRow -> runDcLatencyProbe(view)
            deletedVaultRow -> showVaultViewer(this)
            rustPerfBoostRow -> {
                val next = !CherrygramCoreConfig.rustPerformanceBoost
                CherrygramCoreConfig.rustPerformanceBoost = next
                SettingsHelper.updateCheckState(view, next)
            }
            scrollThrottleBgRow -> {
                val next = !CherrygramCoreConfig.scrollThrottleBackground
                CherrygramCoreConfig.scrollThrottleBackground = next
                SettingsHelper.updateCheckState(view, next)
                if (!next) {
                    RustEventDispatcher.setScrolling(false)
                }
            }
            ftsIndexingRow -> {
                val next = !CherrygramCoreConfig.ftsSearchIndexing
                CherrygramCoreConfig.ftsSearchIndexing = next
                SettingsHelper.updateCheckState(view, next)
            }
            rustCryptoAccelRow -> {
                val next = !CherrygramCoreConfig.rustCryptoAccel
                CherrygramCoreConfig.rustCryptoAccel = next
                SettingsHelper.updateCheckState(view, next)
            }
            rustFlushCacheRow -> {
                RustEventDispatcher.flushStorage(UserConfig.selectedAccount)
                SettingsHelper.updateButtonValue(view, getRustStatsSummary())
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_RustCacheFlushed)).show()
            }
        }
    }

    private fun getRustStatsSummary(): String {
        val stats = RustEventDispatcher.getCachedStats(UserConfig.selectedAccount) ?: return "OK"
        return "${stats.cachedDialogs}d / L1:${stats.l1Hits}"
    }

    private fun handleGeckoModuleClick() {
        val act = parentActivity ?: return
        val state = GeckoModuleManager.getState(act)
        if (state == GeckoModuleManager.STATE_UNSUPPORTED) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_GeckoModule_Unsupported)).show()
            return
        }
        openGeckoDownloadSheet(autoStart = (state == GeckoModuleManager.STATE_NOT_INSTALLED))
    }

    private fun openGeckoDownloadSheet(autoStart: Boolean) {
        val act = parentActivity ?: return
        showDialog(
            ModuleDownloadSheet(
                act,
                resourceProvider,
                ModuleDownloadSheet.ModuleKind.GECKOVIEW,
                autoStartDownload = autoStart
            )
        )
    }

    private fun getMiniAppEngineName(): String {
        return when (CherrygramCoreConfig.miniAppEngineMode) {
            CherrygramCoreConfig.MINIAPP_ENGINE_GECKOVIEW -> getString(R.string.RG_MiniAppEngine_Gecko)
            else -> getString(R.string.RG_MiniAppEngine_WebView)
        }
    }

    private fun getGeckoModuleStatus(): String {
        val ctx = context ?: ApplicationLoader.applicationContext
        return when (GeckoModuleManager.getState(ctx)) {
            GeckoModuleManager.STATE_DOWNLOADING -> {
                val total = GeckoModuleManager.getTotalBytes()
                val done = GeckoModuleManager.getDownloadedBytes()
                if (total > 0L) {
                    formatString(R.string.RG_Engine_ModuleDownloadProgress, GeckoModuleManager.getDownloadProgress(), done / (1024.0 * 1024.0), total / (1024.0 * 1024.0))
                } else {
                    getString(R.string.Connecting)
                }
            }
            GeckoModuleManager.STATE_EXTRACTING -> getString(R.string.RG_GeckoModule_Extracting)
            GeckoModuleManager.STATE_READY -> formatString(R.string.RG_GeckoModule_Installed, GeckoModuleManager.getInstalledSizeMb(ctx).toInt())
            GeckoModuleManager.STATE_UNSUPPORTED -> getString(R.string.RG_GeckoModule_Unsupported)
            else -> getString(R.string.RG_GeckoModule_NotInstalled)
        }
    }

    private fun runDcLatencyProbe(view: View) {
        SettingsHelper.updateButtonValue(view, getString(R.string.RG_Engine_PingProgress))
        Utilities.globalQueue.postRunnable {
            val dcs = listOf(
                "149.154.175.53:443",
                "149.154.167.51:443",
                "149.154.175.100:443",
                "149.154.167.91:443",
                "91.108.56.130:443"
            )
            val res = RustEventDispatcher.probeDcLatencies(dcs, 1500)
            val lines = res.mapIndexed { idx, r ->
                val dcNum = idx + 1
                val latency = if (r.reachable) {
                    formatString(R.string.RG_Engine_LatencyValue, r.latencyMs.toString())
                } else getString(R.string.RG_Engine_PingTimeout)
                formatString(R.string.RG_Engine_ServerLatency, dcNum, latency)
            }
            val best = res.filter { it.reachable }.minByOrNull { it.latencyMs }
            val summary = if (best != null) {
                formatString(R.string.RG_Engine_LatencyValue, best.latencyMs.toString())
            } else getString(R.string.RG_Engine_NoConnection)
            AndroidUtilities.runOnUIThread {
                dcPingSummary = summary
                SettingsHelper.updateButtonValue(view, summary)
                val act = parentActivity ?: return@runOnUIThread
                AlertDialog.Builder(act)
                    .setTitle(getString(R.string.RG_Engine_PingDC))
                    .setMessage(lines.joinToString("\n"))
                    .setPositiveButton(getString(R.string.OK), null)
                    .show()
            }
        }
    }

    private fun getVoiceProfileName(): String {
        return when (CherrygramCoreConfig.voiceEnhanceProfile) {
            1 -> getString(R.string.RG_VoiceStudio_Studio)
            2 -> getString(R.string.RG_VoiceStudio_Gate)
            3 -> getString(R.string.RG_VoiceStudio_Podcast)
            else -> getString(R.string.AutoDownloadOff)
        }
    }

    companion object {
        @JvmStatic
        fun getVaultTotalCount(account: Int): Int {
            val vault = RustEventDispatcher.getVaultStats(account) ?: return 0
            return (vault.deletedCount + vault.editsCount).coerceAtMost(Int.MAX_VALUE.toULong()).toInt()
        }

        @JvmStatic
        fun getVaultSummaryText(account: Int): String {
            val vault = RustEventDispatcher.getVaultStats(account) ?: return "0"
            return formatString(R.string.RG_Engine_VaultValue, vault.deletedCount.toString(), vault.editsCount.toString())
        }

        @JvmStatic
        fun showVaultViewer(fragment: BaseFragment) {
            val act = fragment.parentActivity ?: return
            val deleted = RustEventDispatcher.getDeletedMessages(UserConfig.selectedAccount, 0L, 40)
            val body = if (deleted.isEmpty()) {
                getString(R.string.RG_Vault_Empty)
            } else {
                deleted.joinToString("\n\n") { m ->
                    val txt = if (m.text.isNotEmpty()) m.text else "[${m.mediaKind}]"
                    "#${m.msgId} (chat ${m.dialogId}): $txt"
                }
            }
            AlertDialog.Builder(act)
                .setTitle(getString(R.string.RG_Vault_Title))
                .setMessage(body)
                .setPositiveButton(getString(R.string.OK), null)
                .show()
        }
    }
}
