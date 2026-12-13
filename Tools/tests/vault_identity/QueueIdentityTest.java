package org.telegram.messenger;

import java.util.List;
import java.util.concurrent.Callable;
import me.s0nd3r.rustgram.core.NativeCache;
import me.s0nd3r.rustgram.core.RustEventDispatcher;
import org.telegram.tgnet.BufferPool;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;

// Compiles and invokes the production queue, task context, request adapters,
// processUpdates remap gate, continuation, entry points and writer expressions.
public final class QueueIdentityTest {
    private static final int ACCOUNT = 0;
    private static final long A = 7101;
    private static final long B = 7202;
    private static int paths;

    private static MessagesStorage storage(boolean open) {
        RustEventDispatcher.closeStorage(ACCOUNT);
        UserConfig.getInstance(ACCOUNT).setUserId(A);
        UserConfig.getInstance(ACCOUNT).setActivated(true);
        MessagesStorage storage = new MessagesStorage(ACCOUNT, "/synthetic/queues/" + paths++ + "/rust_cache.db");
        new MessagesController(storage);
        if (open) RustEventDispatcher.openStorage(ACCOUNT, storage.path);
        return storage;
    }

    private static void switchTo(MessagesStorage storage, long identity) {
        RustEventDispatcher.closeStorage(ACCOUNT);
        UserConfig.getInstance(ACCOUNT).setUserId(identity);
        RustEventDispatcher.openStorage(ACCOUNT, storage.path);
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void putVault() {
        RustEventDispatcher.recordDeletedMessage(ACCOUNT, RustEventDispatcher.captureStorageGeneration(ACCOUNT),
                42, 7, 11, 123, "pending payload", "text");
    }

    private static void queuePayload(MessagesStorage storage) {
        storage.putUsersAndChats(List.of(new TLRPC.User()), List.of(new TLRPC.Chat()), true, true);
        storage.getStorageQueue().postRunnable(QueueIdentityTest::putVault);
        storage.getStorageQueue().postRunnable(() -> storage.putMessage(new TLRPC.Message()));
    }

    private static void expectPayload(boolean expected) {
        require((RustEventDispatcher.getUserFromCache(ACCOUNT, 11) != null) == expected, "user cache ownership");
        require((RustEventDispatcher.getChatFromCache(ACCOUNT, 42) != null) == expected, "chat cache ownership");
        require((!RustEventDispatcher.getDeletedMessages(ACCOUNT, 42, 10).isEmpty()) == expected, "vault ownership");
        require((!RustEventDispatcher.searchFts(ACCOUNT, 42L, "after", 10).isEmpty()) == expected, "FTS ownership");
    }

    private static void pendingLogin() {
        MessagesStorage storage = storage(true);
        storage.cleanup(true); // Real login ordering: synchronous revoke, queued reopen.
        long pending = RustEventDispatcher.captureStorageGeneration(ACCOUNT);
        require(pending < 0, "authenticated lifecycle must reserve a pending token");
        queuePayload(storage); // Queued before cleanup/open has run.
        RustEventDispatcher.prewarmColdStart("/synthetic/cold", ACCOUNT);
        storage.storageQueue.runNext();
        require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) > 0, "primary open resolves the pending lifecycle");
        storage.storageQueue.drain();
        Utilities.stageQueue.drain();
        long cacheReads = NativeCache.INSTANCE.getReads().get();
        Utilities.INSTANCE.getGlobalQueue().drain();
        require(NativeCache.INSTANCE.getReads().get() == cacheReads + 1, "pending cold-start work resolves after the same lifecycle opens");
        require(storage.primaryBatches == 1, "primary user/chat producer ran");
        expectPayload(true);
        require(RustEventDispatcher.getUserFromCache(ACCOUNT, 11)[0] == 17, "real user writer bytes");
        require(RustEventDispatcher.getChatFromCache(ACCOUNT, 42)[0] == 23, "real chat writer bytes");
    }

    private static void pendingRejectsReplacement(boolean sameIdentity) {
        MessagesStorage storage = storage(false);
        RustEventDispatcher.beginStorageLifecycle(ACCOUNT);
        queuePayload(storage);
        long first = RustEventDispatcher.captureStorageGeneration(ACCOUNT);
        if (!sameIdentity) UserConfig.getInstance(ACCOUNT).setUserId(B);
        RustEventDispatcher.beginStorageLifecycle(ACCOUNT);
        require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) != first, "new lifecycle revokes the old pending token");
        storage.openDatabase(1);
        storage.storageQueue.drain();
        require(storage.primaryBatches == 1, "fixture primary path still ran");
        expectPayload(false);
    }

    private static void unauthenticatedNeverUpgrades() {
        MessagesStorage storage = storage(false);
        UserConfig.getInstance(ACCOUNT).setUserId(0);
        RustEventDispatcher.beginStorageLifecycle(ACCOUNT);
        queuePayload(storage);
        UserConfig.getInstance(ACCOUNT).setUserId(A);
        RustEventDispatcher.beginStorageLifecycle(ACCOUNT);
        storage.openDatabase(1);
        storage.storageQueue.drain();
        expectPayload(false);
    }

    private static TLRPC.Updates updates() {
        TLRPC.TL_updates updates = new TLRPC.TL_updates();
        updates.updates.add(new TL_update.TL_updateMessageID());
        updates.updates.add(new TLRPC.Update());
        updates.users.add(new TLRPC.User());
        updates.chats.add(new TLRPC.Chat());
        return updates;
    }

    private static void remapContinuation(boolean replace) {
        MessagesStorage storage = storage(true);
        MessagesController controller = storage.controller;
        require(controller.request(19) == 1 && controller.network.flags == 19, "request token and flags preserved");
        controller.network.respond(updates());
        require(storage.storageQueue.size() == 2, "remap and following continuation queued separately");
        storage.storageQueue.runNext();
        storage.storageQueue.runNext();
        require(controller.remaps == 1 && Utilities.stageQueue.size() == 1, "actual remap gate waits for storage before stage");
        if (replace) switchTo(storage, B);
        Utilities.stageQueue.drain(); // Release the actual storage -> stage -> processUpdates continuation.
        storage.storageQueue.drain();
        require((!RustEventDispatcher.getMessageEdits(ACCOUNT, 42, 7).isEmpty()) == !replace, "held edit must retain A ownership");
        require((RustEventDispatcher.getUserFromCache(ACCOUNT, 11) != null) == !replace, "held remap user cache");
        require((RustEventDispatcher.getChatFromCache(ACCOUNT, 42) != null) == !replace, "held remap chat cache");
        require((!RustEventDispatcher.searchFts(ACCOUNT, 42L, "after", 10).isEmpty()) == !replace, "held remap FTS");
        if (!replace) {
            require(RustEventDispatcher.getMessageEdits(ACCOUNT, 42, 7).get(0).getOldText().equals("before"), "independent edit oracle");
        }
    }

    private static void requestAndStoredReplay() {
        MessagesStorage storage = storage(true);
        MessagesController controller = storage.controller;
        controller.typedRequest();
        TLRPC.Updates stored = updates();
        stored.updates.remove(0);
        controller.hold(stored);
        switchTo(storage, B);
        controller.network.respond(stored); // Old response must bind before processUpdates, including typed path.
        controller.replay(stored); // Replay is a second asynchronous ownership boundary.
        AndroidUtilities.ui.drain();
        storage.storageQueue.drain();
        require(RustEventDispatcher.getMessageEdits(ACCOUNT, 42, 7).isEmpty(), "typed response and stored replay reject A edit");
        require(RustEventDispatcher.getUserFromCache(ACCOUNT, 11) == null, "typed response and replay reject A cache");
        require(RustEventDispatcher.searchFts(ACCOUNT, 42L, "after", 10).isEmpty(), "typed response and replay reject A FTS");
    }

    private static void adminAndReactionRequest(boolean replace, boolean reaction) {
        MessagesStorage storage = storage(true);
        MessagesController controller = storage.controller;
        if (reaction) controller.deleteReactionsFromMessage(42, 11, 7);
        else require(controller.adminRequest(null) == 1, "bound variable delegate preserves request token");
        if (replace) switchTo(storage, B);
        TLRPC.Updates payload = updates();
        payload.updates.remove(0);
        controller.network.respond(payload);
        AndroidUtilities.ui.drain(); // Typed reaction processing runs on its original UI executor.
        storage.storageQueue.drain();
        require((!RustEventDispatcher.getMessageEdits(ACCOUNT, 42, 7).isEmpty()) == !replace, "admin/reaction vault ownership");
        require((RustEventDispatcher.getUserFromCache(ACCOUNT, 11) != null) == !replace, "admin/reaction user cache ownership");
        require((RustEventDispatcher.getChatFromCache(ACCOUNT, 42) != null) == !replace, "admin/reaction chat cache ownership");
        require((!RustEventDispatcher.searchFts(ACCOUNT, 42L, "after", 10).isEmpty()) == !replace, "admin/reaction FTS ownership");
    }

    private static void cancellationAndNestedContext() {
        MessagesStorage storage = storage(true);
        long generation = RustEventDispatcher.captureStorageGeneration(ACCOUNT);
        int[] ran = {0};
        Runnable cancelled = () -> ran[0]++;
        storage.storageQueue.postRunnable(cancelled, 55);
        storage.storageQueue.postToFrontRunnable(cancelled);
        storage.storageQueue.cancelRunnable(cancelled);
        storage.storageQueue.drain();
        require(ran[0] == 0, "cancel original runnable removes every wrapper");
        storage.storageQueue.postRunnable(() -> ran[0]++);
        storage.storageQueue.cleanupQueue();
        storage.storageQueue.drain();
        require(ran[0] == 0, "cleanup cancels wrapped work");
        RustEventDispatcher.runStorageTask(ACCOUNT, 0, () -> {
            require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) == 0, "revoked zero context stays zero");
            RustEventDispatcher.runStorageTask(ACCOUNT, generation, () -> {
                require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) == generation, "nested explicit context");
                storage.controller.ui(QueueIdentityTest::putVault, 77);
            });
            require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) == 0, "nested context restores zero");
            try {
                RustEventDispatcher.callStorageTask(ACCOUNT, generation, (Callable<Void>) () -> { throw new IllegalStateException("synthetic"); });
                throw new AssertionError("expected callable exception");
            } catch (IllegalStateException expected) {
                require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) == 0, "exception restores outer context");
            }
        });
        require(RustEventDispatcher.captureStorageGeneration(ACCOUNT) == generation, "outer context removed");
        require(AndroidUtilities.ui.lastDelay == 77, "delayed UI adapter preserves delay");
        AndroidUtilities.ui.drain();
        require(RustEventDispatcher.getDeletedMessages(ACCOUNT, 42, 10).size() == 1, "nested valid UI work succeeds");
    }

    public static void main(String[] args) {
        pendingLogin();
        pendingRejectsReplacement(false);
        pendingRejectsReplacement(true);
        unauthenticatedNeverUpgrades();
        remapContinuation(true);
        remapContinuation(false);
        requestAndStoredReplay();
        adminAndReactionRequest(true, false);
        adminAndReactionRequest(false, false);
        adminAndReactionRequest(true, true);
        adminAndReactionRequest(false, true);
        cancellationAndNestedContext();
        require(BufferPool.INSTANCE.getLive().isEmpty(), "synthetic user/chat buffers are released");
        System.out.println("Production queue, pending lifecycle, remap/edit, request, replay and cancellation regressions passed");
    }
}
