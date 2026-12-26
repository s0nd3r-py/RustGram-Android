package me.s0nd3r.rustgram.plugins

import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme

internal object IconPackSheet {
    fun link(fragment: BaseFragment, url: String?, installed: Runnable? = null) {
        PluginImport.link(fragment, url, IconPackZip.MAX_BYTES) { preview(fragment, it, installed) }
    }

    fun preview(fragment: BaseFragment, bytes: ByteArray, installed: Runnable? = null) {
        IconPacks.preview(bytes) show@{ pack ->
            val context = fragment.parentActivity ?: return@show
            if (fragment.isFinished || fragment.isPaused()) return@show
            if (pack == null) {
                PluginDialogs.error(fragment, R.string.RGIconPackError)
                return@show
            }
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            }
            val tint = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, fragment.resourceProvider)
            for (bitmap in pack.sample) {
                row.addView(ImageView(context).apply {
                    setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bitmap)
                    setColorFilter(tint)
                }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
            }
            val subtitle = listOf(getString(R.string.RGPluginPacks), pack.info.author, pack.info.version)
                .filter { it.isNotBlank() }.joinToString(" · ")
            fragment.showDialog(AlertDialog.Builder(context, fragment.resourceProvider)
                .setTitle(pack.info.name).setMessage(subtitle).setView(row)
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(if (pack.replacing) R.string.Replace else R.string.Apply)) { _, _ ->
                    IconPacks.install(pack) { ok ->
                        if (!fragment.isFinished && fragment.parentActivity != null) {
                            if (ok == true) installed?.run() else PluginDialogs.error(fragment, R.string.RGIconPackError)
                        }
                    }
                }.create())
        }
    }
}
