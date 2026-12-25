package com.auditcafe.Tuber;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;

import java.util.Arrays;
import java.util.List;

/**
 * What the buttons of a headset and the lock screen act on. Also stops what plays when headphones are pulled out;
 * for calls and other players the WebView does that itself.
 */
final class Controls {
    private final Context context;
    private final Playback playback;
    private final MediaSession session;
    private List<Object> described;   // what the metadata says at present
    private List<Object> told;        // and the state, apart from the position
    private long toldPosition;
    private long toldTime;

    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            playback.command("pause", 0);
        }
    };

    /** @param stop what a headset's "stop" does */
    Controls(Context context, Runnable stop) {
        this.context = context;
        playback = Playback.get(context);
        session = new MediaSession(context, "Tuber");
        session.setSessionActivity(openApp(context));
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { playback.command("play", 0); }
            @Override public void onPause() { playback.command("pause", 0); }
            @Override public void onStop() { stop.run(); }
            @Override public void onSkipToNext() { playback.command("next", 0); }
            @Override public void onSkipToPrevious() { playback.command("previous", 0); }
            @Override public void onSeekTo(long ms) {
                playback.command("seek", ms / 1000.0);
            }
        });
        session.setActive(true);

        // System broadcast, so it arrives although the receiver is not exported.
        IntentFilter noisy = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(unplugged, noisy, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(unplugged, noisy);
    }

    MediaSession.Token token() {
        return session.getSessionToken();
    }

    void close() {
        context.unregisterReceiver(unplugged);
        session.release();
    }

    void update() {
        describe();
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        if (playback.duration > 0) actions |= PlaybackState.ACTION_SEEK_TO;
        if (playback.canNext) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
        if (playback.canPrevious) actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        // The system draws its controls anew for each of these, and counts the seconds by itself.
        List<Object> now = Arrays.asList(actions, playback.playing, playback.rate);
        long expected = toldPosition
                + (playback.playing ? (long) ((playback.positionTime - toldTime) * playback.rate) : 0);
        if (now.equals(told) && Math.abs(playback.positionMs - expected) < 500) return;
        told = now;
        toldPosition = playback.positionMs;
        toldTime = playback.positionTime;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playback.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        playback.positionMs, playback.playing ? (float) playback.rate : 0f,
                        playback.positionTime)
                .build());
    }

    private void describe() {
        List<Object> now = Arrays.asList(title(), playback.artist, playback.artwork,
                Math.round(playback.duration));   // it changes by fractions while a video loads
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

    String title() {
        return playback.title != null && !playback.title.isEmpty()
                ? playback.title : context.getString(R.string.playing);
    }

    static PendingIntent openApp(Context context) {
        return PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class).setAction(Intent.ACTION_MAIN), PendingIntent.FLAG_IMMUTABLE);
    }
}
