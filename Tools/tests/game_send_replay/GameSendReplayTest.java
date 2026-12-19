import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

/** Deterministic barriers, disposable fake storage and a deduplicating fake server. */
public final class GameSendReplayTest {
    private static final long SUPPLIED_ID = -0x102030405060708L;
    private static final long FIRST_GENERATED_ID = 0x6162636465666768L;

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static byte[] serialize(TLObject object) {
        SerializedData data = new SerializedData();
        object.serializeToStream(data);
        return data.toByteArray();
    }

    private static String payload(TLRPC.TL_messages_sendMedia request) {
        return Base64.getEncoder().encodeToString(serialize(request.peer)) + ":"
                + Base64.getEncoder().encodeToString(serialize(request.media));
    }

    private static TLRPC.InputPeer peer(int kind) {
        TLRPC.InputPeer peer;
        if (kind == 0) {
            peer = new TLRPC.TL_inputPeerUser();
            peer.user_id = 0x102030405L;
        } else if (kind == 1) {
            peer = new TLRPC.TL_inputPeerChat();
            peer.chat_id = 0x203040506L;
        } else {
            peer = new TLRPC.TL_inputPeerChannel();
            peer.channel_id = 0x304050607L;
        }
        peer.access_hash = -0x112233445566778L;
        return peer;
    }

    private static TLRPC.TL_inputMediaGame game(boolean shortName) {
        TLRPC.TL_inputMediaGame media = new TLRPC.TL_inputMediaGame();
        if (shortName) {
            TLRPC.TL_inputGameShortName game = new TLRPC.TL_inputGameShortName();
            TLRPC.TL_inputUser bot = new TLRPC.TL_inputUser();
            bot.user_id = 0x405060708L;
            bot.access_hash = -0x223344556677889L;
            game.bot_id = bot;
            game.short_name = "synthetic_game_\u03b1";
            media.id = game;
        } else {
            TLRPC.TL_inputGameID game = new TLRPC.TL_inputGameID();
            game.id = 0x506070809L;
            game.access_hash = -0x33445566778899aL;
            media.id = game;
        }
        return media;
    }

    // Only these bytes survive a simulated process restart. Queued writes and
    // transport callbacks belong to Process and are deliberately abandoned.
    private static final class Disk {
        final Map<Long, byte[]> rows = new LinkedHashMap<>();
        long nextTaskId = 101;
        int allocations;
    }

    private static final class Server {
        final Map<Long, String> accepted = new LinkedHashMap<>();
        final List<TLRPC.TL_messages_sendMedia> attempts = new ArrayList<>();

        void accept(TLRPC.TL_messages_sendMedia request) {
            check(request.random_id != 0, "Transport received zero random_id");
            String body = payload(request);
            String prior = accepted.putIfAbsent(request.random_id, body);
            check(prior == null || prior.equals(body), "An ID was reused for a different payload");
            attempts.add(request);
        }

        TLRPC.TL_messages_sendMedia last() {
            return attempts.get(attempts.size() - 1);
        }
    }

    private interface Completion {
        void run(Object response, Object error);
    }

    private static final class Transport {
        final Server server;
        final List<Completion> callbacks = new ArrayList<>();

        Transport(Server server) {
            this.server = server;
        }

        void sendRequest(TLRPC.TL_messages_sendMedia request, Completion callback) {
            server.accept(request); // Acceptance occurs before any completion is delivered.
            callbacks.add(callback);
        }

        void complete(int index) {
            callbacks.remove(index).run(new TLRPC.Updates(), null);
        }
    }

    private static final class Process {
        final MessagesController controller = new MessagesController();
        final MessagesStorage storage;
        final Transport transport;
        final SendMessagesHelper helper;
        final long randomSeed;
        int randomCalls;

        Process(Disk disk, Server server, int generation) {
            randomSeed = FIRST_GENERATED_ID + 1000L * generation;
            transport = new Transport(server);
            storage = new MessagesStorage(disk);
            helper = new SendMessagesHelper(this);
            storage.helper = helper;
        }

        long nextRandomId() {
            return randomSeed + randomCalls++;
        }
    }

    private static final class MessagesStorage {
        final Disk disk;
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        final List<Long> removalRequests = new ArrayList<>();
        SendMessagesHelper helper;

        MessagesStorage(Disk disk) {
            this.disk = disk;
        }

        long createPendingTask(NativeByteBuffer data) {
            if (data == null) {
                return 0;
            }
            long taskId = disk.nextTaskId++;
            disk.allocations++;
            queue.add(() -> {
                disk.rows.put(taskId, data.toByteArray());
                data.reuse();
            });
            return taskId; // Allocation/enqueue is explicitly not durable insertion.
        }

        void removePendingTask(long taskId) {
            removalRequests.add(taskId);
            queue.add(() -> disk.rows.remove(taskId));
        }

        void drain() {
            while (!queue.isEmpty()) {
                queue.remove().run();
            }
        }

        SendMessagesHelper getSendMessagesHelper() {
            return helper;
        }

        void replayAll() {
            for (Map.Entry<Long, byte[]> row : new LinkedHashMap<>(disk.rows).entrySet()) {
                long taskId = row.getKey();
                NativeByteBuffer data = new NativeByteBuffer(row.getValue());
                int type = data.readInt32(false);
                switch (type) {
                    /* @REPLAY_CASE_3@ */
                    default:
                        throw new AssertionError("Unexpected pending task type: " + type);
                }
                check(data.remaining() == 0, "Production replay did not consume the entire TL payload");
                data.reuse();
            }
        }
    }

    private static final class SendMessagesHelper {
        final int currentAccount = 0;
        final Process process;

        SendMessagesHelper(Process process) {
            this.process = process;
        }

        MessagesController getMessagesController() { return process.controller; }
        MessagesStorage getMessagesStorage() { return process.storage; }
        Transport getConnectionsManager() { return process.transport; }
        long getNextRandomId() { return process.nextRandomId(); }

        /* @SEND_GAME@ */
    }

    private static final class MessagesController {
        int updates;
        static MessagesController getNotificationsSettings(int account) { return new MessagesController(); }
        boolean getBoolean(String name, boolean fallback) { return fallback; }
        TLRPC.Chat getChat(long id) { return new TLRPC.Chat(); }
        TLRPC.ChatFull getChatFull(long id) { return new TLRPC.ChatFull(); }
        TLRPC.InputPeer getInputPeer(long id) { return peer(0); }
        long getSendPaidMessagesStars(long id) { return 0; }
        boolean isUserContactBlocked(long id) { return false; }
        void processUpdates(TLRPC.Updates updates, boolean fromQueue) { this.updates++; }
    }

    private static final class UserConfig {
        static UserConfig getInstance(int account) { return new UserConfig(); }
        long getClientUserId() { return 1; }
    }

    private static final class ChatObject {
        static long getSendAsPeerId(TLRPC.Chat chat, TLRPC.ChatFull full) { return 1; }
    }

    private static final class DialogObject {
        static long getPeerDialogId(TLRPC.InputPeer peer) {
            return peer.user_id != 0 ? peer.user_id : -(peer.chat_id != 0 ? peer.chat_id : peer.channel_id);
        }
        static long getMessagesStarsPrice(boolean blocked) { return 0; }
    }

    private static final class FileLog {
        static void e(Exception error) { throw new AssertionError("Production send serialization failed", error); }
    }

    private static void storedIdentity(byte[] bytes, long expected) {
        // Observe the header after real replay has run; this is not a replacement
        // serializer or replay implementation. All peer/game parsing uses case 3.
        SerializedData header = new SerializedData(bytes);
        check(header.readInt32(true) == 3, "Stored task lost its type-3 discriminator");
        check(header.readInt64(true) == expected, "Task did not persist exact transmitted random_id");
    }

    private static void restartCase(int peerKind, boolean shortName, long supplied) {
        String label = "peer=" + peerKind + ", shortName=" + shortName + ", supplied=" + supplied;
        Disk disk = new Disk();
        Server server = new Server();
        Process process = new Process(disk, server, 0);
        process.helper.sendGame(peer(peerKind), game(shortName), supplied, 0);
        long expected = supplied == 0 ? FIRST_GENERATED_ID : supplied;
        check(server.last().random_id == expected, "Initial request identity: " + label);
        check(process.randomCalls == (supplied == 0 ? 1 : 0), "Initial RNG call count: " + label);
        check(server.last().message.equals(""), "Game send changed message text");
        String originalPayload = payload(server.last());
        check(server.accepted.size() == 1 && process.transport.callbacks.size() == 1,
                "Fixture did not reach acceptance before callback");
        check(disk.rows.isEmpty() && process.storage.queue.size() == 1,
                "Fake storage hid the asynchronous creation boundary");
        process.storage.drain(); // Persist the production-serialized task before killing the process.
        check(disk.rows.size() == 1, "Missing inserted task");
        long taskId = disk.rows.keySet().iterator().next();
        byte[] originalBytes = disk.rows.get(taskId).clone();

        for (int generation = 1; generation <= 3; generation++) {
            process = new Process(disk, server, generation); // Prior callback is lost.
            process.storage.replayAll();
            check(server.accepted.size() == 1,
                    "SS-06: accepted-before-callback replay created a second fake server action: " + label);
            check(server.last().random_id == expected && process.randomCalls == 0,
                    "Restart changed the request identity or generated a replacement: " + label);
            check(payload(server.last()).equals(originalPayload), "Replay changed peer/game bytes: " + label);
            check(disk.allocations == 1 && disk.rows.size() == 1 && process.storage.queue.isEmpty(),
                    "Replay created or prematurely removed a task");
            check(Arrays.equals(originalBytes, disk.rows.get(taskId)), "Replay rewrote persisted bytes");
            storedIdentity(disk.rows.get(taskId), expected);
        }

        process.transport.complete(0);
        check(process.controller.updates == 1, "Success callback did not process updates");
        check(process.storage.removalRequests.equals(List.of(taskId)) && disk.rows.containsKey(taskId),
                "Removal did not use the original task ID or bypassed the queue");
        // Crash after callback, before the queued DELETE executes.
        process = new Process(disk, server, 4);
        process.storage.replayAll();
        check(server.last().random_id == expected && server.accepted.size() == 1 && process.randomCalls == 0,
                "Delayed-removal replay duplicated the accepted action");
        process.transport.complete(0);
        check(disk.rows.containsKey(taskId), "Callback itself removed durable bytes");
        process.storage.drain();
        check(disk.rows.isEmpty() && disk.allocations == 1, "Original pending task was not removed");
        int attempts = server.attempts.size();
        new Process(disk, server, 5).storage.replayAll();
        check(server.attempts.size() == attempts && attempts == 5, "Deleted task replayed or restart was skipped");
        System.out.println("PASS persisted identity / repeated restart / delayed removal: " + label);
    }

    private static void multipleTasks() {
        Disk disk = new Disk();
        Server server = new Server();
        Process process = new Process(disk, server, 0);
        process.helper.sendGame(peer(0), game(true), 0, 0);
        process.helper.sendGame(peer(1), game(false), SUPPLIED_ID, 0);
        process.helper.sendGame(peer(2), game(true), 0, 0);
        process.storage.drain();
        List<Long> taskIds = new ArrayList<>(disk.rows.keySet());
        check(taskIds.size() == 3 && server.accepted.size() == 3, "Multiple sends collided");
        process = new Process(disk, server, 1);
        process.storage.replayAll();
        check(server.accepted.size() == 3 && disk.allocations == 3 && process.randomCalls == 0,
                "Multiple-task replay changed identities");
        process.transport.complete(1); // Complete out of order and remove only the middle task.
        check(disk.rows.size() == 3, "Removal did not wait for storage queue");
        check(process.storage.removalRequests.equals(List.of(taskIds.get(1))), "Wrong task scheduled for removal");
        process.storage.drain();
        check(disk.rows.size() == 2 && !disk.rows.containsKey(taskIds.get(1)), "Wrong task removed");
        process = new Process(disk, server, 2);
        process.storage.replayAll();
        check(process.transport.callbacks.size() == 2 && server.accepted.size() == 3,
                "Remaining tasks were lost or duplicated");
        process.transport.complete(1);
        process.transport.complete(0);
        process.storage.drain();
        check(disk.rows.isEmpty() && disk.allocations == 3, "Multiple-task cleanup leaked or allocated a task");
        int attempts = server.attempts.size();
        new Process(disk, server, 3).storage.replayAll();
        check(server.attempts.size() == attempts, "Removed tasks reappeared");
        System.out.println("PASS independent tasks / out-of-order callbacks / task-ID removal");
    }

    private static void queuedInsertLimit() {
        Disk disk = new Disk();
        Server server = new Server();
        Process process = new Process(disk, server, 0);
        process.helper.sendGame(peer(0), game(true), 0, 0);
        check(server.accepted.size() == 1 && disk.rows.isEmpty() && process.storage.queue.size() == 1,
                "Fixture incorrectly treats allocated task ID as persistence acknowledgment");
        Process restarted = new Process(disk, server, 1);
        restarted.storage.replayAll();
        check(server.attempts.size() == 1 && restarted.transport.callbacks.isEmpty(),
                "Uninserted task magically survived restart");
        System.out.println("PASS fixture boundary: queued insertion is outside persisted-task replay guarantee");
    }

    private static void nullInputs() {
        Disk disk = new Disk();
        Server server = new Server();
        Process process = new Process(disk, server, 0);
        process.helper.sendGame(null, game(true), 0, 0);
        process.helper.sendGame(peer(0), null, 0, 0);
        check(server.attempts.isEmpty() && disk.allocations == 0 && process.randomCalls == 0,
                "Null game/peer created work");
        System.out.println("PASS null peer/game guard");
    }

    public static void main(String[] args) {
        for (int peerKind = 0; peerKind < 3; peerKind++) {
            for (boolean shortName : new boolean[] {false, true}) {
                restartCase(peerKind, shortName, SUPPLIED_ID);
                restartCase(peerKind, shortName, 0);
            }
        }
        multipleTasks();
        queuedInsertLimit();
        nullInputs();
        System.out.println("SS-06: 15 deterministic production send/serialization/replay scenarios passed.");
    }
}
