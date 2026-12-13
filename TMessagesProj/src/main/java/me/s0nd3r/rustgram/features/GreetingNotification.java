package me.s0nd3r.rustgram.features;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import org.telegram.messenger.FileLog;
import org.telegram.ui.LaunchActivity;

import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;

public final class GreetingNotification {
    private static final String CHANNEL = "rustgram_greeting";
    private static final String TEXT = "(^o^)<3:-):3:O:38-)";
    private static final int ID = 4902;
    public static final String ACTION_DISMISSED = "me.s0nd3r.rustgram.GREETING_DISMISSED";

    private GreetingNotification() {}

    public static void show(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) return;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null || !manager.areNotificationsEnabled()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
                if (channel == null) {
                    channel = new NotificationChannel(CHANNEL, TEXT, NotificationManager.IMPORTANCE_LOW);
                    channel.setShowBadge(false);
                    manager.createNotificationChannel(channel);
                } else if (channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                    return;
                }
            }

            Intent open = new Intent(context, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent tap = PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_IMMUTABLE);
            Intent dismissed = new Intent(context, org.telegram.messenger.AppStartReceiver.class).setAction(ACTION_DISMISSED);
            PendingIntent restore = PendingIntent.getBroadcast(context, ID, dismissed, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            // The tag keeps the greeting separate from account and chat notification IDs.
            manager.notify(CHANNEL, ID, new NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(CGResourcesHelper.getProperNotificationIcon())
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
