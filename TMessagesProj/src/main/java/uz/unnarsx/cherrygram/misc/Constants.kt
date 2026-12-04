package uz.unnarsx.cherrygram.misc

import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig

object Constants {

    @JvmField
    var CG_AUTHOR = "RustGram Core · s0nd3r-py"

    @JvmField
    var CG_CHANNEL_USERNAME = "rustgram_client"
    @JvmField
    var CG_CHANNEL_URL = "https://github.com/s0nd3r-py/RustGram-Android"

    @JvmField
    var CG_APKS_CHANNEL_USERNAME = "rustgram_releases"
    @JvmField
    var CG_APKS_CHANNEL_URL = "https://github.com/s0nd3r-py/RustGram-Android/releases"

    @JvmField
    var CG_BETA_APKS_CHANNEL_USERNAME = "rustgram_beta"
    @JvmField
    var CG_BETA_APKS_CHANNEL_URL = "https://github.com/s0nd3r-py/RustGram-Android/actions"

    @JvmField
    var CG_CHAT_USERNAME = "rustgram_chat"
    @JvmField
    var CG_CHAT_URL = "https://github.com/s0nd3r-py/RustGram-Android"

    @JvmField
    var CG_OFFTOPIC_CHAT_USERNAME = "rustgram_dev"

    @JvmField
    var UPDATE_APP_URL = if (CherrygramCoreConfig.isPlayStoreBuild()) "https://play.google.com/store/apps/details?id=me.s0nd3r.rustgram" else CG_APKS_CHANNEL_URL

    @JvmField
    var CG_WEB_SITE_URL = "https://github.com/s0nd3r-py/RustGram-Android"
    @JvmField
    var CG_PRIVACY_URL = "https://github.com/s0nd3r-py/RustGram-Android"
    @JvmField
    var CG_DONATIONS_AND_TERMS_URL = "https://github.com/s0nd3r-py/RustGram-Android"

    @JvmField
    var CG_CROWDIN_URL = "https://github.com/s0nd3r-py/RustGram-Android"
    @JvmField
    var CG_GITHUB_URL = "https://github.com/s0nd3r-py/RustGram-Android"

    @JvmField
    var TIKTOK_URL = "https://github.com/s0nd3r-py/RustGram-Android"

    const val PACKAGE_NAME = "me.s0nd3r.rustgram"

    const val Cherrygram_Owner = 0L
    const val Cherrygram_Channel = 0L
    const val Cherrygram_Support = 0L
    const val Cherrygram_APKs = 0L
    const val Cherrygram_Beta = 0L
    const val Cherrygram_Archive = 0L

    const val Yuki = 0L
    const val Alina = 0L
    const val Samir = 0L

    const val CHERRY_EMOJI_ID = 5220045200780458122L
    const val CHERRY_EMOJI_ID_BRA = 5222458839256825177L
    const val CHERRY_EMOJI_ID_VERIFIED = 5449476181864779205L
    const val CHERRY_EMOJI_ID_VERIFIED_BRA = 5451850156318181341L
    const val CHERRY_EMOJI_ID_DONATE = 5411229175971322671L
    const val CHERRY_EMOJI_ID_PREMIUM = 5393391313502609448L
    const val CHERRY_EMOJI_ID_PREMIUM_MOON = 5370777017904011118L
    const val PROFILE_BACKGROUND_COLOR_ID_GREEN_BLUE = 12
    const val PROFILE_BACKGROUND_COLOR_ID_RED = 14
    const val REPLY_BACKGROUND_COLOR_ID = 13

}