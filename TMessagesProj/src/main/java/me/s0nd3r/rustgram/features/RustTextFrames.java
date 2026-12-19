package me.s0nd3r.rustgram.features;

import java.util.ArrayList;

/** Bounded text-only animation frames. The final frame is always the exact input. */
public final class RustTextFrames {
    public static final int STYLES = 10;
    public static final int TRANSIENT_FRAMES = 3;
    private static final String[][] ACCENTS = {
            {" ·", " •", " ·"}, {" .", " ·", " ."}, {" ◦", " ○", " ◦"},
            {" ▏", " ▎", " ▏"}, {" ♡", " ♥", " ♡"}, {" ✧", " ✦", " ✧"},
            {" ◜", " ◝", " ◞"}, {" ∘", " °", " ∘"}, {" ⋅", " ∙", " ⋅"},
            {" ‹", " «", " ‹"}
    };
    private RustTextFrames() {}

    public static String frame(String text, int style, int index) {
        if (style < 1 || style > STYLES || index >= TRANSIENT_FRAMES || index < 0 || text.isEmpty()) return text;
        // Keep the complete message readable. Only a small suffix changes; never scramble,
        // truncate or reverse the recipient's text to imitate a frame animation.
        return text + ACCENTS[style - 1][index];
    }

    /** Recognize pending edits from Build 132 when recovering after an app update. */
    public static String legacyFrame(String text, int style, int index) {
        if (style < 1 || style > STYLES || index >= TRANSIENT_FRAMES || index < 0 || text.isEmpty()) return text;
        ArrayList<String> glyphs = glyphs(text);
        int count = glyphs.size();
        int revealed = Math.max(1, (count * (index + 1) + 3) / 4);
        String prefix = join(glyphs, 0, revealed);
        switch (style) {
            case 1: return prefix + " ▍"; // Typewriter
            case 2: return prefix + (index % 2 == 0 ? " …" : " ·"); // Fade/reveal
            case 3: return join(glyphs, count - revealed, count) + " ◂"; // Reverse reveal
            case 4: return "「" + prefix + "」"; // Terminal
            case 5: return new String[]{"♡ ", "♥ ", "♡ "}[index] + text; // Heartbeat
            case 6: return new String[]{"✦ ", "✧ ", "✦ "}[index] + text; // Sparkle
            case 7: return new String[]{"· ", "• ", "● "}[index] + prefix; // Orbit
            case 8: return "[" + prefix + "]"; // Focus
            case 9: {
                StringBuilder out = new StringBuilder();
                for (int i = 0; i < count; i++) out.append((i + index) % 4 == 0 ? "░" : glyphs.get(i));
                return out.toString(); // Glitch, without corrupting individual glyphs
            }
            case 10: return "▸ " + prefix + " ◂"; // Spotlight
            default: return text;
        }
    }

    private static String join(ArrayList<String> list, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; i++) out.append(list.get(i));
        return out.toString();
    }

    // Preserve combining marks, emoji modifiers, ZWJ families and flag pairs.
    static ArrayList<String> glyphs(String text) {
        ArrayList<String> out = new ArrayList<>();
        int start = 0, previous = -1, regionalCount = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            int type = Character.getType(cp);
            boolean regional = cp >= 0x1F1E6 && cp <= 0x1F1FF;
            boolean extension = type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK || cp == 0x200D || previous == 0x200D
                    || cp >= 0x1F3FB && cp <= 0x1F3FF || cp >= 0xE0020 && cp <= 0xE007F
                    || cp == '\n' && previous == '\r' || regional && regionalCount % 2 == 1;
            if (i > start && !extension) {
                out.add(text.substring(start, i));
                start = i;
            }
            regionalCount = regional ? regionalCount + 1 : 0;
            previous = cp;
            i += Character.charCount(cp);
        }
        if (start < text.length()) out.add(text.substring(start));
        return out;
    }
}
