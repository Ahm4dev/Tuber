package com.auditcafe.Tuber;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** The panel behind "More", which slides up from the bottom and can be pulled down again. */
class Sheet {
    private static final int SHADOW = 0x73;   // how dark the page behind it gets, up to 0xFF

    private final Activity activity;
    private final Palette palette;
    private final Dialog dialog;
    private final LinearLayout rows;
    private final ScrollView panel;   // holds the rows
    private final Shade shade;
    private final ColorDrawable shadow = new ColorDrawable(Color.BLACK);
    private final float dp;
    private ValueAnimator motion;
    private float down;               // how far the panel is from its place
    private boolean closing;

    Sheet(Activity activity, Palette palette) {
        this.activity = activity;
        this.palette = palette;
        dp = activity.getResources().getDisplayMetrics().density;
        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, (int) (8 * dp), 0, (int) (22 * dp));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(palette.raised);
        float round = 26 * dp;
        shape.setCornerRadii(new float[] {round, round, round, round, 0, 0, 0, 0});
        rows.setBackground(shape);
        View handle = new View(activity);   // shows that it can be pulled
        GradientDrawable bar = new GradientDrawable();
        bar.setColor(palette.muted);
        bar.setCornerRadius(2 * dp);
        handle.setBackground(bar);
        handle.setAlpha(.45f);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams((int) (32 * dp), (int) (4 * dp));
        middle.gravity = Gravity.CENTER_HORIZONTAL;
        middle.bottomMargin = (int) (8 * dp);
        rows.addView(handle, middle);
        dialog = new Dialog(activity) {
            @Override
            public void cancel() {   // "back"
                close();
            }
        };
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        panel = new ScrollView(activity);
        panel.setVerticalScrollBarEnabled(false);
        panel.addView(rows);
        // The shade is drawn here: with the system's own, its buttons would be white on a white sheet.
        shade = new Shade(activity);
        shade.setBackground(shadow);
        shade.setOnClickListener(v -> close());
        rows.setClickable(true);
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        shade.addView(panel, new FrameLayout.LayoutParams(
                width > 600 * dp ? (int) (560 * dp) : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        dialog.setContentView(shade);
    }

    /** @param value what is set at present, shown at the end; may be null */
    Sheet action(int icon, int label, String value, Runnable action) {
        return action(icon, activity.getString(label), value, action);
    }

    Sheet action(int icon, CharSequence label, String value, Runnable action) {
        LinearLayout row = row(icon, label, true);
        if (value != null) {
            TextView end = new TextView(activity);
            end.setText(value);
            end.setTextSize(14);
            end.setSingleLine();
            end.setTextColor(palette.muted);
            row.addView(end);
        }
        row.setOnClickListener(v -> {
            close();
            action.run();
        });
        return this;
    }

    Sheet heading(int text) {
        LinearLayout row = row(0, activity.getString(text), true);
        TextView label = (TextView) row.getChildAt(0);
        label.setTextSize(18);
        label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        row.setBackground(null);
        return this;
    }

    /** One of several, with a line that says what it does. */
    Sheet choice(int label, int note, boolean chosen, Runnable action) {
        android.text.SpannableStringBuilder both = new android.text.SpannableStringBuilder(activity.getString(label));
        int from = both.length();
        both.append('\n').append(activity.getString(note));
        both.setSpan(new android.text.style.RelativeSizeSpan(.8f), from, both.length(), 0);
        both.setSpan(new android.text.style.ForegroundColorSpan(palette.muted), from, both.length(), 0);
        return choice(both, chosen, action);
    }

    Sheet choice(CharSequence label, boolean chosen, Runnable action) {
        LinearLayout row = row(0, label, true);
        row.setMinimumHeight((int) (48 * dp));
        row.setPadding(row.getPaddingLeft(), (int) (7 * dp), row.getPaddingRight(), (int) (7 * dp));
        android.widget.RadioButton mark = new android.widget.RadioButton(activity);
        mark.setChecked(chosen);
        mark.setClickable(false);
        mark.setFocusable(false);
        mark.setButtonTintList(ColorStateList.valueOf(chosen ? palette.accent : palette.muted));
        row.addView(mark);
        row.setOnClickListener(v -> {
            close();
            action.run();
        });
        return this;
    }

    Sheet toggle(int icon, int label, boolean enabled, boolean on, Runnable action) {
        LinearLayout row = row(icon, activity.getString(label), enabled);
        Switch toggle = new Switch(activity);
        toggle.setChecked(on);
        toggle.setClickable(false);
        toggle.setFocusable(false);
        int[][] states = {{android.R.attr.state_checked}, {}};
        toggle.setThumbTintList(new ColorStateList(states, new int[] {palette.accent, palette.muted}));
        toggle.setTrackTintList(new ColorStateList(states, new int[] {palette.accent, palette.muted}));
        row.addView(toggle);
        row.setOnClickListener(v -> {
            toggle.toggle();
            action.run();
        });
        return this;
    }

    private LinearLayout row(int icon, CharSequence label, boolean enabled) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight((int) (54 * dp));
        row.setPadding((int) (24 * dp), 0, (int) (24 * dp), 0);
        android.util.TypedValue ripple = new android.util.TypedValue();
        activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        if (icon != 0) {
            android.widget.ImageView image = new android.widget.ImageView(activity);
            image.setImageResource(icon);
            image.setImageTintList(ColorStateList.valueOf(palette.ink));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams((int) (24 * dp), (int) (24 * dp));
            size.setMarginEnd((int) (18 * dp));
            row.addView(image, size);
        }
        TextView text = new TextView(activity);
        text.setText(label);
        text.setTextSize(16);
        text.setTextColor(palette.ink);
        text.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);   // "720p" too, among words in Arabic
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setEnabled(enabled);
        row.setAlpha(enabled ? 1 : .4f);
        rows.addView(row);
        return row;
    }

    void show() {
        Window window = dialog.getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.getDecorView().setPadding(0, 0, 0, 0);
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        if (android.os.Build.VERSION.SDK_INT >= 30) {   // down to the edge of the screen, behind the system's buttons
            window.setDecorFitsSystemWindows(false);
            WindowManager.LayoutParams params = window.getAttributes();
            params.setFitInsetsTypes(0);
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(params);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(android.graphics.Color.TRANSPARENT);
            window.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            android.view.WindowInsets insets = activity.getWindow().getDecorView().getRootWindowInsets();
            int buttons = insets == null ? 0 : insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
            int top = insets == null ? 0 : insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
            shade.setPadding(0, top, 0, 0);   // a long sheet stops below the clock
            rows.setPadding(0, rows.getPaddingTop(), 0, buttons + (int) (12 * dp));
            android.view.WindowInsetsController bars = window.getInsetsController();
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (bars != null) bars.setSystemBarsAppearance(palette.dark ? 0 : light, light);
            // Android 11 goes by the older flag.
            window.getDecorView().setSystemUiVisibility(
                    palette.dark ? 0 : android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        panel.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {   // its height is known from here on
                panel.getViewTreeObserver().removeOnPreDrawListener(this);
                place(panel.getHeight());
                move(0, 260);
                return true;
            }
        });
        dialog.show();
    }

    /** Slides down out of sight. What lies behind it can already be used meanwhile. */
    private void close() {
        if (closing) return;
        closing = true;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        move(panel.getHeight(), 180);
    }

    private void move(float to, long ms) {
        if (motion != null) motion.cancel();
        motion = ValueAnimator.ofFloat(down, to);
        motion.setDuration(ms);
        motion.setInterpolator(new DecelerateInterpolator(closing ? 1.2f : 2));
        motion.addUpdateListener(a -> {
            place((float) a.getAnimatedValue());
            // Android has removed the window itself if that of the app is gone.
            if (closing && a.getAnimatedFraction() == 1 && !activity.isDestroyed()) dialog.dismiss();
        });
        motion.start();
    }

    private void place(float way) {
        down = way;
        panel.setTranslationY(way);
        shadow.setAlpha(Math.round(SHADOW * (1 - Math.min(1, way / Math.max(1, panel.getHeight())))));
    }

    /** All around the panel: a tap closes that, and a finger that pulls the panel down takes it along. */
    private final class Shade extends FrameLayout {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final int fling = ViewConfiguration.get(getContext()).getScaledMinimumFlingVelocity() * 6;
        private final VelocityTracker speed = VelocityTracker.obtain();
        private float fromX, fromY;
        private boolean pulling;

        Shade(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                fromX = event.getX();
                fromY = event.getY();
                pulling = false;
                speed.clear();
            }
            speed.addMovement(event);
            float way = event.getY() - fromY;
            // The rows scroll as well if there are too many for the screen.
            if (way > slop && way > Math.abs(event.getX() - fromX) && !panel.canScrollVertically(-1)) {
                pulling = true;
                fromY = event.getY() - down;
                if (motion != null) motion.cancel();
            }
            return pulling;
        }

        @SuppressLint("ClickableViewAccessibility")   // taps go the usual way
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!pulling) return super.onTouchEvent(event);
            speed.addMovement(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> place(Math.max(0, event.getY() - fromY));
                case MotionEvent.ACTION_UP -> {
                    speed.computeCurrentVelocity(1000);
                    float now = speed.getYVelocity();
                    if (now > fling || now > -fling && down > panel.getHeight() * .4f) close(); else move(0, 200);
                }
                case MotionEvent.ACTION_CANCEL -> move(0, 200);
                default -> { }
            }
            return true;
        }
    }
}
