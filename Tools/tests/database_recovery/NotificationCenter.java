package org.telegram.messenger;

// Android UI notification sink only; the production reset lambda runs unchanged.
public final class NotificationCenter {
    public static final int didClearDatabase = 1;
    public static final int onDatabaseReset = 2;
    public static int resetEvents;
    private static final NotificationCenter instance = new NotificationCenter();

    public static NotificationCenter getInstance(int account) { return instance; }
    public void postNotificationName(int event, Object... args) {
        if (event == onDatabaseReset) resetEvents++;
    }
}
