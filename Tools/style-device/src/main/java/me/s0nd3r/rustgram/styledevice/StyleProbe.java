package me.s0nd3r.rustgram.styledevice;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Runs in the installed target process. Only the instrumentation APK contains fixtures. */
public final class StyleProbe extends Instrumentation {
    private static final String UI = "org.telegram.ui.";
    private static final String PREFS = "uz.unnarsx.cherrygram.preferences.";
    private static final String TL = "org.telegram.tgnet.TLRPC$";
    private static final String DRAFT = "Meet at the station at six?";
    private static final String[] NAMES = {"Ada", "Bruno", "Clara", "Daniel"};
    private Activity activity;
    private final CountDownLatch resumed = new CountDownLatch(1);
    private Class<?> base, theme;
    private Object settings;
    private ViewGroup content;
    private LinearLayout cells;
    private View editor;
    private File output;
    private String stage = "launch";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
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
            require(output.mkdirs());
            mark("launch");
            app.startActivity(new Intent(Intent.ACTION_MAIN)
                    .setClassName(app, UI + "LaunchActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            require(resumed.await(60, TimeUnit.SECONDS));
            mark("launch-settle");
            settle();
            base = type(UI + "ActionBar.BaseFragment");
            theme = type("me.s0nd3r.rustgram.core.RustThemeController");
            mark("fixtures");
            main(() -> {
                seedContacts();
                content = activity.findViewById(android.R.id.content);
                settings = type(UI + "SettingsActivity").getConstructor().newInstance();
                present(settings);
            });
            settle();
            mark("chat");
            main(this::attachCells);
            for (int style : new int[]{1, 3, 2}) {
                apply(style);
                main(() -> {
                    require(editor.isShown() && DRAFT.contentEquals((CharSequence) type(UI + "Components.ChatActivityEnterView")
                            .getMethod("getFieldText").invoke(editor)));
                    require(find(cells, type(UI + "Cells.ChatMessageCell")).isShown());
                });
                capture(style + "-cells-draft", settings);
            }
            main(() -> {
                content.removeView(cells);
                type(UI + "Components.ChatActivityEnterView").getMethod("onDestroy").invoke(editor);
            });
            for (int style : new int[]{1, 3, 2}) {
                apply(style);
                capture(style + "-settings", settings);
                screen(style, "appearance", PREFS + "AppearancePreferencesEntry", null);
                Bundle contacts = new Bundle();
                contacts.putBoolean("allowUsernameSearch", false);
                screen(style, "contacts", UI + "ContactsActivity", contacts);
                screen(style, "search", UI + "ContactsActivity", contacts);
                Bundle profile = new Bundle();
                profile.putLong("user_id", 800001L);
                screen(style, "profile", UI + "ProfileActivity", profile);
            }
            result.putString("probe", "passed");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            while (failure.getCause() != null) failure = failure.getCause();
            result.putString("probe", stage + "-" + failure.getClass().getSimpleName());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void apply(int id) throws Exception {
        mark(id + "-switch");
        main(() -> theme.getMethod("applyUiStyle", int.class, base).invoke(null, id, settings));
        settle();
        main(() -> require(Integer.valueOf(id).equals(type("me.s0nd3r.rustgram.design.InterfaceStyle")
                .getMethod("current").invoke(null)) && top() == settings));
    }

    private void screen(int id, String name, String className, Bundle args) throws Exception {
        mark(id + "-" + name);
        Class<?> cls = type(className);
        Object[] page = new Object[1];
        main(() -> {
            page[0] = args == null ? cls.getConstructor().newInstance() : cls.getConstructor(Bundle.class).newInstance(args);
            if (name.equals("search")) cls.getMethod("setInitialSearchString", String.class).invoke(page[0], "Ada");
            present(page[0]);
        });
        capture(id + "-" + name, page[0]);
        if (name.equals("appearance") && id != 2) {
            mark(id + "-compose-picker");
            main(() -> {
                int children = content.getChildCount();
                theme.getMethod("showUiStyleDialog", base, View.class, Runnable.class).invoke(null, page[0], null, null);
                require(content.getChildCount() > children);
            });
            capture(stage, page[0]);
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            settle();
        }
        main(() -> {
            require(top() == page[0]);
            base.getMethod("finishFragment", boolean.class).invoke(page[0], false);
        });
        settle();
        main(() -> require(top() == settings));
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
        mark(name);
        settle();
        main(() -> require(top() == expected && ((View) base.getMethod("getFragmentView").invoke(expected)).isShown()));
        Bitmap image = getUiAutomation().takeScreenshot();
        try (FileOutputStream file = new FileOutputStream(new File(output, name + ".png"))) {
            require(image.compress(Bitmap.CompressFormat.PNG, 100, file));
        } finally { image.recycle(); }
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
