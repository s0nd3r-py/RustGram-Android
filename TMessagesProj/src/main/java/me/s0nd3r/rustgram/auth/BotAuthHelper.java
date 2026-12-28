package me.s0nd3r.rustgram.auth;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Native MTProto helper for Telegram Bot Account login via auth.importBotAuthorization.
 * Never logs, persists in SharedPreferences, or sends bot tokens to any third-party host.
 */
public final class BotAuthHelper {
    public static final long REQUEST_TIMEOUT_MS = 30_000L;
    public static final String BOTFATHER_URL = "https://t.me/BotFather";

    public interface Callback {
        void onSuccess(TLRPC.TL_auth_authorization authorization);
        void onError(ErrorKind kind, String message, int floodWaitSeconds);
    }

    public enum ErrorKind {
        EMPTY_TOKEN,
        INVALID_TOKEN,
        REVOKED_TOKEN,
        NETWORK,
        TIMEOUT,
        FLOOD_WAIT,
        API_CONFIG,
        API_ERROR,
        UNEXPECTED_RESPONSE
    }

    public static final class Handle {
        private final int account;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicInteger requestId = new AtomicInteger(0);
        private volatile Runnable timeoutRunnable;
        private volatile Runnable onCancel;

        Handle(int account) {
            this.account = account;
        }

        public void cancel() {
            if (finished.compareAndSet(false, true)) {
                Runnable timeout = timeoutRunnable;
                timeoutRunnable = null;
                if (timeout != null) {
                    AndroidUtilities.cancelRunOnUIThread(timeout);
                }
                Runnable clear = onCancel;
                onCancel = null;
                if (clear != null) {
                    clear.run();
                }
                int id = requestId.getAndSet(0);
                if (id != 0) {
                    ConnectionsManager.getInstance(account).cancelRequest(id, true);
                }
            }
        }

        boolean tryFinish() {
            if (finished.compareAndSet(false, true)) {
                Runnable timeout = timeoutRunnable;
                timeoutRunnable = null;
                onCancel = null;
                if (timeout != null) {
                    AndroidUtilities.cancelRunOnUIThread(timeout);
                }
                return true;
            }
            return false;
        }

        int consumeRequestId() {
            return requestId.getAndSet(0);
        }

        void setRequestId(int id) {
            requestId.set(id);
        }

        boolean isDone() {
            return finished.get();
        }
    }

    private BotAuthHelper() {}

    /** Trim whitespace and invisible formatting characters without altering token bytes. */
    public static String trimToken(CharSequence raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF') continue;
            out.append(c);
        }
        return out.toString().trim();
    }

    /** Build an official auth.importBotAuthorization request using the current app API credentials. */
    public static TLRPC.TL_auth_importBotAuthorization buildRequest(String rawToken) {
        String token = trimToken(rawToken);
        TLRPC.TL_auth_importBotAuthorization req = new TLRPC.TL_auth_importBotAuthorization();
        req.flags = 0;
        req.api_id = BuildVars.APP_ID;
        req.api_hash = BuildVars.APP_HASH != null ? BuildVars.APP_HASH : "";
        req.bot_auth_token = token;
        return req;
    }

    /** Return an existing account slot if this exact bot user ID is already signed in, else -1. */
    public static int findExistingBotAccount(long botUserId, int excludeAccount) {
        if (botUserId <= 0L) return -1;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (a == excludeAccount) continue;
            UserConfig cfg = UserConfig.getInstance(a);
            TLRPC.User u = cfg.getCurrentUser();
            if (u != null && u.bot && u.id == botUserId) {
                return a;
            }
        }
        return -1;
    }

    public static int parseFloodWaitSeconds(String errorText) {
        if (errorText == null) return 0;
        String upper = errorText.toUpperCase(Locale.US);
        int idx = upper.indexOf("FLOOD_WAIT_");
        if (idx < 0) return 0;
        int start = idx + "FLOOD_WAIT_".length();
        int end = start;
        while (end < upper.length() && Character.isDigit(upper.charAt(end))) end++;
        if (end == start) return 0;
        try {
            return Integer.parseInt(upper.substring(start, end));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    public static ErrorKind classifyError(TLRPC.TL_error error) {
        if (error == null) return ErrorKind.NETWORK;
        String text = error.text != null ? error.text.toUpperCase(Locale.US) : "";
        if (error.code == -1000 || error.code == -1001 || error.code == 0 && text.isEmpty()) {
            return ErrorKind.NETWORK;
        }
        if (text.contains("TIMEOUT") || error.code == 504) {
            return ErrorKind.TIMEOUT;
        }
        if (text.contains("FLOOD_WAIT_") || error.code == 420) {
            return ErrorKind.FLOOD_WAIT;
        }
        if (text.contains("ACCESS_TOKEN_EXPIRED") || text.contains("AUTH_KEY_UNREGISTERED") || text.contains("SESSION_REVOKED")) {
            return ErrorKind.REVOKED_TOKEN;
        }
        if (text.contains("ACCESS_TOKEN_INVALID") || text.contains("BOT_INVALID") || text.contains("TOKEN_INVALID")) {
            return ErrorKind.INVALID_TOKEN;
        }
        if (text.contains("API_ID_INVALID") || text.contains("API_ID_PUBLISHED_FLOOD")) {
            return ErrorKind.API_CONFIG;
        }
        if (text.contains("CONNECTION_NOT_INITED") || text.contains("NETWORK")) {
            return ErrorKind.NETWORK;
        }
        return ErrorKind.API_ERROR;
    }

    /** Human-readable localized error string that never leaks the bot token. */
    public static String formatError(ErrorKind kind, TLRPC.TL_error error, int floodWaitSeconds) {
        switch (kind) {
            case EMPTY_TOKEN:
                return LocaleController.getString(R.string.RG_BotLogin_Error_Empty);
            case INVALID_TOKEN:
                return LocaleController.getString(R.string.RG_BotLogin_Error_Invalid);
            case REVOKED_TOKEN:
                return LocaleController.getString(R.string.RG_BotLogin_Error_Revoked);
            case NETWORK:
                return LocaleController.getString(R.string.RG_BotLogin_Error_Network);
            case TIMEOUT:
                return LocaleController.getString(R.string.RG_BotLogin_Error_Timeout);
            case FLOOD_WAIT:
                return floodWaitSeconds > 0
                        ? LocaleController.formatString(R.string.RG_BotLogin_Error_FloodWait, floodWaitSeconds)
                        : LocaleController.getString(R.string.FloodWait);
            case API_CONFIG:
                return LocaleController.getString(R.string.RG_BotLogin_Error_ApiConfig);
            case UNEXPECTED_RESPONSE:
                return LocaleController.getString(R.string.RG_BotLogin_Error_Generic);
            case API_ERROR:
            default: {
                String safeCode = error != null && error.text != null ? error.text.trim() : "";
                if (safeCode.length() > 64 || safeCode.contains(":")) {
                    // Never reflect anything that could resemble a token.
                    safeCode = "";
                }
                return safeCode.isEmpty()
                        ? LocaleController.getString(R.string.RG_BotLogin_Error_Generic)
                        : LocaleController.formatString(R.string.RG_BotLogin_Error_Api, safeCode);
            }
        }
    }

    /**
     * Authorize via official Telegram MTProto auth.importBotAuthorization.
     * No local syntax-only validation is treated as success; the token is always verified by Telegram.
     */
    public static Handle performBotLogin(int account, CharSequence rawToken, Callback callback) {
        final Handle handle = new Handle(account);
        final String token = trimToken(rawToken);
        if (token.isEmpty()) {
            handle.tryFinish();
            AndroidUtilities.runOnUIThread(() ->
                    callback.onError(ErrorKind.EMPTY_TOKEN, formatError(ErrorKind.EMPTY_TOKEN, null, 0), 0));
            return handle;
        }
        final TLRPC.TL_auth_importBotAuthorization req = buildRequest(token);
        if (req.api_id <= 0 || req.api_hash.isEmpty()) {
            req.bot_auth_token = "";
            handle.tryFinish();
            AndroidUtilities.runOnUIThread(() ->
                    callback.onError(ErrorKind.API_CONFIG, formatError(ErrorKind.API_CONFIG, null, 0), 0));
            return handle;
        }

        final Runnable timeout = () -> {
            if (handle.tryFinish()) {
                req.bot_auth_token = "";
                int id = handle.consumeRequestId();
                if (id != 0) {
                    ConnectionsManager.getInstance(account).cancelRequest(id, true);
                }
                callback.onError(ErrorKind.TIMEOUT, formatError(ErrorKind.TIMEOUT, null, 0), 0);
            }
        };
        handle.onCancel = () -> req.bot_auth_token = "";
        handle.timeoutRunnable = timeout;
        AndroidUtilities.runOnUIThread(timeout, REQUEST_TIMEOUT_MS);

        final int flags = ConnectionsManager.RequestFlagWithoutLogin
                | ConnectionsManager.RequestFlagEnableUnauthorized
                | ConnectionsManager.RequestFlagTryDifferentDc
                | ConnectionsManager.RequestFlagFailOnServerErrors;

        int reqId = ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            // Clear token reference on the request object as soon as the RPC settles.
            req.bot_auth_token = "";
            AndroidUtilities.runOnUIThread(() -> {
                if (!handle.tryFinish()) {
                    return;
                }
                handle.consumeRequestId();
                if (error != null) {
                    ErrorKind kind = classifyError(error);
                    int wait = kind == ErrorKind.FLOOD_WAIT ? parseFloodWaitSeconds(error.text) : 0;
                    callback.onError(kind, formatError(kind, error, wait), wait);
                    return;
                }
                if (!(response instanceof TLRPC.TL_auth_authorization)) {
                    callback.onError(ErrorKind.UNEXPECTED_RESPONSE, formatError(ErrorKind.UNEXPECTED_RESPONSE, null, 0), 0);
                    return;
                }
                TLRPC.TL_auth_authorization auth = (TLRPC.TL_auth_authorization) response;
                if (auth.user == null || auth.user.id <= 0L) {
                    callback.onError(ErrorKind.UNEXPECTED_RESPONSE, formatError(ErrorKind.UNEXPECTED_RESPONSE, null, 0), 0);
                    return;
                }
                auth.user.bot = true;
                callback.onSuccess(auth);
            });
        }, flags);
        handle.setRequestId(reqId);
        if (handle.isDone()) {
            req.bot_auth_token = "";
            int id = handle.consumeRequestId();
            if (id != 0) {
                ConnectionsManager.getInstance(account).cancelRequest(id, true);
            }
        }
        return handle;
    }
}
