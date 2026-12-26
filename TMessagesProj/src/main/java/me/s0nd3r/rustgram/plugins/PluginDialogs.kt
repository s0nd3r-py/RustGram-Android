package me.s0nd3r.rustgram.plugins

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
