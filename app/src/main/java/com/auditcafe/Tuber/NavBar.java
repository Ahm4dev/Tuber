package com.auditcafe.Tuber;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The bar at the bottom. The icon of the section that is open is a filled one. */
public class NavBar extends LinearLayout {
    static final int HOME = 0;
    static final int SHORTS = 1;
    static final int SUBS = 2;
    static final int YOU = 3;
    static final int MORE = 4;

    private static final int[] ICONS = {R.drawable.nav_home, R.drawable.nav_shorts, R.drawable.nav_subs,
            R.drawable.nav_you, R.drawable.nav_more};
    private static final int[] CHOSEN = {R.drawable.nav_home_on, R.drawable.nav_shorts_on, R.drawable.nav_subs_on,
            R.drawable.nav_you_on, R.drawable.nav_more};
    private static final int[] LABELS = {R.string.nav_home, R.string.nav_shorts, R.string.nav_subs,
            R.string.nav_you, R.string.nav_more};

    private static final android.graphics.Typeface BOLD =
            android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL);

    interface Listener {
        void onTab(int tab);
    }

    private final Paint line = new Paint();
    private final float dp = getResources().getDisplayMetrics().density;
    private int selected = HOME;
    private Palette palette = new Palette(0xFFFFFFFF);
    Listener listener;

    public NavBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
        for (int i = 0; i < ICONS.length; i++) addView(item(i), new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        colour();
    }

    private LinearLayout item(int index) {
        LinearLayout item = new LinearLayout(getContext());
        item.setOrientation(VERTICAL);
        item.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(getContext());
        icon.setImageResource(ICONS[index]);
        item.addView(icon, new LayoutParams((int) (24 * dp), (int) (24 * dp)));
        TextView label = new TextView(getContext());
        label.setText(LABELS[index]);
        label.setTextSize(10.5f);
        label.setSingleLine();
        label.setPadding(0, (int) (2 * dp), 0, 0);
        item.addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        item.setContentDescription(label.getText());
        android.util.TypedValue ripple = new android.util.TypedValue();
        getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        item.setBackgroundResource(ripple.resourceId);
        item.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            ((LinearLayout) v).getChildAt(0).animate().scaleX(.8f).scaleY(.8f).setDuration(70).withEndAction(() ->
                    ((LinearLayout) v).getChildAt(0).animate().scaleX(1).scaleY(1).setDuration(130).start()).start();
            if (listener != null) listener.onTab(index);
        });
        return item;
    }

    void select(int tab) {
        if (tab == selected) return;
        selected = tab;
        colour();
    }

    private boolean bare;

    /** Under Shorts: white icons and nothing else. */
    void setBare(boolean on) {
        if (bare == on) return;
        bare = on;
        for (int i = 0; i < getChildCount(); i++) {
            LinearLayout item = (LinearLayout) getChildAt(i);
            item.getChildAt(1).setVisibility(on ? GONE : VISIBLE);
            LayoutParams size = (LayoutParams) item.getChildAt(0).getLayoutParams();
            size.width = size.height = (int) ((on ? 27 : 24) * dp);
            item.getChildAt(0).setLayoutParams(size);
        }
        colour();
    }

    private Bitmap face;

    /** The picture of the account, or null for none. */
    void setFace(Bitmap picture) {
        face = picture;
        colour();
    }

    /** A round picture, with a ring if there is a colour for it. */
    private final class Face extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Bitmap picture;
        private final boolean ringed;

        Face(Bitmap picture, int colour) {
            this.picture = picture;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2 * dp);
            ring.setColor(colour);
            ringed = colour != 0;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect box = getBounds();
            float half = box.width() / 2f;
            BitmapShader shader = new BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix fit = new Matrix();
            fit.setScale(box.width() / (float) picture.getWidth(), box.height() / (float) picture.getHeight());
            fit.postTranslate(box.left, box.top);
            shader.setLocalMatrix(fit);
            paint.setShader(shader);
            canvas.drawCircle(box.exactCenterX(), box.exactCenterY(), ringed ? half - 3 * dp : half, paint);
            if (ringed) canvas.drawCircle(box.exactCenterX(), box.exactCenterY(), half - dp, ring);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter filter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    void setPalette(Palette palette) {
        this.palette = palette;
        setBackgroundColor(palette.background);
        colour();
    }

    private void colour() {
        for (int i = 0; i < getChildCount(); i++) {
            LinearLayout item = (LinearLayout) getChildAt(i);
            int colour = bare ? 0xFFFFFFFF : palette.ink;
            ImageView icon = (ImageView) item.getChildAt(0);
            if (i == YOU && face != null) {
                icon.setImageTintList(null);
                icon.setImageDrawable(new Face(face, i == selected ? colour : 0));
            } else {
                icon.setImageResource(i == selected ? CHOSEN[i] : ICONS[i]);
                icon.setImageTintList(ColorStateList.valueOf(colour));
            }
            TextView label = (TextView) item.getChildAt(1);
            label.setTextColor(colour);
            label.setTypeface(i == selected ? BOLD : android.graphics.Typeface.DEFAULT);
            item.setSelected(i == selected);
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (bare) return;
        line.setColor(palette.dark ? 0x1FFFFFFF : 0x14000000);
        canvas.drawRect(0, 0, getWidth(), Math.max(1, dp / 2), line);
    }
}
