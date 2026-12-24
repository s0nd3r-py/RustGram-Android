package org.telegram.ui.Cells;

import android.graphics.Canvas;
import android.graphics.Paint;

import org.telegram.messenger.AndroidUtilities;

import me.s0nd3r.rustgram.design.InterfaceStyle;
import me.s0nd3r.rustgram.design.MiuixTokens;

final class SettingsRowDivider {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    int extraHeight(int original) {
        return InterfaceStyle.isMiuix() ? AndroidUtilities.dp(MiuixTokens.DIVIDER_THICKNESS) : original;
    }

    void draw(Canvas canvas, float start, float end, int bottom, Paint original) {
        if (!InterfaceStyle.isMiuix()) {
            canvas.drawLine(start, bottom - 1, end, bottom - 1, original);
            return;
        }
        float thickness = AndroidUtilities.dpf2(MiuixTokens.DIVIDER_THICKNESS);
        float center = bottom - thickness / 2f;
        paint.setStrokeWidth(thickness);
        paint.setColor(InterfaceStyle.miuixDividerColor(original.getColor()));
        canvas.drawLine(start, center, end, center, paint);
    }
}
