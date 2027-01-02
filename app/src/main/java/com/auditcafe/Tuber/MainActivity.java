package com.auditcafe.Tuber;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.Log;
import android.util.Rational;
import android.view.Display;
import android.view.KeyEvent;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

/**
 * The one window of the app. Lists, Shorts and the video being watched are three pages that stay
 * loaded side by side, so that going from one to another keeps each where it was.
 */
public class MainActivity extends Activity {
    private static final long KEEP_PAGE_MS = 60 * 60 * 1000;
    private static final long FRESH_SHORTS_MS = 20 * 60 * 1000;
    private static final int PICK_FILES = 7;
    private static final Set<String> YOUTUBE = Set.of("https://*.youtube.com");
    private static final int SHORTS_BAR = 0xFF0F0F0F;
    private static long lastCrash = -120_000;

    private App app;
    private Playback playback;
    private PageView lists;
    private PageView shorts;    // null until needed
    private PageView watch;     // null until needed
    private PageView playing;   // whose sound is heard, or was last
    private GestureLayout stage;
    private GestureLayout full;
    private PlayerLayout player;
    private NavBar nav;
    private View root;
    private View edge;
    private View safe;
    private View cover;
    private View error;
    private TextView errorText;
    private ProgressBar progress;
    private Palette palette;
    private final Runnable showPlaying = this::showPlaying;
    private boolean darkTop;
    private boolean typing;
    private long lastTouch = -10_000;
    private long putOffSince;         // when pages were to be made ready, but fingers were on the screen; 0 for not
    private boolean started;
    private boolean inFront;          // no other app is above this one
    private boolean gone;
    private boolean roomy;            // enough memory to keep pages ready
    private boolean inShorts;
    private int statusHeight;
    private long startedAt;
    private boolean shortsBehind;     // a list was opened from Shorts, which "back" returns to
    private int shortsDepth;          // where the lists were in their history at that time
    private record Left(String address, int depth) { }
    private final ArrayDeque<Left> shortsTrail = new ArrayDeque<>();   // Shorts further back, before those
    private String shortsAddress;     // the one to return to, if the page for Shorts has moved on since
    private boolean shortsFromList;   // opened from a list, not with the bar below
    private final ArrayDeque<String> videos = new ArrayDeque<>();      // those before the one in the open player
    private String video;             // the address of that one
    private boolean videoBehind;      // a list was opened from a video, which "back" returns to
    private int videoDepth;           // like shortsDepth
    private boolean signingIn;
    private String account;           // what the cookie of the one signed in was, empty for none
    private int listTab = NavBar.HOME;
    private boolean noScripts;        // an old WebView: scripts are added once a page has begun
    private boolean lookChosen;       // dark or light was chosen on the site, which then does not follow the phone
    private String watching = "";     // the video last asked for
    private long coveredAt;           // since when its page is hidden behind its picture
    private String nextWatch;         // to be opened as soon as the page for it can
    private JSONObject nextEndpoint;
    private View fullscreen;
    private WebChromeClient.CustomViewCallback fullscreenDone;
    private ValueCallback<Uri[]> filesPicked;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        app = (App) getApplication();
        playback = Playback.get(this);
        roomy = !getSystemService(ActivityManager.class).isLowRamDevice()
                && getSystemService(ActivityManager.class).getMemoryClass() >= 192;
        setContentView(R.layout.main);
        root = findViewById(R.id.root);
        edge = findViewById(R.id.edge);
        safe = findViewById(R.id.safe);
        stage = findViewById(R.id.stage);
        full = findViewById(R.id.full);
        player = findViewById(R.id.player);
        nav = findViewById(R.id.nav);
        cover = findViewById(R.id.cover);
        error = findViewById(R.id.error);
        errorText = findViewById(R.id.error_text);
        progress = findViewById(R.id.progress);
        lists = findViewById(R.id.lists);
        findViewById(R.id.retry).setOnClickListener(v -> reload(front()));
        nav.listener = this::onTab;
        app.blocker.changed = blockerChanged;
        stage.page = lists;
        stage.listener = gestures;
        full.listener = gestures;
        player.listener = playerEvents;
        playback.window = showPlaying;
        playback.page = script -> { if (playing != null) playing.run(script); };
        lists.color = app.prefs().getInt(night() ? "page_night" : "page_day", getColor(R.color.surface));
        paint(lists.color, false);
        useFastestScreenMode();

        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT < 30) return insets;
            // Until the screen is touched here, a keyboard can only be what is left of the last app's.
            typing = lastTouch > startedAt && insets.isVisible(WindowInsets.Type.ime());
            Insets edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | (typing ? WindowInsets.Type.ime() : 0));
            if (fullscreen == null) {   // what lies under the full screen keeps its size
                safe.setPadding(edges.left, edges.top, edges.right, edges.bottom);
                if (edge.getLayoutParams().height != edges.top) {
                    edge.getLayoutParams().height = edges.top;
                    edge.requestLayout();
                }
                if (statusHeight != edges.top) {
                    statusHeight = edges.top;
                    if (shorts != null) {
                        placeShorts();
                        addScripts(shorts);   // for what is loaded from now on
                        shorts.run("document.documentElement?.style.setProperty('--tuber-top', '" + statusDp() + "px')");
                    }
                }
            }
            update();
            return WindowInsets.CONSUMED;
        });
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::goBack);
        }

        noScripts = !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER);
        if (noScripts) toast(getString(R.string.old_webview));
        ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                return app.blocker.answer(request);   // only YouTube has workers here
            }
        });
        setUp(lists, Links.Kind.LIST);
        root.postDelayed(this::hideCover, 25_000);
        tellLook();
        boolean fresh = state == null;   // or else the window is made anew, and a link was already followed
        if (!fresh) place = state.getString("place");
        String first = !fresh ? place : (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
                ? requestedUrl(getIntent()) : null;
        if (first == null || Links.kind(Links.mobile(Uri.parse(first))) == Links.Kind.LIST) {
            lists.loadUrl(lastPage());
        } else {   // the video comes first; loading the list behind it as well would keep it waiting
            lists.at(lastPage());
            lists.stale = true;
            root.postDelayed(needLists, 15_000);
        }
        if (fresh && first != null) openFrom(getIntent());
    }

    /** Loads the list, should that have been put off for what the app was opened with. */
    private final Runnable needLists = () -> {
        if (lists.loadedAt == 0) lists.loadUrl(lists.url);
    };

    /** Loads the list anew once it is in sight again, should its look or the blocker have changed meanwhile. */
    private final Runnable renewLists = () -> {
        if (lists.stale && front() == lists && !typing && !signingIn
                && Links.isSite(Uri.parse(lists.url))) reload(lists);
    };

    private boolean night() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Lets the site know that the phone has become dark or light since the last time, before it is asked for a page.
     *
     * @return whether that was so
     */
    private boolean tellLook() {
        CookieManager cookies = CookieManager.getInstance();
        String known = cookies.getCookie(Links.HOME);
        if (Links.knowsLook(known, night())) return false;
        setSettings(Links.settings(known, night()));
        return true;
    }

    private static void setSettings(String settings) {
        CookieManager cookies = CookieManager.getInstance();
        cookies.setCookie(Links.HOME, "PREF=" + settings + "; Domain=.youtube.com; Path=/; Secure; Max-Age=31536000");
        cookies.flush();   // or it is lost should the app be closed within the next half minute
    }

    private int look() {
        return Links.look(CookieManager.getInstance().getCookie(Links.HOME));
    }

    private static String lookName(android.content.Context context, int look) {
        return context.getString(look == Links.LOOK_DARK ? R.string.dark_on
                : look == Links.LOOK_LIGHT ? R.string.dark_off : R.string.dark_phone);
    }

    private void chooseLook() {
        Sheet sheet = new Sheet(this, palette).heading(R.string.dark);
        int now = look();
        for (int look : new int[] {Links.LOOK_DARK, Links.LOOK_LIGHT, Links.LOOK_OF_PHONE}) {
            sheet.choice(lookName(this, look), look == now, () -> { if (look != now) setLook(look); });
        }
        sheet.show();
    }

    /** The site keeps it, as its own menu sets it too. The app follows at once, the pages as they are loaded anew. */
    private void setLook(int look) {
        setSettings(Links.settings(CookieManager.getInstance().getCookie(Links.HOME), night(), look));
        boolean dark = look == Links.LOOK_DARK || look == Links.LOOK_OF_PHONE && night();
        int color = dark ? 0xFF0F0F0F : 0xFFFFFFFF;
        app.prefs().edit().putInt("page_day", look == Links.LOOK_OF_PHONE ? 0xFFFFFFFF : color)
                .putInt("page_night", look == Links.LOOK_OF_PHONE ? 0xFF0F0F0F : color).apply();
        lookChosen = look != Links.LOOK_OF_PHONE;
        for (PageView page : pages()) {
            if (page == shorts) continue;   // always dark
            page.color = color;
            page.setBackgroundColor(color);
            page.stale = true;
        }
        chooseSplash();
        update();
        renewLists.run();
        String video = player.state() == PlayerLayout.State.OPEN ? place() : null;
        if (video != null) go(Uri.parse(video), null);   // goes on where it was
        prepareSoon(3000);
    }

    // ---- Coming back after Android has closed the app, or its pages, to have the memory ----

    /** The video or Short to be opened again, once this window is in front. */
    private String place;

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("place", gone || place != null ? place : place());
    }

    /** The address of what is being watched, and from which moment on; null for a list. */
    private String place() {
        if (player.state() == PlayerLayout.State.OPEN && !watching.isEmpty()) {
            Uri now = Uri.parse(watch.url);
            if (!Links.isSite(now) || !watching.equals(now.getQueryParameter("v"))) now = Uri.parse(Links.HOME + "watch?v=" + watching);
            return address(now, playing == watch ? playback.position() / 1000 : 0);
        }
        return inShorts && Uri.parse(shorts.url).getPathSegments().size() == 2 ? shorts.url : null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
        seeShorts();
        // A window that is made anew out of sight passes through here too; nothing may be heard of it.
        if (place != null) root.post(() -> {
            if (!started || place == null) return;
            String address = place;
            place = null;
            go(Uri.parse(address), null);
        });
    }

    // ---- Pages ----

    @SuppressLint("SetJavaScriptEnabled")
    private void setUp(PageView page, Links.Kind kind) {
        page.kind = kind;
        if (kind != Links.Kind.LIST) page.color = kind == Links.Kind.SHORTS ? Color.BLACK : lists.color;
        WebSettings settings = page.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setTextZoom(100);
        page.setBackgroundColor(page.color);
        page.setVerticalScrollBarEnabled(false);
        page.setWebViewClient(new Client(page));
        page.setWebChromeClient(chrome);
        if (noScripts) {
            page.addJavascriptInterface(new Object() {
                @JavascriptInterface
                public void postMessage(String text) {
                    if (page.onYouTube) runOnUiThread(() -> onPageMessage(page, text));
                }
            }, "tuberNative");
        } else {
            WebViewCompat.addWebMessageListener(page, "tuberNative", YOUTUBE,
                    (view, message, origin, mainFrame, reply) -> {
                        if (mainFrame && message.getData() != null) onPageMessage(page, message.getData());
                    });
            addScripts(page);
        }
    }

    private void addScripts(PageView page) {
        if (noScripts) return;
        for (ScriptHandler script : page.scripts) script.remove();
        page.scripts.clear();
        String blocker = app.blocker.scripts();
        if (!blocker.isEmpty()) page.scripts.add(WebViewCompat.addDocumentStartJavaScript(page, blocker, YOUTUBE));
        page.scripts.add(WebViewCompat.addDocumentStartJavaScript(page, pageScript(page), YOUTUBE));
    }

    private String pageScript(PageView page) {
        String role = switch (page.kind) {
            case LIST -> "lists";
            case SHORTS -> "shorts";
            case WATCH -> "watch";
        };
        String css = asset("app.css") + "\n" + app.blocker.css();
        if (page == shorts) css += ":root{--tuber-top:" + statusDp() + "px}";
        return "(() => {\nconst ROLE = '" + role + "', BLOCKING = " + (app.blocker.chosen() != Blocker.Kind.NONE)
                + ", QUALITY = " + shortsQuality() + ", SPEED = " + speed() + ", REPEAT = " + repeat()
                + ", CSS = " + JSONObject.quote(css) + ";\n"
                + asset("page.js") + "\n})();";
    }

    private void refreshScripts() {
        for (PageView page : pages()) addScripts(page);
    }

    private static final Map<String, String> ASSETS = new ConcurrentHashMap<>();

    private String asset(String name) {
        return asset(getAssets(), name);
    }

    /** Also called ahead of time, on another thread. */
    static String asset(AssetManager assets, String name) {
        return ASSETS.computeIfAbsent(name, key -> {
            try {
                return Blocker.text(assets.open(key));
            } catch (IOException e) {
                throw new IllegalStateException(e);   // it is part of the app
            }
        });
    }

    private List<PageView> pages() {
        List<PageView> all = new ArrayList<>(3);
        all.add(lists);
        if (shorts != null) all.add(shorts);
        if (watch != null) all.add(watch);
        return all;
    }

    /** The page the user is looking at. */
    private PageView front() {
        if (player.state() == PlayerLayout.State.OPEN) return watch;
        return inShorts ? shorts : lists;
    }

    /** The page that lies under the player, whether that is open or not. */
    private PageView under() {
        return inShorts ? shorts : lists;
    }

    private void needWatch() {
        if (watch != null) return;
        watch = new PageView(this, null);
        setUp(watch, Links.Kind.WATCH);
        ((FrameLayout) findViewById(R.id.watch_content)).addView(watch, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Shorts reach up behind the status bar; their page is told how much of it that hides. */
    private void placeShorts() {
        FrameLayout.LayoutParams place = (FrameLayout.LayoutParams) shorts.getLayoutParams();
        place.topMargin = -statusHeight;
        shorts.setLayoutParams(place);
    }

    private int statusDp() {
        return Math.round(statusHeight / getResources().getDisplayMetrics().density);
    }

    /** Whether another account is in use than the last time, or none. The cookie is all that says so. */
    private boolean accountChanged() {
        String cookies = CookieManager.getInstance().getCookie(Links.HOME);
        java.util.regex.Matcher found = java.util.regex.Pattern.compile("(?:^|; )LOGIN_INFO=([^;]*)")
                .matcher(cookies == null ? "" : cookies);
        String now = found.find() ? found.group(1) : "";
        boolean changed = account != null && !account.equals(now);
        account = now;
        return changed;
    }

    private void needShorts() {
        if (shorts != null) return;
        shorts = new PageView(this, null);
        setUp(shorts, Links.Kind.SHORTS);
        // Under the lists, so that it counts as visible and can get ready.
        stage.addView(shorts, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        placeShorts();
    }

    /** Loads the other pages while nothing else goes on, so that they open at once later. */
    private final Runnable prepare = () -> {
        if (!roomy || !started || signingIn || playback.playing || player.state() == PlayerLayout.State.OPEN
                || !Links.isSite(Uri.parse(lists.url)) || lists.failedUrl != null || lists.loadedAt == 0) return;
        // All pages share one thread, so loading one holds up any other that is loading: one at a time, and
        // what is on the screen comes first. This is called again as soon as a page is there.
        for (PageView page : pages()) if (page.loading) return;
        // It would make scrolling stutter too. Only the first video is not put off for long, as it is
        // most likely what comes next.
        long now = SystemClock.elapsedRealtime();
        if (putOffSince == 0) putOffSince = now;
        long quiet = watch != null ? 3000 : now - putOffSince < 5000 ? 900 : 0;
        if (now - lastTouch < quiet) {
            prepareSoon(quiet);
            return;
        }
        putOffSince = 0;
        if (watch == null || watch.stale && player.state() == PlayerLayout.State.CLOSED) {
            needWatch();
            watch.onResume();
            watching = "";
            watch.loadUrl(Links.LIGHT);
        } else if (!saving() && !inShorts && !shortsBehind && (shorts == null || !shorts.waiting || shorts.stale)
                && !noScripts && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            needShorts();
            shorts.onResume();
            WebViewCompat.setAudioMuted(shorts, true);
            shorts.loadUrl(SHORTS + "#wait");
            shorts.waiting = true;
        }
    };

    /** Ready and out of sight, the page for videos stops drawing and running its clocks until it is wanted. */
    private final Runnable rest = () -> {
        if (watch != null && player.state() == PlayerLayout.State.CLOSED) watch.onPause();
    };

    private void restSoon() {
        root.removeCallbacks(rest);
        root.postDelayed(rest, 1500);
    }

    /** Whether the user asked the phone to be careful with data or the battery. */
    private boolean saving() {
        ConnectivityManager network = getSystemService(ConnectivityManager.class);
        return getSystemService(PowerManager.class).isPowerSaveMode() || network.isActiveNetworkMetered()
                && network.getRestrictBackgroundStatus() == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        lastTouch = SystemClock.elapsedRealtime();
    }

    /** The keys of a headset or keyboard are for the video; the page that has the focus would swallow them. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                 KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                getSystemService(AudioManager.class).dispatchMediaKeyEvent(event);
                return true;
            }
            default -> {
                return super.dispatchKeyEvent(event);
            }
        }
    }

    private void prepareSoon(long ms) {
        root.removeCallbacks(prepare);
        root.postDelayed(prepare, ms);
    }

    private static final String SHORTS = "https://m.youtube.com/shorts";

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Out of sight and short of memory: let go of what is only there to be quick.
        if (level < TRIM_MEMORY_BACKGROUND) return;
        if (shorts != null && !inShorts && !shortsBehind && playing != shorts) {
            stage.removeView(shorts);
            shorts.destroy();
            shorts = null;
        }
        if (watch != null && player.state() == PlayerLayout.State.CLOSED) {
            ((ViewGroup) watch.getParent()).removeView(watch);
            if (playing == watch) playing = null;
            watch.destroy();
            watch = null;
        }
    }

    // ---- Going places ----

    /** Opens an address of YouTube in the page meant for it. */
    private void go(Uri address, JSONObject endpoint) {
        Uri uri = Links.mobile(address);
        switch (Links.kind(uri)) {
            case WATCH -> openWatch(uri, endpoint);
            case SHORTS -> openShorts(uri.toString(), endpoint);
            case LIST -> {
                boolean fromShorts = inShorts && player.state() != PlayerLayout.State.OPEN;
                if (fromShorts) shortsDepth = depth();
                if (player.state() == PlayerLayout.State.OPEN) {
                    videoDepth = depth();
                    videoBehind = true;
                    player.minimise();
                }
                if (inShorts) {
                    if (!fromShorts) shortsTrail.clear();
                    leaveShorts(fromShorts);
                }
                navigate(lists, uri.toString(), endpoint);
            }
        }
        update();
    }

    /** Lets the page move by itself, which is quick, and loads the address if it cannot. */
    private void navigate(PageView page, String address, JSONObject endpoint) {
        if (page.stale || page.failedUrl != null || !Links.isSite(Uri.parse(page.url))) {
            page.loadUrl(address);
            return;
        }
        String call = "window.tuberGo ? (tuberGo(" + JSONObject.quote(address) + "," + endpoint + "), 1) : 0";
        page.evaluateJavascript(call, result -> {
            if (!"1".equals(result)) page.loadUrl(address);
        });
    }

    private void openWatch(Uri uri, JSONObject endpoint) {
        String id = uri.getQueryParameter("v");
        needWatch();
        if (player.state() != PlayerLayout.State.OPEN) {
            videoBehind = false;
            videos.clear();
            video = null;
        }
        onVideo(uri);
        watch.onResume();
        boolean same = id != null && id.equals(watching) && uri.getQueryParameter("list") == null
                && (endpoint != null || uri.getQueryParameter("t") == null)   // a link to a certain moment
                && !watch.stale && watch.failedUrl == null && Links.isSite(Uri.parse(watch.url))
                && id.equals(Uri.parse(watch.url).getQueryParameter("v"));
        if (same) {
            player.open();
            watch.run("window.tuberMedia?.('play')");
            return;
        }
        pause(watch);
        watching = id == null ? "" : id;
        player.cover();
        coveredAt = SystemClock.elapsedRealtime();
        player.show("", "", true, 0);
        player.open();
        if (id != null && id.matches("[\\w-]{6,20}")) {
            playback.loadPicture(Playback.pictureOf(id), picture -> {
                if (id.equals(watching)) player.setThumbnail(picture);
            });
        }
        // Loaded by its own address, the page would come with ads and wait for them, so it always
        // begins at another page and goes on from there.
        boolean usable = watch.failedUrl == null && !watch.stale && Links.isSite(Uri.parse(watch.url));
        if (usable && watch.alive) {
            nextWatch = null;
            navigate(watch, uri.toString(), endpoint);
        } else {
            nextWatch = uri.toString();
            nextEndpoint = endpoint;
            boolean loading = usable && SystemClock.elapsedRealtime() - watch.loadedAt < 10_000;
            if (!loading) watch.loadUrl(Links.LIGHT);
        }
        uncoverIn(12_000);
    }

    /** Another video is in the player; the last one is what "back" returns to. */
    private void onVideo(Uri uri) {
        String id = uri.getQueryParameter("v");
        if (id == null) return;
        Uri last = video == null ? null : Uri.parse(video);
        if (last != null && !id.equals(last.getQueryParameter("v"))) {
            videos.addLast(address(last, playing == watch ? playback.position() / 1000 : 0));
            if (videos.size() > 50) videos.removeFirst();
        }
        video = uri.toString();
    }

    /** That of a video in its playlist, from a certain moment on. */
    private String address(Uri video, long second) {
        Uri.Builder address = Uri.parse(Links.HOME + "watch").buildUpon()
                .appendQueryParameter("v", video.getQueryParameter("v"));
        String list = video.getQueryParameter("list");
        if (list != null) address.appendQueryParameter("list", list);
        if (second > 5 && second < playback.duration - 10) address.appendQueryParameter("t", String.valueOf(second));
        return address.toString();
    }

    /** Should the page never say that the video is there. Until it has got to it, it shows something else. */
    private final Runnable uncover = () -> {
        Uri at = Uri.parse(watch == null ? "" : watch.url);
        boolean there = watching.isEmpty() || !Links.isSite(at) || watching.equals(at.getQueryParameter("v"));
        if (there || SystemClock.elapsedRealtime() - coveredAt > 40_000) player.uncover();
        else uncoverIn(3000);
    };

    private void uncoverIn(long ms) {
        root.removeCallbacks(uncover);
        root.postDelayed(uncover, ms);
    }

    /** @param address null for new ones */
    private void openShorts(String address, JSONObject endpoint) {
        if (address == null) shortsTrail.clear();
        else if (shortsBehind) shortsTrail.addLast(new Left(shortsAddress != null ? shortsAddress : shorts.url, shortsDepth));
        shortsAddress = null;
        shortsFromList = address != null;
        if (player.state() != PlayerLayout.State.CLOSED) player.close();
        boolean ready = address == null && shorts != null && shorts.waiting && !shorts.stale
                && SystemClock.elapsedRealtime() - shorts.loadedAt < FRESH_SHORTS_MS;
        needShorts();
        shorts.onResume();
        shorts.setVisibility(View.VISIBLE);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) WebViewCompat.setAudioMuted(shorts, false);
        inShorts = true;
        shortsBehind = false;
        showShorts(true);
        if (ready) {
            shorts.waiting = false;
            progress.setVisibility(View.GONE);   // that of the lists, should they be loading
            shorts.run("window.tuberWake?.()");
        } else if (address != null && shorts.alive && !shorts.loading && !shorts.stale && shorts.failedUrl == null
                && Links.isSite(Uri.parse(shorts.url)) && Uri.parse(address).getPathSegments().size() == 2) {
            // The page is there and only has to move, which takes a fraction of the time.
            shorts.waiting = false;
            progress.setVisibility(View.GONE);
            shorts.unseen = true;   // it still has the picture of another one
            navigate(shorts, address, endpoint);
            shorts.postVisualStateCallback(0, new WebView.VisualStateCallback() {
                @Override
                public void onComplete(long request) {
                    unveil.run();
                }
            });
            root.postDelayed(unveil, 400);
        } else {
            pause(shorts);
            progress.setVisibility(View.VISIBLE);
            shorts.loadUrl(address == null ? SHORTS : address);
        }
        update();
    }

    private final Runnable unveil = () -> {
        if (shorts == null || !inShorts || !shorts.unseen) return;
        shorts.unseen = false;
        stage.invalidate();
    };

    private void showShorts(boolean on) {
        stage.setBehind(lists, on);
        stage.page = on ? null : lists;
        if (on) lists.onPause(); else lists.onResume();
        (on ? shorts : lists).requestFocus();
    }

    /** For Shorts that are ready but not shown. */
    private static void sleep(PageView page) {
        page.onPause();
        page.unseen = true;
    }

    private void leaveShorts(boolean comeBack) {
        inShorts = false;
        shortsBehind = comeBack;
        showShorts(false);   // first of all, as this is what the finger waits for
        needLists.run();
        root.postDelayed(renewLists, 300);
        seeShorts();
        if (playing == shorts) stopPlaying();
        // After those of a list, the bar below is to open new ones; they are made ready as soon as it is quiet.
        if (!comeBack && !shortsFromList && !noScripts && shorts.failedUrl == null
                && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            shorts.waiting = true;
            WebViewCompat.setAudioMuted(shorts, true);
            shorts.run("window.tuberNext?.()");   // says when it is there
        } else {
            sleep(shorts);
        }
        progress.setVisibility(View.GONE);
        update();
        if (!comeBack) prepareSoon(6000);
    }

    private void returnToShorts() {
        shortsBehind = false;
        if (shortsAddress != null) {
            openShorts(shortsAddress, null);
            return;
        }
        inShorts = true;
        shorts.onResume();
        showShorts(true);
        progress.setVisibility(View.GONE);
        seeShorts();
        if (player.state() == PlayerLayout.State.CLOSED) {
            shorts.run("document.querySelector('video')?.play().catch(() => {})");
        }
        update();
    }

    /** Shorts play only while they can be seen. As soon as that is so again, those that were playing go on. */
    private void seeShorts() {
        if (shorts == null) return;
        // One that goes on after the app has been left is to notice nothing of it.
        boolean seen = (inFront || playing == shorts && goesOn()) && inShorts && player.state() != PlayerLayout.State.OPEN;
        boolean goOn = player.state() == PlayerLayout.State.CLOSED;   // or else a video plays above them
        shorts.run("window.tuberSeen?.(" + seen + "," + goOn + ")");
    }

    private void pause(PageView page) {
        if (page != null) page.run("window.tuberMedia?.('pause')");
    }

    /** How far the lists have gone in their history. */
    private int depth() {
        return lists.copyBackForwardList().getCurrentIndex();
    }

    private void goBack() {
        if (fullscreen != null) {
            chrome.onHideCustomView();
        } else if (player.state() == PlayerLayout.State.OPEN) {
            // First what is open inside the page, such as the comments.
            watch.evaluateJavascript("window.tuberBack ? tuberBack() : false", result -> {
                if ("true".equals(result) || player.state() != PlayerLayout.State.OPEN) return;
                if (videos.isEmpty()) {
                    player.minimise();
                } else {
                    video = videos.removeLast();
                    openWatch(Uri.parse(video), null);
                }
            });
        } else if (inShorts) {
            shorts.evaluateJavascript("window.tuberBack ? tuberBack() : false", result -> {
                if ("true".equals(result) || !inShorts) return;
                Left before = shortsTrail.pollLast();
                leaveShorts(before != null);
                if (before == null) return;
                shortsDepth = before.depth;
                shortsAddress = before.address;
            });
        } else if (videoBehind && player.state() == PlayerLayout.State.SMALL && depth() - 1 <= videoDepth
                && !(shortsBehind && shortsDepth > videoDepth)) {
            if (depth() > videoDepth) {   // or else the lists did not move
                lists.failedUrl = null;
                lists.goBackOrForward(-1);
            }
            player.open();
        } else if (shortsBehind && depth() <= shortsDepth) {
            returnToShorts();   // the lists did not move, or came back by themselves
        } else if (lists.canGoBackOrForward(-1)) {
            // goBack() would leave out pages that were never touched, such as one opened with the bar below.
            boolean toShorts = shortsBehind && depth() - 1 <= shortsDepth;   // not from further on
            lists.failedUrl = null;
            lists.goBackOrForward(-1);
            if (toShorts) returnToShorts();
        } else {
            moveTaskToBack(true);
        }
    }

    @SuppressWarnings("deprecation")
    @SuppressLint("GestureBackNavigation")   // newer ones call goBack, see onCreate
    @Override
    public void onBackPressed() {
        goBack();   // Android 12 and older
    }

    private void reload(PageView page) {
        error.setVisibility(View.GONE);
        String failed = page.failedUrl;
        page.failedUrl = null;
        page.stale = false;
        if (failed != null) page.loadUrl(failed);
        else page.reload();
    }

    private String lastPage() {
        long age = System.currentTimeMillis() - app.prefs().getLong("last_url_time", 0);
        return age >= 0 && age < KEEP_PAGE_MS ? app.prefs().getString("last_url", Links.HOME) : Links.HOME;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openFrom(intent);
    }

    private void openFrom(Intent intent) {
        String requested = requestedUrl(intent);
        if (requested == null) return;
        place = null;
        go(Uri.parse(requested), null);
    }

    private static String requestedUrl(Intent intent) {
        if (intent == null) return null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null
                && Links.isYouTube(intent.getData())) {
            return intent.getDataString();
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            return Links.fromSharedText(intent.getStringExtra(Intent.EXTRA_TEXT));
        }
        return null;
    }

    private void share(String text) {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text), null)
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new android.content.ComponentName[] {getComponentName()}));
    }

    // ---- What the pages say ----

    private void onPageMessage(PageView page, String text) {
        try {
            JSONObject message = new JSONObject(text);
            JSONObject media = message.optJSONObject("media");
            if (media != null) onMedia(page, media);
            if (message.has("go")) {
                Uri uri = Uri.parse(message.getString("go"));
                if (Links.isYouTube(uri)) go(uri, message.optJSONObject("endpoint"));
            }
            if (message.has("alive")) {
                page.alive = true;
                if (network != null && network.works) page.run(CONNECTED + "(true)");
                if (page == shorts) seeShorts();   // the app may have been left while they were loading
                if (page == watch && nextWatch != null) {
                    String address = nextWatch;
                    nextWatch = null;
                    navigate(watch, address, nextEndpoint);
                }
            }
            if (page == watch && message.has("page")) player.showPage();
            if (page == watch && message.has("ready")) {
                player.uncover();
                root.postDelayed(needLists, 1000);
            }
            JSONArray box = message.optJSONArray("box");
            if (page == watch && box != null) player.setBox((float) box.optDouble(0), (float) box.optDouble(1));
            if (page == shorts && message.has("waiting") && !inShorts) {
                shorts.waiting = message.getBoolean("waiting");
                sleep(shorts);
                if (!shorts.waiting) prepareSoon(3000);   // has to be loaded after all
            }
            if (page == lists && message.has("drawn")) hideCover();
            if (message.has("touched")) playback.warmPicture(message.getString("touched"));
            if (page == lists && message.has("shown")) {
                if (page.loading) {   // its pictures may still take a while
                    page.loading = false;
                    if (page == under()) progress.setVisibility(View.GONE);
                    prepareSoon(300);
                }
                hideCover();
            }
            if (message.has("quality")) app.prefs().edit().putInt("video_quality", message.getInt("quality")).apply();
            if (message.has("held")) page.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (message.has("share")) share(message.getString("share"));
            JSONArray rgb = message.optJSONArray("color");
            if (rgb != null && rgb.length() == 3 && page != shorts) {   // black is right around those
                page.color = Color.rgb(rgb.optInt(0) & 255, rgb.optInt(1) & 255, rgb.optInt(2) & 255);
                page.setBackgroundColor(page.color);
                if (page == lists) {
                    lookChosen = message.optBoolean("chosen");
                    // For the next start. A page unlike the phone that nobody chose is only late with its style sheet.
                    if (lookChosen || new Palette(page.color).dark == night()) {
                        app.prefs().edit().putInt(night() ? "page_night" : "page_day", page.color).apply();
                    }
                    chooseSplash();
                }
                update();
            }
        } catch (JSONException e) {
            Log.w("Tuber", "Unreadable message", e);
        }
    }

    private int splash = -1;

    /** Android's first picture of the app follows the phone, unless a look was chosen on the site. */
    private void chooseSplash() {
        if (Build.VERSION.SDK_INT < 31) return;
        int theme = !lookChosen ? Resources.ID_NULL
                : new Palette(lists.color).dark ? R.style.SplashDark : R.style.SplashLight;
        if (theme == splash) return;
        splash = theme;
        getSplashScreen().setSplashScreenTheme(theme);   // Android keeps it for the next start
    }

    /** Only one page is heard at a time: the one that began last. */
    private void onMedia(PageView page, JSONObject media) {
        if (media.optBoolean("playing") && page != playing) {
            for (PageView other : pages()) if (other != page) pause(other);
            playing = page;
        }
        if (page != playing) return;
        boolean hidden = page == watch && player.state() == PlayerLayout.State.CLOSED
                || page == shorts && !(inShorts && (started || goesOn()));
        if (hidden) {
            if (media.optBoolean("playing")) pause(page);
            else stopPlaying();
            return;
        }
        playback.report(media, page != shorts || app.backgroundShorts());
    }

    /**
     * Asks for the notification with the first video, and once only: even where Android knows the answer already,
     * a window of its own passes over the app each time.
     */
    private void askForNotification() {
        if (Build.VERSION.SDK_INT < 33 || app.prefs().getBoolean("notification_asked", false)
                || !playback.playing || !playback.lasting || !inFront || fullscreen != null) return;
        app.prefs().edit().putBoolean("notification_asked", true).apply();
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /** Whether what plays is to be heard after the app has been left as well. */
    private boolean goesOn() {
        boolean wanted = playing != null && playing == shorts ? app.backgroundShorts() : app.backgroundPlay();
        return wanted && playback.isActive() && playback.lasting;
    }

    private void stopPlaying() {
        if (playing != null) playing.keepAlive = false;
        playing = null;
        playback.end();
    }

    /** Called with every change of what is playing. */
    private void showPlaying() {
        for (PageView page : pages()) {
            page.keepAlive = page == playing && playback.playing && goesOn();
        }
        keepScreenOn();
        if (fullscreen != null && playback.videoWidth > 0) turn();   // the next one may have another shape
        root.removeCallbacks(tick);
        if (playing != null && playing == watch && playback.isActive()) tick.run();
        if (playback.playing) root.removeCallbacks(prepare);
        prepareFloating();
        askForNotification();
    }

    /** Only while something plays: a video left paused in full screen would empty the battery. */
    private void keepScreenOn() {
        root.setKeepScreenOn(playback.playing
                && (player.state() == PlayerLayout.State.OPEN || inShorts || fullscreen != null));
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            float part = playback.duration > 0 ? (float) (playback.position() / 1000.0 / playback.duration) : 0;
            player.show(Objects.toString(playback.title, ""), Objects.toString(playback.artist, ""),
                    playback.playing, part);
            if (started && playback.playing && player.state() == PlayerLayout.State.SMALL) root.postDelayed(this, 1000);
        }
    };

    private final PlayerLayout.Listener playerEvents = new PlayerLayout.Listener() {
        @Override
        public void onPlayerState(PlayerLayout.State state) {
            boolean open = state == PlayerLayout.State.OPEN;
            if (open || state == PlayerLayout.State.CLOSED) videoBehind = false;
            if (!open && !videoBehind) videos.clear();
            PageView below = inShorts ? shorts : lists;
            if (open) {
                below.onPause();
            } else {
                below.onResume();
                needLists.run();
                root.postDelayed(renewLists, 300);   // not while it moves
            }
            seeShorts();
            if (state == PlayerLayout.State.CLOSED) {
                pause(watch);
                if (playing == watch) stopPlaying();
                restSoon();
            }
            prepareSoon(4000);
            lists.run("window.tuberMini?.(" + (state == PlayerLayout.State.SMALL) + ")");
            update();
            showPlaying();
        }

        @Override
        public void onCovering(boolean all) {
            stage.setCovered(all);
            // Nor may a screen reader find it there.
            int hidden = all ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO;
            stage.setImportantForAccessibility(hidden);
            nav.setImportantForAccessibility(hidden);
        }

        @Override
        public void onPlayPause() {
            if (watch == null) return;
            if (playing != watch) watch.run("window.tuberMedia?.('play')");
            else playback.command(playback.playing ? "pause" : "play", 0);
        }
    };

    private final class Client extends WebViewClient {
        private final PageView page;

        Client(PageView page) {
            this.page = page;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return page.onYouTube && !request.isForMainFrame() ? app.blocker.answer(request) : null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = Links.unwrap(request.getUrl());
            if (!Links.isWeb(uri)) {
                if ("mailto".equals(uri.getScheme()) || "tel".equals(uri.getScheme())) openOutside(uri);
                return true;   // drops intent:, market: and the like, which try to switch to another app
            }
            if (!request.isForMainFrame()) return false;
            if (Links.isSite(uri) && Links.kind(Links.mobile(uri)) != page.kind && !request.isRedirect()) {
                go(uri, null);
                return true;
            }
            // Signing in happens in one place, and the other pages are loaded again after it.
            if (page != lists && page.onYouTube && "accounts.google.com".equals(uri.getHost())) {
                if (player.state() == PlayerLayout.State.OPEN) player.minimise();
                shortsTrail.clear();
                if (inShorts) leaveShorts(false);
                lists.loadUrl(uri.toString());
                return true;
            }
            // Only links on YouTube itself leave the app; a sign-in may pass through other sites.
            if (!page.onYouTube || Links.isInternal(uri, request.isRedirect())) return false;
            openOutside(uri);
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String address, Bitmap icon) {
            page.at(address);
            page.loading = true;
            if (noScripts && page.onYouTube) {
                page.run(app.blocker.scripts());
                page.run(pageScript(page));
            }
            if (page == lists) {
                String host = Uri.parse(address).getHost();
                if ("accounts.google.com".equals(host)) {
                    signingIn = true;
                } else if (Links.isSite(Uri.parse(address)) && (accountChanged() || signingIn)) {
                    signingIn = false;
                    for (PageView other : pages()) other.stale = other != lists;
                    prepareSoon(4000);
                }
            }
            if (page.failedUrl == null) error.setVisibility(View.GONE);
            if (page == under() && cover.getVisibility() != View.VISIBLE) progress.setVisibility(View.VISIBLE);
            update();
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String address, boolean reload) {
            page.at(address);   // also when the page moves by itself
            Uri uri = Uri.parse(address);
            if (page == watch) {
                String id = Links.isSite(uri) && Links.kind(uri) == Links.Kind.WATCH ? uri.getQueryParameter("v") : null;
                if (id != null) {
                    watching = id;
                    if (player.state() == PlayerLayout.State.OPEN) onVideo(uri); else video = address;
                    uncoverIn(10_000);
                }
            } else if (page == lists && Links.isSite(uri) && Links.kind(uri) == Links.Kind.WATCH) {
                // It got here by a way of its own; the list stays where it was.
                pause(lists);
                if (lists.canGoBack()) lists.goBack(); else lists.loadUrl(Links.HOME);
                go(uri, null);
            }
            update();
        }

        @Override
        public void onPageCommitVisible(WebView view, String address) {
            arrived(address);
        }

        @Override
        public void onPageFinished(WebView view, String address) {
            arrived(address);
            // The site changes its address while it is still loading, which is reported as an end as well.
            if (view.getProgress() == 100) complete(page);
        }

        private void arrived(String address) {
            if (page == lists) {
                stage.refreshDone();
                // At first there are only grey boxes, and then nothing at all, where the list is going to be.
                root.postDelayed(MainActivity.this::hideCover, 2500);
            } else if (page == shorts && inShorts) {
                hideCover();
            } else if (page == watch && !Links.isSite(Uri.parse(address))) {
                player.uncover();   // a question by Google that has to be seen
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError problem) {
            if (!request.isForMainFrame()) return;
            Log.w("Tuber", "Load error " + problem.getErrorCode());
            page.failedUrl = request.getUrl().toString();
            if (page == shorts && !inShorts) shorts.waiting = false;
            if (page == watch) nextWatch = null;
            if (page == watch && player.state() == PlayerLayout.State.OPEN) {
                player.close();
                toast(getString(R.string.load_error));
            }
            update();
        }

        /** Android took the pages' process away, or it crashed. All pages share it. */
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (gone) return true;
            gone = true;
            Log.w("Tuber", "The page's process is gone, crashed: " + detail.didCrash());
            if (place == null && !detail.didCrash()) place = place();   // a crash might come from just that video
            stopPlaying();
            long now = SystemClock.elapsedRealtime();
            boolean again = detail.didCrash() && now - lastCrash < 120_000;
            if (detail.didCrash()) lastCrash = now;
            if (again) {   // starting over would only repeat it
                toast(getString(R.string.old_webview));
                finish();
            } else {
                recreate();
            }
            return true;
        }
    }

    /** A page is there with everything that belongs to it, so the next one may follow. */
    private void complete(PageView page) {
        page.loading = false;
        if (page == under()) progress.setVisibility(View.GONE);
        if (page == watch) restSoon();
        if (page == shorts) root.postDelayed(needLists, 1000);
        else prepareSoon(watch == null ? 0 : 3000);   // Shorts come last
        if (page != lists) return;
        hideCover();
        lists.run("window.tuberMini?.(" + (player.state() == PlayerLayout.State.SMALL) + ")");
        app.blocker.updateIfDue();
    }

    /** The blocker chosen has changed, or has news; in effect from the next page on. */
    private final Runnable blockerChanged = this::refreshScripts;

    private final WebChromeClient chrome = new WebChromeClient() {
        @Override
        public void onProgressChanged(WebView view, int percent) {
            if (view == under()) progress.setProgress(percent);
            if (percent == 100) complete((PageView) view);
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (fullscreen != null) {
                callback.onCustomViewHidden();
                return;
            }
            fullscreen = view;
            fullscreenDone = callback;
            view.setBackgroundColor(Color.BLACK);
            full.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            onFullscreenChanged();
        }

        @Override
        public void onHideCustomView() {
            if (fullscreen == null) return;
            full.removeView(fullscreen);
            fullscreen = null;
            fullscreenDone.onCustomViewHidden();
            fullscreenDone = null;
            onFullscreenChanged();
        }

        private final Bitmap noPoster = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);

        /** The grey play sign that would otherwise flash before each video. */
        @Override
        public Bitmap getDefaultVideoPoster() {
            return noPoster;
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (filesPicked != null) filesPicked.onReceiveValue(null);
            filesPicked = callback;
            try {
                startActivityForResult(params.createIntent(), PICK_FILES);
            } catch (ActivityNotFoundException e) {
                filesPicked = null;
                toast(getString(R.string.no_app));
                return false;
            }
            return true;
        }
    };

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILES || filesPicked == null) return;
        filesPicked.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
        filesPicked = null;
    }

    private void openOutside(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            toast(getString(R.string.no_app));
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    // ---- Looks ----

    /** Colours everything around the page like the page itself. */
    private void paint(int background, boolean blackTop) {
        palette = new Palette(background);
        int top = blackTop ? Color.BLACK : background;
        darkTop = blackTop || palette.dark;
        root.setBackgroundColor(background);
        edge.setBackgroundColor(top);
        cover.setBackgroundColor(background);
        error.setBackgroundColor(background);
        errorText.setTextColor(palette.ink);
        ((ImageView) findViewById(R.id.error_mark)).setImageTintList(ColorStateList.valueOf(palette.muted));
        nav.setPalette(palette);
        stage.palette = palette;
        player.setPalette(palette);
        Window window = getWindow();
        window.setStatusBarColor(Build.VERSION.SDK_INT >= 30 ? Color.TRANSPARENT : top);   // "edge" is behind it
        window.setNavigationBarColor(background);
        if (Build.VERSION.SDK_INT >= 30) {
            int both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            int light = (darkTop ? 0 : WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
                    | (palette.dark ? 0 : WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            WindowInsetsController bars = window.getInsetsController();
            if (bars != null) bars.setSystemBarsAppearance(light, both);
        }
        // Android 11 lets the older flags, which the theme sets, win over the call above.
        if (Build.VERSION.SDK_INT >= 30 || fullscreen == null) {
            window.getDecorView().setSystemUiVisibility(normalUiFlags());
        }
    }

    private int normalUiFlags() {
        return (darkTop ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)
                | (!palette.dark && Build.VERSION.SDK_INT >= 27 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
    }

    /** Asks for the highest refresh rate the screen has at its present resolution. */
    private void useFastestScreenMode() {
        Display display = getWindowManager().getDefaultDisplay();
        Display.Mode now = display.getMode();
        Display.Mode best = now;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (!smooth(now, mode)) continue;
            if (mode.getPhysicalWidth() == best.getPhysicalWidth()
                    && mode.getPhysicalHeight() == best.getPhysicalHeight()
                    && mode.getRefreshRate() > best.getRefreshRate()) best = mode;
        }
        if (best == now) return;
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.preferredDisplayModeId = best.getModeId();
        getWindow().setAttributes(params);
    }

    /** Whether the screen changes over without turning black for a moment. */
    private static boolean smooth(Display.Mode from, Display.Mode to) {
        if (Build.VERSION.SDK_INT < 31) return true;   // there it cannot be known
        for (float rate : from.getAlternativeRefreshRates()) {
            if (Math.abs(rate - to.getRefreshRate()) < .1f) return true;
        }
        return false;
    }

    private void hideCover() {
        if (cover.getVisibility() != View.VISIBLE) return;
        if (under().loading) progress.setVisibility(View.VISIBLE);
        cover.animate().alpha(0).setDuration(180).withEndAction(() -> cover.setVisibility(View.GONE)).start();
    }

    /** Brings everything around the pages in line with what is shown. */
    private void update() {
        PageView front = front();
        boolean open = player.state() == PlayerLayout.State.OPEN;
        int background = inShorts && !open ? SHORTS_BAR : lists.color;
        nav.setBare(inShorts && !open);
        if (background != palette.background || darkTop != (open || palette.dark)) paint(background, open);

        PageView under = inShorts ? shorts : lists;
        Uri uri = Uri.parse(under.url);
        boolean visible = !typing && !isInPictureInPictureMode() && Links.isYouTube(uri);
        nav.setVisibility(visible ? View.VISIBLE : View.GONE);
        player.setBelow(visible ? getResources().getDimensionPixelSize(R.dimen.nav) : 0);
        error.setVisibility(!open && front.failedUrl != null ? View.VISIBLE : View.GONE);
        if (inShorts) {
            nav.select(NavBar.SHORTS);
            return;
        }
        String path = uri.getPath() == null ? "/" : uri.getPath();
        if (path.equals("/") || path.isEmpty()) listTab = NavBar.HOME;
        else if (path.startsWith("/feed/subscriptions")) listTab = NavBar.SUBS;
        else if (path.startsWith("/feed/")) listTab = NavBar.YOU;
        nav.select(listTab);   // a channel or a search belongs to the section it was opened from
    }

    // ---- Navigation bar ----

    private void onTab(int tab) {
        switch (tab) {
            case NavBar.HOME -> openTab("home", "/");
            case NavBar.SHORTS -> openShorts(null, null);   // always new ones
            case NavBar.SUBS -> openTab("subs", "/feed/subscriptions");
            case NavBar.YOU -> openTab("you", "/feed/you");
            default -> showMore();
        }
    }

    private void openTab(String tab, String path) {
        String address = "https://m.youtube.com" + path;
        boolean fromShorts = inShorts;
        shortsBehind = videoBehind = false;
        shortsAddress = null;
        shortsTrail.clear();
        if (inShorts) leaveShorts(false);
        if (lists.stale || lists.failedUrl != null || !Links.isSite(Uri.parse(lists.url))) {
            lists.loadUrl(address);
            return;
        }
        // Coming from Shorts, the section is just as it was left.
        String now = Objects.toString(Uri.parse(lists.url).getPath(), "").replace("/feed/library", "/feed/you");
        if (fromShorts && path.equals(now)) return;
        lists.evaluateJavascript("window.tuberOpen?.('" + tab + "')", result -> {
            if ("\"refresh\"".equals(result)) lists.reload();
            else if (result == null || "null".equals(result)) lists.loadUrl(address);
        });
    }

    private void showMore() {
        PageView page = front();
        Sheet sheet = new Sheet(this, palette)
                .action(R.drawable.row_reload, R.string.reload, null, () -> reload(page))
                .action(R.drawable.row_share, R.string.share, null, () -> share(Links.shareable(page.url)));
        String video = shownVideo();
        if (video != null) sheet.action(R.drawable.row_download, R.string.download, null, () -> chooseDownload(page, video));
        sheet
                .action(R.drawable.row_shield, R.string.adblock, getString(app.blocker.chosen().title), this::chooseBlocker)
                .action(R.drawable.row_quality, R.string.video_quality, qualityName(videoQuality()), this::chooseVideoQuality)
                .action(R.drawable.nav_shorts, R.string.shorts_quality, qualityName(shortsQuality()), this::chooseShortsQuality)
                .action(R.drawable.row_speed, R.string.speed, speedName(speed()), this::chooseSpeed)
                .action(R.drawable.row_dark, R.string.dark, lookName(this, look()), this::chooseLook)
                .toggle(R.drawable.row_repeat, R.string.repeat, true, repeat(), () -> {
                    app.prefs().edit().putBoolean("repeat", !repeat()).apply();
                    tellWatch("window.tuberRepeat?.(" + repeat() + ")");
                })
                .toggle(R.drawable.row_background, R.string.background_play, true, app.backgroundPlay(), () -> {
                    app.prefs().edit().putBoolean("background_play", !app.backgroundPlay()).apply();
                    showPlaying();
                })
                .toggle(R.drawable.row_background, R.string.background_shorts, true, app.backgroundShorts(), () -> {
                    app.prefs().edit().putBoolean("background_shorts", !app.backgroundShorts()).apply();
                    if (playing != null && playing == shorts) shorts.run("window.tuberReport?.()");   // has controls of another kind now
                    showPlaying();
                });
        // Pages are drawn by a part of the phone that Play updates, not by anything in this app.
        PackageInfo engine = WebViewCompat.getCurrentWebViewPackage(this);
        if (engine != null && engine.versionName != null) {
            sheet.action(R.drawable.row_update, R.string.webview, "WebView " + engine.versionName.split("\\.")[0],
                    () -> updateWebView(engine.packageName));
        }
        sheet.show();
    }

    // ---- Downloads ----

    private static final int ASK_STORAGE = 2;
    private DownloadService.Job afterPermission;

    /** The video or Short on the screen, or null. */
    private String shownVideo() {
        String id = null;
        if (player.state() == PlayerLayout.State.OPEN) {
            id = watching;
        } else if (inShorts) {
            List<String> path = Uri.parse(shorts.url).getPathSegments();
            if (path.size() == 2) id = path.get(1);
        }
        return id != null && id.matches("[\\w-]{6,20}") ? id : null;
    }

    private void chooseDownload(PageView page, String video) {
        toast(getString(R.string.download_checking));
        page.evaluateJavascript("String(window.ytcfg?.get?.('VISITOR_DATA') || '')", result -> {
            String visitor = "";
            try {
                visitor = new JSONArray("[" + result + "]").optString(0);
            } catch (JSONException e) { /* do without */ }
            String known = "null".equals(visitor) ? "" : visitor;
            new Thread(() -> {
                JSONObject answer = null;
                try {
                    answer = DownloadService.ask(video, known);
                } catch (IOException | JSONException e) {
                    Log.w("Tuber", "No answer about the video", e);
                }
                JSONObject found = answer;
                runOnUiThread(() -> { if (!isDestroyed()) offerDownloads(video, found); });
            }, "formats").start();
        });
    }

    private void offerDownloads(String video, JSONObject answer) {
        if (answer == null) {
            toast(getString(R.string.download_failed));
            return;
        }
        List<Formats.Choice> choices = Formats.choices(answer);
        if (choices.isEmpty()) {   // YouTube often says why
            JSONObject status = answer.optJSONObject("playabilityStatus");
            String reason = status == null ? "" : status.optString("reason");
            toast(reason.isEmpty() ? getString(R.string.download_none) : reason);
            return;
        }
        JSONObject details = answer.optJSONObject("videoDetails");
        String title = details == null ? video : details.optString("title", video);
        Sheet sheet = new Sheet(this, palette).heading(R.string.download);
        for (Formats.Choice choice : choices) {
            String label = choice.lines() == 0 ? getString(R.string.sound_only) : choice.label();
            sheet.action(0, label, Formatter.formatShortFileSize(this, choice.size()),
                    () -> download(new DownloadService.Job(title, video, choice)));
        }
        sheet.show();
    }

    private void download(DownloadService.Job job) {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            afterPermission = job;
            requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, ASK_STORAGE);
            return;
        }
        DownloadService.start(this, job);
        toast(getString(R.string.downloading));
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if (request != ASK_STORAGE) return;
        DownloadService.Job job = afterPermission;
        afterPermission = null;
        if (job != null && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) download(job);
    }

    private static final int[] QUALITIES = {0, 2160, 1080, 720, 480, 360, 240};

    /** Lines of the picture, or 0 to leave it to YouTube. */
    private int shortsQuality() {
        return app.prefs().getInt("shorts_quality", 0);
    }

    /** The same for ordinary videos. YouTube keeps it, as the menu in its player sets it too; this is what the page last said. */
    private int videoQuality() {
        return app.prefs().getInt("video_quality", 0);
    }

    private String qualityName(int lines) {
        return lines == 0 ? getString(R.string.quality_auto) : lines == 2160 ? getString(R.string.quality_best) : lines + "p";
    }

    private void chooseShortsQuality() {
        chooseQuality(R.string.shorts_quality, shortsQuality(), lines -> {
            app.prefs().edit().putInt("shorts_quality", lines).apply();
            if (shorts == null) return;
            shorts.run("window.tuberQuality?.(" + lines + ")");
            addScripts(shorts);   // for when it is loaded again
        });
    }

    private void chooseVideoQuality() {
        // Both pages can put it down for the videos to come; the one for videos also changes the present one.
        PageView page = watch != null && watch.alive ? watch : lists;
        chooseQuality(R.string.video_quality, videoQuality(), lines -> page.run("window.tuberQuality?.(" + lines + ")"));
    }

    private void chooseQuality(int title, int now, IntConsumer chosen) {
        Sheet sheet = new Sheet(this, palette).heading(title);
        for (int lines : QUALITIES) sheet.choice(qualityName(lines), lines == now, () -> chosen.accept(lines));
        sheet.show();
    }

    private static final float[] SPEEDS = {.5f, .75f, 1, 1.25f, 1.5f, 1.75f, 2};

    /** How fast videos start. What is then chosen in the player counts for that video alone. */
    private float speed() {
        return app.prefs().getFloat("speed", 1);
    }

    private String speedName(float speed) {
        return speed == 1 ? getString(R.string.speed_normal)
                : new java.text.DecimalFormat("0.##×", new java.text.DecimalFormatSymbols(java.util.Locale.US)).format(speed);
    }

    private void chooseSpeed() {
        Sheet sheet = new Sheet(this, palette).heading(R.string.speed);
        for (float speed : SPEEDS) {
            sheet.choice(speedName(speed), speed == speed(), () -> {
                app.prefs().edit().putFloat("speed", speed).apply();
                tellWatch("window.tuberSpeed?.(" + speed + ")");
            });
        }
        sheet.show();
    }

    private boolean repeat() {
        return app.prefs().getBoolean("repeat", false);
    }

    private void tellWatch(String script) {
        if (watch == null) return;
        watch.run(script);
        addScripts(watch);   // for when it is loaded again
    }

    private void updateWebView(String name) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + name)));
        } catch (ActivityNotFoundException e) {
            openOutside(Uri.parse("https://play.google.com/store/apps/details?id=" + name));
        }
    }

    private void chooseBlocker() {
        Sheet sheet = new Sheet(this, palette).heading(R.string.adblock);
        for (Blocker.Kind kind : Blocker.Kind.values()) {
            sheet.choice(kind.title, kind.note, kind == app.blocker.chosen(), () -> useBlocker(kind));
        }
        if (app.blocker.chosen() != Blocker.Kind.NONE) {
            sheet.action(R.drawable.row_update, R.string.blocker_update, app.blocker.version(), () -> {
                toast(getString(R.string.blocker_checking));
                app.blocker.update(result -> toast(switch (result) {
                    case UPDATED -> getString(R.string.blocker_updated, app.blocker.version());
                    case CURRENT -> getString(R.string.blocker_current);
                    case FAILED -> getString(R.string.blocker_failed);
                }));
            });
        }
        sheet.show();
    }

    private void useBlocker(Blocker.Kind kind) {
        if (kind == app.blocker.chosen()) return;
        if (!app.blocker.has(kind)) toast(getString(R.string.blocker_fetching, getString(kind.title)));
        app.blocker.choose(kind, ok -> {
            if (!ok) {
                toast(getString(R.string.blocker_failed));
                return;
            }
            toast(getString(R.string.blocker_chosen, getString(kind.title)));
            if (isDestroyed()) return;
            refreshScripts();
            PageView front = front();
            for (PageView page : pages()) page.stale = page != front;
            if (!playback.playing) reload(front);
            else if (front != lists) front.stale = true;
            prepareSoon(5000);
        });
    }

    // ---- Gestures ----

    private final GestureLayout.Listener gestures = new GestureLayout.Listener() {
        @Override
        public boolean canRefresh() {
            return !typing && !inShorts;
        }

        @Override
        public void onRefresh() {
            reload(lists);
        }

        @Override
        public boolean isFullscreen() {
            return fullscreen != null && !isInPictureInPictureMode();
        }

        @Override
        public float level(boolean volume) {
            if (volume) {
                AudioManager audio = getSystemService(AudioManager.class);
                return audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        / (float) audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            }
            float now = getWindow().getAttributes().screenBrightness;
            if (now >= 0) return now;
            return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
        }

        @Override
        public void setLevel(boolean volume, float level) {
            if (volume) {
                AudioManager audio = getSystemService(AudioManager.class);
                int step = Math.round(level * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                if (step != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0);
                }
            } else {
                setBrightness(Math.max(.01f, level));
            }
        }

        @Override
        public void onFill(boolean fill) {
            if (watch != null) watch.run("window.tuberFill?.(" + fill + ")");
        }
    };

    private void setBrightness(float value) {
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.screenBrightness = value;
        getWindow().setAttributes(params);
    }

    // ---- Full screen, floating window and background ----

    @SuppressWarnings("deprecation")
    private void onFullscreenChanged() {
        boolean on = fullscreen != null;
        full.setVisibility(on ? View.VISIBLE : View.GONE);
        update();
        if (!on) setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
        keepScreenOn();
        turn();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                root.removeCallbacks(showBars);
                if (on) bars.hide(WindowInsets.Type.systemBars());
                else root.postDelayed(showBars, 500);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : normalUiFlags());
        }
        root.requestApplyInsets();
        prepareFloating();
    }

    /** Turns the screen for a wide video that fills it. */
    private void turn() {
        int wanted = fullscreen != null && playback.videoHeight <= playback.videoWidth
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        if (wanted != getRequestedOrientation()) setRequestedOrientation(wanted);
    }

    /** Shown while the screen is still turning, the system's buttons can stay invisible. */
    private final Runnable showBars = () -> {
        if (fullscreen != null || Build.VERSION.SDK_INT < 30) return;
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) bars.show(WindowInsets.Type.systemBars());
    };

    @Override
    public void onConfigurationChanged(Configuration changed) {
        super.onConfigurationChanged(changed);
        if (tellLook() && !lookChosen) {
            // The site only looks at the phone's colours while a page loads. Shorts are always dark.
            for (PageView page : pages()) if (page != shorts) page.stale = true;
            renewLists.run();
            prepareSoon(5000);
        }
        if (fullscreen != null || Build.VERSION.SDK_INT < 30) return;
        root.removeCallbacks(showBars);
        root.postDelayed(showBars, 500);
    }

    /** Whether leaving the app now turns the video into a floating window. */
    private boolean canFloat() {
        return fullscreen != null && playback.playing && goesOn()
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private PictureInPictureParams.Builder floating() {
        int width = playback.videoWidth;
        int height = playback.videoHeight;
        Rational shape = width > 0 && height > 0 ? new Rational(width, height) : new Rational(16, 9);
        // Android rejects shapes narrower or wider than these.
        if (shape.floatValue() > 2.39f) shape = new Rational(239, 100);
        if (shape.floatValue() < 0.42f) shape = new Rational(100, 238);
        return new PictureInPictureParams.Builder().setAspectRatio(shape);
    }

    private String floatState = "";

    /** From Android 12 on the system does it, which goes smoothly with the gesture for home as well. */
    private void prepareFloating() {
        if (Build.VERSION.SDK_INT < 31) return;
        boolean can = canFloat();
        String state = can + "," + playback.videoWidth + "," + playback.videoHeight;
        if (state.equals(floatState) || !can && floatState.isEmpty()) return;
        floatState = state;
        setPictureInPictureParams(floating().setAutoEnterEnabled(can).build());
    }

    /** Leaving a full-screen video with the home button turns it into a floating window. */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= 31 || !canFloat()) return;
        try {
            enterPictureInPictureMode(floating().build());
        } catch (IllegalStateException e) {
            Log.w("Tuber", "No floating window", e);
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean floating, Configuration config) {
        super.onPictureInPictureModeChanged(floating, config);
        if (!floating && !started) playback.command("pause", 0);   // its window was closed, not opened again
        update();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        startedAt = SystemClock.elapsedRealtime();
        playback.hidden = false;
        front().onResume();
        if (playing != null) playing.onResume();
        if (player.state() != PlayerLayout.State.CLOSED) watch.onResume();
        showPlaying();
        prepareSoon(4000);
        app.blocker.updateIfDue();
        network = new Connection();
        for (PageView page : pages()) page.run(CONNECTED + "(false)");   // not known yet; Android says so at once if there is
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
    }

    private Connection network;
    private static final String CONNECTED = "window.tuberConnected?.";

    /** Loads a page that failed as soon as there is a connection again. */
    private final class Connection extends ConnectivityManager.NetworkCallback {
        volatile boolean works;

        private void tell() {
            runOnUiThread(() -> {
                if (network == this) for (PageView page : pages()) page.run(CONNECTED + "(" + works + ")");
            });
        }

        @Override
        public void onCapabilitiesChanged(Network which, NetworkCapabilities now) {
            boolean before = works;
            works = now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            if (works != before) tell();
            if (works && !before) runOnUiThread(() -> {
                if (network != this) return;
                if (under().failedUrl != null) reload(under());
                if (watch != null && watch.failedUrl != null) watch.stale = true;   // made ready again
                prepareSoon(4000);
            });
        }

        @Override
        public void onLost(Network which) {
            works = false;
            tell();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || Build.VERSION.SDK_INT < 30 || lastTouch > startedAt) return;
        WindowInsets now = root.getRootWindowInsets();
        if (now == null || !now.isVisible(WindowInsets.Type.ime())) return;
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) bars.hide(WindowInsets.Type.ime());   // that of the last app, see above
        root.requestApplyInsets();
    }

    /** Comes at once when the app is left, and onStop only when the next one is there. */
    @Override
    protected void onPause() {
        super.onPause();
        if (isInMultiWindowMode()) return;   // still to be seen, beside the other one
        inFront = false;
        seeShorts();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        inFront = false;
        seeShorts();
        playback.hidden = true;
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        network = null;
        root.removeCallbacks(prepare);
        if (Links.isSite(Uri.parse(lists.url)) && lists.failedUrl == null) {
            app.prefs().edit().putString("last_url", lists.url)
                    .putLong("last_url_time", System.currentTimeMillis()).apply();
        }
        new Thread(() -> CookieManager.getInstance().flush(), "cookies").start();   // it waits for the disk
        boolean goOn = goesOn();
        if (!goOn && playing != null && playing == shorts) stopPlaying();   // they are paused already
        else if (!goOn) playback.command("pause", 0);
        for (PageView page : pages()) if (!goOn || page != playing) page.onPause();
    }

    @Override
    protected void onDestroy() {
        root.removeCallbacks(prepare);
        root.removeCallbacks(rest);
        root.removeCallbacks(tick);
        root.removeCallbacks(uncover);
        root.removeCallbacks(needLists);
        root.removeCallbacks(renewLists);
        if (app.blocker.changed == blockerChanged) app.blocker.changed = null;
        if (playback.window == showPlaying) {   // not taken over by a newer window
            playback.page = null;
            playback.window = null;
            playback.end();
        }
        for (PageView page : pages()) {
            ((ViewGroup) page.getParent()).removeView(page);
            page.destroy();
        }
        super.onDestroy();
    }
}
