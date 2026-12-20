#!/usr/bin/env python3
"""Execute both production parent drawChild methods against a small clip canvas.

Checks screen/list coordinate conversion, collapsed versus expanded settings,
style isolation, glass capture bypass, and restoration before avatar/toolbar
siblings draw. This is geometry coverage, not Android rendering verification.
"""
from pathlib import Path
import os
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
preferences = (JAVA / "uz/unnarsx/cherrygram/preferences/BaseCGPreferencesEntry.java").read_text()
settings = (JAVA / "org/telegram/ui/SettingsActivity.java").read_text()


def method(source, signature):
    start = source.index(signature)
    opening = source.index("{", start)
    depth = 1
    end = opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


draw_signature = "protected boolean drawChild(Canvas canvas, View child, long drawingTime)"
preference_draw = method(preferences, draw_signature)
settings_draw = method(settings, draw_signature)
settings_top = method(settings, "private float top()")

HARNESS = r"""
import java.util.ArrayList;

public class ToolbarContentClipTest {
    static class InterfaceStyle {
        static int style = 2;
        static boolean isModern() { return style != 2; }
    }
    static class Canvas {
        float top = 0, bottom = 900, translation;
        final ArrayList<float[]> stack = new ArrayList<>();
        final boolean[] ink = new boolean[900];
        int save() {
            stack.add(new float[] {top, bottom, translation});
            return stack.size();
        }
        void restoreToCount(int count) {
            float[] state = stack.get(count - 1);
            top = state[0]; bottom = state[1]; translation = state[2];
            while (stack.size() >= count) stack.remove(stack.size() - 1);
        }
        void clipRect(float l, float t, float r, float b) {
            top = Math.max(top, t + translation);
            bottom = Math.min(bottom, b + translation);
        }
        void mark(float t, float b) {
            for (int y = 0; y < ink.length; y++) {
                if (y >= top && y < bottom && y >= t + translation && y < b + translation) ink[y] = true;
            }
        }
    }
    static class View {
        static final int VISIBLE = 0;
        float y;
        int height = 1000, extraHeight, visibility = VISIBLE;
        float inkTop, inkBottom = 1000;
        float getY() { return y; }
        int getHeight() { return height; }
        int getExtraHeight() { return extraHeight; }
        int getVisibility() { return visibility; }
        void draw(Canvas canvas) { canvas.mark(inkTop, inkBottom); }
    }
    static class RecyclerView {
        static final int NO_POSITION = -1;
    }
    static class ListView extends View {
        View first = new View();
        int position = 1;
        int getChildCount() { return first == null ? 0 : 1; }
        View getChildAt(int index) { return first; }
        int getChildAdapterPosition(View child) { return position; }
        // Telegram's capture invokes the list directly, outside its screen parent.
        void capture(Canvas canvas) { draw(canvas); }
    }
    static class Parent {
        final ListView listView = new ListView();
        View simpleActionBar = new View();
        boolean padded = true;
        int getWidth() { return 405; }
        int getHeight() { return 900; }
        View getHeader() { return simpleActionBar; }
        boolean needActionBarPadding() { return padded; }
        protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
            int save = canvas.save();
            canvas.translation += child.getY();
            child.draw(canvas);
            canvas.restoreToCount(save);
            return true;
        }
    }
    static class Preferences extends Parent {
        PREFERENCE_DRAW
    }
    static class Settings extends Parent {
        SETTINGS_TOP
        SETTINGS_DRAW
    }
    static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    static void configure(Parent screen, int inset, int rowHeight, int overscan) {
        screen.simpleActionBar.y = 0;
        screen.simpleActionBar.height = inset + rowHeight + 6;
        screen.simpleActionBar.extraHeight = 6;
        screen.listView.y = -overscan;
    }
    static void collapsed(Parent screen, int inset, int rowHeight, int overscan) {
        configure(screen, inset, rowHeight, overscan);
        Canvas visible = new Canvas();
        require(screen.drawChild(visible, screen.listView, 0), "Lost child draw result");
        // A label crossing the fixed title/buttons must have no sharp ink there.
        for (int y = 0; y < inset + rowHeight; y++) {
            require(!visible.ink[y], "Sharp row ink in fixed toolbar at " + y);
        }
        require(visible.ink[inset + rowHeight], "Clipped the toolbar's bottom gap/content");
        require(visible.ink[400], "Clipped ordinary visible rows");
        require(visible.stack.isEmpty() && visible.top == 0 && visible.translation == 0,
                "Parent clip leaked to later siblings");
        View avatar = new View();
        avatar.inkTop = inset + 8; avatar.inkBottom = inset + 24;
        screen.drawChild(visible, avatar, 0);
        require(visible.ink[inset + 12], "Clipped avatar/toolbar sibling");
        Canvas capture = new Canvas();
        screen.listView.capture(capture);
        require(capture.ink[0] && capture.ink[inset + 12], "Removed glass capture content");
    }
    public static void main(String[] args) {
        for (int inset : new int[] {0, 24, 48}) {
            for (int rowHeight : new int[] {48, 56}) {
                for (int overscan : new int[] {8, 24, 48}) {
                    InterfaceStyle.style = 2;
                    collapsed(new Preferences(), inset, rowHeight, overscan);
                    collapsed(new Settings(), inset, rowHeight, overscan);
                }
            }
        }
        for (Parent screen : new Parent[] {new Preferences(), new Settings()}) {
            configure(screen, 24, 56, 24);
            screen.simpleActionBar.y = 13;
            Canvas shifted = new Canvas();
            screen.drawChild(shifted, screen.listView, 0);
            require(!shifted.ink[92] && shifted.ink[93], "Ignored toolbar translation");
        }
        Settings expanded = new Settings();
        configure(expanded, 24, 56, 24);
        expanded.listView.position = 0;
        expanded.listView.first.height = 220;
        Canvas banner = new Canvas();
        expanded.drawChild(banner, expanded.listView, 0);
        require(banner.ink[40], "Expanded banner/header was clipped");
        // Collapse in parent coordinates: first item's bottom is 80, despite overscan.
        expanded.listView.first.height = 104;
        Canvas collapsed = new Canvas();
        expanded.drawChild(collapsed, expanded.listView, 0);
        require(!collapsed.ink[40] && collapsed.ink[80], "Negative overscan moved collapse boundary");
        for (Parent screen : new Parent[] {new Preferences(), new Settings()}) {
            configure(screen, 24, 56, 24);
            for (int style : new int[] {1, 3}) {
                InterfaceStyle.style = style;
                Canvas modern = new Canvas();
                screen.drawChild(modern, screen.listView, 0);
                require(modern.ink[40], "Changed MIUIX/Material draw path");
            }
        }
        InterfaceStyle.style = 2;
        Preferences custom = new Preferences();
        configure(custom, 24, 56, 24);
        custom.padded = false;
        Canvas unpadded = new Canvas();
        custom.drawChild(unpadded, custom.listView, 0);
        require(unpadded.ink[40], "Clipped custom expanded preferences");
        custom.padded = true;
        custom.simpleActionBar.height = 0;
        Canvas unmeasured = new Canvas();
        custom.drawChild(unmeasured, custom.listView, 0);
        require(unmeasured.ink[40], "Clipped before toolbar layout");
        System.out.println("PASS: toolbar exclusion, 18 inset/row/overscan geometries per screen, toolbar translation, expanded header, glass capture bypass, siblings, styles");
    }
}
"""

source = (HARNESS.replace("PREFERENCE_DRAW", preference_draw)
          .replace("SETTINGS_TOP", settings_top)
          .replace("SETTINGS_DRAW", settings_draw))
with tempfile.TemporaryDirectory(prefix="rustgram-toolbar-", dir=os.getenv("TMPDIR")) as directory:
    target = Path(directory) / "ToolbarContentClipTest.java"
    target.write_text(source)
    subprocess.run(["javac", "-d", directory, str(target)], check=True)
    subprocess.run(["java", "-cp", directory, "ToolbarContentClipTest"], check=True)
