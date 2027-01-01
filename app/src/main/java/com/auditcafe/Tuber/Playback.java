package com.auditcafe.Tuber;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** What the page is playing now, as assets/page.js reports it. Main thread only. */
class Playback {
    /** A page drops its video between two videos; wait this long before giving up. */
    private static final long IDLE_MS = 30_000;
    /**
     * And this long while the app is out of sight, where the connection may be gone for a while and
     * Android does not let the service start again.
     */
    private static final long IDLE_HIDDEN_MS = 5 * 60_000;

    private static Playback instance;

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService loader = Executors.newFixedThreadPool(2);   // a slow one does not hold up the next
    /** The last few: a video's picture is wanted by the player first, and then for the notification. */
    private final LruCache<String, Bitmap> pictures = new LruCache<>(4);
    private final Runnable giveUp = this::end;
    private boolean active;
    private String artworkUrl;

    /** The app is out of sight. */
    boolean hidden;
    /** What plays may go on then: a video, and Shorts if that is switched on. It takes a service and its notification. */
    boolean lasting;
    boolean playing;
    String title;
    String artist;
    Bitmap artwork;
    /** The picture of a new video is still on its way. */
    boolean artworkComing;
    boolean canNext;
    boolean canPrevious;
    double duration;
    double rate = 1;
    long positionMs;
    long positionTime = SystemClock.elapsedRealtime();
    int videoWidth;
    int videoHeight;

    /** The running service, or what stands in for it with Shorts that are not to go on, which wants to hear about changes. */
    Runnable listener;
    /** The window, which shows the small player. */
    Runnable window;
    /** Runs a script in the page, while there is one. */
    Consumer<String> page;

    private Playback(Context context) {
        this.context = context;
    }

    static Playback get(Context context) {
        if (instance == null) instance = new Playback(context.getApplicationContext());
        return instance;
    }

    boolean isActive() {
        return active;
    }

    /** @param action play, pause, next, previous or seek */
    void command(String action, double seconds) {
        if (page != null) page.accept("window.tuberMedia?.('" + action + "'," + seconds + ")");
    }

    void end() {
        handler.removeCallbacks(giveUp);
        active = playing = canNext = canPrevious = false;
        title = artist = artworkUrl = null;
        artwork = null;
        artworkComing = false;
        duration = 0;
        positionMs = 0;
        videoWidth = videoHeight = 0;
        changed();
    }

    void report(JSONObject state, boolean lasting) {
        if (active && lasting != this.lasting) end();   // a video after a Short, or the other way round
        this.lasting = lasting;
        handler.removeCallbacks(giveUp);
        if (!state.optBoolean("active")) {
            if (!active) return;
            playing = false;
            handler.postDelayed(giveUp, hidden ? IDLE_HIDDEN_MS : IDLE_MS);
            changed();
            return;
        }
        active = true;
        playing = state.optBoolean("playing");
        title = state.optString("title");
        artist = state.optString("artist");
        canNext = state.optBoolean("next");
        canPrevious = state.optBoolean("previous");
        duration = state.optDouble("duration", 0);
        rate = state.optDouble("rate", 1);
        positionMs = (long) (state.optDouble("position", 0) * 1000);
        positionTime = SystemClock.elapsedRealtime();
        videoWidth = state.optInt("width");
        videoHeight = state.optInt("height");
        if (lasting) loadArtwork(state.optString("artwork"));
        changed();
        if (!playing || listener != null) return;
        if (lasting) {
            try {
                context.startForegroundService(new Intent(context, PlaybackService.class));
            } catch (IllegalStateException e) {
                // Android 12+ refuses this when playback begins while the app is not visible.
                Log.w("Tuber", "Playback service not started", e);
            }
        } else {
            Controls controls = new Controls(context, () -> command("pause", 0));
            listener = () -> {
                if (active) {
                    controls.update();
                } else {
                    controls.close();
                    listener = null;
                }
            };
            listener.run();
        }
    }

    private void changed() {
        if (listener != null) listener.run();
        if (window != null) window.run();
    }

    /** Where playback is now, in milliseconds. */
    long position() {
        return playing ? positionMs + (long) ((SystemClock.elapsedRealtime() - positionTime) * rate) : positionMs;
    }

    private void loadArtwork(String address) {
        if (Objects.equals(address, artworkUrl)) return;
        artworkUrl = address;
        artwork = null;
        artworkComing = true;
        loadPicture(address, bitmap -> {
            if (!address.equals(artworkUrl)) return;
            artwork = forNotification(bitmap);
            artworkComing = false;
            changed();
        });
    }

    /** Without the black bars above and below, and in memory that other processes can read without a copy. */
    private static Bitmap forNotification(Bitmap whole) {
        int height = Math.min(whole.getHeight(), whole.getWidth() * 9 / 16);
        Bitmap cut = Bitmap.createBitmap(whole, 0, (whole.getHeight() - height) / 2, whole.getWidth(), height);
        return Build.VERSION.SDK_INT >= 31 ? cut.asShared() : cut;
    }

    static String pictureOf(String id) {
        return "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
    }

    /** For a video that a finger lies on: it is most likely opened next. */
    void warmPicture(String id) {
        if (id.matches("[\\w-]{6,20}")) loadPicture(pictureOf(id), picture -> { });
    }

    void loadPicture(String address, Consumer<Bitmap> done) {
        if (!address.startsWith("https://")) return;
        Bitmap known = pictures.get(address);
        if (known != null) {
            done.accept(known);
            return;
        }
        loader.execute(() -> {
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
                connection.setConnectTimeout(10_000);
                connection.setReadTimeout(10_000);
                try (InputStream in = connection.getInputStream()) {
                    Bitmap bitmap = BitmapFactory.decodeStream(in);
                    if (bitmap != null) handler.post(() -> {
                        pictures.put(address, bitmap);
                        done.accept(bitmap);
                    });
                } finally {
                    connection.disconnect();
                }
            } catch (IOException e) {
                Log.w("Tuber", "No picture", e);
            }
        });
    }
}
