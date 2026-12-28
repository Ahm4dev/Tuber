package com.auditcafe.Tuber;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Queue;

/**
 * Downloads videos one after the other, also while the app is out of sight. The files are the ones
 * YouTube plays, so nothing is added to them: no logo and no closing screen. Android itself puts
 * picture and sound together, without encoding them again.
 */
public class DownloadService extends Service {
    record Job(String title, String id, Formats.Choice choice) {}

    private static final String CHANNEL = "downloads";
    private static final String CANCEL = "com.auditcafe.Tuber.CANCEL";
    private static final int NOTIFICATION = 2;
    private static final int FIRST_RESULT = 100;
    private static final String FOLDER = "Tuber";
    /** YouTube slows down whoever asks for a large file in one piece. */
    private static final long PIECE = 8 << 20;
    private static final int TRIES = 6;

    // YouTube's app for the Vision Pro is answered with plain addresses of the files. Should downloads stop
    // working, compare this with "visionos" in yt-dlp's yt_dlp/extractor/youtube/_base.py.
    private static final String PLAYER = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String CLIENT_NUMBER = "101";
    private static final String CLIENT_VERSION = "1.02";
    private static final String AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 "
            + "(KHTML, like Gecko) Version/26.0 Safari/605.1.15";

    private static final Queue<Job> QUEUE = new ArrayDeque<>();   // used by the main thread only
    private static int results;

    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wakeLock;
    private Job job;                     // the one being downloaded
    private volatile boolean cancelled;
    private volatile boolean destroyed;
    private long done;
    private long shownAt;

    /**
     * Asks YouTube which files there are for a video. Not for the main thread.
     *
     * @param visitor what the page is known by to YouTube, may be empty
     */
    static JSONObject ask(String id, String visitor) throws IOException, JSONException {
        JSONObject client = new JSONObject().put("clientName", "VISIONOS").put("clientVersion", CLIENT_VERSION)
                .put("deviceMake", "Apple").put("deviceModel", "RealityDevice17,1")
                .put("osName", "visionOS").put("osVersion", "26.5.23O471").put("userAgent", AGENT)
                .put("hl", Locale.getDefault().getLanguage());
        if (!visitor.isEmpty()) client.put("visitorData", visitor);
        byte[] body = new JSONObject().put("context", new JSONObject().put("client", client)).put("videoId", id)
                .put("contentCheckOk", true).put("racyCheckOk", true).toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = connect(PLAYER);
        try {
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Origin", "https://www.youtube.com");
            connection.setRequestProperty("X-YouTube-Client-Name", CLIENT_NUMBER);
            connection.setRequestProperty("X-YouTube-Client-Version", CLIENT_VERSION);
            if (!visitor.isEmpty()) connection.setRequestProperty("X-Goog-Visitor-Id", visitor);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            if (connection.getResponseCode() != 200) throw new IOException("HTTP " + connection.getResponseCode());
            return new JSONObject(Blocker.text(connection.getInputStream()));
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection connect(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(20_000);
        connection.setRequestProperty("User-Agent", AGENT);
        return connection;
    }

    static void start(Context context, Job job) {
        QUEUE.add(job);
        context.startForegroundService(new Intent(context, DownloadService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW));
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tuber:download");
        wakeLock.setReferenceCounted(false);
        App.delete(folder());   // left by one that Android has cut off
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && CANCEL.equals(intent.getAction())) {
            cancelled = true;
            if (job == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, progress(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION, progress(0));
        }
        if (job == null) next();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Android 15 and later allow this for six hours a day. */
    @Override
    public void onTimeout(int startId, int type) {
        QUEUE.clear();
        cancelled = true;
        stopSelf();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        cancelled = true;
        wakeLock.release();
        super.onDestroy();
    }

    private void next() {
        job = QUEUE.poll();
        if (job == null) {
            stopSelf();
            return;
        }
        cancelled = false;
        done = 0;
        shownAt = 0;
        wakeLock.acquire(6 * 60 * 60 * 1000L);
        Job now = job;
        new Thread(() -> {
            Uri saved = null;
            try {
                saved = download(now);
            } catch (IOException | RuntimeException e) {   // the latter is how Android's media classes report trouble
                if (!cancelled) Log.w("Tuber", "Download failed", e);
            }
            App.delete(folder());
            Uri result = saved;
            main.post(() -> {
                if (result != null || !cancelled) showResult(now, result);
                if (!destroyed) next();
            });
        }, "download").start();
    }

    private File folder() {
        return new File(getFilesDir(), "downloads");
    }

    private Uri download(Job job) throws IOException {
        File folder = folder();
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("No folder");
        Formats.Choice choice = job.choice;
        File picture = choice.picture() == null ? null : new File(folder, "picture");
        File sound = choice.sound() == null ? null : new File(folder, "sound");
        if (picture != null) fetch(choice.picture(), picture);
        if (sound != null) fetch(choice.sound(), sound);
        return save(job, picture, sound);
    }

    /** Goes on where it was after an interruption. */
    private void fetch(Formats.Stream stream, File file) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long have = 0;
        int failures = 0;
        try (OutputStream out = new FileOutputStream(file)) {
            while (have < stream.size()) {
                HttpURLConnection connection = connect(stream.url());
                try {
                    long end = Math.min(have + PIECE, stream.size()) - 1;
                    connection.setRequestProperty("Range", "bytes=" + have + "-" + end);
                    connection.setRequestProperty("Accept-Encoding", "identity");
                    int code = connection.getResponseCode();
                    if (code != 206) {
                        if (code < 500) throw new Refused(code);
                        throw new IOException("HTTP " + code);
                    }
                    try (InputStream in = connection.getInputStream()) {
                        for (int count; (count = in.read(buffer)) > 0; ) {
                            check();
                            try {
                                out.write(buffer, 0, count);
                            } catch (IOException e) {
                                throw new Full(e);   // to ask again would not help
                            }
                            have += count;
                            done += count;
                            failures = 0;
                            showProgress();
                        }
                    }
                    if (have <= end) throw new IOException("Cut off");
                } catch (Refused | Full e) {
                    throw e;
                } catch (IOException e) {
                    check();
                    if (++failures >= TRIES) throw e;
                    for (long wait = 1000L << failures; wait > 0; wait -= 200) {
                        check();
                        SystemClock.sleep(200);
                    }
                } finally {
                    connection.disconnect();
                }
            }
        }
    }

    private static final class Refused extends IOException {
        Refused(int code) {
            super("HTTP " + code);
        }
    }

    private static final class Full extends IOException {
        Full(IOException cause) {
            super(cause);
        }
    }

    private void check() throws IOException {
        if (cancelled) throw new IOException("Cancelled");
    }

    /** Puts it where the gallery, or the music app, finds it. */
    private Uri save(Job job, File picture, File sound) throws IOException {
        boolean video = picture != null;
        String extension = job.choice.extension();
        String title = Formats.fileName(job.title, job.id);
        String known = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        String type = known != null ? known : video ? "video/" + extension : "audio/mp4";
        String shelf = video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC;

        if (Build.VERSION.SDK_INT < 29) {
            File folder = new File(Environment.getExternalStoragePublicDirectory(shelf), FOLDER);
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("No folder");
            File file = new File(folder, title + "." + extension);
            for (int i = 1; file.exists(); i++) file = new File(folder, title + " (" + i + ")." + extension);
            try (ParcelFileDescriptor out = ParcelFileDescriptor.open(file,
                    ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE)) {
                write(job.choice, picture, sound, out);
            } catch (IOException | RuntimeException e) {
                file.delete();
                throw e;
            }
            return scan(file, type);
        }

        ContentResolver files = getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, title + "." + extension);
        values.put(MediaStore.MediaColumns.MIME_TYPE, type);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, shelf + "/" + FOLDER);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = files.insert(video ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        if (uri == null) throw new IOException("Not accepted");
        try {
            try (ParcelFileDescriptor out = files.openFileDescriptor(uri, "rw")) {
                if (out == null) throw new IOException("No file");
                write(job.choice, picture, sound, out);
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            files.update(uri, values, null, null);
            return uri;
        } catch (IOException | RuntimeException e) {
            files.delete(uri, null, null);
            throw e;
        }
    }

    private Uri scan(File file, String type) {
        MediaScannerConnection.scanFile(this, new String[] {file.getPath()}, new String[] {type}, null);
        return Uri.EMPTY;   // other apps may not be given its path, and its place in the gallery comes later
    }

    private void write(Formats.Choice choice, File picture, File sound, ParcelFileDescriptor out) throws IOException {
        if (picture != null && sound == null) {   // complete as it is
            try (InputStream in = new FileInputStream(picture);
                    OutputStream to = new FileOutputStream(out.getFileDescriptor())) {
                byte[] buffer = new byte[64 * 1024];
                for (int count; (count = in.read(buffer)) > 0; ) {
                    check();
                    to.write(buffer, 0, count);
                }
            }
            return;
        }
        File[] parts = picture == null ? new File[] {sound} : new File[] {picture, sound};
        MediaExtractor[] from = new MediaExtractor[parts.length];
        int[] tracks = new int[parts.length];
        MediaMuxer muxer = new MediaMuxer(out.getFileDescriptor(), choice.webm()
                ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        try {
            int largest = 1 << 20;
            long[] first = new long[parts.length];
            for (int i = 0; i < parts.length; i++) {
                from[i] = new MediaExtractor();
                from[i].setDataSource(parts[i].getPath());
                if (from[i].getTrackCount() == 0) throw new IOException("Unreadable file");
                from[i].selectTrack(0);
                MediaFormat format = from[i].getTrackFormat(0);
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    largest = Math.max(largest, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                }
                tracks[i] = muxer.addTrack(format);
                // Pictures sent in another order than they are shown in begin a little late, unlike their sound.
                first[i] = Math.max(0, from[i].getSampleTime());
            }
            muxer.start();
            ByteBuffer buffer = ByteBuffer.allocateDirect(Build.VERSION.SDK_INT < 28 ? Math.max(largest, 8 << 20) : largest);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                check();
                int next = -1;   // whichever is behind, so that both lie side by side in the file
                for (int i = 0; i < from.length; i++) {
                    if (from[i].getSampleTrackIndex() < 0) continue;
                    if (next < 0 || from[i].getSampleTime() < from[next].getSampleTime()) next = i;
                }
                if (next < 0) break;
                if (Build.VERSION.SDK_INT >= 28 && from[next].getSampleSize() > buffer.capacity()) {
                    buffer = ByteBuffer.allocateDirect((int) from[next].getSampleSize());
                }
                int size = from[next].readSampleData(buffer, 0);
                boolean key = (from[next].getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                info.set(0, size, Math.max(0, from[next].getSampleTime() - first[next]), key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                muxer.writeSampleData(tracks[next], buffer, info);
                from[next].advance();
            }
            muxer.stop();
        } finally {
            muxer.release();
            for (MediaExtractor one : from) if (one != null) one.release();
        }
    }

    // ---- Notifications ----

    private void showProgress() {
        long now = SystemClock.elapsedRealtime();
        if (now - shownAt < 700) return;   // Android drops them if there are more
        shownAt = now;
        long all = done;
        main.post(() -> {
            if (job == null || cancelled) return;
            int percent = (int) Math.min(100, all * 100 / Math.max(1, job.choice.size()));
            getSystemService(NotificationManager.class).notify(NOTIFICATION, progress(percent));
        });
    }

    private Notification progress(int percent) {
        Job shown = job != null ? job : QUEUE.peek();
        PendingIntent cancel = PendingIntent.getService(this, 0,
                new Intent(this, DownloadService.class).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = builder(android.R.drawable.stat_sys_download)
                .setContentTitle(shown == null ? getString(R.string.download) : shown.title)
                .setContentText(getString(R.string.downloading))
                .setProgress(100, percent, percent == 0)
                .setContentIntent(Controls.openApp(this))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_close),
                        getString(R.string.cancel), cancel).build());
        if (!QUEUE.isEmpty() && job != null) builder.setSubText("+" + QUEUE.size());
        return builder.build();
    }

    private void showResult(Job job, Uri saved) {
        String text = saved == null ? getString(R.string.download_failed) : getString(R.string.downloaded,
                (job.choice.picture() == null ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES) + "/" + FOLDER);
        int number = FIRST_RESULT + results++;
        PendingIntent open = saved == null || saved.equals(Uri.EMPTY) ? Controls.openApp(this)
                : PendingIntent.getActivity(this, number, new Intent(Intent.ACTION_VIEW, saved)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE);
        getSystemService(NotificationManager.class).notify(number,
                builder(saved == null ? android.R.drawable.stat_notify_error : android.R.drawable.stat_sys_download_done)
                        .setContentTitle(job.title).setContentText(text).setContentIntent(open).setAutoCancel(true).build());
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();   // notifications may be off
    }

    private Notification.Builder builder(int icon) {
        return new Notification.Builder(this, CHANNEL).setSmallIcon(icon).setColor(getColor(R.color.mark))
                .setOnlyAlertOnce(true);
    }
}
