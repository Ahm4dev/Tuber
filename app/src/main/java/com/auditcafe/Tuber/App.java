package com.auditcafe.Tuber;

import android.app.Application;
import android.content.SharedPreferences;

import java.io.File;

public class App extends Application {
    Blocker blocker;

    @Override
    public void onCreate() {
        super.onCreate();
        blocker = new Blocker(this);
        new Thread(() -> {   // while the window is put together
            MainActivity.asset(getAssets(), "page.js");
            MainActivity.asset(getAssets(), "app.css");
        }, "scripts").start();
        new Thread(() -> {   // nothing here is worth waiting for
            UpdateJob.schedule(this);
            removeOld();
        }, "clean-up").start();
    }

    SharedPreferences prefs() {
        return getSharedPreferences("settings", MODE_PRIVATE);
    }

    boolean backgroundPlay() {
        return prefs().getBoolean("background_play", true);
    }

    /** The same for Shorts. Until 1.4.39 one setting was for both, so this begins with what that says. */
    boolean backgroundShorts() {
        if (!prefs().contains("background_shorts")) {
            prefs().edit().putBoolean("background_shorts", backgroundPlay()).apply();
        }
        return prefs().getBoolean("background_shorts", true);
    }

    private void removeOld() {
        delete(new File(getFilesDir(), "blocker/one_hosts"));   // a blocker of 1.4.1
        // Up to 1.4 the app carried Firefox's engine, whose files can take hundreds of megabytes.
        File profile = new File(getFilesDir(), "mozilla");
        if (!profile.exists()) return;
        delete(profile);
        delete(getCacheDir());
        prefs().edit().remove("last_page").remove("last_page_time").apply();
    }

    static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
