package uz.unnarsx.cherrygram.core.updater;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.Theme;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rich formatter for RustGram release changelogs (GitHub Releases Markdown + safe HTML).
 * Supports headings, bold, italic, strikethrough, inline monospace code, custom hex colors
 * ({@code <font color="#RRGGBB">}, {@code <color=#RRGGBB>}, {@code <span style="color:#RRGGBB">}),
 * markdown links ({@code [title](url)}), auto-linked URLs, and @mentions.
 */
public final class ChangelogRichFormatter {

    private static final Pattern COLOR_TAG_PATTERN = Pattern.compile(
            "<(?:font\\s+color=[\"']?(#[0-9a-fA-F]{6,8})[\"']?|color=(#[0-9a-fA-F]{6,8})|span\\s+style=[\"'][^\"']*color\\s*:\\s*(#[0-9a-fA-F]{6,8})[^\"']*[\"'])\\s*>(.*?)</(?:font|color|span)>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern HTML_BOLD_PATTERN = Pattern.compile("<b>(.*?)</b>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_ITALIC_PATTERN = Pattern.compile("<i>(.*?)</i>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_STRIKE_PATTERN = Pattern.compile("<s>(.*?)</s>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_CODE_PATTERN = Pattern.compile("<code>(.*?)</code>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_LINK_PATTERN = Pattern.compile("<a\\s+href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern MD_LINK_PATTERN = Pattern.compile("\\[([^\\]\\n]+)\\]\\((https?://[^)\\s]+|tg://[^)\\s]+)\\)");
    private static final Pattern MD_CODE_PATTERN = Pattern.compile("`([^`\\n]+)`");
    private static final Pattern MD_BOLD_PATTERN = Pattern.compile("\\*\\*([^\\*\\n]+?)\\*\\*|__([^_\\n]+?)__");
    private static final Pattern MD_ITALIC_PATTERN = Pattern.compile("(?<!\\*)\\*([^\\*\\n]+?)\\*(?!\\*)|(?<![A-Za-z0-9_])_([^_\\n]+?)_(?![A-Za-z0-9_])");
    private static final Pattern MD_STRIKE_PATTERN = Pattern.compile("~~([^~\\n]+?)~~");
    private static final Pattern AUTO_URL_PATTERN = Pattern.compile("(?<![\\w\"'>/])(https?://[^\\s<>()]+|tg://[^\\s<>()]+)");
    private static final Pattern MENTION_PATTERN = Pattern.compile("(?<![A-Za-z0-9_./])@([A-Za-z][A-Za-z0-9_]{4,31})");
    private static final Pattern PR_REF_PATTERN = Pattern.compile("(?<![\\w])(#\\d{1,6})(?![\\w])");

    private ChangelogRichFormatter() {
    }

    public static CharSequence format(String raw, Context context, Theme.ResourcesProvider resourcesProvider) {
        if (TextUtils.isEmpty(raw)) {
            return "";
        }
        int accentColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader, resourcesProvider);
        int linkColor = Theme.getColor(Theme.key_dialogTextLink, resourcesProvider);
        int textColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider);
        int secondaryColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourcesProvider);
        int codeBgColor = ColorUtils.setAlphaComponent(textColor, Theme.isCurrentThemeDark() ? 28 : 18);

        String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);
        SpannableStringBuilder result = new SpannableStringBuilder();

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();

            if (trimmed.equals("---") || trimmed.equals("***") || trimmed.equals("___")) {
                if (result.length() > 0 && result.charAt(result.length() - 1) != '\n') {
                    result.append('\n');
                }
                int divStart = result.length();
                result.append("──────────────────");
                result.setSpan(new ForegroundColorSpan(ColorUtils.setAlphaComponent(secondaryColor, 90)),
                        divStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (i < lines.length - 1) {
                    result.append('\n');
                }
                continue;
            }

            int lineStart = result.length();
            int headingLevel = 0;
            String content = line;
            if (trimmed.startsWith("### ")) {
                headingLevel = 3;
                content = trimmed.substring(4);
            } else if (trimmed.startsWith("## ")) {
                headingLevel = 2;
                content = trimmed.substring(3);
            } else if (trimmed.startsWith("# ")) {
                headingLevel = 1;
                content = trimmed.substring(2);
            } else if (trimmed.startsWith("> ")) {
                int qStart = result.length();
                result.append("▎ ");
                result.setSpan(new ForegroundColorSpan(accentColor), qStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                content = trimmed.substring(2);
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                int indent = leadingSpaces(line);
                if (indent >= 2) {
                    result.append("   ");
                }
                int bStart = result.length();
                result.append("• ");
                result.setSpan(new ForegroundColorSpan(accentColor), bStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                result.setSpan(new StyleSpan(Typeface.BOLD), bStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                content = trimmed.substring(2);
            }

            SpannableStringBuilder lineSb = new SpannableStringBuilder(content);
            applyInlineFormatting(lineSb, context, accentColor, linkColor, codeBgColor);
            result.append(lineSb);

            if (headingLevel > 0 && result.length() > lineStart) {
                float size = headingLevel == 1 ? 1.24f : (headingLevel == 2 ? 1.14f : 1.06f);
                result.setSpan(new RelativeSizeSpan(size), lineStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                result.setSpan(new StyleSpan(Typeface.BOLD), lineStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (!hasForegroundColor(result, lineStart, result.length())) {
                    result.setSpan(new ForegroundColorSpan(accentColor), lineStart, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            if (i < lines.length - 1) {
                result.append('\n');
            }
        }
        return result;
    }

    public static String toPlainText(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return "";
        }
        String s = raw.replace("\r\n", "\n").replace("\r", "\n");
        s = COLOR_TAG_PATTERN.matcher(s).replaceAll("$4");
        s = HTML_LINK_PATTERN.matcher(s).replaceAll("$2");
        s = HTML_BOLD_PATTERN.matcher(s).replaceAll("$1");
        s = HTML_ITALIC_PATTERN.matcher(s).replaceAll("$1");
        s = HTML_STRIKE_PATTERN.matcher(s).replaceAll("$1");
        s = HTML_CODE_PATTERN.matcher(s).replaceAll("$1");
        s = MD_LINK_PATTERN.matcher(s).replaceAll("$1");
        s = s.replaceAll("(?m)^#{1,6}\\s+", "");
        s = s.replaceAll("(?m)^[-*]\\s+", "• ");
        s = s.replace("**", "").replace("__", "").replace("~~", "").replace("`", "");
        return s.trim();
    }

    private static int leadingSpaces(String s) {
        int count = 0;
        while (count < s.length() && s.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    private static boolean hasForegroundColor(SpannableStringBuilder sb, int start, int end) {
        return sb.getSpans(start, end, ForegroundColorSpan.class).length > 0;
    }

    private static void applyInlineFormatting(
            SpannableStringBuilder sb,
            Context context,
            int accentColor,
            int linkColor,
            int codeBgColor
    ) {
        // 1. HTML color tags: <font color="#...">, <color=#...>, <span style="color:#...">
        replaceRegexWithSpan(sb, COLOR_TAG_PATTERN, 4, (m, out, start, end) -> {
            String hex = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
            Integer parsed = safeParseColor(hex);
            if (parsed != null) {
                out.setSpan(new ForegroundColorSpan(parsed), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        });

        // 2. HTML links: <a href="...">text</a>
        replaceRegexWithSpan(sb, HTML_LINK_PATTERN, 2, (m, out, start, end) -> {
            String url = m.group(1);
            if (!TextUtils.isEmpty(url)) {
                out.setSpan(new ChangelogLinkSpan(context, url, linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        });

        // 3. HTML style tags
        replaceRegexWithSpan(sb, HTML_BOLD_PATTERN, 1, (m, out, start, end) ->
                out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));
        replaceRegexWithSpan(sb, HTML_ITALIC_PATTERN, 1, (m, out, start, end) ->
                out.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));
        replaceRegexWithSpan(sb, HTML_STRIKE_PATTERN, 1, (m, out, start, end) ->
                out.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));
        replaceRegexWithSpan(sb, HTML_CODE_PATTERN, 1, (m, out, start, end) -> {
            out.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        });

        // 4. Markdown links: [label](url)
        replaceRegexWithSpan(sb, MD_LINK_PATTERN, 1, (m, out, start, end) -> {
            String url = m.group(2);
            if (!TextUtils.isEmpty(url)) {
                out.setSpan(new ChangelogLinkSpan(context, url, linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        });

        // 5. Markdown inline code: `code`
        replaceRegexWithSpan(sb, MD_CODE_PATTERN, 1, (m, out, start, end) -> {
            out.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (!hasForegroundColor(out, start, end)) {
                out.setSpan(new ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        });

        // 6. Markdown bold / italic / strikethrough
        replaceAltRegexWithSpan(sb, MD_BOLD_PATTERN, (out, start, end) ->
                out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));
        replaceAltRegexWithSpan(sb, MD_STRIKE_PATTERN, (out, start, end) ->
                out.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));
        replaceAltRegexWithSpan(sb, MD_ITALIC_PATTERN, (out, start, end) ->
                out.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE));

        // 7. Bare URLs (skip already linked spans)
        Matcher urlMatcher = AUTO_URL_PATTERN.matcher(sb);
        while (urlMatcher.find()) {
            int start = urlMatcher.start(1);
            int end = urlMatcher.end(1);
            if (end > start && sb.getSpans(start, end, ClickableSpan.class).length == 0) {
                String url = urlMatcher.group(1);
                sb.setSpan(new ChangelogLinkSpan(context, url, linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        // 8. @mentions -> https://t.me/<username>
        Matcher mentionMatcher = MENTION_PATTERN.matcher(sb);
        while (mentionMatcher.find()) {
            int start = mentionMatcher.start();
            int end = mentionMatcher.end();
            if (end > start && sb.getSpans(start, end, ClickableSpan.class).length == 0) {
                String username = mentionMatcher.group(1);
                sb.setSpan(new ChangelogLinkSpan(context, "https://t.me/" + username, linkColor),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        // 9. #PR references highlighted in accent color
        Matcher prMatcher = PR_REF_PATTERN.matcher(sb);
        while (prMatcher.find()) {
            int start = prMatcher.start(1);
            int end = prMatcher.end(1);
            if (end > start && sb.getSpans(start, end, ClickableSpan.class).length == 0
                    && !hasForegroundColor(sb, start, end)) {
                sb.setSpan(new ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    private interface SpanApplier {
        void apply(Matcher matcher, SpannableStringBuilder sb, int start, int end);
    }

    private interface SimpleSpanApplier {
        void apply(SpannableStringBuilder sb, int start, int end);
    }

    private static void replaceRegexWithSpan(SpannableStringBuilder sb, Pattern pattern, int contentGroup, SpanApplier applier) {
        int searchFrom = 0;
        while (searchFrom < sb.length()) {
            Matcher m = pattern.matcher(sb);
            if (!m.find(searchFrom)) {
                break;
            }
            int fullStart = m.start();
            int fullEnd = m.end();
            int innerStart = m.start(contentGroup);
            int innerEnd = m.end(contentGroup);
            if (innerStart < 0 || innerEnd < innerStart) {
                searchFrom = fullEnd;
                continue;
            }
            CharSequence inner = sb.subSequence(innerStart, innerEnd);
            sb.replace(fullStart, fullEnd, inner);
            int newEnd = fullStart + inner.length();
            applier.apply(m, sb, fullStart, newEnd);
            searchFrom = newEnd;
        }
    }

    private static void replaceAltRegexWithSpan(SpannableStringBuilder sb, Pattern pattern, SimpleSpanApplier applier) {
        int searchFrom = 0;
        while (searchFrom < sb.length()) {
            Matcher m = pattern.matcher(sb);
            if (!m.find(searchFrom)) {
                break;
            }
            int group = -1;
            for (int g = 1; g <= m.groupCount(); g++) {
                if (m.group(g) != null) {
                    group = g;
                    break;
                }
            }
            if (group < 0) {
                searchFrom = m.end();
                continue;
            }
            int fullStart = m.start();
            int fullEnd = m.end();
            int innerStart = m.start(group);
            int innerEnd = m.end(group);
            CharSequence inner = sb.subSequence(innerStart, innerEnd);
            sb.replace(fullStart, fullEnd, inner);
            int newEnd = fullStart + inner.length();
            applier.apply(sb, fullStart, newEnd);
            searchFrom = newEnd;
        }
    }

    private static Integer safeParseColor(String hex) {
        if (TextUtils.isEmpty(hex)) {
            return null;
        }
        try {
            return Color.parseColor(hex.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static final class ChangelogLinkSpan extends ClickableSpan {
        private final Context context;
        private final String url;
        private final int color;

        ChangelogLinkSpan(Context context, String url, int color) {
            this.context = context;
            this.url = url;
            this.color = color;
        }

        @Override
        public void onClick(@NonNull View widget) {
            Context ctx = context != null ? context : widget.getContext();
            if (ctx != null && !TextUtils.isEmpty(url)) {
                Browser.openUrl(ctx, url);
            }
        }

        @Override
        public void updateDrawState(@NonNull TextPaint ds) {
            ds.setColor(color);
            ds.setUnderlineText(false);
        }
    }
}
