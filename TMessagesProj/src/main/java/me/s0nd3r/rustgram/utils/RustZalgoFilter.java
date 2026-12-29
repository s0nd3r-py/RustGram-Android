package me.s0nd3r.rustgram.utils;

import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;

import java.util.ArrayList;

import me.s0nd3r.rustgram.core.RustUnicodeStage;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;

/**
 * Strips abusive stacked combining diacritics (Zalgo text) and stray directional overrides
 * while preserving legitimate Unicode scripts.
 */
public final class RustZalgoFilter {
    private static final char REPLACEMENT = '\u2060';
    private static final int MAX_ALLOWED_ZALGO_MARKS = 2;
    private static final int MAX_ALLOWED_SCRIPT_MARKS = 4;

    private RustZalgoFilter() {
    }

    public static boolean canFilter(CharSequence text) {
        if (!CherrygramCoreConfig.INSTANCE.getFilterZalgo() || TextUtils.isEmpty(text) || !hasPotentialZalgo(text)) {
            return false;
        }
        RustUnicodeStage.RangeResult nativeResult = RustUnicodeStage.findZalgoRanges(text.toString());
        if (nativeResult.nativeAvailable) {
            return nativeResult.ranges.length > 0;
        }
        return findReplacementRanges(text) != null;
    }

    private static boolean hasPotentialZalgo(CharSequence text) {
        final int len = text.length();
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) >= 0x0300) {
                return true;
            }
        }
        return false;
    }

    public static CharSequence filterSpannable(CharSequence text) {
        if (!CherrygramCoreConfig.INSTANCE.getFilterZalgo() || TextUtils.isEmpty(text) || !hasPotentialZalgo(text)) {
            return text;
        }
        RustUnicodeStage.RangeResult nativeResult = RustUnicodeStage.findZalgoRanges(text.toString());
        ArrayList<int[]> ranges;
        if (nativeResult.nativeAvailable) {
            if (nativeResult.ranges.length == 0) {
                return text;
            }
            ranges = toRanges(nativeResult.ranges);
        } else {
            ranges = findReplacementRanges(text);
        }
        if (ranges == null || ranges.isEmpty()) {
            return text;
        }
        if (!(text instanceof Spannable s)) {
            return filterEnabled(text.toString(), ranges);
        }
        final Spannable filtered = new SpannableString(filterEnabled(s.toString(), ranges));
        final Object[] spans = s.getSpans(0, s.length(), Object.class);
        for (Object span : spans) {
            int start = Math.max(0, Math.min(s.getSpanStart(span), filtered.length()));
            int end = Math.max(start, Math.min(s.getSpanEnd(span), filtered.length()));
            filtered.setSpan(span, start, end, s.getSpanFlags(span));
        }
        return filtered;
    }

    public static String filter(CharSequence text) {
        return text == null ? null : filter(text.toString());
    }

    public static String filter(String text) {
        if (!CherrygramCoreConfig.INSTANCE.getFilterZalgo() || TextUtils.isEmpty(text)) {
            return text;
        }
        return filterEnabled(text);
    }

    private static String filterEnabled(String text) {
        RustUnicodeStage.RangeResult nativeResult = RustUnicodeStage.findZalgoRanges(text);
        if (nativeResult.nativeAvailable) {
            return nativeResult.ranges.length == 0 ? text : filterEnabled(text, toRanges(nativeResult.ranges));
        }
        return filterEnabled(text, findReplacementRanges(text));
    }

    private static String filterEnabled(String text, ArrayList<int[]> ranges) {
        if (ranges == null) {
            return text;
        }
        StringBuilder output = new StringBuilder(text.length());
        int lastEnd = 0;
        for (int[] range : ranges) {
            output.append(text, lastEnd, range[0]);
            for (int k = 0; k < range[1] - range[0]; k++) {
                output.append(REPLACEMENT);
            }
            lastEnd = range[1];
        }
        return output.append(text, lastEnd, text.length()).toString();
    }

    private static ArrayList<int[]> toRanges(int[] encoded) {
        ArrayList<int[]> ranges = new ArrayList<>(encoded.length / 2);
        for (int i = 0; i < encoded.length; i += 2) {
            ranges.add(new int[]{encoded[i], encoded[i + 1]});
        }
        return ranges;
    }

    private static ArrayList<int[]> findReplacementRanges(CharSequence text) {
        final int len = text.length();
        boolean hasHigh = false;
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            if (ch >= 0x0300) {
                hasHigh = true;
                break;
            }
        }
        if (!hasHigh) {
            return null;
        }
        ArrayList<int[]> ranges = null;
        int markStart = -1;
        int markLen = 0;
        int maxAllowed = MAX_ALLOWED_SCRIPT_MARKS;

        for (int i = 0; i < len; ) {
            int cp = Character.codePointAt(text, i);
            int cc = Character.charCount(cp);
            int allowed = getAllowedMarksPerSequence(cp);
            if (allowed > 0) {
                if (markStart < 0) {
                    markStart = i;
                    markLen = 0;
                    maxAllowed = allowed;
                } else {
                    maxAllowed = Math.min(maxAllowed, allowed);
                }
                markLen++;
            } else {
                if (markStart >= 0 && markLen > maxAllowed) {
                    ranges = addRange(ranges, markStart, i);
                }
                markStart = -1;
                markLen = 0;
                maxAllowed = MAX_ALLOWED_SCRIPT_MARKS;
                if (isDirectionControl(cp)) {
                    ranges = addRange(ranges, i, i + cc);
                }
            }
            i += cc;
        }
        if (markStart >= 0 && markLen > maxAllowed) {
            ranges = addRange(ranges, markStart, len);
        }
        return ranges;
    }

    private static ArrayList<int[]> addRange(ArrayList<int[]> ranges, int start, int end) {
        if (ranges == null) {
            ranges = new ArrayList<>();
        }
        ranges.add(new int[]{start, end});
        return ranges;
    }

    private static int getAllowedMarksPerSequence(int codePoint) {
        if (codePoint < 0x0300) {
            return 0;
        }
        int type = Character.getType(codePoint);
        if (type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK) {
            return 0;
        }
        return isZalgoMarkRange(codePoint) ? MAX_ALLOWED_ZALGO_MARKS : MAX_ALLOWED_SCRIPT_MARKS;
    }

    private static boolean isZalgoMarkRange(int codePoint) {
        return (codePoint >= 0x0300 && codePoint <= 0x036F)
                || (codePoint >= 0x1AB0 && codePoint <= 0x1AFF)
                || (codePoint >= 0x1DC0 && codePoint <= 0x1DFF)
                || (codePoint >= 0x20D0 && codePoint <= 0x20FF)
                || (codePoint >= 0xFE20 && codePoint <= 0xFE2F);
    }

    private static boolean isDirectionControl(int codePoint) {
        return codePoint == 0x061C
                || codePoint == 0x200E
                || codePoint == 0x200F
                || (codePoint >= 0x202A && codePoint <= 0x202E)
                || (codePoint >= 0x2066 && codePoint <= 0x2069);
    }
}
