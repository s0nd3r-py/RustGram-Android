import java.util.*;

/** Application scaffolding around predicates extracted from MessagesController. */
public final class DialogRulesCanonicalTest {
    // __CONSTANTS__
    static class TLRPC {
        static class Dialog { long id = -1; int folder_id, unread_count, unread_mentions_count; boolean unread_mark; }
        static class TL_dialogCommunity extends Dialog {}
        static class User { boolean bot, self, contact; }
        static class Chat { long id = 1; boolean forum, monoforum, megagroup, managed, community, collapsed, channel; }
    }
    static class ChatObject {
        static boolean canManageMonoForum(int account, TLRPC.Chat chat) { return chat.managed; }
        static boolean isMonoForum(TLRPC.Chat chat) { return chat != null && chat.monoforum; }
        static boolean isCommunity(TLRPC.Chat chat) { return chat.community; }
        static boolean isChatCollapsedInCommunity(int account, TLRPC.Chat chat) { return chat.collapsed; }
        static boolean isChannel(TLRPC.Chat chat) { return chat.channel; }
    }
    static class ContactsController { boolean isContact(long id) { return false; } }
    static class AccountInstance {
        final MessagesController controller = new MessagesController();
        MessagesController getMessagesController() { return controller; }
        ContactsController getContactsController() { return new ContactsController(); }
        int getCurrentAccount() { return 0; }
    }
    static class UnreadCounts { int unreadCount, mentionCount; }
    static class Topics {
        Object loaded;
        int[] counts = {0, 0};
        Object getTopics(long id) { return loaded; }
        int[] getForumUnreadCount(long id) { return counts; }
    }
    static class MessagesController {
        int currentAccount;
        boolean muted, news;
        TLRPC.Chat chat = new TLRPC.Chat();
        final Topics topicsController = new Topics();
        final UnreadCounts communityCounts = new UnreadCounts();
        boolean isNewsOnlyDialog(long id) { return news; }
        boolean isDialogMuted(long id, int topic) { return muted; }
        TLRPC.User getUser(long id) { return null; }
        TLRPC.Chat getChat(long id) { return chat; }
        int getDialogUnreadCount(TLRPC.Dialog d) { return d.unread_count; }
        UnreadCounts getCommunityUnreadCount(long id) { return communityCounts; }
        // __UNREAD__
    }
    static class Filter {
        int flags = DIALOG_FILTER_FLAG_GROUPS | DIALOG_FILTER_FLAG_EXCLUDE_READ;
        final List<Long> neverShow = new ArrayList<>(), alwaysShow = new ArrayList<>();
        // __FILTER__
    }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) {
        AccountInstance account = new AccountInstance();
        MessagesController mc = account.controller;
        Filter filter = new Filter();
        TLRPC.Dialog d = new TLRPC.Dialog();
        check(!filter.includesDialog(account, d.id, d, false), "read dialog admitted");
        check(filter.includesDialog(account, d.id, d, true), "retained read dialog dropped");
        filter.flags |= DIALOG_FILTER_FLAG_EXCLUDE_MUTED;
        mc.muted = true;
        check(!filter.includesDialog(account, d.id, d, true), "ignoreRead bypassed mute");
        mc.muted = false;
        d.folder_id = 1;
        filter.flags |= DIALOG_FILTER_FLAG_EXCLUDE_ARCHIVED;
        check(!filter.includesDialog(account, d.id, d, true), "ignoreRead bypassed archive");
        d.folder_id = 0;
        filter.alwaysShow.add(d.id);
        check(filter.includesDialog(account, d.id, d, false), "always-show lost precedence");
        filter.neverShow.add(d.id);
        check(!filter.includesDialog(account, d.id, d, true), "never-show lost precedence");
        filter.neverShow.clear(); filter.alwaysShow.clear();
        mc.news = true;
        filter.alwaysShow.add(d.id);
        check(!filter.includesDialog(account, d.id, d, true), "news-only bypassed exclusion");
        mc.news = false; filter.alwaysShow.clear();

        mc.chat.forum = true;
        d.unread_count = 2;
        check(filter.includesDialog(account, d.id, d, false), "unloaded topics lost dialog fallback");
        mc.topicsController.loaded = new Object();
        check(!filter.includesDialog(account, d.id, d, false), "loaded topic counters ignored");
        mc.topicsController.counts[1] = 1;
        check(filter.includesDialog(account, d.id, d, false), "forum topic mention dropped");
        mc.chat.monoforum = true; mc.chat.managed = true;
        check(!filter.includesDialog(account, d.id, d, false), "managed monoforum mention created badge");
        mc.topicsController.counts[0] = 1;
        check(filter.includesDialog(account, d.id, d, false), "monoforum unread topic dropped");
        mc.topicsController.counts[0] = 0;
        d.unread_mark = true;
        check(filter.includesDialog(account, d.id, d, false), "unread mark dropped");
        d.unread_mark = false;
        mc.topicsController.loaded = null;
        d.unread_count = 0; d.unread_mentions_count = 1;
        check(!filter.includesDialog(account, d.id, d, false), "unloaded monoforum mention created badge");

        // Community filters use the row's own counters before chats are grouped,
        // even though the list-level unread predicate uses aggregate counters.
        TLRPC.Dialog community = new TLRPC.TL_dialogCommunity();
        mc.communityCounts.unreadCount = 3;
        check(mc.isDialogUnreadForList(community), "community aggregate unread dropped");
        check(!filter.includesDialog(account, community.id, community, false), "community filter used aggregate counts");
        community.unread_mentions_count = 1;
        check(filter.includesDialog(account, community.id, community, false), "community row mention dropped");
        System.out.println("Canonical production dialog predicates passed: ignoreRead, precedence, forum/monoforum topics, community counters");
    }
}
