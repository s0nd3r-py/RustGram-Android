package me.s0nd3r.rustgram.core;

/**
 * One JNI gateway for the Stage 2 Unicode batch operations.
 *
 * <p>All native methods consume a caller-owned UTF-16 snapshot.  A null native
 * result means the gateway failed and callers must use their Java reference
 * implementation before changing spans or other state.</p>
 */
public final class RustUnicodeStage {
    private static volatile boolean nativeLoaded;

    private RustUnicodeStage() {
    }

    public static final class TranslitResult {
        public final boolean nativeAvailable;
        public final String value;

        private TranslitResult(boolean nativeAvailable, String value) {
            this.nativeAvailable = nativeAvailable;
            this.value = value;
        }
    }

    public static final class EmojiResult {
        public final boolean nativeAvailable;
        /** Flat UTF-16 pairs: start, end, start, end, ... */
        public final int[] ranges;
        public final String[] codes;
        public final boolean resetCounter;
        public final int emojiOnly;

        private EmojiResult(boolean nativeAvailable, int[] ranges, String[] codes, int counter) {
            this.nativeAvailable = nativeAvailable;
            this.ranges = ranges;
            this.codes = codes;
            this.resetCounter = counter < 0;
            this.emojiOnly = Math.max(0, counter);
        }
    }

    public static final class RangeResult {
        public final boolean nativeAvailable;
        /** Flat UTF-16 pairs: start, end, start, end, ... */
        public final int[] ranges;

        private RangeResult(boolean nativeAvailable, int[] ranges) {
            this.nativeAvailable = nativeAvailable;
            this.ranges = ranges;
        }
    }

    public static TranslitResult transliterate(String source, boolean ru, boolean onlyEnglish) {
        if (source == null) {
            return new TranslitResult(true, null);
        }
        // LocaleController uses the default locale for case conversion. Rust
        // uses Unicode default casing, so keep locale-specific rules in Java.
        if (onlyEnglish) {
            String language = java.util.Locale.getDefault().getLanguage();
            if ("tr".equals(language) || "az".equals(language) || "lt".equals(language)) {
                return new TranslitResult(false, null);
            }
            // Rust may know a newer case pair than the platform (e.g. U+A7E2).
            // LocaleController lowercases one UTF-16 unit at a time.
            for (int i = 0; i < source.length(); i++) {
                char unit = source.charAt(i);
                if (unit >= 128 && !Character.isDefined(unit)) {
                    return new TranslitResult(false, null);
                }
            }
        }
        if (!ensureNativeLoaded()) {
            return new TranslitResult(false, null);
        }
        try {
            char[] encoded = nativeTransliterate(source.toCharArray(), ru, onlyEnglish);
            if (encoded == null || encoded.length == 0) {
                return new TranslitResult(false, null);
            }
            if (encoded[0] == 0) {
                return new TranslitResult(true, null);
            }
            if (encoded[0] != 1) {
                return new TranslitResult(false, null);
            }
            return new TranslitResult(true, new String(encoded, 1, encoded.length - 1));
        } catch (Throwable ignored) {
            return new TranslitResult(false, null);
        }
    }

    public static EmojiResult parseEmojis(String source) {
        if (source == null || source.length() == 0) {
            return new EmojiResult(true, new int[0], new String[0], 0);
        }
        if (!ensureNativeLoaded()) {
            return new EmojiResult(false, null, null, 0);
        }
        try {
            int[] data = nativeParseEmojis(source.toCharArray());
            if (data == null || data.length < 2 || data[0] < -1 || data[0] > source.length()
                    || data[1] < 0 || data[1] > (data.length - 2) / 3) {
                return new EmojiResult(false, null, null, 0);
            }
            int[] ranges = new int[2 * data[1]];
            String[] codes = new String[data[1]];
            int cursor = 2;
            for (int i = 0; i < codes.length; i++) {
                if (data.length - cursor < 3) {
                    return new EmojiResult(false, null, null, 0);
                }
                ranges[2 * i] = data[cursor++];
                ranges[2 * i + 1] = data[cursor++];
                int length = data[cursor++];
                if (length < 0 || length > data.length - cursor || length > source.length()) {
                    return new EmojiResult(false, null, null, 0);
                }
                char[] code = new char[length];
                for (int j = 0; j < length; j++) {
                    int unit = data[cursor++];
                    if ((char) unit != unit) {
                        return new EmojiResult(false, null, null, 0);
                    }
                    code[j] = (char) unit;
                }
                codes[i] = new String(code);
            }
            if (cursor != data.length || !validEncodedRanges(ranges, source.length())) {
                return new EmojiResult(false, null, null, 0);
            }
            return new EmojiResult(true, ranges, codes, data[0]);
        } catch (Throwable ignored) {
            return new EmojiResult(false, null, null, 0);
        }
    }

    public static RangeResult findZalgoRanges(String source) {
        if (source == null || source.length() == 0) {
            return new RangeResult(true, new int[0]);
        }
        if (!ensureNativeLoaded()) {
            return new RangeResult(false, null);
        }
        try {
            // Classify with the platform Unicode version. Keep one slot per UTF-16 unit
            // so the native scanner can return indices directly into the original text.
            char[] classes = null;
            for (int i = 0; i < source.length(); ) {
                int cp = source.codePointAt(i);
                int width = Character.charCount(cp);
                if (cp >= 0x0300) {
                    int type = Character.getType(cp);
                    if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) {
                        if (classes == null) classes = new char[source.length()];
                        classes[i] = source.charAt(i);
                        if (width == 2) classes[i + 1] = source.charAt(i + 1);
                    } else if (cp == 0x061C || cp == 0x200E || cp == 0x200F
                            || (cp >= 0x202A && cp <= 0x202E) || (cp >= 0x2066 && cp <= 0x2069)) {
                        if (classes == null) classes = new char[source.length()];
                        classes[i] = (char) cp;
                    }
                }
                i += width;
            }
            if (classes == null) return new RangeResult(true, new int[0]);
            int[] ranges = nativeFindZalgoRanges(classes);
            if (!validEncodedRanges(ranges, source.length())) {
                return new RangeResult(false, null);
            }
            return new RangeResult(true, ranges);
        } catch (Throwable ignored) {
            return new RangeResult(false, null);
        }
    }

    private static boolean ensureNativeLoaded() {
        if (nativeLoaded) {
            return true;
        }
        synchronized (RustUnicodeStage.class) {
            if (nativeLoaded) {
                return true;
            }
            try {
                System.loadLibrary("rustgram_core");
                nativeLoaded = true;
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static boolean validEncodedRanges(int[] encoded, int textLength) {
        if (encoded == null || (encoded.length & 1) != 0) {
            return false;
        }
        int previousEnd = 0;
        for (int i = 0; i < encoded.length; i += 2) {
            int start = encoded[i];
            int end = encoded[i + 1];
            if (start < 0 || end < start || end > textLength || start < previousEnd) {
                return false;
            }
            previousEnd = end;
        }
        return true;
    }

    private static native char[] nativeTransliterate(char[] source, boolean ru, boolean onlyEnglish);

    private static native int[] nativeParseEmojis(char[] source);

    private static native int[] nativeFindZalgoRanges(char[] source);
}
