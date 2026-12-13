#!/usr/bin/env python3
"""Compare the Stage 2 JNI bridge with the checked-in Java fallbacks on the host."""

import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'TMessagesProj/src/main/java'
APP = JAVA / 'org/telegram/messenger'
CORE = JAVA / 'me/s0nd3r/rustgram'
TMP = Path('/data/data/com.termux/files/usr/tmp/opencode')


def section(source, start, end):
    first = source.index(start)
    return source[first:source.index(end, first)]


def harness():
    emoji = (APP / 'Emoji.java').read_text(encoding='utf-8')
    locale = (APP / 'LocaleController.java').read_text(encoding='utf-8')
    zalgo = (CORE / 'utils/RustZalgoFilter.java').read_text(encoding='utf-8')
    # Compile the production dispatch and a second copy with just its JNI branch removed.
    parser = section(emoji, '    public static ArrayList<EmojiSpanRange> parseEmojis(CharSequence cs,',
                     '    public static CharSequence replaceEmoji(')
    dispatch = section(parser, '        RustUnicodeStage.EmojiResult', '        long buf =')
    return '''
import java.util.*;
import org.telegram.messenger.EmojiData;
import me.s0nd3r.rustgram.core.RustUnicodeStage;
public class UnicodeHost {
    static class FileLog { static void e(Exception e) { throw new AssertionError(e); } }
    HashMap<String, String> ruTranslitChars, translitChars;
''' + section(emoji, '    public static class EmojiSpanRange', '    public static boolean fullyConsists') + parser + \
        parser.replace(dispatch, '').replace('parseEmojis(', 'referenceEmojis(', 1) + \
        section(locale, '    public String getTranslitString(String src, boolean ru,', '    abstract public static class PluralRules') + \
        section(zalgo, '    private static final char REPLACEMENT', '    private RustZalgoFilter()') + \
        zalgo[zalgo.index('    private static String filterEnabled(String text)'):zalgo.rindex('}')] + TESTS


TESTS = r'''
    static int fallbacks, emojiCases, translitCases, zalgoCases;
    static void check(boolean ok, String kind, String s) {
        if (!ok) throw new AssertionError(kind + " UTF-16 " + Arrays.toString(s.chars().toArray()));
    }
    static void emoji(String s) {
        int[] a = {3}, b = {3};
        var expected = referenceEmojis(s, a);
        // Broken surrogate sequences can yield overlapping Java spans. The bridge
        // rejects these and production dispatch must preserve the fallback result.
        boolean overlap = false;
        for (int i = 1; i < expected.size(); i++)
            overlap |= expected.get(i).start < expected.get(i - 1).end;
        check(RustUnicodeStage.parseEmojis(s).nativeAvailable == !overlap, "emoji JNI status", s);
        if (overlap) fallbacks++;
        var actual = parseEmojis(s, b);
        check(a[0] == b[0] && expected.size() == actual.size(), "emoji count", s);
        for (int i = 0; i < expected.size(); i++) {
            var x = expected.get(i);
            var y = actual.get(i);
            check(x.start == y.start && x.end == y.end && x.code.toString().contentEquals(y.code),
                  "emoji span/code " + i, s);
        }
        emojiCases++;
    }
    void translit(String s) {
        for (int flags = 0; flags < 4; flags++) {
            boolean ru = (flags & 1) != 0, english = (flags & 2) != 0;
            String expected = getTranslitStringJava(s, ru, english);
            var actual = RustUnicodeStage.transliterate(s, ru, english);
            boolean legacyCase = english && s != null && s.chars().anyMatch(c -> !Character.isDefined(c));
            check(actual.nativeAvailable == !legacyCase, "translit JNI status " + flags, s);
            String result = actual.nativeAvailable ? actual.value : getTranslitString(s, ru, english);
            check(Objects.equals(expected, result), "translit " + flags, s);
            translitCases++;
        }
    }
    static void zalgo(String s) {
        var expected = findReplacementRanges(s);
        var actual = RustUnicodeStage.findZalgoRanges(s);
        check(actual.nativeAvailable, "Zalgo JNI unavailable", s);
        var ranges = toRanges(actual.ranges);
        check(ranges.size() == (expected == null ? 0 : expected.size()), "Zalgo count", s);
        for (int i = 0; i < ranges.size(); i++)
            check(Arrays.equals(expected.get(i), ranges.get(i)), "Zalgo range", s);
        check(filterEnabled(s, expected).equals(filterEnabled(s)), "Zalgo text", s);
        zalgoCases++;
    }
    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        UnicodeHost host = new UnicodeHost();
        host.translit(null);
        for (String s : new String[]{"", "abc123", "ЙХЩъё", "İẞœї", "Й\ua7e2щ", " ,.'&-/", "\ud800x\udfff",
                "1️⃣#️⃣*️⃣", "1️", "❤️‍🔥", "👍🏽 👨‍👩‍👧‍👦\n🇺🇸", "😀\ud83c", "🏴\udb40\udc67\udb40",
                "A\u0301\u0302B\u0301\u0302\u0303\u202e", "😀\u05b0\u0301\u05b0\u2069",
                "\u1734".repeat(5) + "x", "😀" + Character.toString(0x1d167).repeat(5)}) {
            emoji(s); host.translit(s); zalgo(s);
        }
        for (String[] page : EmojiData.data) for (String s : page) emoji(s);
        for (int c = 0; c <= 0xffff; c++) {
            String s = String.valueOf((char)c);
            host.translit(s);
            if (c >= 0x203c && c <= 0x3299 || c == 169 || c == 174) emoji(s);
        }
        for (String lang : new String[]{"tr", "az", "lt"}) {
            Locale.setDefault(Locale.forLanguageTag(lang));
            for (String s : new String[]{"İ", "И", "Ì", "Í", "Ĩ"}) {
                check(Objects.equals(host.getTranslitStringJava(s, true, true),
                                     host.getTranslitString(s, true, true)), "locale " + lang, s);
            }
        }
        Locale.setDefault(Locale.ROOT);
        for (int cp = 0x300; cp <= Character.MAX_CODE_POINT; cp++) {
            int type = Character.getType(cp);
            if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                    || type == Character.FORMAT || type == Character.COMBINING_SPACING_MARK) {
                String mark = Character.toString(cp);
                zalgo("😀" + mark.repeat(4));
                zalgo(mark.repeat(5) + "x");
            }
        }
        Random rng = new Random(202602);
        String[] parts = {"😀", "1", "#", "\ufe0f", "\ufe00", "\u20e3", "\u200d", "🏽", "❤", "♀",
                          "🇺", "🇸", "\ud83c", "\udc00", "x", " ", "\u0301", "\u202e", "\u05b0"};
        for (int i = 0; i < 3000; i++) {
            StringBuilder s = new StringBuilder();
            for (int j = 0; j < 12; j++) s.append(parts[rng.nextInt(parts.length)]);
            emoji(s.toString()); zalgo(s.toString());
        }
        System.out.printf("Stage 2 JNI passed: emoji=%d (fallback=%d) translit=%d Zalgo=%d%n", emojiCases, fallbacks, translitCases, zalgoCases);
    }
}
'''


def main():
    with tempfile.TemporaryDirectory(prefix='rustgram-stage2-', dir=TMP if TMP.is_dir() else None) as tmp:
        work = Path(tmp)
        source = ROOT / 'rustgram-core/src/text_unicode_stage.rs'
        manifest = work / 'Cargo.toml'
        manifest.write_text(f'''[package]
name = "rustgram-stage2-jni-test"
version = "0.1.0"
edition = "2021"
[lib]
path = "{source}"
crate-type = ["cdylib"]
[dependencies]
jni = {{ version = "0.21", default-features = false }}
''', encoding='utf-8')
        target = Path(os.environ.get('CARGO_TARGET_DIR', ROOT / 'rustgram-core/target')).resolve()
        for action in ('test', 'build'):
            subprocess.run(['cargo', action, '--offline', '--manifest-path', manifest, '--target-dir', target],
                           cwd=ROOT, check=True)
        (work / 'librustgram_core.so').symlink_to(target / 'debug/librustgram_stage2_jni_test.so')
        test = work / 'UnicodeHost.java'
        test.write_text(harness(), encoding='utf-8')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', work, CORE / 'core/RustUnicodeStage.java',
                        APP / 'EmojiData.java', test], check=True)
        subprocess.run(['java', f'-Djava.library.path={work}', '-cp', work, 'UnicodeHost'], check=True)


if __name__ == '__main__':
    main()
