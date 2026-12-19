package me.s0nd3r.rustgram.design

import org.telegram.ui.ActionBar.Theme.*
import android.util.SparseIntArray
import kotlin.math.pow

private fun luminance(c: Int): Double {
    fun linear(x: Int): Double {
        val n = (x and 255) / 255.0
        return if (n <= .04045) n / 12.92 else ((n + .055) / 1.055).pow(2.4)
    }
    return .05 + .2126 * linear(c ushr 16) + .7152 * linear(c ushr 8) + .0722 * linear(c)
}

fun ratio(a: Int, b: Int) = maxOf(luminance(a), luminance(b)) / minOf(luminance(a), luminance(b))

fun main() {
    val minima = mutableMapOf<String, Pair<Double, String>>()
    for (style in 1..3) for (p in StylePalettes.forStyle(style)) for (d in listOf(false, true)) {
        val r = p.colors(d)
        val t = SparseIntArray()
        t[key_chat_outReplyLine] = if (ratio(r.primary, r.outgoing) >= 4.5) r.primary else r.onOutgoing
        applyNativePalette(t, r, d, style)
        fun verify(name: String, a: Int, b: Int) {
            val v = ratio(a, b)
            if (v < (minima[name]?.first ?: 22.0)) minima[name] = v to "${p.id}/$d"
        }
        fun pair(name: String, a: Int, b: Int) = verify(name, t.getValue(a), t.getValue(b))
        pair("in time", key_chat_inTimeText, key_chat_inBubble)
        pair("out time", key_chat_outTimeText, key_chat_outBubble)
        pair("out selected", key_chat_messageTextOut, key_chat_outBubbleSelected)
        pair("in selected", key_chat_messageTextIn, key_chat_inBubbleSelected)
        pair("button out", key_chat_msgIvButtonPrimaryOutText, key_chat_msgIvButtonPrimaryOut)
        pair("out primary pressed", key_chat_msgIvButtonPrimaryOutText, key_chat_msgIvButtonPrimaryOutPressed)
        pair("in primary pressed", key_chat_msgIvButtonPrimaryInText, key_chat_msgIvButtonPrimaryInPressed)
        pair("in default pressed", key_chat_msgIvButtonDefaultInText, key_chat_msgIvButtonDefaultInPressed)
        pair("in success pressed", key_chat_msgIvButtonSuccessInText, key_chat_msgIvButtonSuccessInPressed)
        pair("in danger pressed", key_chat_msgIvButtonDangerInText, key_chat_msgIvButtonDangerInPressed)
        pair("inline", key_chat_msgIvButtonDefaultInlineInText, key_chat_msgIvButtonDefaultInlineIn)
        pair("inline pressed", key_chat_msgIvButtonDefaultInlineInText, key_chat_msgIvButtonDefaultInlineInPressed)
        pair("reaction out", key_chat_outReactionButtonTextSelected, key_chat_outReactionButtonBackground)
        pair("reaction in", key_chat_inReactionButtonTextSelected, key_chat_inReactionButtonBackground)
        pair("badge", key_chats_unreadCounterText, key_chats_unreadCounter)
        pair("badge muted", key_chats_unreadCounterText, key_chats_unreadCounterMuted)
        pair("compact reaction", key_chat_compact_reactionTextSelected, key_chat_compact_reactionBackgroundSelected)
        pair("neutral", key_buttonNeutralText, key_buttonNeutral)
        pair("out neutral", key_chat_msgIvButtonDefaultOutText, key_chat_msgIvButtonDefaultOut)
        pair("out neutral pressed", key_chat_msgIvButtonDefaultOutText, key_chat_msgIvButtonDefaultOutPressed)
        verify("panel hint", r.onSurfaceVariant, r.surfaceVariant)
    }
    for ((name, v) in minima) println("$name $v")
    check(minima.values.all { it.first >= 4.5 })
}
