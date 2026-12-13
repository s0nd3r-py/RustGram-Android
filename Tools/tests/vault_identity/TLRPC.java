package org.telegram.tgnet;

import java.util.ArrayList;

// Synthetic TL payloads only, with distinct values for independent assertions.
public final class TLRPC {
    public static class TL_error {}
    public static class User { public long id = 11; public byte[] bytes = {17, 18}; }
    public static class Chat { public long id = 42; public byte[] bytes = {23, 24}; }
    public static class Message {
        public long dialog_id = 42;
        public int id = 7;
        public int date = 123;
        public String message = "after";
    }
    public static class Update { public Message message = new Message(); }
    public static class Updates extends TLObject {
        public ArrayList<Update> updates = new ArrayList<>();
        public ArrayList<User> users = new ArrayList<>();
        public ArrayList<Chat> chats = new ArrayList<>();
    }
    public static class TL_updates extends Updates {}
    public static class TL_updatesCombined extends Updates {}
    public static class TL_messages_deleteParticipantReaction extends TLMethod<Updates> {
        public Object peer;
        public Object participant;
        public int msg_id;
    }
}
