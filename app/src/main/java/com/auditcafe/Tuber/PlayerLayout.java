package com.auditcafe.Tuber;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * Holds the page of the video being watched, over everything else. It shrinks to a bar above the
 * navigation bar without being laid out again: the page is only moved, scaled and cut to its picture,
 * so the video never stops for it.
 */
public class PlayerLayout extends FrameLayout {
    enum State { CLOSED, OPEN, SMALL }

    interface Listener {
        /** Once per change, when it begins. */
        void onPlayerState(State state);

        void onPlayPause();

        /** Whether nothing of what lies under the player can be seen. */
        void onCovering(boolean all);
    }

    private static final int BAR_DP = 62;

    private final float dp = getResources().getDisplayMetrics().density;
    private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private final int fling = ViewConfiguration.get(getContext()).getScaledMinimumFlingVelocity() * 6;
    private final Rect window = new Rect();    // what is left of this view
    private final Rect visible = new Rect();   // and of that, what is above the lower edge
    private final Rect cut = new Rect();       // what is left of the page
    private final Paint line = new Paint();
    private View content;      // the page and its veil
    private View veil;
    private ImageView thumbnail;
    private View spinner;
    private View bar;
    private TextView title;
    private TextView artist;
    private ImageView playButton;
    private View closeButton;

    private State state = State.CLOSED;
    private float shrink;          // 0 open, 1 small
    private float away = 1;        // 1: moved out below the screen
    private float side;            // the small player pushed sideways, in pixels
    private float boxTop;          // the picture, as parts of the width
    private float boxHeight = 9 / 16f;
    private int below;             // height of the navigation bar
    private float done;            // how much was played, 0 to 1
    private ValueAnimator motion;
    private float thrown;          // how fast the finger was when it let go, in pixels a second; 0 if none did

    private boolean covering;
    private int playIcon;

    private boolean dragging;
    private boolean sideways;
    private float downX, downY, startShrink;
    private boolean inPicture;
    private VelocityTracker speed;
    Listener listener;

    public PlayerLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        content = findViewById(R.id.watch_content);
        veil = findViewById(R.id.veil);
        thumbnail = findViewById(R.id.thumbnail);
        spinner = findViewById(R.id.spinner);
        bar = findViewById(R.id.mini_bar);
        title = findViewById(R.id.mini_title);
        artist = findViewById(R.id.mini_artist);
        playButton = findViewById(R.id.mini_play);
        closeButton = findViewById(R.id.mini_close);
        playButton.setOnClickListener(v -> listener.onPlayPause());
        closeButton.setOnClickListener(v -> close());
        bar.setOnClickListener(v -> open());   // for screen readers; fingers are followed below
        content.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        content.setPivotX(0);
        content.setPivotY(0);
    }

    State state() {
        return state;
    }

    // ---- Moves ----

    void open() {
        set(State.OPEN);
        animate(0, 0, 0);
    }

    void minimise() {
        set(State.SMALL);
        animate(1, 0, 0);
    }

    void close() {
        set(State.CLOSED);
        animate(shrink, 1, side);
    }

    private void set(State next) {
        if (next == state) return;
        if (state == State.CLOSED) {   // comes up from below as a whole
            shrink = 0;
            away = 1;
            side = 0;
        }
        state = next;
        // Small or closed, the page is still there but cannot be used.
        content.setImportantForAccessibility(next == State.OPEN ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        listener.onPlayerState(next);
    }

    private void animate(float toShrink, float toAway, float toSide) {
        if (motion != null) motion.cancel();
        float fromShrink = shrink, fromAway = away, fromSide = side;
        motion = ValueAnimator.ofFloat(0, 1);
        // Goes on as fast as the finger was: this curve begins 3.6 times faster than it is on average.
        float way = Math.abs(toShrink - shrink) * way() + Math.abs(toAway - away) * (getHeight() - way() * shrink)
                + Math.abs(toSide - side);
        motion.setDuration(thrown == 0 ? 230 : (long) Math.max(120, Math.min(260, 3600 * way / thrown)));
        motion.setInterpolator(new DecelerateInterpolator(1.8f));
        thrown = 0;
        motion.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            shrink = fromShrink + (toShrink - fromShrink) * t;
            away = fromAway + (toAway - fromAway) * t;
            side = fromSide + (toSide - fromSide) * t;
            place();
        });
        motion.start();
    }

    /** How far down the bar is, which the page shrinks to. */
    private float way() {
        return Math.max(1, getHeight() - below - BAR_DP * dp);
    }

    /** Puts everything where {@link #shrink}, {@link #away} and {@link #side} say. */
    private void place() {
        int width = getWidth();
        int height = getHeight();
        if (width == 0 || height == 0) return;
        float barHeight = BAR_DP * dp;
        float top = way();                                  // of the bar
        float pictureTop = boxTop * width;
        float pictureHeight = Math.min(boxHeight * width, height * .8f);
        float scale = 1 + (barHeight / pictureHeight - 1) * shrink;
        float smallWidth = width * barHeight / pictureHeight;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        float x = rtl ? (width - smallWidth) * shrink : 0;
        float y = top * shrink;

        content.setScaleX(scale);
        content.setScaleY(scale);
        content.setTranslationX(x);
        content.setTranslationY(y - pictureTop * shrink * scale);
        cut.set(0, Math.round(pictureTop * shrink), width,
                Math.round(height + (pictureTop + pictureHeight - height) * shrink));
        content.setClipBounds(shrink == 0 ? null : cut);

        window.set(0, Math.round(y), width, Math.round(height + (top + barHeight - height) * shrink));
        float down = away * (height - y);
        // On its way down the small player must not show below its place.
        visible.set(0, window.top, width, Math.max(window.top, Math.min(window.bottom, Math.round(height - down))));
        setClipBounds(visible);
        setTranslationY(down);
        setTranslationX(side);
        setAlpha(1 - Math.min(.7f, Math.abs(side) / width));

        boolean all = shrink == 0 && away == 0 && side == 0;
        if (all != covering) {
            covering = all;
            listener.onCovering(all);
        }

        bar.setTranslationY(top);
        bar.setAlpha(Math.max(0, shrink * 2.5f - 1.5f));
        bar.setVisibility(shrink > .6f ? VISIBLE : INVISIBLE);
        int space = Math.round(smallWidth + 12 * dp);
        if (bar.getPaddingStart() != space) bar.setPaddingRelative(space, 0, bar.getPaddingEnd(), 0);
        invalidate();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        place();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (shrink < .98f) return;
        float bottom = getHeight() - below;
        float played = getWidth() * done;
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        canvas.drawRect(rtl ? getWidth() - played : 0, bottom - 2 * dp, rtl ? getWidth() : played, bottom, line);
    }

    // ---- What it shows ----

    void setPalette(Palette palette) {
        setBackgroundColor(palette.background);
        veil.setBackgroundColor(palette.background);
        bar.setBackgroundColor(palette.dark ? 0x14FFFFFF : 0x0A000000);
        line.setColor(palette.accent);
        title.setTextColor(palette.ink);
        artist.setTextColor(palette.muted);
        ColorStateList ink = ColorStateList.valueOf(palette.ink);
        playButton.setImageTintList(ink);
        ((ImageView) closeButton).setImageTintList(ink);
    }

    void setBelow(int height) {
        if (below == height) return;
        below = height;
        place();
    }

    void setBox(float top, float height) {
        if (height < .2f || height > 2.4f || top < 0 || top > 2) return;
        boxTop = top;
        boxHeight = height;
        if (motion == null || !motion.isRunning()) place();
    }

    void show(String name, String by, boolean playing, float part) {
        if (!name.contentEquals(title.getText())) title.setText(name);
        if (!by.contentEquals(artist.getText())) artist.setText(by);
        artist.setVisibility(by.isEmpty() ? GONE : VISIBLE);
        int icon = playing ? R.drawable.ic_pause : R.drawable.ic_play;
        if (icon != playIcon) {
            playIcon = icon;
            playButton.setImageResource(icon);
            playButton.setContentDescription(getContext().getString(playing ? R.string.pause : R.string.play));
        }
        float now = Math.max(0, Math.min(1, part));
        if (now == done) return;
        done = now;
        if (shrink >= .98f) invalidate();   // the line is only there while it is small
    }

    /** Hides the page until the new video is there. */
    void cover() {
        veil.animate().cancel();
        veil.setAlpha(1);
        veil.setVisibility(VISIBLE);
        veilHeight(LayoutParams.MATCH_PARENT);
        thumbnail.setImageDrawable(null);
        spinner.setAlpha(0);
        spinner.animate().alpha(1).setStartDelay(500).setDuration(200).start();   // not for quick ones
        LayoutParams size = (LayoutParams) thumbnail.getLayoutParams();
        int height = Math.round((getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels) * 9 / 16f);
        if (getHeight() > 0) height = Math.min(height, Math.round(getHeight() * .8f));   // as the site does on its side
        if (size.height != height) {
            size.height = height;
            thumbnail.setLayoutParams(size);
            spinner.getLayoutParams().height = height;
            spinner.requestLayout();
        }
        boxTop = 0;
        boxHeight = 9 / 16f;
    }

    /** Shows the new page already, while the picture stays in the place of the video. */
    void showPage() {
        if (veil.getVisibility() == VISIBLE) veilHeight(thumbnail.getLayoutParams().height);
    }

    private void veilHeight(int height) {
        if (veil.getLayoutParams().height == height) return;
        veil.getLayoutParams().height = height;
        veil.requestLayout();
    }

    void setThumbnail(Bitmap bitmap) {
        if (veil.getVisibility() == VISIBLE) thumbnail.setImageBitmap(bitmap);
    }

    void uncover() {
        if (veil.getVisibility() != VISIBLE) return;
        veil.animate().alpha(0).setDuration(140).withEndAction(() -> veil.setVisibility(GONE)).start();
    }

    // ---- Fingers ----

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && (state == State.CLOSED || !window.contains((int) event.getX(), (int) event.getY()))) return false;
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                begin(event);
                if (state == State.SMALL) return !on(playButton, event) && !on(closeButton, event);
            }
            case MotionEvent.ACTION_MOVE -> {
                if (speed != null) speed.addMovement(event);
                if (event.getPointerCount() > 1) inPicture = false;
                if (state != State.OPEN || !inPicture) return false;
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (dy > slop * 1.5f && dy > Math.abs(dx) * 1.7f) {
                    dragging = true;
                    downY = event.getY();
                    return true;
                }
            }
            default -> { }
        }
        return false;
    }

    private void begin(MotionEvent event) {
        downX = event.getX();
        downY = event.getY();
        dragging = sideways = false;
        startShrink = state == State.SMALL ? 1 : 0;
        float top = boxTop * getWidth();
        // The lowest part belongs to the page: that is where its time bar is.
        inPicture = downY >= top && downY < top + boxHeight * getWidth() * .82f;
        if (speed != null) speed.recycle();
        speed = VelocityTracker.obtain();
        speed.addMovement(event);
    }

    private boolean on(View view, MotionEvent event) {
        int[] here = new int[2];
        int[] there = new int[2];
        getLocationOnScreen(here);
        view.getLocationOnScreen(there);
        float x = event.getX() - (there[0] - here[0]);
        float y = event.getY() - (there[1] - here[1]);
        return x >= 0 && y >= 0 && x < view.getWidth() && y < view.getHeight();
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (speed == null) return false;
        // The view itself moves under the finger, so measure on the screen.
        MotionEvent still = MotionEvent.obtain(event);
        still.offsetLocation(getTranslationX(), getTranslationY());
        speed.addMovement(still);
        float dx = still.getX() - downX;
        float dy = still.getY() - downY;
        still.recycle();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE -> {
                if (!dragging && state == State.SMALL && Math.max(Math.abs(dx), Math.abs(dy)) > slop) {
                    dragging = true;
                    sideways = Math.abs(dx) > Math.abs(dy);
                }
                if (!dragging) return true;
                if (motion != null) motion.cancel();
                float way = way();
                if (sideways) {
                    side = dx;
                } else {
                    float to = startShrink + dy / way;
                    shrink = Math.max(0, Math.min(1, to));
                    away = state == State.SMALL && to > 1 ? Math.min(1, (to - 1) * way / (BAR_DP * dp + below)) : 0;
                }
                place();
            }
            case MotionEvent.ACTION_UP -> {
                speed.computeCurrentVelocity(1000);
                if (dragging) settle(speed.getXVelocity(), speed.getYVelocity());
                else if (state == State.SMALL) {
                    performClick();
                    open();
                }
                dragging = false;
            }
            case MotionEvent.ACTION_CANCEL -> {
                if (state == State.SMALL) minimise();
                else if (state == State.OPEN) open();
                dragging = false;
            }
            default -> { }
        }
        return true;
    }

    private void settle(float vx, float vy) {
        thrown = Math.abs(sideways ? vx : vy);
        if (sideways) {
            boolean gone = Math.abs(side) > getWidth() * .4f || Math.abs(vx) > fling && vx * side > 0;
            if (!gone) {
                minimise();
                return;
            }
            set(State.CLOSED);
            animate(1, 1, Math.signum(side) * getWidth());
        } else if (away > 0) {
            if (away > .4f || vy > fling) close(); else minimise();
        } else if (vy > fling || vy > -fling && shrink > (startShrink == 0 ? .3f : .7f)) {
            minimise();
        } else {
            open();
        }
    }
}
