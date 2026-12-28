package me.s0nd3r.rustgram.features;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.ApplicationLoader;

/** Client presentation preferences; never changes Telegram subscription rights. */
public final class RustChatEffectsConfig {
    private RustChatEffectsConfig() {}

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("rustgram_chat_effects", Context.MODE_PRIVATE);
    }

    public static boolean localPremium() {
        return !RustControlCenterConfig.isVanillaMode() && prefs().getBoolean("local_premium", false);
    }

    public static void setLocalPremium(boolean value) { prefs().edit().putBoolean("local_premium", value).apply(); }
    public static boolean hideAds() {
        return !RustControlCenterConfig.isVanillaMode() && prefs().getBoolean("hide_ads", localPremium());
    }
    public static void setHideAds(boolean value) { prefs().edit().putBoolean("hide_ads", value).apply(); }
    public static int typingStyle() { return RustControlCenterConfig.isVanillaMode() ? 0 : Math.min(3, style("typing")); }
    public static int sendStyle() { return RustControlCenterConfig.isVanillaMode() ? 0 : style("send"); }
    private static int style(String key) { return Math.max(0, Math.min(10, prefs().getInt(key, 0))); }
    public static void setTypingStyle(int value) { prefs().edit().putInt("typing", value).apply(); }
    public static void setSendStyle(int value) { prefs().edit().putInt("send", value).apply(); }

    public static long localStatus(int account) { return prefs().getLong("status_" + org.telegram.messenger.UserConfig.getInstance(account).getClientUserId(), 0); }
    public static void setLocalStatus(int account, long documentId) {
        prefs().edit().putLong("status_" + org.telegram.messenger.UserConfig.getInstance(account).getClientUserId(), documentId).apply();
    }

    public static org.telegram.tgnet.TLRPC.EmojiStatus presentationStatus(int account, org.telegram.tgnet.TLRPC.EmojiStatus original) {
        long id = localPremium() ? localStatus(account) : 0;
        if (id == 0) return original;
        org.telegram.tgnet.TLRPC.TL_emojiStatus status = new org.telegram.tgnet.TLRPC.TL_emojiStatus();
        status.document_id = id;
        return status;
    }
}
