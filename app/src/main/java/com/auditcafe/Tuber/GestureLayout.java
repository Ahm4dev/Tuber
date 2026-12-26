package com.auditcafe.Tuber;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/**
 * Adds two gestures to the page: pulling down from its top refreshes it, and in full screen a
 * vertical drag near an edge sets the brightness (left) or the volume (right), and two fingers
 * drawn apart let the video fill the screen, or back.
 */
public class GestureLayout extends FrameLayout {
    interface Listener {
        boolean canRefresh();

        void onRefresh();

        boolean isFullscreen();

        float level(boolean volume);

        void setLevel(boolean volume, float level);

        void onFill(boolean fill);
    }

    private enum Drag { NONE, PULL, VOLUME, BRIGHTNESS, SPREAD }

    private final float dp = getResources().getDisplayMetrics().density;
    private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Path sign = new Path();
    /** The page that can be pulled; none in the layer for full screen. */
    PageView page;
    private Drag drag = Drag.NONE;
    private float downX;
    private float downY;
    private float startLevel;
    private float startSpread;
    private float level;
    private boolean showLevel;
    private Drawable levelIcon;
    private float pull;          // 0 at rest, 1 where letting go refreshes
    private boolean refreshing;
    private long refreshStarted;
    private final Runnable hideLevel = () -> {
        showLevel = false;
        invalidate();
    };
    private final Runnable giveUp = this::refreshDone;
    Listener listener;
    Palette palette = new Palette(0xFFFFFFFF);

    public GestureLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
    }

    /**
     * Puts a page behind the others, or back. It stays "visible" to the engine, which would otherwise
     * throw its picture away and have to paint it all again, but costs nothing as it is not drawn.
     */
    void setBehind(PageView view, boolean on) {
        view.unseen = on;
        view.setZ(on ? -1 : 0);
        view.setImportantForAccessibility(on ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        invalidate();
    }

    private boolean covered;

    /**
     * Under the open player nothing here can be seen, yet all of it would be drawn again with every
     * frame of the video.
     */
    void setCovered(boolean on) {
        if (covered == on) return;
        covered = on;
        invalidate();
    }

    @Override
    protected boolean drawChild(Canvas canvas, View child, long time) {
        if (!(child instanceof PageView view)) return super.drawChild(canvas, child, time);
        if (view.unseen) return false;
        if (page == null || view == page) return super.drawChild(canvas, child, time);
        // Shorts that get ready under a list reach higher than it does, and would show as a black strip
        // behind the status bar.
        int all = canvas.save();
        canvas.clipRect(0, 0, getWidth(), getHeight());
        boolean more = super.drawChild(canvas, child, time);
        canvas.restoreToCount(all);
        return more;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                drag = Drag.NONE;
                downX = event.getX();
                downY = event.getY();
            }
            case MotionEvent.ACTION_POINTER_DOWN -> {
                if (!listener.isFullscreen() || event.getPointerCount() != 2) return false;
                drag = Drag.SPREAD;
                startSpread = spread(event);
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (event.getPointerCount() > 1) return false;
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (Math.abs(dy) < slop * 1.5f || Math.abs(dy) < Math.abs(dx) * 1.7f) return false;
                if (listener.isFullscreen()) {
                    // The top and bottom edges belong to the system bars, the middle to the page.
                    if (downY < getHeight() * .12f || downY > getHeight() * .85f) return false;
                    if (downX > getWidth() * .3f && downX < getWidth() * .7f) return false;
                    begin(downX > getWidth() / 2f, event);
                    return true;
                }
                if (dy > 0 && !refreshing && page != null && page.atTop && listener.canRefresh()) {
                    drag = Drag.PULL;
                    downY = event.getY();
                    return true;
                }
            }
            default -> { }
        }
        return false;
    }

    private static float spread(MotionEvent event) {
        return (float) Math.hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1));
    }

    private void begin(boolean volume, MotionEvent event) {
        drag = volume ? Drag.VOLUME : Drag.BRIGHTNESS;
        downY = event.getY();
        level = startLevel = listener.level(volume);
        levelIcon = getContext().getDrawable(volume ? R.drawable.ic_volume : R.drawable.ic_brightness).mutate();
        levelIcon.setTint(0xFFFFFFFF);
        showLevel = true;
        removeCallbacks(hideLevel);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (drag == Drag.NONE) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        boolean end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        if (action == MotionEvent.ACTION_POINTER_DOWN && event.getPointerCount() == 2
                && (drag == Drag.VOLUME || drag == Drag.BRIGHTNESS)) {   // the other finger was only a little late
            listener.setLevel(drag == Drag.VOLUME, startLevel);
            post(hideLevel);
            drag = Drag.SPREAD;
            startSpread = spread(event);
        }
        if (drag == Drag.PULL) {
            float before = pull;
            float distance = Math.max(0, event.getY() - downY) / (110 * dp);
            pull = (float) (1.5 * (1 - Math.exp(-distance * 1.1)));   // resists more the further it goes
            if (before < 1 && pull >= 1) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (end) {
                if (action == MotionEvent.ACTION_UP && pull >= 1) {
                    refreshing = true;
                    refreshStarted = System.currentTimeMillis();
                    pull = 1;
                    postDelayed(giveUp, 12_000);
                    listener.onRefresh();
                } else {
                    settle();
                }
            }
        } else if (drag == Drag.SPREAD) {
            float change = event.getPointerCount() < 2 ? 0 : spread(event) - startSpread;
            if (Math.abs(change) > 40 * dp) {
                listener.onFill(change > 0);
                startSpread += change;   // the other way takes as much again
            }
        } else {
            level = Math.max(0, Math.min(1, startLevel + (downY - event.getY()) / (getHeight() * .7f)));
            listener.setLevel(drag == Drag.VOLUME, level);
            if (end) postDelayed(hideLevel, 600);
        }
        if (end) drag = Drag.NONE;
        invalidate();
        return true;
    }

    private void settle() {
        android.animation.ValueAnimator back = android.animation.ValueAnimator.ofFloat(pull, 0);
        back.setDuration(200);
        back.addUpdateListener(a -> {
            pull = (float) a.getAnimatedValue();
            invalidate();
        });
        back.start();
    }

    void refreshDone() {
        if (!refreshing) return;
        removeCallbacks(giveUp);
        refreshing = false;
        settle();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (covered) return;
        super.dispatchDraw(canvas);
        if (pull > 0.01f) drawPull(canvas);
        if (showLevel) drawLevel(canvas);
    }

    /** A ring that closes as the finger moves and turns while the page refreshes, around a play sign. */
    private void drawPull(Canvas canvas) {
        float x = getWidth() / 2f;
        float y = (pull * 74 - 26) * dp;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(palette.raised);
        paint.setShadowLayer(5 * dp, 0, 2 * dp, 0x40000000);
        canvas.drawCircle(x, y, 22 * dp, paint);
        paint.clearShadowLayer();
        float part = Math.min(1, pull);
        float turn = refreshing ? (System.currentTimeMillis() - refreshStarted) % 900 / 900f * 360 : 0;
        box.set(x - 12 * dp, y - 12 * dp, x + 12 * dp, y + 12 * dp);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.6f * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(palette.ink);
        canvas.drawArc(box, turn - 90, part * 300, false, paint);
        float size = 5 * part * dp;
        sign.rewind();
        sign.moveTo(x - size * .7f, y - size);
        sign.lineTo(x + size, y);
        sign.lineTo(x - size * .7f, y + size);
        sign.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(palette.accent);
        canvas.drawPath(sign, paint);
        if (refreshing) postInvalidateOnAnimation();
    }

    private void drawLevel(Canvas canvas) {
        float x = getWidth() / 2f;
        float y = 44 * dp;
        box.set(x - 104 * dp, y - 20 * dp, x + 104 * dp, y + 20 * dp);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xB3141416);
        canvas.drawRoundRect(box, 20 * dp, 20 * dp, paint);
        int icon = (int) (11 * dp);
        int iconX = (int) (x - 82 * dp);
        levelIcon.setBounds(iconX - icon, (int) y - icon, iconX + icon, (int) y + icon);
        levelIcon.draw(canvas);
        box.set(x - 60 * dp, y - 2 * dp, x + 86 * dp, y + 2 * dp);
        paint.setColor(0x55FFFFFF);
        canvas.drawRoundRect(box, 2 * dp, 2 * dp, paint);
        box.right = box.left + box.width() * level;
        paint.setColor(Palette.ACCENT);
        canvas.drawRoundRect(box, 2 * dp, 2 * dp, paint);
    }
}
