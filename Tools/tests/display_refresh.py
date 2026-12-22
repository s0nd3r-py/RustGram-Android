"""Exercise the real display listener and timing setter with an adjustable display."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
MSG = ROOT / 'TMessagesProj/src/main/java/org/telegram/messenger'
source = (MSG / 'AndroidUtilities.java').read_text(encoding='utf-8')
start = source.index('public static void updateRefreshRate(')
end = source.index('\n    }', start) + 6
stubs = {
'android/view/Display.java': '''package android.view;
public class Display {
    public static final int INVALID_DISPLAY = -1;
    public int getDisplayId() { return 42; }
    public float hz = 120;
    public float getRefreshRate() { return hz; }
    public boolean valid = true;
    public boolean isValid() { return valid; }
}''',
'android/os/Build.java': '''package android.os;
public class Build { public static class VERSION { public static int SDK_INT; } }''',
'android/hardware/display/DisplayManager.java': '''package android.hardware.display;
public class DisplayManager {
    public static final long EVENT_TYPE_DISPLAY_CHANGED = 4, EVENT_TYPE_DISPLAY_REFRESH_RATE = 16;
    public int registrations, removals;
    public interface DisplayListener {
        void onDisplayAdded(int id);
        void onDisplayRemoved(int id);
        void onDisplayChanged(int id);
    }
    public void registerDisplayListener(DisplayListener listener, Object handler) {
        assert android.os.Build.VERSION.SDK_INT < 36;
        registrations++;
    }
    public void registerDisplayListener(java.util.concurrent.Executor executor, long flags, DisplayListener listener) {
        assert android.os.Build.VERSION.SDK_INT >= 36 && flags == 20;
        registrations++;
    }
    public void unregisterDisplayListener(DisplayListener listener) { removals++; }
}''',
'android/app/Activity.java': '''package android.app;
public class Activity {
    public final android.view.Display screen = new android.view.Display();
    public final android.hardware.display.DisplayManager dm = new android.hardware.display.DisplayManager();
    public <T> T getSystemService(Class<T> type) { return type.cast(dm); }
    public Activity getWindowManager() { return this; }
    public android.view.Display getDefaultDisplay() { return screen; }
    public java.util.concurrent.Executor getMainExecutor() { return Runnable::run; }
}''',
'org/telegram/messenger/FileLog.java': '''package org.telegram.messenger;
public class FileLog { public static void e(Throwable e) { throw new AssertionError(e); } }''',
'org/telegram/messenger/AndroidUtilities.java': '''package org.telegram.messenger;
public class AndroidUtilities {
    public static float screenRefreshRate = 60, screenRefreshTime = 1000f / 60;
''' + source[start:end] + '\n}',
'CheckDisplay.java': '''import android.app.Activity;
import org.telegram.messenger.utils.RefreshRateController;
import static org.telegram.messenger.AndroidUtilities.*;
class CheckDisplay {
    static void expect(float hz) {
        assert screenRefreshRate == hz;
        assert Math.abs(screenRefreshTime - 1000f / hz) < 0.0001f;
    }
    public static void main(String[] args) {
        for (int api : new int[]{24, 35, 36}) {
            android.os.Build.VERSION.SDK_INT = api;
            Activity host = new Activity();
            RefreshRateController listener = new RefreshRateController(host);
            listener.start(); listener.start();
            assert host.dm.registrations == 1;
            expect(120);
            host.screen.hz = 144;
            listener.onDisplayChanged(15); expect(120);
            host.screen.valid = false;
            listener.onDisplayChanged(42); expect(120);
            host.screen.valid = true;
            for (float hz : new float[]{144, 60, 90, 119.88f}) {
                host.screen.hz = hz;
                listener.onDisplayChanged(42); expect(hz);
            }
            for (float bad : new float[]{Float.NaN, Float.POSITIVE_INFINITY, 0, -60}) {
                host.screen.hz = bad;
                listener.onDisplayChanged(42); expect(119.88f);
            }
            listener.stop(); listener.stop();
            assert host.dm.removals == 1;
            host.screen.hz = 60;
            listener.onDisplayChanged(42); expect(119.88f);
            listener.start(); expect(60);
            listener.stop();
            assert host.dm.registrations == 2 && host.dm.removals == 2;
        }
        System.out.println("Display changes and lifecycle passed on API 24, 35, 36");
    }
}'''
}
with tempfile.TemporaryDirectory() as temp:
    root = Path(temp)
    for rel, contents in stubs.items():
        dest = root / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(contents, encoding='utf-8')
    subprocess.run(['javac', '-d', temp, MSG / 'utils/RefreshRateController.java',
                    *(root / rel for rel in stubs)], check=True)
    subprocess.run(['java', '-ea', '-cp', temp, 'CheckDisplay'], check=True)
