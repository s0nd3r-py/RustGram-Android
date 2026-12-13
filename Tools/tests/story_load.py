#!/usr/bin/env python3
"""Exercise story cache, avatar, image readiness and skipped-story callbacks on JDK 17."""
from pathlib import Path
import subprocess
import tempfile


STORIES = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java/org/telegram/ui/Stories"
storage = (STORIES / "StoriesStorage.java").read_text()
utilities = (STORIES / "StoriesUtilities.java").read_text()
controller = (STORIES / "StoriesController.java").read_text()


def block(source, signature):
    """Keep the full Java block up to its same-indent closing brace."""
    start = source.index(signature)
    indent = source[source.rfind("\n", 0, start) + 1:start]
    end = "\n" + indent + "}"
    return source[start:source.index(end, start) + len(end)]


fixture = """
import java.io.File;
import java.util.*;

public class StoryLoad {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static class Cursor {
        long[] ids = {17, -4000000001L};
        int row = -1;
        boolean next() { return ++row < ids.length; }
        long longValue(int column) { return ids[row]; }
        int intValue(int column) { return row + 1; }
    }
    static void cacheLookup() {
        Cursor cursor = new Cursor();
        Map<Long, Integer> dialogsCounter = new HashMap<>();
        ArrayList<Long> usersToLoad = new ArrayList<>(), chatsToLoad = new ArrayList<>();
        %COUNTERS%
        check(dialogsCounter.equals(Map.of(17L, 1, -4000000001L, 2)), "lost signed story keys");
        check(usersToLoad.equals(List.of(17L)), "missing cached user");
        check(chatsToLoad.equals(List.of(4000000001L)), "wrong chats.uid lookup " + chatsToLoad);
    }

    static class TLObject {}
    static class FileLog { static void e(Exception error) {} }
    interface RequestDelegate { void run(TLObject response, TLRPC.TL_error error); }
    static class TLRPC {
        static class TL_error {}
        static class MaxId { int max_id = 7; }
        static class User { boolean stories_unavailable; MaxId stories_max_id = new MaxId(); }
        static class Chat extends User {}
        static class PhotoSize {}
        static class Photo { List<PhotoSize> sizes = List.of(new PhotoSize()); }
        static class Media { Object document; Photo photo = new Photo(); }
    }
    static class TL_stories {
        static class StoryItem { int id = 7; long dialogId; TLRPC.Media media; }
        static class TL_storyItem extends StoryItem {}
        static class TL_storyItemSkipped extends StoryItem {}
        static class TL_storyItemDeleted extends StoryItem {}
        static class TL_stories_getPeerStories extends TLObject { long peer; }
        static class TL_stories_getStoriesByID extends TLObject { long peer; ArrayList<Integer> id; }
        static class TL_stories_stories extends TLObject { ArrayList<StoryItem> stories = new ArrayList<>(); }
        static class PeerStories { long peer; ArrayList<StoryItem> stories = new ArrayList<>(); }
        static class TL_stories_peerStories extends TLObject {
            PeerStories stories = new PeerStories();
            List<TLRPC.User> users = List.of();
            List<TLRPC.Chat> chats = List.of();
        }
    }
    static class DialogObject { static long getPeerDialogId(long peer) { return peer; } }
    static class UserConfig {
        static int selectedAccount;
        long clientUserId = 1;
        static UserConfig getInstance(int account) { return new UserConfig(); }
        long getClientUserId() { return 1; }
    }
    static class View { void invalidate() {} }
    static class AndroidUtilities {
        static List<Runnable> delayed = new ArrayList<>();
        static void runOnUIThread(Runnable action) { action.run(); }
        static void runOnUIThread(Runnable action, long delay) { delayed.add(action); }
        static void cancelRunOnUIThread(Runnable action) { delayed.remove(action); }
        static void fireTimeout() {
            check(delayed.size() == 1, "expected one pending timeout, got " + delayed.size());
            delayed.remove(0).run();
        }
    }
    static class FileLoader {
        static FileLoader getInstance(int account) { return new FileLoader(); }
        File getPathToAttach(Object media, String ext, boolean cache) { return null; }
        static TLRPC.PhotoSize getClosestPhotoSizeWithSize(List<TLRPC.PhotoSize> sizes, int side) {
            return sizes.isEmpty() ? null : sizes.get(0);
        }
    }
    static class Drawable {}
    static class ImageLocation {
        static ImageLocation getForPhoto(TLRPC.PhotoSize size, TLRPC.Photo photo) { return new ImageLocation(); }
        static ImageLocation getForDocument(Object doc) { return new ImageLocation(); }
    }
    static class ImageReceiver {
        static ImageReceiver last;
        static boolean memoryHit;
        boolean attached;
        long parentDialog;
        void setAllowLoadingOnAttachedOnly(boolean value) {}
        void onAttachedToWindow() { attached = true; }
        void onDetachedFromWindow() { attached = false; }
        void setImage(Object... args) {
            last = this;
            parentDialog = ((TL_stories.StoryItem) args[args.length - 2]).dialogId;
            if (memoryHit) deliver(true);
        }
        protected boolean setImageBitmapByKey(Drawable image, String key, int type, boolean mem, int guid) {
            return guid == 1;
        }
        void deliver(boolean valid) { setImageBitmapByKey(new Drawable(), "photo", 0, memoryHit, valid ? 1 : 0); }
    }
    static class ConnectionsManager {
        static ConnectionsManager getInstance(int account) { return network; }
        int lastToken, canceled;
        void cancelRequest(int token, boolean notify) {
            check(token == lastToken && pending != null, "canceled the wrong request");
            canceled++;
            pending = null;
        }
        Object request;
        boolean reject;
        RequestDelegate pending;
        int sendRequest(TLObject req, RequestDelegate callback) {
            if (reject) throw new IllegalStateException("stage queue stopped");
            check(pending == null, "duplicate in-flight request");
            request = req;
            pending = callback;
            return ++lastToken;
        }
        void reply(TLObject result) {
            var callback = pending;
            pending = null;
            callback.run(result, result == null ? new TLRPC.TL_error() : null);
        }
    }
    static class MessagesStorage {
        static MessagesStorage getInstance(int account) { return messages.storage; }
        boolean savedUnavailable;
        void putUsersAndChats(List<TLRPC.User> users, List<TLRPC.Chat> chats, boolean tx, boolean queue) {
            savedUnavailable |= (users != null ? users.get(0) : chats.get(0)).stories_unavailable;
        }
        void updateStories(TL_stories.PeerStories peer) {}
        List<Integer> deleted = new ArrayList<>();
        void deleteStory(long id, int storyId) {
            check(id == 17, "removed story for another dialog");
            deleted.add(storyId);
        }
    }
    static class MessagesController {
        static MessagesController getInstance(int account) { return messages; }
        MessagesStorage storage = new MessagesStorage();
        StoriesController stories = new StoriesController();
        StoriesController storiesController = stories;
        TLRPC.User user = new TLRPC.User();
        TLRPC.Chat chat = new TLRPC.Chat();
        TLRPC.User getUser(long id) { return id == 17 ? user : null; }
        TLRPC.Chat getChat(long id) { return id == 23 ? chat : null; }
        long getInputPeer(long id) { return id; }
        StoriesController getStoriesController() { return stories; }
        void putUsers(List<TLRPC.User> users, boolean cached) {}
        void putChats(List<TLRPC.Chat> chats, boolean cached) {}
        void putUser(TLRPC.User u, boolean cached) { user = u; }
        void putChat(TLRPC.Chat c, boolean cached) { chat = c; }
    }
    static class NotificationCenter {
        static final int storiesUpdated = 1;
        static NotificationCenter getInstance(int account) { return new NotificationCenter(); }
        void postNotificationName(int id) {
            // An attached PeerStoriesView calls loadSkippedStories again on storiesUpdated.
            if (id == storiesUpdated) {
                messages.stories.updates++;
                messages.stories.loadSkippedStories(17L);
            }
        }
    }
    static class StoriesController {
        int currentAccount, updates;
        static class ReadIds { int get(long id) { return 0; } }
        ReadIds dialogIdToMaxReadId = new ReadIds();
        HashSet<Long> loadingAllStories = new HashSet<>();
        MessagesStorage storiesStorage = new MessagesStorage();
        Map<Long, TL_stories.PeerStories> allStoriesMap = new HashMap<>();
        List<TL_stories.PeerStories> dialogListStories = new ArrayList<>(), hiddenListStories = new ArrayList<>();
        boolean hasUploadingStories(long id) { return false; }
        boolean loading;
        boolean hasStories(long id) { return getStories(id) != null && !getStories(id).stories.isEmpty(); }
        TL_stories.PeerStories getStories(long id) { return allStoriesMap.get(id); }
        TL_stories.PeerStories getStoriesFromFullPeer(long id) { return null; }
        void putStories(long id, TL_stories.PeerStories stories) { allStoriesMap.put(id, stories); }
        void setLoading(long id, boolean value) { loading = value; }
        void preloadStory(long id, TL_stories.StoryItem item) {
            check(item instanceof TL_stories.TL_storyItem, "preloading a deleted story");
        }
        %STORY_REQUEST%
        %SKIPPED_DIALOG%
        %SKIPPED_PEER%
    }
    static class AvatarStoryParams {
        long dialogId;
        boolean drawHiddenStoriesAsSegments;
        UserStoriesLoadOperation operation;
        Object buttonBounce;
        boolean pressed;
        int opens;
        boolean onAvatarClick(View view, long id) { return false; }
        void openStory(long id, Runnable done) {
            check(id == dialogId && messages.stories.hasStories(id), "opened wrong or missing story");
            opens++;
        }
        %TAP%
        %RESET%
    }
    static String getStoryImageFilter() { return "story"; }
    %FILE_HANDLE%
    %ENSURE%
    %PREPARE%
    %OPERATION%

    static MessagesController messages;
    static ConnectionsManager network;
    static TL_stories.TL_stories_peerStories photo(long id) {
        var response = new TL_stories.TL_stories_peerStories();
        response.stories.peer = id;
        var item = new TL_stories.TL_storyItem();
        item.media = new TLRPC.Media();
        response.stories.stories.add(item);
        return response;
    }

    static void interruptedTap(boolean timeout) {
        var avatar = new AvatarStoryParams();
        avatar.dialogId = 17;
        var view = new View();
        avatar.processOpenStory(view);
        var late = network.pending;
        avatar.processOpenStory(view);
        if (timeout) AndroidUtilities.fireTimeout(); else avatar.reset();
        check(network.canceled == 1 && !messages.stories.loading && AndroidUtilities.delayed.isEmpty(),
              "abandoned tap kept request or spinner");
        avatar.processOpenStory(view);
        late.run(photo(17), null);
        check(messages.stories.allStoriesMap.isEmpty() && messages.stories.loading && avatar.opens == 0,
              "canceled reply affected retry");
        network.reply(null);
        check(!messages.stories.loading && avatar.operation == null, "retry error left spinner");
    }

    static void photoTap(String outcome) {
        var avatar = new AvatarStoryParams();
        avatar.dialogId = -23;
        var view = new View();
        avatar.processOpenStory(view);
        network.reply(photo(-23));
        var receiver = ImageReceiver.last;
        check(receiver.parentDialog == -23, "missing channel for file reference refresh");
        avatar.processOpenStory(view);
        receiver.deliver(false);
        check(avatar.opens == 0 && messages.stories.loading && receiver.attached, "opened on stale image or second tap");
        boolean cancel = outcome.equals("detach");
        boolean stale = outcome.equals("switch");
        if (cancel) avatar.reset();
        if (stale) UserConfig.selectedAccount = 1;
        if (outcome.equals("timeout")) AndroidUtilities.fireTimeout();
        if (cancel) check(!receiver.attached && AndroidUtilities.delayed.isEmpty(), "detach left receiver or timer");
        receiver.deliver(true);
        receiver.deliver(true);
        check(!receiver.attached && !messages.stories.loading && avatar.operation == null
              && AndroidUtilities.delayed.isEmpty(), "photo did not finish after " + outcome);
        check(avatar.opens == (cancel || stale ? 0 : 1), "wrong open count after " + outcome);
        if (cancel) {
            avatar.processOpenStory(view);
            check(avatar.opens == 1 && network.pending == null, "cached photo not reusable after cancel");
        }
    }

    static void queueRejected() {
        var avatar = new AvatarStoryParams();
        avatar.dialogId = 17;
        network.reject = true;
        avatar.processOpenStory(new View());
        check(!messages.stories.loading && avatar.operation == null && !messages.storage.savedUnavailable,
              "rejected avatar request blocked retry");
        messages.stories.putStories(17, placeholder(17));
        messages.stories.loadSkippedStories(17);
        check(AndroidUtilities.delayed.isEmpty(), "rejected request left timer");
        network.reject = false;
        messages.stories.loadSkippedStories(17);
        check(network.pending != null, "rejected batch blocked retry");
        network.reply(null);
    }

    static void storyCell(boolean memoryHit) {
        ImageReceiver.memoryHit = memoryHit;
        int[] opens = {0};
        var handle = ensureStoryFileLoaded(photo(17).stories, () -> opens[0]++);
        // DialogStoriesCell sets loading after ensure returns. Its callback can exit before animation.
        if (handle != null) messages.stories.setLoading(17, true);
        if (!memoryHit) AndroidUtilities.fireTimeout();
        check(opens[0] == 1 && !messages.stories.loading && !ImageReceiver.last.attached
              && AndroidUtilities.delayed.isEmpty(), "story cell left spinner after memory hit=" + memoryHit);
    }
    static void avatar(long id, boolean failFirst) {
        AvatarStoryParams avatar = new AvatarStoryParams();
        avatar.dialogId = id;
        View view = new View();
        avatar.processOpenStory(view);
        check(network.pending != null && messages.stories.loading, "initial tap ignored");
        if (failFirst) {
            network.reply(null);
            check(avatar.opens == 0 && !messages.stories.loading, "failed tap did not finish");
            avatar.processOpenStory(view);
            check(network.pending != null, "RPC error blocked next tap for " + id);
        }
        var reply = new TL_stories.TL_stories_peerStories();
        reply.stories.peer = id;
        reply.stories.stories.add(new TL_stories.TL_storyItem());
        network.reply(reply);
        check(avatar.opens == 1 && !messages.stories.loading, "story did not open once");
        check(!messages.storage.savedUnavailable && !messages.user.stories_unavailable
              && !messages.chat.stories_unavailable, "marked available peer unavailable for " + id);
    }

    static void emptyPeer(long id) {
        AvatarStoryParams avatar = new AvatarStoryParams();
        avatar.dialogId = id;
        avatar.processOpenStory(new View());
        var reply = new TL_stories.TL_stories_peerStories();
        reply.stories.peer = id;
        network.reply(reply);
        check(avatar.opens == 0 && !messages.stories.loading && messages.storage.savedUnavailable
              && messages.user.stories_unavailable == (id > 0) && messages.chat.stories_unavailable == (id < 0),
              "empty result did not mark just the requested peer unavailable");
    }

    static void staleReply(boolean switchAccount) {
        AvatarStoryParams avatar = new AvatarStoryParams();
        avatar.dialogId = 17;
        avatar.processOpenStory(new View());
        var reply = new TL_stories.TL_stories_peerStories();
        reply.stories.peer = switchAccount ? 17 : -23;
        if (switchAccount) {
            UserConfig.selectedAccount = 1;
            reply.stories.stories.add(new TL_stories.TL_storyItem());
        }
        network.reply(reply);
        check(avatar.opens == 0 && !messages.stories.loading && messages.stories.allStoriesMap.isEmpty()
              && !messages.storage.savedUnavailable, "stale peer or account response applied");
    }

    static TL_stories.PeerStories placeholder(long id) {
        var peer = new TL_stories.PeerStories();
        peer.peer = id;
        peer.stories.add(new TL_stories.TL_storyItemSkipped());
        return peer;
    }

    static void distinctPeers() {
        var channel = placeholder(-17);
        messages.stories.loadSkippedStories(channel, true);
        var channelReply = network.pending;
        network.pending = null; // Keep the first request in flight while the other peer opens.
        messages.stories.putStories(17, placeholder(17));
        messages.stories.loadSkippedStories(17);
        check(network.pending != null && network.request instanceof TL_stories.TL_stories_getStoriesByID req
              && req.peer == 17, "channel profile blocked user story");
        channelReply.run(null, new TLRPC.TL_error());
        network.reply(null);
        check(AndroidUtilities.delayed.isEmpty(), "failed batches left timeouts");
    }

    static void deletedStory(boolean last) {
        var peer = placeholder(17);
        var other = new TL_stories.TL_storyItem();
        other.id = 8;
        if (!last) peer.stories.add(other);
        messages.stories.putStories(17, peer);
        messages.stories.dialogListStories.add(peer);
        messages.stories.loadSkippedStories(17);
        var result = new TL_stories.TL_stories_stories();
        result.stories.add(new TL_stories.TL_storyItemDeleted());
        network.reply(result);
        check(peer.stories.equals(last ? List.of() : List.of(other)) && messages.stories.updates == 1,
              "deleted placeholder still displayed or removed a sibling");
        check(messages.stories.storiesStorage.deleted.equals(List.of(7)), "stale placeholder in storage");
        check(messages.stories.dialogListStories.isEmpty() == last && messages.stories.allStoriesMap.isEmpty() == last,
              "incorrect peer removal after deleted story");
    }

    static void skipped(String outcome) {
        var peer = placeholder(17);
        messages.stories.putStories(17, peer);
        messages.stories.loadSkippedStories(17);
        messages.stories.loadSkippedStories(17);
        check(network.pending != null, "missing initial placeholder request");
        var noProgress = new TL_stories.TL_stories_stories();
        if (outcome.equals("unmatched ID")) {
            var other = new TL_stories.TL_storyItem();
            other.id = 8;
            noProgress.stories.add(other);
        } else if (outcome.equals("still skipped")) {
            noProgress.stories.add(new TL_stories.TL_storyItemSkipped());
        }
        var first = network.pending;
        if (outcome.equals("timeout")) AndroidUtilities.fireTimeout();
        else network.reply(outcome.equals("error") ? null : noProgress);
        check(network.pending == null, "self-triggered retry after " + outcome);
        messages.stories.loadSkippedStories(17);
        check(network.pending != null && network.request instanceof TL_stories.TL_stories_getStoriesByID req
              && req.peer == 17 && req.id.equals(List.of(7)), "explicit retry lost the placeholder");
        var result = new TL_stories.TL_stories_stories();
        result.stories.add(new TL_stories.TL_storyItem());
        if (outcome.equals("timeout")) {
            first.run(result, null);
            check(peer.stories.get(0) instanceof TL_stories.TL_storyItemSkipped, "late result replaced retry");
            messages.stories.loadSkippedStories(17);
        }
        int before = messages.stories.updates;
        network.reply(result);
        check(peer.stories.get(0) instanceof TL_stories.TL_storyItem && network.pending == null,
              "successful retry did not resolve story");
        check(messages.stories.updates > before, "viewer missed successful retry");
        check(AndroidUtilities.delayed.isEmpty(), "resolved batch left timer");
    }

    public static void main(String[] args) {
        List<String> failures = new ArrayList<>();
        for (Runnable test : List.<Runnable>of(StoryLoad::cacheLookup, () -> avatar(17, true),
                () -> avatar(-23, true), () -> avatar(17, false), () -> avatar(-23, false),
                () -> emptyPeer(17), () -> emptyPeer(-23), () -> staleReply(true), () -> staleReply(false),
                StoryLoad::queueRejected, () -> interruptedTap(false), () -> interruptedTap(true), () -> photoTap("success"),
                () -> photoTap("timeout"), () -> photoTap("detach"), () -> photoTap("switch"),
                () -> storyCell(true), () -> storyCell(false), StoryLoad::distinctPeers,
                () -> deletedStory(true), () -> deletedStory(false),
                () -> skipped("error"), () -> skipped("timeout"),
                () -> skipped("empty response"), () -> skipped("unmatched ID"), () -> skipped("still skipped"))) {
            UserConfig.selectedAccount = 0;
            ImageReceiver.memoryHit = false;
            ImageReceiver.last = null;
            AndroidUtilities.delayed.clear();
            messages = new MessagesController();
            network = new ConnectionsManager();
            try { test.run(); } catch (AssertionError failure) { failures.add(failure.getMessage()); }
        }
        check(failures.isEmpty(), failures.toString());
        System.out.println("Story cache lookup, avatar retries and skipped-story recovery passed");
    }
}
"""

blocks = {
    "COUNTERS": block(block(storage, "public void getAllStories("), "while (cursor.next())"),
    "STORY_REQUEST": block(controller, "static final class StoryLoadRequest"),
    "SKIPPED_DIALOG": block(controller, "void loadSkippedStories(long dialogId)"),
    "SKIPPED_PEER": block(controller, "void loadSkippedStories(TL_stories.PeerStories"),
    "TAP": block(utilities, "private void processOpenStory("),
    "RESET": block(utilities, "public void reset()"),
    "FILE_HANDLE": block(utilities, "public static class EnsureStoryFileLoadedObject"),
    "ENSURE": block(utilities, "public static EnsureStoryFileLoadedObject ensureStoryFileLoaded("),
    "PREPARE": block(utilities, "private static EnsureStoryFileLoadedObject prepareStoryFile("),
    "OPERATION": block(utilities, "public static class UserStoriesLoadOperation"),
}
for key, source in blocks.items():
    fixture = fixture.replace(f"%{key}%", source)

with tempfile.TemporaryDirectory(prefix="rustgram-story-") as directory:
    test = Path(directory) / "StoryLoad.java"
    test.write_text(fixture)
    subprocess.run(["javac", "-d", directory, str(test)], check=True)
    subprocess.run(["java", "-cp", directory, "StoryLoad"], check=True)
