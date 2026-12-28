#!/usr/bin/env python3
"""Host JVM test for BotAuthHelper and static verification of MTProto bot auth integration."""

import os
import re
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BOT_AUTH_JAVA = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/auth/BotAuthHelper.java"
TLRPC_JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram/tgnet/TLRPC.java"
LOGIN_JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/LoginActivity.java"
USER_CONFIG_JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/UserConfig.java"
MESSAGES_CTRL_JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java"
SETTINGS_JAVA = ROOT / "TMessagesProj/src/main/java/org/telegram/ui/SettingsActivity.java"

STUBS = {
    "org/telegram/messenger/BuildVars.java": """
package org.telegram.messenger;
public class BuildVars {
    public static int APP_ID = 123456;
    public static String APP_HASH = "0123456789abcdef0123456789abcdef";
}
""",
    "org/telegram/messenger/R.java": """
package org.telegram.messenger;
public class R {
    public static class string {
        public static final int RG_BotLogin_Error_Empty = 1;
        public static final int RG_BotLogin_Error_Invalid = 2;
        public static final int RG_BotLogin_Error_Revoked = 3;
        public static final int RG_BotLogin_Error_Network = 4;
        public static final int RG_BotLogin_Error_Timeout = 5;
        public static final int RG_BotLogin_Error_FloodWait = 6;
        public static final int RG_BotLogin_Error_ApiConfig = 7;
        public static final int RG_BotLogin_Error_Generic = 8;
        public static final int RG_BotLogin_Error_Api = 9;
        public static final int FloodWait = 10;
    }
}
""",
    "org/telegram/messenger/LocaleController.java": """
package org.telegram.messenger;
public class LocaleController {
    public static String getString(int id) {
        return "STR_" + id;
    }
    public static String formatString(int id, Object... args) {
        StringBuilder sb = new StringBuilder("FMT_" + id);
        for (Object a : args) sb.append("|").append(a);
        return sb.toString();
    }
}
""",
    "org/telegram/messenger/AndroidUtilities.java": """
package org.telegram.messenger;
import java.util.ArrayList;
import java.util.List;
public class AndroidUtilities {
    public static final List<Runnable> delayed = new ArrayList<>();
    public static void runOnUIThread(Runnable r) { r.run(); }
    public static void runOnUIThread(Runnable r, long delay) { delayed.add(r); }
    public static void cancelRunOnUIThread(Runnable r) { delayed.remove(r); }
}
""",
    "org/telegram/tgnet/TLObject.java": """
package org.telegram.tgnet;
public class TLObject {}
""",
    "org/telegram/tgnet/TLRPC.java": """
package org.telegram.tgnet;
public class TLRPC {
    public static class TL_error {
        public int code;
        public String text;
        public TL_error(int code, String text) { this.code = code; this.text = text; }
    }
    public static class User {
        public long id;
        public boolean bot;
    }
    public static class TL_auth_authorization extends TLObject {
        public User user;
    }
    public static class TL_auth_importBotAuthorization extends TLObject {
        public static final int constructor = 0x67a3ff2c;
        public int flags;
        public int api_id;
        public String api_hash;
        public String bot_auth_token;
    }
}
""",
    "org/telegram/tgnet/RequestDelegate.java": """
package org.telegram.tgnet;
public interface RequestDelegate {
    void run(TLObject response, TLRPC.TL_error error);
}
""",
    "org/telegram/tgnet/ConnectionsManager.java": """
package org.telegram.tgnet;
import java.util.ArrayList;
import java.util.List;
public class ConnectionsManager {
    public static final int RequestFlagWithoutLogin = 1;
    public static final int RequestFlagEnableUnauthorized = 2;
    public static final int RequestFlagFailOnServerErrors = 4;
    public static final int RequestFlagTryDifferentDc = 16;
    private static final ConnectionsManager INSTANCE = new ConnectionsManager();
    public int nextId = 1;
    public int lastFlags = 0;
    public TLObject lastReq = null;
    public RequestDelegate lastDelegate = null;
    public final List<Integer> cancelled = new ArrayList<>();
    public static ConnectionsManager getInstance(int account) { return INSTANCE; }
    public int sendRequest(TLObject req, RequestDelegate delegate, int flags) {
        lastReq = req;
        lastDelegate = delegate;
        lastFlags = flags;
        return nextId++;
    }
    public void cancelRequest(int id, boolean notify) { cancelled.add(id); }
}
""",
    "org/telegram/messenger/UserConfig.java": """
package org.telegram.messenger;
import org.telegram.tgnet.TLRPC;
public class UserConfig {
    public static final int MAX_ACCOUNT_COUNT = 20;
    private static final UserConfig[] INSTANCES = new UserConfig[MAX_ACCOUNT_COUNT];
    private TLRPC.User user;
    public static UserConfig getInstance(int account) {
        if (INSTANCES[account] == null) INSTANCES[account] = new UserConfig();
        return INSTANCES[account];
    }
    public void setCurrentUser(TLRPC.User u) { this.user = u; }
    public TLRPC.User getCurrentUser() { return user; }
}
""",
    "TestRunner.java": """
import me.s0nd3r.rustgram.auth.BotAuthHelper;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

public class TestRunner {
    static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // 1. Trimming
        check("123:ABC".equals(BotAuthHelper.trimToken(" \\u200B123:ABC\\uFEFF\\n\\t ")), "trimToken strips whitespace & ZW chars");
        check("".equals(BotAuthHelper.trimToken(null)), "trimToken handles null");

        // 2. Request construction
        TLRPC.TL_auth_importBotAuthorization req = BotAuthHelper.buildRequest("  999:XYZ  ");
        check(req.flags == 0, "flags == 0");
        check(req.api_id == BuildVars.APP_ID, "api_id matches BuildVars");
        check(req.api_hash.equals(BuildVars.APP_HASH), "api_hash matches BuildVars");
        check("999:XYZ".equals(req.bot_auth_token), "token trimmed in request");
        check(TLRPC.TL_auth_importBotAuthorization.constructor == 0x67a3ff2c, "constructor matches 0x67a3ff2c");

        // 3. Flood wait parsing
        check(BotAuthHelper.parseFloodWaitSeconds("FLOOD_WAIT_42") == 42, "flood wait 42");
        check(BotAuthHelper.parseFloodWaitSeconds("flood_wait_7") == 7, "flood wait lowercase");
        check(BotAuthHelper.parseFloodWaitSeconds("ACCESS_TOKEN_INVALID") == 0, "no flood wait");

        // 4. Error classification
        check(BotAuthHelper.classifyError(null) == BotAuthHelper.ErrorKind.NETWORK, "null -> NETWORK");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(-1000, "")) == BotAuthHelper.ErrorKind.NETWORK, "-1000 -> NETWORK");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(504, "TIMEOUT")) == BotAuthHelper.ErrorKind.TIMEOUT, "TIMEOUT");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(420, "FLOOD_WAIT_15")) == BotAuthHelper.ErrorKind.FLOOD_WAIT, "FLOOD_WAIT");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(401, "ACCESS_TOKEN_EXPIRED")) == BotAuthHelper.ErrorKind.REVOKED_TOKEN, "REVOKED");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(400, "ACCESS_TOKEN_INVALID")) == BotAuthHelper.ErrorKind.INVALID_TOKEN, "INVALID");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(400, "API_ID_INVALID")) == BotAuthHelper.ErrorKind.API_CONFIG, "API_CONFIG");
        check(BotAuthHelper.classifyError(new TLRPC.TL_error(500, "INTERNAL")) == BotAuthHelper.ErrorKind.API_ERROR, "API_ERROR");

        // 5. Token leak protection in formatError
        String secret = "123456789:AAHSecretTokenValue";
        String formatted = BotAuthHelper.formatError(BotAuthHelper.ErrorKind.API_ERROR, new TLRPC.TL_error(400, secret), 0);
        check(!formatted.contains(secret) && !formatted.contains("AAHSecret"), "formatError must never leak token containing ':'");
        String longErr = "X".repeat(80);
        String formattedLong = BotAuthHelper.formatError(BotAuthHelper.ErrorKind.API_ERROR, new TLRPC.TL_error(400, longErr), 0);
        check(!formattedLong.contains(longErr), "formatError must suppress overly long error text");

        // 6. Duplicate bot detection
        TLRPC.User regular = new TLRPC.User(); regular.id = 777; regular.bot = false;
        TLRPC.User bot = new TLRPC.User(); bot.id = 777; bot.bot = true;
        UserConfig.getInstance(0).setCurrentUser(regular);
        UserConfig.getInstance(2).setCurrentUser(bot);
        check(BotAuthHelper.findExistingBotAccount(777, 1) == 2, "finds bot account, ignores regular user");
        check(BotAuthHelper.findExistingBotAccount(777, 2) == -1, "excludes current account slot");
        check(BotAuthHelper.findExistingBotAccount(888, 0) == -1, "returns -1 when absent");

        // 7. Empty token fails immediately without sending RPC
        ConnectionsManager cm = ConnectionsManager.getInstance(1);
        cm.lastReq = null;
        BotAuthHelper.ErrorKind[] errOut = new BotAuthHelper.ErrorKind[1];
        BotAuthHelper.performBotLogin(1, "  \\u200B ", new BotAuthHelper.Callback() {
            public void onSuccess(TLRPC.TL_auth_authorization auth) { throw new AssertionError("should not succeed"); }
            public void onError(BotAuthHelper.ErrorKind kind, String message, int wait) { errOut[0] = kind; }
        });
        check(errOut[0] == BotAuthHelper.ErrorKind.EMPTY_TOKEN && cm.lastReq == null, "empty token never sends RPC");

        // 8. Successful RPC sets user.bot=true and wipes req.bot_auth_token
        TLRPC.TL_auth_authorization[] okOut = new TLRPC.TL_auth_authorization[1];
        BotAuthHelper.performBotLogin(1, secret, new BotAuthHelper.Callback() {
            public void onSuccess(TLRPC.TL_auth_authorization auth) { okOut[0] = auth; }
            public void onError(BotAuthHelper.ErrorKind kind, String message, int wait) { throw new AssertionError("unexpected error: " + kind); }
        });
        check(cm.lastReq instanceof TLRPC.TL_auth_importBotAuthorization, "sends TL_auth_importBotAuthorization");
        TLRPC.TL_auth_importBotAuthorization sent = (TLRPC.TL_auth_importBotAuthorization) cm.lastReq;
        int expectedFlags = ConnectionsManager.RequestFlagWithoutLogin | ConnectionsManager.RequestFlagEnableUnauthorized | ConnectionsManager.RequestFlagTryDifferentDc | ConnectionsManager.RequestFlagFailOnServerErrors;
        check(cm.lastFlags == expectedFlags, "uses exact MTProto auth request flags");
        TLRPC.TL_auth_authorization resp = new TLRPC.TL_auth_authorization();
        resp.user = new TLRPC.User(); resp.user.id = 4242; resp.user.bot = false;
        cm.lastDelegate.run(resp, null);
        check("".equals(sent.bot_auth_token), "wipes bot_auth_token after RPC settles");
        check(okOut[0] != null && okOut[0].user.id == 4242 && okOut[0].user.bot, "marks authorized user as bot");

        // 9. Unexpected response handled safely
        errOut[0] = null;
        BotAuthHelper.performBotLogin(1, secret, new BotAuthHelper.Callback() {
            public void onSuccess(TLRPC.TL_auth_authorization auth) { throw new AssertionError("should not succeed"); }
            public void onError(BotAuthHelper.ErrorKind kind, String message, int wait) { errOut[0] = kind; }
        });
        cm.lastDelegate.run(new TLObject(), null);
        check(errOut[0] == BotAuthHelper.ErrorKind.UNEXPECTED_RESPONSE, "handles unexpected response");

        // 10. Timeout cancels RPC and invokes TIMEOUT once
        errOut[0] = null;
        AndroidUtilities.delayed.clear();
        cm.cancelled.clear();
        BotAuthHelper.performBotLogin(1, secret, new BotAuthHelper.Callback() {
            public void onSuccess(TLRPC.TL_auth_authorization auth) { throw new AssertionError("should not succeed"); }
            public void onError(BotAuthHelper.ErrorKind kind, String message, int wait) { errOut[0] = kind; }
        });
        TLRPC.TL_auth_importBotAuthorization timedOutReq = (TLRPC.TL_auth_importBotAuthorization) cm.lastReq;
        check(AndroidUtilities.delayed.size() == 1, "schedules timeout runnable");
        AndroidUtilities.delayed.get(0).run();
        check(errOut[0] == BotAuthHelper.ErrorKind.TIMEOUT, "timeout callback fired");
        check(!cm.cancelled.isEmpty(), "timeout cancels RPC");
        check("".equals(timedOutReq.bot_auth_token), "timeout clears bot_auth_token");

        // Late callback after timeout is ignored
        cm.lastDelegate.run(resp, null);
        check(errOut[0] == BotAuthHelper.ErrorKind.TIMEOUT, "late callback ignored");

        // 11. Bad API config fails locally without sending RPC
        int origId = BuildVars.APP_ID;
        BuildVars.APP_ID = 0;
        errOut[0] = null;
        cm.lastReq = null;
        BotAuthHelper.performBotLogin(1, secret, new BotAuthHelper.Callback() {
            public void onSuccess(TLRPC.TL_auth_authorization auth) { throw new AssertionError("should not succeed"); }
            public void onError(BotAuthHelper.ErrorKind kind, String message, int wait) { errOut[0] = kind; }
        });
        BuildVars.APP_ID = origId;
        check(errOut[0] == BotAuthHelper.ErrorKind.API_CONFIG && cm.lastReq == null, "bad api config blocked");

        // 12. Cancel stops request cleanly and clears token immediately
        AndroidUtilities.delayed.clear();
        cm.cancelled.clear();
        BotAuthHelper.Handle h = BotAuthHelper.performBotLogin(1, secret, new BotAuthHelper.Callback() {
            public void onSuccess(TLRPC.TL_auth_authorization auth) { throw new AssertionError("cancelled should not call success"); }
            public void onError(BotAuthHelper.ErrorKind kind, String message, int wait) { throw new AssertionError("cancelled should not call error"); }
        });
        TLRPC.TL_auth_importBotAuthorization cancelledReq = (TLRPC.TL_auth_importBotAuthorization) cm.lastReq;
        h.cancel();
        check(!cm.cancelled.isEmpty(), "cancel calls ConnectionsManager.cancelRequest");
        check("".equals(cancelledReq.bot_auth_token), "cancel clears bot_auth_token immediately");
        cm.lastDelegate.run(resp, null);

        System.out.println("BOT_AUTH_TESTS_OK");
    }
}
""",
}


def static_checks() -> None:
    tlrpc = TLRPC_JAVA.read_text(encoding="utf-8")
    m = re.search(
        r"public static class TL_auth_importBotAuthorization extends TLObject \{(.*?)\n    \}",
        tlrpc,
        re.S,
    )
    assert m, "TL_auth_importBotAuthorization missing in TLRPC.java"
    body = m.group(1)
    assert "0x67a3ff2c" in body, "Wrong constructor ID"
    order = [
        body.index("stream.writeInt32(constructor);"),
        body.index("stream.writeInt32(flags);"),
        body.index("stream.writeInt32(api_id);"),
        body.index("stream.writeString(api_hash);"),
        body.index("stream.writeString(bot_auth_token);"),
    ]
    assert order == sorted(order), "Wrong TL serialization order"
    assert "auth_Authorization.TLdeserialize" in body, "Wrong deserializeResponse"

    bot_auth = BOT_AUTH_JAVA.read_text(encoding="utf-8")
    bot_auth_code = re.sub(r"/\*.*?\*/", "", bot_auth, flags=re.S)
    bot_auth_code = re.sub(r"//.*", "", bot_auth_code)
    for forbidden in ("FileLog", "android.util.Log", "System.out", "SharedPreferences", "api.telegram.org/bot"):
        assert forbidden not in bot_auth_code, f"Forbidden reference {forbidden} in BotAuthHelper.java"

    login = LOGIN_JAVA.read_text(encoding="utf-8")
    assert "VIEW_BOT_TOKEN" in login
    assert "BotAuthHelper.performBotLogin" in login
    assert "saveViewNum = " not in login  # sanity
    assert "currentViewNum == VIEW_BOT_TOKEN ? VIEW_PHONE_INPUT : currentViewNum" in login
    assert "if (a == VIEW_BOT_TOKEN)" in login
    assert "IMPORTANT_FOR_AUTOFILL_NO" in login
    assert "IME_FLAG_NO_PERSONALIZED_LEARNING" in login
    assert "if (!isBot && res.future_auth_token != null)" in login
    assert "SimBindController.getInstance(currentAccount).onLogin();" in login
    assert "!isBot && res.setup_password_required" in login
    assert "api.telegram.org/bot" not in login

    user_config = USER_CONFIG_JAVA.read_text(encoding="utf-8")
    assert "public boolean isBotAccount()" in user_config

    mc = MESSAGES_CTRL_JAVA.read_text(encoding="utf-8")
    assert "getUserConfig().isBotAccount()" in mc
    assert '"BOT_METHOD_INVALID".equals(error.text)' in mc

    settings = SETTINGS_JAVA.read_text(encoding="utf-8")
    assert "if (user.bot)" in settings

    print("BOT_AUTH_STATIC_OK")


def run_jvm_tests() -> None:
    with tempfile.TemporaryDirectory(prefix="rustgram_bot_auth_") as tmp:
        tmp_path = Path(tmp)
        java_files = [str(BOT_AUTH_JAVA)]
        for rel, code in STUBS.items():
            dest = tmp_path / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(code, encoding="utf-8")
            java_files.append(str(dest))
        out_dir = tmp_path / "classes"
        out_dir.mkdir()
        subprocess.run(["javac", "-d", str(out_dir)] + java_files, check=True)
        res = subprocess.run(
            ["java", "-cp", str(out_dir), "TestRunner"],
            capture_output=True,
            text=True,
        )
        assert res.returncode == 0 and "BOT_AUTH_TESTS_OK" in res.stdout, f"rc={res.returncode}\nSTDOUT:\n{res.stdout}\nSTDERR:\n{res.stderr}"
        print(res.stdout.strip())


if __name__ == "__main__":
    static_checks()
    run_jvm_tests()
