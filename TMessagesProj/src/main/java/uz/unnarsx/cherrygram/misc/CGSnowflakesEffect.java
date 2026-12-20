/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 */

package uz.unnarsx.cherrygram.misc;

import android.graphics.Canvas;
import android.view.View;

import org.telegram.ui.Components.SnowflakesEffect;

/**
 * Unified falling-particle wrapper that delegates directly to {@link SnowflakesEffect}
 * so chat backgrounds and call overlays always match the selected particle preset.
 */
public class CGSnowflakesEffect {

    private final SnowflakesEffect delegate;

    public CGSnowflakesEffect(int viewType) {
        this.delegate = new SnowflakesEffect(viewType);
    }

    public void setForcedColor(int forcedColor) {
        delegate.setForcedColor(forcedColor);
    }

    public void setColorKey(int key) {
        delegate.setColorKey(key);
    }

    public void updateColors() {
        delegate.updateColors();
    }

    public void onDraw(View parent, Canvas canvas) {
        if (parent == null || canvas == null) {
            return;
        }
        delegate.onDraw(parent, canvas);
    }

    public void setPaused(boolean paused) {
        delegate.setPaused(paused);
    }
}
