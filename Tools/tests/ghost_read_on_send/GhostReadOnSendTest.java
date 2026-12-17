import java.util.*;
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig;
import me.s0nd3r.rustgram.features.RustControlCenterConfig;

/** Offline boundary adapters. No duplicated production ghost/read policy. */
public final class GhostReadOnSendTest {
    static final long PRIVATE = 41, GROUP = -42, CHANNEL = -43, SECRET = 1L << 32;
    static final int UPDATE_MASK_READ_DIALOG_MESSAGE = 256;
    final int currentAccount;
    final Queue storageQueue = new Queue(), uiQueue = new Queue(), stageQueue = new Queue();
    final List<String> events = new ArrayList<>();
    final List<TLObject> requests = new ArrayList<>();
    final LongSparseArray<TLRPC.Dialog> dialogs_dict = new LongSparseArray<>();
    final LongSparseArray<ArrayList<MessageObject>> dialogMessage = new LongSparseArray<>();
    final Map<Integer, MessageObject> dialogMessagesByIds = new HashMap<>();
    final LongSparseArray<TLRPC.ChatFull> fullChats = new LongSparseArray<>();
    final LongSparseArray<Integer> dialogs_read_inbox_max = new LongSparseArray<>();
    final LongSparseArray<ReadTask> readTasksMap = new LongSparseArray<>();
    final Map<String, ReadTask> threadsReadTasksMap = new HashMap<>();
    final ArrayList<ReadTask> readTasks = new ArrayList<>(), repliesReadTasks = new ArrayList<>();
    final Map<Long, List<TLRPC.Message>> inbox = new HashMap<>();
    final Map<Long, String> drafts = new HashMap<>();
    final Set<Long> mono = new HashSet<>();
    final Storage storage = new Storage();
    final Notifications notifications = new Notifications();
    final Transport transport = new Transport();
    final Center center = new Center();
    int unreadUnmutedDialogs = 2;

    GhostReadOnSendTest(int account) { currentAccount = account; }

    /* @PRODUCTION_READ_BOUNDARY@ */

    static void require(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }
    static class Queue {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        void postRunnable(Runnable action) { jobs.addLast(action); }
        void drain() { while (!jobs.isEmpty()) jobs.removeFirst().run(); }
    }
    static class SystemClock {
        static long now;
        static long elapsedRealtime() { return now; }
    }
    static class LongSparseArray<T> {
        private final Map<Long, T> entries = new TreeMap<>();
        T get(long key) { return entries.get(key); }
        void put(long key, T value) { entries.put(key, value); }
        void remove(long key) { entries.remove(key); }
        int size() { return entries.size(); }
        long keyAt(int index) { return new ArrayList<>(entries.keySet()).get(index); }
        T valueAt(int index) { return new ArrayList<>(entries.values()).get(index); }
    }
    static class LongSparseIntArray extends LongSparseArray<Integer> {
        LongSparseIntArray(int ignored) {}
    }
    static class TLObject {}
    interface Callback { void run(TLObject response, Object error); }
    static class TLRPC {
        static class Message {
            int id, local_id, send_state, date, flags, quick_reply_shortcut_id;
            long dialog_id, random_id, grouped_id;
            boolean out, unread = true, from_scheduled;
            Peer peer_id = new Peer();
            MessageAction action;
            Object media, reply_to;
        }
        static class TL_message extends Message {}
        static class TL_messageService extends Message {}
        static class MessageAction { DecryptedMessageAction encryptedAction; }
        static class TL_messageEncryptedAction extends MessageAction {}
        static class DecryptedMessageAction {}
        static class TL_decryptedMessageActionNoop extends DecryptedMessageAction {}
        static class TL_decryptedMessageActionScreenshotMessages extends DecryptedMessageAction {}
        static class TL_decryptedMessageActionSetMessageTTL extends DecryptedMessageAction {}
        static class TL_messageMediaPhoto {}
        static class TL_messageReplyHeader { int reply_to_msg_id; }
        static class Dialog { long id; int top_message, unread_count, last_message_date; boolean unread_mark; }
        static class Peer { long user_id, chat_id, channel_id; }
        static class InputPeer extends TLObject { long dialogId; }
        static class TL_inputPeerChannel extends InputPeer {}
        static class InputChannel { long dialogId; }
        static class Chat {}
        static class ChatFull { int slowmode_seconds, slowmode_next_send_date, flags; }
        static class EncryptedChat { int id = 1, ttl; long access_hash = 17; byte[] auth_key = {1, 2}; }
        static class TL_encryptedChat extends EncryptedChat {}
        static class TL_inputEncryptedChat { int chat_id; long access_hash; }
        static class TL_messages_readHistory extends TLObject { InputPeer peer; int max_id; }
        static class TL_channels_readHistory extends TLObject { InputChannel channel; int max_id; }
        static class TL_messages_readDiscussion extends TLObject { InputPeer peer; int msg_id, read_max_id; }
        static class TL_messages_readSavedHistory extends TLObject { InputPeer parent_peer, peer; int max_id; }
        static class TL_messages_readEncryptedHistory extends TLObject { TL_inputEncryptedChat peer; int max_date; }
        static class TL_messages_affectedMessages extends TLObject { int pts, pts_count; }
    }
    static class MessageObject {
        static final int MESSAGE_SEND_STATE_SENT = 0, MESSAGE_SEND_STATE_SENDING = 1, MESSAGE_SEND_STATE_SEND_ERROR = 2;
        TLRPC.Message messageOwner;
        MessageObject(TLRPC.Message message) { messageOwner = message; }
        int getId() { return messageOwner.id; }
        long getDialogId() { return messageOwner.dialog_id; }
        static long getDialogId(TLRPC.Message message) { return message.dialog_id; }
        static boolean isEphemeralMessageId(int id) { return false; }
        static boolean isOut(TLRPC.Message message) { return message.out; }
        static boolean isService(TLRPC.Message message) { return message instanceof TLRPC.TL_messageService; }
    }
    static class DialogObject {
        static boolean isEncryptedDialog(long did) { return did == SECRET; }
        static int getEncryptedChatId(long did) { return (int) (did >> 32); }
        static boolean isChatDialog(long did) { return did < 0; }
    }
    static class ChatObject { static boolean hasAdminRights(TLRPC.Chat chat) { return false; } }
    static class SecretChatHelper {
        /* @PRODUCTION_SECRET_VISIBILITY@ */
    }
    static class UserConfig {
        static int selectedAccount = 1;
        final int account;
        UserConfig(int account) { this.account = account; }
        long getClientUserId() { return 1000 + account; }
    }
    static class NotificationCenter {
        static final int messageReceivedByServer = 1, dialogsNeedReload = 2, updateInterfaces = 3;
        static final int messageReceivedByAck = 4, messageSendError = 5;
    }
    Storage getMessagesStorage() { return storage; }
    Notifications getNotificationsController() { return notifications; }
    Transport getConnectionsManager() { return transport; }
    Center getNotificationCenter() { return center; }
    GhostReadOnSendTest getMessagesController() { return this; }
    UserConfig getUserConfig() { return new UserConfig(currentAccount); }
    TLRPC.Chat getChat(long id) { return null; }
    TLRPC.EncryptedChat getEncryptedChat(int id) { return new TLRPC.TL_encryptedChat(); }
    TLRPC.InputPeer getInputPeer(long did) {
        TLRPC.InputPeer peer = did == CHANNEL ? new TLRPC.TL_inputPeerChannel() : new TLRPC.InputPeer();
        peer.dialogId = did;
        return peer;
    }
    TLRPC.InputChannel getInputChannel(long id) {
        TLRPC.InputChannel channel = new TLRPC.InputChannel(); channel.dialogId = -id; return channel;
    }
    boolean isMonoForum(long did) { return mono.contains(did); }
    boolean isDialogMuted(long did, long thread) { return false; }
    boolean dialogsListsHideRead() { return false; }
    void sortDialogs(Object ignored) {}
    void processNewDifferenceParams(int ignored, int pts, int ignored2, int count) {}
    void postStorageStageTask(Runnable action) { stageQueue.postRunnable(action); }
    void runOnStorageUiThread(Runnable action) { uiQueue.postRunnable(action); }
    int sendStorageRequest(TLObject request, Callback callback) { return transport.sendRequest(request, callback); }
    final class Center {
        void postNotificationName(int id, Object... args) { events.add("notification:" + id); }
    }
    final class Storage {
        int pendingReads;
        Queue getStorageQueue() { return storageQueue; }
        void processPendingRead(long did, int positive, int negative, int scheduledCount) {
            pendingReads++;
            events.add("pending:" + did);
            storageQueue.postRunnable(() -> {
                for (TLRPC.Message message : inbox.getOrDefault(did, List.of())) {
                    // Independent history oracle: apply the boundary supplied to storage.
                    if (DialogObject.isEncryptedDialog(did) ? message.id >= negative : message.id <= positive) {
                        message.unread = false;
                    }
                }
            });
        }
        void setDialogUnread(long did, boolean unread) { events.add("unread-mark:" + did); }
        void createTaskForSecretChat(int chat, int date, int serverTime, int ignored, Object ids) {
            events.add("ttl:" + chat);
        }
        void updateChatInfo(TLRPC.ChatFull chat, boolean ignored) {}
    }
    final class Notifications {
        boolean showBadgeMessages = true;
        int reads;
        void processReadMessages(Object ids, long did, int date, int max, boolean popup) {
            reads++; events.add("notifications-read:" + did);
        }
        void processDialogsUpdateRead(LongSparseIntArray counts) { events.add("notifications-count"); }
    }
    final class Transport {
        int getCurrentTime() { return 200; }
        int sendRequest(TLObject request, Callback callback) {
            requests.add(request); events.add("rpc"); return requests.size();
        }
    }

    void drain() {
        for (int n = 0; n < 20; n++) {
            storageQueue.drain(); uiQueue.drain(); stageQueue.drain();
            if (storageQueue.jobs.isEmpty() && uiQueue.jobs.isEmpty() && stageQueue.jobs.isEmpty()) return;
        }
        throw new AssertionError("Queue drain did not converge");
    }
    void seed(long did) {
        TLRPC.Dialog dialog = new TLRPC.Dialog();
        dialog.id = did; dialog.unread_count = 2; dialog.unread_mark = true;
        dialog.top_message = did == SECRET ? -12 : 12; dialog.last_message_date = 102;
        dialogs_dict.put(did, dialog);
        addIncoming(did, did == SECRET ? -11 : 11, 101, false);
        addIncoming(did, did == SECRET ? -12 : 12, 102, false);
        drafts.put(did, "retain synthetic draft");
    }
    void addIncoming(long did, int id, int date, boolean increment) {
        TLRPC.Message message = new TLRPC.TL_message();
        message.id = id; message.date = date; message.dialog_id = did;
        inbox.computeIfAbsent(did, key -> new ArrayList<>()).add(message);
        ArrayList<MessageObject> messages = dialogMessage.get(did);
        if (messages == null) {
            messages = new ArrayList<>();
            dialogMessage.put(did, messages);
        }
        messages.add(new MessageObject(message));
        if (increment) {
            TLRPC.Dialog dialog = dialogs_dict.get(did);
            dialog.top_message = id; dialog.last_message_date = date; dialog.unread_count++;
        }
    }
    TLRPC.Message outgoing(long did, int id) {
        TLRPC.Message message = new TLRPC.TL_message();
        message.id = id; message.local_id = -30; message.dialog_id = did;
        message.random_id = 123456789; message.out = true; message.date = 105;
        if (did == CHANNEL) message.peer_id.channel_id = -did;
        else if (did == GROUP) message.peer_id.chat_id = -did;
        else message.peer_id.user_id = did;
        return message;
    }
    void accepted(long did, TLRPC.Message message, boolean scheduled) {
        events.add("accepted");
        didReceivedNotification(NotificationCenter.messageReceivedByServer, currentAccount,
                -30, message == null ? 15 : message.id, message, did, 0L, 0, scheduled);
    }
    void expectUntouched(long did) {
        require(dialogs_dict.get(did).unread_count == 2, "Unread changed without a successful outgoing message");
        require(dialogs_dict.get(did).unread_mark, "Manual unread marker changed");
        require(inbox.get(did).stream().allMatch(m -> m.unread), "Incoming ledger changed");
        require(storage.pendingReads == 0 && notifications.reads == 0 && requests.isEmpty(),
                "Read side effect without permission");
    }
    void expectRead(long did) {
        require(!requests.isEmpty(), "Successful outgoing message must promptly issue a normal Telegram read RPC");
        require(inbox.get(did).stream().noneMatch(m -> m.unread), "Known incoming messages remain unread in storage");
        require(dialogs_dict.get(did).unread_count == 0, "Local dialog unread was not reconciled");
        require(!dialogs_dict.get(did).unread_mark, "Manual unread mark not reconciled");
        require(notifications.reads > 0 && storage.pendingReads > 0, "Storage/notifications bypassed");
        for (TLObject request : requests) {
            if (did == SECRET) {
                require(request instanceof TLRPC.TL_messages_readEncryptedHistory, "Secret chat used cleartext history RPC");
                TLRPC.TL_messages_readEncryptedHistory read = (TLRPC.TL_messages_readEncryptedHistory) request;
                require(read.peer.chat_id == 1 && read.max_date >= 102 && read.max_date <= 105,
                        "Secret read exceeded the accepted snapshot or wrong peer");
            } else if (did == CHANNEL) {
                require(request instanceof TLRPC.TL_channels_readHistory, "Channel used wrong history RPC");
                TLRPC.TL_channels_readHistory read = (TLRPC.TL_channels_readHistory) request;
                require(read.channel.dialogId == did && read.max_id >= 12 && read.max_id <= 15,
                        "Channel read exceeded the accepted snapshot or wrong peer");
            } else {
                require(request instanceof TLRPC.TL_messages_readHistory, "Private/group used wrong history RPC");
                TLRPC.TL_messages_readHistory read = (TLRPC.TL_messages_readHistory) request;
                require(read.peer.dialogId == did && read.max_id >= 12 && read.max_id <= 15,
                        "Read exceeded the accepted snapshot or wrong peer");
            }
        }
        require(events.indexOf("pending:" + did) < events.indexOf("rpc"), "RPC preceded local pending-read admission");
        if (events.contains("accepted")) {
            require(events.indexOf("accepted") < events.indexOf("pending:" + did),
                    "Read preceded final server acceptance");
        }
    }

    static void run(String scenario) {
        GhostReadOnSendTest test = new GhostReadOnSendTest(0);
        long did = scenario.endsWith("group") ? GROUP : scenario.endsWith("channel") ? CHANNEL
                : scenario.endsWith("secret") || scenario.equals("send-service") ? SECRET : PRIVATE;
        test.seed(did);
        test.seed(99);
        // The other account exists before the callback; its dialog has the same ID.
        GhostReadOnSendTest other = new GhostReadOnSendTest(1); other.seed(did);
        other.dialogs_read_inbox_max.put(did, 3);
        TLRPC.Message pending = test.outgoing(99, -80);
        pending.send_state = MessageObject.MESSAGE_SEND_STATE_SENDING;
        test.dialogMessage.get(99L).add(new MessageObject(pending));
        boolean ghost = !scenario.startsWith("normal-") && !scenario.equals("vanilla");
        CherrygramPrivacyConfig.INSTANCE.dontRead = ghost;
        if (scenario.equals("passive-override") || scenario.equals("send-override")) {
            CherrygramPrivacyConfig.INSTANCE.dontRead = false;
            RustControlCenterConfig.hidden.add(did);
        }
        if (scenario.equals("vanilla") || scenario.equals("send-vanilla")) {
            CherrygramPrivacyConfig.INSTANCE.dontRead = true;
            RustControlCenterConfig.vanilla = true;
        }
        boolean setting = CherrygramPrivacyConfig.INSTANCE.dontRead;
        Set<Long> overrides = new HashSet<>(RustControlCenterConfig.hidden);
        boolean vanilla = RustControlCenterConfig.vanilla;
        if (scenario.startsWith("passive-") || scenario.equals("vanilla")) {
            test.markDialogAsRead(did, 12, -12, 102, false, 0, 0,
                    scenario.equals("passive-now"), 0);
            test.drain();
            if (scenario.equals("vanilla")) {
                SystemClock.now = 6000; test.checkReadTasks(); test.expectRead(did);
            } else test.expectUntouched(did);
        } else if (scenario.startsWith("normal-")) {
            long thread = scenario.equals("normal-thread") || scenario.equals("normal-mono") ? 7 : 0;
            if (scenario.equals("normal-mono")) test.mono.add(did);
            boolean delayed = scenario.equals("normal-delayed");
            test.markDialogAsRead(did, 12, -12, 102, false, thread, 0, !delayed, 0);
            test.drain();
            if (delayed) {
                require(test.requests.isEmpty(), "Normal passive read lost batching");
                SystemClock.now = 6000; test.checkReadTasks();
            }
            if (thread == 0) test.expectRead(did);
            else {
                require(test.requests.size() == 1, "Thread read request missing");
                TLObject request = test.requests.get(0);
                if (scenario.equals("normal-thread")) {
                    require(request instanceof TLRPC.TL_messages_readDiscussion, "Discussion RPC changed");
                    TLRPC.TL_messages_readDiscussion read = (TLRPC.TL_messages_readDiscussion) request;
                    require(read.peer.dialogId == did && read.msg_id == 7 && read.read_max_id == 12, "Discussion scope changed");
                } else {
                    require(request instanceof TLRPC.TL_messages_readSavedHistory, "Mono forum RPC changed");
                    TLRPC.TL_messages_readSavedHistory read = (TLRPC.TL_messages_readSavedHistory) request;
                    require(read.parent_peer.dialogId == did && read.peer.dialogId == 7 && read.max_id == 12, "Mono forum scope changed");
                }
            }
        } else {
            TLRPC.Message sent = test.outgoing(did, did == SECRET ? -15 : 15);
            if (scenario.equals("send-media")) sent.media = new TLRPC.TL_messageMediaPhoto();
            if (scenario.equals("send-notification-reply")) {
                TLRPC.TL_messageReplyHeader reply = new TLRPC.TL_messageReplyHeader();
                reply.reply_to_msg_id = 12; sent.reply_to = reply;
            }
            if (scenario.equals("send-service")) {
                sent = new TLRPC.TL_messageService(); sent.id = -15; sent.out = true;
                sent.dialog_id = did; sent.action = new TLRPC.TL_messageEncryptedAction();
                sent.action.encryptedAction = new TLRPC.TL_decryptedMessageActionNoop();
            }
            if (scenario.equals("send-incoming")) sent.out = false;
            if (scenario.equals("send-tracked")) {
                TLRPC.Message tracked = test.outgoing(did, -30);
                tracked.send_state = MessageObject.MESSAGE_SEND_STATE_SENDING;
                MessageObject object = new MessageObject(tracked);
                test.dialogMessage.get(did).add(object);
                test.dialogMessagesByIds.put(-30, object);
            }
            if (scenario.equals("send-retry")) {
                test.didReceivedNotification(NotificationCenter.messageSendError, test.currentAccount, -30);
                test.drain(); test.expectUntouched(did);
            }
            if (scenario.equals("send-known-incoming")) test.addIncoming(did, 14, 104, true);
            if (scenario.equals("send-failed") || scenario.equals("send-ack")) {
                test.didReceivedNotification(scenario.equals("send-failed")
                        ? NotificationCenter.messageSendError : NotificationCenter.messageReceivedByAck,
                        test.currentAccount, -30);
            } else test.accepted(did, scenario.equals("send-untracked") || scenario.equals("send-tracked") ? null : sent,
                    scenario.equals("send-scheduled"));
            if (scenario.equals("send-race")) test.addIncoming(did, 16, 106, true);
            test.drain();
            Set<String> rejected = Set.of("send-failed", "send-ack", "send-scheduled", "send-incoming", "send-service", "send-untracked", "send-vanilla");
            if (rejected.contains(scenario)) test.expectUntouched(did);
            else if (scenario.equals("send-race")) {
                List<TLRPC.Message> messages = test.inbox.get(did);
                require(!messages.get(0).unread && !messages.get(1).unread && messages.get(2).unread,
                        "Incoming after send acceptance was consumed by a queued read");
                require(test.dialogs_dict.get(did).unread_count == 1, "Queued local read cleared a newer incoming unread");
                require(!test.requests.isEmpty(), "Snapshot read RPC missing");
                for (TLObject request : test.requests) {
                    require(request instanceof TLRPC.TL_messages_readHistory
                            && ((TLRPC.TL_messages_readHistory) request).peer.dialogId == did
                            && ((TLRPC.TL_messages_readHistory) request).max_id <= 15,
                            "Queued RPC exceeded the accepted dialog snapshot");
                }
            } else {
                test.expectRead(did);
                if (scenario.equals("send-duplicate")) {
                    test.addIncoming(did, 16, 106, true);
                    int requests = test.requests.size();
                    test.accepted(did, sent, false); test.drain();
                    require(test.inbox.get(did).get(2).unread && test.dialogs_dict.get(did).unread_count == 1,
                            "Duplicate confirmation read a later incoming message");
                    require(test.requests.size() == requests, "Duplicate confirmation issued another read RPC");
                }
            }
        }
        require(test.dialogs_dict.get(99L).unread_count == 2 && test.inbox.get(99L).stream().allMatch(m -> m.unread),
                "Unrelated dialog was read");
        require(pending.send_state == MessageObject.MESSAGE_SEND_STATE_SENDING && pending.id == -80,
                "Unrelated pending send changed");
        require(test.drafts.get(did).equals("retain synthetic draft") && test.drafts.get(99L).equals("retain synthetic draft"),
                "Draft changed");
        require(CherrygramPrivacyConfig.INSTANCE.dontRead == setting && CherrygramPrivacyConfig.INSTANCE.dontType
                && CherrygramPrivacyConfig.INSTANCE.dontOnline, "Privacy preferences were changed");
        require(RustControlCenterConfig.hidden.equals(overrides) && RustControlCenterConfig.vanilla == vanilla,
                "Chat overrides or vanilla preference changed");
        other.drain(); other.expectUntouched(did);
        require(other.dialogs_read_inbox_max.get(did) == 3, "Other account read boundary changed");
        System.out.println("PASS " + scenario);
    }
    public static void main(String[] args) { run(args[0]); }
}
