#!/usr/bin/env python3
"""Verify the native unified theme picker and its horizontal preview bindings.

The Android UI itself is exercised by Tools/style-device/stress.py on the AVD.
This test guards the production row wiring, item ordering, real Telegram preview
cell, selection and animated emoji path, so the earlier standalone Rust row
cannot silently return.
"""

from pathlib import Path


JAVA = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java'


def method(source, signature):
    start = source.index(signature)
    brace = source.index('{', start)
    depth = 0
    for index in range(brace, len(source)):
        depth += (source[index] == '{') - (source[index] == '}')
        if depth == 0:
            return source[start:index + 1]
    raise ValueError(signature)


theme_activity = (JAVA / 'org/telegram/ui/ThemeActivity.java').read_text()
preview_cell = (JAVA / 'org/telegram/ui/DefaultThemesPreviewCell.java').read_text()
small_preview = (JAVA / 'org/telegram/ui/Components/ThemeSmallPreviewView.java').read_text()
accent_cell = (JAVA / 'me/s0nd3r/rustgram/core/RustThemeAccentsCell.java').read_text()
chat_sheet = (JAVA / 'org/telegram/ui/Components/ChatThemeBottomSheet.java').read_text()

# A single native row owns all built-in, imported, Rust and cloud theme previews.
assert 'rustPresetsRow' not in theme_activity
assert 'TYPE_RUST_PRESETS' not in theme_activity
assert 'RustThemePresetsRowCell' not in theme_activity
assert 'themeListRow2 = rowCount++' in theme_activity
assert 'position == themeListRow2' in theme_activity
assert 'return TYPE_DEFAULT_THEMES_PREVIEW;' in theme_activity
assert 'new DefaultThemesPreviewCell(mContext, ThemeActivity.this, currentType, defaultThemes, darkThemes,' in ' '.join(theme_activity.split())

# Horizontal gestures beginning on the actual preview strip stay with the strip.
touch_routing = method(theme_activity, 'public boolean onInterceptTouchEvent(MotionEvent e)')
assert 'child instanceof DefaultThemesPreviewCell' in touch_routing
assert '((DefaultThemesPreviewCell) child).isOverStrip(downY - child.getY())' in touch_routing
assert 'dx > slop && dx > dy' in touch_routing
assert 'if (dy > slop) startedOnStrip = false;' in touch_routing
assert 'return super.onInterceptTouchEvent(e);' in touch_routing
assert 'public boolean isOverStrip(float y)' in preview_cell

# Use Telegram's native horizontal list and preview cell for all item kinds.
assert 'new ChatThemeBottomSheet.Adapter(' in preview_cell
enabled = method(preview_cell, 'public boolean isEnabled(RecyclerView.ViewHolder holder)')
assert 'return true;' in enabled
assert 'new ThemeSmallPreviewView' in chat_sheet
unified = method(preview_cell, 'private boolean refreshUnifiedPreviews(')
assert 'items.addAll(lightStock);' in unified
assert 'items.addAll(lightPresets);' in unified
assert 'items.addAll(darkStock);' in unified
assert 'items.addAll(darkPresets);' in unified
assert 'if (!HOME_EMOJI.equals(item.chatTheme.getEmoticon())) items.add(item);' in unified
assert 'items.addAll(stockItems.subList(builtStock.size(), stockItems.size()));' in unified
assert 'adapter.setItems(items);' in unified

# Local themes and palette entries acquire Telegram's animated emoji document.
local_item = method(preview_cell, 'private static EmojiThemes createPreview(')
assert 'preview.emoji = emoji;' in local_item
assert 'TLRPC.ChatTheme.ofEmoticon(emoji)' in local_item
assert 'preview.items.add(item);' in local_item
select = method(preview_cell, 'private void selectLocalTheme(LocalThemeItem item, View view, long request)')
assert 'playEmoji(view);' in select
assert 'RustThemeController.applyColorScheme(item.presetId, parentFragment, view, true);' in select
assert 'RustThemePreview.load(info, () -> {' in select
assert 'cell.selectionRequest != request' in select
assert '!cell.adapter.items.contains(item)' in select
assert '!info.themeLoaded || !info.previewParsed' in select
assert 'cell.applyLoadedLocalTheme(item, null);' in select
apply = method(preview_cell, 'private void applyLoadedLocalTheme(')
assert 'if (view != null) {' in apply and 'playEmoji(view);' in apply
assert 'Theme.switchThemeWithReveal(info, false, -1, view);' in apply
play = method(preview_cell, 'private void playEmoji(View view)')
assert 'child.cancelAnimation();' in play
assert 'playEmojiAnimation();' in play
bind = method(small_preview, 'public void setItem(ChatThemeBottomSheet.ChatThemeItem item, long parentDialogId, boolean animated)')
assert 'item.chatTheme.getEmojiAnimatedSticker()' in bind
assert 'ImageLocation.getForDocument(document)' in bind
assert 'Emoji.getEmojiDrawable(item.chatTheme.getEmoticon())' in bind
animated = method(small_preview, 'public void playEmojiAnimation()')
assert 'getLottieAnimation()' in animated and '.start();' in animated
detached = method(small_preview, 'protected void onDetachedFromWindow()')
assert 'getLottieAnimation().stop();' in detached

# The custom palette swatches remain in the same theme section with named choices.
assert 'QUICK_ACCENTS' in accent_cell
assert 'getItemCount() { return QUICK_ACCENTS.length; }' in accent_cell
assert 'setContentDescription(' in accent_cell
assert 'onDetachedFromWindow()' in accent_cell

print('Unified theme picker row, native animated previews, selection and scroll routing passed')
