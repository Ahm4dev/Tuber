package com.auditcafe.Tuber;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Keeps the app alive while a video plays, and puts its controls in the notification and on the lock screen.
 * Shorts have none of this while background playback is off, as they then stop when they are out of sight.
 */
public class PlaybackService extends Service {
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION = 1;
    private static final long GAP_MS = 60_000;
    /** The page reports a new video piece by piece. What comes within this time is shown at once. */
    private static final long GATHER_MS = 120;
    private static final long GATHER_PICTURE_MS = 600;
    private static final String PLAY = "com.auditcafe.Tuber.PLAY";
    private static final String PAUSE = "com.auditcafe.Tuber.PAUSE";
    private static final String NEXT = "com.auditcafe.Tuber.NEXT";
    private static final String PREVIOUS = "com.auditcafe.Tuber.PREVIOUS";
    private static final String CLOSE = "com.auditcafe.Tuber.CLOSE";

    private final Runnable listener = this::update;
    private final Runnable show = this::show;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long changedAt;   // the first change that is not shown yet, or 0
    private Playback playback;
    private Controls controls;
    private PowerManager.WakeLock wakeLock;
    private boolean awake;
    private List<Object> notified;   // what the notification says at present

    @Override
    public void onCreate() {
        super.onCreate();
        playback = Playback.get(this);
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.channel_playback), NotificationManager.IMPORTANCE_LOW));

        controls = new Controls(this, () -> run(CLOSE));

        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tuber:playback");
        wakeLock.setReferenceCounted(false);

        if (playback.isActive()) controls.update();
        showNotification();   // at once: should playback end before onStartCommand, Android would call it a crash
        if (playback.listener == null) playback.listener = listener;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Android wants this for each start in the foreground, but not for the buttons.
        if (intent == null || intent.getAction() == null) showNotification();
        else run(intent.getAction());
        update();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Swiping the app away from the recents list means "stop". */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        run(CLOSE);
    }

    @Override
    public void onDestroy() {
        if (playback.listener == listener) playback.listener = null;
        handler.removeCallbacks(show);
        controls.close();
        wakeLock.release();
        super.onDestroy();
    }

    /** Whether there is still a video for it. If not, it ends; the next one may then start another at once. */
    private boolean needed() {
        if (playback.isActive() && playback.lasting) return true;
        if (playback.listener == listener) playback.listener = null;
        stopSelf();
        return false;
    }

    private void run(String action) {
        if (!needed()) return;
        switch (action) {
            case PLAY -> playback.command("play", 0);
            case PAUSE -> playback.command("pause", 0);
            case NEXT -> playback.command("next", 0);
            case PREVIOUS -> playback.command("previous", 0);
            case CLOSE -> {
                playback.command("pause", 0);
                stopSelf();
            }
            default -> { }
        }
    }

    private void update() {
        if (!needed()) return;
        if (playback.playing) {
            wakeLock.acquire();
            awake = true;
        } else if (awake) {
            awake = false;
            wakeLock.acquire(GAP_MS);   // the next video has to load, with the screen off as well
        }

        long now = SystemClock.uptimeMillis();
        if (changedAt == 0) changedAt = now;
        handler.removeCallbacks(show);
        handler.postAtTime(show, changedAt + (playback.artworkComing ? GATHER_PICTURE_MS : GATHER_MS));
    }

    /** Each of these makes the system draw the notification anew, so only what has changed, and all in one. */
    private void show() {
        changedAt = 0;
        if (!needed()) return;
        controls.update();
        if (content().equals(notified)) return;
        notified = content();
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
    }

    private List<Object> content() {
        return Arrays.asList(controls.title(), playback.artist, playback.artwork, playback.playing,
                playback.canNext, playback.canPrevious);
    }

    private void showNotification() {
        notified = content();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION, notification());
        }
    }

    private Notification notification() {
        List<Notification.Action> buttons = new ArrayList<>();
        if (playback.canPrevious) buttons.add(button(R.drawable.ic_previous, R.string.previous, PREVIOUS));
        int main = buttons.size();
        buttons.add(playback.playing
                ? button(R.drawable.ic_pause, R.string.pause, PAUSE)
                : button(R.drawable.ic_play, R.string.play, PLAY));
        if (playback.canNext) buttons.add(button(R.drawable.ic_next, R.string.next, NEXT));
        int last = buttons.size();
        buttons.add(button(R.drawable.ic_close, R.string.close, CLOSE));

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(getColor(R.color.mark))
                .setContentTitle(controls.title())
                .setContentText(playback.artist)
                .setLargeIcon(playback.artwork)
                .setContentIntent(Controls.openApp(this))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playback.playing)
                .setActions(buttons.toArray(new Notification.Action[0]))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(controls.token())
                        .setShowActionsInCompactView(main, last))
                .build();
    }

    private Notification.Action button(int icon, int label, String action) {
        PendingIntent intent = PendingIntent.getService(this, 0,
                new Intent(this, PlaybackService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), intent).build();
    }
}
