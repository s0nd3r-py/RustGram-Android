#!/usr/bin/env python3
"""Run with python3 Tools/tests/theme_scroll.py and JDK 17 in CI.

Replay single-pointer gestures over a clickable card/dot. Compile the picker
rows and click bindings, Telegram's attach and intercept methods and the vendored
RecyclerView interceptor. Model parent-first dispatch and click cancellation,
then query the bound controls' accessibility nodes before and after reuse.
Android click delivery, fling physics and navigation still need device verification.
"""

from pathlib import Path
import re
import subprocess
import tempfile
from xml.etree import ElementTree


JAVA = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java'
picker = (JAVA / 'org/telegram/ui/ThemeActivity.java').read_text()
telegram = (JAVA / 'org/telegram/ui/Components/RecyclerListView.java').read_text()
recycler = (JAVA / 'androidx/recyclerview/widget/RecyclerView.java').read_text()


def block(source, signature):
    start = source.index(signature)
    depth = 0
    for i in range(source.index('{', start), len(source)):
        depth += (source[i] == '{') - (source[i] == '}')
        if not depth:
            return source[start:i + 1]
    raise ValueError(signature)


adapter = block(picker, 'private class ListAdapter extends')
strip = (JAVA / 'org/telegram/ui/Cells/ThemesHorizontalListCell.java').read_text()
row = (JAVA / 'me/s0nd3r/rustgram/core/RustThemePresetsRowCell.java').read_text()
intercept = 'public boolean onInterceptTouchEvent(MotionEvent e)'
page = picker[picker.index('listView = new RecyclerListView('):picker.index('listView.setSections();')]
accents = block(row, 'private class AccentsAdapter extends RecyclerListView.SelectionAdapter')
swatch = block(row, 'private class AccentCircleView extends View')
stock_dot = block(picker, 'private static class InnerAccentView extends View')
stock_accents = block(picker, 'private class ThemeAccentsListAdapter extends')
card = block(strip, 'private class InnerThemeView extends FrameLayout')
paint = block(card, 'protected void onDraw(Canvas canvas)')
assert all(token not in paint for token in ('setLocalMatrix(', 'updateWallpaper(', 'new BitmapShader(', 'loadPreview('))
presets = block(strip, 'private class ThemesListAdapter extends RecyclerListView.SelectionAdapter')
palette = row[row.index('private static final int[] QUICK_ACCENTS'):row.index('private static final class PresetInfo')]
strings = {s.get('name'): s.text for s in ElementTree.parse(JAVA.parent / 'res/values/strings.xml').findall('string')}
node = 'public void onInitializeAccessibilityNodeInfo('
card_node = block(strip, node).replace('android.widget.RadioButton.class.getName()', 'RadioButton.class.getName()')
resources = sorted(set(re.findall(r'R\.string\.(\w+)', palette + accents + card_node)))
strip_gesture = block(strip, intercept).replace('android.view.ViewParent', 'View')
click = block(strip, 'setOnItemClickListener((view1, position) ->') + ');'
choice = block(row, 'public void selectTheme(')
selected = block(row, 'protected Theme.ThemeInfo getSelectedTheme()')
check = next(line for line in strip.splitlines() if 'button.setChecked(themeInfo == getSelectedTheme(), false);' in line)

source = r'''
import java.util.ArrayList;
@interface NonNull {}
class ViewConfiguration {
    static ViewConfiguration get(Object context) { return new ViewConfiguration(); }
    int getScaledTouchSlop() { return 8; }
}
class AccessibilityNodeInfo {
    static int ACTION_LONG_CLICK = 32;
    static class AccessibilityAction {
        static AccessibilityAction ACTION_CLICK;
        final int id;
        AccessibilityAction(int id, String text) { this.id = id; }
    }
    boolean hasOptions;
    void addAction(AccessibilityAction action) { if (action != null && action.id == ACTION_LONG_CLICK) hasOptions = true; }
    void setEnabled(boolean value) {}
    CharSequence text, role;
    boolean checkable, checked;
    void setText(CharSequence value) { text = value; }
    void setClassName(CharSequence value) { role = value; }
    void setCheckable(boolean value) { checkable = value; }
    void setChecked(boolean value) { checked = value; }
}
class View {
    View parent;
    CharSequence description;
    void setContentDescription(CharSequence value) { description = value; }
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {}
    java.util.function.Consumer<View> click;
    void setOnClickListener(java.util.function.Consumer<View> listener) { click = listener; }
    boolean enabled = true, disallowed, selected;
    boolean isSelected() { return selected; }
    void setSelected(boolean value) { selected = value; }
    int invalidations;
    void invalidate() { invalidations++; }
    boolean isShown() { return true; }
    protected void onAttachedToWindow() {}
    protected void onDetachedFromWindow() {}
    public boolean onTouchEvent(MotionEvent event) { return false; }
    int getLeft() { return 0; }
    int getRight() { return 76; }
    View getParent() { return parent; }
    void setEnabled(boolean value) { enabled = value; }
    boolean isEnabled() { return enabled; }
    void setAccessibilityDelegate(Object delegate) {}
    void requestDisallowInterceptTouchEvent(boolean value) {
        disallowed = value;
        if (parent != null) parent.requestDisallowInterceptTouchEvent(value);
    }
}
record MotionEvent(int action, int x, int y) {
    static final int ACTION_DOWN=0, ACTION_UP=1, ACTION_MOVE=2, ACTION_CANCEL=3,
                     ACTION_POINTER_DOWN=5, ACTION_POINTER_UP=6;
    int getActionMasked() { return action; }
    int getActionIndex() { return 0; }
    int getPointerId(int index) { return 0; }
    int findPointerIndex(int id) { return 0; }
    int getX() { return x; }
    int getY() { return y; }
    int getX(int i) { return x; }
    int getY(int i) { return y; }
}
class VelocityTracker {
    static VelocityTracker obtain() { return new VelocityTracker(); }
    void addMovement(MotionEvent e) {}
    void clear() {}
}
class ViewCompat { static final int SCROLL_AXIS_NONE=0, SCROLL_AXIS_HORIZONTAL=1, SCROLL_AXIS_VERTICAL=2; }
class Log { static void e(String tag, String message) { throw new AssertionError(message); } }
class RecyclerView extends View {
    static class ViewHolder {
        final int type;
        final View itemView;
        ViewHolder(int type, View itemView) { this.type = type; this.itemView = itemView; }
        int getItemViewType() { return type; }
    }
    record Layout(boolean canScrollHorizontally, boolean canScrollVertically) {}
    Layout mLayout;
    static final String TAG = "RecyclerView";
    static final int SCROLL_STATE_DRAGGING=1, SCROLL_STATE_SETTLING=2, TYPE_TOUCH=0, TYPE_NON_TOUCH=1;
    int mScrollState, mScrollPointerId, mInitialTouchX, mInitialTouchY, mLastTouchX, mLastTouchY;
    final int mTouchSlop = 8;
    int[] mNestedOffsets = new int[2];
    boolean mLayoutSuppressed, mIgnoreMotionEventTillDown;
    Object mInterceptingOnItemTouchListener;
    VelocityTracker mVelocityTracker;
    boolean findInterceptingOnItemTouchListener(MotionEvent e) { return false; }
    void setScrollState(int state) { mScrollState = state; }
    void onPointerUp(MotionEvent e) {}
    void startNestedScroll(int axis, int type) {}
    void stopNestedScroll(int type) {}
    void cancelScroll() { mScrollState = 0; }
    void onChildAttachedToWindow(View v) {}
    int getChildCount() { return 0; }
    View getChildAt(int i) { throw new AssertionError(); }
''' + block(recycler, intercept) + r'''
}
class RecyclerListView extends RecyclerView {
    abstract static class SelectionAdapter { abstract boolean isEnabled(ViewHolder holder); }
    interface Listener { boolean onInterceptTouchEvent(MotionEvent e); }
    Listener onInterceptTouchListener;
    Object adapter, accessibilityDelegate;
    ViewHolder holder;
    boolean accessibilityEnabled, disallowInterceptTouchEvents, scrolled;
    RecyclerListView(Object context) {}
    Object getAdapter() { return adapter; }
    ViewHolder findContainingViewHolder(View child) { return holder; }
    View findChildViewUnder(float x, float y) { return holder.itemView; }
    Integer getSelectorColor(int position) { return null; }
    boolean canScrollHorizontally(int direction) { return direction > 0 || scrolled; }
    void requestDisallowInterceptTouchEvent(View v, boolean value) {
        v.getParent().requestDisallowInterceptTouchEvent(value);
    }
''' + block(telegram, 'public void onChildAttachedToWindow(View child)') + block(telegram, intercept) + r'''
}
class RadioButton {
    private boolean checked;
    boolean isChecked() { return checked; }
    void setChecked(boolean value, boolean animate) { checked = value; }
}
class RustThemePresetsRowCell extends View {}
class Theme {
    static final int key_windowBackgroundWhiteBlueText = 0xff225588;
    static int getColor(int key) { return key; }
    static final ThemeInfo active = new ThemeInfo("Blue");
    static ThemeInfo getActiveTheme() { return active; }
    static ThemeInfo getCurrentTheme() { return active; }
    static ThemeInfo getCurrentNightTheme() { return null; }
    static class ThemeAccent { int id; ThemeAccent(int id) { this.id = id; } }
    static class ThemeInfo {
        ArrayList<ThemeAccent> themeAccents;
        ThemeAccent getAccent(boolean fallback) { return themeAccents.get(0); }
        String name;
        int currentAccentId;
        Object overrideWallpaper, info;
        boolean themeLoaded = true;
        ThemeInfo(String name) { this.name = name; }
        String getName() { return name; }
    }
}
class ThemeScroll extends RecyclerListView.SelectionAdapter {
    static class R { static class string {
''' + ''.join(f'    static final int {name} = {i};\n' for i, name in enumerate(resources, 1)) + r'''
    }}
    static class LocaleController {
        static String getString(int id) {
            return new String[] {''' + ','.join(f'"{strings[name]}"' for name in resources) + r'''}[id - 1];
        }
    }
    static class AndroidUtilities { static int dp(int x) { return x; } }
    static class Build {
        static class VERSION { static int SDK_INT = 35; }
        static class VERSION_CODES { static int LOLLIPOP = 21; }
    }
    static class TextUtils { static boolean isEmpty(String s) { return s == null || s.isEmpty(); } }
    static class CherrygramAppearanceConfig {
        static final CherrygramAppearanceConfig INSTANCE = new CherrygramAppearanceConfig();
        String scheme = "material_violet";
        int accent;
        int getEffectiveCustomAccentArgb() { return accent; }
    }
    record PickerPresetItem(String id, String name) {
        String getId() { return id; }
        int getAccentArgb() { return 0xffabcdef; }
    }
    static class RustThemeController {
        static PickerPresetItem getAutoPickerItem() { return new PickerPresetItem("rust_auto", "Auto"); }
        static java.util.List<PickerPresetItem> getPickerPresetItems() { return java.util.List.of(); }
        static String selectedPickerId() { return CherrygramAppearanceConfig.INSTANCE.scheme; }
        static void applyColorScheme(String id, ThemeScroll page, View anchor, boolean reveal) {
            page.selections++;
            page.appliedId = id;
            CherrygramAppearanceConfig.INSTANCE.scheme = id;
            CherrygramAppearanceConfig.INSTANCE.accent = 0;
        }
        static void applyCustomAccent(int color, ThemeScroll page) {
            page.selections++;
            CherrygramAppearanceConfig.INSTANCE.accent = color;
        }
    }
''' + palette + r'''
    static class PresetInfo extends Theme.ThemeInfo {
        String id;
        PresetInfo(String id, String name) { super(name); this.id = id; }
        PresetInfo(PickerPresetItem item) { this(item.id(), item.name()); }
    }
    final ArrayList<Theme.ThemeInfo> displayThemes = new ArrayList<>(java.util.List.of(
        new PresetInfo("material_violet", "Dynamic Violet"), new PresetInfo("rust_auto", "System colors"),
        new Theme.ThemeInfo("Blue")));
    static final int TYPE_PRESETS = 200, TYPE_ACCENTS = 201, TYPE_TEXT = 202;
    int selections;
    String appliedId;
    ThemeScroll parentFragment = this;
    Runnable onUpdated = () -> {};
    void updateAccents(boolean animated) {}
    static class ValueAnimator {
        boolean running;
        boolean isRunning() { return running; }
        void cancel() { running = false; }
        void start() { running = true; }
        void setDuration(int ms) {}
        static ValueAnimator ofFloat(float from, float to) { return new ValueAnimator(); }
        void addUpdateListener(java.util.function.Consumer<ValueAnimator> update) {}
        Object getAnimatedValue() { return 0f; }
    }
    static class ObjectAnimator extends ValueAnimator {
        static ObjectAnimator ofFloat(Object view, String property, float target) { return new ObjectAnimator(); }
    }
    static class InnerAccentView extends View {
        ObjectAnimator checkAnimator;
        float checkedState;
        Theme.ThemeInfo currentTheme;
        Theme.ThemeAccent currentAccent;
        boolean checked;
''' + ''.join(block(stock_dot, sig) for sig in (
    'void setThemeAndColor(', 'void updateCheckedState(', 'private void cancelAnimation()',
    'public void setCheckedState(', 'protected void onDetachedFromWindow()', 'protected void onAttachedToWindow()')) + r'''
    }
    static class Adapter { public void notifyDataSetChanged() {} }
    static class StockAccents extends Adapter {
        static final int THEME_TYPE_NIGHT = 1;
        int currentType;
        Theme.ThemeInfo currentTheme;
        final ArrayList<Theme.ThemeAccent> themeAccents = new ArrayList<>();
''' + block(stock_accents, 'public void notifyDataSetChanged()') + block(
    stock_accents, 'public int getItemCount()') + block(stock_accents, 'private int findCurrentAccent()') + r'''
    }
    static class ThemeHairline { static int selectionMark(int a, int b, int c) { return 0; } }
    int defaultAccent = 0xffabcdef;
    class AccentCircleView extends View {
        int accentArgb, displayArgb, checkColor;
        float checked;
        ValueAnimator anim;
''' + block(swatch, 'void setColor(int argb)') + block(swatch, 'void updateChecked(') + block(
    swatch, 'protected void onAttachedToWindow()') + block(swatch, 'private void finishAnimation()') + block(
    swatch, 'protected void onDetachedFromWindow()') + block(swatch, node) + r'''
    }
    class Accents extends RecyclerListView.SelectionAdapter {
''' + block(accents, 'public boolean isEnabled(') + block(accents, 'public void onBindViewHolder(') + r'''
    }
    class Stock extends RecyclerListView.SelectionAdapter {
        final ArrayList<Theme.ThemeInfo> defaultThemes = displayThemes;
        final ArrayList<Theme.ThemeInfo> customThemes = new ArrayList<>(java.util.List.of(new Theme.ThemeInfo("Local.attheme")));
        protected Theme.ThemeInfo getSelectedTheme() { return defaultThemes.get(2); }
        public void selectTheme(Theme.ThemeInfo info, View from) { selections++; appliedId = info.name; }
''' + block(presets, 'public boolean isEnabled(') + r'''
    }
    class Presets extends Stock {
        java.util.function.BiConsumer<View, Integer> click;
        void setOnItemClickListener(java.util.function.BiConsumer<View, Integer> c) { click = c; }
        void updateCurrentThemeChecks() {}
        void updateRows() {}
        int getMeasuredWidth() { return 300; }
        void smoothScrollBy(int x, int y) {}
        Presets() { ''' + click + r''' }
''' + selected + choice + block(presets, 'public int getItemCount()') + block(presets, 'public void onBindViewHolder(') + r'''
    }
    static class ThemeActivity { static final int THEME_TYPE_BASIC = 0; }
    static class HapticFeedbackConstants { static final int KEYBOARD_TAP = 0; }
    enum CherrygramChatsConfig { INSTANCE; boolean getDisableVibration() { return true; } }
    class InnerThemeView extends View {
        final Presets adapter;
        final Object optionsDrawable = new Object();
        static class Bounds { int right = 76; int centerX() { return 38; } int centerY() { return 59; } }
        final Bounds rect = new Bounds();
        boolean pressed;
        int currentType, options;
        void performHapticFeedback(int key) {}
        void showOptionsForTheme(Theme.ThemeInfo theme) { options++; }
        void refreshAccent(boolean animate) {}
        Theme.ThemeInfo themeInfo;
        RadioButton button = new RadioButton();
        Theme.ThemeInfo getSelectedTheme() { return adapter.getSelectedTheme(); }
        InnerThemeView(Presets adapter) { this.adapter = adapter; }
        void setTheme(Theme.ThemeInfo theme, boolean last, boolean first) {
            themeInfo = theme;
            ''' + check + r'''
            click = view -> adapter.click.accept(view, 0);
        }
''' + block(row, 'protected boolean hasOptionsForTheme(') + block(strip, 'private String getThemeName()') + block(card, 'public void updateCurrentThemeCheck(') + block(card, 'public boolean onTouchEvent(') + card_node + r'''
    }
''' + adapter[adapter.index('private final static int TYPE_'):adapter.index('private Context mContext')] + block(
    adapter, 'public boolean isEnabled(RecyclerView.ViewHolder holder)') + r'''
    RecyclerListView createPage(Object context) {
        RecyclerListView ''' + page + r'''return listView;
    }
    String gesture(int type, int dx, int dy) {
        CherrygramAppearanceConfig.INSTANCE.scheme = "rust_auto";
        CherrygramAppearanceConfig.INSTANCE.accent = 0;
        RecyclerListView page = createPage(null);
        RecyclerListView strip = type == TYPE_PRESETS ? new RecyclerListView(null) {
            ''' + strip_gesture + r'''
        } : new RecyclerListView(null);
        page.parent = new View();
        page.adapter = this;
        View row = type == TYPE_TEXT ? new View() : new RustThemePresetsRowCell();
        page.holder = new RecyclerView.ViewHolder(type == TYPE_TEXT ? TYPE_TEXT_SETTING : TYPE_RUST_PRESETS, row);
        page.mLayout = new RecyclerView.Layout(false, true);
        row.parent = page;
        strip.parent = row;
        strip.mLayout = new RecyclerView.Layout(true, false);
        strip.scrolled = dx > 0;
        page.onChildAttachedToWindow(row);
        Presets presets = new Presets();
        Accents accents = new Accents();
        View item = type == TYPE_PRESETS ? new InnerThemeView(presets) : new AccentCircleView();
        strip.adapter = type == TYPE_PRESETS ? presets : accents;
        strip.holder = new RecyclerView.ViewHolder(0, item);
        if (type == TYPE_PRESETS) presets.onBindViewHolder(strip.holder, 0);
        else accents.onBindViewHolder(strip.holder, 2);
        strip.onChildAttachedToWindow(item);
        // End back on the pressed item. Only an uninterrupted press can receive UP.
        for (MotionEvent e : new MotionEvent[] {
                new MotionEvent(MotionEvent.ACTION_DOWN, 120, 30),
                new MotionEvent(MotionEvent.ACTION_MOVE, 120 + dx, 30 + dy),
                new MotionEvent(MotionEvent.ACTION_MOVE, 120, 30),
                new MotionEvent(MotionEvent.ACTION_UP, 120, 30)}) {
            if (!page.disallowed && page.onInterceptTouchEvent(e)) return "page";
            if (type == TYPE_TEXT) continue;
            if (strip.onInterceptTouchEvent(e)) return "strip";
            if (e.action() == MotionEvent.ACTION_UP && item.isEnabled() && item.click != null) item.click.accept(item);
        }
        return "item";
    }
    StringBuilder errors = new StringBuilder();
    void check(int type, int dx, int dy, String expected) {
        selections = 0;
        String actual = gesture(type, dx, dy);
        if (!actual.equals(expected) || selections != (expected.equals("item") ? 1 : 0)) {
            errors.append(type == TYPE_PRESETS ? "preset" : type == TYPE_ACCENTS ? "accent" : "text").append(" drag ")
                .append(dx).append(",").append(dy).append(" expected ").append(expected)
                .append(" got ").append(actual).append(", selections ").append(selections).append('\n');
        }
    }
    void checkNode(View item, String name, boolean checked) {
        AccessibilityNodeInfo info = new AccessibilityNodeInfo();
        item.onInitializeAccessibilityNodeInfo(info);
        boolean expectOptions = item instanceof InnerThemeView && !(((InnerThemeView) item).themeInfo instanceof PresetInfo);
        if (info.hasOptions != expectOptions) errors.append("wrong options action for ").append(name).append('\n');
        CharSequence label = info.text != null ? info.text : item.description;
        if (!name.equals(label) || !RadioButton.class.getName().equals(info.role)
                || !info.checkable || info.checked != checked || item.click == null) {
            errors.append("expected actionable ").append(name).append(" checked=").append(checked)
                .append(", got ").append(label).append(" checked=").append(info.checked).append('\n');
        }
    }
    class StripState {
        final ArrayList<Theme.ThemeInfo> defaultThemes = new ArrayList<>(), customThemes = new ArrayList<>();
        final StripState adapter = this;
        int prevCount, prevThemeIndex = -1, refreshes, scrolls;
        Theme.ThemeInfo selected, prevThemeInfo;
        Theme.ThemeInfo getSelectedTheme() { return selected; }
        void notifyDataSetChanged() { refreshes++; }
        void updateCurrentThemeChecks(Theme.ThemeInfo theme) {}
        void scrollToTheme(Theme.ThemeInfo theme, int index, int width, boolean animate) {
            prevThemeInfo = theme;
            prevThemeIndex = index;
            if (index >= 0) scrolls++;
        }
''' + block(presets, 'public int getItemCount()') + block(strip, 'public void notifyDataSetChanged(int width, boolean') + block(
    strip, 'private int themeIndex(') + r'''
    }
    class RowState extends StripState {
        final StripState presetsList = this;
        final ArrayList<Theme.ThemeInfo> displayThemes = defaultThemes, displayImported = customThemes;
        final ArrayList<Theme.ThemeInfo> stockThemes = new ArrayList<>(), importedThemes = new ArrayList<>();
        java.util.List<PickerPresetItem> entries;
        Theme.ThemeInfo lastBase;
        Object lastOverride;
        int lastAccentId, lastRevision;
        int getWidth() { return 300; }
''' + block(row, 'public void reload(') + block(row, 'private int resolveDefaultAccent(') + r'''
    }
    void checkRefresh() {
        RowState row = new RowState();
        Theme.ThemeInfo local = new Theme.ThemeInfo("Local");
        row.importedThemes.add(new Theme.ThemeInfo("Old"));
        row.importedThemes.add(row.selected = local);
        row.reload(0);
        row.reload(0);
        if (row.resolveDefaultAccent("rust_auto") != 0xffabcdef ||
                row.resolveDefaultAccent("missing") != Theme.key_windowBackgroundWhiteBlueText)
            errors.append("reset swatch lost preset color\n");
        if (row.refreshes != 1 || row.scrolls != 1 || row.prevThemeIndex != 2) errors.append("redundant initial refresh\n");
        row.importedThemes.set(0, new Theme.ThemeInfo("New"));
        row.reload(0);
        if (row.refreshes != 2 || row.customThemes.get(0) != row.importedThemes.get(0) || row.scrolls != 1)
            errors.append("same-size import replacement was missed or reset scroll\n");
        java.util.Collections.swap(row.importedThemes, 0, 1);
        row.reload(0);
        if (row.refreshes != 3 || row.scrolls != 2 || row.prevThemeIndex != 1) errors.append("lost moved selection\n");
        local.name = "Updated in place";
        row.reload(1);
        row.reload(1);
        if (row.refreshes != 4 || row.scrolls != 2) errors.append("in-place cloud update\n");
        Theme.active.overrideWallpaper = new Object();
        row.reload(1);
        if (row.refreshes != 5 || row.scrolls != 2) errors.append("stale wallpaper preview\n");
    }
    void checkReuse() {
        CherrygramAppearanceConfig.INSTANCE.scheme = "material_violet";
        Presets presets = new Presets();
        InnerThemeView view = new InnerThemeView(presets);
        RecyclerView.ViewHolder card = new RecyclerView.ViewHolder(0, view);
        presets.onBindViewHolder(card, 0);
        checkNode(view, "Dynamic Violet", true);
        presets.onBindViewHolder(card, 1);
        checkNode(view, "System colors", false);
        CherrygramAppearanceConfig.INSTANCE.scheme = "rust_auto";
        view.updateCurrentThemeCheck(presets.getSelectedTheme());
        checkNode(view, "System colors", true);
        for (int i = 0; i < 2; i++) {
            String id = ((PresetInfo) displayThemes.get(i)).id;
            CherrygramAppearanceConfig.INSTANCE.scheme = id;
            CherrygramAppearanceConfig.INSTANCE.accent = 0xFF007AFF;
            presets.onBindViewHolder(card, i);
            selections = 0;
            view.click.accept(view);
            if (selections != 1 || !id.equals(appliedId)) errors.append("missed accent reset for ").append(id).append('\n');
            view.click.accept(view);
            if (selections != 1) errors.append("second click re-applied an unchanged preset\n");
        }
        presets.onBindViewHolder(card, 2);
        checkNode(view, "Blue", false);
        presets.onBindViewHolder(card, 3);
        checkNode(view, "Local", false);
        MotionEvent down = new MotionEvent(MotionEvent.ACTION_DOWN, 70, 20);
        MotionEvent up = new MotionEvent(MotionEvent.ACTION_UP, 70, 20);
        view.onTouchEvent(new MotionEvent(MotionEvent.ACTION_DOWN, 20, 60));
        view.onTouchEvent(up);
        view.onTouchEvent(down);
        view.onTouchEvent(new MotionEvent(MotionEvent.ACTION_CANCEL, 70, 20));
        view.onTouchEvent(up);
        if (view.options != 0) errors.append("stray options on cancelled gesture\n");
        if (!view.onTouchEvent(down) || !view.onTouchEvent(up) || view.options != 1) errors.append("missing options tap\n");
        view.click.accept(view);
        if (!"Local.attheme".equals(appliedId)) errors.append("lost native selection after recycling\n");
        Accents accents = new Accents();
        AccentCircleView swatch = new AccentCircleView();
        RecyclerView.ViewHolder dot = new RecyclerView.ViewHolder(0, swatch);
        accents.onBindViewHolder(dot, 0);
        checkNode(swatch, "Accent Color: Default", true);
        if (swatch.displayArgb != defaultAccent) errors.append("reset swatch shows wrong color\n");
        swatch.onDetachedFromWindow();
        CherrygramAppearanceConfig.INSTANCE.accent = QUICK_ACCENTS[1];
        defaultAccent = 0xffcc4050;
        swatch.onAttachedToWindow();
        checkNode(swatch, "Accent Color: Default", false);
        if (swatch.displayArgb != defaultAccent) errors.append("reset swatch inherited a custom accent\n");
        accents.onBindViewHolder(dot, 2);
        checkNode(swatch, "Accent Color: Blue iOS", false);
        swatch.click.accept(swatch);
        swatch.updateChecked(CherrygramAppearanceConfig.INSTANCE.accent, true);
        checkNode(swatch, "Accent Color: Blue iOS", true);
        swatch.onDetachedFromWindow();
        if (swatch.anim != null) errors.append("detached swatch animating\n");
        CherrygramAppearanceConfig.INSTANCE.accent = 0;
        swatch.onAttachedToWindow();
        checkNode(swatch, "Accent Color: Blue iOS", false);
        int redraws = swatch.invalidations;
        swatch.updateChecked(0, false);
        if (swatch.invalidations != redraws) errors.append("unchanged accent redrawn\n");
        java.util.Set<String> labels = new java.util.HashSet<>();
        for (int i = 0; i < QUICK_ACCENTS.length; i++) {
            accents.onBindViewHolder(dot, i);
            String label = String.valueOf(dot.itemView.description);
            if (!label.startsWith("Accent Color: ") || !labels.add(label)) {
                errors.append("missing or repeated accent name at ").append(i).append('\n');
            }
        }
        if (labels.size() != 10) errors.append("expected ten distinct accent choices\n");
    }
    void checkStockAccents() {
        StockAccents adapter = new StockAccents();
        Theme.ThemeInfo theme = Theme.active;
        theme.currentAccentId = 0;
        theme.themeAccents = new ArrayList<>();
        InnerAccentView[] dots = new InnerAccentView[5];
        for (int i = 0; i < dots.length; i++) {
            theme.themeAccents.add(new Theme.ThemeAccent(i));
            dots[i] = new InnerAccentView();
            dots[i].setThemeAndColor(theme, theme.themeAccents.get(i));
        }
        adapter.notifyDataSetChanged();
        if (adapter.getItemCount() != 6 || adapter.findCurrentAccent() != 0) throw new AssertionError();
        theme.currentAccentId = 2;
        for (int i = 0; i < dots.length; i++) {
            InnerAccentView dot = dots[i];
            int redraws = dot.invalidations;
            dot.updateCheckedState(true);
            ObjectAnimator animation = dot.checkAnimator;
            dot.updateCheckedState(true);
            if (animation != dot.checkAnimator || (animation != null) != (i == 0 || i == 2)) {
                throw new AssertionError("unexpected stock accent animation at " + i);
            }
            if (animation == null && redraws != dot.invalidations) throw new AssertionError("idle accent redrawn");
            if (animation != null) dot.setCheckedState(.35f);
            dot.onDetachedFromWindow();
            if (dot.checkAnimator != null || animation != null && animation.isRunning()) throw new AssertionError();
            dot.onAttachedToWindow();
            if (dot.checkedState != (i == 2 ? 1f : 0f)) throw new AssertionError("stale stock accent");
        }
        theme.themeAccents = null;
        adapter.notifyDataSetChanged();
        if (adapter.getItemCount() != 0 || adapter.findCurrentAccent() != -1) throw new AssertionError();
        adapter.currentType = StockAccents.THEME_TYPE_NIGHT;
        adapter.notifyDataSetChanged();
        if (adapter.getItemCount() != 0 || adapter.findCurrentAccent() != -1) throw new AssertionError();
    }
    public static void main(String[] args) {
        ThemeScroll test = new ThemeScroll();
        for (int type : new int[] {TYPE_PRESETS, TYPE_ACCENTS}) {
            test.check(type, -48, 2, "strip");
            test.check(type, 48, -2, "strip");
            test.check(type, -48, 12, "strip");
            test.check(type, 48, -12, "strip");
            test.check(type, -12, 48, "page");
            test.check(type, 12, -48, "page");
            test.check(type, -2, -48, "page");
            test.check(type, 2, 48, "page");
            test.check(type, 0, 0, "item");
            test.check(type, 2, 1, "item");
        }
        test.check(TYPE_TEXT, -48, 12, "page");
        test.checkReuse();
        test.checkRefresh();
        test.checkStockAccents();
        if (test.errors.length() > 0) throw new AssertionError(test.errors.toString());
        System.out.println("Theme picker gestures and accessible choices passed");
    }
}
'''

with tempfile.TemporaryDirectory() as directory:
    target = Path(directory) / 'ThemeScroll.java'
    target.write_text(source)
    subprocess.run(['javac', '-d', directory, str(target)], check=True)
    subprocess.run(['java', '-cp', directory, 'ThemeScroll'], check=True)
