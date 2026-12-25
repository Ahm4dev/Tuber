package com.auditcafe.Tuber;

import android.net.Uri;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decides which addresses belong inside the app. */
final class Links {
    static final String HOME = "https://m.youtube.com/";
    /** Where a page waits to be sent on to a video: it has all of the site's parts, but few pictures and no previews. */
    static final String LIGHT = "https://m.youtube.com/feed/you";

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"'«»()\\[\\]]+");
    private static final Pattern GOOGLE = Pattern.compile("(.+\\.)?google\\.(com?\\.)?[a-z]{2,3}");
    /** Those of Google's sites that belong to the session: signing in, consent and the account. */
    private static final Pattern ACCOUNT = Pattern.compile("(accounts|consent|myaccount)\\.google\\.(com?\\.)?[a-z]{2,3}");

    private static final Pattern SETTINGS = Pattern.compile("(?:^|;\\s*)PREF=([^;]*)");
    private static final long DARK_PHONE = 0x40000000;   // among the flags in "f6"

    private Links() {}

    static boolean isWeb(Uri uri) {
        return "https".equals(uri.getScheme()) || "http".equals(uri.getScheme());
    }

    static boolean isYouTube(Uri uri) {
        String host = host(uri);
        return isWeb(uri) && (within(host, "youtube.com") || within(host, "youtu.be")
                || within(host, "youtube-nocookie.com"));
    }

    /** The kinds of page, each of which has a WebView of its own. */
    enum Kind { LIST, SHORTS, WATCH }

    /** Which WebView a page of YouTube's mobile site belongs to. */
    static Kind kind(Uri uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (path.equals("/watch")) return Kind.WATCH;
        return path.equals("/shorts") || path.startsWith("/shorts/") ? Kind.SHORTS : Kind.LIST;
    }

    /** True for the site itself, as against its pages for consent, accounts and the like. */
    static boolean isSite(Uri uri) {
        String host = host(uri);
        return isWeb(uri) && (host.equals("m.youtube.com") || host.equals("www.youtube.com")
                || host.equals("youtube.com") || host.equals("youtu.be"));
    }

    /** Turns the various forms of an address into the one the mobile site uses. */
    static Uri mobile(Uri uri) {
        // The music site and the one for embedding have the same videos.
        String site = host(uri);
        boolean other = isWeb(uri) && (site.equals("music.youtube.com") && kind(uri) == Kind.WATCH
                || within(site, "youtube-nocookie.com"));
        if (!isSite(uri) && !other) return uri;
        Uri.Builder out = uri.buildUpon().scheme("https").authority("m.youtube.com");
        List<String> parts = uri.getPathSegments();
        String id = null;
        if (host(uri).equals("youtu.be") && !parts.isEmpty()) id = parts.get(0);
        else if (parts.size() == 2 && List.of("live", "embed", "v", "e").contains(parts.get(0))) id = parts.get(1);
        if (id != null) {
            out.path("/watch").clearQuery().appendQueryParameter("v", id);
            for (String name : new String[] {"t", "list"}) {
                String value = uri.getQueryParameter(name);
                if (value != null) out.appendQueryParameter(name, value);
            }
        }
        return out.build();
    }

    /**
     * Whether a link on YouTube stays in the app. Others of Google, such as a form or the Play Store in
     * a description, do not: they would take the place of the video.
     *
     * @param redirect YouTube's server sent it here, as it does to have a question answered
     */
    static boolean isInternal(Uri uri, boolean redirect) {
        return isYouTube(uri) || isWeb(uri) && (redirect ? GOOGLE : ACCOUNT).matcher(host(uri)).matches();
    }

    /** The address to give to others: short, and without what the mobile site adds for itself. */
    static String shareable(String address) {
        Uri uri = Uri.parse(address);
        if (!isSite(uri)) return address;
        String id = kind(uri) == Kind.WATCH ? uri.getQueryParameter("v") : null;
        Uri.Builder out = id != null ? Uri.parse("https://youtu.be").buildUpon().appendPath(id)
                : uri.buildUpon().scheme("https").authority("www.youtube.com").clearQuery().fragment(null);
        for (String name : uri.getQueryParameterNames()) {
            if (List.of("pp", "si", "app", "persist_app", "themeRefresh").contains(name) || id != null && name.equals("v")) continue;
            out.appendQueryParameter(name, uri.getQueryParameter(name));
        }
        return out.build().toString();
    }

    /**
     * The value for the site's cookie of settings that says whether the phone is dark. The site itself
     * only notes that with the first page after a change, which then comes in the look of before.
     *
     * @param cookies all that the site has, as they are sent to it; may be null
     */
    static String settings(String cookies, boolean night) {
        Matcher found = SETTINGS.matcher(cookies == null ? "" : cookies);
        long flags = 0;
        StringBuilder others = new StringBuilder();
        for (String part : found.find() ? found.group(1).split("&") : new String[0]) {
            if (part.matches("f6=[0-9a-fA-F]{1,15}")) flags = Long.parseLong(part.substring(3), 16);
            else if (!part.isEmpty() && !part.startsWith("f6=")) others.append('&').append(part);
        }
        flags = night ? flags | DARK_PHONE : flags & ~DARK_PHONE;
        return "f6=" + Long.toHexString(flags) + others;
    }

    static final int LOOK_OF_PHONE = 0;
    static final int LOOK_DARK = 1;
    static final int LOOK_LIGHT = 2;
    private static final long CHOSEN_DARK = 0x400;
    private static final long CHOSEN_LIGHT = 0x80000;

    /** The look that is chosen in those settings, here or in the site's own menu. */
    static int look(String cookies) {
        long flags = flags(cookies);
        return (flags & CHOSEN_LIGHT) != 0 ? LOOK_LIGHT : (flags & CHOSEN_DARK) != 0 ? LOOK_DARK : LOOK_OF_PHONE;
    }

    /** The settings with another look, see {@link #settings(String, boolean)}. */
    static String settings(String cookies, boolean night, int look) {
        String value = settings(cookies, night);
        long flags = flags("PREF=" + value) & ~(CHOSEN_DARK | CHOSEN_LIGHT)
                | (look == LOOK_DARK ? CHOSEN_DARK : look == LOOK_LIGHT ? CHOSEN_LIGHT : 0);
        return value.replaceFirst("^f6=[0-9a-f]+", "f6=" + Long.toHexString(flags));
    }

    private static long flags(String cookies) {
        Matcher found = SETTINGS.matcher(cookies == null ? "" : cookies);
        for (String part : found.find() ? found.group(1).split("&") : new String[0]) {
            if (part.matches("f6=[0-9a-fA-F]{1,15}")) return Long.parseLong(part.substring(3), 16);
        }
        return 0;
    }

    /** Whether those settings say so already. */
    static boolean knowsLook(String cookies, boolean night) {
        Matcher found = SETTINGS.matcher(cookies == null ? "" : cookies);
        return found.find() && (flags(cookies) & DARK_PHONE) != 0 == night;
    }

    /** Unwraps youtube.com/redirect?q=..., the form links in descriptions take. */
    static Uri unwrap(Uri uri) {
        if (isYouTube(uri) && "/redirect".equals(uri.getPath())) {
            String target = uri.getQueryParameter("q");
            if (target != null && isWeb(Uri.parse(target))) return Uri.parse(target);
        }
        return uri;
    }

    /** Finds a YouTube address in text shared from another app, or returns null. */
    static String fromSharedText(String text) {
        if (text == null) return null;
        Matcher matcher = URL.matcher(text);
        while (matcher.find()) {
            String trimmed = matcher.group().replaceAll("[.,;:!?،؛؟…]+$", "");
            if (isYouTube(Uri.parse(trimmed))) return trimmed;
        }
        return null;
    }

    private static String host(Uri uri) {
        return uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean within(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }
}
