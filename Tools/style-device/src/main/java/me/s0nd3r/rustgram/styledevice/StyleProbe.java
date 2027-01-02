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
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import org.json.JSONArray;
import org.json.JSONObject;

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
            "RG_CustomFont_v3", "RG_EmojiPack",
            "RG_AvatarShape_v2", "RG_MotionBlurType", "RG_MotionBlurIntensity"
    };
    private static final String[] NAMES = {"Ada", "Bruno", "Clara", "Daniel"};
    private Activity activity;
    private final CountDownLatch resumed = new CountDownLatch(1);
    private Class<?> base, theme;
    private Object settings;
    private static final String LOCAL_NAME = "Alex Morgan";
    private Object localUser;
    private boolean offlineSelfActive; // Main-thread only; disposable, firewalled AVD fixture.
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
    private String failureStage;
    private int incomingId = 20000;
    private int qaLane, qaStyle = 2, qaPass;
    private boolean settingsOnly;
    private boolean iosImportsOnly;
    private boolean pluginsOnly;
    private boolean glassMotionOnly;
    private String argumentFailure;
    private long qaStarted;

    // A standalone instrumentation APK controls the disposable AVD. There is no
    // launcher, test account or debug command handler in the production client.
    private boolean stress;
    private boolean baseline;
    private boolean iosLangFixture;
    private boolean iosThemeFixture;
    private static final String STARS = "org.telegram.tgnet.tl.TL_stars$";
    private static final String APPEARANCE = "uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig";
    private static final String RV = "androidx.recyclerview.widget.RecyclerView";
    private byte[] fixturePreview;
    private final Object[] stickerDocs = new Object[5];

    private void sync(String op, String name, int... coords) throws Exception {
        mark("avd-" + op + "-" + name);
        File temp = new File(output, "pending"), ready = new File(output, "ready");
        try (PrintWriter pw = new PrintWriter(temp)) {
            pw.print(op + " " + name);
            for (int pos : coords) pw.print(" " + pos);
        }
        require(temp.renameTo(ready));
        File ack = new File(output, "ack-" + op + "-" + name);
        long deadline = SystemClock.uptimeMillis() + 100_000;
        while (!ack.exists()) {
            if (SystemClock.uptimeMillis() > deadline) throw new ProbeFailure("No host acknowledgement at " + stage);
            SystemClock.sleep(70);
        }
    }

    // Shell input swipe can be delivered as a tap when the software renderer
    // stalls longer than the gesture. Dispatch every MOVE through the real
    // activity on its main thread. Do not call scrollTo or mutate the slider.
    private void dragWindow(float x1, float y1, float x2, float y2, int duration) throws Exception {
        final long[] down = new long[1];
        for (int i = 0; i <= 8; i++) {
            final int step = i;
            if (step > 0) {
                long wait = down[0] + (duration * step) / 8 - SystemClock.uptimeMillis();
                if (wait > 0) SystemClock.sleep(wait);
            }
            main(() -> {
                long time = SystemClock.uptimeMillis();
                if (step == 0) down[0] = time;
                float mix = step / 8f;
                int action = step == 0 ? MotionEvent.ACTION_DOWN : step == 8 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                MotionEvent input = MotionEvent.obtain(down[0], time, action, x1 + mix * (x2 - x1), y1 + mix * (y2 - y1), 0);
                input.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                try { activity.dispatchTouchEvent(input); } finally { input.recycle(); }
            });
        }
    }

    private void stressScroll(Object expected, String scenario) throws Exception {
        View decor = activity.getWindow().getDecorView();
        float x = decor.getWidth() * .64f, low = decor.getHeight() * .78f, high = decor.getHeight() * .26f;
        for (int i = 1; i <= 3; i++) {
            main(() -> require(top() == expected));
            String name = scenario + "-" + i;
            sync("start", name);
            for (int j = 0; j < 12; j++) {
                dragWindow(x, j < 6 ? low : high, x, j < 6 ? high : low, 200);
                main(() -> require(top() == expected));
            }
            sync("end", name);
        }
    }

    private void stressClose(Object page) throws Exception {
        main(() -> {
            require(top() == page);
            require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page, true));
        });
        awaitNavigationIdle("exit");
        main(() -> require(top() != page));
    }

    private Object screen(String cls, Class<?> argType, Object arg) throws Exception {
        Object[] page = new Object[1];
        main(() -> {
            page[0] = argType == null ? type(cls).getConstructor().newInstance()
                    : type(cls).getConstructor(argType).newInstance(arg);
            present(page[0]);
        });
        awaitNavigationIdle("enter");
        main(() -> require(top() == page[0]));
        return page[0];
    }

    private void stressChat() throws Exception {
        Object[] page = new Object[2];
        main(() -> {
            Class<?> tabs = type(UI + "MainTabsActivity");
            page[0] = tabs.getConstructor().newInstance();
            page[1] = tabs.getMethod("prepareDialogsActivity", Bundle.class).invoke(page[0], new Bundle());
            present(page[0]);
        });
        settle();
        main(() -> require(hasAdaRows((View) base.getMethod("getFragmentView").invoke(page[1]), false)));
        sync("snapshot", "dialogs-initial");
        stressScroll(page[0], "dialogs");
        for (int round = 0; round <= 3; round++) {
            if (round > 0) sync("start", "chat-" + round);
            for (int k = 0; k < (round == 0 ? 1 : 5); k++) {
                Bundle args = new Bundle();
                args.putLong("user_id", ADA);
                Object chat = screen(UI + "ChatActivity", Bundle.class, args);
                require(awaitHistory(chat));
                if (round == 0) {
                    sync("snapshot", "chat-media");
                    stressScroll(chat, "chat-scroll");
                }
                SystemClock.sleep(175);
                stressClose(chat);
                SystemClock.sleep(160);
            }
            if (round > 0) sync("end", "chat-" + round);
        }
        stressClose(page[0]);
    }

    private void stressThemes() throws Exception {
        Object page = screen(UI + "ThemeActivity", int.class, 0);
        settle();
        sync("snapshot", "theme-initial");
        stressScroll(page, "themes");
        for (int i = 1; i <= 3; i++) {
            sync("start", "switch-" + i);
            for (String id : new String[]{"ios_coral", "ios_graphite", "ios_lavender", "ios_blue"}) {
                main(() -> theme.getMethod("applyColorScheme", String.class, base, View.class, boolean.class)
                        .invoke(null, id, page, null, false));
                SystemClock.sleep(540);
                main(() -> require(top() == page && id.equals(theme.getMethod("selectedPickerId").invoke(null))));
            }
            sync("end", "switch-" + i);
        }
        for (int i = 1; i <= 3; i++) {
            final int attempt = i;
            mark("radius-prepare-" + i);
            int[] coords = new int[3];
            main(() -> {
                int position = (int) field(page, "bubbleRadiusRow");
                require(position >= 0);
                type(RV).getMethod("scrollToPosition", int.class).invoke(field(page, "listView"), position);
            });
            settle();
            // Keep the thumb near the same screen coordinate even when the row
            // moved between versions. Re-read bounds after scrolling and layout.
            main(() -> {
                View list = (View) field(page, "listView");
                Object holder = type(RV).getMethod("findViewHolderForAdapterPosition", int.class)
                        .invoke(list, (int) field(page, "bubbleRadiusRow"));
                Object row = type(RV + "$ViewHolder").getField("itemView").get(holder);
                // Both APKs use a single child. Its private field can move or be renamed by R8.
                require(row instanceof ViewGroup && ((ViewGroup) row).getChildCount() == 1);
                View bar = ((ViewGroup) row).getChildAt(0);
                int[] location = new int[2];
                bar.getLocationOnScreen(location);
                int target = Math.round(activity.getWindow().getDecorView().getHeight() * .47f);
                int dy = location[1] + bar.getHeight() / 2 - target;
                if (Math.abs(dy) > dp(3)) list.scrollBy(0, dy);
            });
            settle();
            main(() -> {
                Object holder = type(RV).getMethod("findViewHolderForAdapterPosition", int.class)
                        .invoke(field(page, "listView"), (int) field(page, "bubbleRadiusRow"));
                Object row = type(RV + "$ViewHolder").getField("itemView").get(holder);
                // Both APKs use a single child. Its private field can move or be renamed by R8.
                require(row instanceof ViewGroup && ((ViewGroup) row).getChildCount() == 1);
                View bar = ((ViewGroup) row).getChildAt(0);
                Rect rect = new Rect();
                require(bar.getGlobalVisibleRect(rect) && rect.width() > dp(90));
                require(top() == page && bar.isShown() && rect.height() >= dp(20));
                // The left edge is reserved for Telegram’s back gesture.
                coords[0] = rect.left + dp(84);
                coords[1] = rect.centerY();
                coords[2] = rect.right - dp(attempt == 2 ? 155 : 40);
            });
            int before = type(MESSENGER + "SharedConfig").getField("bubbleRadius").getInt(null);
            mark("slider-" + coords[0] + "-" + coords[1] + "-" + coords[2]);
            if (i == 1) sync("snapshot", "radius-ready");
            sync("start", "radius-" + i);
            for (int j = 0; j < 7; j++) {
                dragWindow(coords[j % 2 == 0 ? 0 : 2], coords[1], coords[j % 2 == 0 ? 2 : 0], coords[1], 320);
            }
            sync("end", "radius-" + i);
            settle();
            int after = type(MESSENGER + "SharedConfig").getField("bubbleRadius").getInt(null);
            main(() -> require(top() == page));
            mark("radius-" + before + "-to-" + after);
            require(after >= 0 && after <= 24 && after != before);
        }
        if (!baseline) stressUnifiedThemes(page);
        stressClose(page);
    }

    private void stressUnifiedThemes(Object page) throws Exception {
        mark("theme-unified-find");
        final Class<?> previewType = type(UI + "Components.ThemeSmallPreviewView");
        final Class<?> localItemType = type(UI + "DefaultThemesPreviewCell$LocalThemeItem");
        final Field rustPresetId = localItemType.getField("presetId");
        final Class<?> stripType = type(UI + "Components.RecyclerListView");
        final var selectedPickerId = theme.getMethod("selectedPickerId");
        final Object list = field(page, "listView");
        final Class<?> recycler = type(RV);
        final var positionOf = recycler.getMethod("getChildAdapterPosition", View.class);
        final var holderAt = recycler.getMethod("findViewHolderForAdapterPosition", int.class);
        final Field itemView = type(RV + "$ViewHolder").getField("itemView");
        final Class<?> stripCell = type(UI + "DefaultThemesPreviewCell");
        final var holder = new ViewGroup[1];
        final String[] expected = new String[1];
        final Rect cardBounds = new Rect();
        final Rect dragBounds = new Rect();
        final boolean[] forward = new boolean[1];
        final Map<Integer, Integer> before = new HashMap<>();
        final Map<Integer, Integer> after = new HashMap<>();
        main(() -> recycler.getMethod("scrollToPosition", int.class).invoke(list, field(page, "themeListRow2")));
        settle();
        for (int attempt = 0; attempt < 5; attempt++) {
            main(() -> {
                Object rowHolder = holderAt.invoke(list, field(page, "themeListRow2"));
                if (rowHolder == null || !stripCell.isInstance(itemView.get(rowHolder))) {
                    throw new ProbeFailure("ThemeActivity BASIC did not show its native theme row");
                }
                ViewGroup strip = (ViewGroup) fieldFrom(stripCell, itemView.get(rowHolder), "recyclerView");
                Set<View> strips = new HashSet<>();
                collectThemeStrips((View) list, stripType, previewType, strips);
                if (strips.size() != 1 || !strips.contains(strip)) {
                    throw new ProbeFailure("Expected one native theme carousel; found " + strips.size());
                }
                require(strip.getGlobalVisibleRect(dragBounds) && dragBounds.height() >= dp(42));
                holder[0] = strip;
                var items = (List<?>) field(fieldFrom(stripCell, itemView.get(rowHolder), "adapter"), "items");
                int telegramItems = 0;
                var rustItems = new HashSet<String>();
                for (Object item : items) {
                    String id = localItemType.isInstance(item) ? (String) rustPresetId.get(item) : null;
                    if (id == null || id.isEmpty()) telegramItems++;
                    else if (!rustItems.add(id)) throw new ProbeFailure("Duplicate Rust theme in picker: " + id);
                }
                if (telegramItems == 0 || rustItems.size() < 2) {
                    throw new ProbeFailure("Telegram and Rust themes must share one adapter: Telegram="
                            + telegramItems + ", Rust=" + rustItems.size());
                }
                for (Object preset : (List<?>) theme.getMethod("getPickerPresetItems").invoke(null)) {
                    String id = (String) preset.getClass().getMethod("getId").invoke(preset);
                    if (!rustItems.contains(id)) throw new ProbeFailure("Missing Rust theme in shared row: " + id);
                }
                forward[0] = strip.canScrollHorizontally(1);
                require(forward[0] || strip.canScrollHorizontally(-1));
                for (int i = 0; i < strip.getChildCount(); i++) {
                    View card = strip.getChildAt(i);
                    Rect visible = new Rect();
                    if (!previewType.isInstance(card) || !card.getGlobalVisibleRect(visible)
                            || visible.width() < dp(42) || visible.height() < dp(42)) continue;
                    int position = (int) positionOf.invoke(strip, card);
                    if (position < 0 || position >= items.size()) continue;
                    Object item = items.get(position);
                    String id = localItemType.isInstance(item) ? (String) rustPresetId.get(item) : null;
                    if (id == null || id.isEmpty() || id.equals(selectedPickerId.invoke(null))) continue;
                    int[] origin = new int[2];
                    activity.getWindow().getDecorView().getLocationOnScreen(origin);
                    cardBounds.set(visible);
                    cardBounds.offset(origin[0], origin[1]);
                    expected[0] = id;
                    break;
                }
            });
            if (expected[0] != null) break;
            dragThemeStrip(dragBounds, forward[0]);
            settle();
        }
        if (expected[0] == null) throw new ProbeFailure("No selectable Rust theme on the offline AVD");
        sync("tap", "theme-unified-select", cardBounds.centerX(), cardBounds.centerY());
        settle();
        mark("theme-unified-selected-" + expected[0]);
        main(() -> {
            require(top() == page && expected[0].equals(selectedPickerId.invoke(null)));
            Object rowHolder = holderAt.invoke(list, field(page, "themeListRow2"));
            require(rowHolder != null && stripCell.isInstance(itemView.get(rowHolder)));
            ViewGroup strip = holder[0] = (ViewGroup) fieldFrom(stripCell, itemView.get(rowHolder), "recyclerView");
            require(strip.getGlobalVisibleRect(dragBounds) && dragBounds.height() >= dp(42));
            forward[0] = strip.canScrollHorizontally(1);
            require(forward[0] || strip.canScrollHorizontally(-1));
            for (int i = 0; i < strip.getChildCount(); i++) {
                View child = strip.getChildAt(i);
                if (previewType.isInstance(child)) before.put((int) positionOf.invoke(strip, child), child.getLeft());
            }
            require(!before.isEmpty());
        });
        dragThemeStrip(dragBounds, forward[0]);
        settle();
        mark("theme-unified-scrolled");
        main(() -> {
            ViewGroup strip = holder[0];
            require(top() == page && strip.isAttachedToWindow() && expected[0].equals(selectedPickerId.invoke(null)));
            for (int i = 0; i < strip.getChildCount(); i++) {
                View child = strip.getChildAt(i);
                if (previewType.isInstance(child)) after.put((int) positionOf.invoke(strip, child), child.getLeft());
            }
            if (after.isEmpty() || before.equals(after)) throw new ProbeFailure("Horizontal drag did not move the theme cards");
        });
        sync("snapshot", "theme-unified-scrolled");
    }

    private static void collectThemeStrips(View view, Class<?> stripType, Class<?> cardType, Set<View> found) {
        if (!view.isShown()) return;
        if (cardType.isInstance(view) && stripType.isInstance(view.getParent())) {
            found.add((View) view.getParent());
        } else if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                collectThemeStrips(group.getChildAt(i), stripType, cardType, found);
            }
        }
    }

    private void dragThemeStrip(Rect bounds, boolean forward) throws Exception {
        int left = bounds.left + dp(28), right = bounds.right - dp(28);
        require(right - left >= dp(96));
        dragWindow(forward ? right : left, bounds.centerY(), forward ? left : right, bounds.centerY(), 420);
    }

    // Run only from the disposable stress AVD. The host rejects this UID's
    // non-loopback IPv4 and IPv6 traffic before instrumentation starts.
    private void stressRadioRequests() throws Exception {
        if (baseline) {
            stressRadio(true, 1);
            stressRadio(false, 2);
            stressRadio(true, 3);
            stressRadio(false, 4);
            return;
        }
        main(this::checkOffline);
        RadioProbe probe = new RadioProbe();
        probe.cycle(1, true);
        probe.cycle(3, false);
        main(this::checkOffline);
    }

    private final class RadioProbe {
        private final Object cm;
        private final Map<?, ?> callbacks;
        private final java.lang.reflect.Constructor<?> request;
        private final java.lang.reflect.Method stats, send, cancel;
        private static final int LOGIN = 9, QUEUED = 3, RUNNING = 5; // bit 0 is the native lease

        RadioProbe() throws Exception {
            String pkg = "org.telegram.tgnet.";
            Class<?> connections = type(pkg + "ConnectionsManager");
            cm = connections.getMethod("getInstance", int.class).invoke(null, 0);
            callbacks = (Map<?, ?>) field(cm, "requestCallbacks");
            stats = connections.getDeclaredMethod("native_getTransportStats", int.class, int.class);
            stats.setAccessible(true);
            request = type(pkg + "TLRPC$TL_help_getConfig").getConstructor();
            send = connections.getMethod("sendRequest", type(pkg + "TLObject"),
                    type(pkg + "RequestDelegate"), int.class);
            cancel = connections.getMethod("cancelRequest", int.class, boolean.class, Runnable.class);
        }

        // [online, type, socket starts, Java admissions, live leases, token bits,
        //  queued, running, waiting for login, reconnect timers]. Count background
        // work separately. Never assume an empty account has no bootstrap RPCs.
        private long[] read(int token) throws Exception {
            long[] sample = (long[]) stats.invoke(null, 0, token);
            if (sample == null || sample.length != 10) throw new ProbeFailure("No tgnet snapshot");
            return sample;
        }

        private void log(String phase, long[] s) {
            mark("tgnet-" + phase + "-online-" + s[0] + "-type-" + s[1] + "-starts-" + s[2]
                    + "-admitted-" + s[3] + "-live-" + s[4] + "-token-bits-" + s[5]
                    + "-queued-" + s[6] + "-running-" + s[7] + "-login-" + s[8]
                    + "-timers-" + s[9] + "-callbacks-" + callbacks.size());
        }

        private long[] awaitState(int token, int state, boolean online) throws Exception {
            long deadline = SystemClock.uptimeMillis() + 6_000;
            long[] sample;
            do {
                sample = read(token);
                if (sample[0] == (online ? 1 : 0) && sample[5] == state
                        && (token == 0 || callbacks.containsKey(token) == (state != 0))) return sample;
                SystemClock.sleep(100);
            } while (SystemClock.uptimeMillis() < deadline);
            log("timeout", sample);
            throw new ProbeFailure("tgnet did not reach token state " + state + ", online=" + online);
        }

        private void retire(int token, boolean online, String phase) throws Exception {
            CountDownLatch done = new CountDownLatch(1);
            cancel.invoke(cm, token, false, (Runnable) done::countDown);
            if (!done.await(5, TimeUnit.SECONDS)) throw new ProbeFailure("No cancellation callback at " + phase);
            log(phase, awaitState(token, 0, online));
        }

        private void observe(int token, int state, long[] before, boolean online, int index) throws Exception {
            stressRadio(online, index);
            long[] first = awaitState(token, state, online);
            log("start-" + index, first);
            long start = SystemClock.uptimeMillis();
            long lastType = first[1];
            int changes = 0;
            long[] s;
            do {
                SystemClock.sleep(250);
                s = read(token);
                if (s[1] != lastType) { changes++; lastType = s[1]; }
                if (s[0] != (online ? 1 : 0) || (s[5] != state && !(state == QUEUED && s[5] == RUNNING))
                        || !callbacks.containsKey(token)) {
                    log("lost-" + index, s);
                    throw new ProbeFailure("tgnet dropped fixture or network at transition " + index);
                }
                if (!online && (s[2] != first[2] || s[9] != 0)) {
                    log("offline-retry-" + index, s);
                    throw new ProbeFailure("tgnet started or scheduled a socket offline");
                }
            } while (SystemClock.uptimeMillis() - start < (online ? 4_250 : 1_750));
            log("end-" + index, s);
            long elapsed = SystemClock.uptimeMillis() - start;
            // First connect plus 1s, 2s, 4s backoff on this logged-out DC.
            // Allow an immediate attempt when Android changes default networks.
            long budget = 1 + (elapsed + 999) / 1000 + changes;
            if (online && (s[2] <= before[2] || s[2] - first[2] > budget
                    || first[2] - before[2] > 8)) {
                throw new ProbeFailure("Missing reconnect or retry burst at " + index);
            }
        }

        void cycle(int index, boolean cancelLoginFirst) throws Exception {
            long[] before = awaitState(0, 0, false);
            log("before-" + index, before);
            int login = 0, active = 0;
            try {
                login = (int) send.invoke(cm, request.newInstance(), null, 0);
                active = (int) send.invoke(cm, request.newInstance(), null, 8); // RequestFlagWithoutLogin
                require(login > 0 && active > 0 && login != active);
                log("wait-" + index, awaitState(login, LOGIN, false));
                long[] queued = awaitState(active, QUEUED, false);
                log("queued-" + index, queued);
                require(queued[2] == before[2] && queued[3] >= before[3] + 2 && queued[4] >= 2);
                observe(active, QUEUED, queued, true, index);
                awaitState(login, LOGIN, true);
                int first = cancelLoginFirst ? login : active;
                int second = cancelLoginFirst ? active : login;
                retire(first, true, "online-cancel-" + index);
                observe(second, cancelLoginFirst ? QUEUED : LOGIN, read(second), false, index + 1);
                retire(second, false, "offline-cancel-" + index);
                awaitState(first, 0, false);
            } finally {
                if (login > 0 && callbacks.containsKey(login)) cancel.invoke(cm, login, false, null);
                if (active > 0 && callbacks.containsKey(active)) cancel.invoke(cm, active, false, null);
            }
        }
    }

    private void stressRadio(boolean online, int index) throws Exception {
        String target = online ? "online" : "offline";
        sync(target, target + "-" + index);
        Class<?> loader = type(MESSENGER + "ApplicationLoader");
        Class<?> connections = type("org.telegram.tgnet.ConnectionsManager");
        Object cm = connections.getMethod("getInstance", int.class).invoke(null, 0);
        long deadline = SystemClock.uptimeMillis() + 22_000;
        do {
            boolean active = (boolean) loader.getMethod("isNetworkOnline").invoke(null);
            int state = (int) connections.getMethod("getConnectionState").invoke(cm);
            if (active == online) {
                mark("connectivity-" + target + "-" + index + "-state-" + state);
                return;
            }
            SystemClock.sleep(400);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new ProbeFailure("Connectivity did not become " + target);
    }

    private void runStress() throws Exception {
        mark("avd-start");
        prepareFixtures();
        apply(qaStyle);
        generateMedia();
        main(() -> { checkOffline(); seedHistory(false); seedHistory(true); });
        settle();
        main(() -> mark("display-hz-" + activity.getDisplay().getRefreshRate()));
        sync("memory", "before");
        stressChat();
        mark("avd-settings");
        Object center = screen(PREFS + "RustControlCenterEntry", null, null);
        settle();
        sync("snapshot", "settings-initial");
        stressScroll(center, "settings");
        stressClose(center);
        stressThemes();
        withOfflineSelf(this::stressProfile);
        main(this::checkOffline);
        stressRadioRequests();
        settle();
        main(() -> require(top() == settings));
        sync("snapshot", "settings-returned");
        sync("memory", "after");
        if (!baseline) {
            checkIndependent("media", () -> mark("media-" + MediaTransferProbe.run(this, activity)));
            checkIndependent("plugins", () -> mark("avd-plugins-" +
                    type("me.s0nd3r.rustgram.plugins.PluginProbe").getMethod("run").invoke(null)));
            checkIndependent("ios", this::stressIosTheme);
            checkIndependent("profile", this::stressProfileCustomization);
            checkIndependent("palette", () -> PaletteProbe.run(this, this::mark));
            checkIndependent("icons", () -> mark("avd-icons-" +
                    type("me.s0nd3r.rustgram.plugins.PluginProbe").getMethod("icons").invoke(null)));
            if (scenarioFailure != null) throw scenarioFailure;
        }
    }

    private AssertionError scenarioFailure;

    private void checkIndependent(String name, Step step) throws Exception {
        main(this::checkOffline);
        mark("checking-" + name);
        try {
            step.run();
            mark("passed-" + name);
        } catch (Exception | AssertionError error) {
            Throwable cause = appFailure(error);
            if (cause instanceof VirtualMachineError) throw (VirtualMachineError) cause;
            java.io.StringWriter trace = new java.io.StringWriter();
            cause.printStackTrace(new PrintWriter(trace));
            Bundle failure = new Bundle();
            failure.putString("failed", name);
            failure.putString("trace", trace.toString().substring(0, Math.min(4096, trace.getBuffer().length())));
            sendStatus(1, failure);
            AssertionError described = new AssertionError(name + " failed at " + stage, cause);
            if (scenarioFailure == null) scenarioFailure = described;
            else scenarioFailure.addSuppressed(described);
        }
        main(this::checkOffline);
    }

    private int profileTap;

    private void tapProfileControl(View target, View excluded) throws Exception {
        int[] xy = new int[2];
        main(() -> {
            checkFixtureIdentity();
            Rect visible = new Rect();
            require(target.isShown() && target.isEnabled() && target.isClickable()
                    && target.isAttachedToWindow() && target.getLocalVisibleRect(visible));
            target.getLocationOnScreen(xy);
            // A single-line TextView can use a very large scrolling layout for centered text.
            xy[0] += visible.centerX() - target.getScrollX();
            xy[1] += visible.centerY() - target.getScrollY();
            require(xy[0] >= 0 && xy[0] < target.getRootView().getWidth());
            if (excluded != null) {
                int[] pos = new int[2];
                excluded.getLocationOnScreen(pos);
                require(!new Rect(pos[0], pos[1], pos[0] + excluded.getWidth(), pos[1] + excluded.getHeight())
                        .contains(xy[0], xy[1]));
            }
        });
        sync("tap", "profile-control-" + (++profileTap), xy[0], xy[1]);
        SystemClock.sleep(120);
        main(() -> require(top() == settings));
    }

    private ViewGroup profilePickerRoot() throws Exception {
        Dialog sheet = (Dialog) base.getMethod("getVisibleDialog").invoke(settings);
        require(sheet != null && sheet.isShowing() && top() == settings);
        android.widget.ScrollView scroll = (android.widget.ScrollView) fieldFrom(type(UI + "ActionBar.BottomSheet"), sheet, "customView");
        require(scroll.isShown() && scroll.getChildCount() == 1);
        return (ViewGroup) scroll.getChildAt(0);
    }

    private void verifyProfileStyle(CharSequence text, android.graphics.Typeface expected) {
        require(text instanceof android.text.Spanned && text.toString().contains("Ада"));
        android.text.Spanned styled = (android.text.Spanned) text;
        android.text.TextPaint paint = new android.text.TextPaint();
        for (android.text.style.MetricAffectingSpan span : styled.getSpans(0, styled.length(), android.text.style.MetricAffectingSpan.class)) {
            span.updateDrawState(paint);
        }
        require(expected != null && expected != android.graphics.Typeface.DEFAULT_BOLD && paint.getTypeface() == expected
                && paint.getColor() == 0xfff48444 && paint.hasGlyph("Ж"));
    }

    private void stressProfileCustomization() throws Exception {
        mark("avd-profile-gestures");
        Class<?> cache;
        try {
            cache = type("me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager");
            cache.getMethod("prepareAccount", int.class);
            type(UI + "Cells.ThemePreviewMessagesCell").getField("TYPE_COSMETICS");
        } catch (NoSuchMethodException | NoSuchFieldException | ClassNotFoundException olderClient) {
            throw new ProbeFailure("Missing profile controls or R8 probe rules: " + olderClient);
        }
        // Preserve the absence of each key too. Do not publish, open a bot, or change a real identity.
        Map<String, String> original = new HashMap<>();
        for (String key : new String[]{"RG_NickFont", "RG_NickColor1", "RG_NickColor2", "RG_MyAvatarShape", "RG_BannerEffect"}) {
            String scoped = key + "_v1_u800100";
            original.put(scoped, config.getString(scoped, null));
        }
        View[] controls = new View[4]; // Display name, subtitle, avatar hit area and separate camera.
        View[] choice = new View[4];   // Font/shape, color, Apply and message preview.
        CharSequence[] header = new CharSequence[2];
        Step[] restoreAvatar = new Step[1];
        Object first = localUser.getClass().getField("first_name").get(localUser);
        try {
            withOfflineSelf(() -> {
                main(() -> {
                    checkFixtureIdentity();
                    require(top() == settings && base.getMethod("getVisibleDialog").invoke(settings) == null);
                    controls[0] = (View) field(settings, "titleView");
                    controls[1] = (View) field(settings, "subtitleView");
                    controls[2] = (View) field(settings, "avatarTouchView");
                    controls[3] = (View) field(settings, "cameraButton");
                    header[0] = ((TextView) controls[0]).getText();
                    header[1] = ((TextView) controls[1]).getText();
                    restoreAvatar[0] = bindAvatar(field(settings, "avatarView"));
                    set(localUser, "first_name", "Ада");
                    cache.getMethod("prepareAccount", int.class).invoke(null, 0);
                    settings.getClass().getMethod("setInfo").invoke(settings);
                });
                settle();
                sync("snapshot", "profile-controls");
                mark("avd-profile-name-hit");
                tapProfileControl(controls[0], controls[1]);
                settle();
                main(() -> {
                    ViewGroup root = profilePickerRoot();
                    choice[3] = find(root, type(UI + "Cells.ThemePreviewMessagesCell"));
                    require(choice[3] != null && choice[3].isShown());
                    int groups = 0;
                    for (int i = 0; i < root.getChildCount(); i++) {
                        if (root.getChildAt(i) instanceof android.widget.HorizontalScrollView scroll) {
                            ViewGroup row = (ViewGroup) scroll.getChildAt(0);
                            require(groups < 2 && row.getChildCount() > 1);
                            choice[groups++] = row.getChildAt(1);
                        }
                    }
                    require(groups == 2 && "Geologica".contentEquals(((TextView) choice[0]).getText()));
                    choice[2] = root.getChildAt(root.getChildCount() - 1);
                });
                tapProfileControl(choice[0], null);
                tapProfileControl(choice[1], null);
                settle();
                main(() -> {
                    require(choice[0].isSelected() && choice[1].isSelected());
                    View[] cells = (View[]) choice[3].getClass().getMethod("getCells").invoke(choice[3]);
                    android.text.Layout layout = (android.text.Layout) fieldFrom(type(UI + "Cells.ChatMessageCell"), cells[1], "nameLayout");
                    require(layout != null && cells[1].isShown());
                    verifyProfileStyle(layout.getText(), ((TextView) choice[0]).getTypeface());
                    require(java.util.Objects.equals(original.get("RG_NickFont_v1_u800100"), config.getString("RG_NickFont_v1_u800100", null)));
                });
                sync("snapshot", "profile-name-preview");
                tapProfileControl(choice[2], null);
                settle();
                main(() -> {
                    require("geologica".equals(config.getString("RG_NickFont_v1_u800100", null)));
                    require("#F48444".equals(config.getString("RG_NickColor1_v1_u800100", null)));
                    verifyProfileStyle(((TextView) controls[0]).getText(), ((TextView) choice[0]).getTypeface());
                });
                mark("avd-profile-avatar-hit");
                tapProfileControl(controls[2], controls[3]);
                settle();
                main(() -> {
                    ViewGroup root = profilePickerRoot();
                    int count = 0;
                    for (int i = 0; i < root.getChildCount(); i++) {
                        if (root.getChildAt(i) instanceof LinearLayout row) count += row.getChildCount();
                    }
                    require(count == 12);
                    choice[0] = ((ViewGroup) root.getChildAt(0)).getChildAt(3);
                    require(!choice[0].isSelected() && choice[0].getContentDescription() != null);
                    choice[2] = root.getChildAt(root.getChildCount() - 1);
                });
                tapProfileControl(choice[0], null);
                settle();
                main(() -> require(choice[0].isSelected()));
                sync("snapshot", "profile-avatar-picker");
                tapProfileControl(choice[2], null);
                settle();
                main(() -> {
                    require(top() == settings && base.getMethod("getVisibleDialog").invoke(settings) == null);
                    Object data = cache.getMethod("getSelfCosmetics", int.class).invoke(null, 0);
                    require("hexagon".equals(data.getClass().getMethod("getAvatarShape").invoke(data)));
                    require("geologica".equals(data.getClass().getMethod("getFont").invoke(data)));
                    require("hexagon".equals(config.getString("RG_MyAvatarShape_v1_u800100", null)));
                    checkFixtureIdentity();
                });
                sync("snapshot", "profile-style-applied");
            });
        } finally {
            SharedPreferences.Editor restore = config.edit();
            original.forEach(restore::putString);
            boolean restored = restore.commit();
            main(() -> {
                checkOffline();
                Dialog dialog = (Dialog) base.getMethod("getVisibleDialog").invoke(settings);
                if (dialog != null && dialog.isShowing()) dialog.dismiss();
                set(localUser, "first_name", first);
                cache.getMethod("prepareAccount", int.class).invoke(null, 0);
                if (restoreAvatar[0] != null) restoreAvatar[0].run();
                if (header[0] != null) ((TextView) controls[0]).setText(header[0]);
                if (header[1] != null) ((TextView) controls[1]).setText(header[1]);
            });
            require(restored);
            original.forEach((key, value) -> require(java.util.Objects.equals(value, config.getString(key, null))));
            mark("avd-profile-gestures-restored");
        }
    }

    // Use real files, the Android JNI bridge and the bundled Telegram pattern. No account or network is required.
    private void stressIosTheme() throws Exception {
        mark("ios-import");
        final Class<?> bridge = type("me.s0nd3r.rustgram.core.RustIosThemeBridge");
        final Class<?> colors = type(UI + "ActionBar.Theme");
        final Class<?> info = type(UI + "ActionBar.Theme$ThemeInfo");
        final String slug = "fqv01SQemVIBAAAApND8LDRUhRU";
        final int[] stops = {0xff223344, 0xff567890, 0xff678901, 0xffabcdef};
        final File source = File.createTempFile("avd-", ".tgios-theme", getTargetContext().getCacheDir());
        final String[] inputs = {
            "{\"chat\":[",
            "{\"basedOn\":\"classic\",\"chat\":{\"defaultWallpaper\":\"#332211-ccbbaa 0\"}}",
            "name: AVD Amber\nbasedOn: nightTinted\ndark: true\nchat:\n  defaultWallpaper: " + slug +
            " 223344 -64 567890 678901 abcdef 270 motion\n  message:\n    outgoing:\n      bubble:\n" +
            "        withWp:\n          bgList:\n            0: c0112233\n            1: 223344\n            2: 334455\n            3: 445566\n"
        };
        Object parsed = null;
        try {
            for (int i = 0; i < inputs.length; i++) {
                try (FileOutputStream stream = new FileOutputStream(source)) {
                    stream.write(inputs[i].getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                File output = (File) bridge.getMethod("convertIfIosTheme", File.class, String.class)
                        .invoke(null, source, source.getName());
                if (i == 0) {
                    if (output != null) throw new ProbeFailure("Truncated iOS theme accepted");
                    continue;
                }
                if (output == null || !output.isFile() || !output.getName().endsWith(".attheme")) {
                    throw new ProbeFailure("iOS conversion failed for input " + i);
                }
                parsed = colors.getMethod("fillThemeValues", File.class, String.class, type(TL + "TL_theme"))
                        .invoke(null, output, "AVD Amber.attheme", null);
                if (parsed == null) throw new ProbeFailure("Android did not parse converted theme " + i);
                if (i == 1) {
                    android.util.SparseIntArray values = (android.util.SparseIntArray) field(parsed, "preparedColors");
                    String[] names = {"wallpaper", "wallpaper_gradient_to1", "wallpaper_gradient_rotation"};
                    int[] expected = {0xff332211, 0xffccbbaa, 180};
                    for (int j = 0; j < names.length; j++) {
                        int key = colors.getField("key_chat_" + names[j]).getInt(null);
                        if (values.get(key, -1) != expected[j]) throw new ProbeFailure("Lost JSON " + names[j]);
                    }
                    Object rendered = colors.getMethod("createBackgroundDrawable", info, android.util.SparseIntArray.class,
                            String.class, int.class, boolean.class).invoke(null, parsed, values, null, 0, true);
                    android.graphics.drawable.Drawable gradient = (android.graphics.drawable.Drawable) field(rendered, "wallpaper");
                    Bitmap sample = Bitmap.createBitmap(48, 96, Bitmap.Config.ARGB_8888);
                    try {
                        gradient.setBounds(0, 0, 48, 96);
                        gradient.draw(new android.graphics.Canvas(sample));
                        int top = android.graphics.Color.red(sample.getPixel(24, 3));
                        int bottom = android.graphics.Color.red(sample.getPixel(24, 92));
                        int left = android.graphics.Color.red(sample.getPixel(3, 48));
                        int right = android.graphics.Color.red(sample.getPixel(44, 48));
                        if (bottom - top < 110 || Math.abs(left - right) > 8) {
                            throw new ProbeFailure("Wrong orientation of the rendered iOS gradient " + top + "/" + bottom);
                        }
                    } finally {
                        sample.recycle();
                    }
                }
            }
        } finally {
            source.delete();
        }
        final Object prepared = parsed;
        require(slug.equals(field(prepared, "slug")) && (boolean) field(prepared, "isMotion") &&
                (int) field(prepared, "patternIntensity") == -64 && (int) field(prepared, "patternBgGradientRotation") == 270);
        for (int i = 0; i < stops.length; i++) {
            String key = i == 0 ? "patternBgColor" : "patternBgGradientColor" + i;
            if ((int) field(prepared, key) != stops[i]) throw new ProbeFailure("Wrong WLS " + key);
        }
        mark("ios-wallpaper");
        CountDownLatch loaded = new CountDownLatch(1);
        main(() -> {
            Class<?> request = type("me.s0nd3r.rustgram.core.RustThemeRequest");
            Object owner = request.getConstructor(int.class).newInstance(0);
            request.getMethod("prepareWallpaper", info, Runnable.class).invoke(owner, prepared, (Runnable) loaded::countDown);
        });
        if (!loaded.await(15, TimeUnit.SECONDS)) throw new ProbeFailure("Bundled pattern timed out");
        try {
            main(() -> colors.getMethod("applyThemePreview", info).invoke(null, prepared));
            boolean[] ready = new boolean[1];
            long deadline = SystemClock.uptimeMillis() + 20000;
            do {
                main(() -> ready[0] = colors.getField("wallpaperLoadTask").get(null) == null);
                if (ready[0]) break;
                SystemClock.sleep(50);
            } while (SystemClock.uptimeMillis() < deadline);
            if (!ready[0]) throw new ProbeFailure("Preview wallpaper timed out");
            mark("ios-chat");
            Bundle args = new Bundle();
            args.putLong("user_id", ADA);
            Object chat = screen(UI + "ChatActivity", Bundle.class, args);
            try {
                require(awaitHistory(chat));
                settle();
                main(() -> {
                    require(colors.getMethod("getActiveTheme").invoke(null) == prepared);
                    require((boolean) colors.getMethod("isCurrentThemeDark").invoke(null));
                    require((boolean) colors.getMethod("isWallpaperMotion").invoke(null));
                    require((boolean) colors.getMethod("isPatternWallpaper").invoke(null));
                    // Static bgList stops are reversed for Android's bubble shader.
                    int[] expected = {0xff445566, 0xff334455, 0xff223344, 0xc0112233};
                    for (int i = 0; i < expected.length; i++) {
                        String key = "key_chat_outBubble" + (i == 0 ? "" : "Gradient" + i);
                        int value = (int) colors.getMethod("getColor", int.class).invoke(null, colors.getField(key).getInt(null));
                        if (value != expected[i]) throw new ProbeFailure(key + " was " + Integer.toHexString(value));
                    }
                    Object wallpaper = colors.getMethod("getCachedWallpaperNonBlocking").invoke(null);
                    Object content = field(chat, "contentView");
                    if (wallpaper == null || wallpaper != content.getClass().getMethod("getBackgroundImage").invoke(content)) {
                        throw new ProbeFailure("Chat did not display the imported wallpaper");
                    }
                    if (wallpaper instanceof android.graphics.drawable.BitmapDrawable) {
                        // Lite mode renders the gradient and mask into one bitmap before displaying it.
                        Bitmap bitmap = ((android.graphics.drawable.BitmapDrawable) wallpaper).getBitmap();
                        int sample = bitmap.getPixel(0, 0);
                        boolean varied = false;
                        for (int i = 1; i < 16; i++) {
                            varied |= sample != bitmap.getPixel(i * bitmap.getWidth() / 16, i * bitmap.getHeight() / 16);
                        }
                        if (!varied) throw new ProbeFailure("Flat lite-mode wallpaper");
                    } else {
                        Class<?> motion = type("org.telegram.utils.wallpaper.drawable.MotionBackgroundDrawable");
                        require(motion.isInstance(wallpaper));
                        require(java.util.Arrays.equals(stops, (int[]) motion.getMethod("getColors").invoke(wallpaper)));
                        require((int) motion.getMethod("getIntensity").invoke(wallpaper) == -64);
                        Bitmap pattern = (Bitmap) motion.getMethod("getPatternBitmap").invoke(wallpaper);
                        if (pattern == null || pattern.isRecycled()) throw new ProbeFailure("Missing bundled pattern");
                    }
                });
                sync("snapshot", "ios-theme-chat");
            } finally {
                stressClose(chat);
            }
        } finally {
            main(() -> colors.getMethod("applyPreviousTheme").invoke(null));
            settle();
        }
        mark("ios-import-ok");
    }

    private Object photoDoc;
    private Object themeDoc;

    private byte[] imageBytes(Bitmap bitmap, Bitmap.CompressFormat format) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        require(bitmap.compress(format, 90, bytes));
        bitmap.recycle();
        return bytes.toByteArray();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Object cacheDoc(int id, byte[] data, String mime, String filename) throws Exception {
        Object doc = type(TL + "TL_document").getConstructor().newInstance();
        set(doc, "id", 680000L + id);
        set(doc, "date", (int) (System.currentTimeMillis() / 1000));
        set(doc, "file_reference", new byte[0]);
        set(doc, "dc_id", 2);
        set(doc, "size", (long) data.length);
        set(doc, "mime_type", mime);
        set(doc, "flags", 1);
        Object thumb = type(TL + "TL_photoCachedSize").getConstructor().newInstance();
        set(thumb, "type", "m");
        set(thumb, "w", 128);
        set(thumb, "h", 128);
        byte[] preview = mime.equals("image/webp") ? data : fixturePreview;
        set(thumb, "bytes", preview);
        set(thumb, "size", preview.length);
        ((List) doc.getClass().getField("thumbs").get(doc)).add(thumb);
        List attrs = (List) doc.getClass().getField("attributes").get(doc);
        Object name = type(TL + "TL_documentAttributeFilename").getConstructor().newInstance();
        set(name, "file_name", filename);
        attrs.add(name);
        if (mime.equals("image/webp")) {
            Object info = type(TL + "TL_documentAttributeSticker").getConstructor().newInstance();
            set(info, "alt", "⭐");
            set(info, "stickerset", type(TL + "TL_inputStickerSetEmpty").getConstructor().newInstance());
            attrs.add(info);
        }
        if (mime.startsWith("image/")) {
            Object dims = type(TL + "TL_documentAttributeImageSize").getConstructor().newInstance();
            set(dims, "w", 128);
            set(dims, "h", 128);
            attrs.add(dims);
        }
        Class<?> loader = type(MESSENGER + "FileLoader");
        Object instance = loader.getMethod("getInstance", int.class).invoke(null, 0);
        for (java.lang.reflect.Method method : loader.getMethods()) {
            if (method.getName().equals("getPathToAttach") && method.getParameterCount() == 2
                    && method.getParameterTypes()[1] == boolean.class && method.getParameterTypes()[0].isInstance(doc)) {
                for (boolean force : new boolean[]{false, true}) {
                    File target = (File) method.invoke(instance, doc, force);
                    if (!target.isAbsolute()) continue;
                    File parent = target.getParentFile();
                    require(parent.isDirectory() || parent.mkdirs());
                    try (FileOutputStream file = new FileOutputStream(target)) { file.write(data); }
                }
                return doc;
            }
        }
        throw new ProbeFailure("Missing FileLoader.getPathToAttach");
    }

    private void generateMedia() throws Exception {
        mark("avd-media-cache");
        Bitmap banner = Bitmap.createBitmap(1080, 620, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(banner);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0, 0, 1080, 620,
                new int[]{0xff172764, 0xff006b9c, 0xff33b991}, null, android.graphics.Shader.TileMode.CLAMP));
        canvas.drawPaint(p);
        p.setShader(null);
        p.setColor(0x27ffffff);
        for (int i = 0; i < 4; i++) canvas.drawCircle(900 - i * 200, i * 153, 200, p);
        fixturePreview = imageBytes(Bitmap.createScaledBitmap(banner, 128, 128, true), Bitmap.CompressFormat.JPEG);
        try (FileOutputStream file = new FileOutputStream(new File(output, "banner.jpg"))) {
            file.write(imageBytes(banner, Bitmap.CompressFormat.JPEG));
        }
        for (int i = 0; i < stickerDocs.length; i++) {
            Bitmap sticker = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(sticker);
            p.setColor(Color.HSVToColor(new float[]{i * 64f, .73f, .98f}));
            c.drawCircle(64, 64, 59, p);
            p.setColor(Color.WHITE);
            p.setTextSize(77);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(new String[]{"★", "✿", "♥", "✦", "☀"}[i], 64, 90, p);
            stickerDocs[i] = cacheDoc(i, imageBytes(sticker, Bitmap.CompressFormat.WEBP_LOSSLESS), "image/webp", "star" + i + ".webp");
        }
        photoDoc = cacheDoc(8, fixturePreview, "image/jpeg", "Lake.jpg");
        themeDoc = cacheDoc(9, ("chat_wallpaper=-1098545\nchat_outBubble=-4663564\nchat_inBubble=-1\n"
                + "actionBarDefault=-14647082\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "application/x-tgtheme-android", "Lake.attheme");
    }

    private void addMedia(Object message, int j) throws Exception {
        if (j != 2 && j != 4 && j != 5) return;
        Object media = type(TL + "TL_messageMediaDocument").getConstructor().newInstance();
        set(media, "document", j == 2 ? photoDoc : j == 4 ? stickerDocs[1] : themeDoc);
        set(media, "flags", 1);
        set(message, "flags", message.getClass().getField("flags").getInt(message) | (1 << 9));
        set(message, "media", media);
        set(message, "message", "");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void stressProfile() throws Exception {
        mark("avd-profile-fixture");
        main(() -> {
            Class<?> controller = type(MESSENGER + "MessagesController");
            set(localUser, "self", true);
            controller.getMethod("putUser", type(TL + "User"), boolean.class)
                    .invoke(controller.getMethod("getInstance", int.class).invoke(null, 0), localUser, false);
            Class<?> appearance = type(APPEARANCE);
            Object cfg = appearance.getField("INSTANCE").get(null);
            appearance.getMethod("setProfileDesign", int.class).invoke(cfg, 1);
            appearance.getMethod("setDisablePremiumStatuses", boolean.class).invoke(cfg, false);
            appearance.getMethod("setProfileBannerMode", int.class).invoke(cfg, 1);
            appearance.getMethod("setBannerLocalCachePath", String.class).invoke(cfg, new File(output, "banner.jpg").getAbsolutePath());
            appearance.getMethod("setShowOtherBannersEnabled", boolean.class).invoke(cfg, true);
            appearance.getMethod("setBannerParticleEffect", String.class).invoke(cfg, "snow");
            try {
                Class<?> cache = type("me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager");
                cache.getMethod("prepareAccount", int.class).invoke(null, 0);
            } catch (NoSuchMethodException | ClassNotFoundException olderClient) { mark("legacy-profile-cache"); }
        });
        Bundle args = new Bundle();
        args.putLong("user_id", 800100L);
        Object page = screen(UI + "ProfileActivity", Bundle.class, args);
        settle();
        main(() -> {
            Class<?> stars = type(UI + "Stars.StarsController");
            Object list = stars.getMethod("getProfileGiftsList", long.class, boolean.class)
                    .invoke(stars.getMethod("getInstance", int.class).invoke(null, 0), 800100L, true);
            List saved = (List) list.getClass().getField("gifts").get(list);
            set(list, "endReached", true);
            saved.clear();
            for (int i = 0; i < stickerDocs.length; i++) {
                Object row = type(STARS + "TL_savedStarGift").getConstructor().newInstance();
                set(row, "pinned_to_top", true);
                set(row, "unsaved", false);
                Object gift = type(STARS + "TL_starGiftUnique").getConstructor().newInstance();
                set(gift, "id", 99000L + i);
                set(gift, "slug", "Lake-" + i);
                set(gift, "title", "Lake");
                set(gift, "sticker", stickerDocs[i]);
                Object colors = type(STARS + "starGiftAttributeBackdrop").getConstructor().newInstance();
                set(colors, "center_color", 0x64afb6);
                set(colors, "edge_color", 0x135061);
                set(colors, "text_color", 0xffffff);
                set(colors, "pattern_color", 0x4ea3c1);
                ((List) gift.getClass().getField("attributes").get(gift)).add(colors);
                set(row, "gift", gift);
                saved.add(row);
            }
            mark("profile-fixture-" + saved.size());
            Object gifts = field(page, "giftsView");
            type(UI + "Stars.ProfileGiftsView").getMethod("update").invoke(gifts);
            require((boolean) field(page, "rustBannerVisible"));
            mark("profile-gifts-" + gifts.getClass().getSimpleName());
        });
        settle();
        sync("snapshot", "profile-nft");
        if (!baseline) main(() -> {
            Object layer = field(page, "giftsView");
            List<?> bubbles = (List<?>) field(layer, "gifts");
            int drawn = 0;
            for (Object bubble : bubbles) {
                if (((Number) field(bubble, "drawAlpha")).floatValue() > .05f
                        && !((android.graphics.RectF) field(bubble, "bounds")).isEmpty()) drawn++;
            }
            mark("profile-nft-drawn-" + drawn + "-of-" + bubbles.size());
            require(drawn > 0 && bubbles.size() == stickerDocs.length);
        });
        stressScroll(page, "profile");
        stressClose(page);
    }

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        baseline = args != null && "1".equals(args.getString("baseline"));
        stress = args != null && "1".equals(args.getString("stress"));
        iosLangFixture = args != null && "1".equals(args.getString("iosLang"));
        iosThemeFixture = args != null && "1".equals(args.getString("iosTheme"));
        restartPhase = args == null ? null : args.getString("restart");
        settingsOnly = args != null && "1".equals(args.getString("settingsOnly"));
        iosImportsOnly = args != null && "1".equals(args.getString("iosImportsOnly"));
        pluginsOnly = args != null && "1".equals(args.getString("pluginsOnly"));
        glassMotionOnly = args != null && "1".equals(args.getString("glassMotionOnly"));
        try {
            if (args != null && args.containsKey("qaLane")) {
                // am instrument -e supplies strings; programmatic callers may supply integers.
                qaLane = Integer.parseInt(String.valueOf(args.get("qaLane")));
                require(qaLane >= 1 && qaLane <= 20);
            }
            if (args != null && args.containsKey("uiStyle"))
                qaStyle = Integer.parseInt(String.valueOf(args.get("uiStyle")));
            require(qaStyle >= 1 && qaStyle <= 3);
            require(qaLane == 0 || restartPhase == null);
        } catch (RuntimeException | AssertionError failure) {
            argumentFailure = "expected qaLane=1..20, uiStyle=1..3; restart and qaLane are exclusive";
        }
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
        result.putInt("qaLane", qaLane);
        result.putInt("uiStyle", qaStyle);
        try {
            if (argumentFailure != null) throw new ProbeFailure(argumentFailure);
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
            if (stress) {
                runStress();
                result.putString("probe", "stress-passed");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (restartPhase != null) {
                checkRestart(app);
                main(this::checkOffline);
                result.putString("probe", "restart-" + restartPhase + "-passed");
                finish(Activity.RESULT_OK, result);
                return;
            }
            Throwable probeFailure = null;
            try {
                if (settingsOnly) {
                    prepareFixtures();
                    for (int style : new int[]{0, 1, 2, 3}) {
                        apply(style);
                        rustGramSettings(style, style == 3);
                    }
                    runDarkScreens();
                } else if (glassMotionOnly) {
                    prepareFixtures();
                    apply(2);
                    glassBannerMotion();
                } else if (pluginsOnly) {
                    prepareFixtures();
                    mark("avd-plugins-" + type("me.s0nd3r.rustgram.plugins.PluginProbe")
                            .getMethod("run", Runnable.class).invoke(null, (Runnable) () -> {
                                try { pluginScreens(); }
                                catch (Exception failure) { throw new RuntimeException(failure); }
                            }));
                } else if (iosImportsOnly) {
                    require(iosLangFixture && iosThemeFixture);
                    prepareFixtures();
                } else if (qaLane > 0) runQaLane();
                else {
                    runScreens();
                    checkSavedOverrides();
                    runPaletteScreens();
                    // Keep the full API 36 gallery available for diagnosis if the AVD disconnects on contacts.
                    if (android.os.Build.VERSION.SDK_INT >= 36) {
                        for (int style : new int[]{3, 2, 1, 0}) {
                            apply(style);
                            contactScreens(style);
                        }
                    }
                }
            } catch (Throwable failure) {
                if (failureStage == null) failureStage = stage;
                probeFailure = failure;
                throw failure;
            } finally {
                try {
                    restoreProbeState(hadStyle, initialStyle);
                } catch (Throwable cleanupFailure) {
                    if (probeFailure == null) throw cleanupFailure;
                    probeFailure.addSuppressed(cleanupFailure);
                }
            }
            mark("final-preferences");
            require(config.contains(STYLE) == hadStyle && config.getInt(STYLE, 2) == initialStyle);
            main(() -> require(currentStyle() == initialStyle && top() == settings));
            checkUserPreferences(stage);
            if (!missing.isEmpty()) throw new ProbeFailure("missing=" + String.join(",", missing));
            result.putString("probe", qaLane > 0 ? "qa-lane-" + qaLane + "-passed" : "passed");
            mark("passed");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            if (failureStage != null) stage = failureStage;
            recordFailure(stage, failure);
            if (qaLane > 0 || stress) result.putString("failureStack", android.util.Log.getStackTraceString(failure));
            failure = appFailure(failure);
            result.putString("probe", (qaLane > 0 && !stage.startsWith(qaPrefix()) ? qaPrefix() : "")
                    + stage + "-" + failure.getClass().getSimpleName()
                    + "-" + failure.getMessage());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void restoreProbeState(boolean hadStyle, int initialStyle) throws Throwable {
        Throwable failure = null;
        // Attempt every restoration, retaining the original failure and all cleanup failures.
        for (Step restore : new Step[]{
                () -> {
                    main(() -> theme.getMethod("applyUiStyle", int.class, base).invoke(null, initialStyle, settings));
                    settle();
                },
                () -> {
                    SharedPreferences.Editor editor = config.edit();
                    if (hadStyle) editor.putInt(STYLE, initialStyle);
                    else editor.remove(STYLE);
                    require(editor.commit());
                },
                () -> main(this::clearIdentity)}) {
            try { restore.run(); }
            catch (Throwable next) {
                if (failure == null) failure = next;
                else failure.addSuppressed(next);
            }
        }
        if (failure != null) throw failure;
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

    private void checkFixtureIdentity() throws Exception {
        if (!offlineSelfActive) {
            checkOffline();
            return;
        }
        Class<?> cls = type(MESSENGER + "UserConfig");
        Object uc = cls.getMethod("getInstance", int.class).invoke(null, 0);
        require(cls.getField("selectedAccount").getInt(null) == 0 && localUser != null);
        require(cls.getMethod("getCurrentUser").invoke(uc) == localUser
                && cls.getField("clientUserId").getLong(uc) == 800100L);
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
        checkFixtureIdentity();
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

    private void prepareFixtures() throws Exception {
        mark("fixtures");
        main(() -> {
            // UserConfig treats any currentUser as authenticated. Keep this object view-local.
            localUser = type(TL + "TL_user").getConstructor().newInstance();
            set(localUser, "id", 800100L);
            set(localUser, "first_name", "Alex");
            set(localUser, "last_name", "Morgan");
            set(localUser, "phone", "12025550142");
            seedContacts();
            content = activity.findViewById(android.R.id.content);
            settings = type(UI + "SettingsActivity").getConstructor().newInstance();
            present(settings);
            bindHeader();
        });
        settle();
        if (iosLangFixture) {
            iosLangFixture = false;
            runIosLangFixture();
        }
        if (iosThemeFixture) {
            iosThemeFixture = false;
            mark("ios-theme-runtime");
            new IosThemeProbe(this, activity, settings, output).run();
            main(this::bindHeader);
        }
    }

    // Invoked only by explicitly opted-in, firewalled CI builds. The fixture uses
    // the production JNI/cache/dialog paths and never starts a language request.
    private void runIosLangFixture() throws Exception {
        mark("ios-lang-runtime");
        JSONObject report = new JSONObject();
        report.put("passed", false);
        report.put("source", "https://translations.telegram.org/aestheticfonts/ios/settings/Settings.Title");
        report.put("sourceKey", "Settings.Title");
        report.put("sourceValue", "𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 ⚙️");
        report.put("fixtureType", "offline-production-jni-cache-dialog");
        Class<?> localeClass = type(MESSENGER + "LocaleController");
        Class<?> infoClass = type(MESSENGER + "LocaleController$LocaleInfo");
        Class<?> bridge = type("me.s0nd3r.rustgram.core.RustIosLangBridge");
        Class<?> preparedClass = type(bridge.getName() + "$Prepared");
        Class<?> localizationClass = type("org.telegram.utils.localization.Localization");
        Object locale = localeClass.getMethod("getInstance").invoke(null);
        Object originalInfo = localeClass.getMethod("getCurrentLocaleInfo").invoke(locale);
        Object originalOverride = field(locale, "languageOverride");
        Locale originalDefault = Locale.getDefault();
        SharedPreferences mainPrefs = (SharedPreferences) type(MESSENGER + "MessagesController")
                .getMethod("getGlobalMainSettings").invoke(null);
        SharedPreferences languagePrefs = getTargetContext().getSharedPreferences("langconfig", Context.MODE_PRIVATE);
        Map<String, ?> mainBefore = new HashMap<>(mainPrefs.getAll());
        Map<String, ?> languageBefore = new HashMap<>(languagePrefs.getAll());
        Map<?, ?> dictBefore = new HashMap<>((Map<?, ?>) field(locale, "languagesDict"));
        List<Object> staged = new ArrayList<>();
        List<Dialog> dialogs = new ArrayList<>();
        List<Object> pages = new ArrayList<>();
        Throwable failure = null;
        try {
            main(this::checkOffline);
            String hardware = android.os.Build.HARDWARE;
            require("ranchu".equals(hardware) || "goldfish".equals(hardware));
            Method ensureNative = bridge.getDeclaredMethod("ensureNative");
            ensureNative.setAccessible(true);
            ensureNative.invoke(null);
            checkIosLangFormats(bridge, report);

            Method prepare = bridge.getDeclaredMethod("prepare", type(TL + "TL_langPackLanguage"),
                    List.class, String.class, int.class);
            prepare.setAccessible(true);
            Method byName = localizationClass.getMethod("getByResName", String.class);
            List<Object> strings = new ArrayList<>();
            strings.add(iosLangString("Settings.Title", "𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 ⚙️"));
            String decorated = "  Отмена ꒰ᐢ. .ᐢ꒱ﾉﾞ 👩🏽‍💻 \\n\n\t  ";
            strings.add(iosLangString("Common.Cancel", decorated));
            strings.add(iosLangString("Conversation.InputTextPlaceholder", "Написати (づ｡◕‿‿◕｡)づ ✨"));
            strings.add(iosLangString("DialogList.Title", "Чати 💬"));
            strings.add(iosLangString("Presence.online", "у мережі 🌿"));
            // This is intentionally incompatible with Android's argument-free OK.
            strings.add(iosLangString("Common.OK", "%d broken"));
            Object plural = type(TL + "TL_langPackStringPluralized").getConstructor().newInstance();
            set(plural, "key", "MediaPicker.Timer.Seconds");
            set(plural, "flags", 31);
            String[] categories = {"zero", "one", "two", "few", "many", "other"};
            for (String category : categories) set(plural, category + "_value", "%d · " + category + " 👋");
            strings.add(plural);
            JSONArray fallbackBases = new JSONArray();
            Object selected = null;
            Object selectedLanguage = null;
            for (String language : new String[] {"ru", "uk", "en"}) {
                Object metadata = iosLangMetadata("rustgram-ci-ios-" + language);
                if ("en".equals(language)) {
                    set(metadata, "base_lang_code", "en");
                    set(metadata, "plural_code", "uk");
                }
                Object prepared = prepare.invoke(null, metadata, strings, language, 0);
                require(prepared != null);
                staged.add(prepared);
                Object values = field(prepared, "localization");
                require("𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 ⚙️".equals(byName.invoke(values, "Settings")));
                require(decorated.equals(byName.invoke(values, "Cancel")));
                require("Написати (づ｡◕‿‿◕｡)づ ✨".equals(byName.invoke(values, "TypeMessage")));
                Object bundled = iosLangBundled(language);
                for (String key : new String[] {"PrivacySettings", "OK"}) {
                    String expected = (String) byName.invoke(bundled, key);
                    require(expected != null && expected.equals(byName.invoke(values, key)));
                }
                require(language.equals(field(field(prepared, "localeInfo"), "baseLangCode")));
                fallbackBases.put(language);
                if ("en".equals(language)) { selected = prepared; selectedLanguage = metadata; }
            }
            report.put("baseFallbacks", fallbackBases);
            final Object installed = selected;
            final Object metadata = selectedLanguage;
            Object info = field(installed, "localeInfo");
            String localeKey = (String) infoClass.getMethod("getKey").invoke(info);
            require(!dictBefore.containsKey(localeKey));
            File cache = new File((String) field(info, "pathToFile"));
            require(cache.isFile());
            report.put("convertedCount", field(installed, "convertedCount"));

            // The request is constructed without start(), so cancellation exercises
            // staged ownership without creating MTProto traffic.
            Object cancelledPrepared = staged.get(0);
            File cancelledCache = new File((String) field(field(cancelledPrepared, "localeInfo"), "pathToFile"));
            Object cancelledRequest = iosLangRequest(bridge, cancelledPrepared);
            final int[] applied = {0};
            final Dialog[] cancelDialog = new Dialog[1];
            main(() -> {
                cancelDialog[0] = iosLangDialog(iosLangMetadata("rustgram-ci-ios-cancel"), () -> applied[0]++);
                dialogs.add(cancelDialog[0]);
                cancelDialog[0].setOnDismissListener(dialog -> iosLangCancel(cancelledRequest));
                require(iosLangHasText(cancelDialog[0].getWindow().getDecorView(), "iOS"));
            });
            settle();
            iosLangScreenshot("ios-lang-dialog");
            report.put("dialogIosLabel", true);
            main(() -> {
                View cancel = (View) cancelDialog[0].getClass().getMethod("getButton", int.class)
                        .invoke(cancelDialog[0], DialogInterface.BUTTON_NEGATIVE);
                require(cancel != null && cancel.performClick());
            });
            awaitIosLangDeleted(cancelledCache);
            require(applied[0] == 0 && localeClass.getMethod("getCurrentLocaleInfo").invoke(locale) == originalInfo);
            report.put("cancelCleanup", true);

            Object applyRequest = iosLangRequest(bridge, installed);
            final Dialog[] applyDialog = new Dialog[1];
            main(() -> {
                applyDialog[0] = iosLangDialog(metadata, () -> {
                    try { preparedClass.getMethod("apply", int.class).invoke(installed, 0); }
                    catch (Exception error) { throw new RuntimeException(error); }
                });
                dialogs.add(applyDialog[0]);
                applyDialog[0].setOnDismissListener(dialog -> iosLangCancel(applyRequest));
                View apply = (View) applyDialog[0].getClass().getMethod("getButton", int.class)
                        .invoke(applyDialog[0], DialogInterface.BUTTON_POSITIVE);
                require(apply != null && apply.performClick());
            });
            settle();
            require(localeClass.getMethod("getCurrentLocaleInfo").invoke(locale) == info && cache.isFile());
            require("𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 ⚙️".equals(localeClass.getMethod("getString", String.class).invoke(null, "Settings")));
            require(decorated.equals(localeClass.getMethod("getString", String.class).invoke(null, "Cancel")));
            require("Чати 💬".equals(localeClass.getMethod("getString", String.class).invoke(null, "Chats")));
            require("у мережі 🌿".equals(localeClass.getMethod("getString", String.class).invoke(null, "Online")));
            report.put("applied", true);
            Object convertedValues = field(installed, "localization");
            for (String category : categories) {
                String value = (String) byName.invoke(convertedValues, "Seconds_" + category);
                require(("%d · " + category + " 👋").equals(value));
                require(("7 · " + category + " 👋").equals(String.format(Locale.ROOT, value, 7)));
            }
            Method pluralString = localeClass.getMethod("formatPluralString", String.class, int.class, Object[].class);
            for (int count : new int[] {0, 1, 2, 7, 21, 100}) {
                String value = (String) pluralString.invoke(null, "Seconds", count, new Object[0]);
                require(value.startsWith(count + " · ") && value.endsWith(" 👋"));
            }
            require("21 · one 👋".equals(pluralString.invoke(null, "Seconds", 21, new Object[0])));
            report.put("plurals", categories.length);
            main(() -> {
                Object preview = type(UI + "SettingsActivity").getConstructor().newInstance();
                pages.add(preview);
                present(preview);
                Object originalSettings = settings;
                try { settings = preview; bindHeader(); }
                finally { settings = originalSettings; }
            });
            settle();
            main(() -> require(iosLangHasText((View) base.getMethod("getFragmentView").invoke(top()),
                    "𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 ⚙️")));
            iosLangScreenshot("ios-lang-settings");
            report.put("settingsScreenshot", "ios-lang-settings.png");
            main(() -> base.getMethod("finishFragment", boolean.class).invoke(pages.remove(0), false));
            settle();

            // applyLanguage's file path dispatch is the production restart/reload
            // route for .ioslang.json. XML getLocaleFileStrings is intentionally bypassed.
            Method reload = localeClass.getMethod("applyLanguage", infoClass, boolean.class, boolean.class, int.class);
            main(() -> reload.invoke(locale, info, false, false, 0));
            require("𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 ⚙️".equals(localeClass.getMethod("getString", String.class).invoke(null, "Settings")));
            require(decorated.equals(localeClass.getMethod("getString", String.class).invoke(null, "Cancel")));
            String englishFallback = (String) byName.invoke(iosLangBundled("en"), "CGP_About_Project");
            String ukrainianFallback = (String) byName.invoke(iosLangBundled("uk"), "CGP_About_Project");
            require(englishFallback != null && !englishFallback.equals(ukrainianFallback));
            require(englishFallback.equals(localeClass.getMethod("getString", String.class)
                    .invoke(null, "CGP_About_Project")));
            require("21 · one 👋".equals(pluralString.invoke(null, "Seconds", 21, new Object[0])));
            report.put("cacheReload", true);
            report.put("keptBaseAndPluralSeparate", true);
            Method cacheReader = localeClass.getDeclaredMethod("getConvertedIosFileStrings", File.class);
            cacheReader.setAccessible(true);
            byte[] validCache = java.nio.file.Files.readAllBytes(cache.toPath());
            JSONObject altered = new JSONObject(new String(validCache, java.nio.charset.StandardCharsets.UTF_8));
            altered.getJSONObject("strings").put("OK", "%d invalid").put("UnknownRustgramProbeKey", "discard");
            java.nio.file.Files.write(cache.toPath(), altered.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Map<?, ?> checked = (Map<?, ?>) cacheReader.invoke(null, cache);
            require(!checked.containsKey("OK") && !checked.containsKey("UnknownRustgramProbeKey"));
            require(decorated.equals(checked.get("Cancel")));
            java.nio.file.Files.write(cache.toPath(), "{\"version\":1,\"strings\":{\"Settings\":\"a\",\"Settings\":\"b\"}}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            require(((Map<?, ?>) cacheReader.invoke(null, cache)).isEmpty());
            java.nio.file.Files.write(cache.toPath(), validCache);
            report.put("cacheValidation", true);
        } catch (Throwable error) {
            failure = error;
            report.put("failure", android.util.Log.getStackTraceString(error));
        } finally {
            try {
                main(() -> {
                    for (Dialog dialog : dialogs) if (dialog.isShowing()) dialog.dismiss();
                    for (int i = pages.size() - 1; i >= 0; i--)
                        base.getMethod("finishFragment", boolean.class).invoke(pages.get(i), false);
                    localeClass.getMethod("applyLanguage", infoClass, boolean.class, boolean.class, int.class)
                            .invoke(locale, originalInfo, false, false, 0);
                    privateSet(locale, "languageOverride", originalOverride);
                    Locale.setDefault(originalDefault);
                    for (Object prepared : staged) {
                        Object info = field(prepared, "localeInfo");
                        String key = (String) infoClass.getMethod("getKey").invoke(info);
                        if (((Map<?, ?>) field(locale, "languagesDict")).containsKey(key)) {
                            require((Boolean) localeClass.getMethod("deleteLanguage", infoClass, int.class).invoke(locale, info, 0));
                        }
                        Method discard = preparedClass.getDeclaredMethod("discard");
                        discard.setAccessible(true);
                        discard.invoke(prepared);
                    }
                    restoreIosLangPreference(mainPrefs, mainBefore, "language");
                    for (String key : new String[] {"locales", "remote", "unofficial"})
                        restoreIosLangPreference(languagePrefs, languageBefore, key);
                    checkOffline();
                });
                settle();
                main(this::bindHeader);
                for (Object prepared : staged)
                    awaitIosLangDeleted(new File((String) field(field(prepared, "localeInfo"), "pathToFile")));
                require(localeClass.getMethod("getCurrentLocaleInfo").invoke(locale) == originalInfo);
                require(originalDefault.equals(Locale.getDefault()));
                require(dictBefore.equals(field(locale, "languagesDict")));
                require(java.util.Objects.equals(originalOverride, field(locale, "languageOverride")));
                report.put("restored", true);
            } catch (Throwable restoreFailure) {
                report.put("restoreFailure", android.util.Log.getStackTraceString(restoreFailure));
                if (failure == null) failure = restoreFailure; else failure.addSuppressed(restoreFailure);
            }
            report.put("passed", failure == null);
            try (PrintWriter writer = new PrintWriter(new File(output, "ios-lang-runtime.json"), "UTF-8")) {
                writer.print(report.toString(2));
            }
        }
        if (failure instanceof Exception) throw (Exception) failure;
        if (failure instanceof Error) throw (Error) failure;
        if (failure != null) throw new RuntimeException(failure);
        mark("ios-lang-runtime-passed-restored");
    }

    private Object iosLangString(String key, String value) throws Exception {
        Object item = type(TL + "TL_langPackString").getConstructor().newInstance();
        set(item, "key", key);
        set(item, "value", value);
        return item;
    }

    private Object iosLangMetadata(String code) throws Exception {
        Object language = type(TL + "TL_langPackLanguage").getConstructor().newInstance();
        set(language, "lang_code", code);
        set(language, "plural_code", "");
        set(language, "base_lang_code", "");
        set(language, "name", "Aesthetic fonts (CI fixture)");
        set(language, "native_name", "Aesthetic fonts (CI fixture)");
        set(language, "strings_count", 7);
        set(language, "translated_count", 7);
        set(language, "translations_url", "https://translations.telegram.org/aestheticfonts/ios/");
        return language;
    }

    private Object iosLangBundled(String language) throws Exception {
        Class<?> builderClass = type("org.telegram.utils.localization.Localization$Builder");
        Object builder = builderClass.getConstructor().newInstance();
        Class<?> utils = type("org.telegram.localization.LocalizationUtils");
        String asset = (String) utils.getMethod("getLocalizationAsset", Locale.class).invoke(null, new Locale(language));
        require(asset != null);
        builderClass.getMethod("addResLocalizationIfAbsent", Context.class, String.class).invoke(builder, getTargetContext(), asset);
        builderClass.getMethod("addResLocalizationIfAbsent", Context.class, String.class).invoke(builder, getTargetContext(), "localization_en.bin");
        return builderClass.getMethod("build").invoke(builder);
    }

    private Object iosLangRequest(Class<?> bridge, Object prepared) throws Exception {
        Class<?> requestClass = type(bridge.getName() + "$Request");
        java.lang.reflect.Constructor<?> constructor = requestClass.getDeclaredConstructor(int.class, String.class,
                type(bridge.getName() + "$Callback"));
        constructor.setAccessible(true);
        Object request = constructor.newInstance(0, "rustgram-ci-ios", null);
        privateSet(request, "prepared", prepared);
        return request;
    }

    private static void iosLangCancel(Object request) {
        try { request.getClass().getMethod("cancel").invoke(request); }
        catch (Exception error) { throw new RuntimeException(error); }
    }

    private Dialog iosLangDialog(Object language, Runnable apply) throws Exception {
        Object builder = type(UI + "Components.AlertsCreator").getMethod("createLanguageAlert",
                type(UI + "LaunchActivity"), type(TL + "TL_langPackLanguage"), boolean.class, Runnable.class)
                .invoke(null, activity, language, true, apply);
        require(builder != null);
        return (Dialog) builder.getClass().getMethod("show").invoke(builder);
    }

    private static boolean iosLangHasText(View view, String text) throws Exception {
        if (view instanceof TextView && ((TextView) view).getText().toString().contains(text)) return true;
        // Telegram's SimpleTextView and AnimatedTextView draw text directly on
        // Canvas. Their public accessors expose the actual localized title.
        if (!(view instanceof TextView)) {
            try {
                Object value = view.getClass().getMethod("getText").invoke(view);
                if (value instanceof CharSequence && value.toString().contains(text)) return true;
            } catch (NoSuchMethodException ignored) { }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (iosLangHasText(group.getChildAt(i), text)) return true;
        }
        return false;
    }

    private void iosLangScreenshot(String name) throws Exception {
        Bitmap image = getUiAutomation().takeScreenshot();
        require(image != null);
        try (FileOutputStream stream = new FileOutputStream(new File(output, name + ".png"))) {
            checkScreenshot(image);
            require(image.compress(Bitmap.CompressFormat.PNG, 100, stream));
        } finally { image.recycle(); }
    }

    private static void awaitIosLangDeleted(File file) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        while (file.exists() || new File(file + ".bak").exists() || new File(file + ".new").exists()) {
            if (SystemClock.uptimeMillis() >= deadline) throw new ProbeFailure("staged language cache remains");
            SystemClock.sleep(25);
        }
    }

    private static void restoreIosLangPreference(SharedPreferences preferences, Map<String, ?> before, String key) {
        SharedPreferences.Editor editor = preferences.edit();
        if (before.containsKey(key)) editor.putString(key, (String) before.get(key)); else editor.remove(key);
        require(editor.commit());
    }

    private void checkIosLangFormats(Class<?> bridge, JSONObject report) throws Exception {
        Method convert = bridge.getDeclaredMethod("nativeConvert", String.class, String.class);
        convert.setAccessible(true);
        JSONObject source = new JSONObject(), templates = new JSONObject();
        Map<String, Character> conversions = new LinkedHashMap<>();
        String directives = "@sSdiuoxXfFeEgGaAcC", flags = "-+ #0,(";
        int candidates = 0;
        for (int c = 0; c < directives.length(); c++) {
            char conversion = directives.charAt(c);
            String expected = "@sS".indexOf(conversion) >= 0 ? "%s"
                    : "diuoxX".indexOf(conversion) >= 0 ? "%d"
                    : "aA".indexOf(conversion) >= 0 ? "%a"
                    : "cC".indexOf(conversion) >= 0 ? "%c" : "%f";
            for (int mask = 0; mask < 1 << flags.length(); mask++) {
                StringBuilder selectedFlags = new StringBuilder();
                for (int bit = 0; bit < flags.length(); bit++) if ((mask & 1 << bit) != 0) selectedFlags.append(flags.charAt(bit));
                for (String width : new String[] {"", "12"}) for (String precision : new String[] {"", ".3"}) {
                    String key = "Probe" + candidates++;
                    source.put(key, "before %" + selectedFlags + width + precision + conversion + " after");
                    templates.put(key, expected);
                    conversions.put(key, conversion);
                }
            }
        }
        Object nativeResult = convert.invoke(null, source.toString(), templates.toString());
        require(nativeResult instanceof String);
        JSONObject converted = new JSONObject((String) nativeResult);
        int checks = 0;
        Set<Character> accepted = new HashSet<>();
        for (Map.Entry<String, Character> entry : conversions.entrySet()) {
            if (!converted.has(entry.getKey())) continue;
            char conversion = entry.getValue();
            Object[] values;
            if ("@sS".indexOf(conversion) >= 0) values = new Object[] {"Кирилиця 👩🏽‍💻 (╯°□°）╯︵ ┻━┻"};
            else if ("diuoxX".indexOf(conversion) >= 0) values = new Object[] {(byte) -7, (short) -7, -7, -7L, new java.math.BigInteger("-7")};
            else if ("cC".indexOf(conversion) >= 0) values = new Object[] {'Ж', (byte) 65, (short) 65, 65};
            else if ("aA".indexOf(conversion) >= 0) values = new Object[] {-1.25f, -1.25d};
            else values = new Object[] {-1.25f, -1.25d, new java.math.BigDecimal("-1.25")};
            for (Object value : values) {
                String.format(Locale.ROOT, converted.getString(entry.getKey()), value);
                checks++;
            }
            accepted.add(conversion);
        }
        require(accepted.size() == directives.length());
        JSONObject explicitSource = new JSONObject(), explicitTemplates = new JSONObject();
        explicitSource.put("Reordered", "%2$@ / %1$@");
        explicitTemplates.put("Reordered", "%1$s %2$s");
        explicitSource.put("Mixed", "%@ %ld %.2f %%");
        explicitTemplates.put("Mixed", "%s %d %f %%");
        explicitSource.put("Unicode", "  𝓢𝓮𝓽𝓽𝓲𝓷𝓰𝓼 👩🏽‍💻 (づ｡◕‿‿◕｡)づ \\n  ");
        explicitTemplates.put("Unicode", "plain");
        JSONObject explicit = new JSONObject((String) convert.invoke(null, explicitSource.toString(), explicitTemplates.toString()));
        require("B / A".equals(String.format(Locale.ROOT, explicit.getString("Reordered"), "A", "B")));
        require("Ж 7 1.25 %".equals(String.format(Locale.ROOT, explicit.getString("Mixed"), "Ж", 7L, 1.25d)));
        require(explicitSource.getString("Unicode").equals(explicit.getString("Unicode")));
        String[] invalid = {"%", "%p", "%n", "%*s", "%0$s", "%33$s", "%1$s %s", "%<s", "%#s",
                "%--12s", "%+ 12d", "%-012d", "%0d", "%.3d", "%1025s", "%.65f", "%llf", "%l@", "%2$s", "%s %s", "%d"};
        JSONObject rejectedSource = new JSONObject(), rejectedTemplates = new JSONObject();
        for (int i = 0; i < invalid.length; i++) {
            rejectedSource.put("Rejected" + i, invalid[i]);
            rejectedTemplates.put("Rejected" + i, "%s");
        }
        require(new JSONObject((String) convert.invoke(null, rejectedSource.toString(), rejectedTemplates.toString())).length() == 0);
        report.put("formatterCandidates", candidates);
        report.put("formatterAccepted", converted.length());
        report.put("formatterRuntimeChecks", checks + 2);
        report.put("formatterRejected", invalid.length);
        report.put("unicodePreserved", true);
    }

    // One deterministic, observational lane per disposable, firewalled emulator.
    // Authenticated-only pages receive a scoped fictional self, with no saved session.
    private void runQaLane() throws Exception {
        qaStarted = SystemClock.uptimeMillis();
        mark("fixtures-view-local-identity-disposable-offline-history");
        prepareFixtures();
        apply(qaStyle);
        main(() -> {
            android.content.res.Configuration device = activity.getResources().getConfiguration();
            mark("runtime-locales-" + device.getLocales().toLanguageTags() + "-font-scale-" + device.fontScale
                    + "-system-night-mask-" + (device.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    + "-app-dark-" + type(UI + "ActionBar.Theme").getMethod("isCurrentThemeDark").invoke(null));
        });
        main(() -> { checkOffline(); seedHistory(false); });
        String[] targets = {
                null, null, UI + "ThemeActivity", UI + "PrivacySettingsActivity",
                UI + "NotificationsSettingsActivity", UI + "DataSettingsActivity",
                UI + "FiltersSetupActivity", UI + "SessionsActivity", UI + "LiteModeSettingsActivity",
                UI + "LanguageSelectActivity", PREFS + "AppearancePreferencesEntry",
                PREFS + "ChatsPreferencesEntry", PREFS + "MessagesAndProfilesPreferencesEntry",
                PREFS + "BannerAndActivityPreferencesEntry", PREFS + "RustEnginePreferencesEntry",
                PREFS + "PluginsPreferencesEntry", "me.s0nd3r.rustgram.core.RustThemePickerActivity",
                UI + "ProfileActivity"
        };
        // Fixed work, no random navigation, setting changes, sends, or network-dependent waits.
        // Usually about 1-3 minutes including startup; slow/blocked UI operations still fail
        // through the existing 30s main-thread / 10s navigation timeouts and CI job timeout.
        for (int pass = 1; pass <= 6; pass++) {
            qaPass = pass;
            if (SystemClock.uptimeMillis() - qaStarted > 150000)
                throw new ProbeFailure("lane-budget-exceeded-before-pass-" + pass);
            mark("pass-" + pass + "-begin");
            final String name = "pass-" + pass;
            Step visit = () -> {
                switch (qaLane) {
                    case 1:
                        observeQaPage(qaStyle + "-" + name + "-main-settings", settings);
                        break;
                    case 18:
                        conversation(qaStyle, true, qaStyle + "-" + name + "-live-chat");
                        break;
                    case 19:
                        conversation(qaStyle, false, qaStyle + "-" + name + "-dialogs");
                        break;
                    case 20:
                        modal(qaStyle, false);
                        modal(qaStyle, true);
                        if (qaStyle != 2) composePicker(qaStyle, settings);
                        checkState(qaStyle, settings);
                        break;
                    default:
                        Bundle args = null;
                        if (qaLane == 17) {
                            args = new Bundle();
                            args.putLong("user_id", ADA);
                        }
                        screen(qaStyle, name + "-" + targets[qaLane].substring(targets[qaLane].lastIndexOf('.') + 1),
                                targets[qaLane], args);
                }
            };
            Step preparedVisit = qaLane == 8 ? () -> withLiteModeDefaults(visit) : visit;
            if ((qaLane >= 2 && qaLane <= 9) || qaLane == 12 || qaLane == 16
                    || qaLane == 17 || qaLane == 19) withOfflineSelf(preparedVisit);
            else preparedVisit.run();
            main(this::checkOffline);
            checkState(qaStyle, settings);
            mark(name + "-passed-elapsed-ms-" + (SystemClock.uptimeMillis() - qaStarted));
        }
        capture(qaStyle + "-lane-complete-settings", settings);
        if (!missing.isEmpty()) throw new ProbeFailure("missing=" + String.join(",", missing));
    }

    private void observeQaPage(String name, Object page) throws Exception {
        if (page == settings) main(() -> {
            View root = (View) base.getMethod("getFragmentView").invoke(page);
            View list = find(root, type(UI + "Components.RecyclerListView"));
            if (list != null) list.getClass().getMethod("scrollToPosition", int.class).invoke(list, 0);
        });
        settle();
        awaitNavigationIdle(name + "-before-observe");
        mark(name + "-visible");
        try { requireQaContent(page); }
        catch (Exception | AssertionError failure) {
            if (failureStage == null) failureStage = stage;
            try { capture(name, page); }
            catch (Exception | AssertionError captureFailure) { failure.addSuppressed(captureFailure); }
            throw failure;
        }
        checkState(qaStyle, page);
        capture(name, page);
        for (int scroll = 1; scroll <= 3; scroll++) {
            mark(name + "-scroll-" + scroll);
            scrollPage(page); // Empty/short offline lists may legitimately remain stationary.
            requireQaContent(page);
            capture(name + "-scroll-" + scroll, page);
            checkState(qaStyle, page);
            main(this::checkFixtureIdentity);
        }
    }

    private void requireQaContent(Object page) throws Exception {
        // Chat/dialog rows draw their text on Canvas; conversation() checks the Ada
        // rows explicitly. Counting TextViews would reject legitimate production UI.
        if (qaLane == 18 || qaLane == 19)
            main(() -> bounds("conversation-root", (View) base.getMethod("getFragmentView").invoke(page)));
        else requireVisibleContent(page);
    }

    private String qaPrefix() { return "qa-lane-" + qaLane + "-style-" + qaStyle + "-"; }

    private void runScreens() throws Exception {
        prepareFixtures();
        mark("chat");
        main(this::attachCells);
        mark("chat-first-frame");
        settle();
        HashSet<Integer> captured = new HashSet<>();
        Map<String, Rect> ios = new LinkedHashMap<>();
        for (int style : new int[]{2, 3, 1, 0, 3, 2}) {
            apply(style);
            String name = style + "-cells-draft" + (captured.add(style) ? "" : "-return");
            mark(name + "-check");
            main(() -> {
                require(editor.isShown() && DRAFT.contentEquals((CharSequence) type(UI + "Components.ChatActivityEnterView")
                        .getMethod("getFieldText").invoke(editor)));
                if (style == 2 || style == 3) checkBounds(ios);
                else require(find(cells, type(UI + "Cells.ChatMessageCell")).isShown());
            });
            capture(name, settings);
        }
        main(() -> {
            content.removeView(cells);
            type(UI + "Components.ChatActivityEnterView").getMethod("onDestroy").invoke(editor);
        });
        for (int style : new int[]{0, 1, 3, 2}) {
            apply(style);
            capture(style + "-settings", settings);
            attempt(style + "-rg-home", () -> screen(style, "rg-home", PREFS + "CGPreferencesEntry", null));
            attempt(style + "-rg-chats", () -> screen(style, "rg-chats", PREFS + "ChatsPreferencesEntry", null));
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
            recordThemeState("palette-" + id);
            require(preset.equals(theme.getMethod("selectedPickerId").invoke(null)));
            require((Boolean) type(UI + "ActionBar.Theme").getMethod("isCurrentThemeDark").invoke(null) == darkPass);
        });
    }

    private void recordThemeState(String at) throws Exception {
        Class<?> colors = type(UI + "ActionBar.Theme");
        Object active = colors.getMethod("getActiveTheme").invoke(null);
        Object night = colors.getMethod("getCurrentNightTheme").invoke(null);
        mark("theme-state-" + at + "-expected-dark-" + darkPass
                + "-actual-dark-" + colors.getMethod("isCurrentThemeDark").invoke(null)
                + "-active-is-night-" + (active == night)
                + "-auto-night-" + colors.getField("selectedAutoNightType").getInt(null)
                + "-system-night-" + (activity.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                + "-palette-" + theme.getMethod("selectedPickerId").invoke(null));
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

    private View findScrollableList(View view) {
        if (view.canScrollVertically(1)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = findScrollableList(group.getChildAt(i));
                if (child != null) return child;
            }
        }
        return null;
    }

    private void runLiveScreens() throws Exception {
        attempt("history", () -> main(() -> seedHistory(false)));
        for (int id : new int[]{0, 1, 3, 2}) {
            apply(id);
            if (id != 0) selectPalette(id);
            if (id == 1 || id == 3) {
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
        attempt(id + "-telegram-settings", () -> telegramSettingsScreens(id));
        attempt(id + "-colored-profile", () -> coloredProfile(id));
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
        var day = colors.getMethod("getCurrentTheme");
        var nightSlot = colors.getMethod("getCurrentNightTheme");
        Field policy = colors.getField("selectedAutoNightType");
        var applyTheme = colors.getMethod("applyTheme", type(UI + "ActionBar.Theme$ThemeInfo"), boolean.class, boolean.class);
        Object[] original = new Object[3];
        int[] originalPolicy = new int[1];
        boolean[] fixturePolicyApplied = new boolean[1];
        Map<String, Object> persisted = new HashMap<>();
        main(() -> {
            original[0] = active.invoke(null);
            original[1] = day.invoke(null);
            original[2] = nightSlot.invoke(null);
            originalPolicy[0] = policy.getInt(null);
            require(original[0] != null && original[1] != null);
            Map<String, ?> values = config.getAll();
            for (String key : new String[]{"theme", "nighttheme", "selectedAutoNightType"}) {
                if (values.containsKey(key)) persisted.put(key, values.get(key));
                mark("dark-theme-persisted-before-" + key + "-" + preferenceValue(persisted, key));
            }
        });
        try {
            main(() -> {
                Object night = nightSlot.invoke(null);
                require(night != null && night == colors.getMethod("getTheme", String.class).invoke(null, "Dark Blue"));
                // Queued day-policy callbacks must also resolve to the fixture's night theme.
                // The three-argument API changes the runtime day slot even with save=false.
                policy.setInt(null, 0);
                fixturePolicyApplied[0] = true;
                applyTheme.invoke(null, night, false, false);
                require(active.invoke(null) == night && day.invoke(null) == night && nightSlot.invoke(null) == original[2]);
            });
            darkPass = true;
            if (settingsOnly) {
                apply(2);
                rustGramSettings(2, true);
                return;
            }
            for (int id : new int[]{0, 1, 3, 2}) {
                apply(id);
                // Verify restoration before any explicit selection could hide a lost palette.
                if (id != 0) {
                    checkPalette(id);
                    selectPalette(id);
                }
                attempt(id + "-settings", () -> capture(id + "-settings", settings));
                attempt(id + "-rg-home", () -> screen(id, "rg-home", PREFS + "CGPreferencesEntry", null));
                attempt(id + "-rg-chats", () -> screen(id, "rg-chats", PREFS + "ChatsPreferencesEntry", null));
                Bundle profile = new Bundle();
                profile.putLong("user_id", ADA);
                attempt(id + "-profile", () -> screen(id, "profile", UI + "ProfileActivity", profile));
                liveScreens(id);
            }
        } finally {
            darkPass = false;
            try {
                awaitNavigationIdle("dark-theme-before-restore");
            } finally {
                main(() -> {
                    try {
                        try {
                            try {
                                applyTheme.invoke(null, original[1], false, false);
                            } finally {
                                applyTheme.invoke(null, original[0], false, true);
                            }
                        } finally {
                            policy.setInt(null, originalPolicy[0]);
                        }
                        require(active.invoke(null) == original[0] && day.invoke(null) == original[1]
                                && nightSlot.invoke(null) == original[2] && policy.getInt(null) == originalPolicy[0]);
                    } finally {
                        try {
                            Map<String, ?> values = config.getAll();
                            Map<String, Object> beforeRestore = new HashMap<>();
                            for (String key : new String[]{"theme", "nighttheme", "selectedAutoNightType"}) {
                                if (values.containsKey(key)) beforeRestore.put(key, values.get(key));
                                mark("dark-theme-persisted-before-policy-restore-" + key + "-" + preferenceValue(beforeRestore, key));
                            }
                            boolean unchangedPolicy = persisted.containsKey("selectedAutoNightType") == beforeRestore.containsKey("selectedAutoNightType")
                                    && java.util.Objects.equals(persisted.get("selectedAutoNightType"), beforeRestore.get("selectedAutoNightType"));
                            // ThemeActivity.onFragmentDestroy saves our runtime policy 0.
                            // Restore only that lifecycle write, never changed theme slots.
                            if (!unchangedPolicy) {
                                if (!fixturePolicyApplied[0] || !Integer.valueOf(0).equals(beforeRestore.get("selectedAutoNightType")))
                                    throw new ProbeFailure("dark-theme-unexpected-persisted-policy expected="
                                            + preferenceValue(persisted, "selectedAutoNightType") + " actual="
                                            + preferenceValue(beforeRestore, "selectedAutoNightType"));
                                mark("dark-theme-expected-ThemeActivity-destroy-policy-0-save");
                            }
                            for (String key : new String[]{"theme", "nighttheme"}) {
                                if (persisted.containsKey(key) != beforeRestore.containsKey(key)
                                        || !java.util.Objects.equals(persisted.get(key), beforeRestore.get(key)))
                                    throw new ProbeFailure("dark-theme-persisted-slot-changed key=" + key + " expected="
                                            + preferenceValue(persisted, key) + " actual=" + preferenceValue(beforeRestore, key));
                            }
                        } finally {
                            try {
                                writeOverrides(Map.of("selectedAutoNightType", 0), persisted);
                            } finally {
                                Map<String, Object> after = new HashMap<>();
                                Map<String, ?> values = config.getAll();
                                for (String key : new String[]{"theme", "nighttheme", "selectedAutoNightType"}) {
                                    if (values.containsKey(key)) after.put(key, values.get(key));
                                    mark("dark-theme-persisted-after-" + key + "-" + preferenceValue(after, key));
                                }
                                if (!persisted.equals(after)) throw new ProbeFailure("dark-theme-persisted-preferences-changed");
                            }
                        }
                    }
                });
            }
        }
    }

    private void attempt(String name, Step step) {
        if (darkPass) name = "dark-" + name;
        mark(name);
        try {
            step.run();
        } catch (Exception | AssertionError failure) {
            recordFailure(name, failure);
            Throwable root = appFailure(failure);
            missing.add(name);
            mark(name + "-missing-" + root.getClass().getSimpleName()
                    + (root instanceof ProbeFailure ? "-" + root.getMessage() : ""));
        }
    }

    private static Throwable appFailure(Throwable failure) {
        while ((failure instanceof java.lang.reflect.InvocationTargetException || failure instanceof java.util.concurrent.ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }

    private void recordFailure(String name, Throwable failure) {
        if (qaLane > 0 && !name.startsWith(qaPrefix())) name = qaPrefix() + name;
        android.util.Log.e("StyleProbe", name, failure);
        if (output == null) return;
        try (PrintWriter writer = new PrintWriter(new FileOutputStream(new File(output, "failures.txt"), true))) {
            writer.println(name);
            failure.printStackTrace(writer);
        } catch (Exception loggingFailure) {
            android.util.Log.e("StyleProbe", "Cannot write failure stack", loggingFailure);
        }
    }

    // These pages read getCurrentUser() even on a fresh AVD. Never call saveConfig or
    // setCurrentUser (which also emits authentication-related notifications).
    private void withOfflineSelf(Step scenario) throws Exception {
        Class<?> cls = type(MESSENGER + "UserConfig");
        Object uc = cls.getMethod("getInstance", int.class).invoke(null, 0);
        Field user = cls.getDeclaredField("currentUser"), uid = cls.getField("clientUserId");
        user.setAccessible(true);
        Object[] previous = new Object[2];
        boolean[] restoreRequired = new boolean[1];
        SharedPreferences auth = getTargetContext().getSharedPreferences("userconfing", Context.MODE_PRIVATE);
        Object persistedUser = auth.getAll().get("user");
        if (stress) require(persistedUser == null);
        Throwable scenarioFailure = null;
        try {
            main(() -> {
                checkOffline();
                require(!offlineSelfActive && localUser != null);
                previous[0] = user.get(uc);
                previous[1] = uid.getLong(uc);
                restoreRequired[0] = true;
                user.set(uc, localUser);
                uid.setLong(uc, 800100L);
                offlineSelfActive = true;
                checkFixtureIdentity();
            });
            scenario.run();
        } catch (Exception | AssertionError failure) {
            if (qaLane > 0 && failureStage == null) failureStage = stage;
            scenarioFailure = failure;
            throw failure;
        } finally {
            try {
                main(() -> {
                    if (restoreRequired[0]) {
                        try { user.set(uc, previous[0]); }
                        finally {
                            try { uid.setLong(uc, (Long) previous[1]); }
                            finally { offlineSelfActive = false; }
                        }
                    }
                    checkOffline();
                    // Profile visits schedule saveConfig(true) when the app goes idle. Only the
                    // fresh, air-gapped stress AVD has a synthetic self and no saved account.
                    if (stress && restoreRequired[0] && persistedUser == null && auth.contains("user")) {
                        auth.edit().remove("user").apply();
                        mark("profile-cleared-ephemeral-self");
                    }
                    require(java.util.Objects.equals(persistedUser, auth.getAll().get("user")));
                });
            } catch (Exception | AssertionError cleanupFailure) {
                if (scenarioFailure == null) throw cleanupFailure;
                scenarioFailure.addSuppressed(cleanupFailure);
            }
        }
    }

    private void rustGramSettings(int style, boolean checkRoutes) throws Exception {
        Class<?> home = type(PREFS + "CGPreferencesEntry");
        Object[] page = new Object[1];
        main(() -> {
            page[0] = home.getConstructor().newInstance();
            present(page[0]);
        });
        try {
            awaitNavigationIdle("rg-settings-open");
            requireVisibleContent(page[0]);
            capture(style + "-rg-native-settings", page[0]);
            if (!checkRoutes) {
                return;
            }

            String[] targets = {
                    PREFS + "GeneralPreferencesEntry", PREFS + "AppearancePreferencesEntry",
                    PREFS + "ChatsPreferencesEntry", PREFS + "PrivacyPreferencesEntry",
                    PREFS + "PluginsPreferencesEntry", "me.s0nd3r.rustgram.cosmetics.ProfileCustomizationActivity",
                    PREFS + "RustEnginePreferencesEntry", PREFS + "RustOtherSettingsEntry",
                    PREFS + "AboutPreferencesEntry", "me.s0nd3r.rustgram.botstudio.ui.BotStudioListActivity"
            };
            int[] ids = {1, 2, 3, 4, 5, 6, 7, 8, 9, 11};
            for (int i = 0; i < ids.length; i++) {
                final int id = ids[i];
                Class<?> target = type(targets[i]);
                Step visit = () -> {
                    try {
                        openRustGramSetting(page[0], id, target);
                        capture(style + "-rg-native-route-" + id, readTop());
                        requireVisibleContent(readTop());
                    } finally {
                        closeRustGramSetting(page[0]);
                    }
                    mark("rg-settings-route-" + id + "-passed");
                };
                if (id == 6 || id == 11) {
                    withOfflineSelf(visit);
                } else {
                    visit.run();
                }
            }
            checkRustGramToggle(page[0], 1, type(targets[0]), 27, "RG_ArchiveOnPull");
            checkRustGramToggle(page[0], 3, type(targets[2]), 35, "RG_HideDateOnScroll");
            checkRustGramToggle(page[0], 4, type(targets[3]), 16, "RG_StripUrlTrackers");
        } finally {
            if (readTop() != settings) {
                closeRustGramSetting(settings);
            }
        }
    }

    private Object readTop() throws Exception {
        Object[] result = new Object[1];
        main(() -> result[0] = top());
        return result[0];
    }

    private View rustGramList(Object page) throws Exception {
        Field field = type(PREFS + "BaseCGPreferencesEntry").getDeclaredField("listView");
        field.setAccessible(true);
        return (View) field.get(page);
    }

    private Object rustGramAdapter(View list) throws Exception {
        return type(UI + "Components.UniversalRecyclerView").getField("adapter").get(list);
    }

    private Object rustGramItem(Object adapter, int id) throws Exception {
        Object item = type(UI + "Components.UniversalAdapter").getMethod("findItem", int.class).invoke(adapter, id);
        if (item == null) throw new ProbeFailure("rg-settings-row-missing id=" + id);
        return item;
    }

    private void openRustGramSetting(Object home, int id, Class<?> expected) throws Exception {
        main(() -> {
            require(top() == home);
            View list = rustGramList(home);
            Object item = rustGramItem(rustGramAdapter(list), id);
            var click = home.getClass().getDeclaredMethod("onClick", type(UI + "Components.UItem"), View.class,
                    int.class, float.class, float.class);
            click.setAccessible(true);
            click.invoke(home, item, list, -1, 0f, 0f);
            Object actual = top();
            if (!expected.isInstance(actual)) {
                throw new ProbeFailure("rg-settings-route-" + id + " expected=" + expected.getName()
                        + " actual=" + (actual == null ? "<null>" : actual.getClass().getName()));
            }
        });
        awaitNavigationIdle("rg-settings-route-" + id);
    }

    private void closeRustGramSetting(Object expected) throws Exception {
        awaitNavigationIdle("rg-settings-before-back");
        main(() -> {
            Object page = top();
            if (page != expected) require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page, true));
        });
        awaitNavigationIdle("rg-settings-after-back");
        main(() -> require(top() == expected));
    }

    private void glassBannerMotion() throws Exception {
        Object overlay = field(activity, "inAppNotificationOverlay");
        require(overlay instanceof View);
        View banner = (View) field(overlay, "bannerContainer");
        Object spring = field(overlay, "springY");
        Class<?> overlayType = overlay.getClass();
        var show = overlayType.getMethod("showNotification", int.class, long.class, long.class, int.class,
                String.class, String.class, type(TL + "User"), type(TL + "Chat"));
        var dismiss = overlayType.getDeclaredMethod("hideAnimated", float.class, float.class);
        dismiss.setAccessible(true);
        var isRunning = spring.getClass().getMethod("isRunning");
        var resolver = getTargetContext().getContentResolver();
        String scale = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE;
        String previousScale = android.provider.Settings.Global.getString(resolver, scale);
        Step replacement = () -> show.invoke(overlay, 0, 800100L, 0L, 2,
                "New message", "The latest notification stays visible.", null, null);
        main(() -> show.invoke(overlay, 0, 800100L, 0L, 1,
                "First message", "Disposable Liquid Glass fixture.", null, null));
        try {
            settle();
            main(() -> {
                require(banner.isShown() && banner.getTranslationY() == 0f);
                dismiss.invoke(overlay, 0f, 0f);
            });
            long deadline = SystemClock.uptimeMillis() + 2000;
            boolean[] reversed = {false};
            do {
                main(() -> {
                    float before = banner.getTranslationY();
                    if (before >= -1f || !(Boolean) isRunning.invoke(spring)) return;
                    replacement.run();
                    require(banner.getTranslationY() == before && (Boolean) isRunning.invoke(spring));
                    reversed[0] = true;
                });
                if (!reversed[0]) SystemClock.sleep(16);
            } while (!reversed[0] && SystemClock.uptimeMillis() < deadline);
            require(reversed[0]);
            settle();
            main(() -> require(banner.isShown() && banner.getTranslationX() == 0f && banner.getTranslationY() == 0f));
            iosLangScreenshot("glass-banner-replacement");

            getUiAutomation().adoptShellPermissionIdentity("android.permission.WRITE_SECURE_SETTINGS");
            try {
                require(android.provider.Settings.Global.putString(resolver, scale, "0"));
                main(() -> {
                    overlayType.getMethod("hideImmediate").invoke(overlay);
                    replacement.run();
                    require(banner.isShown() && banner.getTranslationY() == 0f && !(Boolean) isRunning.invoke(spring));
                    dismiss.invoke(overlay, 0f, 0f);
                    require(!banner.isShown());
                });
            } finally {
                try { require(android.provider.Settings.Global.putString(resolver, scale, previousScale)); }
                finally { getUiAutomation().dropShellPermissionIdentity(); }
            }
        } finally {
            main(() -> overlayType.getMethod("hideImmediate").invoke(overlay));
        }
        mark("glass-banner-motion-passed");
    }

    private void pluginScreens() throws Exception {
        Object parent = readTop();
        Class<?> plugins = type(PREFS + "PluginsPreferencesEntry");
        main(() -> present(plugins.getConstructor().newInstance()));
        awaitNavigationIdle("plugins-list");
        Object list = readTop();
        require(plugins.isInstance(list));
        awaitPluginRow(list, "rg_probe_hook_error".hashCode());
        capture("plugins-list", list);

        tapRustGramToggle("rg_probe_ok".hashCode());
        Object detail = readTop();
        require(detail.getClass().getName().equals(PREFS + "RustPluginSettingsActivity"));
        awaitPluginRow(detail, 101);
        capture("plugins-settings", detail);
        tapRustGramToggle(101);
        Field selectorMenu = detail.getClass().getDeclaredField("selectorMenu");
        selectorMenu.setAccessible(true);
        Class<?> itemOptions = type(UI + "Components.ItemOptions");
        main(() -> {
            Object menu = selectorMenu.get(detail);
            require(menu != null && (Boolean) itemOptions.getMethod("isShown").invoke(menu));
            require(iosLangHasText((View) itemOptions.getMethod("getLayout").invoke(menu), "Warm tone"));
        });
        iosLangScreenshot("plugins-selector");
        main(() -> itemOptions.getMethod("dismiss").invoke(selectorMenu.get(detail)));
        settle();
        require(readTop() == detail);
        closeRustGramSetting(list);

        tapRustGramToggle("rg_probe_hook_error".hashCode());
        Object failed = readTop();
        require(failed.getClass() == detail.getClass());
        capture("plugins-diagnostics", failed);
        closeRustGramSetting(list);
        closeRustGramSetting(parent);
    }

    private void awaitPluginRow(Object page, int id) throws Exception {
        Class<?> adapter = type(UI + "Components.UniversalAdapter");
        var findItem = adapter.getMethod("findItem", int.class);
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            boolean[] found = {false};
            main(() -> {
                require(top() == page);
                found[0] = findItem.invoke(rustGramAdapter(rustGramList(page)), id) != null;
            });
            if (found[0]) return;
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new ProbeFailure("plugin-row-missing id=" + id);
    }

    private boolean rustGramChecked(int row) throws Exception {
        boolean[] checked = new boolean[1];
        main(() -> checked[0] = type(UI + "Components.UItem").getField("checked")
                .getBoolean(rustGramItem(rustGramAdapter(rustGramList(top())), row)));
        return checked[0];
    }

    private void tapRustGramToggle(int id) throws Exception {
        Class<?> recycler = type("androidx.recyclerview.widget.RecyclerView");
        Class<?> adapterClass = type(UI + "Components.UniversalAdapter");
        View[] list = new View[1];
        int[] position = {-1};
        main(() -> {
            list[0] = rustGramList(top());
            Object adapter = rustGramAdapter(list[0]);
            Object target = rustGramItem(adapter, id);
            var getItem = adapterClass.getMethod("getItem", int.class);
            int count = (Integer) adapterClass.getMethod("getItemCount").invoke(adapter);
            for (int i = 0; i < count; i++) {
                if (getItem.invoke(adapter, i) == target) {
                    position[0] = i;
                    break;
                }
            }
            require(position[0] >= 0);
            recycler.getMethod("scrollToPosition", int.class).invoke(list[0], position[0]);
        });
        var findHolder = recycler.getMethod("findViewHolderForAdapterPosition", int.class);
        Field itemView = type("androidx.recyclerview.widget.RecyclerView$ViewHolder").getField("itemView");
        Rect area = new Rect();
        long deadline = SystemClock.uptimeMillis() + 3000;
        do {
            main(() -> {
                Object holder = findHolder.invoke(list[0], position[0]);
                if (holder != null) ((View) itemView.get(holder)).getGlobalVisibleRect(area);
            });
            if (area.height() >= Math.round(36 * list[0].getResources().getDisplayMetrics().density)) {
                long now = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, area.centerX(), area.centerY(), 0);
                MotionEvent up = MotionEvent.obtain(now, now + 35, MotionEvent.ACTION_UP, area.centerX(), area.centerY(), 0);
                try {
                    sendPointerSync(down);
                    sendPointerSync(up);
                } finally {
                    down.recycle();
                    up.recycle();
                }
                settle();
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new ProbeFailure("rg-settings-toggle-not-visible id=" + id);
    }

    private void checkRustGramToggle(Object home, int category, Class<?> target, int row, String key) throws Exception {
        Object original = config.getAll().get(key);
        try {
            openRustGramSetting(home, category, target);
            boolean before = rustGramChecked(row);
            tapRustGramToggle(row);
            require(rustGramChecked(row) != before && config.getBoolean(key, before) != before);
            closeRustGramSetting(home);
            openRustGramSetting(home, category, target);
            require(rustGramChecked(row) != before);
            tapRustGramToggle(row);
            require(rustGramChecked(row) == before && config.getBoolean(key, !before) == before);
            mark("rg-settings-persistence-" + key + "-passed");
        } finally {
            main(() -> {
                SharedPreferences.Editor editor = config.edit();
                if (original instanceof Boolean) editor.putBoolean(key, (Boolean) original);
                else editor.remove(key);
                require(editor.commit());
            });
            if (readTop() != home) closeRustGramSetting(home);
        }
    }

    private void telegramSettingsScreens(int style) throws Exception {
        mark(style + "-telegram-settings-production-callback-physical-hit-test-and-back-handler-not-covered");
        int[] ids = {2, 3, 5, 6, 7, 8, 9, 10};
        String[] targets = {"ThemeActivity", "PrivacySettingsActivity", "NotificationsSettingsActivity",
                "DataSettingsActivity", "FiltersSetupActivity", "SessionsActivity", "LiteModeSettingsActivity", "LanguageSelectActivity"};
        withOfflineSelf(() -> {
            for (int i = 0; i < ids.length; i++) {
                final int itemId = ids[i];
                String name = style + "-telegram-" + targets[i];
                Class<?> destination = type(UI + targets[i]);
                Object[] opened = new Object[1];
                Step visit = () -> {
                    mark(name + "-click");
                    try {
                        main(() -> {
                            require(top() == settings);
                            Object list = field(settings, "listView");
                            Object adapter = type(UI + "Components.UniversalRecyclerView").getField("adapter").get(list);
                            Object item = type(UI + "Components.UniversalAdapter").getMethod("findItem", int.class).invoke(adapter, itemId);
                            if (item == null) throw new ProbeFailure("settings-item-" + itemId + "-absent");
                            var click = settings.getClass().getDeclaredMethod("onClick", type(UI + "Components.UItem"), View.class,
                                    int.class, float.class, float.class);
                            click.setAccessible(true);
                            mark(name + "-create");
                            click.invoke(settings, item, list, -1, 0f, 0f);
                            mark(name + "-present-animated");
                            opened[0] = top();
                            require(destination.isInstance(opened[0]) && opened[0] != settings);
                            if (itemId == 2 || itemId == 8) require((Integer) field(opened[0], "currentType") == 0);
                        });
                        settle();
                        mark(name + "-layout");
                        requireVisibleContent(opened[0]);
                        mark(name + "-draw");
                        capture(name, opened[0]);
                        mark(name + "-preferences-before-scroll");
                        checkUserPreferences(stage);
                        scrollPage(opened[0]);
                        requireVisibleContent(opened[0]);
                        capture(name + "-scrolled", opened[0]);
                        mark(name + "-preferences-after-scroll");
                        checkUserPreferences(stage);
                    } catch (Exception | AssertionError failure) {
                        recordFailure(name + "-open-layout-draw", failure);
                        throw failure;
                    } finally {
                        mark(name + "-back-animated");
                        awaitNavigationIdle(name + "-before-back");
                        main(() -> {
                            Object current = top();
                            if (current != settings) require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(current, true));
                        });
                        settle();
                        awaitNavigationIdle(name + "-after-back");
                        checkState(style, settings);
                        mark(name + "-passed");
                    }
                };
                if (itemId == 9) withLiteModeDefaults(visit);
                else visit.run();
            }
        });
    }

    private void withLiteModeDefaults(Step visit) throws Exception {
        checkUserPreferences("lite-defaults-before");
        Class<?> lite = type(MESSENGER + "LiteMode");
        int[] live = new int[2];
        main(() -> {
            live[0] = (Integer) lite.getMethod("getValue", boolean.class).invoke(null, true);
            live[1] = (Integer) lite.getMethod("getPowerSaverLevel").invoke(null);
        });
        Map<String, Object> original = expectedPreferences;
        Map<String, Object> keys = new HashMap<>();
        keys.put("lite_mode6", null);
        keys.put("lite_mode_battery_level", null);
        Map<String, Object> defaults = new HashMap<>();
        // onFragmentDestroy saves both live values, including previously absent defaults.
        // Predict those writes before opening the page; never adopt its output as expected.
        if (!config.contains("lite_mode6")) defaults.put("lite_mode6", live[0]);
        if (!config.contains("lite_mode_battery_level")) defaults.put("lite_mode_battery_level", live[1]);
        expectedPreferences = new HashMap<>(original);
        expectedPreferences.putAll(defaults);
        try {
            writeOverrides(defaults, defaults);
            checkUserPreferences("lite-defaults-prepared");
            visit.run();
            main(() -> {
                require((Integer) lite.getMethod("getValue", boolean.class).invoke(null, true) == live[0]);
                require((Integer) lite.getMethod("getPowerSaverLevel").invoke(null) == live[1]);
            });
        } finally {
            expectedPreferences = original;
            writeOverrides(keys, original);
            checkUserPreferences("lite-defaults-restored");
        }
    }

    private void requireVisibleContent(Object page) throws Exception {
        main(() -> {
            View root = (View) base.getMethod("getFragmentView").invoke(page);
            Object actual = top();
            int count = root == null ? 0 : visibleText(root);
            if (actual != page || root == null || !root.isShown() || count < 2)
                throw new ProbeFailure("visible-content expectedPage=" + page.getClass().getName()
                        + " actualPage=" + (actual == null ? "<null>" : actual.getClass().getName())
                        + " samePage=" + (actual == page) + " visibleTextViews=" + count
                        + " root=" + (root == null ? "<null>" : "shown=" + root.isShown()
                        + ",attached=" + root.isAttachedToWindow() + ",focus=" + root.hasWindowFocus()
                        + ",bounds=" + screenBounds(root).toShortString()));
        });
    }

    private void coloredProfile(int style) throws Exception {
        Class<?> controller = type(MESSENGER + "MessagesController");
        Object mc = controller.getMethod("getInstance", int.class).invoke(null, 0);
        Field catalog = controller.getField("profilePeerColors");
        Object originalCatalog = catalog.get(mc);
        Object ada = controller.getMethod("getUser", Long.class).invoke(mc, ADA);
        require(ada != null);
        Field profileColor = type(TL + "User").getField("profile_color");
        Object originalColor = profileColor.get(ada);
        Map<String, Object> keys = new HashMap<>(), values = new HashMap<>();
        for (String key : new String[]{"AP_ProfileDesign", "CP_ProfileBackgroundColor"}) keys.put(key, null);
        Map<String, Object> originalPreferences = new HashMap<>();
        for (String key : keys.keySet()) if (config.contains(key)) originalPreferences.put(key, config.getAll().get(key));
        // All six channels intentionally equal: the real PeerColor background has an
        // unambiguous pixel oracle, independent of radial/backdrop interpolation.
        int light = 0xff397567, night = 0xff284e68;
        Object fixtureCatalog = type(MESSENGER + "MessagesController$PeerColors")
                .getMethod("fromString", int.class, String.class)
                .invoke(null, 1, "#42{" + light + "@" + night + "}");
        Object fixtureColor = type(TL + "TL_peerColor").getConstructor().newInstance();
        set(fixtureColor, "flags", 1);
        set(fixtureColor, "color", 42);
        Bitmap banner = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(banner);
        Paint paint = new Paint();
        paint.setColor(0xffa95b48);
        canvas.drawRect(0, 0, 80, 90, paint);
        paint.setColor(0xffc39b51);
        canvas.drawRect(80, 0, 160, 90, paint);
        Class<?> lite = type(MESSENGER + "LiteMode"), shared = type(MESSENGER + "SharedConfig");
        Field mask = lite.getDeclaredField("value"), performance = shared.getDeclaredField("overrideDevicePerformanceClass");
        mask.setAccessible(true);
        performance.setAccessible(true);
        int originalMask = (Integer) lite.getMethod("getValue", boolean.class).invoke(null, true);
        int originalPerformance = performance.getInt(null);
        int blurFlags = lite.getField("FLAG_CHAT_BLUR").getInt(null) | lite.getField("FLAG_LIQUID_GLASS").getInt(null);
        try {
            main(() -> { catalog.set(mc, fixtureCatalog); profileColor.set(ada, fixtureColor); });
            for (int design : new int[]{1, 2}) {
                // Cherrygram tints the profile with the night peer palette even in a light theme.
                int expectedBackground = design == 1 ? night : (darkPass ? night : light);
                values.put("AP_ProfileDesign", design);
                values.put("CP_ProfileBackgroundColor", true);
                writeOverrides(keys, values);
                for (int blur : design == 1 ? new int[]{-1, 1, 0} : new int[]{-1}) {
                main(() -> {
                    mask.setInt(null, blur < 0 ? originalMask : blur == 1 ? originalMask | blurFlags : originalMask & ~blurFlags);
                    performance.setInt(null, blur < 0 ? originalPerformance : shared.getField("PERFORMANCE_CLASS_HIGH").getInt(null));
                });
                Object[] page = new Object[1];
                String name = style + "-colored-profile-design" + design + (blur < 0 ? "" : blur == 1 ? "-blur-on" : "-blur-off");
                main(() -> {
                    int stored = (Integer) lite.getMethod("getValue", boolean.class).invoke(null, true);
                    int effectiveMask = (Integer) lite.getMethod("getValue").invoke(null);
                    int blurFlag = lite.getField("FLAG_CHAT_BLUR").getInt(null);
                    int liquidFlag = lite.getField("FLAG_LIQUID_GLASS").getInt(null);
                    boolean supported = (Boolean) lite.getMethod("isBlurSupported").invoke(null);
                    boolean litePowerSave = (Boolean) lite.getMethod("isPowerSaverApplied").invoke(null);
                    boolean systemPowerSave = ((PowerManager) activity.getSystemService(Context.POWER_SERVICE)).isPowerSaveMode();
                    boolean capable = (Boolean) shared.getMethod("canBlurChat").invoke(null);
                    boolean effective = (Boolean) lite.getMethod("isEnabled", int.class).invoke(null, blurFlag);
                    boolean liquid = (Boolean) lite.getMethod("isEnabled", int.class).invoke(null, liquidFlag);
                    Object glass = type("org.telegram.utils.glass.GlassEngine").getMethod("getCurrentGlassSettings").invoke(null);
                    Class<?> glassType = type("org.telegram.utils.glass.GlassSettings");
                    boolean engineBlur = glassType.getField("isBlurEnabled").getBoolean(glass);
                    boolean engineLiquid = glassType.getField("isLiquidGlassEnabled").getBoolean(glass);
                    mark(name + "-requested-" + blur + "-stored-" + stored + "-effective-mask-" + effectiveMask
                            + "-blur-enabled-" + effective + "-liquid-enabled-" + liquid
                            + "-engine-blur-" + engineBlur + "-engine-liquid-" + engineLiquid
                            + "-supported-" + supported + "-capable-" + capable
                            + "-lite-power-save-" + litePowerSave + "-system-power-save-" + systemPowerSave);
                    if (blur >= 0) require(((stored & blurFlags) == blurFlags) == (blur == 1));
                    boolean expected = supported && (effectiveMask & blurFlag) != 0;
                    boolean expectedEngineLiquid = style != 1 && style != 3 && liquid;
                    require(effective == expected);
                    require(liquid == ((effectiveMask & liquidFlag) != 0));
                    require(engineBlur == effective && engineLiquid == expectedEngineLiquid);
                    if (blur == 0) require(!effective && !liquid);
                    if (blur == 1 && (!effective || (style != 1 && style != 3 && !liquid))) {
                        String reason = !supported ? "unsupported-api" : litePowerSave || systemPowerSave ? "power-saving" : "effective-mask-excludes-blur";
                        mark(name + "-fallback-" + reason);
                        if (supported && !litePowerSave && !systemPowerSave) throw new ProbeFailure("requested-blur-on-unexpectedly-disabled");
                    }
                });
                try {
                    main(() -> {
                        Bundle args = new Bundle();
                        args.putLong("user_id", ADA);
                        page[0] = type(UI + "ProfileActivity").getConstructor(Bundle.class).newInstance(args);
                        present(page[0]);
                    });
                    settle();
                    main(() -> {
                        require(field(page[0], "peerColor") != null);
                        require(((Number) field(page[0], "cgMusicDim")).floatValue() == 0f);
                        // Only media loading is bypassed. ProfileActivity draws the
                        // real bitmap, fade mask, peer background and glass itself.
                        privateSet(page[0], "rustBannerBitmap", banner);
                        privateSet(page[0], "rustBannerVisible", true);
                        ((View) field(page[0], "topView")).setBackgroundColor(Color.BLACK);
                        require((Integer) field(field(page[0], "topView"), "currentColor") == Color.BLACK);
                        var refresh = page[0].getClass().getDeclaredMethod("refreshRustBannerForegroundColors");
                        refresh.setAccessible(true);
                        refresh.invoke(page[0]);
                    });
                    mark(name + "-bitmap-loader-bypass");
                    capture(name + "-expanded", page[0]);
                    main(() -> require(((Number) field(page[0], "extraHeight")).floatValue() > dp(8)));
                    profileColorSample(page[0], expectedBackground, name + "-expanded");
                    profileStatusRefresh(page[0], design, expectedBackground, name + "-expanded");
                    scrollPage(page[0]);
                    capture(name + "-collapsed-media-header", page[0]);
                    profileMediaHeaderSample(page[0], name + "-collapsed-media-header");
                    mark(name + "-passed");
                } finally {
                    try {
                        awaitNavigationIdle(name + "-before-back");
                        main(() -> {
                            if (page[0] != null && top() == page[0])
                                require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page[0], true));
                        });
                        awaitNavigationIdle(name + "-after-back");
                        main(() -> require(top() == settings));
                    } finally {
                        main(() -> {
                            if (page[0] != null) privateSet(page[0], "rustBannerBitmap", null);
                        });
                    }
                }
                }
            }
        } finally {
            try {
                main(() -> {
                    catalog.set(mc, originalCatalog);
                    profileColor.set(ada, originalColor);
                    mask.setInt(null, originalMask);
                    performance.setInt(null, originalPerformance);
                });
            } finally {
                try {
                    writeOverrides(keys, originalPreferences);
                } finally {
                    banner.recycle();
                }
            }
        }
        checkState(style, settings);
    }

    private void profileMediaHeaderSample(Object page, String name) throws Exception {
        Bitmap[] capture = new Bitmap[1];
        try {
            main(() -> {
                View topView = (View) field(page, "topView");
                View list = (View) field(page, "listView");
                View media = (View) field(page, "sharedMediaLayout");
                int mediaRow = (Integer) field(page, "sharedMediaRow");
                Object bar = fieldFrom(base, page, "actionBar");
                Class<?> actionBar = type(UI + "ActionBar.ActionBar");
                boolean search = (Boolean) actionBar.getMethod("isSearchFieldVisible").invoke(bar);
                float extra = ((Number) field(page, "extraHeight")).floatValue();
                float offset = ((Number) field(page, "searchTransitionOffset")).floatValue();
                float progress = ((Number) field(page, "mediaHeaderAnimationProgress")).floatValue();
                float blur = ((Number) field(page, "headerBlurFactor")).floatValue();
                boolean visible = (Boolean) field(page, "mediaHeaderVisible");
                Object animator = field(page, "headerAnimatorSet");
                int height = (Integer) actionBar.getMethod("getCurrentActionBarHeight").invoke(null);
                if ((Boolean) actionBar.getMethod("getOccupyStatusBar").invoke(bar)) {
                    height += type(MESSENGER + "AndroidUtilities").getField("statusBarHeight").getInt(null);
                }
                int y1 = (int) ((height + extra + offset) * (1f - progress));
                float mediaTop = list.getY() + media.getY() - ((Number) field(page, "pagesOverscanTop")).floatValue();
                mark(name + "-ownership-extra-" + extra + "-search-" + search + "-visible-" + visible
                        + "-progress-" + progress + "-blur-" + blur + "-animating-" + (animator != null)
                        + "-y1-" + y1 + "-media-top-" + mediaTop + "-row-" + mediaRow);
                require(top() == page && extra <= dp(1) && !search && mediaRow >= 0
                        && visible && progress == 1f && animator == null && y1 == 0);
                require(list.isShown() && media.isAttachedToWindow() && media.getParent() == list);
                Object holder = type("androidx.recyclerview.widget.RecyclerView")
                        .getMethod("findViewHolderForAdapterPosition", int.class).invoke(list, mediaRow);
                require(holder != null);
                View row = (View) type("androidx.recyclerview.widget.RecyclerView$ViewHolder").getField("itemView").get(holder);
                require(row == media && row.isAttachedToWindow() && row.getTop() <= 0);
                Object status = field(page, "onlineTextView");
                CharSequence actual = (CharSequence) type(UI + "ActionBar.SimpleTextView").getMethod("getText").invoke(status);
                CharSequence counter = (CharSequence) field(page, "mediaCounterText");
                View statusView = (View) status;
                require(counter != null && counter.length() > 0 && android.text.TextUtils.equals(actual, counter)
                        && statusView.isShown() && statusView.getAlpha() > 0f && statusView.getGlobalVisibleRect(new Rect()));
                View tabs = (View) type(UI + "Components.SharedMediaLayout").getField("scrollSlidingTextTabStrip").get(media);
                require(tabs != null && tabs.isShown() && tabs.getAlpha() > 0f && tabs.getGlobalVisibleRect(new Rect()));
                // TopView's only drawing below y1 is a gap above the pages' overscan.
                // Exclude that gap before requiring a fully transparent production capture.
                require(mediaTop <= 0 && topView.isShown() && topView.isAttachedToWindow()
                        && topView.getWidth() > 0 && topView.getHeight() > 0);
                capture[0] = Bitmap.createBitmap(topView.getWidth(), topView.getHeight(), Bitmap.Config.ARGB_8888);
                capture[0].eraseColor(Color.TRANSPARENT);
                var draw = topView.getClass().getDeclaredMethod("drawForCapture", Canvas.class);
                draw.setAccessible(true);
                draw.invoke(topView, new Canvas(capture[0]));
            });
            int[] row = new int[capture[0].getWidth()];
            for (int y = 0; y < capture[0].getHeight(); y++) {
                capture[0].getPixels(row, 0, row.length, 0, y, row.length, 1);
                for (int x = 0; x < row.length; x++) {
                    if (Color.alpha(row[x]) != 0) throw new ProbeFailure(name + "-profile-capture-not-transparent-x-"
                            + x + "-y-" + y + "-alpha-" + Color.alpha(row[x]));
                }
            }
            mark(name + "-production-profile-capture-all-pixels-transparent");
        } finally {
            if (capture[0] != null) capture[0].recycle();
        }
    }

    private void profileStatusRefresh(Object page, int design, int expectedBackground, String name) throws Exception {
        checkUserPreferences(name + "-before-refresh");
        profileStatusContrast(page, design, expectedBackground, name + "-before-refresh");
        main(() -> {
            var update = page.getClass().getDeclaredMethod("updateProfileData", boolean.class);
            update.setAccessible(true);
            update.invoke(page, false);
            ((View) base.getMethod("getFragmentView").invoke(page)).requestLayout();
        });
        settle();
        profileStatusContrast(page, design, expectedBackground, name + "-after-refresh");
        require(config.getInt("AP_ProfileDesign", -1) == design && config.getBoolean("CP_ProfileBackgroundColor", false));
        checkUserPreferences(name + "-after-refresh");
        // Do not reset the black witness or refresh foregrounds here: ordinary updates
        // must preserve both the production foreground and the peer-colour backdrop.
        profileColorSample(page, expectedBackground, name + "-after-refresh");
        capture(name + "-after-refresh", page);
    }

    private void profileStatusContrast(Object page, int design, int expectedBackground, String name) throws Exception {
        main(() -> {
            Object status = field(page, "onlineTextView");
            View view = (View) status;
            Class<?> textType = type(UI + "ActionBar.SimpleTextView");
            CharSequence text = (CharSequence) textType.getMethod("getText").invoke(status);
            require(top() == page && view.isShown() && view.getGlobalVisibleRect(new Rect())
                    && text != null && text.length() > 0 && Color.alpha(expectedBackground) == 255);
            require(((Number) field(page, "extraHeight")).floatValue() > dp(8));
            if (design == 1) {
                // Only the expanded Cherrygram header has the known dark peer backdrop.
                // A collapsed glass header can use a different surface altogether.
                require(((Number) field(page, "headerBlurFactor")).floatValue() == 0f);
            }
            Paint paint = (Paint) textType.getMethod("getPaint").invoke(status);
            int color = paint.getColor();
            double opacity = Color.alpha(color) / 255d;
            for (View layer = view; layer != null; layer = layer.getParent() instanceof View ? (View) layer.getParent() : null) {
                opacity *= layer.getAlpha();
            }
            int composited = Color.rgb(
                    (int) Math.round(Color.red(color) * opacity + Color.red(expectedBackground) * (1 - opacity)),
                    (int) Math.round(Color.green(color) * opacity + Color.green(expectedBackground) * (1 - opacity)),
                    (int) Math.round(Color.blue(color) * opacity + Color.blue(expectedBackground) * (1 - opacity)));
            double foreground = profileLuminance(composited), background = profileLuminance(expectedBackground);
            double contrast = (Math.max(foreground, background) + .05) / (Math.min(foreground, background) + .05);
            mark(name + (design == 1 ? "-status-required-minimum-4.5" : "-status-measurement-only-no-threshold")
                    + "-color-" + Integer.toHexString(color) + "-background-"
                    + Integer.toHexString(expectedBackground) + "-opacity-" + opacity + "-contrast-" + contrast);
            if (design == 1 && contrast < 4.5) throw new ProbeFailure(name + "-status-contrast-" + contrast + "-minimum-4.5");
        });
    }

    private static double profileLuminance(int color) {
        return .2126 * profileLinearChannel(Color.red(color)) + .7152 * profileLinearChannel(Color.green(color))
                + .0722 * profileLinearChannel(Color.blue(color));
    }

    private static double profileLinearChannel(int channel) {
        double value = channel / 255d;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }

    private void profileColorSample(Object page, int expected, String name) throws Exception {
        Rect[] header = new Rect[1];
        main(() -> {
            View top = (View) field(page, "topView");
            int[] xy = new int[2];
            top.getLocationOnScreen(xy);
            Object bar = fieldFrom(base, page, "actionBar");
            int height = (Integer) type(UI + "ActionBar.ActionBar").getMethod("getCurrentActionBarHeight").invoke(null);
            boolean status = (Boolean) type(UI + "ActionBar.ActionBar").getMethod("getOccupyStatusBar").invoke(bar);
            if (status) height += type(MESSENGER + "AndroidUtilities").getField("statusBarHeight").getInt(null);
            float extra = ((Number) field(page, "extraHeight")).floatValue();
            float search = ((Number) field(page, "searchTransitionOffset")).floatValue();
            float media = ((Number) field(page, "mediaHeaderAnimationProgress")).floatValue();
            float blur = ((Number) field(page, "headerBlurFactor")).floatValue();
            int barHeight = height;
            height = (int) ((barHeight + extra + search) * (1f - media));
            String geometry = "name=" + name + " barHeight=" + barHeight + " extra=" + extra + " search=" + search
                    + " media=" + media + " blur=" + blur + " drawnHeight=" + height + " shown=" + top.isShown()
                    + " attached=" + top.isAttachedToWindow() + " alpha=" + top.getAlpha()
                    + " bounds=" + new Rect(xy[0], xy[1], xy[0] + top.getWidth(), xy[1] + top.getHeight()).toShortString();
            mark(name + "-geometry-" + geometry);
            if (height <= dp(24) || !top.isShown()) throw new ProbeFailure("profile-sample-geometry " + geometry);
            // Empty leading margin; 2dp is outside names/actions' 14dp padding.
            // Both witness patches are below fadeEnd=.62*headerHeight and away from the seam.
            header[0] = new Rect(xy[0] + dp(2), xy[1] + Math.round(height * .82f),
                    xy[0] + dp(4), xy[1] + Math.round(height * .95f));
        });
        Bitmap shot = getUiAutomation().takeScreenshot();
        require(shot != null);
        Bitmap pixels = shot.getConfig() == Bitmap.Config.HARDWARE ? shot.copy(Bitmap.Config.ARGB_8888, false) : shot;
        try {
            Rect r = header[0];
            require(r.left >= 0 && r.top >= 0 && r.right <= pixels.getWidth() && r.bottom <= pixels.getHeight());
            int max = 0;
            for (int top : new int[]{r.top, r.bottom - dp(2)}) {
                for (int y = top; y < top + dp(2); y++) for (int x = r.left; x < r.right; x++) {
                    int actual = pixels.getPixel(x, y);
                    max = Math.max(max, Math.max(Math.abs(Color.red(actual) - Color.red(expected)),
                            Math.max(Math.abs(Color.green(actual) - Color.green(expected)), Math.abs(Color.blue(actual) - Color.blue(expected)))));
                }
            }
            mark(name + "-peer-color-sample-" + r.toShortString() + "-expected-" + Integer.toHexString(expected) + "-max-error-" + max);
            if (max > 24) throw new ProbeFailure("profile-color-expected-" + Integer.toHexString(expected) + "-max-error-" + max);
        } finally {
            if (pixels != shot) pixels.recycle();
            shot.recycle();
        }
    }

    private int visibleText(View view) throws ReflectiveOperationException {
        if (!view.isShown() || !view.getGlobalVisibleRect(new Rect())) return 0;
        int count = view instanceof TextView text && text.length() > 0 ? 1 : 0;
        if (settingsOnly && (UI + "ActionBar.SimpleTextView").equals(view.getClass().getName())) {
            CharSequence label = (CharSequence) view.getClass().getMethod("getText").invoke(view);
            return label != null && label.length() > 0 ? 1 : 0;
        }
        if (settingsOnly && "me.s0nd3r.rustgram.design.PreferenceRow".equals(view.getClass().getName())
                && view.getContentDescription() != null && view.getContentDescription().length() > 0) {
            return 1;
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) count += visibleText(group.getChildAt(i));
        return count;
    }

    private void scrollPage(Object page) throws Exception {
        Rect[] area = new Rect[1];
        main(() -> {
            View root = (View) base.getMethod("getFragmentView").invoke(page);
            View list = find(root, type(UI + "Components.RecyclerListView"));
            area[0] = screenBounds(list == null ? root : list);
            if (!root.hasWindowFocus() || !activity.hasWindowFocus())
                throw new ProbeFailure("scroll-window-not-focused page=" + page.getClass().getName()
                        + " bounds=" + area[0].toShortString() + " rootFocus=" + root.hasWindowFocus()
                        + " activityFocus=" + activity.hasWindowFocus());
        });
        Rect r = area[0];
        long start = SystemClock.uptimeMillis();
        for (int i = 0; i <= 12; i++) {
            int action = i == 0 ? android.view.MotionEvent.ACTION_DOWN : i == 12 ? android.view.MotionEvent.ACTION_UP : android.view.MotionEvent.ACTION_MOVE;
            android.view.MotionEvent event = android.view.MotionEvent.obtain(start, start + i * 25, action,
                    r.centerX(), r.top + r.height() * (.78f - .52f * i / 12f), 0);
            try { sendPointerSync(event); } finally { event.recycle(); }
        }
        settle();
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
        for (int i = extra ? NAMES.length : 0; i < NAMES.length + (extra ? (stress ? 60 : more.length) : 0); i++) {
            long uid = ADA + i;
            if (extra) {
                Object user = type(TL + "TL_user").getConstructor().newInstance();
                set(user, "id", uid);
                set(user, "first_name", more[(i - NAMES.length) % more.length] + (stress ? " " + i : ""));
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
                if (stress && i == 0) addMedia(message, j);
                // API 31's ARM64 translator aborts in ML Kit's FPCR writer. Exercise
                // the normal persisted-language popup path there; API 36 stays uncached.
                if (android.os.Build.VERSION.SDK_INT == 31) set(message, "originalLanguage", texts[j].startsWith("Буду ждать") ? "ru" : "en");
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
        if (id == 1 || id == 3) {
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
        Throwable scenarioFailure = null;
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
                    checkFixtureIdentity();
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
                if (root == null || !root.hasWindowFocus()) throw new ProbeFailure(name + "-window-focus rootExists=" + (root != null)
                        + " rootShown=" + (root != null && root.isShown()) + " activityFocus=" + activity.hasWindowFocus()
                        + " notificationPermission=" + (android.os.Build.VERSION.SDK_INT >= 33
                        ? activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS") : -2));
                require(hasAdaRows(root, chat));
                if (chat) bounds("input", find(root, type(UI + "Components.ChatActivityEnterView")));
            });
            if (qaLane > 0) observeQaPage(name, page[0]);
            if (chat && name.equals(id + "-chat")) messageMenuIncoming(id, page[0]);
            if ("3-chat".equals(name)) {
                attempt("3-chat-overflow", () -> chatOverflow(page[0]));
                attempt("3-chat-attachment", () -> chatAttachment(page[0]));
            }
        } catch (Exception | AssertionError failure) {
            scenarioFailure = failure;
            if (qaLane > 0 && failureStage == null) failureStage = stage;
            throw failure;
        } finally {
            try {
                if (qaLane > 0) awaitNavigationIdle(name + "-before-back");
                main(() -> {
                    try {
                        for (Step restore : restoreTabs) restore.run();
                    } finally {
                        if (page[0] != null && top() == page[0]) {
                            require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page[0], qaLane > 0));
                        }
                    }
                });
                settle();
                if (qaLane > 0) awaitNavigationIdle(name + "-after-back");
                checkState(id, settings);
            } catch (Exception | AssertionError cleanupFailure) {
                if (scenarioFailure == null) throw cleanupFailure;
                scenarioFailure.addSuppressed(cleanupFailure);
            }
        }
    }

    private void messageMenuIncoming(int style, Object chat) throws Exception {
        messageMenuIncoming(style, chat, false);
        if (style == 1 || style == 3) messageMenuIncoming(style, chat, true);
        if (style == 3) localPremiumScenario(style, chat);
    }

    private void messageMenuIncoming(int style, Object chat, boolean keyboard) throws Exception {
        Class<?> cls = type(UI + "ChatActivity"), cellType = type(UI + "Cells.ChatMessageCell");
        View[] cell = new View[1];
        Object[] selected = new Object[1], popup = new Object[1];
        BubbleAnchor[] anchor = new BubbleAnchor[1];
        Rect[] popupAnchor = new Rect[1];
        int[] selectedId = new int[1];
        List<Integer> delivered = new ArrayList<>();
        String prefix = style + (keyboard ? "-keyboard-message-menu" : "-message-menu");
        Throwable scenarioFailure = null;
        try {
            if (keyboard) {
                showChatKeyboard(chat);
                capture(style + "-keyboard-chat", chat);
            }
            main(() -> {
                View list = (View) cls.getMethod("getChatListView").invoke(chat);
                cell[0] = find(list, cellType);
                require(cell[0] != null);
                Object message = cellType.getMethod("getMessageObject").invoke(cell[0]);
                selectedId[0] = messageId(message);
                Object owner = type(MESSENGER + "MessageObject").getField("messageOwner").get(message);
                Class<?> messageType = type(TL + "Message");
                String language = (String) messageType.getField("originalLanguage").get(owner);
                boolean cached = android.os.Build.VERSION.SDK_INT == 31;
                String expectedLanguage = ((String) messageType.getField("message").get(owner)).startsWith("Буду ждать") ? "ru" : "en";
                require(cached ? expectedLanguage.equals(language) : language == null);
                mark(prefix + (cached ? "-cached-language-" + language : "-uncached-language"));
                require((Boolean) cls.getMethod("createMenu", View.class, boolean.class, boolean.class,
                                float.class, float.class, boolean.class)
                        .invoke(chat, cell[0], true, false, cell[0].getWidth() / 2f, cell[0].getHeight() / 2f, true));
            });
            settle();
            main(() -> {
                selected[0] = field(chat, "selectedObject");
                popup[0] = cls.getField("scrimPopupWindow").get(chat);
                require(selected[0] != null && messageId(selected[0]) == selectedId[0]);
                require(popup[0] instanceof android.widget.PopupWindow window && window.isShowing());
                if (keyboard) require(imeVisible());
                anchor[0] = selectedBubbleAnchor(chat, selectedId[0]);
                popupAnchor[0] = screenBounds(((android.widget.PopupWindow) popup[0]).getContentView());
            });
            mark(prefix + "-anchor-incoming-tail-" + anchor[0].incomingTail + "-pinned-bottom-" + anchor[0].pinnedBottom);
            capture(prefix + "-before", chat);
            for (int i = 0; i < 3; i++) {
                int next = ++incomingId;
                delivered.add(next);
                main(() -> injectIncoming(next));
                settle();
                main(() -> {
                    requireReconciled(chat, delivered);
                    require(field(chat, "selectedObject") == selected[0] && messageId(selected[0]) == selectedId[0]);
                    require(cls.getField("scrimPopupWindow").get(chat) == popup[0]
                            && ((android.widget.PopupWindow) popup[0]).isShowing());
                    if (keyboard) require(imeVisible());
                    requireBubbleAnchor("message-" + selectedId[0], anchor[0], selectedBubbleAnchor(chat, selectedId[0]));
                    requireNear("popup", popupAnchor[0], screenBounds(((android.widget.PopupWindow) popup[0]).getContentView()));
                });
                if (i == 0) capture(prefix + "-during", chat);
            }
            capture(prefix + "-after", chat);
        } catch (Exception | AssertionError failure) {
            scenarioFailure = failure;
            throw failure;
        } finally {
            try {
                try {
                    if (popup[0] != null && anchor[0] != null) dismissWithAnchorSamples(chat, popup[0], selectedId[0], anchor[0], delivered, prefix);
                    else main(() -> {
                        Object window = cls.getField("scrimPopupWindow").get(chat);
                        if (window instanceof android.widget.PopupWindow p && p.isShowing()) p.dismiss();
                    });
                } finally {
                    settle();
                    if (keyboard) {
                        main(() -> ((android.view.inputmethod.InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE))
                                .hideSoftInputFromWindow(activity.getWindow().getDecorView().getWindowToken(), 0));
                        settle();
                        main(() -> require(!imeVisible()));
                    }
                }
            } catch (Exception | AssertionError cleanupFailure) {
                if (scenarioFailure == null) throw cleanupFailure;
                scenarioFailure.addSuppressed(cleanupFailure);
            }
        }
        // A postponed queue alone must never satisfy this regression check.
        main(() -> {
            requireReconciled(chat, delivered);
            Object window = cls.getField("scrimPopupWindow").get(chat);
            require(window == null || !((android.widget.PopupWindow) window).isShowing());
        });
        capture(prefix + "-dismissed", chat);
        mark(prefix + "-reconciled-" + delivered);
        if (!keyboard) chatAfterMenu(style, chat);
        mark(prefix + "-passed");
    }

    private void requireReconciled(Object chat, List<Integer> ids) throws Exception {
        Class<?> cls = type(UI + "ChatActivity");
        android.util.SparseArray<?>[] dict = (android.util.SparseArray<?>[]) cls.getField("messagesDict").get(chat);
        List<?> messages = (List<?>) cls.getField("messages").get(chat);
        for (int id : ids) {
            Object row = dict[0].get(id);
            if (row == null || messageId(row) != id || !messages.contains(row))
                throw new ProbeFailure("incoming-not-reconciled-in-dict-and-list-" + id);
        }
    }

    private static final class BubbleAnchor {
        final Object message;
        final Rect bounds;
        final boolean incomingTail, pinnedBottom;

        BubbleAnchor(Object message, Rect bounds, boolean incomingTail, boolean pinnedBottom) {
            this.message = message;
            this.bounds = bounds;
            this.incomingTail = incomingTail;
            this.pinnedBottom = pinnedBottom;
        }
    }

    private BubbleAnchor selectedBubbleAnchor(Object chat, int id) throws Exception {
        View list = (View) type(UI + "ChatActivity").getMethod("getChatListView").invoke(chat);
        View cell = visibleMessageCell(list, id);
        if (cell == null) throw new ProbeFailure("selected-message-cell-not-visible-" + id);
        Object message = type(UI + "Cells.ChatMessageCell").getMethod("getMessageObject").invoke(cell);
        require(messageId(message) == id && (Long) type(MESSENGER + "MessageObject").getMethod("getDialogId").invoke(message) == ADA);
        Rect bubble = bubbleBounds(cell), visible = new Rect();
        require(cell.isShown() && cell.getGlobalVisibleRect(visible) && Rect.intersects(bubble, visible));
        boolean incomingTail = !(Boolean) type(MESSENGER + "MessageObject").getMethod("isOutOwner").invoke(message)
                && !(Boolean) field(cell, "mediaBackground") && !(Boolean) field(cell, "isRoundVideo");
        return new BubbleAnchor(message, bubble, incomingTail, (Boolean) field(cell, "drawPinnedBottom"));
    }

    private void requireBubbleAnchor(String name, BubbleAnchor expected, BubbleAnchor actual) {
        require(actual.message == expected.message && actual.incomingTail == expected.incomingTail);
        Rect bounds = new Rect(expected.bounds);
        // ChatMessageCell.getBackgroundDrawableLeft adds 6dp for a grouped incoming
        // non-media tail; getBackgroundDrawableRight cancels it from the width.
        // Derive only that edge change from the two actual drawPinnedBottom states.
        if (expected.incomingTail) {
            int tailInset = (int) Math.ceil(6f * activity.getResources().getDisplayMetrics().density);
            bounds.left += tailInset * ((actual.pinnedBottom ? 1 : 0) - (expected.pinnedBottom ? 1 : 0));
        }
        requireNear(name + "-pinned-bottom-" + expected.pinnedBottom + "-to-" + actual.pinnedBottom, bounds, actual.bounds);
    }

    private View visibleMessageCell(View view, int id) throws Exception {
        if (!view.isShown() || !view.getGlobalVisibleRect(new Rect())) return null;
        Class<?> cls = type(UI + "Cells.ChatMessageCell");
        if (cls.isInstance(view)) {
            Object row = cls.getMethod("getMessageObject").invoke(view);
            if (row != null && messageId(row) == id) return view;
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View match = visibleMessageCell(group.getChildAt(i), id);
            if (match != null) return match;
        }
        return null;
    }

    private void requireNear(String name, Rect expected, Rect actual) {
        int tolerance = dp(2);
        if (Math.abs(actual.top - expected.top) > tolerance || Math.abs(actual.bottom - expected.bottom) > tolerance
                || Math.abs(actual.left - expected.left) > tolerance || Math.abs(actual.right - expected.right) > tolerance)
            throw new ProbeFailure(name + "-anchor-" + expected + "-moved-" + actual);
    }

    private void dismissWithAnchorSamples(Object chat, Object popup, int selectedId, BubbleAnchor anchor,
                                         List<Integer> delivered, String prefix) throws Exception {
        List<Integer> preExitIds = new ArrayList<>(delivered);
        int exitIncoming = ++incomingId;
        delivered.add(exitIncoming);
        // Production locks notifications during exit and unlocks after OnDismiss.
        // Open-menu IDs must remain reconciled; the additional exit ID is checked
        // with all delivered IDs after dismissal has completed and unlocked.
        mark(prefix + "-exit-incoming-queue-until-dismiss-unlock-allowed");
        class ExitSampler implements Choreographer.FrameCallback {
            final CountDownLatch done = new CountDownLatch(1);
            final List<Long> frames = new ArrayList<>();
            long deadline;
            boolean retained = true, stopped;
            Throwable failure;

            @Override public void doFrame(long frameTimeNanos) {
                if (stopped) return;
                try {
                    retained = field(chat, "interactionAnchorPopupWindow") == popup;
                    if (!retained) {
                        done.countDown();
                        return;
                    }
                    if (SystemClock.uptimeMillis() >= deadline) {
                        done.countDown();
                        return;
                    }
                    require(frames.isEmpty() || frameTimeNanos > frames.get(frames.size() - 1));
                    requireBubbleAnchor("exit-message-" + selectedId, anchor, selectedBubbleAnchor(chat, selectedId));
                    requireReconciled(chat, preExitIds);
                    frames.add(frameTimeNanos);
                    Choreographer.getInstance().postFrameCallback(this);
                } catch (Exception | AssertionError error) {
                    failure = error;
                    done.countDown();
                }
            }
        }
        ExitSampler sampler = new ExitSampler();
        boolean completed;
        try {
            main(() -> {
                require(field(chat, "interactionAnchorPopupWindow") == popup);
                sampler.deadline = SystemClock.uptimeMillis() + 3000;
                // Arm before dismiss; no instrumentation IPC until the exit is over.
                Choreographer.getInstance().postFrameCallback(sampler);
                ((android.widget.PopupWindow) popup).dismiss();
                require(field(chat, "interactionAnchorPopupWindow") == popup);
                requireBubbleAnchor("exit-message-" + selectedId, anchor, selectedBubbleAnchor(chat, selectedId));
                injectIncoming(exitIncoming);
            });
            completed = sampler.done.await(Math.max(0L, sampler.deadline - SystemClock.uptimeMillis()), TimeUnit.MILLISECONDS);
        } finally {
            main(() -> {
                sampler.stopped = true;
                Choreographer.getInstance().removeFrameCallback(sampler);
            });
        }
        if (sampler.failure != null) throw new java.util.concurrent.ExecutionException(sampler.failure);
        if (!completed) throw new ProbeFailure("exit-animation-timeout-3000ms-samples-" + sampler.frames.size()
                + "-owner-retained-" + sampler.retained + "-frame-times-ns-" + sampler.frames);
        if (sampler.retained || sampler.frames.size() < 2)
            throw new ProbeFailure("exit-animation-samples-" + sampler.frames.size() + "-owner-retained-"
                    + sampler.retained + "-frame-times-ns-" + sampler.frames);
        mark(prefix + "-exit-anchor-samples-" + sampler.frames.size() + "-frame-times-ns-" + sampler.frames);
    }

    private boolean imeVisible() {
        android.view.WindowInsets insets = activity.getWindow().getDecorView().getRootWindowInsets();
        return insets != null && insets.isVisible(android.view.WindowInsets.Type.ime())
                && insets.getInsets(android.view.WindowInsets.Type.ime()).bottom > dp(100);
    }

    @SuppressWarnings("unchecked")
    private void localPremiumScenario(int style, Object chat) throws Exception {
        Class<?> controller = type(MESSENGER + "MessagesController"), wrapper = type(MESSENGER + "MessageObject");
        Object mc = controller.getMethod("getInstance", int.class).invoke(null, 0);
        Class<?> notifications = type(MESSENGER + "NotificationCenter");
        Object nc = notifications.getMethod("getInstance", int.class).invoke(null, 0);
        int event = notifications.getField("localPremiumChanged").getInt(null);
        Step notify = () -> {
            checkOffline();
            controller.getMethod("refreshLocalPremium").invoke(null);
            notifications.getMethod("postNotificationName", int.class, Object[].class).invoke(nc, event, new Object[0]);
        };
        SharedPreferences effects = getTargetContext().getSharedPreferences("rustgram_chat_effects", Context.MODE_PRIVATE);
        boolean had = effects.contains("local_premium"), old = effects.getBoolean("local_premium", false);
        Object cache = field(mc, "sponsoredMessages");
        Class<?> sparse = type("androidx.collection.LongSparseArray");
        Object prior = sparse.getMethod("get", long.class).invoke(cache, ADA);
        List<Object> decorated = new ArrayList<>();
        List<Object> ordinaryRows = new ArrayList<>();
        try {
                Class<?> ucType = type(MESSENGER + "UserConfig");
                Object uc = ucType.getMethod("getInstance", int.class).invoke(null, 0);
                Object currentUser = ucType.getMethod("getCurrentUser").invoke(uc);
                boolean premium = (Boolean) ucType.getMethod("isPremium").invoke(uc);
                boolean userPremium = currentUser != null && type(TL + "User").getField("premium").getBoolean(currentUser);
                Object full = controller.getMethod("getUserFull", long.class).invoke(mc, 0L);
                boolean sponsoredEnabled = full != null && type(TL + "UserFull").getField("sponsored_enabled").getBoolean(full);
                main(this::checkOffline);
                mark(style + "-local-premium-runtime-real-entitlements-not-covered-inactive-account-host-fixture-required");
                main(() -> {
                    for (Object row : (List<?>) type(UI + "ChatActivity").getField("messages").get(chat)) {
                        if (messageId(row) > 0 && !(Boolean) wrapper.getMethod("isSponsored").invoke(row)) ordinaryRows.add(row);
                    }
                    require(ordinaryRows.size() >= 3);
                });
                require(effects.edit().putBoolean("local_premium", false).commit());
                main(notify);
                int nativeId = ++incomingId, secondPlacementId = ++incomingId;
                main(() -> { injectIncoming(nativeId); injectIncoming(secondPlacementId); });
                settle();
                main(() -> {
                    android.util.SparseArray<?>[] dict = (android.util.SparseArray<?>[]) type(UI + "ChatActivity").getField("messagesDict").get(chat);
                    Object nativeAd = dict[0].get(nativeId), secondPlacement = dict[0].get(secondPlacementId);
                    require(nativeAd != null && secondPlacement != null);
                    decorated.add(nativeAd);
                    decorated.add(secondPlacement);
                    // Explicit placement metadata on two synthetic incoming rows;
                    // use production cache lookup and localPremiumChanged removal.
                    wrapper.getField("sponsoredId").set(nativeAd, new byte[]{1, 2, 3});
                    wrapper.getField("sponsoredId").set(secondPlacement, new byte[]{4, 5, 6});
                    wrapper.getField("forceUpdate").setBoolean(nativeAd, true);
                    wrapper.getField("forceUpdate").setBoolean(secondPlacement, true);
                    privateSet(chat, "sponsoredMessagesAdded", true);
                    Object info = type(MESSENGER + "MessagesController$SponsoredMessagesInfo").getConstructor(controller).newInstance(mc);
                    type(MESSENGER + "MessagesController$SponsoredMessagesInfo").getField("messages").set(info, new ArrayList<>(decorated));
                    type(MESSENGER + "MessagesController$SponsoredMessagesInfo").getField("loadTime").setLong(info, SystemClock.elapsedRealtime());
                    sparse.getMethod("put", long.class, Object.class).invoke(cache, ADA, info);
                    require(controller.getMethod("getSponsoredMessages", long.class).invoke(mc, ADA) == info);
                    require(!(Boolean) controller.getMethod("isSponsoredDisabled").invoke(mc));
                    rebindChat(chat);
                });
                settle();
                main(() -> {
                    assertVisibleSponsored(chat, nativeId);
                    assertVisibleSponsored(chat, secondPlacementId);
                });
                mark(style + "-local-premium-explicit-placement-fixture-not-network-request-callback-coverage");
                capture(style + "-local-premium-off", chat);
                require(effects.edit().putBoolean("local_premium", true).commit());
                main(notify);
                settle();
                main(() -> {
                    require((Boolean) controller.getMethod("isSponsoredDisabled").invoke(mc));
                    require(controller.getMethod("getSponsoredMessages", long.class).invoke(mc, ADA) == null);
                    android.util.SparseArray<?>[] dict = (android.util.SparseArray<?>[]) type(UI + "ChatActivity").getField("messagesDict").get(chat);
                    require(dict[0].get(nativeId) == null && dict[0].get(secondPlacementId) == null);
                    require(!visibleMessage(chat, nativeId) && !visibleMessage(chat, secondPlacementId));
                    List<?> messages = (List<?>) type(UI + "ChatActivity").getField("messages").get(chat);
                    require(!messages.contains(decorated.get(0)) && !messages.contains(decorated.get(1)));
                    require(messages.containsAll(ordinaryRows));
                    int ordinary = 0;
                    for (Object message : messages) if (!(Boolean) wrapper.getMethod("isSponsored").invoke(message) && messageId(message) > 0) ordinary++;
                    require(ordinary >= 3);
                    require(ucType.getMethod("getCurrentUser").invoke(uc) == currentUser
                            && (Boolean) ucType.getMethod("isPremium").invoke(uc) == premium
                            && (currentUser == null || type(TL + "User").getField("premium").getBoolean(currentUser) == userPremium));
                    require(controller.getMethod("getUserFull", long.class).invoke(mc, 0L) == full);
                    if (full != null) require(type(TL + "UserFull").getField("sponsored_enabled").getBoolean(full) == sponsoredEnabled);
                });
                capture(style + "-local-premium-on", chat);
                require(effects.edit().putBoolean("local_premium", false).commit());
                main(notify);
                settle();
                main(() -> {
                    require(!(Boolean) controller.getMethod("isSponsoredDisabled").invoke(mc));
                    require((Boolean) ucType.getMethod("isPremium").invoke(uc) == premium
                            && ucType.getMethod("getCurrentUser").invoke(uc) == currentUser
                            && (currentUser == null || type(TL + "User").getField("premium").getBoolean(currentUser) == userPremium));
                    require(controller.getMethod("getUserFull", long.class).invoke(mc, 0L) == full);
                    if (full != null) require(type(TL + "UserFull").getField("sponsored_enabled").getBoolean(full) == sponsoredEnabled);
                });
                int freshId = ++incomingId;
                main(() -> injectIncoming(freshId));
                settle();
                main(() -> {
                    android.util.SparseArray<?>[] dict = (android.util.SparseArray<?>[]) type(UI + "ChatActivity").getField("messagesDict").get(chat);
                    Object fresh = dict[0].get(freshId);
                    require(fresh != null);
                    decorated.add(fresh);
                    wrapper.getField("sponsoredId").set(fresh, new byte[]{7, 8, 9});
                    wrapper.getField("forceUpdate").setBoolean(fresh, true);
                    privateSet(chat, "sponsoredMessagesAdded", true);
                    rebindChat(chat);
                });
                settle();
                main(() -> assertVisibleSponsored(chat, freshId));
                capture(style + "-local-premium-off-return", chat);
                mark(style + "-local-premium-inactive-current-user-" + (currentUser == null ? "absent" : "unchanged")
                        + "-user-full-" + (full == null ? "absent" : "unchanged"));
                mark(style + "-local-premium-passed");
        } finally {
            main(() -> {
                for (Object row : decorated) {
                    wrapper.getField("sponsoredId").set(row, null);
                }
                if (prior == null) sparse.getMethod("remove", long.class).invoke(cache, ADA);
                else sparse.getMethod("put", long.class, Object.class).invoke(cache, ADA, prior);
            });
            SharedPreferences.Editor restore = effects.edit();
            if (had) restore.putBoolean("local_premium", old); else restore.remove("local_premium");
            require(restore.commit());
            main(notify);
        }
    }

    private void rebindChat(Object chat) throws Exception {
        Object adapter = type(UI + "ChatActivity").getField("chatAdapter").get(chat);
        type(UI + "ChatActivity$ChatActivityAdapter").getMethod("notifyDataSetChanged").invoke(adapter);
        type(UI + "ChatActivity").getMethod("scrollToLastMessage", boolean.class, boolean.class).invoke(chat, false, false);
    }

    private void assertVisibleSponsored(Object chat, int id) throws Exception {
        View list = (View) type(UI + "ChatActivity").getMethod("getChatListView").invoke(chat);
        View cell = visibleMessageCell(list, id);
        if (cell == null) throw new ProbeFailure("sponsored-placement-not-visible-" + id);
        Object row = type(UI + "Cells.ChatMessageCell").getMethod("getMessageObject").invoke(cell);
        require((Boolean) type(MESSENGER + "MessageObject").getMethod("isSponsored").invoke(row));
        require(type(MESSENGER + "MessageObject").getField("sponsoredId").get(row) != null);
    }

    private void showChatKeyboard(Object chat) throws Exception {
        main(() -> {
            View root = (View) base.getMethod("getFragmentView").invoke(chat);
            View input = find(root, type(UI + "Components.ChatActivityEnterView"));
            View edit = (View) type(UI + "Components.ChatActivityEnterView").getMethod("getEditField").invoke(input);
            require(edit.requestFocus());
            ((android.view.inputmethod.InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE))
                    .showSoftInput(edit, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
        long deadline = SystemClock.uptimeMillis() + 8000;
        boolean[] visible = {false};
        while (SystemClock.uptimeMillis() < deadline) {
            main(() -> visible[0] = imeVisible());
            if (visible[0]) { settle(); return; }
            SystemClock.sleep(200);
        }
        throw new ProbeFailure("ime-not-visible");
    }

    private void chatAfterMenu(int style, Object chat) throws Exception {
        Class<?> cls = type(UI + "ChatActivity");
        String prefix = style + "-message-menu";
        // Enough real incoming rows to make manual scrolling observable on a tall AVD.
        for (int i = 0; i < 14; i++) {
            int next = ++incomingId;
            main(() -> injectIncoming(next));
        }
        settle();
        main(() -> cls.getMethod("onPageDownClicked", boolean.class).invoke(chat, true));
        awaitPageDown(chat, incomingId, prefix + "-pagedown");
        capture(prefix + "-pagedown", chat);
        int follow = ++incomingId;
        main(() -> injectIncoming(follow));
        settle();
        main(() -> require(visibleMessage(chat, follow)));
        capture(prefix + "-follow", chat);
        Rect[] area = new Rect[1];
        main(() -> area[0] = screenBounds((View) cls.getMethod("getChatListView").invoke(chat)));
        Rect r = area[0];
        long start = SystemClock.uptimeMillis();
        for (int i = 0; i <= 16; i++) {
            int action = i == 0 ? android.view.MotionEvent.ACTION_DOWN : i == 16 ? android.view.MotionEvent.ACTION_UP : android.view.MotionEvent.ACTION_MOVE;
            android.view.MotionEvent event = android.view.MotionEvent.obtain(start, start + i * 30, action,
                    r.centerX(), r.top + r.height() * (.22f + .56f * i / 16f), 0);
            try { sendPointerSync(event); } finally { event.recycle(); }
        }
        settle();
        main(() -> {
            if (visibleMessage(chat, follow)) throw new ProbeFailure("manual-scroll-still-frozen-or-following");
        });
        capture(prefix + "-manual-scroll", chat);
        main(() -> cls.getMethod("onPageDownClicked", boolean.class).invoke(chat, true));
        awaitPageDown(chat, follow, prefix + "-pagedown-return");
        capture(prefix + "-pagedown-return", chat);
        mark(prefix + "-passed");
    }

    private void awaitPageDown(Object chat, int id, String scenario) throws Exception {
        var getList = type(UI + "ChatActivity").getMethod("getChatListView");
        var isAnimating = type(UI + "Components.RecyclerListView").getMethod("isFastScrollAnimationRunning");
        long started = SystemClock.uptimeMillis();
        long deadline = started + 3000;
        boolean[] state = new boolean[3];
        do {
            main(() -> {
                View list = (View) getList.invoke(chat);
                state[0] = (Boolean) isAnimating.invoke(list);
                state[1] = visibleMessageIn(list, id);
                state[2] = list.isLayoutRequested();
            });
            if (!state[0] && state[1] && !state[2]) {
                mark(scenario + "-visible-after-ms-" + (SystemClock.uptimeMillis() - started));
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        boolean[] loaded = new boolean[1];
        main(() -> {
            android.util.SparseArray<?>[] messages = (android.util.SparseArray<?>[]) type(UI + "ChatActivity")
                    .getField("messagesDict").get(chat);
            loaded[0] = messages[0].get(id) != null;
        });
        throw new ProbeFailure(scenario + " id=" + id + " animating=" + state[0] + " visible=" + state[1]
                + " layoutRequested=" + state[2] + " loaded=" + loaded[0]);
    }

    private boolean visibleMessage(Object chat, int id) throws Exception {
        return visibleMessageIn((View) type(UI + "ChatActivity").getMethod("getChatListView").invoke(chat), id);
    }

    private boolean visibleMessageIn(View view, int id) throws Exception {
        if (!view.isShown() || !view.getGlobalVisibleRect(new Rect())) return false;
        Class<?> cell = type(UI + "Cells.ChatMessageCell");
        if (cell.isInstance(view)) {
            Object message = cell.getMethod("getMessageObject").invoke(view);
            return message != null && messageId(message) == id;
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (visibleMessageIn(group.getChildAt(i), id)) return true;
        }
        return false;
    }

    private int messageId(Object message) throws Exception {
        return (Integer) type(MESSENGER + "MessageObject").getMethod("getId").invoke(message);
    }

    private Rect bubbleBounds(View cell) throws Exception {
        Class<?> cls = type(UI + "Cells.ChatMessageCell");
        int[] xy = new int[2];
        cell.getLocationOnScreen(xy);
        require(cell.isAttachedToWindow());
        return new Rect(xy[0] + (Integer) cls.getMethod("getBackgroundDrawableLeft").invoke(cell),
                xy[1] + (Integer) cls.getMethod("getBackgroundDrawableTop").invoke(cell),
                xy[0] + (Integer) cls.getMethod("getBackgroundDrawableRight").invoke(cell),
                xy[1] + (Integer) cls.getMethod("getBackgroundDrawableBottom").invoke(cell));
    }

    private void injectIncoming(int id) throws Exception {
        Object peer = type(TL + "TL_peerUser").getConstructor().newInstance();
        set(peer, "user_id", ADA);
        Object message = type(TL + "TL_message").getConstructor().newInstance();
        set(message, "id", id);
        set(message, "flags", 1 << 8);
        set(message, "out", false);
        set(message, "unread", false);
        set(message, "media_unread", false);
        set(message, "send_state", 0);
        set(message, "dialog_id", ADA);
        set(message, "from_id", peer);
        set(message, "peer_id", peer);
        set(message, "date", (int) (System.currentTimeMillis() / 1000));
        set(message, "message", "Incoming fixture " + id + ": the selected message stays in place.");
        if (android.os.Build.VERSION.SDK_INT == 31) set(message, "originalLanguage", "en");
        Object row = type(MESSENGER + "MessageObject").getConstructor(int.class, type(TL + "Message"), boolean.class, boolean.class)
                .newInstance(0, message, false, false);
        ArrayList<Object> rows = new ArrayList<>();
        rows.add(row);
        Class<?> controller = type(MESSENGER + "MessagesController");
        Object mc = controller.getMethod("getInstance", int.class).invoke(null, 0);
        controller.getMethod("updateInterfaceWithMessages", long.class, ArrayList.class, int.class).invoke(mc, ADA, rows, 0);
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
        ViewGroup[] bar = new ViewGroup[1];
        View[] capsule = new View[1];
        Rect host = new Rect(), source = new Rect(), target = new Rect(), strip = new Rect();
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
            bar[0] = (ViewGroup) nav.getClass().getMethod("getView").invoke(nav);
            require(bar[0].getChildCount() == 1);
            capsule[0] = bar[0].getChildAt(0);
            ViewGroup parent = (ViewGroup) pager[0].getParent();
            require(parent == bar[0].getParent() && parent.indexOfChild(pager[0]) < parent.indexOfChild(bar[0]));
            source.set(screenBounds(pager[0]));
            host.set(screenBounds(bar[0]));
            target.set(screenBounds(capsule[0]));
            int gap = host.bottom - target.bottom;
            if (!(capsule[0].isShown() && source.contains(target) && host.contains(target)
                    && target.height() >= dp(54) - 1 && target.width() >= dp(240)
                    && target.top == host.top && target.left - host.left == bar[0].getPaddingLeft()
                    && host.right - target.right == bar[0].getPaddingRight()
                    && Math.min(bar[0].getPaddingLeft(), bar[0].getPaddingRight()) >= dp(16) - 1
                    && gap == bar[0].getPaddingBottom() && gap >= dp(12) - 1))
                throw new ProbeFailure("blur-geometry source=" + source.toShortString() + " target=" + target.toShortString()
                        + " host=" + host.toShortString() + " bottomInset=" + gap
                        + " contained=" + source.contains(target) + " height=" + target.height() + " minimumHeight=" + dp(54)
                        + " width=" + target.width() + " minimumWidth=" + dp(240)
                        + " density=" + activity.getResources().getDisplayMetrics().density);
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
                        && host.equals(screenBounds(bar[0])) && bar[0].getChildAt(0) == capsule[0]
                        && target.equals(screenBounds(capsule[0])) && draws[index] > 0));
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
                // Sample the capsule's lower padding, inside the clip and above the safe inset.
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
        main(() -> {
            View root = (View) base.getMethod("getFragmentView").invoke(page);
            android.util.SparseArray<?>[] dict = (android.util.SparseArray<?>[]) type(UI + "ChatActivity").getField("messagesDict").get(page);
            List<?> messages = (List<?>) type(UI + "ChatActivity").getField("messages").get(page);
            Map<Integer, Boolean> visible = new java.util.TreeMap<>();
            if (root != null) scanAdaRows(root, type(UI + "Cells.ChatMessageCell"), true, visible);
            SharedPreferences notifications = (SharedPreferences) type(MESSENGER + "MessagesController")
                    .getMethod("getNotificationsSettings", int.class).invoke(null, 0);
            String anchorKey = "diditem" + type(MESSENGER + "NotificationsController")
                    .getMethod("getSharedPrefKey", long.class, long.class).invoke(null, ADA, 0L);
            int savedAnchor = notifications.getInt(anchorKey, 0);
            int waitingLoads = ((List<?>) field(page, "waitingForLoad")).size();
            mark("history-timeout-12000ms-top-matches-" + (top() == page)
                    + "-root-shown-" + (root != null && root.isShown()) + "-root-focus-" + (root != null && root.hasWindowFocus())
                    + "-activity-focus-" + activity.hasWindowFocus() + "-messages-" + messages.size()
                    + "-dict-" + dict[0].size() + "-visible-id-out-" + visible + "-notification-permission-"
                    + (android.os.Build.VERSION.SDK_INT >= 33 ? activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS") : -2)
                    + "-startLoadFromMessageId-" + field(page, "startLoadFromMessageId")
                    + "-startLoadFromMessageIdSaved-" + field(page, "startLoadFromMessageIdSaved")
                    + "-loadingFromOldPosition-" + field(page, "loadingFromOldPosition")
                    + "-firstLoading-" + field(page, "firstLoading") + "-waitingForLoad-count-" + waitingLoads
                    + "-synthetic-saved-anchor-" + savedAnchor);
        });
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
            checkUserPreferences(stage);
            for (int id : new int[]{1, 3, 2}) {
                apply(id);
                mark(id + "-effective-overrides");
                main(() -> {
                    Class<?> chats = type("uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig");
                    Object chat = chats.getField("INSTANCE").get(null);
                    require((Boolean) chats.getMethod("getCenterChatTitle").invoke(chat) == (id == 2));
                    require((Boolean) chats.getMethod("getIOSMessageInputField").invoke(chat) == (id == 2));
                    require(!(Boolean) chats.getMethod("getUnreadBadgeOnBackButton").invoke(chat));
                    require((Boolean) chats.getMethod("getUnreadBadgeOnBackButton_iOS").invoke(chat) == (id == 2));
                    Class<?> core = type("uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig");
                    require((Integer) core.getMethod("getNavigationAnimation").invoke(core.getField("INSTANCE").get(null))
                            == ((Integer) overrides.get("CG_NavigationAnimation_v2")).intValue());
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

    private void checkUserPreferences(String context) {
        Map<String, Object> actual = userPreferences();
        java.util.TreeSet<String> keys = new java.util.TreeSet<>(expectedPreferences.keySet());
        keys.addAll(actual.keySet());
        StringBuilder differences = new StringBuilder();
        for (String key : keys) {
            if (expectedPreferences.containsKey(key) == actual.containsKey(key)
                    && java.util.Objects.equals(expectedPreferences.get(key), actual.get(key))) continue;
            if (differences.length() > 0) differences.append("; ");
            differences.append(key).append(" expected=").append(preferenceValue(expectedPreferences, key))
                    .append(" actual=").append(preferenceValue(actual, key));
        }
        if (differences.length() > 0) throw new ProbeFailure("preference-mismatch at=" + context + ": " + differences);
    }

    private static String preferenceValue(Map<String, Object> values, String key) {
        if (!values.containsKey(key)) return "<absent>";
        Object value = values.get(key);
        if (value == null) return "<null>";
        Object printable = value;
        if (value instanceof java.util.Set<?> entries) {
            java.util.TreeSet<String> sorted = new java.util.TreeSet<>();
            for (Object entry : entries) sorted.add(String.valueOf(entry));
            printable = sorted;
        }
        return value.getClass().getName() + "(" + String.valueOf(printable)
                .replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r") + ")";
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
        String origin = stage;
        main(() -> {
            int actualStyle = currentStyle();
            Object actualPage = top();
            View view = (View) base.getMethod("getFragmentView").invoke(page);
            if (actualStyle != id || actualPage != page || view == null || !view.isShown()) {
                Object layout = activity.getClass().getMethod("getActionBarLayout").invoke(activity);
                boolean transitioning = (Boolean) type(UI + "ActionBar.INavigationLayout")
                        .getMethod("isTransitionAnimationInProgress").invoke(layout);
                throw new ProbeFailure("state-mismatch at=" + origin + " expectedStyle=" + id + " actualStyle=" + actualStyle
                        + " expectedPage=" + page.getClass().getName()
                        + " actualPage=" + (actualPage == null ? "<null>" : actualPage.getClass().getName())
                        + " samePage=" + (actualPage == page) + " transitioning=" + transitioning + " view=" + (view == null ? "<null>"
                        : "shown=" + view.isShown() + ",attached=" + view.isAttachedToWindow() + ",visibility=" + view.getVisibility()));
            }
        });
        mark(id + "-saved-style");
        int savedStyle = config.getInt(STYLE, -1);
        if (savedStyle != id) throw new ProbeFailure("saved-style-mismatch at=" + origin + " expected=" + id + " actual=" + savedStyle);
        mark(id + "-user-preferences");
        checkUserPreferences(origin);
    }

    private void screen(int id, String name, String className, Bundle args) throws Exception {
        screen(id, name, className, args, settings);
    }

    private void screen(int id, String name, String className, Bundle args, Object parent) throws Exception {
        mark(id + "-" + name);
        Class<?> cls = type(className);
        Object[] page = new Object[1];
        Throwable scenarioFailure = null;
        try {
            main(() -> {
                if (qaLane == 2 && className.equals(UI + "ThemeActivity"))
                    page[0] = cls.getConstructor(int.class).newInstance(0); // THEME_TYPE_BASIC; R8 inlines the field.
                else if (qaLane == 7 && className.equals(UI + "SessionsActivity"))
                    page[0] = cls.getConstructor(int.class).newInstance(0); // TYPE_DEVICES; R8 inlines the field.
                else page[0] = args == null ? cls.getConstructor().newInstance() : cls.getConstructor(Bundle.class).newInstance(args);
                if (name.equals("search")) cls.getMethod("setInitialSearchString", String.class).invoke(page[0], "Ada");
                if (qaLane == 2 || qaLane == 12 || qaLane == 16)
                    type(UI + "ActionBar.Theme").getMethod("createChatResources", Context.class, boolean.class)
                            .invoke(null, activity, false); // Normally initialized by the authenticated dialogs screen.
                present(page[0]);
            });
            if (name.equals("profile")) settle(); // Let the tab strip finish animating its clipping bounds.
            if (qaLane > 0) observeQaPage(id + "-" + name, page[0]);
            else capture(id + "-" + name, page[0]);
            if (name.equals("rg-home") || name.equals("rg-chats")) {
                main(() -> {
                    View root = (View) base.getMethod("getFragmentView").invoke(page[0]);
                    View list = findScrollableList(root);
                    if (list != null) list.scrollBy(0, list.getHeight() * 2 / 3);
                });
                capture(id + "-" + name + "-scroll", page[0]);
            }
            if (name.equals("appearance") && (id == 1 || id == 3)) composePicker(id, page[0]);
            if (name.equals("appearance-nested")) {
                attempt("3-appearance-tabs", () -> screen(id, "appearance-tabs", PREFS + "tabs.MainTabsPreferencesEntry", null, page[0]));
                attempt("3-appearance-messages", () -> screen(id, "appearance-messages", PREFS + "MessagesAndProfilesPreferencesEntry", null, page[0]));
            }
            mark(id + "-return-" + name);
        } catch (Exception | AssertionError failure) {
            scenarioFailure = failure;
            if (qaLane > 0 && failureStage == null) failureStage = stage;
            throw failure;
        } finally {
            try {
                if (qaLane > 0) awaitNavigationIdle(name + "-before-back");
                main(() -> {
                    if (page[0] == null) return;
                    require(top() == page[0]);
                    require((Boolean) base.getMethod("finishFragment", boolean.class).invoke(page[0], qaLane > 0));
                });
                settle();
                if (qaLane > 0) awaitNavigationIdle(name + "-after-back");
                checkState(id, parent);
            } catch (Exception | AssertionError cleanupFailure) {
                if (scenarioFailure == null) throw cleanupFailure;
                scenarioFailure.addSuppressed(cleanupFailure);
            }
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
        if (qaLane > 0) name = qaPrefix() + "pass-" + qaPass + "-" + name;
        mark(name);
        settle();
        main(() -> require(top() == expected && ((View) base.getMethod("getFragmentView").invoke(expected)).isShown()));
        if (darkPass) {
            final String checkpoint = "capture-" + name;
            main(() -> {
                recordThemeState(checkpoint);
                require((Boolean) type(UI + "ActionBar.Theme").getMethod("isCurrentThemeDark").invoke(null));
            });
        }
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
        if (qaLane > 0) {
            Bundle evidence = new Bundle();
            evidence.putInt("qaLane", qaLane);
            evidence.putInt("uiStyle", qaStyle);
            evidence.putString("screenshot", "style-device/" + name + ".png");
            sendStatus(1, evidence);
        }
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
        if (qaLane > 0 && !next.startsWith(qaPrefix())) next = qaPrefix() + next;
        stage = next;
        Bundle progress = new Bundle();
        progress.putString("stage", next);
        if (qaLane > 0) {
            progress.putInt("qaLane", qaLane);
            progress.putInt("uiStyle", qaStyle);
            android.util.Log.i("StyleProbe", next);
        }
        sendStatus(1, progress);
    }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
    private static void set(Object target, String field, Object value) throws Exception {
        target.getClass().getField(field).set(target, value);
    }
    private static Object field(Object target, String name) throws Exception {
        return fieldFrom(target.getClass(), target, name);
    }
    private static Object fieldFrom(Class<?> cls, Object target, String name) throws Exception {
        Class<?> current = cls;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException missing) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(cls.getName() + "." + name);
    }
    private static void privateSet(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
    private static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    private void awaitNavigationIdle(String context) throws Exception {
        var transitioning = type(UI + "ActionBar.INavigationLayout").getMethod("isTransitionAnimationInProgress");
        long started = SystemClock.uptimeMillis();
        String[] last = new String[1];
        boolean[] busy = new boolean[1];
        do {
            main(() -> {
                require(!activity.isDestroyed() && !activity.isFinishing());
                Object layout = activity.getClass().getMethod("getActionBarLayout").invoke(activity);
                busy[0] = (Boolean) transitioning.invoke(layout);
                Object page = top();
                last[0] = "transitioning=" + busy[0] + " top=" + (page == null ? "<null>" : page.getClass().getName());
            });
            if (!busy[0]) {
                mark(context + "-idle-after-ms-" + (SystemClock.uptimeMillis() - started));
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() - started < 10000);
        // Reading the flag never calls checkTransitionAnimation(), which can force completion.
        throw new ProbeFailure("navigation-idle-timeout at=" + context + " waitedMs="
                + (SystemClock.uptimeMillis() - started) + " " + last[0]);
    }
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
