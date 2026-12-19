package org.telegram.messenger;

import java.util.ArrayDeque;

// Deterministic service boundary. The subclass is extracted from MessagesStorage;
// this parent preserves virtual dispatch, ordering, front posts and cancellation.
public class DispatchQueue2 {
    private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
    long lastDelay;

    public DispatchQueue2(String name, boolean start) {}
    public boolean postRunnable(Runnable task) { return postRunnable(task, 0); }
    public boolean postRunnable(Runnable task, long delay) {
        lastDelay = delay;
        pending.addLast(task);
        return true;
    }
    public boolean postToFrontRunnable(Runnable task) { pending.addFirst(task); return true; }
    public void cancelRunnable(Runnable task) { pending.removeIf(entry -> entry == task); }
    public void cleanupQueue() { pending.clear(); }
    public int size() { return pending.size(); }
    public void runNext() { pending.removeFirst().run(); }
    public void drain() { while (!pending.isEmpty()) runNext(); }
}
