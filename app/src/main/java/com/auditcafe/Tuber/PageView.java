package com.auditcafe.Tuber;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;

import androidx.webkit.ScriptHandler;

import java.util.ArrayList;
import java.util.List;

/** A page, drawn by the WebView that is part of the phone. */
public class PageView extends WebView {
    Links.Kind kind = Links.Kind.LIST;
    /** True once this touch has pulled at a page that cannot scroll up further. */
    boolean atTop;
    /** While true, the page is not told that its window went out of sight, so playback goes on. */
    boolean keepAlive;
    /** Where the page is; also right after it has moved by itself. */
    String url = "";
    String failedUrl;
    int color;
    /** Read by the engine's own threads: whether uBlock may look at this page's requests. */
    volatile boolean onYouTube;
    /** The session changed since this page was loaded, so it has to be loaded again. */
    boolean stale;
    /** Shorts that were made ready and have not been shown. */
    boolean waiting;
    /** Entirely behind another page, so there is no need to draw it. */
    boolean unseen;
    /** page.js runs in it, so it can be told where to go. */
    boolean alive;
    /** It is busy getting ready, which keeps the thread that all pages share. */
    boolean loading;
    long loadedAt;
    final List<ScriptHandler> scripts = new ArrayList<>();

    public PageView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public void loadUrl(String address) {
        failedUrl = null;
        stale = false;
        waiting = false;
        alive = false;
        loading = true;
        loadedAt = SystemClock.elapsedRealtime();
        at(address);
        super.loadUrl(address);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (kind == Links.Kind.SHORTS) unseen = false;
    }

    void at(String address) {
        url = address;
        onYouTube = Links.isYouTube(Uri.parse(address));
    }

    void run(String script) {
        evaluateJavascript(script, null);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) atTop = false;
        return super.onTouchEvent(event);
    }

    @Override
    protected void onOverScrolled(int x, int y, boolean clampedX, boolean clampedY) {
        super.onOverScrolled(x, y, clampedX, clampedY);
        if (clampedY && y <= 0) atTop = true;
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        if (visibility == View.VISIBLE || !keepAlive) super.onWindowVisibilityChanged(visibility);
    }

    /** Nothing around it is cut off for the sake of Shorts, so it would paint its colour over the status bar. */
    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        setClipBounds(new android.graphics.Rect(0, 0, width, height));
    }
}
