package me.s0nd3r.rustgram.plugins;

/** Data-only subset of menu conditions. Never evaluate code or reflect into Android from a plugin. */
final class MenuCondition {
    private final String text;
    private final int account;
    private final long peer;
    private final int message;
    private int pos;
    private boolean valid = true;

    private MenuCondition(String text, int account, long peer, int message) {
        this.text = text;
        this.account = account;
        this.peer = peer;
        this.message = message;
    }

    static boolean accepts(String condition, int account, long peer, int message) {
        if (condition == null || condition.isEmpty()) return true;
        if (condition.length() > 180) return false;
        MenuCondition reader = new MenuCondition(condition, account, peer, message);
        reader.spaces();
        if (reader.pos == condition.length()) return true;
        boolean result = reader.expression(0);
        reader.spaces();
        return reader.valid && reader.pos == condition.length() && result;
    }

    private void spaces() {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
    }

    private boolean take(String token) {
        spaces();
        if (!text.startsWith(token, pos)) return false;
        pos += token.length();
        return true;
    }

    private boolean invalid() {
        valid = false;
        return false;
    }

    // Parse both sides even when short-circuiting would yield true. Unsupported syntax fails closed.
    private boolean expression(int depth) {
        boolean value = and(depth);
        while (valid && take("||")) value |= and(depth);
        return value;
    }

    private boolean and(int depth) {
        boolean value = term(depth);
        while (valid && take("&&")) value &= term(depth);
        return value;
    }

    private boolean term(int depth) {
        if (depth > 8) return invalid();
        if (take("!")) return !term(depth + 1);
        if (take("(")) {
            boolean value = expression(depth + 1);
            if (!take(")")) return invalid();
            return value;
        }
        if (take("true")) return true;
        if (take("false")) return false;
        boolean exists;
        Long number = null;
        if (take("account")) { exists = true; number = (long) account; }
        else if (take("dialog_id")) { exists = peer != 0; number = peer; }
        else if (take("message_id") || take("message.id")) { exists = message != 0; number = (long) message; }
        else if (take("userId") || take("user.id")) { exists = peer > 0; number = peer; }
        else if (take("chatId") || take("chat.id")) { exists = peer < 0; number = -peer; }
        else if (take("message")) exists = message != 0;
        else if (take("chat")) exists = peer < 0;
        else if (take("user")) exists = peer > 0;
        else if (take("encryptedChat")) exists = false;
        else return invalid();
        boolean equal = take("==");
        if (!equal && !take("!=")) return exists;
        if (take("null")) return equal != exists;
        if (number == null) return invalid();
        spaces();
        int start = pos;
        if (text.startsWith("-", pos)) pos++;
        while (pos < text.length() && Character.isDigit(text.charAt(pos))) pos++;
        try {
            long expected = Long.parseLong(text.substring(start, pos));
            return equal == (exists && number == expected);
        } catch (NumberFormatException e) {
            return invalid();
        }
    }
}
