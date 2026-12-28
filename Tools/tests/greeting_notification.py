#!/usr/bin/env python3
"""Host regression for the app-owned persistent greeting notification."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
production = root / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/GreetingNotification.java"
sources = {
    "android/Manifest.java": "package android; public final class Manifest { public static final class permission { public static final String POST_NOTIFICATIONS = \"android.permission.POST_NOTIFICATIONS\"; } }",
    "android/os/Build.java": "package android.os; public final class Build { public static final class VERSION { public static int SDK_INT = 34; } public static final class VERSION_CODES { public static final int M = 23; public static final int O = 26; } }",
    "android/content/pm/PackageManager.java": "package android.content.pm; public final class PackageManager { public static final int PERMISSION_GRANTED = 0; }",
    "android/content/Intent.java": "package android.content; public class Intent { public static final int FLAG_ACTIVITY_CLEAR_TOP = 1, FLAG_ACTIVITY_SINGLE_TOP = 2; public static final String ACTION_BOOT_COMPLETED = \"android.intent.action.BOOT_COMPLETED\"; private String action; public Intent(Context context, Class<?> activity) {} public Intent addFlags(int flags) { return this; } public Intent setAction(String value) { action = value; return this; } public String getAction() { return action; } }",
    "android/content/BroadcastReceiver.java": "package android.content; public abstract class BroadcastReceiver { public abstract void onReceive(Context context, Intent intent); }",
    "android/content/SharedPreferences.java": """
package android.content;
import java.util.HashMap;
import java.util.Map;
public class SharedPreferences {
    public final Map<String, Boolean> values = new HashMap<>();
    public boolean getBoolean(String key, boolean defValue) { return values.getOrDefault(key, defValue); }
    public Editor edit() { return new Editor(); }
    public class Editor {
        public Editor putBoolean(String key, boolean value) { values.put(key, value); return this; }
        public void apply() {}
    }
}
""",
    "android/content/Context.java": """
package android.content;
public class Context {
    public static final int MODE_PRIVATE = 0;
    public int permission = 0;
    public android.app.NotificationManager manager = new android.app.NotificationManager();
    public SharedPreferences prefs = new SharedPreferences();
    public int checkSelfPermission(String name) { return permission; }
    public <T> T getSystemService(Class<T> type) { return type.cast(manager); }
    public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
}
""",
    "android/app/Notification.java": "package android.app; public class Notification { public String text; public boolean ongoing, silent; public int icon; public PendingIntent deleteIntent; }",
    "android/app/NotificationChannel.java": """
package android.app;
public class NotificationChannel {
    private final String id; private final int importance; private CharSequence name; public boolean showBadge = true;
    public NotificationChannel(String id, CharSequence name, int importance) { this.id = id; this.name = name; this.importance = importance; }
    public String getId() { return id; }
    public CharSequence getName() { return name; }
    public void setName(CharSequence value) { name = value; }
    public int getImportance() { return importance; }
    public void setShowBadge(boolean value) { showBadge = value; }
}
""",
    "android/app/NotificationManager.java": """
package android.app;
import java.util.HashMap;
import java.util.Map;
public class NotificationManager {
    public static final int IMPORTANCE_NONE = 0, IMPORTANCE_LOW = 2;
    public boolean enabled = true;
    public int notifyCalls;
    public final Map<String, NotificationChannel> channels = new HashMap<>();
    public final Map<String, Notification> notifications = new HashMap<>();
    public boolean areNotificationsEnabled() { return enabled; }
    public NotificationChannel getNotificationChannel(String id) { return channels.get(id); }
    public void createNotificationChannel(NotificationChannel channel) { channels.put(channel.getId(), channel); }
    public void notify(String tag, int id, Notification notification) { notifications.put(tag + id, notification); notifyCalls++; }
    public void cancel(String tag, int id) { notifications.remove(tag + id); }
}
""",
    "android/app/PendingIntent.java": "package android.app; public class PendingIntent { public static final int FLAG_IMMUTABLE = 1, FLAG_UPDATE_CURRENT = 2; public static PendingIntent getActivity(android.content.Context context, int id, android.content.Intent intent, int flags) { return new PendingIntent(); } public static PendingIntent getBroadcast(android.content.Context context, int id, android.content.Intent intent, int flags) { return new PendingIntent(); } }",
    "androidx/core/graphics/drawable/IconCompat.java": "package androidx.core.graphics.drawable; public class IconCompat { public final int id; public IconCompat(int id) { this.id = id; } }",
    "androidx/core/app/NotificationCompat.java": """
package androidx.core.app;
import androidx.core.graphics.drawable.IconCompat;
public final class NotificationCompat {
    public static final int PRIORITY_LOW = -1;
    public static class Builder {
        private final android.app.Notification notification = new android.app.Notification();
        public Builder(android.content.Context context, String channel) {}
        public Builder setSmallIcon(int value) { notification.icon = value; return this; }
        public Builder setSmallIcon(IconCompat value) { notification.icon = value != null ? value.id : 0; return this; }
        public Builder setContentText(CharSequence value) { notification.text = value.toString(); return this; }
        public Builder setContentIntent(android.app.PendingIntent value) { return this; }
        public Builder setDeleteIntent(android.app.PendingIntent value) { notification.deleteIntent = value; return this; }
        public Builder setOngoing(boolean value) { notification.ongoing = value; return this; }
        public Builder setSilent(boolean value) { notification.silent = value; return this; }
        public Builder setOnlyAlertOnce(boolean value) { return this; }
        public Builder setShowWhen(boolean value) { return this; }
        public Builder setPriority(int value) { return this; }
        public android.app.Notification build() { return notification; }
    }
}
""",
    "org/telegram/ui/LaunchActivity.java": "package org.telegram.ui; public class LaunchActivity {}",
    "org/telegram/messenger/FileLog.java": "package org.telegram.messenger; public final class FileLog { public static void e(RuntimeException error) { throw error; } }",
    "org/telegram/messenger/AndroidUtilities.java": "package org.telegram.messenger; public final class AndroidUtilities { public static void runOnUIThread(Runnable task) { task.run(); } }",
    "org/telegram/messenger/SharedConfig.java": "package org.telegram.messenger; public final class SharedConfig { public static String passcodeHash = \"\"; public static boolean appLocked; public static void loadConfig() {} public static void saveConfig() {} }",
    "org/telegram/messenger/ApplicationLoader.java": "package org.telegram.messenger; public final class ApplicationLoader { public static void startPushService() {} }",
    "uz/unnarsx/cherrygram/core/helpers/CGResourcesHelper.java": "package uz.unnarsx.cherrygram.core.helpers; import androidx.core.graphics.drawable.IconCompat; public final class CGResourcesHelper { public static int getProperNotificationIcon() { return 7; } public static IconCompat getNotificationSmallIcon() { return new IconCompat(7); } }",
    "GreetingNotificationTest.java": """
import android.Manifest;
import android.app.*;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import me.s0nd3r.rustgram.features.GreetingNotification;

public final class GreetingNotificationTest {
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static void main(String[] args) {
        Context context = new Context();
        NotificationManager manager = context.manager;
        GreetingNotification.show(context);
        Notification notification = manager.notifications.get("rustgram_greeting4902");
        check(notification != null && "🙂".equals(notification.text), "show a single consistent smiley");
        check(notification.ongoing && notification.silent && notification.icon == 7, "ongoing, quiet, app-branded notification");
        check(notification.deleteIntent != null, "dismissal callback restores the notification");
        check(manager.channels.get("rustgram_greeting").getImportance() == NotificationManager.IMPORTANCE_LOW, "low-importance channel");
        check("RustGram".contentEquals(manager.channels.get("rustgram_greeting").getName()), "use an app name for the notification channel");
        check(!manager.channels.get("rustgram_greeting").showBadge, "no app badge");
        GreetingNotification.show(context);
        check(manager.notifications.size() == 1 && manager.notifyCalls == 2, "repost updates one stable notification");
        int callbacks = manager.notifyCalls;
        new org.telegram.messenger.AppStartReceiver().onReceive(context,
                new android.content.Intent(context, org.telegram.messenger.AppStartReceiver.class)
                        .setAction(GreetingNotification.ACTION_DISMISSED));
        check(manager.notifyCalls == callbacks + 1, "dismissal immediately reposts the greeting");

        context.permission = -1;
        GreetingNotification.show(context);
        check(manager.notifyCalls == callbacks + 1, "respect notification permission");
        context.permission = PackageManager.PERMISSION_GRANTED;
        manager.enabled = false;
        GreetingNotification.show(context);
        check(manager.notifyCalls == callbacks + 1, "respect app-level notification setting");
        manager.enabled = true;
        manager.channels.put("rustgram_greeting", new NotificationChannel("rustgram_greeting", "(^o^)<3:-):3:O:38-)", NotificationManager.IMPORTANCE_LOW));
        GreetingNotification.show(context);
        check("RustGram".contentEquals(manager.channels.get("rustgram_greeting").getName()), "rename the old app-created channel");
        check(manager.notifyCalls == callbacks + 2, "restore after migrating the old channel name");
        manager.channels.put("rustgram_greeting", new NotificationChannel("rustgram_greeting", "My custom channel", NotificationManager.IMPORTANCE_LOW));
        GreetingNotification.show(context);
        check("My custom channel".contentEquals(manager.channels.get("rustgram_greeting").getName()), "preserve a user-renamed channel");
        manager.channels.put("rustgram_greeting", new NotificationChannel("rustgram_greeting", "test", NotificationManager.IMPORTANCE_NONE));
        GreetingNotification.show(context);
        check(manager.notifyCalls == callbacks + 3, "respect a disabled greeting channel");

        Build.VERSION.SDK_INT = 25;
        context = new Context();
        GreetingNotification.show(context);
        check(context.manager.channels.isEmpty() && context.manager.notifications.size() == 1, "pre-O Android does not require channels");
        GreetingNotification.setEnabled(context, false);
        check(!GreetingNotification.isEnabled(context) && context.manager.notifications.isEmpty(), "disabling cancels the greeting");
        int disabledCalls = context.manager.notifyCalls;
        GreetingNotification.show(context);
        new org.telegram.messenger.AppStartReceiver().onReceive(context,
                new android.content.Intent(context, org.telegram.messenger.AppStartReceiver.class)
                        .setAction(GreetingNotification.ACTION_DISMISSED));
        check(context.manager.notifyCalls == disabledCalls && context.manager.notifications.isEmpty(), "disabled greeting never reposts");
        GreetingNotification.setEnabled(context, true);
        check(GreetingNotification.isEnabled(context) && context.manager.notifications.size() == 1, "re-enabling restores the greeting");
        System.out.println("Greeting notification passed: message, ongoing state, permission, channel controls, toggle and legacy Android");
    }
}
""",
}

with tempfile.TemporaryDirectory(prefix="rustgram-greeting-") as directory:
    tmp = Path(directory)
    paths = []
    for name, content in sources.items():
        path = tmp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        paths.append(str(path))
    receiver = root / "TMessagesProj/src/main/java/org/telegram/messenger/AppStartReceiver.java"
    subprocess.run(["javac", "-d", str(tmp / "classes"), str(production), str(receiver), *paths], check=True)
    subprocess.run(["java", "-ea", "-cp", str(tmp / "classes"), "GreetingNotificationTest"], check=True)
