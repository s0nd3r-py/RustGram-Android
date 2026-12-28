#!/usr/bin/env python3
"""Exercise the production reaction loader with an empty cache and a failed RPC in CI."""
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
source = (ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MediaDataController.java").read_text()
ui = ROOT / "TMessagesProj/src/main/java/org/telegram/ui"


def section(start, end, text=source):
    first = text.index(start)
    return text[first:text.index(end, first)]


production = "\n".join([
    section("    private int reactionsUpdateHash;", "    private TLRPC.TL_help_premiumPromo premiumPromo;"),
    section("    public void cleanup() {", "        for (int a = 0; a < recentStickers.length; a++)") + "    }",
    section("    public void checkReactions()", "    public void checkMenuBots("),
    section("    public List<TLRPC.TL_availableReaction> getReactionsList()", "    public void preloadDefaultReactions()"),
    section("    public HashMap<String, TLRPC.TL_availableReaction> getReactionsMap()", "    public String getDoubleTapReaction()"),
    section("    public List<TLRPC.TL_availableReaction> getEnabledReactionsList()", "    public void uploadRingtone("),
])

strip_source = (ui / "Components/ReactionsContainerLayout.java").read_text()
refresh = section("    private void refreshReactionMetadata(", "    public void setStoryItem(", strip_source)
image_update = section("        private void updateImage(", "        @Override\n        protected void onAttachedToWindow()", strip_source)
assert "react != null && react.emojicon != null && !react.isEffect" in image_update, \
    "custom/system emoji fonts must not replace effect sticker artwork"
assert image_update.index("!react.isEffect") < image_update.index("else if (currentReaction.isEffect)"), \
    "effect stickers must reach their document image loader"
restricted = section("                for (TLRPC.Reaction s : reactionsSome.reactions)",
                     "\n            }\n        } else {", strip_source)
window_refresh = section("    public void refreshReactionMetadata(", "    public SelectAnimatedEmojiDialog getSelectAnimatedEmojiDialog(",
                         (ui / "Components/Reactions/CustomEmojiReactionsWindow.java").read_text())
picker = (ui / "SelectAnimatedEmojiDialog.java").read_text()
dialog_refresh = section("    public void refreshReactionMetadata(", "    public void resetBackgroundBitmaps(", picker)
for grid in ("emojiGridView", "emojiSearchGridView"):
    assert f"reactionDrawable({grid}, currentReaction)" in picker, "missing effect artwork in " + grid
assert "getEffectDocument(reaction.documentId)" in picker, "picker needs the effect sticker, not the overlay animation"

fixture = r'''
import java.util.*;

class ReactionLoadTest {
    final int currentAccount = 1;
    final java.util.concurrent.atomic.AtomicInteger emojiThemeGeneration = new java.util.concurrent.atomic.AtomicInteger();
    final List<Object> defaultEmojiThemes = new ArrayList<>();
    static class AnimatedEmojiDrawable {
        static void clearDocumentFetcher(int account) {
            if (account != 1) throw new AssertionError("wrong account cleanup");
        }
    }
    static class TLRPC {
        static class Reaction {}
        static class TL_reactionEmoji extends Reaction {
            String emoticon;
            TL_reactionEmoji(String emoticon) { this.emoticon = emoticon; }
        }
        static class TL_reactionCustomEmoji extends Reaction {}
        static class TL_chatReactionsSome { List<Reaction> reactions = new ArrayList<>(); }
        static class TL_error {}
        static class TL_messages_getAvailableReactions { int hash; }
        static class TL_messages_availableReactionsNotModified {}
        static class TL_messages_availableReactions {
            int hash;
            List<TL_availableReaction> reactions = new ArrayList<>();
        }
        static class TL_availableReaction {
            String reaction;
            boolean inactive;
            int positionInList;
            static TL_availableReaction TLdeserialize(NativeByteBuffer b, int id, boolean strict) {
                throw new AssertionError("unexpected row in empty cache");
            }
        }
    }

    // Run the empty cache lookup and UI dispatch synchronously. Keep the RPC pending
    // until the test explicitly delivers its terminal result.
    static class AndroidUtilities {
        static boolean defer;
        static final Queue<Runnable> tasks = new ArrayDeque<>();
        static void runOnUIThread(Runnable r) {
            if (defer) tasks.add(r); else r.run();
        }
    }
    static class FileLog { static void e(Exception e, boolean fatal) { throw new AssertionError(e); } }
    static class SQLiteCursor {
        boolean next() { return false; }
        NativeByteBuffer byteBufferValue(int i) { throw new AssertionError(); }
        int intValue(int i) { throw new AssertionError(); }
        void dispose() {}
    }
    static class NativeByteBuffer {
        int readInt32(boolean strict) { throw new AssertionError(); }
        void reuse() {}
    }
    static class Storage {
        Storage getStorageQueue() { return this; }
        void postRunnable(Runnable r) { r.run(); }
        Storage getDatabase() { return this; }
        SQLiteCursor queryFinalized(String sql) { return new SQLiteCursor(); }
    }
    Storage getMessagesStorage() { return new Storage(); }
    int writes;
    void putReactionsToCache(List<TLRPC.TL_availableReaction> rows, int hash, int date) { writes++; }
    void preloadDefaultReactions() {}
    static class NotificationCenter {
        static final int reactionsDidLoad = 1;
        static final NotificationCenter global = new NotificationCenter();
        static NotificationCenter getGlobalInstance() { return global; }
        int events;
        void postNotificationName(int event, Object... args) {
            if (event == reactionsDidLoad) {
                if (args.length != 1 || !Integer.valueOf(1).equals(args[0]))
                    throw new AssertionError("missing reaction account");
                events++;
            }
        }
    }

    interface Callback { void run(Object result, TLRPC.TL_error error); }
    ReactionLoadTest getConnectionsManager() { return this; }
    List<Integer> hashes = new ArrayList<>();
    Callback pending;
    int sendRequest(TLRPC.TL_messages_getAvailableReactions req, Callback callback) {
        if (pending != null) throw new AssertionError("duplicate in-flight request");
        pending = callback;
        hashes.add(req.hash);
        return hashes.size();
    }
    void complete(Object result, TLRPC.TL_error error) {
        Callback callback = pending;
        pending = null;
        callback.run(result, error);
    }

    // Exercise the production strip -> window -> adapter refresh handoff.
    // Replace Android views and the row builder at their boundaries.
    static class ReactionsLayoutInBubble {
        static class VisibleReaction {
            static TLRPC.Reaction fromTL(TLRPC.Reaction reaction) { return reaction; }
        }
    }
    static class MediaDataController {
        static ReactionLoadTest owner;
        static ReactionLoadTest getInstance(int account) {
            if (account != owner.currentAccount) throw new AssertionError("wrong account read");
            return owner;
        }
    }
    static class Dialog {
        List<ReactionsLayoutInBubble.VisibleReaction> recentReactionsToSet;
        final int VISIBLE = 0;
        final Dialog emojiSearchGridView = this, searchAdapter = this;
        int getVisibility() { return VISIBLE; }
        int binds, searches;
        void notifyDataSetChanged() { searches++; }
        void updateRows(boolean packs, boolean animate, boolean diff) {
            if (!diff) binds++;
        }
''' + dialog_refresh + r'''
    }
    static class Window {
        int account = 1;
        boolean dismissed;
        List<ReactionsLayoutInBubble.VisibleReaction> reactions;
        final Dialog selectAnimatedEmojiDialog = new Dialog();
''' + window_refresh + r'''
    }
    static class Strip {
        final Window reactionsWindow = new Window();
        ReactionLoadTest messageObject = MediaDataController.owner;
        final int currentAccount = MediaDataController.owner.currentAccount;
        int boundAccount = currentAccount;
        final List<ReactionsLayoutInBubble.VisibleReaction> allReactionsList = new ArrayList<>();
        int reactionsVersion, waitingLoadingChatId, rebuilds;
        boolean attached;
        boolean isAttachedToWindow() { return attached; }
        List<TLRPC.Reaction> allowed(TLRPC.TL_chatReactionsSome reactionsSome) {
            List<TLRPC.Reaction> visibleReactions = new ArrayList<>();
''' + restricted + r'''
            return visibleReactions;
        }
        void updateMessageReactions(boolean animated) {
            if (animated) throw new AssertionError("same-hash rows require rebinding");
            reactionsVersion = MediaDataController.owner.getReactionsVersion();
            rebuilds++;
        }
''' + refresh + r'''
    }

    public static void main(String[] args) {
        ReactionLoadTest media = new ReactionLoadTest();
        MediaDataController.owner = media;
        var permissions = new TLRPC.TL_chatReactionsSome();
        var custom = new TLRPC.TL_reactionCustomEmoji();
        var standard = new TLRPC.TL_reactionEmoji("👍");
        permissions.reactions.addAll(List.of(standard, custom, new TLRPC.TL_reactionEmoji("👎")));
        if (!new Strip().allowed(permissions).equals(List.of(custom)))
            throw new AssertionError("explicitly allowed custom emoji needs no standard catalog");
        media.checkReactions();
        media.checkReactions();
        if (!media.hashes.equals(List.of(0))) throw new AssertionError("expected one cold request");
        Callback first = media.pending;
        media.complete(null, new TLRPC.TL_error());
        if (media.writes != 0 || NotificationCenter.global.events != 0 || media.pending != null)
            throw new AssertionError("failed request published data or immediately retried");

        // Reopening the full picker calls checkReactions() again.
        media.checkReactions();
        if (!media.hashes.equals(List.of(0, 0)))
            throw new AssertionError("empty cache and RPC error blocked the next picker load");
        var reply = new TLRPC.TL_messages_availableReactions();
        reply.hash = 37;
        var enabled = new TLRPC.TL_availableReaction();
        enabled.reaction = "👍";
        var inactive = new TLRPC.TL_availableReaction();
        inactive.reaction = "👎";
        inactive.inactive = true;
        reply.reactions.addAll(List.of(enabled, inactive));
        first.run(reply, null);
        media.checkReactions();
        if (media.writes != 0 || !media.getEnabledReactionsList().isEmpty())
            throw new AssertionError("stale callback published during retry");
        Callback retry = media.pending;
        media.complete(reply, null);
        retry.run(reply, null);
        if (!media.getEnabledReactionsList().equals(List.of(enabled)) ||
                media.getReactionsMap().get("👍") != enabled || media.writes != 1 ||
                NotificationCenter.global.events != 1)
            throw new AssertionError("retry did not publish the picker data");
        media.checkReactions();
        if (media.pending != null) throw new AssertionError("fresh results were fetched again");

        media.loadReactions(false, null);
        media.complete(null, new TLRPC.TL_error());
        media.loadReactions(false, null);
        if (!media.hashes.equals(List.of(0, 0, 37, 37)) || media.writes != 1 ||
                !media.getEnabledReactionsList().equals(List.of(enabled)) ||
                NotificationCenter.global.events != 1)
            throw new AssertionError("failed refresh changed the last good catalog");
        media.complete(new TLRPC.TL_messages_availableReactionsNotModified(), null);
        if (media.getReactionsMap().get("👍") != enabled)
            throw new AssertionError("unchanged catalog lost its image metadata");

        Strip strip = new Strip();
        if (!strip.allowed(permissions).equals(List.of(standard, custom)))
            throw new AssertionError("incorrect order or inactive reaction exposed after refresh");
        Dialog dialog = strip.reactionsWindow.selectAnimatedEmojiDialog;
        strip.refreshReactionMetadata(1);
        strip.attached = true;
        strip.refreshReactionMetadata(0);
        strip.waitingLoadingChatId = 8;
        strip.refreshReactionMetadata(1);
        if (strip.rebuilds != 0) throw new AssertionError("detached, foreign or unresolved chat refreshed");
        strip.waitingLoadingChatId = 0;
        strip.refreshReactionMetadata(1);
        strip.refreshReactionMetadata(1);
        if (strip.rebuilds != 1 || dialog.binds != 1 || dialog.searches != 1 ||
                dialog.recentReactionsToSet != strip.allReactionsList)
            throw new AssertionError("late catalog must rebind the supplied chat list once");
        strip.reactionsWindow.refreshReactionMetadata(0, List.of());
        strip.reactionsWindow.dismissed = true;
        strip.reactionsWindow.refreshReactionMetadata(1, List.of());
        if (dialog.binds != 1) throw new AssertionError("foreign or dismissed window rebound");

        // ChatActivity's tag selector and PeerStoriesView bind via setMessage(null, null, ...).
        Strip tags = new Strip();
        tags.attached = true;
        tags.messageObject = null;
        tags.boundAccount = -1;
        tags.refreshReactionMetadata(1);
        tags.boundAccount = 0;
        tags.refreshReactionMetadata(1);
        if (tags.rebuilds != 0) throw new AssertionError("unbound or previous account refreshed");
        tags.boundAccount = 1;
        tags.refreshReactionMetadata(1);
        tags.refreshReactionMetadata(1);
        if (tags.rebuilds != 1 || tags.reactionsWindow.selectAnimatedEmojiDialog.binds != 1)
            throw new AssertionError("message-less reaction selector missed the late catalog");

        // FileRefController can publish a catalog while the picker RPC is pending.
        media.loadReactions(false, null);
        media.processLoadedReactions(reply.reactions, 37, 1, false);
        media.checkReactions();
        media.loadReactions(false, null);
        media.complete(null, new TLRPC.TL_error());
        media.checkReactions();
        if (media.pending == null) throw new AssertionError("refresh stayed blocked after RPC error");

        AndroidUtilities.defer = true;
        media.complete(reply, null);
        AndroidUtilities.tasks.remove().run(); // Queues the global notification.
        int published = NotificationCenter.global.events;
        media.cleanup();
        AndroidUtilities.tasks.remove().run();
        if (NotificationCenter.global.events != published || !media.getReactionsMap().isEmpty())
            throw new AssertionError("queued metadata crossed controller cleanup");
        media.checkReactions();
        media.cleanup();
        AndroidUtilities.tasks.remove().run(); // Cache read from the old account lifecycle.
        if (media.pending != null) throw new AssertionError("stale cache read started an RPC");
    }
''' + production + "\n}\n"

with tempfile.TemporaryDirectory() as directory:
    test = Path(directory) / "ReactionLoadTest.java"
    test.write_text(fixture, encoding="utf-8")
    subprocess.run(["java", "-Dfile.encoding=UTF-8", str(test)], check=True)
print("Reaction load passed including cold retry, deduplication and cached refresh failure")
