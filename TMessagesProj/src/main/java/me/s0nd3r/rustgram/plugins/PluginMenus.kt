package me.s0nd3r.rustgram.plugins

import android.content.Context
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBarMenuItem
import org.telegram.ui.ActionBar.ActionBarMenuSubItem
import org.telegram.ui.ActionBar.ActionBarPopupWindow.ActionBarPopupWindowLayout
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.ItemOptions

/** Menu preparation only reads the published snapshot. All Python calls happen after selection. */
object PluginMenus {
    private class Row(context: Context, provider: Theme.ResourcesProvider?) :
        ActionBarMenuSubItem(context, false, false, provider)

    private fun icon(name: String) = when (name) {
        "msg_add" -> R.drawable.msg_add
        "msg_archive" -> R.drawable.msg_archive
        "msg_bot" -> R.drawable.msg_bot
        "msg_calendar" -> R.drawable.msg_calendar
        "msg_copy" -> R.drawable.msg_copy
        "msg_delete" -> R.drawable.msg_delete
        "msg_download" -> R.drawable.msg_download
        "msg_edit" -> R.drawable.msg_edit
        "msg_forward" -> R.drawable.msg_forward
        "msg_info" -> R.drawable.msg_info
        "msg_link" -> R.drawable.msg_link
        "msg_pin" -> R.drawable.msg_pin
        "msg_retry" -> R.drawable.msg_retry
        "msg_search" -> R.drawable.msg_search
        "msg_send" -> R.drawable.msg_send
        "msg_share" -> R.drawable.msg_share
        "msg_theme" -> R.drawable.msg_theme
        "msg_translate" -> R.drawable.msg_translate
        else -> R.drawable.msg_settings
    }

    private fun label(raw: String) = raw.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.trim().take(64)

    private fun add(context: Context, provider: Theme.ResourcesProvider?, entries: List<PluginHost.Menu>,
                    account: Int, peer: Long, message: Int, close: Runnable, attach: (Row) -> Unit) {
        var count = 0
        for (entry in entries) {
            if (!MenuCondition.accepts(entry.condition, account, peer, message)) continue
            val title = label(entry.text)
            if (title.isBlank()) continue
            val row = Row(context, provider)
            row.setTextAndIcon(title, icon(entry.icon))
            val subtitle = label(entry.subtext)
            row.setSubtext(if (subtitle.isEmpty()) entry.pluginId else "${entry.pluginId} · $subtitle")
            fun select(long: Boolean) {
                close.run()
                PluginHost.invokeMenu(entry, account, peer, message, long)
            }
            row.setOnClickListener { select(false) }
            if (entry.longClick) row.setOnLongClickListener { select(true); true }
            attach(row)
            if (++count == 6) break
        }
    }

    @JvmStatic fun action(item: ActionBarMenuItem, type: String, account: Int, peer: Long,
                          provider: Theme.ResourcesProvider?) {
        val popup = item.popupLayout ?: return
        val container = popup.linearLayout ?: return
        // Header menus are reused on subsequent openings, even after disabling a plugin.
        for (i in container.childCount - 1 downTo 0) {
            if (container.getChildAt(i) is Row) container.removeViewAt(i)
        }
        if (peer == 0L) return
        add(item.context, provider, PluginHost.menus(type), account, peer, 0, Runnable { item.closeSubMenu() }) {
            popup.addView(it)
        }
    }

    @JvmStatic fun message(popup: ActionBarPopupWindowLayout, account: Int, peer: Long, id: Int,
                           provider: Theme.ResourcesProvider?, close: Runnable) {
        if (peer == 0L || id <= 0) return
        add(popup.context, provider, PluginHost.menus("message_context_menu"), account, peer, id, close) {
            popup.addView(it)
        }
    }

    @JvmStatic fun main(options: ItemOptions, context: Context, account: Int, provider: Theme.ResourcesProvider?) {
        val entries = PluginHost.menus("main_menu") + PluginHost.menus("drawer_menu")
        if (entries.isEmpty()) return
        val sorted = entries.sortedByDescending { it.priority }.distinctBy { it.pluginId to it.id }
        add(context, provider, sorted, account, 0L, 0, Runnable { options.dismiss() }) { options.addView(it) }
    }
}
