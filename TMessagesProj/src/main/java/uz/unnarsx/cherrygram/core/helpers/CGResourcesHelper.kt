/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 */

package uz.unnarsx.cherrygram.core.helpers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import android.text.Spannable
import android.text.SpannableString
import android.text.style.URLSpan
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.BuildConfig
import org.telegram.messenger.BuildVars
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.Components.URLSpanNoUnderline
import org.telegram.ui.LauncherIconController
import uz.unnarsx.cherrygram.core.CherrygramLogger
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig
import uz.unnarsx.cherrygram.misc.Constants
import java.util.Calendar
import java.util.Date
import java.util.Locale

object CGResourcesHelper {

    private var notificationLauncherKey: String? = null
    private var notificationLauncherBitmap: android.graphics.Bitmap? = null
    private var notificationSmallForeground = 0
    private var notificationSmallSize = 0
    private var notificationSmallIcon: IconCompat? = null
    private var notificationCustomStamp = -1L
    private var notificationCustomSmallIcon: IconCompat? = null

    @JvmStatic
    @Synchronized
    fun invalidateNotificationIcons() {
        notificationLauncherKey = null
        notificationLauncherBitmap = null
        notificationSmallForeground = 0
        notificationSmallSize = 0
        notificationSmallIcon = null
        notificationCustomStamp = -1L
        notificationCustomSmallIcon = null
    }

    @JvmStatic
    @Synchronized
    fun getNotificationSmallIcon(): IconCompat {
        val context = ApplicationLoader.applicationContext
        if (CherrygramCoreConfig.oldNotificationIcon) {
            return IconCompat.createWithResource(context, R.drawable.notification)
        }
        if (me.s0nd3r.rustgram.core.RustCustomIconManager.isCustomIconActive()) {
            val size = AndroidUtilities.dp(24f)
            val stamp = me.s0nd3r.rustgram.core.RustCustomIconManager.iconStamp()
            if (stamp > 0 && stamp == notificationCustomStamp && notificationSmallSize == size) {
                notificationCustomSmallIcon?.let { return it }
            }
            val customBmp = me.s0nd3r.rustgram.core.RustCustomIconManager.loadBitmap(128)
            if (customBmp != null && !customBmp.isRecycled) {
                val contentSize = AndroidUtilities.dp(20f).toFloat()
                val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                paint.colorFilter = android.graphics.PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                val pad = (size - contentSize) / 2f
                Canvas(out).drawBitmap(
                    customBmp,
                    null,
                    android.graphics.RectF(pad, pad, pad + contentSize, pad + contentSize),
                    paint
                )
                return IconCompat.createWithBitmap(out).also {
                    notificationCustomStamp = stamp
                    notificationSmallSize = size
                    notificationCustomSmallIcon = it
                }
            }
        }
        return getNotificationSmallIcon(LauncherIconController.getCurrentIcon())
    }

    /** Android also uses this monochrome small icon to badge conversation avatars. */
    @JvmStatic
    @VisibleForTesting
    @Synchronized
    fun getNotificationSmallIcon(icon: LauncherIconController.LauncherIcon): IconCompat {
        val context = ApplicationLoader.applicationContext
        if (CherrygramCoreConfig.oldNotificationIcon) {
            return IconCompat.createWithResource(context, R.drawable.notification)
        }
        val size = AndroidUtilities.dp(24f)
        notificationSmallIcon?.let {
            if (notificationSmallForeground == icon.foreground && notificationSmallSize == size) return it
        }

        // Render only the foreground: the launcher's opaque background would become a solid
        // square after SystemUI applies its required status-bar/notification icon tint.
        val foreground = requireNotNull(ContextCompat.getDrawable(context, icon.foreground)).mutate()
        val source = Bitmap.createBitmap(size * 3, size * 3, Bitmap.Config.ARGB_8888)
        foreground.setBounds(0, 0, source.width, source.height)
        foreground.draw(Canvas(source))
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val bounds = Rect(source.width, source.height, 0, 0)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val alpha = Color.alpha(pixels[y * source.width + x])
                if (alpha != 0) {
                    bounds.left = minOf(bounds.left, x)
                    bounds.top = minOf(bounds.top, y)
                    bounds.right = maxOf(bounds.right, x + 1)
                    bounds.bottom = maxOf(bounds.bottom, y + 1)
                }
            }
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        if (!bounds.isEmpty) {
            // Remove adaptive-icon safe-zone padding, then fit the silhouette inside 20dp.
            val contentSize = AndroidUtilities.dp(20f).toFloat()
            val scale = contentSize / maxOf(bounds.width(), bounds.height())
            val width = bounds.width() * scale
            val height = bounds.height() * scale
            val target = android.graphics.RectF((size - width) / 2, (size - height) / 2,
                (size + width) / 2, (size + height) / 2)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            paint.colorFilter = android.graphics.PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            Canvas(bitmap).drawBitmap(source, bounds, target, paint)
        }
        source.recycle()
        return IconCompat.createWithBitmap(bitmap).also {
            notificationSmallForeground = icon.foreground
            notificationSmallSize = size
            notificationSmallIcon = it
        }
    }

    @JvmStatic
    @Synchronized
    fun getNotificationLauncherBitmap(): android.graphics.Bitmap {
        if (me.s0nd3r.rustgram.core.RustCustomIconManager.isCustomIconActive()) {
            val customBmp = me.s0nd3r.rustgram.core.RustCustomIconManager.loadBitmap(192)
            if (customBmp != null && !customBmp.isRecycled) {
                return customBmp
            }
        }
        val icon = LauncherIconController.getCurrentIcon()
        notificationLauncherBitmap?.let { if (notificationLauncherKey == icon.key) return it }
        val size = org.telegram.messenger.AndroidUtilities.dp(48f)
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val drawable = uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable(
            org.telegram.messenger.ApplicationLoader.applicationContext, icon, size)
        drawable.draw(android.graphics.Canvas(bitmap))
        notificationLauncherKey = icon.key
        notificationLauncherBitmap = bitmap
        return bitmap
    }

    @JvmStatic
    fun getAppName(): String {
        if (CherrygramCoreConfig.isStandaloneStableBuild() || CherrygramCoreConfig.isPlayStoreBuild()) {
            return "RustGram"
        } else if (CherrygramCoreConfig.isStandaloneBetaBuild()) {
            return "RustGram Beta"
        } else if (CherrygramCoreConfig.isStandalonePremiumBuild()) {
            return "RustGram Premium"
        } else if (CherrygramCoreConfig.isDevBuild()) {
            return "RustGram Dev"
        }
        return getString(R.string.CG_AppName)
    }

    @JvmStatic
    fun getBuildType(): String {
        if (CherrygramCoreConfig.isStandaloneBetaBuild()) {
            return getString(R.string.UP_BTBeta)
        } else if (CherrygramCoreConfig.isStandalonePremiumBuild()) {
            return "Premium"
        } else if (CherrygramCoreConfig.isDevBuild()) {
            return "Dev"
        }
        return getString(R.string.UP_BTRelease)
    }

    @JvmStatic
    fun getBuildDate(): String {
        return BuildConfig.GET_BUILD_DATE
    }

    @JvmStatic
    fun getAbiCode(): String {
        var abi: String
        try {
            abi = Build.SUPPORTED_ABIS[0]
        } catch (e: Exception) {
            CherrygramLogger.e(e)
            abi = "universal"
        }
        return abi
    }

    @JvmStatic
    fun getCherryVersion() : String {
        return BuildConfig.BUILD_VERSION_STRING_CHERRY
    }

    @JvmStatic
    fun getSourceCodeVersion() : String {
        return BuildConfig.BUILD_SOURCE_CODE_VERSION
    }

    @JvmStatic
    fun getCodeVersion() : String {
        return BuildConfig.BUILD_CODE_VERSION
    }

    @JvmStatic
    fun getAboutString(): String {
        return getAppName() + " v" + getCherryVersion() + " (" + getAbiCode() + ")" +
                    "\n" +
                    "Based on Telegram v13.2.2 (" + getSourceCodeVersion() + ")" +
                    "\n" +
                    Constants.CG_AUTHOR +
                    "\n" +
                    "Build date: " + getBuildDate()
    }
    /** About app finish */

    /** Chats start */
    fun getLeftButtonText(noForwards: Boolean): String {
        if (noForwards) return getString(R.string.Reply)

        return when (CherrygramMessagesConfig.leftBottomButton) {
            CherrygramMessagesConfig.LEFT_BUTTON_REPLY -> getString(R.string.Reply)
            CherrygramMessagesConfig.LEFT_BUTTON_SAVE_MESSAGE -> getString(R.string.CG_ToSaved)
            CherrygramMessagesConfig.LEFT_BUTTON_DIRECT_SHARE -> getString(R.string.DirectShare)
            CherrygramMessagesConfig.LEFT_BUTTON_FORWARD_WO_AUTHORSHIP -> capitalize(getString(R.string.CG_Without_Authorship))
            else -> capitalize(getString(R.string.CG_Without_Caption))
        }
    }

    fun getLeftButtonDrawable(noForwards: Boolean): Int {
        if (noForwards) return R.drawable.input_reply

        return when (CherrygramMessagesConfig.leftBottomButton) {
            CherrygramMessagesConfig.LEFT_BUTTON_REPLY -> R.drawable.input_reply
            CherrygramMessagesConfig.LEFT_BUTTON_SAVE_MESSAGE -> R.drawable.msg_saved
            CherrygramMessagesConfig.LEFT_BUTTON_DIRECT_SHARE -> R.drawable.msg_share
            else -> R.drawable.input_reply
        }
    }

    fun getReplyIconDrawable(): Int {
        return when (CherrygramMessagesConfig.messageSlideAction) {
            CherrygramMessagesConfig.MESSAGE_SLIDE_ACTION_SAVE -> R.drawable.msg_saved_filled_solar
            CherrygramMessagesConfig.MESSAGE_SLIDE_ACTION_DIRECT_SHARE -> R.drawable.msg_share_filled
            CherrygramMessagesConfig.MESSAGE_SLIDE_ACTION_TRANSLATE -> R.drawable.msg_translate_mini_filled_solar
            CherrygramMessagesConfig.MESSAGE_SLIDE_ACTION_TRANSLATE_GEMINI -> R.drawable.msg_translate_mini_filled_solar
            else -> R.drawable.filled_button_reply
        }
    }
    /** Chats finish */

    /** Profile activity start */
    fun getDCGeo(dcId: Int): String {
        return when (dcId) {
            1, 3 -> "USA (Miami)"
            2, 4 -> "NLD (Amsterdam)"
            5 -> "SGP (Singapore)"
            else -> "UNK (Unknown)"
        }
    }

    fun getDCName(dc: Int): String {
        return when (dc) {
            1 -> "Pluto"
            2 -> "Venus"
            3 -> "Aurora"
            4 -> "Vesta"
            5 -> "Flora"
            else -> getString(R.string.NumberUnknown)
        }
    }
    /** Profile activity finish */

    /** Misc start */
    @JvmStatic
    // Resource-only fallback for service notifications. Conversation builders use the
    // foreground-derived IconCompat above so every selected silhouette is represented.
    fun getProperNotificationIcon(): Int {
        if (CherrygramCoreConfig.oldNotificationIcon) {
            return R.drawable.notification
        }
        return when (LauncherIconController.getCurrentIcon()) {
            LauncherIconController.LauncherIcon.PREMIUM -> R.drawable.cg_notification_star
            LauncherIconController.LauncherIcon.TURBO -> R.drawable.cg_notification_rocket
            else -> if (isAnyOfBraIconsEnabled()) R.drawable.cg_notification_bra else R.drawable.cg_notification
        }
    }

    @JvmStatic
    fun getNotificationAccentColor(): Int {
        return try {
            val raw = uz.unnarsx.cherrygram.preferences.cells.LauncherIconTint.getColor(LauncherIconController.getCurrentIcon())
            if (androidx.core.graphics.ColorUtils.calculateLuminance(raw) > 0.72) {
                0xFF607D8B.toInt()
            } else {
                raw
            }
        } catch (_: Exception) {
            0xFF607D8B.toInt()
        }
    }

    fun getResidentNotificationIcon(): Int {
        return getProperNotificationIcon()
    }

    fun isAnyOfBraIconsEnabled(): Boolean {
        return false
    }

    fun createDateAndTime(date: Long): String {
        var dateAndTime = date
        try {
            dateAndTime *= 1000
            val rightNow = Calendar.getInstance()
            rightNow.timeInMillis = dateAndTime
            return String.format(
                $$"%1$s | %2$s", LocaleController.getInstance().formatterYear.format(
                Date(dateAndTime)
            ),
                LocaleController.getInstance().formatterDay.format(Date(dateAndTime))
            )
        } catch (_: Exception) { }
        return "LOC_ERR"
    }

    fun createDateAndTimeForJSON(date: Long): String {
        var dateAndTime = date
        try {
            dateAndTime *= 1000
            val rightNow = Calendar.getInstance()
            rightNow.timeInMillis = dateAndTime
            return String.format(
                $$"%1$s | %2$s", LocaleController.getInstance().formatterYear.format(
                Date(dateAndTime)
            ),
                LocaleController.getInstance().formatterDayWithSeconds.format(Date(dateAndTime))
            )
        } catch (_: Exception) { }
        return "LOC_ERR"
    }

    fun capitalize(text: String): String {
        var capitalizeString = ""
        if (text.trim() != "") {
            capitalizeString =
                text.take(1).uppercase(Locale.getDefault()) + text.substring(1)
        }
        return capitalizeString
    }

    fun getUrlNoUnderlineText(charSequence: CharSequence): CharSequence {
        val spannable: Spannable = SpannableString(charSequence)
        val spans = spannable.getSpans(0, charSequence.length, URLSpan::class.java)
        for (urlSpan in spans) {
            var span = urlSpan
            val start = spannable.getSpanStart(span)
            val end = spannable.getSpanEnd(span)
            spannable.removeSpan(span)
            span = object : URLSpanNoUnderline(span.url) {
            }
            spannable.setSpan(span, start, end, 0)
        }
        return spannable
    }
    /** Misc finish */

}
