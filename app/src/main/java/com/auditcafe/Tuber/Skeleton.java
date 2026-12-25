package com.auditcafe.Tuber;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** Where the videos of a list are going to be, until they are there. */
public class Skeleton extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;
    private final ObjectAnimator breath = ObjectAnimator.ofFloat(this, ALPHA, 1, .55f);

    public Skeleton(Context context, AttributeSet attributes) {
        super(context, attributes);
        paint.setColor(0x29808080);   // as the places for pictures in app.css
        breath.setDuration(800);
        breath.setStartDelay(400);
        breath.setRepeatCount(ValueAnimator.INFINITE);
        breath.setRepeatMode(ValueAnimator.REVERSE);
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;   // so that fading it takes no layer of its own
    }

    @Override
    public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) breath.cancel();
        else if (!breath.isStarted()) breath.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float width = getWidth() / dp;
        canvas.save();
        canvas.scale(dp, dp);
        if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) canvas.scale(-1, 1, width / 2, 0);
        for (float x = 12, wide = 56; x < width; x += wide + 8, wide = 84) box(canvas, x, 56, wide, 32, 8);
        float picture = (width - 24) * 9 / 16;
        for (float y = 98; y * dp < getHeight(); y += picture + 84) {
            box(canvas, 12, y, width - 24, picture, 16);
            box(canvas, 12, y + picture + 12, 36, 36, 18);
            box(canvas, 58, y + picture + 14, (width - 58) * .78f, 13, 5);
            box(canvas, 58, y + picture + 35, (width - 58) * .5f, 11, 5);
        }
        canvas.restore();
    }

    private void box(Canvas canvas, float x, float y, float width, float height, float round) {
        canvas.drawRoundRect(x, y, x + width, y + height, round, round, paint);
    }
}
