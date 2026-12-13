package org.telegram.messenger;

public final class AndroidUtilities {
    static final DispatchQueue2 ui = new DispatchQueue2("ui", false);
    public static void runOnUIThread(Runnable task) { ui.postRunnable(task); }
    public static void runOnUIThread(Runnable task, long delay) { ui.postRunnable(task, delay); }
}
