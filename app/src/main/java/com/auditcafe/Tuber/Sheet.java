package com.auditcafe.Tuber;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** The panel behind "More", which slides up from the bottom. */
class Sheet {
    private final Activity activity;
    private final Palette palette;
    private final Dialog dialog;
    private final LinearLayout rows;
    private final FrameLayout shade;
    private final float dp;

    Sheet(Activity activity, Palette palette) {
        this.activity = activity;
        this.palette = palette;
        dp = activity.getResources().getDisplayMetrics().density;
        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, (int) (18 * dp), 0, (int) (22 * dp));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(palette.raised);
        float round = 26 * dp;
        shape.setCornerRadii(new float[] {round, round, round, round, 0, 0, 0, 0});
        rows.setBackground(shape);
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(rows);
        // The shade is drawn here: with the system's own, its buttons would be white on a white sheet.
        shade = new FrameLayout(activity);
        shade.setBackgroundColor(0x73000000);
        shade.setOnClickListener(v -> dialog.dismiss());
        rows.setClickable(true);
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        shade.addView(scroll, new FrameLayout.LayoutParams(
                width > 600 * dp ? (int) (560 * dp) : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        dialog.setContentView(shade);
    }

    /** @param value what is set at present, shown at the end; may be null */
    Sheet action(int icon, int label, String value, Runnable action) {
        LinearLayout row = row(icon, activity.getString(label), true);
        if (value != null) {
            TextView end = new TextView(activity);
            end.setText(value);
            end.setTextSize(14);
            end.setSingleLine();
            end.setTextColor(palette.muted);
            row.addView(end);
        }
        row.setOnClickListener(v -> {
            dialog.dismiss();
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
            dialog.dismiss();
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
            rows.setPadding(0, (int) (18 * dp), 0, buttons + (int) (12 * dp));
            android.view.WindowInsetsController bars = window.getInsetsController();
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (bars != null) bars.setSystemBarsAppearance(palette.dark ? 0 : light, light);
            // Android 11 goes by the older flag.
            window.getDecorView().setSystemUiVisibility(
                    palette.dark ? 0 : android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        dialog.show();
        shade.setAlpha(0);
        shade.animate().alpha(1).setDuration(160).start();
        rows.setTranslationY(220 * dp);
        rows.setAlpha(0);
        rows.animate().translationY(0).alpha(1).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(2)).start();
    }
}
