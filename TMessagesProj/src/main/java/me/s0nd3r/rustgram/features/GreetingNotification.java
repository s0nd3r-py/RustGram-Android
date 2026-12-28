package me.s0nd3r.rustgram.features;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import org.telegram.messenger.FileLog;
import org.telegram.ui.LaunchActivity;

import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;

public final class GreetingNotification {
    private static final String CHANNEL = "rustgram_greeting";
    private static final String CHANNEL_NAME = "RustGram";
    private static final String LEGACY_CHANNEL_NAME = "(^o^)<3:-):3:O:38-)";
    private static final String PREFS = "rustgram_greeting";
    private static final String KEY_ENABLED = "enabled";
    private static final String TEXT = "🙂";
    private static final int ID = 4902;
    public static final String ACTION_DISMISSED = "me.s0nd3r.rustgram.GREETING_DISMISSED";

    private GreetingNotification() {}

    public static boolean isEnabled(Context context) {
        if (context == null) return true;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return prefs == null || prefs.getBoolean(KEY_ENABLED, true);
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static void setEnabled(Context context, boolean enabled) {
        if (context == null) return;
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (prefs != null) {
                prefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
            }
        } catch (RuntimeException e) {
            FileLog.e(e);
        }
        if (enabled) {
            show(context);
        } else {
            cancel(context);
        }
    }

    public static void cancel(Context context) {
        if (context == null) return;
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.cancel(CHANNEL, ID);
            }
        } catch (RuntimeException e) {
            FileLog.e(e);
        }
    }

    public static void show(Context context) {
        if (context == null) return;
        try {
            if (!isEnabled(context)) {
                cancel(context);
                return;
            }
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null || !manager.areNotificationsEnabled()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
                if (channel == null) {
                    channel = new NotificationChannel(CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
                    channel.setShowBadge(false);
                    manager.createNotificationChannel(channel);
                } else if (channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                    return;
                } else if (LEGACY_CHANNEL_NAME.contentEquals(channel.getName())) {
                    channel.setName(CHANNEL_NAME);
                    manager.createNotificationChannel(channel);
                }
            }

            Intent open = new Intent(context, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent tap = PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_IMMUTABLE);
            Intent dismissed = new Intent(context, org.telegram.messenger.AppStartReceiver.class).setAction(ACTION_DISMISSED);
            PendingIntent restore = PendingIntent.getBroadcast(context, ID, dismissed, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            // The tag keeps the greeting separate from account and chat notification IDs.
            NotificationCompat.Builder greetingBuilder = new NotificationCompat.Builder(context, CHANNEL);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                greetingBuilder.setSmallIcon(CGResourcesHelper.getNotificationSmallIcon());
            } else {
                greetingBuilder.setSmallIcon(CGResourcesHelper.getProperNotificationIcon());
            }
            manager.notify(CHANNEL, ID, greetingBuilder
                    .setContentText(TEXT)
                    .setContentIntent(tap)
                    .setDeleteIntent(restore)
                    .setOngoing(true)
                    .setSilent(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build());
        } catch (RuntimeException e) {
            FileLog.e(e);
        }
    }
}
