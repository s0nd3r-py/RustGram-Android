package me.s0nd3r.rustgram.styledevice;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/** Runs in the installed target process. Only the instrumentation APK contains fixtures. */
public final class StyleProbe extends Instrumentation {
    private static final String UI = "org.telegram.ui.";
    private static final String PREFS = "uz.unnarsx.cherrygram.preferences.";
    private static final String TL = "org.telegram.tgnet.TLRPC$";
    private static final String MESSENGER = "org.telegram.messenger.";
    private static final long ADA = 800001L;
    private final List<String> missing = new ArrayList<>();
    private static final String DRAFT = "Meet at the station at six?";
    private static final String STYLE = "RG_UiStyle_v2";
    private static final String PALETTE = "RG_Palette_v1_", ACCENT = "RG_PaletteAccent_v1_";
    private static final String[] PRESETS = {null, "miuix_jade", "ios_coral", "material_lavender"};
    private static final String[] PALETTE_KEYS = {PALETTE + 1, PALETTE + 2, PALETTE + 3,
            ACCENT + 1, ACCENT + 2, ACCENT + 3, "RG_ColorSchemeId_v2", "RG_MaterialMint", "RG_CustomAccentArgb_v1"};
    private static final String[] USER_KEYS = {
            "AP_CenterTitle", "AP_OneUI_SwitchStyle_v2", "AP_DisableDividers_v2", "AP_GlareEffect",
            "AP_CenterChatTitle_v2", "AP_CenterChatTitle_AdaptiveWidth_v2", "CP_iOSMessageInputField",
            "CP_UnreadBadgeOnBackButton", "CP_UnreadBadgeOnBackButton_iOS", "CG_NavigationAnimation_v2",
            "AP_ShowMainTabs", "AP_MainTabsPosition_New", "AP_ShowMainTabsTitle", "AP_FoldersAtBottom",
            "useThreeLinesLayout", "lite_mode6", "overrideDevicePerformanceClass", "lite_mode_battery_level", "useNewBlur", "photoViewerBlur", "RG_BlurBehindMessage",
            "CP_BlurMessageMenuBackground", "CP_MsgMenuNativeBlur1", "bubbleRadius", "fons_size", "AP_Icon_Replacements1",
            "RG_CustomFont_v2", "RG_EmojiPack",
            "RG_AvatarShape_v2", "RG_MotionBlurType", "RG_MotionBlurIntensity"
    };
    private static final String[] NAMES = {"Ada", "Bruno", "Clara", "Daniel"};
    private Activity activity;
    private final CountDownLatch resumed = new CountDownLatch(1);
    private Class<?> base, theme;
    private Object settings;
    private static final String LOCAL_NAME = "Alex Morgan";
    private Object localUser;
    private final List<Step> restoreHeader = new ArrayList<>();
    private ViewGroup content;
    private LinearLayout cells;
    private View editor;
    private File output;
    private SharedPreferences config;
    private Map<String, Object> expectedPreferences;
    private boolean darkPass;
    private String restartPhase;
    private String stage = "launch";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        restartPhase = args == null ? null : args.getString("restart");
        start();
    }

    @Override public void callActivityOnResume(Activity page) {
        super.callActivityOnResume(page);
        if (page.getClass().getName().equals(UI + "LaunchActivity")) {
            activity = page;
            resumed.countDown();
        }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context app = getTargetContext();
            output = new File(app.getFilesDir(), "style-device");
            require(output.isDirectory() || output.mkdirs());
            mark("launch");
            app.startActivity(new Intent(Intent.ACTION_MAIN)
                    .setClassName(app, UI + "LaunchActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            require(resumed.await(60, TimeUnit.SECONDS));
            mark("launch-settle");
            settle();
            config = app.getSharedPreferences("mainconfig", Context.MODE_PRIVATE);
            expectedPreferences = userPreferences();
            boolean hadStyle = config.contains(STYLE);
            int initialStyle = config.getInt(STYLE, 2);
            base = type(UI + "ActionBar.BaseFragment");
            theme = type("me.s0nd3r.rustgram.core.RustThemeController");
            mark("offline-identity-guard");
            main(this::checkOffline);
            if (restartPhase != null) {
                checkRestart(app);
                main(this::checkOffline);
                result.putString("probe", "restart-" + restartPhase + "-passed");
                finish(Activity.RESULT_OK, result);
                return;
            }
            try {
                runScreens();
                checkSavedOverrides();
                runPaletteScreens();
                // Keep the full API 36 gallery available for diagnosis if the AVD disconnects on contacts.
                if (android.os.Build.VERSION.SDK_INT >= 36) {
                    for (int style : new int[]{3, 2, 1}) {
                        apply(style);
                        contactScreens(style);
                    }
                }
            } finally {
                try {
                    main(() -> theme.getMethod("applyUiStyle", int.class, base).invoke(null, initialStyle, settings));
                    settle();
                } finally {
                    SharedPreferences.Editor restore = config.edit();
                    if (hadStyle) restore.putInt(STYLE, initialStyle);
                    else restore.remove(STYLE);
                    try { require(restore.commit()); }
                    finally { main(this::clearIdentity); }
                }
            }
            mark("final-preferences");
            require(config.contains(STYLE) == hadStyle && config.getInt(STYLE, 2) == initialStyle);
            main(() -> require(currentStyle() == initialStyle && top() == settings));
            require(expectedPreferences.equals(userPreferences()));
            if (!missing.isEmpty()) throw new ProbeFailure("missing=" + String.join(",", missing));
            result.putString("probe", "passed");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            while (failure.getCause() != null) failure = failure.getCause();
            // Only include messages generated by this probe, never app exception text.
            result.putString("probe", stage + "-" + failure.getClass().getSimpleName()
                    + (failure instanceof ProbeFailure ? "-" + failure.getMessage() : ""));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    // Two separate instrumentation processes on the disposable offline emulator.
    private void checkRestart(Context app) throws Exception {
        SharedPreferences backup = app.getSharedPreferences("style-probe-restart", Context.MODE_PRIVATE);
        mark("restart-" + restartPhase);
        if ("prepare".equals(restartPhase)) {
            require(!backup.contains("pid"));
            SharedPreferences.Editor save = backup.edit().putInt("pid", android.os.Process.myPid());
            if (config.contains(STYLE)) save.putInt(STYLE, config.getInt(STYLE, 2));
            for (int id = 1; id <= 3; id++) {
                if (config.contains(PALETTE + id)) save.putString(PALETTE + id, config.getString(PALETTE + id, null));
                if (config.contains(ACCENT + id)) save.putInt(ACCENT + id, config.getInt(ACCENT + id, 0));
            }
            require(save.commit());
            main(() -> {
                settings = type(UI + "SettingsActivity").getConstructor().newInstance();
                present(settings);
            });
            settle();
            for (int id : new int[]{2, 3, 1}) {
                apply(id);
                selectPalette(id);
            }
            require(config.edit().commit());
            return;
        }
        require("verify".equals(restartPhase) && backup.contains("pid")
                && backup.getInt("pid", -1) != android.os.Process.myPid());
        try {
            // Read before the first call that could switch a style or write a palette.
            require(config.getInt(STYLE, -1) == 1);
            main(() -> require(currentStyle() == 1 && PRESETS[1].equals(theme.getMethod("selectedPickerId").invoke(null))));
            for (int id = 1; id <= 3; id++) {
                require(PRESETS[id].equals(config.getString(PALETTE + id, null)) && config.getInt(ACCENT + id, -1) == 0);
            }
        } finally {
            SharedPreferences.Editor restore = config.edit().remove(STYLE);
            if (backup.contains(STYLE)) restore.putInt(STYLE, backup.getInt(STYLE, 2));
            for (int id = 1; id <= 3; id++) {
                restore.remove(PALETTE + id).remove(ACCENT + id);
                if (backup.contains(PALETTE + id)) restore.putString(PALETTE + id, backup.getString(PALETTE + id, null));
                if (backup.contains(ACCENT + id)) restore.putInt(ACCENT + id, backup.getInt(ACCENT + id, 0));
            }
            require(restore.commit() && backup.edit().clear().commit());
        }
    }

    private void checkOffline() throws Exception {
        Class<?> configType = type(MESSENGER + "UserConfig");
        require(configType.getField("selectedAccount").getInt(null) == 0);
        require(!(Boolean) configType.getMethod("isClientActivated").invoke(
                configType.getMethod("getInstance", int.class).invoke(null, 0)));
    }

    private Step bindAvatar(Object image) throws Exception {
        Class<?> view = type(UI + "Components.BackupImageView");
        Object receiver = view.getMethod("getImageReceiver").invoke(image);
        Object previous = type(MESSENGER + "ImageReceiver").getMethod("getStaticThumb").invoke(receiver);
        Object avatar = type(UI + "Components.AvatarDrawable").getConstructor(type(TL + "User")).newInstance(localUser);
        var setter = view.getMethod("setImageDrawable", android.graphics.drawable.Drawable.class);
        setter.invoke(image, avatar);
        return () -> setter.invoke(image, previous);
    }

    private void bindHeader() throws Exception {
        checkOffline();
        Class<?> cls = type(UI + "SettingsActivity");
        Field title = cls.getDeclaredField("titleView"), subtitle = cls.getDeclaredField("subtitleView");
        Field avatar = cls.getDeclaredField("avatarView");
        for (Field field : new Field[]{title, subtitle, avatar}) field.setAccessible(true);
        TextView name = (TextView) title.get(settings), phone = (TextView) subtitle.get(settings);
        CharSequence oldName = name.getText(), oldPhone = phone.getText();
        restoreHeader.add(() -> { name.setText(oldName); phone.setText(oldPhone); });
        restoreHeader.add(bindAvatar(avatar.get(settings)));
        name.setText(LOCAL_NAME);
        phone.setText("+1 202 555 0142"); // Reserved fictional number.
    }

    private void clearIdentity() throws Exception {
        try {
            for (int i = restoreHeader.size() - 1; i >= 0; i--) restoreHeader.get(i).run();
        } finally {
            restoreHeader.clear();
            localUser = null;
            checkOffline();
        }
    }

    private void runScreens() throws Exception {
        mark("fixtures");
        main(() -> {
            // UserConfig treats any currentUser as authenticated. Keep this object view-local.
            localUser = type(TL + "TL_user").getConstructor().newInstance();
            set(localUser, "id", 800100L);
            set(localUser, "first_name", "Alex");
            set(localUser, "last_name", "Morgan");
            seedContacts();
            content = activity.findViewById(android.R.id.content);
            settings = type(UI + "SettingsActivity").getConstructor().newInstance();
            present(settings);
            bindHeader();
        });
        settle();
        mark("chat");
        main(this::attachCells);
        mark("chat-first-frame");
        settle();
        HashSet<Integer> captured = new HashSet<>();
        Map<String, Rect> ios = new LinkedHashMap<>();
        for (int style : new int[]{2, 3, 1, 3, 2}) {
            apply(style);
            String name = style + "-cells-draft" + (captured.add(style) ? "" : "-return");
            mark(name + "-check");
            main(() -> {
                require(editor.isShown() && DRAFT.contentEquals((CharSequence) type(UI + "Components.ChatActivityEnterView")
                        .getMethod("getFieldText").invoke(editor)));
                if (style != 1) checkBounds(ios);
                else require(find(cells, type(UI + "Cells.ChatMessageCell")).isShown());
            });
            capture(name, settings);
        }
        main(() -> {
            content.removeView(cells);
            type(UI + "Components.ChatActivityEnterView").getMethod("onDestroy").invoke(editor);
        });
        for (int style : new int[]{1, 3, 2}) {
            apply(style);
            capture(style + "-settings", settings);
            screen(style, "appearance", PREFS + "AppearancePreferencesEntry", null);
            if (android.os.Build.VERSION.SDK_INT < 36) contactScreens(style);
            Bundle profile = new Bundle();
            profile.putLong("user_id", 800001L);
            screen(style, "profile", UI + "ProfileActivity", profile);
        }
    }

    private void contactScreens(int style) throws Exception {
        Bundle contacts = new Bundle();
        contacts.putBoolean("allowUsernameSearch", false);
        screen(style, "contacts", UI + "ContactsActivity", contacts);
        screen(style, "search", UI + "ContactsActivity", contacts);
    }

    private void runPaletteScreens() throws Exception {
        Map<String, Object> original = expectedPreferences;
        Map<String, Object> keys = new HashMap<>();
        for (String key : PALETTE_KEYS) keys.put(key, null);
        expectedPreferences = new HashMap<>(original);
        try {
            // Legacy Material Mint must remain readable before any per-style selection.
            mark("legacy-mint");
            for (String key : PALETTE_KEYS) expectedPreferences.remove(key);
            expectedPreferences.put("RG_ColorSchemeId_v2", "rust_auto");
            expectedPreferences.put("RG_MaterialMint", true);
            writeOverrides(keys, expectedPreferences);
            apply(3);
            main(() -> require("material_mint".equals(theme.getMethod("selectedPickerId").invoke(null))));
            writeOverrides(keys, original);
            expectedPreferences = new HashMap<>(original);
            runLiveScreens();
            runDarkScreens();
            for (int id : new int[]{1, 3, 2}) {
                apply(id);
                checkPalette(id);
            }
            apply(1);
            attempt("1-dialogs-blur", this::captureDialogsBlur);
        } finally {
            expectedPreferences = original;
            writeOverrides(keys, original);
        }
    }

    private void captureDialogsBlur() throws Exception {
        Class<?> shared = type(MESSENGER + "SharedConfig");
        Class<?> lite = type(MESSENGER + "LiteMode");
        Field performanceOverride = shared.getDeclaredField("overrideDevicePerformanceClass");
        Field liteValue = lite.getDeclaredField("value");
        performanceOverride.setAccessible(true);
        liteValue.setAccessible(true);
        int high = shared.getField("PERFORMANCE_CLASS_HIGH").getInt(null);
        int flag = lite.getField("FLAG_CHAT_BLUR").getInt(null);
        int[] original = new int[2];
        main(() -> {
            seedHistory(true);
            original[0] = (Integer) lite.getMethod("getValue", boolean.class).invoke(null, true);
            original[1] = performanceOverride.getInt(null);
        });
        try {
            main(() -> {
                // Both public setters write preferences. Only change the two live fields.
                performanceOverride.setInt(null, high);
                liteValue.setInt(null, original[0] | flag);
                verifyBlurPrerequisites(lite, flag, high, "before-create");
            });
            conversation(1, false, "1-dialogs-blur");
        } finally {
            main(() -> {
                try {
                    liteValue.setInt(null, original[0]);
                } finally {
                    performanceOverride.setInt(null, original[1]);
                }
                require(liteValue.getInt(null) == original[0] && performanceOverride.getInt(null) == original[1]);
            });
        }
    }

    private void verifyBlurPrerequisites(Class<?> lite, int flag, int high, String when) throws Exception {
        int stored = (Integer) lite.getMethod("getValue", boolean.class).invoke(null, true);
        int effective = (Integer) lite.getMethod("getValue").invoke(null);
        boolean litePowerSave = (Boolean) lite.getMethod("isPowerSaverApplied").invoke(null);
        PowerManager power = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
        require(power != null);
        boolean systemPowerSave = power.isPowerSaveMode();
        int performance = (Integer) type(MESSENGER + "SharedConfig").getMethod("getDevicePerformanceClass").invoke(null);
        mark("1-dialogs-blur-runtime-" + when + "-value-" + stored + "-effective-" + effective
                + "-lite-power-save-" + litePowerSave + "-system-power-save-" + systemPowerSave
                + "-performance-" + performance);
        require(performance == high && (stored & flag) != 0 && (effective & flag) != 0
                && !litePowerSave && !systemPowerSave);
    }

    private void checkPalette(int id) throws Exception {
        checkPalette(id, PRESETS[id]);
    }

    private void checkPalette(int id, String preset) throws Exception {
        mark((darkPass ? "dark-" : "light-") + id + "-selected");
        main(() -> {
            require(preset.equals(theme.getMethod("selectedPickerId").invoke(null)));
            require((Boolean) type(UI + "ActionBar.Theme").getMethod("isCurrentThemeDark").invoke(null) == darkPass);
        });
    }

    private void selectPalette(int id) throws Exception {
        selectPalette(id, PRESETS[id]);
    }

    private void selectPalette(int id, String preset) throws Exception {
        mark(id + "-apply-palette");
        main(() -> theme.getMethod("applyColorScheme", String.class, base, View.class, boolean.class)
                .invoke(null, preset, settings, null, false));
        settle();
        expectedPreferences.put(PALETTE + id, preset);
        expectedPreferences.put(ACCENT + id, 0);
        checkState(id, settings);
        checkPalette(id, preset);
    }

    private List<Integer> materialRoles(String preset) throws Exception {
        checkPalette(3, preset);
        List<Integer> roles = new ArrayList<>();
        main(() -> {
            Class<?> colors = type(UI + "ActionBar.Theme");
            for (String key : new String[]{"windowBackgroundWhite", "dialogBackground", "windowBackgroundWhiteBlueText",
                    "chat_outBubble", "chat_messagePanelBackground", "actionBarDefault"}) {
                int index = colors.getField("key_" + key).getInt(null);
                int actual = (Integer) colors.getMethod("getColor", int.class).invoke(null, index);
                if (actual == 0 || actual != (Integer) colors.getMethod("getCurrentColor", int.class).invoke(null, index))
                    throw new ProbeFailure("native-" + key);
                roles.add(actual);
            }
        });
        mark((darkPass ? "dark-" : "light-") + preset + "-roles-" + roles.hashCode());
        require(!roles.get(0).equals(roles.get(2)));
        return roles;
    }

    private void materialVariants() throws Exception {
        List<Integer> baseline = materialRoles(PRESETS[3]);
        HashSet<List<Integer>> seen = new HashSet<>();
        seen.add(baseline);
        try {
            for (String preset : new String[]{"rust_auto", "material_monochrome", "material_mint"}) {
                String prefix = "3-" + preset;
                attempt(prefix, () -> {
                    selectPalette(3, preset);
                    List<Integer> roles = materialRoles(preset);
                    if (!seen.add(roles)) throw new ProbeFailure("duplicate-native-roles");
                    capture(prefix + "-settings", settings);
                    conversation(3, true, prefix + "-chat");
                    require(roles.equals(materialRoles(preset)));
                });
            }
        } finally {
            selectPalette(3);
            require(baseline.equals(materialRoles(PRESETS[3])));
        }
    }

    private void runLiveScreens() throws Exception {
        attempt("history", () -> main(() -> seedHistory(false)));
        for (int id : new int[]{1, 3, 2}) {
            apply(id);
            selectPalette(id);
            if (id != 2) {
                for (String key : new String[]{"windowBackgroundWhite", "actionBarDefault", "dialogBackground",
                        "chat_messagePanelBackground"}) {
                    attempt(id + "-palette-" + key, () -> main(() -> {
                        Class<?> colors = type(UI + "ActionBar.Theme");
                        int index = colors.getField("key_" + key).getInt(null);
                        int stored = (Integer) colors.getMethod("getCurrentColor", int.class).invoke(null, index);
                        require(stored != 0 && stored == (Integer) colors.getMethod("getColor", int.class).invoke(null, index));
                    }));
                }
            }
            liveScreens(id);
        }
    }

    private void liveScreens(int id) {
        attempt(id + "-palettes", () -> screen(id, "palettes", "me.s0nd3r.rustgram.core.RustThemePickerActivity", null));
        attempt(id + "-dialog", () -> modal(id, false));
        attempt(id + "-bottom-sheet", () -> modal(id, true));
        attempt(id + "-dialogs", () -> conversation(id, false));
        attempt(id + "-chat", () -> conversation(id, true));
        if (id == 3) {
            attempt("3-appearance-nested", () -> screen(3, "appearance-nested", PREFS + "AppearancePreferencesEntry", null));
            attempt("3-material-variants", this::materialVariants);
        }
    }

    private void runDarkScreens() throws Exception {
        mark("dark-theme");
        Class<?> colors = type(UI + "ActionBar.Theme");
        var active = colors.getMethod("getActiveTheme");
        var applyTheme = colors.getMethod("applyTheme", type(UI + "ActionBar.Theme$ThemeInfo"), boolean.class, boolean.class);
        Object[] original = new Object[1];
        main(() -> {
            original[0] = active.invoke(null);
            require(original[0] != null);
        });
        try {
            main(() -> {
                // Use the built-in night slot so applyUiStyle also treats it as night.
                Object night = colors.getMethod("getCurrentNightTheme").invoke(null);
                require(night != null && night == colors.getMethod("getTheme", String.class).invoke(null, "Dark Blue"));
                applyTheme.invoke(null, night, false, true);
                require(active.invoke(null) == night);
            });
            darkPass = true;
            for (int id : new int[]{1, 3, 2}) {
                apply(id);
                // Verify restoration before any explicit selection could hide a lost palette.
                checkPalette(id);
                selectPalette(id);
                attempt(id + "-settings", () -> capture(id + "-settings", settings));
                Bundle profile = new Bundle();
                profile.putLong("user_id", ADA);
                attempt(id + "-profile", () -> screen(id, "profile", UI + "ProfileActivity", profile));
                liveScreens(id);
            }
        } finally {
            darkPass = false;
            main(() -> {
                // Transient application leaves the day slot and saved theme untouched.
                applyTheme.invoke(null, original[0], false, true);
                require(active.invoke(null) == original[0]);
            });
        }
    }

    private void attempt(String name, Step step) {
        if (darkPass) name = "dark-" + name;
        mark(name);
        try {
            step.run();
        } catch (Exception | AssertionError failure) {
            Throwable root = failure;
            while (root.getCause() != null) root = root.getCause();
            missing.add(name);
            mark(name + "-missing-" + root.getClass().getSimpleName()
                    + (root instanceof ProbeFailure ? "-" + root.getMessage() : ""));
        }
    }

    // Disposable, disconnected AVD only. Queue already-read messages before opening chat.
    private void seedHistory(boolean extra) throws Exception {
        Class<?> storage = type(MESSENGER + "MessagesStorage");
        Class<?> controller = type(MESSENGER + "MessagesController");
        Class<?> wrapper = type(MESSENGER + "MessageObject");
        Object db = storage.getMethod("getInstance", int.class).invoke(null, 0);
        Object mc = controller.getMethod("getInstance", int.class).invoke(null, 0);
        String[] exchange = {"Still free this evening?", "I found a quiet place by the river with a terrace.",
                "Sounds good!", "My train arrives at six. Can we meet at the station by the main entrance?",
                "Sure.", "Буду ждать у больших часов рядом с главным входом на вокзал 🕕 Если задержишься, напиши 😊",
                "Perfect", "See you there!"};
        int now = (int) (System.currentTimeMillis() / 1000) - 60;
        Object self = type(TL + "TL_peerUser").getConstructor().newInstance(); // No signed-in user, id 0.
        String[] more = {"Eva", "Felix", "Grace", "Hugo", "Iris", "Jonas", "Kai", "Lena", "Marco", "Nora", "Owen", "Pia"};
        for (int i = extra ? NAMES.length : 0; i < NAMES.length + (extra ? more.length : 0); i++) {
            long uid = ADA + i;
            if (extra) {
                Object user = type(TL + "TL_user").getConstructor().newInstance();
                set(user, "id", uid);
                set(user, "first_name", more[i - NAMES.length]);
                set(user, "last_name", "River");
                controller.getMethod("putUser", type(TL + "User"), boolean.class).invoke(mc, user, true);
            }
            int baseId = 901 - i;
            Object peer = type(TL + "TL_peerUser").getConstructor().newInstance();
            set(peer, "user_id", uid);
            String[] texts = i == 0 ? exchange : new String[]{i % 2 == 0 ? "See you this evening!" : "The photos are ready."};
            ArrayList<Object> messages = new ArrayList<>(), rows = new ArrayList<>();
            for (int j = 0; j < texts.length; j++) {
                boolean out = (j / 2) % 2 == 1;
                Object message = type(TL + "TL_message").getConstructor().newInstance();
                set(message, "id", baseId + j);
                set(message, "flags", (1 << 8) | (out ? 2 : 0)); // from_id, out
                set(message, "out", out);
                set(message, "unread", false);
                set(message, "media_unread", false);
                set(message, "send_state", 0);
                set(message, "dialog_id", uid);
                set(message, "from_id", out ? self : peer);
                set(message, "peer_id", peer);
                set(message, "date", now - i * 3600 - (texts.length - 1 - j) * 30);
                set(message, "message", texts[j]);
                messages.add(message);
                rows.add(wrapper.getConstructor(int.class, type(TL + "Message"), boolean.class, boolean.class)
                        .newInstance(0, message, false, false));
            }
            storage.getMethod("putMessages", ArrayList.class, boolean.class, boolean.class, boolean.class,
                    int.class, int.class, long.class).invoke(db, messages, true, true, false, 0, 0, 0L);
            int lastId = baseId + messages.size() - 1;
            storage.getMethod("processPendingRead", long.class, int.class, int.class, int.class)
                    .invoke(db, uid, lastId, lastId, 0);
            controller.getMethod("updateInterfaceWithMessages", long.class, ArrayList.class, int.class)
                    .invoke(mc, uid, rows, 0);
        }
    }

    private void modal(int id, boolean sheet) throws Exception {
        String name = id + (sheet ? "-bottom-sheet" : "-dialog");
        CharSequence[] entries = {"View profile", "Mute notifications", "Archive chat"};
        if (id != 2) {
            View[] host = new View[1];
            try {
                main(() -> {
                    int count = content.getChildCount();
                    require((Boolean) type("me.s0nd3r.rustgram.design.InterfaceStyle").getMethod("choices",
                            Context.class, String.class, List.class, List.class, int.class, boolean.class, IntConsumer.class)
                            .invoke(null, activity, "Ada River", List.of(entries), null, 1, sheet, (IntConsumer) index -> {}));
                    require(content.getChildCount() == count + 1);
                    host[0] = content.getChildAt(count);
                });
                capture(name, settings);
                main(() -> require(host[0].isShown() && host[0].getParent() == content && !content.hasWindowFocus()));
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                settle();
                main(() -> require(host[0].getParent() == null && !host[0].isAttachedToWindow() && content.hasWindowFocus()));
            } finally {
                main(() -> { if (host[0] != null && host[0].getParent() == content) content.removeView(host[0]); });
            }
            checkState(id, settings);
            return;
        }
        Dialog[] window = new Dialog[1];
        try {
            main(() -> {
                Class<?> builder = type(UI + "ActionBar." + (sheet ? "BottomSheet" : "AlertDialog") + "$Builder");
                Object b = sheet ? builder.getConstructor(Context.class, boolean.class).newInstance(activity, true)
                        : builder.getConstructor(Context.class).newInstance(activity);
                builder.getMethod("setTitle", CharSequence.class).invoke(b, "Ada River");
                builder.getMethod("setItems", CharSequence[].class, DialogInterface.OnClickListener.class)
                        .invoke(b, entries, null);
                window[0] = (Dialog) builder.getMethod("create").invoke(b);
                window[0].show();
            });
            capture(name, settings);
            main(() -> require(window[0].isShowing() && window[0].getWindow().getDecorView().hasWindowFocus()));
        } finally {
            main(() -> { if (window[0] != null) window[0].dismiss(); });
            settle();
            main(() -> require(window[0] == null || !window[0].isShowing()));
        }
    }

    private void conversation(int id, boolean chat) throws Exception {
        conversation(id, chat, id + (chat ? "-chat" : "-dialogs"));
    }

    private void conversation(int id, boolean chat, String name) throws Exception {
        Object[] page = new Object[1], fragment = new Object[1];
        List<Step> restoreTabs = new ArrayList<>();
        try {
            main(() -> {
                if (chat) {
                    Bundle args = new Bundle();
                    args.putLong("user_id", ADA);
                    page[0] = fragment[0] = type(UI + "ChatActivity").getConstructor(Bundle.class).newInstance(args);
                } else {
                    Class<?> tabs = type(UI + "MainTabsActivity");
                    page[0] = tabs.getConstructor().newInstance();
                    fragment[0] = tabs.getMethod("prepareDialogsActivity", Bundle.class).invoke(page[0], new Bundle());
                }
                present(page[0]);
                if (!chat) {
                    checkOffline();
                    Object[] tabs = (Object[]) type(UI + "MainTabsActivity").getField("tabs").get(page[0]);
                    if (tabs == null || tabs.length == 0) return;
                    var image = type(UI + "Components.glass.GlassTabView").getMethod("getBackupImageView");
                    for (Object tab : tabs) {
                        if (tab == null) continue;
                        Object avatar = image.invoke(tab);
                        if (avatar != null) restoreTabs.add(bindAvatar(avatar));
                    }
                }
            });
            boolean ready = !chat || awaitHistory(page[0]);
            // Always save the diagnostic frame, even if history arrives during capture's settle().
            capture(name, page[0]);
            if ("1-dialogs-blur".equals(name)) compareBackdrop(page[0], fragment[0]);
            if (!ready) throw new java.util.concurrent.TimeoutException();
            main(() -> {
                View root = (View) base.getMethod("getFragmentView").invoke(fragment[0]);
                require(root != null && root.hasWindowFocus());
                require(hasAdaRows(root, chat));
                if (chat) bounds("input", find(root, type(UI + "Components.ChatActivityEnterView")));
            });
            if ("3-chat".equals(name)) {
                attempt("3-chat-overflow", () -> chatOverflow(page[0]));
                attempt("3-chat-attachment", () -> chatAttachment(page[0]));
            }
        } finally {
            main(() -> {
                try {
                    for (Step restore : restoreTabs) restore.run();
                } finally {
                    if (page[0] != null && top() == page[0]) {
                        require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page[0], false));
                    }
                }
            });
            settle();
            checkState(id, settings);
        }
    }

    private void chatOverflow(Object chat) throws Exception {
        Class<?> item = type(UI + "ActionBar.ActionBarMenuItem");
        var showing = item.getMethod("isSubMenuShowing");
        View[] header = new View[1];
        try {
            main(() -> {
                checkOffline();
                require(top() == chat && content.hasWindowFocus());
                header[0] = (View) type(UI + "ChatActivity").getMethod("getHeaderItem").invoke(chat);
                View anchor = header[0];
                if (!anchor.isShown()) {
                    Object avatar = type(UI + "ChatActivity").getMethod("getAvatarContainer").invoke(chat);
                    anchor = (View) type(UI + "Components.ChatAvatarContainer").getMethod("getAvatarImageView").invoke(avatar);
                }
                bounds("overflow-anchor", anchor);
                require(!(Boolean) showing.invoke(header[0]));
                require(anchor.performClick());
            });
            capture("3-chat-overflow", chat);
            main(() -> {
                if (!(Boolean) showing.invoke(header[0])) throw new ProbeFailure("overflow-not-showing");
            });
        } finally {
            main(() -> {
                if (header[0] != null && (Boolean) showing.invoke(header[0])) item.getMethod("closeSubMenu").invoke(header[0]);
            });
            settle();
        }
        main(() -> require(!(Boolean) showing.invoke(header[0]) && content.hasWindowFocus()));
        checkState(3, chat);
    }

    private void guardMedia() throws Exception {
        checkOffline();
        for (String permission : new String[]{"CAMERA", "READ_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES",
                "READ_MEDIA_VIDEO", "READ_MEDIA_VISUAL_USER_SELECTED", "READ_MEDIA_AUDIO", "RECORD_AUDIO"}) {
            if (activity.checkSelfPermission("android.permission." + permission) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                throw new ProbeFailure("media-permission-" + permission);
        }
    }

    private void chatAttachment(Object chat) throws Exception {
        Class<?> cls = type(UI + "ChatActivity");
        var open = cls.getDeclaredMethod("openAttachMenu");
        open.setAccessible(true);
        Field alert = cls.getField("chatAttachAlert");
        Field camera = type(MESSENGER + "SharedConfig").getField("inappCamera");
        boolean[] previous = new boolean[1];
        main(() -> {
            guardMedia();
            require(top() == chat && content.hasWindowFocus());
            previous[0] = camera.getBoolean(null);
        });
        try {
            main(() -> {
                // Prevent the automatic camera permission request at animation end.
                camera.setBoolean(null, false);
                open.invoke(chat);
            });
            capture("3-chat-attachment", chat);
            main(() -> {
                Dialog sheet = (Dialog) alert.get(chat);
                if (sheet == null || !sheet.isShowing() || !sheet.getWindow().getDecorView().hasWindowFocus())
                    throw new ProbeFailure("attachment-not-focused");
                guardMedia();
            });
        } finally {
            try {
                main(() -> {
                    Dialog sheet = (Dialog) alert.get(chat);
                    if (sheet != null && sheet.isShowing()) sheet.dismiss();
                });
                settle();
            } finally {
                main(() -> {
                    camera.setBoolean(null, previous[0]);
                    require(camera.getBoolean(null) == previous[0]);
                    guardMedia();
                });
            }
        }
        main(() -> require(content.hasWindowFocus() && (alert.get(chat) == null || !((Dialog) alert.get(chat)).isShowing())));
        checkState(3, chat);
    }

    private static Rect screenBounds(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        require(view.isShown() && view.isAttachedToWindow() && view.getAlpha() >= .99f
                && view.getScaleX() == 1f && view.getScaleY() == 1f && view.getRotation() == 0);
        return new Rect(xy[0], xy[1], xy[0] + view.getWidth(), xy[1] + view.getHeight());
    }

    private void compareBackdrop(Object page, Object dialogs) throws Exception {
        mark("blur-differential-geometry");
        Field pagerField = type(UI + "ViewPagerActivity").getDeclaredField("viewPager");
        Field navigation = type(UI + "MainTabsActivity").getDeclaredField("styleNavigation");
        Field capturing = type(UI + "MainTabsActivity").getDeclaredField("miuixCapturing");
        Field frosted = type(UI + "MainTabsActivity").getDeclaredField("iBlur3SourceTabFrosted");
        for (Field field : new Field[]{pagerField, navigation, capturing, frosted}) field.setAccessible(true);
        Object node = frosted.get(page);
        var recording = node.getClass().getMethod("isRecordingCanvas", Canvas.class);
        ViewGroup[] pager = new ViewGroup[1];
        FrameLayout[] wrapper = new FrameLayout[1];
        View[] bar = new View[1];
        Rect source = new Rect(), target = new Rect(), strip = new Rect();
        int[] stateIndex = {0}, draws = new int[2], records = new int[2];
        View[] pattern = new View[1];
        // A transparent witness observes the pager's own draw pass. The actual stimulus
        // is an ordinary page child, so it travels through the same nodes as the chats.
        ColorDrawable witness = new ColorDrawable(Color.TRANSPARENT) {
            @Override public void draw(Canvas canvas) {
                try {
                    if ((Boolean) recording.invoke(node, canvas) && canvas.getClipBounds().contains(getBounds())) {
                        records[stateIndex[0]]++;
                    }
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            }
        };
        main(() -> {
            pager[0] = (ViewGroup) pagerField.get(page);
            Object nav = navigation.get(page);
            bar[0] = (View) nav.getClass().getMethod("getView").invoke(nav);
            ViewGroup parent = (ViewGroup) pager[0].getParent();
            require(parent == bar[0].getParent() && parent.indexOfChild(pager[0]) < parent.indexOfChild(bar[0]));
            source.set(screenBounds(pager[0]));
            target.set(screenBounds(bar[0]));
            require(source.contains(target) && Math.abs(target.height() - dp(65)) <= 1 && target.width() >= dp(240));
            View root = (View) base.getMethod("getFragmentView").invoke(dialogs);
            wrapper[0] = (FrameLayout) root.getParent();
            require(wrapper[0].getParent() == pager[0] && root.isShown());
            strip.set(target);
            strip.top -= dp(72);
            strip.bottom = Math.min(source.bottom, strip.bottom + dp(72));
            require(source.contains(strip) && screenBounds(wrapper[0]).contains(strip));
            witness.setBounds(target.left - source.left, target.top - source.top,
                    target.right - source.left, target.bottom - source.top);
            pattern[0] = new View(activity) {
                private final Paint paint = new Paint();
                @Override protected void onDraw(Canvas canvas) {
                    int state = stateIndex[0];
                    draws[state]++;
                    paint.setColor(state == 0 ? Color.BLACK : Color.WHITE);
                    canvas.drawRect(0, 0, getWidth() / 2, getHeight(), paint);
                    paint.setColor(state == 0 ? Color.WHITE : Color.BLACK);
                    canvas.drawRect(getWidth() / 2, 0, getWidth(), getHeight(), paint);
                }
            };
        });
        int[][] samples = new int[2][6];
        try {
            for (int state = 0; state < 2; state++) {
                int index = state;
                main(() -> {
                    stateIndex[0] = index;
                    if (index == 0) {
                        Rect bounds = screenBounds(wrapper[0]);
                        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(strip.width(), strip.height(),
                                android.view.Gravity.LEFT | android.view.Gravity.TOP);
                        params.leftMargin = strip.left - bounds.left;
                        params.topMargin = strip.top - bounds.top;
                        wrapper[0].addView(pattern[0], params);
                        pager[0].getOverlay().add(witness);
                    }
                    pattern[0].invalidate();
                });
                settle();
                main(() -> require(top() == page && capturing.getBoolean(page) && pagerField.get(page) == pager[0]
                        && strip.equals(screenBounds(pattern[0])) && source.equals(screenBounds(pager[0]))
                        && target.equals(screenBounds(bar[0])) && draws[index] > 0));
                mark("blur-page-" + index + "-draws-" + draws[index] + "-strip-records-" + records[index]);
                sampleBackdrop(target, state, samples[state]);
            }
        } finally {
            main(() -> {
                try { pager[0].getOverlay().remove(witness); }
                finally { wrapper[0].removeView(pattern[0]); }
            });
        }
        // Signed changes must reverse across the edge. A uniform surface has no response,
        // and a plain translucent tint gives the same response near and far from the edge.
        int[] delta = new int[6];
        for (int i = 0; i < delta.length; i++) delta[i] = (samples[1][i] - samples[0][i]) * (i % 2 == 0 ? 1 : -1);
        mark("blur-differential-control-" + delta[0] + "-" + delta[1] + "-far-" + delta[2] + "-" + delta[3]
                + "-near-" + delta[4] + "-" + delta[5]);
        for (int i = 0; i < 2; i++) {
            require(delta[i] >= 180 && delta[2+i] >= 8 && delta[2+i] < delta[i]);
            require(Math.abs(delta[4+i]) * 4 < delta[2+i] * 3);
        }
    }

    private void sampleBackdrop(Rect bar, int state, int[] samples) throws Exception {
        Bitmap shot = getUiAutomation().takeScreenshot();
        require(shot != null);
        Bitmap crop = null;
        try {
            // Include the exposed pager above the divider as a positive control.
            int top = bar.top - dp(32);
            require(bar.left >= 0 && top >= 0 && bar.right <= shot.getWidth() && bar.bottom <= shot.getHeight());
            crop = Bitmap.createBitmap(shot, bar.left, top, bar.width(), bar.bottom - top);
            try (FileOutputStream file = new FileOutputStream(new File(output, "blur-evidence-" + state + ".png"))) {
                require(crop.compress(Bitmap.CompressFormat.PNG, 100, file));
            }
            Bitmap pixels = crop.getConfig() == Bitmap.Config.HARDWARE ? crop.copy(Bitmap.Config.ARGB_8888, false) : crop;
            try {
                // The centered icon + spacer + label take at most 55 of 64 dp. Sample
                // the bottom margin, away from top badges, divider and system insets.
                for (int i = 0; i < samples.length; i++) {
                    int x = pixels.getWidth() / 2 + (i % 2 == 0 ? -1 : 1) * dp(i < 4 ? 80 : 5);
                    int y = i < 2 ? dp(12) : pixels.getHeight() - dp(3);
                    int sum = 0, count = 0;
                    for (int row = y - dp(1); row < y + dp(1); row++) {
                        for (int col = x - dp(2); col < x + dp(2); col++) {
                            int pixel = pixels.getPixel(col, row);
                            sum += Color.red(pixel) + Color.green(pixel) + Color.blue(pixel);
                            count += 3;
                        }
                    }
                    samples[i] = sum / count;
                }
            } finally { if (pixels != null && pixels != crop) pixels.recycle(); }
        } finally {
            if (crop != null && crop != shot) crop.recycle();
            shot.recycle();
        }
    }

    private boolean awaitHistory(Object page) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 12_000;
        boolean[] ready = new boolean[1];
        while (SystemClock.uptimeMillis() < deadline) {
            main(() -> {
                View root = (View) base.getMethod("getFragmentView").invoke(page);
                ready[0] = root != null && root.hasWindowFocus() && hasAdaRows(root, true);
            });
            if (ready[0]) return true;
            SystemClock.sleep(200); // Instrumentation thread only.
        }
        return false;
    }

    private boolean hasAdaRows(View root, boolean chat) throws Exception {
        Class<?> cell = type(UI + "Cells." + (chat ? "ChatMessageCell" : "DialogCell"));
        Map<Integer, Boolean> directions = new HashMap<>();
        return scanAdaRows(root, cell, chat, directions);
    }

    private boolean scanAdaRows(View view, Class<?> cell, boolean chat, Map<Integer, Boolean> directions) throws Exception {
        if (!view.isShown() || view.getAlpha() == 0) return false;
        if (cell.isInstance(view) && view.getGlobalVisibleRect(new Rect())) {
            Object item = chat ? cell.getMethod("getMessageObject").invoke(view) : view;
            if (item == null || (Long) item.getClass().getMethod("getDialogId").invoke(item) != ADA) return false;
            if (!chat) return true;
            int id = (Integer) item.getClass().getMethod("getId").invoke(item);
            if (id > 0) directions.put(id, (Boolean) item.getClass().getMethod("isOutOwner").invoke(item));
            return directions.size() >= 3 && directions.containsValue(true) && directions.containsValue(false);
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (scanAdaRows(group.getChildAt(i), cell, chat, directions)) return true;
            }
        }
        return false;
    }

    // Fresh emulators normally have no saved overrides. Exercise explicit values after screenshots.
    private void checkSavedOverrides() throws Exception {
        mark("seed-overrides");
        Map<String, Object> original = expectedPreferences;
        Map<String, Object> overrides = new HashMap<>();
        overrides.put("AP_CenterChatTitle_v2", true);
        overrides.put("CP_iOSMessageInputField", true);
        overrides.put("CP_UnreadBadgeOnBackButton", false);
        overrides.put("CP_UnreadBadgeOnBackButton_iOS", true);
        overrides.put("CG_NavigationAnimation_v2", 0);
        overrides.put("RG_MotionBlurIntensity", 37);
        overrides.put("RG_CustomAccentArgb_v1", 0xff327451);
        expectedPreferences = new HashMap<>(original);
        expectedPreferences.putAll(overrides);
        try {
            writeOverrides(overrides, overrides);
            require(expectedPreferences.equals(userPreferences()));
            for (int id : new int[]{1, 3, 2}) {
                apply(id);
                mark(id + "-effective-overrides");
                main(() -> {
                    Class<?> chats = type("uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig");
                    Object chat = chats.getField("INSTANCE").get(null);
                    require((Boolean) chats.getMethod("getCenterChatTitle").invoke(chat) == (id != 1));
                    require((Boolean) chats.getMethod("getIOSMessageInputField").invoke(chat) == (id != 1));
                    require(!(Boolean) chats.getMethod("getUnreadBadgeOnBackButton").invoke(chat));
                    require((Boolean) chats.getMethod("getUnreadBadgeOnBackButton_iOS").invoke(chat) == (id != 1));
                    Class<?> core = type("uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig");
                    require((Integer) core.getMethod("getNavigationAnimation").invoke(core.getField("INSTANCE").get(null))
                            == (id == 1 ? 2 : 0));
                });
            }
        } finally {
            expectedPreferences = original;
            writeOverrides(overrides, original);
        }
    }

    private void writeOverrides(Map<String, Object> keys, Map<String, Object> values) {
        SharedPreferences.Editor edit = config.edit();
        for (String key : keys.keySet()) {
            Object value = values.get(key);
            if (value == null) edit.remove(key);
            else if (value instanceof String) edit.putString(key, (String) value);
            else if (value instanceof Boolean) edit.putBoolean(key, (Boolean) value);
            else edit.putInt(key, (Integer) value);
        }
        require(edit.commit());
    }

    private Map<String, Object> userPreferences() {
        Map<String, ?> values = config.getAll();
        Map<String, Object> snapshot = new HashMap<>();
        for (String key : USER_KEYS) {
            if (values.containsKey(key)) snapshot.put(key, values.get(key));
        }
        for (String key : PALETTE_KEYS) {
            if (values.containsKey(key)) snapshot.put(key, values.get(key));
        }
        return snapshot;
    }

    private void apply(int id) throws Exception {
        mark(id + "-switch");
        main(() -> theme.getMethod("applyUiStyle", int.class, base).invoke(null, id, settings));
        settle();
        checkState(id, settings);
    }

    private int currentStyle() throws Exception {
        return (Integer) type("me.s0nd3r.rustgram.design.InterfaceStyle").getMethod("current").invoke(null);
    }

    private void checkState(int id, Object page) throws Exception {
        main(() -> require(currentStyle() == id && top() == page &&
                ((View) base.getMethod("getFragmentView").invoke(page)).isShown()));
        mark(id + "-saved-style");
        require(config.getInt(STYLE, -1) == id);
        mark(id + "-user-preferences");
        require(expectedPreferences.equals(userPreferences()));
    }

    private void screen(int id, String name, String className, Bundle args) throws Exception {
        screen(id, name, className, args, settings);
    }

    private void screen(int id, String name, String className, Bundle args, Object parent) throws Exception {
        mark(id + "-" + name);
        Class<?> cls = type(className);
        Object[] page = new Object[1];
        main(() -> {
            page[0] = args == null ? cls.getConstructor().newInstance() : cls.getConstructor(Bundle.class).newInstance(args);
            if (name.equals("search")) cls.getMethod("setInitialSearchString", String.class).invoke(page[0], "Ada");
            present(page[0]);
        });
        try {
            if (name.equals("profile")) settle(); // Let the tab strip finish animating its clipping bounds.
            capture(id + "-" + name, page[0]);
            if (name.equals("appearance") && id != 2) composePicker(id, page[0]);
            if (name.equals("appearance-nested")) {
                attempt("3-appearance-tabs", () -> screen(id, "appearance-tabs", PREFS + "tabs.MainTabsPreferencesEntry", null, page[0]));
                attempt("3-appearance-messages", () -> screen(id, "appearance-messages", PREFS + "MessagesAndProfilesPreferencesEntry", null, page[0]));
            }
            mark(id + "-return-" + name);
        } finally {
            main(() -> {
                require(top() == page[0]);
                require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page[0], false));
            });
            settle();
            checkState(id, parent);
        }
    }

    private void composePicker(int id, Object page) throws Exception {
        mark(id + "-compose-picker");
        View[] host = new View[1];
        main(() -> {
            int children = content.getChildCount();
            theme.getMethod("showUiStyleDialog", base, View.class, Runnable.class).invoke(null, page, null, null);
            require(content.getChildCount() == children + 1);
            host[0] = content.getChildAt(children);
        });
        capture(stage, page);
        main(() -> require(host[0].isShown() && host[0].getParent() == content));
        mark(id + "-dismiss-picker");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        settle();
        main(() -> require(host[0].getParent() == null && !host[0].isAttachedToWindow()));
        checkState(id, page);
    }

    private Object top() throws Exception {
        return activity.getClass().getMethod("getLastFragment").invoke(null);
    }

    private void present(Object page) throws Exception {
        require((Boolean) activity.getClass().getMethod("presentFragment", base, boolean.class, boolean.class)
                .invoke(activity, page, false, true));
    }

    // Populate the in-memory contact indexes only. No UserConfig, login or storage writes.
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void seedContacts() throws Exception {
        Class<?> messages = type("org.telegram.messenger.MessagesController");
        Class<?> contacts = type("org.telegram.messenger.ContactsController");
        Object mc = messages.getMethod("getInstance", int.class).invoke(null, 0);
        Object cc = contacts.getMethod("getInstance", int.class).invoke(null, 0);
        for (int i = 0; i < NAMES.length; i++) {
            long id = 800001L + i;
            String section = NAMES[i].substring(0, 1);
            Object user = type(TL + "TL_user").getConstructor().newInstance();
            set(user, "id", id);
            set(user, "first_name", NAMES[i]);
            set(user, "last_name", "River");
            set(user, "contact", true);
            messages.getMethod("putUser", type(TL + "User"), boolean.class).invoke(mc, user, true);
            Object contact = type(TL + "TL_contact").getConstructor().newInstance();
            set(contact, "user_id", id);
            ((List) contacts.getField("contacts").get(cc)).add(contact);
            ((Map) contacts.getField("contactsDict").get(cc)).put(id, contact);
            ((List) contacts.getField("sortedUsersSectionsArray").get(cc)).add(section);
            ArrayList<Object> group = new ArrayList<>();
            group.add(contact);
            ((Map) contacts.getField("usersSectionsDict").get(cc)).put(section, group);
        }
    }

    private void attachCells() throws Exception {
        // The offline fixture bypasses DialogsActivity, which normally loads message drawables.
        type(UI + "ActionBar.Theme").getMethod("createChatResources", Context.class, boolean.class)
                .invoke(null, activity, false);
        cells = new LinearLayout(activity);
        cells.setOrientation(LinearLayout.VERTICAL);
        cells.setBackgroundColor(0xffffffff);
        cells.setPadding(0, dp(36), 0, 0);
        Class<?> dialog = type(UI + "Cells.DialogCell");
        Class<?> data = type(UI + "Cells.DialogCell$CustomDialog");
        for (int i = 0; i < NAMES.length; i++) {
            Object row = data.getConstructor().newInstance();
            set(row, "name", NAMES[i] + " River");
            set(row, "message", i % 2 == 0 ? "See you this evening!" : "The photos are ready.");
            set(row, "id", 800001 + i);
            set(row, "date", (int) (System.currentTimeMillis() / 1000) - i * 3600);
            set(row, "unread_count", i);
            View view = (View) dialog.getConstructor(type(UI + "DialogsActivity"), Context.class, boolean.class, boolean.class)
                    .newInstance(null, activity, false, false);
            dialog.getMethod("setDialog", data).invoke(view, row);
            cells.addView(view, -1, -2);
        }
        Object layout = activity.getClass().getMethod("getActionBarLayout").invoke(activity);
        cells.addView((View) type(UI + "Cells.ThemePreviewMessagesCell")
                .getConstructor(Context.class, type(UI + "ActionBar.INavigationLayout"), int.class)
                .newInstance(activity, layout, 0), -1, -2);
        View input = (View) type(PREFS + "cells.ChatInputPreviewView")
                .getConstructor(Context.class, base, type(UI + "ActionBar.Theme$ResourcesProvider"))
                .newInstance(activity, settings, null);
        cells.addView(input, -1, dp(72));
        content.addView(cells, -1, -1);
        Class<?> enter = type(UI + "Components.ChatActivityEnterView");
        editor = find(input, enter);
        enter.getMethod("setFieldText", CharSequence.class).invoke(editor, DRAFT);
    }

    // The first pass is iOS. Compare both Material passes and the iOS return to it.
    private void checkBounds(Map<String, Rect> ios) throws Exception {
        Map<String, Rect> current = new LinkedHashMap<>();
        collectRows(current, cells, type(UI + "Cells.DialogCell"), NAMES.length);
        collectRows(current, (ViewGroup) find(cells, type(UI + "Cells.ThemePreviewMessagesCell")),
                type(UI + "Cells.ChatMessageCell"), 2);
        View field = (View) type(UI + "Components.ChatActivityEnterView").getMethod("getEditField").invoke(editor);
        current.put("draft", bounds("draft", field));
        if (ios.isEmpty()) {
            ios.putAll(current);
            return;
        }
        int tolerance = dp(1);
        for (String key : ios.keySet()) {
            Rect a = ios.get(key), b = current.get(key);
            if (Math.abs(a.left - b.left) > tolerance || Math.abs(a.top - b.top) > tolerance
                    || Math.abs(a.right - b.right) > tolerance || Math.abs(a.bottom - b.bottom) > tolerance) {
                throw new ProbeFailure(key + " ios=" + a.toShortString() + " actual=" + b.toShortString()
                        + " tolerance=" + tolerance + "px");
            }
        }
    }

    private static void collectRows(Map<String, Rect> rows, ViewGroup parent, Class<?> type, int expected) {
        int count = 0;
        for (int i = 0; parent != null && i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (!type.isInstance(child)) continue;
            String key = type.getSimpleName() + "[" + count++ + "]";
            rows.put(key, bounds(key, child));
        }
        if (count != expected) throw new ProbeFailure(type.getSimpleName() + " expected=" + expected + " found=" + count);
    }

    private static Rect bounds(String key, View view) {
        if (view == null || !view.isShown() || view.getWidth() <= 0 || view.getHeight() <= 0) {
            throw new ProbeFailure(key + " missing, hidden or empty");
        }
        int[] xy = new int[2];
        view.getLocationInWindow(xy);
        return new Rect(xy[0], xy[1], xy[0] + view.getWidth(), xy[1] + view.getHeight());
    }

    private static View find(View v, Class<?> target) {
        if (target.isInstance(v)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), target);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void capture(String name, Object expected) throws Exception {
        if (name.endsWith("-settings")) main(this::bindHeader);
        if (darkPass) name = "dark-" + name;
        mark(name);
        settle();
        main(() -> require(top() == expected && ((View) base.getMethod("getFragmentView").invoke(expected)).isShown()));
        if (darkPass) main(() -> require((Boolean) type(UI + "ActionBar.Theme").getMethod("isCurrentThemeDark").invoke(null)));
        if ("1-dialogs-blur".equals(name)) {
            main(() -> {
                Class<?> lite = type(MESSENGER + "LiteMode");
                int flag = lite.getField("FLAG_CHAT_BLUR").getInt(null);
                int high = type(MESSENGER + "SharedConfig").getField("PERFORMANCE_CLASS_HIGH").getInt(null);
                verifyBlurPrerequisites(lite, flag, high, "frame");
                Field capturing = type(UI + "MainTabsActivity").getDeclaredField("miuixCapturing");
                capturing.setAccessible(true);
                boolean result = capturing.getBoolean(expected);
                mark("1-dialogs-blur-miuix-capturing-" + result);
                require(result);
            });
        }
        Bitmap image = getUiAutomation().takeScreenshot();
        if (image == null) throw new ProbeFailure("no screenshot");
        try (FileOutputStream file = new FileOutputStream(new File(output, name + ".png"))) {
            require(image.compress(Bitmap.CompressFormat.PNG, 100, file));
            checkScreenshot(image);
        } finally { image.recycle(); }
    }

    private static void checkScreenshot(Bitmap image) {
        Bitmap pixels = image.getConfig() == Bitmap.Config.HARDWARE
                ? image.copy(Bitmap.Config.ARGB_8888, false) : image;
        if (pixels == null) throw new ProbeFailure("unreadable screenshot");
        try {
            // Sample inside system bars. Look for horizontal contrast without assuming a palette.
            int w = pixels.getWidth(), h = pixels.getHeight();
            int[] row = new int[w];
            int edges = 0;
            for (int y = h / 12; y < h - h / 12; y += Math.max(1, h / 240)) {
                pixels.getPixels(row, 0, w, 0, y, w, 1);
                for (int x = Math.max(1, w / 24); x < w - w / 24; x++) {
                    int a = row[x - 1], b = row[x];
                    if (Math.abs(Color.red(a) - Color.red(b)) > 16 || Math.abs(Color.green(a) - Color.green(b)) > 16
                            || Math.abs(Color.blue(a) - Color.blue(b)) > 16) {
                        if (++edges >= 8) return;
                    }
                }
            }
            throw new ProbeFailure("blank screenshot " + w + "x" + h + " edges=" + edges);
        } finally {
            if (pixels != image) pixels.recycle();
        }
    }

    private static final class ProbeFailure extends AssertionError {
        ProbeFailure(String detail) { super(detail); }
    }

    private Class<?> type(String name) throws Exception { return getTargetContext().getClassLoader().loadClass(name); }
    private void mark(String next) {
        stage = next;
        Bundle progress = new Bundle();
        progress.putString("stage", next);
        sendStatus(1, progress);
    }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
    private static void set(Object target, String field, Object value) throws Exception {
        target.getClass().getField(field).set(target, value);
    }
    private static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    private void settle() throws Exception {
        SystemClock.sleep(1100);
        main(() -> require(!activity.isDestroyed() && !activity.isFinishing()));
    }
    private interface Step { void run() throws Exception; }
    private void main(Step step) throws Exception {
        FutureTask<Void> work = new FutureTask<>(() -> { step.run(); return null; });
        require(new Handler(Looper.getMainLooper()).post(work));
        work.get(30, TimeUnit.SECONDS);
    }
}
