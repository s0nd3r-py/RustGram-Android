package uz.unnarsx.cherrygram.chats.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import androidx.core.graphics.ColorUtils;

import org.telegram.ui.ActionBar.Theme;

public class MessageMenuReactionsGlass {

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int baseBackgroundColor;
    private final int strokeColor;

    public MessageMenuReactionsGlass(Theme.ResourcesProvider resourcesProvider) {
        baseBackgroundColor = Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground, resourcesProvider);
        strokeColor = ColorUtils.setAlphaComponent(
                Theme.getColor(Theme.key_actionBarDefaultSubmenuItem, resourcesProvider),
                24
        );
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(1.5f);
    }

    public void draw(Canvas canvas, RectF rect, float radius, int alpha, boolean isWindow) {
        if (canvas == null || rect == null || alpha <= 0) {
            return;
        }
        int bgAlpha = Math.max(0, Math.min(255, (int) (alpha * 0.92f)));
        fillPaint.setColor(ColorUtils.setAlphaComponent(baseBackgroundColor, bgAlpha));
        canvas.drawRoundRect(rect, radius, radius, fillPaint);

        if (isWindow) {
            strokePaint.setColor(ColorUtils.setAlphaComponent(strokeColor, (int) (alpha * 0.25f)));
            canvas.drawRoundRect(rect, radius, radius, strokePaint);
        }
    }
}
