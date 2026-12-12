package me.s0nd3r.rustgram.core;

import org.telegram.messenger.MessageObject;

import java.util.ArrayList;
import java.util.HashSet;

/** Retains local sends when a history response replaces visible messages. */
public final class RustPendingMessages {
    private RustPendingMessages() { }

    public static ArrayList<MessageObject> retain(ArrayList<MessageObject> loaded,
                                                 ArrayList<MessageObject> visible,
                                                 long dialogId) {
        ArrayList<MessageObject> result = loaded;
        HashSet<Integer> ids = null;
        for (MessageObject message : visible) {
            if (message == null || message.isDateObject || message.getId() >= 0
                    || message.getDialogId() != dialogId || message.messageOwner.send_state == 0) {
                continue;
            }
            if (ids == null) {
                ids = new HashSet<>();
                for (MessageObject item : loaded) ids.add(item.getId());
            }
            if (!ids.add(message.getId())) continue;
            if (result == loaded) result = new ArrayList<>(loaded);
            int index = 0;
            while (index < result.size() && result.get(index).messageOwner.date > message.messageOwner.date) index++;
            result.add(index, message);
        }
        return result;
    }
}
