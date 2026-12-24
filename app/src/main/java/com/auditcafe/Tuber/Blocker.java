package com.auditcafe.Tuber;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The ad blocker the user has chosen. Each brings scripts that run in YouTube's pages and rules that
 * {@link Rules} applies to the requests, both from its own repository on GitHub. uBlock Origin Lite
 * also comes with the app, and stands in while another one is missing.
 */
final class Blocker {
    enum Kind {
        UBLOCK(R.string.ublock, R.string.ublock_note),
        ADGUARD(R.string.adguard, R.string.adguard_note),
        NONE(R.string.none, R.string.none_note);

        final int title;
        final int note;

        Kind(int title, int note) {
            this.title = title;
            this.note = note;
        }

        String folder() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    enum Result { UPDATED, CURRENT, FAILED }

    private static final String GITHUB = "https://raw.githubusercontent.com/";
    private static final String UBLOCK = GITHUB + "uBlockOrigin/uBOL-home/";
    private static final String[] ADGUARD = {   // the base filter, and the one for mobile sites
            GITHUB + "AdguardTeam/FiltersRegistry/master/platforms/extension/chromium/filters/2_optimized.txt",
            GITHUB + "AdguardTeam/FiltersRegistry/master/platforms/extension/chromium/filters/11_optimized.txt"};
    private static final Pattern LIST_VERSION = Pattern.compile("^! (?:Version|Last modified): ([\\w.:-]+)", Pattern.MULTILINE);

    private static final long DAY_MS = 24 * 60 * 60 * 1000;
    private static final long RETRY_MS = 60 * 60 * 1000;
    private static final int MAX_FILE = 16_000_000;
    private static final String BUNDLED = "ublock/";
    /** What the build made of the uBlock files, see Bundle.java. */
    private static final String PREPARED = "blocker/";

    /** Everything of one version of one blocker. */
    private static final class Loaded {
        final Kind kind;
        final String version;
        final String scripts;
        final String css;       // the selectors of ads, as a style sheet
        final boolean bundled;  // came with the app
        volatile Rules rules;   // read after the others, which are needed first

        Loaded(Kind kind, String version, String scripts, String css, boolean bundled, Rules rules) {
            this.kind = kind;
            this.version = version;
            this.scripts = scripts;
            this.css = css;
            this.bundled = bundled;
            this.rules = rules;
        }
    }

    private final Context context;
    private final File home;   // holds a folder for each kind, and in it one that is named after the version
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Future<Loaded> first;
    private volatile Loaded loaded;
    private volatile Kind chosen;
    private long lastTry = -RETRY_MS;

    /** Told on the main thread when other scripts or rules are in use. */
    Runnable changed;

    Blocker(Context context) {
        this.context = context;
        home = new File(context.getFilesDir(), "blocker");
        chosen = savedChoice();
        ExecutorService once = Executors.newSingleThreadExecutor();
        first = once.submit(this::loadScripts);
        once.shutdown();
        worker.execute(this::loadRules);
    }

    private Kind savedChoice() {
        // Up to 1.4.0 there was only a switch.
        String fallback = prefs().getBoolean("adblock", true) ? Kind.UBLOCK.name() : Kind.NONE.name();
        try {
            return Kind.valueOf(prefs().getString("blocker", fallback));
        } catch (IllegalArgumentException e) {
            return Kind.UBLOCK;
        }
    }

    Kind chosen() {
        return chosen;
    }

    boolean has(Kind kind) {
        return kind == Kind.NONE || kind == Kind.UBLOCK || installed(kind) != null;
    }

    /** Short enough to be shown. */
    String version() {
        Loaded now = current();
        if (now.kind != chosen) return "–";
        return now.version.length() > 10 && now.version.contains("T") ? now.version.substring(0, 10) : now.version.split("_")[0];
    }

    private Loaded current() {
        if (loaded != null) return loaded;
        try {
            return first.get();   // waits if the app has only just started
        } catch (Exception e) {
            throw new IllegalStateException(e);   // the files are part of the app
        }
    }

    /** What to run at the start of each YouTube page. */
    String scripts() {
        return chosen == Kind.NONE ? "" : current().scripts;
    }

    /** The selectors of ads, as a style sheet. */
    String css() {
        return chosen == Kind.NONE ? "" : current().css;
    }

    // ---- Start ----

    private Loaded loadScripts() throws IOException {
        Loaded found = stored(chosen == Kind.NONE ? Kind.UBLOCK : chosen);
        if (found == null) found = stored(Kind.UBLOCK);   // until the next update brings the other one back
        if (found == null) found = bundled();
        loaded = found;
        return found;
    }

    private Loaded bundled() throws IOException {
        try (DataInputStream in = openRules(null)) {
            return new Loaded(Kind.UBLOCK, bundledVersion(), text(context.getAssets().open(PREPARED + "scripts.js")),
                    Rules.readCss(in), true, null);
        }
    }

    /** What was downloaded, without its rules. Null if there is nothing, or nothing newer than what the app brings. */
    private Loaded stored(Kind kind) throws IOException {
        File folder = installed(kind);
        if (folder == null) return null;
        if (kind == Kind.UBLOCK && compare(folder.getName(), bundledVersion()) <= 0) {
            App.delete(folder);
            return null;
        }
        try (DataInputStream in = openRules(folder)) {
            return new Loaded(kind, folder.getName(), text(new FileInputStream(new File(folder, "scripts.js"))),
                    Rules.readCss(in), false, null);
        } catch (IOException e) {   // or stored by an older version of the app
            Log.w("Tuber", "The blocker's files cannot be read", e);
            App.delete(folder);
            return null;
        }
    }

    private void loadRules() {
        long start = SystemClock.elapsedRealtime();
        try {
            Loaded now = first.get();
            try {
                now.rules = readRules(now);
            } catch (IOException e) {
                if (now.bundled) throw e;
                Log.w("Tuber", "The rules are damaged", e);
                App.delete(folder(now.kind, now.version));
                now = bundled();
                now.rules = readRules(now);
                loaded = now;
                tellChanged();
            }
            Log.i("Tuber", now.kind + " " + now.version + ": " + now.rules.size() + " rules in "
                    + (SystemClock.elapsedRealtime() - start) + " ms");
        } catch (Exception e) {
            Log.e("Tuber", "No rules", e);
        }
        // Updates have a lot to work out; they must not get in the way of what is on the screen.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
    }

    private void tellChanged() {
        ui.post(() -> { if (changed != null) changed.run(); });
    }

    // ---- Choosing and updating ----

    /** Fetches the blocker first if it is not here yet. If that fails, the present one stays. */
    void choose(Kind kind, Consumer<Boolean> done) {
        worker.execute(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);   // the user waits for it
            boolean ok = true;
            try {
                if (kind != Kind.NONE && loaded.kind != kind) {
                    Loaded next = stored(kind);
                    if (next == null && kind == Kind.UBLOCK) next = bundled();
                    if (next != null) {
                        try {
                            next.rules = readRules(next);
                        } catch (IOException e) {
                            if (next.bundled) throw e;
                            next = null;
                        }
                    }
                    if (next == null) {
                        next = install(fetch(kind, null));
                        checked(kind);
                    }
                    loaded = next;
                }
                chosen = kind;
                prefs().edit().putString("blocker", kind.name()).apply();
                Log.i("Tuber", "Blocker: " + kind);
            } catch (IOException | JSONException | RuntimeException e) {
                Log.w("Tuber", kind + " could not be fetched", e);
                ok = false;
            }
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            boolean answer = ok;
            ui.post(() -> done.accept(answer));
        });
    }

    boolean isDue() {
        if (chosen == Kind.NONE) return false;
        if (current().kind != chosen) return true;
        long age = System.currentTimeMillis() - prefs().getLong("checked_" + chosen.folder(), 0);
        return age < 0 || age >= DAY_MS;
    }

    /** Looks for a newer version if a day has passed. */
    void updateIfDue() {
        if (SystemClock.elapsedRealtime() - lastTry >= RETRY_MS && isDue()) update(result -> { });
    }

    void update(Consumer<Result> done) {
        lastTry = SystemClock.elapsedRealtime();
        worker.execute(() -> {
            Kind kind = chosen;
            Result result = Result.CURRENT;
            try {
                Loaded fresh = kind == Kind.NONE ? null : fetch(kind, loaded.kind == kind ? loaded.version : null);
                if (fresh != null) {
                    loaded = install(fresh);
                    result = Result.UPDATED;
                    tellChanged();
                }
                if (kind != Kind.NONE) checked(kind);
                Log.i("Tuber", kind + " " + loaded.version + ": " + result);
            } catch (IOException | JSONException | RuntimeException e) {
                Log.w("Tuber", kind + " was not updated", e);
                result = Result.FAILED;
            }
            Result answer = result;
            ui.post(() -> done.accept(answer));
        });
    }

    private void checked(Kind kind) {
        prefs().edit().putLong("checked_" + kind.folder(), System.currentTimeMillis()).apply();
    }

    /** @return the newest version, or null if that is the one given */
    private Loaded fetch(Kind kind, String have) throws IOException, JSONException {
        if (kind == Kind.UBLOCK) {
            String newest = manifestVersion(download(UBLOCK + "main/chromium/manifest.json", MAX_FILE));
            if (have != null && compare(newest, have) <= 0) return null;
            // The repository has a tag for each version, whose files never change.
            return ublock(path -> download(UBLOCK + newest + "/chromium/" + path, MAX_FILE), newest);
        }
        if (have != null) {
            List<String> heads = new ArrayList<>();
            for (String list : ADGUARD) heads.add(download(list, 1500));
            if (listVersion(heads).equals(have)) return null;
        }
        List<String> texts = new ArrayList<>();
        for (String list : ADGUARD) texts.add(download(list, MAX_FILE));
        Rules rules = Rules.compileLists(texts);
        return new Loaded(kind, listVersion(texts), adguardScripts(rules), rules.css, false, rules);
    }

    private Loaded ublock(Rules.Source source, String version) throws IOException, JSONException {
        Rules rules = Rules.compile(source);
        return new Loaded(Kind.UBLOCK, version, Rules.forYouTube(ublockScripts(source)), rules.css, false, rules);
    }

    private static String ublockScripts(Rules.Source source) throws IOException {
        StringBuilder all = new StringBuilder(720_000);
        for (String path : Rules.scripts()) all.append(source.read(path)).append('\n');
        return all.toString();
    }

    /** Puts AdGuard's own code for each scriptlet that its filters name into one script. */
    private String adguardScripts(Rules rules) throws IOException, JSONException {
        JSONObject library = new JSONObject(text(context.getAssets().open("adguard/scriptlets.json")));
        StringBuilder all = new StringBuilder("(() => {\nconst run = (work) => { try { work(); } catch (e) { console.debug(e); } };\nconst known = {\n");
        java.util.Set<String> added = new java.util.HashSet<>();
        for (Rules.Scriptlet one : rules.scriptlets) {
            if (one.name == null || !library.has(one.name) || !added.add(one.name)) continue;
            all.append(JSONObject.quote(one.name)).append(": ").append(library.getString(one.name)).append(",\n");
        }
        all.append("};\n");
        for (Rules.Scriptlet one : rules.scriptlets) {
            if (one.name == null) {
                all.append("run(() => {").append(one.args.get(0)).append("\n});\n");
            } else if (added.contains(one.name)) {
                String name = JSONObject.quote(one.name);
                String args = new JSONArray(one.args).toString();
                all.append("run(() => known[").append(name).append("]({name: ").append(name).append(", args: ").append(args)
                        .append(", engine: \"extension\", version: \"\", verbose: false}, ").append(args).append("));\n");
            }
        }
        return all.append("})();\n").toString();
    }

    // ---- Versions ----

    private String bundledVersion() throws IOException {
        return manifestVersion(asset("manifest.json"));
    }

    private static String manifestVersion(String manifest) throws IOException {
        try {
            String version = new JSONObject(manifest).getString("version");
            if (!version.matches("\\d{1,9}(\\.\\d{1,9}){1,3}")) throw new IOException("Odd version");
            return version;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static String listVersion(List<String> texts) throws IOException {
        StringBuilder all = new StringBuilder();
        for (String text : texts) {
            Matcher found = LIST_VERSION.matcher(text.substring(0, Math.min(1500, text.length())));
            if (!found.find()) throw new IOException("A list without a version");
            all.append(all.length() == 0 ? "" : "_").append(found.group(1).replace(':', '-'));
        }
        return all.toString();
    }

    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int one = i < x.length ? Integer.parseInt(x[i]) : 0;
            int two = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (one != two) return Integer.compare(one, two);
        }
        return 0;
    }

    // ---- Files ----

    private File folder(Kind kind, String version) {
        return new File(new File(home, kind.folder()), version);
    }

    private File installed(Kind kind) {
        File[] folders = new File(home, kind.folder()).listFiles();
        if (folders == null) return null;
        for (File folder : folders) if (!folder.getName().endsWith(".new")) return folder;
        return null;
    }

    /** Prepares a version in a folder of its own, and puts it in place only once it is complete. */
    private Loaded install(Loaded fresh) throws IOException {
        if (fresh.rules.size() < 10_000 || !fresh.scripts.contains("adPlacements")) {
            throw new IOException(fresh.kind + " " + fresh.version + " looks incomplete");
        }
        File temporary = folder(fresh.kind, fresh.version + ".new");
        App.delete(temporary);
        if (!temporary.mkdirs()) throw new IOException("No room for the blocker");
        try (FileOutputStream out = new FileOutputStream(new File(temporary, "scripts.js"))) {
            out.write(fresh.scripts.getBytes(StandardCharsets.UTF_8));
        }
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new FileOutputStream(new File(temporary, "rules.bin"))))) {
            fresh.rules.write(out);
        }
        File target = folder(fresh.kind, fresh.version);
        App.delete(target);
        if (!temporary.renameTo(target)) throw new IOException("Could not store the blocker");
        File[] others = target.getParentFile().listFiles();
        if (others != null) for (File other : others) if (!other.equals(target)) App.delete(other);
        return fresh;
    }

    private Rules readRules(Loaded of) throws IOException {
        try (DataInputStream in = openRules(of.bundled ? null : folder(of.kind, of.version))) {
            return Rules.read(in);
        }
    }

    /** @param folder null for the rules that came with the app */
    private DataInputStream openRules(File folder) throws IOException {
        InputStream from = folder == null ? context.getAssets().open(PREPARED + "rules.bin")
                : new FileInputStream(new File(folder, "rules.bin"));
        return new DataInputStream(new BufferedInputStream(from, 65536));
    }

    private SharedPreferences prefs() {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private String asset(String path) throws IOException {
        return text(context.getAssets().open(BUNDLED + path));
    }

    /** @param limit fewer characters than a file has: only its beginning is wanted */
    private static String download(String address, int limit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(20_000);
        connection.setRequestProperty("User-Agent", "filter-updater");
        try {
            if (connection.getResponseCode() != 200) {
                throw new IOException(connection.getResponseCode() + " for " + address);
            }
            if (limit >= MAX_FILE) return text(connection.getInputStream());
            byte[] head = new byte[limit];
            int length = 0;
            InputStream in = connection.getInputStream();
            for (int n; length < limit && (n = in.read(head, length, limit - length)) > 0; ) length += n;
            return new String(head, 0, length, StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
    }

    static String text(InputStream from) throws IOException {
        try (InputStream in = from) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_FILE) throw new IOException("Too large");
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    // ---- Requests ----

    /** Called on the engine's threads. Null lets the request go on. */
    WebResourceResponse answer(WebResourceRequest request) {
        Loaded now = loaded;
        Rules rules = chosen == Kind.NONE || now == null ? null : now.rules;
        Uri uri = request.getUrl();
        if (rules == null || uri.getHost() == null || !Links.isWeb(uri)) return null;
        String answer = rules.check(uri.toString(), uri.getHost(), types(request), request.getMethod());
        if (answer == null) return null;
        InputStream body = null;
        if (!answer.isEmpty()) {
            try {
                body = context.getAssets().open(BUNDLED + "web_accessible_resources/" + answer);
            } catch (IOException e) {
                Log.i("Tuber", "No stand-in called " + answer);
            }
        }
        String origin = request.getRequestHeaders().get("Origin");
        Map<String, String> headers = origin == null ? Map.of("Access-Control-Allow-Origin", "*")
                : Map.of("Access-Control-Allow-Origin", origin, "Access-Control-Allow-Credentials", "true");
        return body != null
                ? new WebResourceResponse(mime(answer), "utf-8", 200, "OK", headers, body)
                : new WebResourceResponse("text/plain", "utf-8", 204, "No Content", headers,
                        new ByteArrayInputStream(new byte[0]));
    }

    /** WebView does not say what a request is for, so this lists what it may be. */
    private static int types(WebResourceRequest request) {
        if (!"GET".equals(request.getMethod())) return Rules.XHR | Rules.PING;
        String accept = request.getRequestHeaders().get("Accept");
        if (accept == null) accept = "";
        if (accept.startsWith("image/")) return Rules.IMAGE;
        if (accept.startsWith("text/css")) return Rules.STYLE;
        if (accept.startsWith("text/html")) return Rules.FRAME;
        String path = request.getUrl().getPath();
        path = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (path.endsWith(".js")) return Rules.SCRIPT;
        if (path.endsWith(".woff2") || path.endsWith(".woff")) return Rules.FONT;
        if (request.getRequestHeaders().containsKey("Range")) return Rules.MEDIA | Rules.XHR;
        return Rules.SCRIPT | Rules.XHR | Rules.OTHER;
    }

    private static String mime(String file) {
        return switch (file.substring(file.lastIndexOf('.') + 1)) {
            case "js" -> "text/javascript";
            case "css" -> "text/css";
            case "html" -> "text/html";
            case "json" -> "application/json";
            case "xml" -> "text/xml";
            case "gif" -> "image/gif";
            case "png" -> "image/png";
            case "mp3" -> "audio/mpeg";
            case "mp4" -> "video/mp4";
            default -> "text/plain";
        };
    }
}
