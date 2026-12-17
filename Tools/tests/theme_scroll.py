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
picker = (JAVA / 'me/s0nd3r/rustgram/core/RustThemePickerActivity.java').read_text()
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
intercept = 'public boolean onInterceptTouchEvent(MotionEvent e)'
page = picker[picker.index('listView = new RecyclerListView('):picker.index('listView.setSections();')]
# Extract only the accent model/catalogue, excluding the enclosing activity's constructors.
palette = picker[picker.index('private static class Accent {'):picker.index('private static class PresetEntry')]
strings = {s.get('name'): s.text for s in ElementTree.parse(JAVA.parent / 'res/values/strings.xml').findall('string')}


def row(name):
    case = block(adapter, f'case TYPE_{name.upper()}:')
    field = name + 'RecyclerView'
    start = case.index(field + ' = ')
    end = case.index(field + '.setSelectorDrawableColor', start)
    return f'RecyclerListView {case[start:end]}return {field};'


def binding(name):
    inner = block(picker, f'private class {name}Adapter extends')
    return block(inner, 'public void onBindViewHolder(')


def node(name):
    view = block(picker, f'class {name} extends')
    method = 'public void onInitializeAccessibilityNodeInfo('
    return block(view, method) if method in view else ''


resources = sorted(set(re.findall(r'R\.string\.(\w+)', palette + binding('Accents'))))


source = r'''
@interface NonNull {}
class ViewConfiguration {
    static ViewConfiguration get(Object context) { return new ViewConfiguration(); }
    int getScaledTouchSlop() { return 8; }
}
class AccessibilityNodeInfo {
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
    boolean enabled = true, disallowed;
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
class ThemeScroll extends RecyclerListView.SelectionAdapter {
    Object mContext;
    static class R { static class string {
''' + ''.join(f'    static final int {name} = {i};\n' for i, name in enumerate(resources, 1)) + r'''
    }}
    static String getString(int id) {
        return new String[] {''' + ','.join(f'"{strings[name]}"' for name in resources) + r'''}[id - 1];
    }
    static class TextUtils {
        static boolean equals(String a, String b) { return java.util.Objects.equals(a, b); }
    }
    static class CherrygramAppearanceConfig {
        static final CherrygramAppearanceConfig INSTANCE = new CherrygramAppearanceConfig();
        String scheme = "material_violet";
        int accent;
        String getColorSchemeId() { return scheme; }
        int getEffectiveCustomAccentArgb() { return accent; }
    }
    static class RustThemeController {
        static String selectedPickerId() { return CherrygramAppearanceConfig.INSTANCE.getColorSchemeId(); }
        static void applyColorScheme(String id, ThemeScroll page, View anchor, boolean reveal) {
            page.selections++;
            page.appliedId = id;
        }
    }
''' + palette + r'''
    record PresetEntry(String id, String label) {}
    static class PresetCardView extends View {
        PresetEntry entry;
        void bind(PresetEntry e) { entry = e; }
        void updateSelection(boolean animated) {}
''' + node('PresetCardView') + r'''
    }
    static class AccentDotView extends View {
        int accentArgb;
        void setColorArgb(int argb) { accentArgb = argb; }
        void updateCheckedState(boolean animated) {}
''' + node('AccentDotView') + r'''
    }
    final java.util.List<PresetEntry> presetEntries = java.util.List.of(
        new PresetEntry("material_violet", "Dynamic Violet"), new PresetEntry("rust_auto", "System colors"));
    int selections;
    String appliedId;
    RecyclerListView presetsRecyclerView, accentsRecyclerView;
    void smoothScrollCenter(RecyclerListView rv, View child) {}
''' + block(picker, 'private void onPresetSelected(').replace('RustThemePickerActivity.this', 'this') + r'''
    void onAccentSelected(int argb, View v) { selections++; }
    class Presets { ''' + binding('Presets') + r''' }
    class Accents { ''' + binding('Accents') + r''' }
''' + adapter[adapter.index('private static final int TYPE_'):adapter.index('private final Context')] + block(
    adapter, 'public boolean isEnabled(RecyclerView.ViewHolder holder)') + r'''
    RecyclerListView create(int type) {
        if (type == TYPE_PRESETS) { ''' + row('presets') + r''' }
        else { ''' + row('accents') + r''' }
    }
    RecyclerListView createPage(Object context) {
        RecyclerListView ''' + page + r'''return listView;
    }
    String gesture(int type, int dx, int dy) {
        RecyclerListView page = createPage(mContext), strip = create(type);
        page.parent = new View();
        page.adapter = this;
        page.holder = new RecyclerView.ViewHolder(type, type == TYPE_TEXT ? new View() : strip);
        page.mLayout = new RecyclerView.Layout(false, true);
        strip.parent = page;
        strip.mLayout = new RecyclerView.Layout(true, false);
        strip.scrolled = dx > 0;
        page.onChildAttachedToWindow(page.holder.itemView);
        View item = type == TYPE_PRESETS ? new PresetCardView() : new AccentDotView();
        RecyclerView.ViewHolder holder = new RecyclerView.ViewHolder(0, item);
        if (type == TYPE_PRESETS) new Presets().onBindViewHolder(holder, 0);
        else new Accents().onBindViewHolder(holder, 0);
        // End back on the pressed item. Only an uninterrupted press can receive UP.
        for (MotionEvent e : new MotionEvent[] {
                new MotionEvent(MotionEvent.ACTION_DOWN, 120, 30),
                new MotionEvent(MotionEvent.ACTION_MOVE, 120 + dx, 30 + dy),
                new MotionEvent(MotionEvent.ACTION_MOVE, 120, 30),
                new MotionEvent(MotionEvent.ACTION_UP, 120, 30)}) {
            if (!page.disallowed && page.onInterceptTouchEvent(e)) return "page";
            if (type == TYPE_TEXT) continue;
            if (strip.onInterceptTouchEvent(e)) return "strip";
            if (e.action() == MotionEvent.ACTION_UP && item.click != null) item.click.accept(item);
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
        CharSequence label = info.text != null ? info.text : item.description;
        if (!name.equals(label) || !"android.widget.RadioButton".equals(info.role)
                || !info.checkable || info.checked != checked || item.click == null) {
            errors.append("expected actionable ").append(name).append(" checked=").append(checked)
                .append(", got ").append(label).append(" checked=").append(info.checked).append('\n');
        }
    }
    void checkReuse() {
        Presets presets = new Presets();
        RecyclerView.ViewHolder card = new RecyclerView.ViewHolder(0, new PresetCardView());
        presets.onBindViewHolder(card, 0);
        checkNode(card.itemView, "Dynamic Violet", true);
        presets.onBindViewHolder(card, 1);
        checkNode(card.itemView, "System colors", false);
        CherrygramAppearanceConfig.INSTANCE.scheme = "rust_auto";
        checkNode(card.itemView, "System colors", true);
        // A second tap must still reach the controller, which owns the accent reset.
        CherrygramAppearanceConfig.INSTANCE.accent = 0xFF2481CC;
        for (int i = 0; i < presetEntries.size(); i++) {
            String id = presetEntries.get(i).id;
            CherrygramAppearanceConfig.INSTANCE.scheme = id;
            presets.onBindViewHolder(card, i);
            selections = 0;
            card.itemView.click.accept(card.itemView);
            if (selections != 1 || !id.equals(appliedId)) errors.append("missed reapply for ").append(id).append('\n');
        }
        CherrygramAppearanceConfig.INSTANCE.accent = 0;
        ((PresetCardView) card.itemView).bind(new PresetEntry("material_mint", "Mint"));
        checkNode(card.itemView, "Mint", false);
        CherrygramAppearanceConfig.INSTANCE.scheme = "material_mint";
        checkNode(card.itemView, "Mint", true);
        Accents accents = new Accents();
        RecyclerView.ViewHolder dot = new RecyclerView.ViewHolder(0, new AccentDotView());
        accents.onBindViewHolder(dot, 0);
        checkNode(dot.itemView, "Accent Color: Default", true);
        accents.onBindViewHolder(dot, 2);
        checkNode(dot.itemView, "Accent Color: Blue", false);
        CherrygramAppearanceConfig.INSTANCE.accent = 0xFF2481CC;
        checkNode(dot.itemView, "Accent Color: Blue", true);
        java.util.Set<String> labels = new java.util.HashSet<>();
        for (int i = 0; i < CURATED_ACCENTS.length; i++) {
            accents.onBindViewHolder(dot, i);
            String label = String.valueOf(dot.itemView.description);
            if (!label.startsWith("Accent Color: ") || !labels.add(label)) {
                errors.append("missing or repeated accent name at ").append(i).append('\n');
            }
        }
        if (labels.size() != 10) errors.append("expected ten distinct accent choices\n");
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
