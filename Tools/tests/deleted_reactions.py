#!/usr/bin/env python3
"""Run extracted production reaction methods with host Java stubs (JDK 17+).

Run: python3 Tools/tests/deleted_reactions.py
Android rendering/animation and full-app integration remain device/build checks.
"""
from pathlib import Path
import subprocess
import tempfile


JAVA = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java"


def method(source, signature):
    start = source.index(signature)
    end = source.index("{", start) + 1
    depth = 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


domain = (JAVA / "org/telegram/messenger/MessageObject.java").read_text()
sender = (JAVA / "org/telegram/messenger/SendMessagesHelper.java").read_text()
chat = (JAVA / "org/telegram/ui/ChatActivity.java").read_text()
utils = (JAVA / "org/telegram/ui/Components/Reactions/ReactionsUtils.java").read_text()
select = method(domain, "public boolean selectReaction(")
send = method(sender, "public void sendReaction(")
# Execute the actual UI guard and deferred-menu branch; replace the Android-heavy
# paid/ordinary dispatch body at its boundary with a probe, not an imitation.
entry = method(chat, "public void selectReaction(View cell,")
entry = entry[:entry.index("        if (getMessagesController().isFrozen())")]
entry += "        dispatched++; if (visibleReaction.isStar) paidDispatched++;\n    }"
comparisons = "\n".join(method(utils, signature) for signature in (
    "public static boolean compare(TLRPC.Reaction reaction, ReactionsLayoutInBubble.VisibleReaction",
    "public static boolean compare(TLRPC.Reaction reaction, TLRPC.Reaction",
    "public static TLRPC.Reaction toTLReaction(",
))

fixture = r'''
import java.util.*;

class DeletedReactionsTest {
    static class TLRPC {
        static class Reaction {}
        static class TL_reactionEmoji extends Reaction { String emoticon; }
        static class TL_reactionCustomEmoji extends Reaction { long document_id; }
        static class TL_reactionPaid extends Reaction {}
        static class Peer { long id; Peer(long id) { this.id = id; } }
        static class ReactionCount { Reaction reaction; int count, chosen_order; boolean chosen; }
        static class TL_reactionCount extends ReactionCount {}
        static class TL_messagePeerReaction { Peer peer_id; Reaction reaction; }
        static class TL_messageReactions {
            boolean reactions_as_tags, can_see_list;
            ArrayList<ReactionCount> results = new ArrayList<>();
            ArrayList<TL_messagePeerReaction> recent_reactions = new ArrayList<>();
        }
        static class Forward { int saved_from_msg_id; }
        static class Message {
            TL_messageReactions reactions; long dialog_id = 123;
            boolean isThreadMessage; Forward fwd_from;
        }
        static class TL_messages_sendReaction {
            Peer peer; int msg_id, flags; boolean big, add_to_recent;
            ArrayList<Reaction> reaction = new ArrayList<>();
        }
        static class Updates {}
    }
    static class ReactionsLayoutInBubble {
        static class VisibleReaction {
            String emojicon; long documentId; boolean isStar;
            TLRPC.Reaction toTLReaction() { return ReactionsUtils.toTLReaction(this); }
        }
    }
    static class TextUtils {
        static boolean equals(String a, String b) { return Objects.equals(a, b); }
    }
    static class ReactionsUtils { __COMPARISONS__ }
    static class UserConfig {
        static UserConfig getInstance(int account) { return new UserConfig(); }
        long getClientUserId() { return 7; }
    }
    static class MessagesController {
        static final MessagesController instance = new MessagesController();
        int limit = 1, uniqueLimit = 20, updates;
        long sendAsDialog = Long.MIN_VALUE, sendAsPeer = 7;
        static MessagesController getInstance(int account) { return instance; }
        int getMaxUserReactionsCount() { return limit; }
        int getChatMaxUniqReactions(long dialog) { return uniqueLimit; }
        TLRPC.Peer getSendAsSelectedPeer(long dialog) {
            return new TLRPC.Peer(dialog == sendAsDialog ? sendAsPeer : 7);
        }
        TLRPC.Peer getInputPeer(long dialog) { return new TLRPC.Peer(dialog); }
        void processUpdates(TLRPC.Updates response, boolean difference) { updates++; }
    }
    static class MessageObject {
        int currentAccount, id = 42; boolean deleted, rustDeleted, reactionsChanged;
        TLRPC.Message messageOwner = new TLRPC.Message();
        int getId() { return id; }
        long getDialogId() { return messageOwner.dialog_id; }
        long getFromChatId() { return -456; }
        static long getDialogId(TLRPC.Message message) { return message.dialog_id; }
        static long getPeerId(TLRPC.Peer peer) { return peer.id; }
        boolean isFromGroup() { return true; }
        boolean isFromUser() { return false; }
        __SELECT__
    }
    static class BaseFragment {}
    static class MediaDataController {
        static final MediaDataController instance = new MediaDataController();
        ArrayList<TLRPC.Reaction> recentReactions = new ArrayList<>();
        static MediaDataController getInstance(int account) { return instance; }
    }
    static class AndroidUtilities { static void runOnUIThread(Runnable r) { r.run(); } }
    interface Reply { void run(Object response, Object error); }
    static class Sender {
        int currentAccount;
        ArrayList<TLRPC.TL_messages_sendReaction> requests = new ArrayList<>();
        MessagesController getMessagesController() { return MessagesController.instance; }
        Sender getConnectionsManager() { return this; }
        void sendRequest(TLRPC.TL_messages_sendReaction req, Reply reply) {
            requests.add(req); reply.run(new TLRPC.Updates(), null);
        }
        __SEND__
    }
    static class View {}
    static class ReactionsContainerLayout {}
    static class Chat {
        boolean schedule; Object scrimPopupWindow; int dispatched, paidDispatched, closed;
        Runnable deferred;
        boolean isInScheduleMode() { return schedule; }
        Chat getMessageMenuHelper() { return this; }
        boolean allowNewMessageMenu() { return true; }
        void runAfterMenuClosed(Runnable task) { deferred = task; }
        View findMessageCell(int id, boolean visible) { return null; }
        void closeMenu() { closed++; scrimPopupWindow = null; }
        __ENTRY__
        void tap(MessageObject message, ReactionsLayoutInBubble.VisibleReaction reaction) {
            selectReaction(null, message, null, null, 0, 0, reaction, false, false, true, false);
        }
    }
    static int checks;
    static void check(boolean condition, String reason) {
        checks++; if (!condition) throw new AssertionError(reason);
    }
    static ReactionsLayoutInBubble.VisibleReaction emoji(String text) {
        var r = new ReactionsLayoutInBubble.VisibleReaction(); r.emojicon = text; return r;
    }
    static ReactionsLayoutInBubble.VisibleReaction custom(long id) {
        var r = new ReactionsLayoutInBubble.VisibleReaction(); r.documentId = id; return r;
    }
    static TLRPC.ReactionCount row(TLRPC.Reaction reaction, int count, boolean chosen) {
        var r = new TLRPC.TL_reactionCount(); r.reaction = reaction; r.count = count; r.chosen = chosen;
        return r;
    }
    static void deletedDomain() {
        for (boolean retained : new boolean[]{false, true}) {
            MessageObject fresh = new MessageObject();
            fresh.rustDeleted = retained; fresh.deleted = !retained;
            for (int i = 0; i < 1000; i++)
                check(!fresh.selectReaction(emoji("👍"), i % 2 == 0, true), "deleted target accepted reaction");
            check(fresh.messageOwner.reactions == null && !fresh.reactionsChanged,
                    "deleted target allocated optimistic state");

            MessageObject existing = new MessageObject();
            existing.selectReaction(custom(99), false, false);
            var reactions = existing.messageOwner.reactions;
            var chosen = reactions.results.get(0);
            var recent = reactions.recent_reactions.get(0);
            var paid = row(new TLRPC.TL_reactionPaid(), 25, true);
            reactions.results.add(0, paid);
            existing.reactionsChanged = false;
            existing.rustDeleted = retained; existing.deleted = !retained;
            for (int i = 0; i < 1000; i++) {
                check(!existing.selectReaction(i % 2 == 0 ? custom(99) : emoji("👍"), i % 3 == 0, false),
                        "deleted target toggled/added reaction");
            }
            check(existing.messageOwner.reactions == reactions && reactions.results.equals(List.of(paid, chosen))
                            && chosen.count == 1 && chosen.chosen && chosen.chosen_order == 1
                            && paid.count == 25 && paid.chosen
                            && reactions.recent_reactions.equals(List.of(recent)) && !existing.reactionsChanged,
                    "deleted target changed existing/paid/recent state");
        }
        System.out.println("PASS deleted and retained targets: repeated taps leave null/existing/paid state unchanged");
    }
    static void ordinaryDomain() {
        var controller = MessagesController.instance;
        var a = emoji("👍"); var b = custom(99);
        MessageObject message = new MessageObject();
        // No loaded-message dictionary is provided: absence must not mean deletion.
        check(message.selectReaction(a, false, true), "ordinary add rejected");
        var reactions = message.messageOwner.reactions;
        var first = reactions.results.get(0);
        check(first.count == 1 && first.chosen && reactions.recent_reactions.size() == 1, "incorrect first add");
        check(message.selectReaction(a, true, false) && first.count == 1
                && reactions.recent_reactions.size() == 1, "big reaction duplicated chosen reaction");
        check(!message.selectReaction(a, false, true) && reactions.results.isEmpty()
                && reactions.recent_reactions.isEmpty(), "ordinary toggle did not remove");

        var paid = row(new TLRPC.TL_reactionPaid(), 25, true);
        reactions.results.add(paid);
        var foreign = new TLRPC.TL_messagePeerReaction();
        foreign.peer_id = new TLRPC.Peer(88); foreign.reaction = a.toTLReaction();
        reactions.recent_reactions.add(foreign);
        var otherCount = row(a.toTLReaction(), 4, false);
        reactions.results.add(otherCount);
        for (int i = 0; i < 1000; i++) {
            var chosen = i % 2 == 0 ? a : b;
            check(message.selectReaction(chosen, false, false), "replacement rejected");
            check(reactions.recent_reactions.size() == 2 && reactions.recent_reactions.contains(foreign),
                    "replacement accumulated self rows or removed another user's reaction");
            check(ReactionsUtils.compare(reactions.recent_reactions.get(0).reaction, chosen), "wrong recent reaction");
            check(otherCount.count == (i % 2 == 0 ? 5 : 4), "another user's aggregate count changed");
            check(paid.count == 25 && paid.chosen && reactions.results.contains(paid), "paid row evicted");
        }
        check(!message.selectReaction(b, false, false) && reactions.recent_reactions.equals(List.of(foreign))
                && reactions.results.equals(List.of(paid, otherCount)), "toggle left stale recent/count rows");

        controller.limit = 2;
        MessageObject multi = new MessageObject();
        multi.selectReaction(a, false, false); multi.selectReaction(b, false, false);
        multi.selectReaction(emoji("🔥"), false, false);
        check(multi.messageOwner.reactions.results.size() == 2 && multi.messageOwner.reactions.recent_reactions.size() == 2
                && multi.messageOwner.reactions.results.stream().noneMatch(r -> ReactionsUtils.compare(r.reaction, a)),
                "multi-reaction limit failed to evict oldest choice");
        controller.limit = 1;
        controller.uniqueLimit = 1;
        MessageObject capped = new MessageObject();
        capped.messageOwner.reactions = new TLRPC.TL_messageReactions();
        capped.messageOwner.reactions.results.add(row(a.toTLReaction(), 4, false));
        check(!capped.selectReaction(b, false, false) && capped.messageOwner.reactions.results.size() == 1,
                "chat unique reaction limit changed");
        controller.uniqueLimit = 20;
        System.out.println("PASS ordinary/custom toggle, big, 1000 replacements, paid rows, other users and reaction limits");
    }
    static void outgoing() {
        Sender sender = new Sender();
        var reaction = custom(99); var visible = new ArrayList<>(List.of(reaction, emoji("👍")));
        int[] callbacks = {0}; Runnable callback = () -> callbacks[0]++;
        for (boolean retained : new boolean[]{false, true}) {
            MessageObject deleted = new MessageObject(); deleted.rustDeleted = retained; deleted.deleted = !retained;
            for (int i = 0; i < 100; i++) sender.sendReaction(deleted, visible, reaction, true, true, new BaseFragment(), callback);
        }
        check(sender.requests.isEmpty() && MediaDataController.instance.recentReactions.isEmpty()
                && callbacks[0] == 0 && MessagesController.instance.updates == 0,
                "deleted send reached RPC/recent-history/callback boundaries");
        sender.sendReaction(null, visible, reaction, true, true, new BaseFragment(), callback);
        sender.sendReaction(new MessageObject(), visible, reaction, true, true, null, callback);
        check(sender.requests.isEmpty(), "null input guard regressed");
        MessageObject message = new MessageObject();
        sender.sendReaction(message, visible, reaction, true, true, new BaseFragment(), callback);
        var req = sender.requests.get(0);
        check(req.msg_id == 42 && req.peer.id == 123 && req.big && req.flags == 3 && req.add_to_recent
                && req.reaction.size() == 2 && ReactionsUtils.compare(req.reaction.get(0), reaction)
                && ReactionsUtils.compare(req.reaction.get(1), emoji("👍"))
                && callbacks[0] == 1 && MediaDataController.instance.recentReactions.size() == 1,
                "ordinary outgoing payload/history/callback changed");
        message.messageOwner.isThreadMessage = true;
        message.messageOwner.fwd_from = new TLRPC.Forward(); message.messageOwner.fwd_from.saved_from_msg_id = 91;
        sender.sendReaction(message, new ArrayList<>(), null, false, false, new BaseFragment(), null);
        req = sender.requests.get(1);
        check(req.msg_id == 91 && req.peer.id == -456 && req.reaction.isEmpty() && req.flags == 0,
                "thread routing or clear-reaction request changed");
        System.out.println("PASS deleted outgoing suppression; live payload, history, callback, thread routing and clearing");
    }
    static void sendAsDomain() {
        var controller = MessagesController.instance;
        var a = emoji("👍"); var b = custom(99);
        for (boolean thread : new boolean[]{false, true}) {
            for (int limit : new int[]{1, 2}) {
                MessageObject message = new MessageObject();
                message.messageOwner.dialog_id = -123;
                message.messageOwner.isThreadMessage = thread;
                if (thread) message.messageOwner.fwd_from = new TLRPC.Forward();
                controller.limit = limit;
                controller.sendAsDialog = thread ? -456 : -123;
                controller.sendAsPeer = -900;
                var reactions = message.messageOwner.reactions = new TLRPC.TL_messageReactions();
                reactions.can_see_list = true;
                var paid = row(new TLRPC.TL_reactionPaid(), 25, true);
                reactions.results.add(paid);
                var foreign = new TLRPC.TL_messagePeerReaction();
                foreign.peer_id = new TLRPC.Peer(7); foreign.reaction = a.toTLReaction();
                var foreignCount = row(a.toTLReaction(), 4, false);
                reactions.recent_reactions.add(foreign);
                reactions.results.add(foreignCount);
                var paidRecent = new TLRPC.TL_messagePeerReaction();
                paidRecent.peer_id = new TLRPC.Peer(-900); paidRecent.reaction = paid.reaction;
                reactions.recent_reactions.add(paidRecent);
                for (int i = 0; i < 1000; i++) {
                    var chosen = i % 2 == 0 ? a : b;
                    check(message.selectReaction(chosen, false, false), "send-as replacement rejected");
                    check(reactions.recent_reactions.get(0).peer_id.id == -900,
                            "send-as used dialog identity instead of thread source");
                    check(reactions.recent_reactions.contains(foreign)
                                    && reactions.recent_reactions.contains(paidRecent),
                            "send-as removed another peer or paid reaction");
                    if (limit == 1) {
                        check(reactions.recent_reactions.size() == 3,
                                "send-as replacement accumulated recent rows");
                        check(foreignCount.count == (i % 2 == 0 ? 5 : 4),
                                "send-as changed another peer aggregate");
                    } else {
                        check(!message.selectReaction(chosen, false, false), "send-as toggle rejected");
                        check(reactions.recent_reactions.equals(List.of(foreign, paidRecent)),
                                "send-as toggle left stale recent rows");
                        check(foreignCount.count == 4, "send-as toggle changed foreign count");
                    }
                    check(paid.count == 25 && paid.chosen, "send-as changed paid count");
                }
                if (limit == 1) {
                    check(!message.selectReaction(b, false, false), "send-as final toggle rejected");
                }
                check(reactions.recent_reactions.equals(List.of(foreign, paidRecent))
                                && reactions.results.equals(List.of(paid, foreignCount)),
                        "send-as cleanup changed foreign or paid rows");
            }
        }
        controller.limit = 1;
        controller.sendAsDialog = Long.MIN_VALUE;
        controller.sendAsPeer = 7;
        System.out.println("PASS send-as channel and thread identity, replacement, toggle, foreign and paid preservation");
    }
    static void entry() {
        var star = new ReactionsLayoutInBubble.VisibleReaction(); star.isStar = true;
        for (var reaction : List.of(emoji("👍"), custom(99), star)) {
            Chat chat = new Chat(); MessageObject message = new MessageObject();
            chat.tap(null, reaction); chat.schedule = true; chat.tap(message, reaction);
            check(chat.dispatched == 0, "null/scheduled UI target reached dispatch");
            chat.schedule = false;
            for (boolean retained : new boolean[]{false, true}) {
                message.deleted = !retained; message.rustDeleted = retained; chat.scrimPopupWindow = new Object();
                chat.tap(message, reaction);
                check(chat.dispatched == 0 && chat.deferred == null && chat.closed == 0,
                        "deleted UI target reached menu/paid/ordinary dispatch");
            }
            message.deleted = message.rustDeleted = false; chat.scrimPopupWindow = null;
            chat.tap(message, reaction);
            check(chat.dispatched == 1 && chat.paidDispatched == (reaction.isStar ? 1 : 0),
                    "live ordinary/paid UI entry blocked");
        }
        Chat deferred = new Chat(); MessageObject message = new MessageObject();
        deferred.scrimPopupWindow = new Object(); deferred.tap(message, emoji("👍"));
        check(deferred.deferred != null && deferred.closed == 1 && deferred.dispatched == 0, "menu deferral changed");
        message.rustDeleted = true; deferred.deferred.run();
        check(deferred.dispatched == 0, "deferred menu reaction ignored intervening deletion");
        System.out.println("PASS UI null/schedule/deleted guards, live paid entry and deletion during menu deferral");
    }
    public static void main(String[] args) {
        deletedDomain(); ordinaryDomain(); sendAsDomain(); outgoing(); entry();
        System.out.println("PASS " + checks + " assertions over extracted production Java");
    }
}
'''
fixture = (fixture.replace("__COMPARISONS__", comparisons).replace("__SELECT__", select)
           .replace("__SEND__", send).replace("__ENTRY__", entry))
with tempfile.TemporaryDirectory(prefix="deleted-reactions-") as directory:
    path = Path(directory) / "DeletedReactionsTest.java"
    path.write_text(fixture, encoding="utf-8")
    subprocess.run(["java", "-ea", "-Dfile.encoding=UTF-8", str(path)], check=True)
