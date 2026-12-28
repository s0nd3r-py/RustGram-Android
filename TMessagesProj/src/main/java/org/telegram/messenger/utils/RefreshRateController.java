package org.telegram.messenger.utils;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;

/** Keeps animation timing in step with the display hosting the visible activity. */
public final class RefreshRateController implements DisplayManager.DisplayListener {
    private final Activity activity;
    private final DisplayManager manager;
    private boolean listening;

    public RefreshRateController(Activity activity) {
        this.activity = activity;
        manager = activity.getSystemService(DisplayManager.class);
    }

    // Called on the main thread. Always resample after background mode changes.
    public void start() {
        if (listening) return;
        if (manager != null) {
            try {
                if (Build.VERSION.SDK_INT >= 36) {
                    manager.registerDisplayListener(activity.getMainExecutor(),
                            DisplayManager.EVENT_TYPE_DISPLAY_CHANGED |
                            DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE, this);
                } else {
                    manager.registerDisplayListener(this, null);
                }
                listening = true;
            } catch (RuntimeException e) {
                FileLog.e(e);
            }
        }
        refresh(Display.INVALID_DISPLAY);
    }

    public void stop() {
        if (!listening) return;
        listening = false;
        manager.unregisterDisplayListener(this);
    }

    private void refresh(int changedId) {
        Display display = activity.getWindowManager().getDefaultDisplay();
        if (display != null && display.isValid() &&
                (changedId == Display.INVALID_DISPLAY || changedId == display.getDisplayId())) {
            AndroidUtilities.updateRefreshRate(display.getRefreshRate());
        }
    }

    @Override public void onDisplayChanged(int displayId) {
        if (listening) refresh(displayId);
    }
    @Override public void onDisplayAdded(int displayId) {}
    @Override public void onDisplayRemoved(int displayId) {}
}
