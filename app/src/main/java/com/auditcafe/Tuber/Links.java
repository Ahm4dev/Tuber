package com.auditcafe.Tuber;

import android.net.Uri;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decides which addresses belong inside the app. */
final class Links {
    static final String HOME = "https://m.youtube.com/";

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"'«»()\\[\\]]+");
    private static final Pattern GOOGLE = Pattern.compile("(.+\\.)?google\\.(com?\\.)?[a-z]{2,3}");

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
        if (!isSite(uri)) return uri;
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

    static boolean isInternal(Uri uri) {
        return isYouTube(uri) || (isWeb(uri) && GOOGLE.matcher(host(uri)).matches());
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
