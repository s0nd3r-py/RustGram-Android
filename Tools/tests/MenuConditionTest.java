package me.s0nd3r.rustgram.plugins;

public final class MenuConditionTest {
    private static boolean visible(String condition) {
        return MenuCondition.accepts(condition, 2, -12345678901L, 9);
    }

    public static void main(String[] args) {
        assert visible(null) && visible("   ");
        assert visible("chat != null && user == null && encryptedChat == null");
        assert visible("chat.id == 12345678901 && message.id == 9 && account == 2");
        assert visible("!user && (userId == 42 || dialog_id == -12345678901)");
        assert visible("false && false || true");
        assert MenuCondition.accepts("user.id == 23 && !chat && !message", 0, 23, 0);
        assert MenuCondition.accepts("message_id == null && user == null", 0, 0, 0);
        for (String invalid : new String[] {"chat == null", "user", "userId == -12345678901",
                "chat.id == 1", "false || true && false", "(true", "true)", "true || unsupported",
                "message.id == 9 + 1", "dialog_id == 9223372036854775808", "chat.id == -",
                "chat.id == ", "chat.foo", "((((((((((true))))))))))", "true" + " ".repeat(177)}) {
            assert !visible(invalid) : invalid;
        }
        System.out.println("Plugin menu visibility checks passed");
    }
}
