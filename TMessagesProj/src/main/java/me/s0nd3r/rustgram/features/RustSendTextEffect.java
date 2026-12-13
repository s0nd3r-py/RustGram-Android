package me.s0nd3r.rustgram.features;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

/** One bounded sequence per account; full text is sent first and journaled before edits. */
public final class RustSendTextEffect {
    private static final Session[] active = new Session[UserConfig.MAX_ACCOUNT_COUNT];
    private static final long[] lastStart = new long[UserConfig.MAX_ACCOUNT_COUNT];
    private static final boolean[] hasStarted = new boolean[UserConfig.MAX_ACCOUNT_COUNT];
    private static final long EDIT_DELAY = 2000L;
    private RustSendTextEffect() {}

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("rustgram_pending_text_effects", Context.MODE_PRIVATE);
    }
    private static String key(int account) { return Long.toString(UserConfig.getInstance(account).getClientUserId()); }

    public static void start(int account, TLRPC.Message message, int style) {
        if (style < 1 || style > 10 || RustChatEffectsConfig.sendStyle() == 0 || message == null
                || message.id <= 0 || message.dialog_id <= 0 || message.message == null
                || message.message.isEmpty() || message.message.length() > 512
                || message.entities != null && !message.entities.isEmpty() || active[account] != null
                || message.media != null && !(message.media instanceof TLRPC.TL_messageMediaEmpty)
                || message.quick_reply_shortcut_id != 0 || message.ttl_period != 0
                || ApplicationLoader.mainInterfacePaused
                || !RustTypingEffect.motionAllowed(ApplicationLoader.applicationContext)
                || hasStarted[account] && SystemClock.elapsedRealtime() - lastStart[account] < 15000L
                || prefs().contains(key(account))) return;
        Session session = new Session(account, message.dialog_id, message.id, message.message, style);
        JSONObject entry = new JSONObject();
        try {
            entry.put("peer", session.peer).put("id", session.id).put("text", session.text);
        } catch (Exception ignored) { return; }
        // Persist recovery before the first edit. A failed journal leaves the original untouched.
        active[account] = session;
        session.requesting = true;
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            boolean saved = prefs().edit().putString(Long.toString(session.userId), entry.toString()).commit();
            session.journalDurable = saved;
            AndroidUtilities.runOnUIThread(() -> {
                if (session.cancelled) return;
                session.requesting = false;
                // commit() updates SharedPreferences memory even if the disk write fails.
                if (!saved) { session.clear(); return; }
                session.journalReady = true;
                hasStarted[account] = true;
                lastStart[account] = SystemClock.elapsedRealtime();
                AndroidUtilities.runOnUIThread(session.next, session.finish ? 0 : EDIT_DELAY);
            });
        });
    }

    public static void recover(int account) {
        if (active[account] != null || !UserConfig.getInstance(account).isClientActivated()) return;
        String saved = prefs().getString(key(account), null);
        if (saved == null) return;
        try {
            JSONObject entry = new JSONObject(saved);
            Session session = new Session(account, entry.getLong("peer"), entry.getInt("id"), entry.getString("text"), 0);
            session.journalDurable = true;
            active[account] = session;
            session.finish = true;
            session.checkBeforeRestore();
        } catch (Exception ignored) { prefs().edit().remove(key(account)).apply(); }
    }

    public static void finish(int account) {
        Session session = active[account];
        if (session == null || session.pendingEdit != null) return;
        session.finish = true;
        AndroidUtilities.cancelRunOnUIThread(session.next);
        // Respect a pending server FLOOD_WAIT, including when the app is paused.
        if (!session.requesting) AndroidUtilities.runOnUIThread(session.next, session.delay());
    }

    public static void cleanup(int account) {
        Session session = active[account];
        if (session != null) {
            session.cancelled = true;
            AndroidUtilities.cancelRunOnUIThread(session.next);
            if (session.requestId != 0) ConnectionsManager.getInstance(account).cancelRequest(session.requestId, true);
            org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> prefs().edit()
                    .remove(Long.toString(session.userId)).remove("wait_" + session.userId).commit());
        }
        active[account] = null;
        hasStarted[account] = false;
    }

    /** Explicit user edits take ownership; never overwrite them with the original. */
    public static String originalText(int account, long peer, int id) {
        Session session = active[account];
        if (session != null && session.peer == peer && session.id == id) return session.text;
        String saved = prefs().getString(key(account), null);
        if (saved != null) try {
            JSONObject entry = new JSONObject(saved);
            if (entry.getLong("peer") == peer && entry.getInt("id") == id) return entry.getString("text");
        } catch (Exception ignored) {}
        return null;
    }

    /** Stop animation, but retain recovery until the server accepts the explicit edit. */
    public static UserEdit userEditing(int account, long peer, int id) {
        Session session = active[account];
        if (session == null) {
            String saved = prefs().getString(key(account), null);
            if (saved != null) try {
                JSONObject entry = new JSONObject(saved);
                if (entry.getLong("peer") == peer && entry.getInt("id") == id) {
                    active[account] = session = new Session(account, peer, id, entry.getString("text"), 0);
                    session.journalDurable = true;
                }
            } catch (Exception ignored) {}
        }
        if (session == null || session.peer != peer || session.id != id
                || session.userId != UserConfig.getInstance(account).getClientUserId()) return null;
        session.cancelled = true;
        UserEdit edit = new UserEdit(session);
        session.pendingEdit = edit;
        AndroidUtilities.cancelRunOnUIThread(session.next);
        if (session.requestId != 0) ConnectionsManager.getInstance(account).cancelRequest(session.requestId, true);
        return edit;
    }

    public static final class UserEdit {
        private final Session session;
        private volatile boolean completed;

        private UserEdit(Session session) { this.session = session; }

        public boolean isPending() {
            return !completed && session.pendingEdit == this && active[session.account] == session
                    && UserConfig.getInstance(session.account).getClientUserId() == session.userId;
        }

        /** Called on UI after the explicit edit response; never touches the editor. */
        public void complete(boolean accepted, String error) {
            if (completed) return;
            completed = true;
            // Serialize behind a possibly outstanding journal commit from start().
            org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> AndroidUtilities.runOnUIThread(() -> {
                if (active[session.account] != session || session.pendingEdit != this
                        || UserConfig.getInstance(session.account).getClientUserId() != session.userId) return;
                session.pendingEdit = null;
                if (accepted) {
                    session.clear();
                } else {
                    if (!session.journalDurable) {
                        session.clear();
                        return;
                    }
                    // Keep the old session cancelled: its in-flight edit callback may
                    // still arrive after cancellation and must not mutate recovery.
                    Session recovery = new Session(session.account, session.peer, session.id, session.text, 0);
                    recovery.journalDurable = true;
                    recovery.finish = true;
                    active[session.account] = recovery;
                    if (error != null && error.startsWith("FLOOD_WAIT_")) recovery.waitForFlood(error);
                    else recovery.checkBeforeRestore();
                }
            }));
        }
    }

    private static final class Session {
        final int account, id, style;
        final long peer, userId;
        final String text;
        long notBefore;
        boolean journalReady;
        volatile boolean journalDurable;
        int frame, requestId;
        boolean finish, requesting, cancelled;
        volatile UserEdit pendingEdit;
        final Runnable next = this::send;

        Session(int account, long peer, int id, String text, int style) {
            this.account = account; this.peer = peer; this.id = id; this.text = text; this.style = style;
            userId = UserConfig.getInstance(account).getClientUserId();
            notBefore = prefs().getLong("wait_" + userId, 0);
        }

        long delay() { return Math.max(0L, notBefore - System.currentTimeMillis()); }

        void clear() {
            prefs().edit().remove(Long.toString(userId)).remove("wait_" + userId).apply();
            active[account] = null;
        }

        void checkBeforeRestore() {
            // Another Telegram client may have edited or deleted this message while RustGram was closed.
            if (delay() > 0) {
                AndroidUtilities.runOnUIThread(next, delay());
                return;
            }
            TLRPC.TL_messages_getMessages req = new TLRPC.TL_messages_getMessages();
            req.id.add(id);
            requesting = true;
            requestId = ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                requesting = false;
                requestId = 0;
                if (cancelled || UserConfig.getInstance(account).getClientUserId() != userId) return;
                if (error != null && error.text != null && error.text.startsWith("FLOOD_WAIT_")) {
                    waitForFlood(error.text);
                    return;
                }
                if (error != null || !(response instanceof TLRPC.messages_Messages)) { active[account] = null; return; }
                TLRPC.Message current = null;
                for (TLRPC.Message message : ((TLRPC.messages_Messages) response).messages) {
                    if (message.id == id) current = message;
                }
                if (current == null || current instanceof TLRPC.TL_messageEmpty || text.equals(current.message)) { clear(); return; }
                boolean owned = false;
                for (int s = 1; s <= RustTextFrames.STYLES; s++) {
                    for (int f = 0; f < RustTextFrames.TRANSIENT_FRAMES; f++) {
                        owned |= RustTextFrames.frame(text, s, f).equals(current.message);
                        owned |= RustTextFrames.legacyFrame(text, s, f).equals(current.message);
                    }
                }
                if (owned && (current.entities == null || current.entities.isEmpty())) { journalReady = true; send(); }
                else clear();
            }), ConnectionsManager.RequestFlagFailOnServerErrors);
        }

        void send() {
            if (cancelled || requesting || UserConfig.getInstance(account).getClientUserId() != userId) return;
            if (!journalReady) { checkBeforeRestore(); return; }
            if (delay() > 0) { AndroidUtilities.runOnUIThread(next, delay()); return; }
            finish |= frame >= RustTextFrames.TRANSIENT_FRAMES || RustChatEffectsConfig.sendStyle() == 0
                    || ApplicationLoader.mainInterfacePaused || !RustTypingEffect.motionAllowed(ApplicationLoader.applicationContext);
            final boolean finalFrame = finish;
            TLRPC.TL_messages_editMessage req = new TLRPC.TL_messages_editMessage();
            req.peer = MessagesController.getInstance(account).getInputPeer(peer);
            req.id = id;
            req.flags |= 2048;
            req.message = finalFrame ? text : RustTextFrames.frame(text, style, frame);
            req.no_webpage = true;
            requesting = true;
            requestId = ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                requesting = false;
                requestId = 0;
                if (cancelled || UserConfig.getInstance(account).getClientUserId() != userId) return;
                if (error == null || "MESSAGE_NOT_MODIFIED".equals(error.text)) {
                    if (response instanceof TLRPC.Updates) org.telegram.messenger.Utilities.stageQueue.postRunnable(
                            () -> MessagesController.getInstance(account).processUpdates((TLRPC.Updates) response, false));
                    if (finalFrame) {
                        clear();
                    } else {
                        frame++;
                        AndroidUtilities.runOnUIThread(next, finish ? 0 : EDIT_DELAY);
                    }
                } else {
                    finish = true;
                    if ("MESSAGE_ID_INVALID".equals(error.text) || "MESSAGE_EDIT_TIME_EXPIRED".equals(error.text)
                            || "CHAT_WRITE_FORBIDDEN".equals(error.text)) {
                        clear();
                    } else if (error.text != null && error.text.startsWith("FLOOD_WAIT_")) {
                        waitForFlood(error.text);
                    } else if (!finalFrame) {
                        AndroidUtilities.runOnUIThread(next, EDIT_DELAY);
                    } else {
                        // Keep the journal for the next foreground recovery, without a retry loop.
                        active[account] = null;
                    }
                }
            }), ConnectionsManager.RequestFlagFailOnServerErrors);
        }

        void waitForFlood(String error) {
            long seconds = org.telegram.messenger.Utilities.parseInt(error);
            notBefore = System.currentTimeMillis() + Math.max(EDIT_DELAY, seconds * 1000L + 1000L);
            prefs().edit().putLong("wait_" + userId, notBefore).apply();
            AndroidUtilities.runOnUIThread(next, delay());
        }
    }
}
