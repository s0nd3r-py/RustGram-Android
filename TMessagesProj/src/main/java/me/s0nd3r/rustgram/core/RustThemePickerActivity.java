package me.s0nd3r.rustgram.core;

import org.telegram.ui.ThemeActivity;

/** Compatibility entry for existing shortcuts. All editing now lives in Telegram's Appearance screen. */
public final class RustThemePickerActivity extends ThemeActivity {
    public RustThemePickerActivity() {
        super(THEME_TYPE_BASIC);
    }

    public RustThemePickerActivity(boolean subsection) {
        this();
    }
}
