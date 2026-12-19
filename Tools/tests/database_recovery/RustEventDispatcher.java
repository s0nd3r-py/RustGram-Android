package me.s0nd3r.rustgram.core;

// Service boundary only. This suite does not simulate Rust account generations.
public final class RustEventDispatcher {
    public static Runnable openObserver;
    public static int opens;

    public static void closeStorage(int account) {}
    public static void beginStorageLifecycle(int account) {}
    public static void prepareStorageOpen(int account) {}
    public static void openStorage(int account, String path) {
        opens++;
        if (openObserver != null) openObserver.run();
    }
}
