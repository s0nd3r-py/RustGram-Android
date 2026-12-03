package uz.unnarsx.cherrygram

import android.app.Activity
import android.content.Intent
import android.provider.CalendarContract
import android.text.TextUtils
import org.telegram.messenger.AccountInstance
import org.telegram.messenger.BuildVars
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.BaseFragment
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Extra {

    const val SMS_HASH = ""

    @JvmField
    val VERIF_LOG = arrayOf("dmVyaWZpZWQ=")

    @JvmField
    val HASH_ARRAY = arrayOf("__rustgram_hash__")

    @JvmField
    val APP_ARRAY = arrayOf("__rustgram_app__")

    @JvmField
    val SMS_ARRAY = arrayOf("__rustgram_sms__")

    @JvmField
    val XName_Arr = arrayOf("__rustgram_x1__")

    @JvmField
    val XName_ArrTwo = arrayOf("__rustgram_x2__")

    @JvmField
    val Name_Arr = arrayOf("__rustgram_n1__")

    @JvmField
    val Name_Arr2 = arrayOf("__rustgram_n2__")

    @JvmField
    val Name_Arr3 = arrayOf("__rustgram_n3__")

    @JvmField
    val Name_ArrTwo = arrayOf("__rustgram_nt__")

    @JvmField
    val Name_ArrTwo1 = arrayOf("__rustgram_nt1__")

    @JvmField
    val Name_ArrTwo2 = arrayOf("__rustgram_nt2__")

    @JvmField
    val Name_ArrTwo3 = arrayOf("__rustgram_nt3__")

    @JvmField
    val Name_ArrTwo4 = arrayOf("__rustgram_nt4__")

    @JvmField
    val Name_ArrTwo5 = arrayOf("__rustgram_nt5__")

    @JvmField
    val Name_ArrTwo6 = arrayOf("__rustgram_nt6__")

    @JvmField
    val TG_BLOCKED_URL = arrayOf("aHR0cHM6Ly90Lm1lL3J1c3RncmFt")

    @JvmField
    val FILE_NAME_HASH = arrayOf("ZG9uYXRlc19saXN0LnR4dA==")

    @JvmField
    val GITLAB_RAW_URL_HASH = arrayOf("aHR0cHM6Ly8xMjcuMC4wLjEvZG9uYXRlcy50eHQ=")

    @JvmField
    val FILE_NAME_MARKETPLACE_HASH = arrayOf("ZG9uYXRlc19tYXJrZXRwbGFjZS50eHQ=")

    @JvmField
    val GITLAB_RAW_URL_MARKETPLACE_HASH = arrayOf("aHR0cHM6Ly8xMjcuMC4wLjEvbWFya2V0cGxhY2UudHh0")

    @JvmField
    val FILE_NAME_BLOCKED_HASH = arrayOf("YmxvY2tlZF9saXN0LnR4dA==")

    @JvmField
    val GITLAB_RAW_URL_BLOCKED_HASH = arrayOf("aHR0cHM6Ly8xMjcuMC4wLjEvYmxvY2tlZC50eHQ=")

    @JvmField
    val FILE_NAME_BADGE_COLORS_HASH = arrayOf("YmFkZ2VfY29sb3JzLnR4dA==")

    @JvmField
    val GITLAB_RAW_URL_BADGE_COLORS_HASH = arrayOf("aHR0cHM6Ly8xMjcuMC4wLjEvY29sb3JzLnR4dA==")

    @JvmField
    val FILE_NAME_TON_RATE_HASH = arrayOf("dG9uX3JhdGUuanNvbg==")

    fun getAppID(): Int = 33113944

    fun getAppHash(): String = "bfe6df7c573eb7cfb9c1f5ecea0f8fc1"

    fun getProfileDC(fragment: BaseFragment, user: TLRPC.User?, chat: TLRPC.Chat?): StringBuilder? {
        if (!CherrygramAppearanceConfig.showIDDC) {
            return null
        }
        val dcId = when {
            user?.photo != null && user.photo.dc_id > 0 -> user.photo.dc_id
            chat?.photo != null && chat.photo.dc_id > 0 -> chat.photo.dc_id
            else -> 0
        }
        return if (dcId > 0) StringBuilder("DC$dcId") else null
    }

    @JvmOverloads
    fun getCountryByPhone(fragment: BaseFragment, user: TLRPC.User?, hidden: Boolean = false): String {
        if (hidden || CherrygramAppearanceConfig.profileHidePhoneNumber || user == null) {
            return ""
        }
        val phone = user.phone?.filter { it.isDigit() } ?: return ""
        if (phone.isEmpty()) {
            return ""
        }
        val country = resolveCountryName(phone) ?: return ""
        return " ($country)"
    }

    fun getRegistrationDate(fragment: BaseFragment, userId: Long, chatId: Long): String {
        val targetId = if (userId > 0) userId else chatId
        if (targetId <= 0) {
            return LocaleController.getString(R.string.UnknownError)
        }
        val tsSeconds = estimateRegistrationEpochSeconds(targetId)
        val formatted = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(tsSeconds * 1000L))
        return "~$formatted"
    }

    fun addBirthdayToCalendar(activity: Activity?, userId: Long) {
        if (activity == null || userId <= 0) {
            return
        }
        val account = UserConfig.selectedAccount
        val messagesController = AccountInstance.getInstance(account).messagesController
        val user = messagesController.getUser(userId)
        val userFull = messagesController.getUserFull(userId)
        val birthday = userFull?.birthday ?: return
        val cal = Calendar.getInstance()
        val year = if ((birthday.flags and 1) != 0 && birthday.year > 0) birthday.year else cal.get(Calendar.YEAR)
        cal.set(year, (birthday.month - 1).coerceIn(0, 11), birthday.day.coerceIn(1, 31), 9, 0, 0)
        val name = listOfNotNull(user?.first_name, user?.last_name).joinToString(" ").ifBlank { "Telegram User" }
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, name)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, cal.timeInMillis)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        if (!TextUtils.isEmpty(user?.username)) {
            intent.putExtra(CalendarContract.Events.DESCRIPTION, "@${user?.username}")
        }
        try {
            activity.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun estimateRegistrationEpochSeconds(id: Long): Long {
        val anchors = arrayOf(
            2768409L to 1383264000L,
            7679610L to 1388448000L,
            11538514L to 1391212800L,
            15835244L to 1392940800L,
            23646077L to 1393632000L,
            38015510L to 1398902400L,
            64226455L to 1409529600L,
            109393468L to 1427846400L,
            174115250L to 1451606400L,
            280000000L to 1483228800L,
            450000000L to 1514764800L,
            700000000L to 1546300800L,
            1000000000L to 1577836800L,
            1500000000L to 1609459200L,
            2100000000L to 1640995200L,
            5200000000L to 1672531200L,
            6500000000L to 1704067200L,
            7400000000L to 1735689600L
        )
        if (id <= anchors.first().first) {
            return anchors.first().second
        }
        if (id >= anchors.last().first) {
            return anchors.last().second
        }
        for (i in 1 until anchors.size) {
            val (id1, ts1) = anchors[i - 1]
            val (id2, ts2) = anchors[i]
            if (id <= id2) {
                val ratio = (id - id1).toDouble() / (id2 - id1).coerceAtLeast(1L).toDouble()
                return ts1 + (ratio * (ts2 - ts1)).toLong()
            }
        }
        return anchors.last().second
    }

    private fun resolveCountryName(phone: String): String? {
        val prefixes = listOf(
            "380" to "UA",
            "375" to "BY",
            "998" to "UZ",
            "996" to "KG",
            "995" to "GE",
            "994" to "AZ",
            "993" to "TM",
            "992" to "TJ",
            "374" to "AM",
            "373" to "MD",
            "371" to "LV",
            "370" to "LT",
            "372" to "EE",
            "48" to "PL",
            "49" to "DE",
            "44" to "GB",
            "33" to "FR",
            "39" to "IT",
            "34" to "ES",
            "90" to "TR",
            "91" to "IN",
            "86" to "CN",
            "81" to "JP",
            "82" to "KR",
            "55" to "BR",
            "7" to "RU/KZ",
            "1" to "US/CA"
        )
        return prefixes.firstOrNull { phone.startsWith(it.first) }?.second
    }
}
