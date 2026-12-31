package me.s0nd3r.rustgram.plugins

import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginInfo
import me.s0nd3r.rustgram.core.RustPluginInstallSheet
import org.telegram.messenger.LocaleController.formatString
import android.text.InputFilter
import android.text.InputType
import android.widget.FrameLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

internal object PluginDialogs {
    fun error(fragment: BaseFragment, message: Int = R.string.ErrorOccurred) {
        if (fragment.parentActivity != null && !fragment.isFinished) {
            BulletinFactory.of(fragment).createErrorBulletin(getString(message)).show()
        }
    }

    fun confirmToggle(fragment: BaseFragment, info: RustPluginInfo, confirmed: (String?) -> Unit) {
        if (RustPluginController.isBuiltIn(info.id)) {
            confirmed(null)
            return
        }
        val installed = PluginHost.installed(info.id) ?: return error(fragment)
        if (info.enabled) {
            confirmed(installed.digest)
            return
        }
        val activity = fragment.parentActivity ?: return
        val rp = fragment.resourceProvider
        val risk = installed.meta.optString("risk", "low")
        val risky = risk == "high" || risk == "incompatible"
        val summary = RustPluginInstallSheet.formatMetadataSummary(installed.meta)
        val dialog = AlertDialog.Builder(activity, rp)
            .setTitle(getString(R.string.RGPluginEnable))
            .setMessage(formatString(R.string.RGPluginEnableConfirm, info.name.take(80), summary))
            .setNegativeButton(getString(R.string.Cancel), null)
            .setPositiveButton(getString(if (risky) R.string.RGPluginEnableAnyway else R.string.RGPluginEnable)) { _, _ ->
                if (!fragment.isFinished) confirmed(installed.digest)
            }.create()
        fragment.showDialog(dialog)
        if (risky) {
            (dialog.getButton(AlertDialog.BUTTON_POSITIVE) as? android.widget.TextView)
                ?.setTextColor(Theme.getColor(Theme.key_text_RedBold, rp))
        }
    }

    fun input(fragment: BaseFragment, title: String, initial: String = "", hint: String = "",
              limit: Int = 4096, multi: Boolean = false, url: Boolean = false,
              button: Int = R.string.Save, onValue: (String) -> Unit) {
        val activity = fragment.parentActivity ?: return
        val rp = fragment.resourceProvider
        val field = EditTextBoldCursor(activity).apply {
            filters = arrayOf(InputFilter.LengthFilter(limit))
            setSingleLine(!multi)
            inputType = InputType.TYPE_CLASS_TEXT or when {
                multi -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                url -> InputType.TYPE_TEXT_VARIATION_URI
                else -> InputType.TYPE_TEXT_VARIATION_NORMAL
            }
            if (multi) { minLines = 3; maxLines = 8 }
            setHint(hint)
            setText(initial)
            setSelection(length())
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            setHintTextColor(Theme.getColor(Theme.key_dialogTextGray2, rp))
            setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            background = Theme.createEditTextDrawable(activity, true)
        }
        val box = FrameLayout(activity).apply {
            setPadding(dp(22f), dp(6f), dp(22f), 0)
            addView(field, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))
        }
        val dialog = AlertDialog.Builder(activity, rp).setTitle(title).setView(box)
            .setPositiveButton(getString(button)) { _, _ -> onValue(field.text?.toString().orEmpty()) }
            .setNegativeButton(getString(R.string.Cancel), null).create()
        dialog.setOnShowListener { field.requestFocus(); AndroidUtilities.showKeyboard(field) }
        fragment.showDialog(dialog)
    }
}
