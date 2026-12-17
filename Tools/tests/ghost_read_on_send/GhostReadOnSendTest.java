import java.util.*;
import me.vkryl.core.BitwiseUtils;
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
    final Set<Long> mono = new HashSet<>(), forumIDs = new HashSet<>();
    final Storage storage = new Storage();
    final Notifications notifications = new Notifications();
    final Transport transport = new Transport();
    final Center center = new Center();
    final Topics topicsController = new Topics();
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
    static class AndroidUtilities {
        static Queue ui;
        static void runOnUIThread(Runnable action) { ui.postRunnable(action); }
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
    static class LongSparseIntArray {
        private final TreeMap<Long, Integer> entries = new TreeMap<>();
        LongSparseIntArray() {}
        LongSparseIntArray(int ignored) {}
        int get(long key) { return entries.getOrDefault(key, 0); }
        void put(long key, int value) { entries.put(key, value); }
        int size() { return entries.size(); }
        long keyAt(int index) { return new ArrayList<>(entries.keySet()).get(index); }
        int valueAt(int index) { return new ArrayList<>(entries.values()).get(index); }
    }
    static class TLObject {}
    interface Callback { void run(TLObject response, Object error); }
    static class TLRPC {
        static class Message {
            int id, local_id, send_state, date, flags, quick_reply_shortcut_id;
            long dialog_id, random_id, grouped_id, ephemeralReceiverBotId;
            String quick_reply_shortcut;
            boolean out, unread = true, from_scheduled;
            Peer peer_id = new Peer();
            Peer saved_peer_id, from_id = new Peer();
            MessageFwdHeader fwd_from;
            MessageAction action;
            Object media;
            TL_messageReplyHeader reply_to;
        }
        static class TL_message extends Message {}
        static class TL_messageService extends Message {}
        static class MessageAction { DecryptedMessageAction encryptedAction; }
        static class TL_messageEncryptedAction extends MessageAction {}
        static class TL_messageActionTopicCreate extends MessageAction {}
        static class TL_messageActionPinMessage extends MessageAction {}
        static class MessageFwdHeader { Peer saved_from_peer, from_id; }
        static class DecryptedMessageAction {}
        static class TL_decryptedMessageActionNoop extends DecryptedMessageAction {}
        static class TL_decryptedMessageActionScreenshotMessages extends DecryptedMessageAction {}
        static class TL_decryptedMessageActionSetMessageTTL extends DecryptedMessageAction {}
        static class TL_messageMediaPhoto {}
        static class TL_messageReplyHeader { int reply_to_msg_id, reply_to_top_id; boolean forum_topic; }
        static class TL_forumTopic {
            int id, top_message, read_inbox_max_id, unread_count, unread_mentions_count;
            Message topMessage;
            Peer from_id;
        }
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
        /* @PRODUCTION_EPHEMERAL_CLASSIFICATION@ */
        /* @PRODUCTION_TOPIC_ID@ */
        static boolean isOut(TLRPC.Message message) { return message.out; }
        static boolean isService(TLRPC.Message message) { return message instanceof TLRPC.TL_messageService; }
    }
    static class DialogObject {
        static boolean isEncryptedDialog(long did) { return did == SECRET; }
        static int getEncryptedChatId(long did) { return (int) (did >> 32); }
        static boolean isChatDialog(long did) { return did < 0; }
        /* @PRODUCTION_PEER_DIALOG_ID@ */
    }
    static class MessagesStorage { /* @PRODUCTION_FORUM_TYPES@ */ }
    static class UserObject { /* @PRODUCTION_ANONYMOUS_ID@ */ }
    static class ChatObject { static boolean hasAdminRights(TLRPC.Chat chat) { return false; } }
    static class SecretChatHelper {
        /* @PRODUCTION_SECRET_VISIBILITY@ */
    }
    static class UserConfig {
        static int selectedAccount = 1;
        final int account;
        UserConfig(int account) { this.account = account; }
        static UserConfig getInstance(int account) { return new UserConfig(account); }
        long getClientUserId() { return 1000 + account; }
    }
    static class NotificationCenter {
        static final int messageReceivedByServer = 1, dialogsNeedReload = 2, updateInterfaces = 3;
        static final int messageReceivedByAck = 4, messageSendError = 5, messagesRead = 6;
        static final int threadMessagesRead = 7, monoForumMessagesRead = 8;
    }
    Storage getMessagesStorage() { return storage; }
    Notifications getNotificationsController() { return notifications; }
    Transport getConnectionsManager() { return transport; }
    Center getNotificationCenter() { return center; }
    Topics getTopicsController() { return topicsController; }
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
    boolean isForum(long did) { return forumIDs.contains(did); }
    boolean isDialogMuted(long did, long thread) { return false; }
    boolean dialogsListsHideRead() { return false; }
    void sortDialogs(Object ignored) {}
    void processNewDifferenceParams(int ignored, int pts, int ignored2, int count) {}
    void postStorageStageTask(Runnable action) { stageQueue.postRunnable(action); }
    void runOnStorageUiThread(Runnable action) { uiQueue.postRunnable(action); }
    int sendStorageRequest(TLObject request, Callback callback) { return transport.sendRequest(request, callback); }
    record CenterEvent(int id, Object[] args) {}
    record TopicLookup(long dialogId, int maxId) {}
    record PendingRead(long dialogId, int positive, int negative, int scheduled, boolean readOnSend) {}
    final class Center {
        final List<CenterEvent> posted = new ArrayList<>();
        void postNotificationName(int id, Object... args) {
            posted.add(new CenterEvent(id, args.clone()));
            events.add("notification:" + id);
        }
    }
    final class Topics {
        final Map<Long, ArrayList<TLRPC.TL_forumTopic>> cached = new HashMap<>();
        final Map<String, TLRPC.TL_forumTopic> byKey = new HashMap<>();
        ArrayList<TLRPC.TL_forumTopic> getTopics(long chatId) { return cached.get(chatId); }
        TLRPC.TL_forumTopic findTopic(long chatId, long topicId) { return byKey.get(chatId + ":" + topicId); }
        void sortTopics(long chatId) { events.add("topic-count-update:" + chatId); }
        /* @PRODUCTION_TOPIC_COUNTER_UPDATE@ */
    }
    final class Storage {
        int pendingReads;
        int topicLoads, counterResets;
        final ArrayList<TLRPC.TL_forumTopic> topics = new ArrayList<>();
        final List<String> topicReads = new ArrayList<>();
        final List<TopicLookup> topicLookups = new ArrayList<>();
        final LongSparseIntArray topicLookupResult = new LongSparseIntArray();
        final List<PendingRead> pendingReadCalls = new ArrayList<>();
        void loadTopics(long did, java.util.function.Consumer<ArrayList<TLRPC.TL_forumTopic>> callback) {
            topicLoads++;
            storageQueue.postRunnable(() -> {
                events.add("topics-loaded");
                callback.accept(topics);
            });
        }
        void loadTopics(long did, int maxId, java.util.function.Consumer<LongSparseIntArray> callback) {
            topicLookups.add(new TopicLookup(did, maxId));
            storageQueue.postRunnable(() -> {
                LongSparseIntArray response = new LongSparseIntArray();
                for (int i = 0; i < topicLookupResult.size(); i++) {
                    response.put(topicLookupResult.keyAt(i), topicLookupResult.valueAt(i));
                }
                events.add("stored-topics-delivered");
                callback.accept(response);
            });
        }
        void updateRepliesMaxReadId(long chat, long topic, int max, int ignored, boolean read) {
            require(read, "Topic storage update did not request read reconciliation");
            topicReads.add(chat + ":" + topic + ":" + max);
            events.add("topic-read");
        }
        void resetAllUnreadCounters(boolean muted) {
            counterResets++; events.add("counter-reset");
        }
        Queue getStorageQueue() { return storageQueue; }
        void processPendingRead(long did, int positive, int negative, int scheduledCount) {
            processPendingRead(did, positive, negative, scheduledCount, false);
        }
        void processPendingRead(long did, int positive, int negative, int scheduledCount, boolean readOnSend) {
            pendingReadCalls.add(new PendingRead(did, positive, negative, scheduledCount, readOnSend));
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

    void expectTopicReads(long did, boolean direct, Map<Long, Integer> expected) {
        Map<Long, Integer> actual = new TreeMap<>();
        for (TLObject request : requests) {
            long key;
            int max;
            if (direct) {
                require(request instanceof TLRPC.TL_messages_readSavedHistory, "Mono send used a dialog-wide or discussion RPC");
                TLRPC.TL_messages_readSavedHistory read = (TLRPC.TL_messages_readSavedHistory) request;
                require(read.parent_peer.dialogId == did, "Mono read used another parent dialog");
                key = read.peer.dialogId; max = read.max_id;
            } else {
                require(request instanceof TLRPC.TL_messages_readDiscussion, "Forum send used a dialog-wide or saved-history RPC");
                TLRPC.TL_messages_readDiscussion read = (TLRPC.TL_messages_readDiscussion) request;
                require(read.peer.dialogId == did, "Forum read used another dialog");
                key = read.msg_id; max = read.read_max_id;
            }
            require(actual.put(key, max) == null, "Repeated read RPC for the same topic");
        }
        require(actual.equals(expected), "Topic RPC keys/boundaries differ: " + actual + " expected " + expected);
        Map<Long, Integer> notified = new TreeMap<>();
        for (CenterEvent event : center.posted) {
            if (event.id != NotificationCenter.threadMessagesRead && event.id != NotificationCenter.monoForumMessagesRead) continue;
            require(event.id == (direct ? NotificationCenter.monoForumMessagesRead : NotificationCenter.threadMessagesRead),
                    "Read notification used the wrong forum family");
            require(event.args.length == 4 && event.args[0].equals(did) && event.args[3].equals(0),
                    "Topic read notification payload changed");
            require(direct ? event.args[1] instanceof Long : event.args[1] instanceof Integer,
                    "Topic notification narrowed a mono peer key or widened a discussion ID");
            long key = ((Number) event.args[1]).longValue();
            require(notified.put(key, (Integer) event.args[2]) == null, "Duplicate topic notification");
        }
        require(notified.equals(expected), "Topic read notifications differ from accepted boundaries");
    }

    void forumSend(String scenario, long did, boolean direct, boolean copiedAlbumMessage) {
        AndroidUtilities.ui = uiQueue;
        final long first = direct ? 5_000_000_123L : 7;
        final long second = direct ? -5_000_000_124L : 8;
        final long storedOnly = direct ? -5_000_000_125L : 9;
        boolean loaded = !scenario.endsWith("-unloaded");
        TLRPC.TL_forumTopic firstTopic = new TLRPC.TL_forumTopic();
        firstTopic.id = 7; firstTopic.top_message = 18;
        firstTopic.unread_count = 2; firstTopic.unread_mentions_count = 1;
        firstTopic.from_id = new TLRPC.Peer(); firstTopic.from_id.user_id = 5_000_000_123L;
        TLRPC.TL_forumTopic secondTopic = new TLRPC.TL_forumTopic();
        secondTopic.id = 8; secondTopic.top_message = 12;
        secondTopic.unread_count = 1; secondTopic.unread_mentions_count = 1;
        secondTopic.from_id = new TLRPC.Peer(); secondTopic.from_id.channel_id = 5_000_000_124L;
        if (loaded) {
            topicsController.cached.put(-did, new ArrayList<>(List.of(firstTopic, secondTopic)));
            topicsController.byKey.put((-did) + ":" + first, firstTopic);
            topicsController.byKey.put((-did) + ":" + second, secondTopic);
        }
        TLRPC.Message sent = outgoing(did, -30);
        sent.send_state = MessageObject.MESSAGE_SEND_STATE_SENDING;
        sent.grouped_id = scenario.endsWith("-album") ? 7007 : 0;
        sent.saved_peer_id = firstTopic.from_id;
        TLRPC.TL_messageReplyHeader reply = new TLRPC.TL_messageReplyHeader();
        reply.forum_topic = true; reply.reply_to_top_id = 7;
        sent.reply_to = reply;
        MessageObject tracked = new MessageObject(sent);
        dialogMessage.get(did).add(tracked); dialogMessagesByIds.put(-30, tracked);

        if (scenario.endsWith("-scheduled") || scenario.endsWith("-ack")) {
            if (scenario.endsWith("-ack")) {
                didReceivedNotification(NotificationCenter.messageReceivedByAck, currentAccount, -30);
            } else accepted(did, sent, true);
            drain(); expectUntouched(did);
            require(storage.topicLookups.isEmpty() && storage.counterResets == 0 && center.posted.isEmpty(),
                    "Rejected forum send admitted topic reads");
            require(firstTopic.unread_count == 2 && secondTopic.unread_count == 1
                    && firstTopic.read_inbox_max_id == 0 && secondTopic.read_inbox_max_id == 0,
                    "Rejected send changed loaded topic state");
            return;
        }
        // Storage contains older incoming IDs absent from dialogMessage. Loaded topic
        // top 18 must supplement stale dialog top 12; unloaded mode knows 18 via dialog.
        for (int id : new int[]{14, 18}) {
            TLRPC.Message incoming = new TLRPC.TL_message();
            incoming.id = id; incoming.dialog_id = did; incoming.date = 100 + id;
            inbox.get(did).add(incoming); dialogs_dict.get(did).unread_count++;
        }
        firstTopic.topMessage = inbox.get(did).get(3);
        secondTopic.topMessage = inbox.get(did).get(1);
        if (!loaded) dialogs_dict.get(did).top_message = 18;
        // Independent collaborator response, not a reimplementation of the storage SQL.
        storage.topicLookupResult.put(first, 18);
        storage.topicLookupResult.put(second, 12);
        storage.topicLookupResult.put(storedOnly, 14);
        events.add("accepted");
        didReceivedNotification(NotificationCenter.messageReceivedByServer, currentAccount,
                -30, 15, null, did, 0L, -1, false);
        require(sent.id == 15 && dialogMessagesByIds.get(15) == tracked, "Forum mapping did not resolve tracked send");
        require(dialogs_dict.get(did).unread_count == 0 && !dialogs_dict.get(did).unread_mark,
                "Accepted forum send did not reconcile the dialog on its acceptance turn");
        require(Objects.equals(dialogs_read_inbox_max.get(did), 18), "Known topic/dialog inbox maximum was ignored");
        require(storage.topicLookups.equals(List.of(new TopicLookup(did, 18))), "Storage lookup did not freeze the accepted dialog/boundary");
        require(storage.pendingReadCalls.equals(List.of(new PendingRead(did, 18, 0, 0, true))),
                "Forum send did not enter the bounded production storage overload");
        require(requests.isEmpty() && !storageQueue.jobs.isEmpty(), "Forum read bypassed its queue boundary");
        if (loaded) {
            require(firstTopic.unread_count == 0 && secondTopic.unread_count == 0
                    && firstTopic.unread_mentions_count == 0 && secondTopic.unread_mentions_count == 0
                    && firstTopic.read_inbox_max_id == 18 && secondTopic.read_inbox_max_id == 18
                    && !firstTopic.topMessage.unread && !secondTopic.topMessage.unread,
                    "Loaded topic counters were not reconciled synchronously");
        }
        boolean race = scenario.endsWith("-race");
        if (race) {
            addIncoming(did, 19, 119, true);
            firstTopic.top_message = 19; firstTopic.unread_count = 1; firstTopic.unread_mentions_count = 1;
            firstTopic.topMessage = inbox.get(did).get(4);
        }
        drain();
        Map<Long, Integer> expected = Map.of(first, 18, second, loaded ? 18 : 12, storedOnly, 14);
        expectTopicReads(did, direct, expected);
        require(inbox.get(did).subList(0, 4).stream().noneMatch(m -> m.unread), "Accepted known forum inbox stayed unread");
        require(dialogs_dict.get(did).unread_count == (race ? 1 : 0), "Delayed topic callback reset a newer dialog count");
        require(storage.counterResets == 0 && storage.pendingReads == 1, "Topic completion repeated a dialog read or bulk reset");
        require(events.indexOf("accepted") < events.indexOf("pending:" + did)
                && events.indexOf("pending:" + did) < events.indexOf("rpc"), "Forum read ordering changed");
        if (race) {
            require(inbox.get(did).get(4).unread && firstTopic.unread_count == 1
                    && firstTopic.unread_mentions_count == 1 && firstTopic.top_message == 19,
                    "Storage callback consumed incoming after acceptance or reset its loaded counters");
        }
        if (scenario.endsWith("-album")) {
            addIncoming(did, 19, 119, true);
            firstTopic.top_message = 19; firstTopic.unread_count = 1; firstTopic.unread_mentions_count = 1;
            firstTopic.topMessage = inbox.get(did).get(4);
            List<String> before = new ArrayList<>(events);
            TLRPC.Message album = sent;
            if (copiedAlbumMessage) {
                album = outgoing(did, 15); album.grouped_id = 7007;
                album.saved_peer_id = sent.saved_peer_id; album.reply_to = sent.reply_to;
            }
            didReceivedNotification(NotificationCenter.messageReceivedByServer, currentAccount,
                    -30, 15, album, did, 7007L, 0, false, true);
            drain(); expectTopicReads(did, direct, expected);
            require(events.equals(before) && storage.topicLookups.size() == 1 && storage.pendingReads == 1,
                    "Duplicate album confirmation repeated forum read effects");
            require(inbox.get(did).get(4).unread && dialogs_dict.get(did).unread_count == 1
                    && firstTopic.unread_count == 1 && firstTopic.unread_mentions_count == 1
                    && Objects.equals(dialogs_read_inbox_max.get(did), 18),
                    "Duplicate album confirmation read beyond the accepted forum snapshot");
        }
    }

    static void run(String scenario, boolean copiedAlbumMessage) {
        GhostReadOnSendTest test = new GhostReadOnSendTest(0);
        long did = scenario.endsWith("group") ? GROUP : scenario.endsWith("channel") ? CHANNEL
                : scenario.endsWith("secret") || scenario.equals("send-service") ? SECRET : PRIVATE;
        if (scenario.endsWith("forum") || scenario.startsWith("topics-")) {
            did = GROUP;
            test.forumIDs.add(did);
        }
        boolean forumSend = scenario.startsWith("send-forum-") || scenario.startsWith("send-mono-");
        boolean direct = scenario.startsWith("send-mono-");
        if (forumSend) {
            did = direct ? CHANNEL : GROUP;
            if (direct) test.mono.add(did);
            else test.forumIDs.add(did);
        }
        if (scenario.equals("passive-mono")) test.mono.add(did);
        test.seed(did);
        test.seed(99);
        // The other account exists before the callback; its dialog has the same ID.
        GhostReadOnSendTest other = new GhostReadOnSendTest(1); other.seed(did);
        other.dialogs_read_inbox_max.put(did, 3);
        TLRPC.Message pending = test.outgoing(99, -80);
        pending.send_state = MessageObject.MESSAGE_SEND_STATE_SENDING;
        test.dialogMessage.get(99L).add(new MessageObject(pending));
        boolean ghost = !scenario.startsWith("normal-") && !scenario.equals("vanilla")
                && !scenario.equals("topics-normal") && !scenario.equals("topics-race")
                && !scenario.equals("send-album-ghost-toggle");
        CherrygramPrivacyConfig.INSTANCE.dontRead = ghost;
        if (scenario.equals("passive-override") || scenario.equals("send-override") || scenario.equals("topics-override")) {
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
        if (forumSend) {
            test.forumSend(scenario, did, direct, copiedAlbumMessage);
        } else if (scenario.equals("send-album-duplicate") || scenario.equals("send-album-ghost-toggle")) {
            final long albumId = 7007;
            boolean initiallyGhost = ghost;
            test.dialogs_read_inbox_max.put(did, 3);
            TLRPC.Message outgoing = test.outgoing(did, -30);
            outgoing.grouped_id = albumId;
            outgoing.media = new TLRPC.TL_messageMediaPhoto();
            outgoing.send_state = MessageObject.MESSAGE_SEND_STATE_SENDING;
            MessageObject tracked = new MessageObject(outgoing);
            test.dialogMessage.get(did).add(tracked);
            test.dialogMessagesByIds.put(-30, tracked);

            // Exact seven-argument notification payload from processMessageIDUpdate:
            // the update carries no message instance and no album identity.
            test.events.add("accepted");
            test.didReceivedNotification(NotificationCenter.messageReceivedByServer, test.currentAccount,
                    -30, 15, null, did, 0L, -1, false);
            test.drain();
            require(outgoing.id == 15 && outgoing.send_state == MessageObject.MESSAGE_SEND_STATE_SENT
                    && test.dialogMessagesByIds.get(15) == tracked && !test.dialogMessagesByIds.containsKey(-30),
                    "Mapping confirmation did not remap the real tracked outgoing message");
            if (initiallyGhost) test.expectRead(did);
            else test.expectUntouched(did);
            require(test.requests.size() == (initiallyGhost ? 1 : 0), "Unexpected first-confirmation read count");
            Integer boundary = test.dialogs_read_inbox_max.get(did);
            require(Objects.equals(boundary, initiallyGhost ? 15 : 3), "First confirmation used wrong read boundary");

            // A later notification describes the same successful send, not a new send.
            if (!initiallyGhost) {
                CherrygramPrivacyConfig.INSTANCE.dontRead = true;
                setting = true;
            }
            test.addIncoming(did, 16, 106, true);
            int requestsBefore = test.requests.size();
            int pendingBefore = test.storage.pendingReads;
            int notificationsBefore = test.notifications.reads;
            List<String> eventsBefore = new ArrayList<>(test.events);
            TLRPC.Message albumMessage = outgoing;
            if (copiedAlbumMessage) {
                albumMessage = test.outgoing(did, 15);
                albumMessage.grouped_id = albumId;
                albumMessage.media = new TLRPC.TL_messageMediaPhoto();
            }
            // SendMessagesHelper's album callback also carries explicit success.
            // A copied carrier still resolves to the original via tracked.local_id.
            test.didReceivedNotification(NotificationCenter.messageReceivedByServer, test.currentAccount,
                    -30, 15, albumMessage, did, albumId, 0, false, true);
            test.drain();
            require(test.requests.size() == requestsBefore, "Album confirmation issued a second read RPC");
            require(Objects.equals(test.dialogs_read_inbox_max.get(did), boundary),
                    "Album confirmation advanced the first acceptance boundary");
            require(test.dialogs_dict.get(did).unread_count == (initiallyGhost ? 1 : 3)
                    && test.dialogs_dict.get(did).unread_mark == !initiallyGhost,
                    "Album confirmation reconciled unread state a second time");
            List<TLRPC.Message> incoming = test.inbox.get(did);
            require(incoming.get(2).unread && incoming.get(0).unread == !initiallyGhost
                    && incoming.get(1).unread == !initiallyGhost,
                    "Album confirmation consumed incoming messages beyond its original acceptance");
            require(test.storage.pendingReads == pendingBefore && test.notifications.reads == notificationsBefore
                    && test.events.equals(eventsBefore), "Album confirmation repeated local read side effects");
        } else if (scenario.startsWith("topics-")) {
            AndroidUtilities.ui = test.uiQueue;
            for (int i = 0; i < 2; i++) {
                TLRPC.TL_forumTopic topic = new TLRPC.TL_forumTopic();
                topic.id = 7 + i; topic.top_message = 11 + i;
                topic.topMessage = test.inbox.get(did).get(i);
                test.storage.topics.add(topic);
            }
            test.markAllTopicsAsRead(did);
            if (scenario.equals("topics-race")) {
                require(test.storage.topicLoads == 1, "Topic loading was not admitted before preference change");
                test.storageQueue.drain();
                require(test.storage.topicReads.isEmpty() && test.requests.isEmpty(), "Read preceded topic UI callback");
                // Simulate the user enabling ghost mode after storage delivered topics.
                CherrygramPrivacyConfig.INSTANCE.dontRead = true;
                setting = true;
            }
            test.drain();
            if (scenario.equals("topics-normal")) {
                require(test.storage.topicLoads == 1 && test.storage.counterResets == 1, "Ordinary bulk topic read was suppressed");
                require(test.storage.topicReads.equals(List.of("42:7:11", "42:8:12")), "Wrong topic storage boundaries");
                require(test.requests.size() == 2, "Expected one discussion read per topic");
                for (int i = 0; i < 2; i++) {
                    require(test.requests.get(i) instanceof TLRPC.TL_messages_readDiscussion, "Bulk forum read used wrong RPC");
                    TLRPC.TL_messages_readDiscussion read = (TLRPC.TL_messages_readDiscussion) test.requests.get(i);
                    require(read.peer.dialogId == GROUP && read.msg_id == 7 + i && read.read_max_id == 11 + i,
                            "Bulk forum read crossed topic/dialog boundary");
                }
                require(test.events.indexOf("topics-loaded") < test.events.indexOf("topic-read")
                        && test.events.lastIndexOf("topic-read") < test.events.indexOf("counter-reset"),
                        "Bulk topic callback/storage ordering changed");
            } else {
                test.expectUntouched(did);
                require(test.storage.topicLoads == (scenario.equals("topics-race") ? 1 : 0), "Blocked topic read loaded storage");
                require(test.storage.topicReads.isEmpty() && test.storage.counterResets == 0,
                        "Blocked bulk topic read changed storage");
                require(test.events.equals(scenario.equals("topics-race") ? List.of("topics-loaded") : List.of()),
                        "Blocked bulk topic read changed storage or emitted notifications");
            }
        } else if (scenario.startsWith("passive-") || scenario.equals("vanilla")) {
            long thread = scenario.equals("passive-forum") || scenario.equals("passive-mono") ? 7 : 0;
            test.markDialogAsRead(did, 12, -12, 102, false, thread, 0,
                    scenario.equals("passive-now") || thread != 0, 0);
            test.drain();
            if (scenario.equals("vanilla")) {
                SystemClock.now = 6000; test.checkReadTasks(); test.expectRead(did);
            } else test.expectUntouched(did);
        } else if (scenario.startsWith("normal-")) {
            long thread = scenario.equals("normal-thread") || scenario.equals("normal-mono") || scenario.equals("normal-forum") ? 7 : 0;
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
                if (scenario.equals("normal-thread") || scenario.equals("normal-forum")) {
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
            // Concrete reserved-ID and bot-addressed messages must never acknowledge
            // ordinary history. Classification itself is extracted from production.
            if (scenario.equals("send-ephemeral-id")) sent.id = 0x6000000f;
            if (scenario.equals("send-ephemeral-bot")) sent.ephemeralReceiverBotId = 7001;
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
            Set<String> rejected = Set.of("send-failed", "send-ack", "send-scheduled", "send-incoming", "send-service", "send-untracked", "send-vanilla",
                    "send-ephemeral-id", "send-ephemeral-bot");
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
        System.out.println("PASS " + scenario + (copiedAlbumMessage ? " (copied carrier)" : ""));
    }
    public static void main(String[] args) {
        run(args[0], args.length > 1 && args[1].equals("copy"));
    }
}
