package me.s0nd3r.rustgram.cosmetics

import android.text.InputFilter
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.RadioCell
import org.telegram.ui.Components.EditTextBoldCursor

/** Account-bound, user-initiated publishing and receipt verification. */
internal class CosmeticsVerification(private val fragment: BaseFragment, private val refresh: (() -> Unit)?) {
    private val account = fragment.currentAccount
    private val uid = fragment.userConfig.clientUserId
    private val provider = fragment.resourceProvider
    private fun current() = uid > 0 && RustCosmeticsManager.isEnabled() && UserConfig.selectedAccount == account &&
        fragment.currentAccount == account && fragment.userConfig.clientUserId == uid &&
        !fragment.isFinished && !fragment.isPaused() && fragment.parentActivity != null

    private fun spinner(login: CosmeticsSession.Login? = null): AlertDialog? {
        val context = fragment.parentActivity ?: return null
        val dialog = AlertDialog(context, AlertDialog.ALERT_TYPE_SPINNER, provider)
        val shown = fragment.showDialog(dialog) {
            if (login != null) CosmeticsSession.cancelSignIn(account, login)
        }
        return if (shown != null) dialog else null
    }

    private fun complete(dialog: AlertDialog): Boolean {
        // Never open another sheet over a screen the user has already left.
        if (!dialog.isShowing) return false
        dialog.dismiss()
        return current()
    }

    private fun notice(message: Int) {
        val context = fragment.parentActivity ?: return
        fragment.showDialog(AlertDialog.Builder(context, provider)
            .setTitle(getString(R.string.RG_CosmeticsProfile))
            .setMessage(getString(message)).setPositiveButton(getString(R.string.OK), null).create())
    }

    private fun error(status: Int, reason: String = "") {
        notice(when (status) {
            400 -> if (reason == "invalid_tx_ref") R.string.RG_CosmeticsInvalidReceipt else R.string.RG_CosmeticsUnavailable
            401 -> R.string.RG_CosmeticsSignInFailed
            402 -> if (reason == "payment_not_found_yet") R.string.RG_CosmeticsNotFound else R.string.RG_CosmeticsBelow
            409 -> R.string.RG_CosmeticsUsed
            429 -> R.string.RG_CosmeticsWait
            else -> R.string.RG_CosmeticsUnavailable
        })
    }

    private fun authenticate(ready: () -> Unit) {
        if (!current()) return
        if (CosmeticsSession.active(account)) return ready()
        val progress = spinner() ?: return
        CosmeticsSession.prepare(account) { login ->
            if (!complete(progress)) return@prepare
            if (login == null) return@prepare error(503)
            val context = fragment.parentActivity ?: return@prepare
            fragment.showDialog(AlertDialog.Builder(context, provider)
                .setTitle(getString(R.string.RG_CosmeticsSignIn))
                .setMessage(formatString(R.string.RG_CosmeticsConsent, login.username, CosmeticsApi.origin))
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(R.string.Continue)) { _, _ ->
                    if (!current()) return@setPositiveButton
                    val auth = spinner(login) ?: return@setPositiveButton
                    CosmeticsSession.signIn(account, login) { ok ->
                        if (!complete(auth)) return@signIn
                        refresh?.invoke()
                        if (ok) ready() else error(401)
                    }
                }.create())
        }
    }

    fun sync() {
        if (!current()) return
        val context = fragment.parentActivity ?: return
        val selection = RustCosmeticsManager.getSelfCosmetics(account)
        fragment.showDialog(AlertDialog.Builder(context, provider)
            .setTitle(getString(R.string.RG_CosmeticsPublish))
            .setMessage(getString(R.string.RG_CosmeticsPublishConfirm))
            .setNegativeButton(getString(R.string.Cancel), null)
            .setPositiveButton(getString(R.string.RG_CosmeticsPublish)) { _, _ ->
                authenticate {
                    if (selection != RustCosmeticsManager.getSelfCosmetics(account)) {
                        sync()
                        return@authenticate
                    }
                    val progress = spinner() ?: return@authenticate
                    RustCosmeticsManager.publish(account, selection) { status ->
                        if (!complete(progress)) return@publish
                        refresh?.invoke()
                        when (status) {
                            200 -> notice(R.string.RG_CosmeticsPublished)
                            400 -> RustCosmeticsManager.refreshCatalog { ready ->
                                if (!current()) return@refreshCatalog
                                refresh?.invoke()
                                if (ready) notice(R.string.RG_CosmeticsCatalogChanged) else error(503)
                            }
                            403 -> chooseMethod()
                            else -> error(status)
                        }
                    }
                }
            }.create())
    }

    fun support() {
        authenticate {
            val progress = spinner() ?: return@authenticate
            CosmeticsSession.request(account, "GET", "/v1/session", null) { response ->
                if (!complete(progress)) return@request
                refresh?.invoke()
                when {
                    !response.ok -> error(response.code)
                    !CosmeticsSession.pro(account) -> chooseMethod()
                    RustCosmeticsManager.hasDraft(account) -> sync()
                    else -> notice(R.string.RG_CosmeticsVerified)
                }
            }
        }
    }

    private fun chooseMethod() {
        val pending = spinner() ?: return
        RustCosmeticsManager.refreshCatalog { ready ->
            if (!complete(pending)) return@refreshCatalog
            if (!ready) return@refreshCatalog error(503)
            refresh?.invoke()
            showMethods(RustCosmeticsManager.currentCatalog.pricing)
        }
    }

    private fun showMethods(prices: PricingConfig) {
        val context = fragment.parentActivity ?: return
        val methods = linkedMapOf(
            "reaction" to formatString(R.string.RG_CosmeticsReaction, prices.reactionStarsMin),
            "gift" to formatString(R.string.RG_CosmeticsGift, prices.giftStarsMin),
            "nft" to formatString(R.string.RG_CosmeticsNft, prices.nftFloorStarsMin)
        )
        var method = "reaction"
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val cells = mutableMapOf<String, RadioCell>()
        methods.forEach { (id, label) ->
            val radio = RadioCell(context, true, 22, provider).apply {
                setText(label, id == method, id != "nft")
                background = Theme.getSelectorDrawable(false)
                setOnClickListener {
                    method = id
                    cells.forEach { (key, cell) -> cell.setChecked(key == method, true) }
                }
            }
            cells[id] = radio
            body.addView(radio, MATCH_PARENT, WRAP_CONTENT)
        }
        val reference = EditTextBoldCursor(context).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHintText(getString(R.string.RG_CosmeticsReceipt))
            setHintColor(Theme.getColor(Theme.key_dialogTextGray2, provider))
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, provider))
            background = Theme.createEditTextDrawable(context, true)
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(129))
        }
        body.addView(reference, LinearLayout.LayoutParams(MATCH_PARENT, dp(52f)).apply {
            setMargins(dp(22f), 0, dp(22f), 0)
        })
        val dialog = AlertDialog.Builder(context, provider)
            .setTitle(getString(R.string.RG_CosmeticsSupport))
            .setMessage(formatString(R.string.RG_CosmeticsThreshold, prices.minUahEquivalent))
            .setView(body)
            .setNegativeButton(getString(R.string.Cancel)) { d, _ -> d.dismiss() }
            .setPositiveButton(getString(R.string.RG_CosmeticsVerify)) { d, _ ->
                val ref = reference.text?.toString().orEmpty().trim()
                if (ref.isNotEmpty()) {
                    val reaction = method == "reaction"
                    val valid = if (reaction) {
                        !ref.startsWith("gift:") && ref.matches(Regex("[A-Za-z0-9:._-]{4,128}"))
                    } else {
                        ref.matches(Regex("gift:[1-9][0-9]{0,15}:[1-9][0-9]{0,9}")) &&
                            ref.substringAfterLast(':').toIntOrNull() != null
                    }
                    if (!valid) {
                        reference.error = getString(if (reaction) R.string.RG_CosmeticsInvalidReceipt else R.string.RG_CosmeticsGiftReceipt)
                        return@setPositiveButton
                    }
                }
                d.dismiss()
                if (!current()) return@setPositiveButton
                val progress = spinner() ?: return@setPositiveButton
                RustCosmeticsManager.verifySupport(account, method, ref) { code, reason ->
                    if (!complete(progress)) return@verifySupport
                    refresh?.invoke()
                    when {
                        code != 200 -> error(code, reason)
                        RustCosmeticsManager.hasDraft(account) -> sync()
                        else -> notice(R.string.RG_CosmeticsVerified)
                    }
                }
            }.create()
        dialog.setDismissDialogByButtons(false)
        fragment.showDialog(dialog)
    }
}
