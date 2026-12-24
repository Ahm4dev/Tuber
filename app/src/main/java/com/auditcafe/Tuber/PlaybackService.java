package com.auditcafe.Tuber;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Keeps the app alive while something plays, and puts the controls in the notification, on the
 * lock screen and on headset buttons. The WebView itself pauses for calls and other players.
 */
public class PlaybackService extends Service {
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION = 1;
    private static final long GAP_MS = 60_000;
    private static final String PLAY = "com.auditcafe.Tuber.PLAY";
    private static final String PAUSE = "com.auditcafe.Tuber.PAUSE";
    private static final String NEXT = "com.auditcafe.Tuber.NEXT";
    private static final String PREVIOUS = "com.auditcafe.Tuber.PREVIOUS";
    private static final String CLOSE = "com.auditcafe.Tuber.CLOSE";

    private Playback playback;
    private MediaSession session;
    private PowerManager.WakeLock wakeLock;
    private boolean awake;
    private List<Object> described;   // what the metadata says at present
    private List<Object> notified;    // and the notification

    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            run(PAUSE);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        playback = Playback.get(this);
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.channel_playback), NotificationManager.IMPORTANCE_LOW));

        session = new MediaSession(this, "Tuber");
        session.setSessionActivity(openApp());
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { run(PLAY); }
            @Override public void onPause() { run(PAUSE); }
            @Override public void onStop() { run(CLOSE); }
            @Override public void onSkipToNext() { run(NEXT); }
            @Override public void onSkipToPrevious() { run(PREVIOUS); }
            @Override public void onSeekTo(long ms) {
                playback.command("seek", ms / 1000.0);
            }
        });
        session.setActive(true);

        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tuber:playback");
        wakeLock.setReferenceCounted(false);

        // System broadcast, so it arrives although the receiver is not exported.
        IntentFilter noisy = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unplugged, noisy, RECEIVER_NOT_EXPORTED);
        else registerReceiver(unplugged, noisy);

        showNotification();   // at once: should playback end before onStartCommand, Android would call it a crash
        playback.listener = this::update;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        showNotification();
        if (intent != null && intent.getAction() != null) run(intent.getAction());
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
        playback.listener = null;
        unregisterReceiver(unplugged);
        wakeLock.release();
        session.release();
        super.onDestroy();
    }

    private void run(String action) {
        if (!playback.isActive()) {
            stopSelf();
            return;
        }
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
        if (!playback.isActive()) {
            stopSelf();
            return;
        }
        if (playback.playing) {
            wakeLock.acquire();
            awake = true;
        } else if (awake) {
            awake = false;
            wakeLock.acquire(GAP_MS);   // the next video has to load, with the screen off as well
        }

        describe();

        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        if (playback.duration > 0) actions |= PlaybackState.ACTION_SEEK_TO;
        if (playback.canNext) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
        if (playback.canPrevious) actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playback.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        playback.positionMs, playback.playing ? (float) playback.rate : 0f,
                        playback.positionTime)
                .build());
        // Both carry a picture to other processes, and the page has something to say several times for each video.
        List<Object> now = Arrays.asList(title(), playback.artist, playback.artwork, playback.playing,
                playback.canNext, playback.canPrevious);
        if (now.equals(notified)) return;
        notified = now;
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
    }

    private void describe() {
        List<Object> now = Arrays.asList(title(), playback.artist, playback.artwork, playback.duration);
        if (now.equals(described)) return;
        described = now;
        MediaMetadata.Builder metadata = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title())
                .putString(MediaMetadata.METADATA_KEY_ARTIST, playback.artist);
        if (playback.duration > 0 && !Double.isInfinite(playback.duration)) {
            metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, (long) (playback.duration * 1000));
        }
        if (playback.artwork != null) {
            metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, playback.artwork);
        }
        session.setMetadata(metadata.build());
    }

    private void showNotification() {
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
                .setContentTitle(title())
                .setContentText(playback.artist)
                .setLargeIcon(playback.artwork)
                .setContentIntent(openApp())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playback.playing)
                .setActions(buttons.toArray(new Notification.Action[0]))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(main, last))
                .build();
    }

    private Notification.Action button(int icon, int label, String action) {
        PendingIntent intent = PendingIntent.getService(this, 0,
                new Intent(this, PlaybackService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), intent).build();
    }

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN), PendingIntent.FLAG_IMMUTABLE);
    }

    private String title() {
        return playback.title != null && !playback.title.isEmpty()
                ? playback.title : getString(R.string.playing);
    }
}
