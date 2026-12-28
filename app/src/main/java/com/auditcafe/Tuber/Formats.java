package com.auditcafe.Tuber;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Finds what can be downloaded in YouTube's answer about a video. Picture and sound mostly come as
 * two files, which the phone can put together if both are of the same family.
 */
final class Formats {
    /** One file on YouTube's servers. */
    record Stream(String url, long size, long bitrate) {}

    /**
     * @param lines   of the picture, 0 for sound alone
     * @param label   such as "1080p60"; empty for sound alone
     * @param webm    whether the result is WebM, otherwise it is MP4
     * @param picture null for sound alone
     * @param sound   null if the picture's file has the sound as well
     */
    record Choice(int lines, String label, boolean webm, Stream picture, Stream sound) {
        long size() {
            return (picture == null ? 0 : picture.size) + (sound == null ? 0 : sound.size);
        }

        String extension() {
            return picture == null ? "m4a" : webm ? "webm" : "mp4";
        }
    }

    private Formats() {}

    /** The best first, and sound alone last. Empty if there is nothing, as for a live broadcast. */
    static List<Choice> choices(JSONObject answer) {
        List<Choice> all = new ArrayList<>();
        JSONObject data = answer.optJSONObject("streamingData");
        if (data == null) return all;
        List<JSONObject> apart = usable(data.optJSONArray("adaptiveFormats"));
        Stream aac = sound(apart, "audio/mp4", "mp4a");
        Stream opus = sound(apart, "audio/webm", "opus");

        // H.264 plays everywhere, so the other kind is only for sizes which that does not come in.
        Map<Integer, Choice> found = new TreeMap<>(Comparator.reverseOrder());
        if (aac != null) pictures(found, apart, "video/mp4", "avc1", aac, false);
        if (opus != null) pictures(found, apart, "video/webm", "vp9", opus, true);
        pictures(found, usable(data.optJSONArray("formats")), "video/mp4", "avc1", null, false);
        all.addAll(found.values());
        if (aac != null) all.add(new Choice(0, "", false, null, aac));
        return all;
    }

    private static List<JSONObject> usable(JSONArray formats) {
        List<JSONObject> usable = new ArrayList<>();
        for (int i = 0; formats != null && i < formats.length(); i++) {
            JSONObject format = formats.optJSONObject(i);
            if (format != null && format.optString("url").startsWith("https://") && format.optLong("contentLength") > 0) {
                usable.add(format);
            }
        }
        return usable;
    }

    private static boolean is(JSONObject format, String type, String codec) {
        String mime = format.optString("mimeType");
        return mime.startsWith(type + ";") && mime.contains("codecs=\"" + codec);
    }

    private static Stream stream(JSONObject format) {
        return new Stream(format.optString("url"), format.optLong("contentLength"), format.optLong("bitrate"));
    }

    /** The sound in the language of the video itself, and not the one with its loudness evened out. */
    private static Stream sound(List<JSONObject> formats, String type, String codec) {
        Stream best = null;
        for (JSONObject format : formats) {
            JSONObject track = format.optJSONObject("audioTrack");
            if (!is(format, type, codec) || format.optBoolean("isDrc")
                    || track != null && !track.optBoolean("audioIsDefault")) continue;
            Stream stream = stream(format);
            if (best == null || stream.bitrate > best.bitrate) best = stream;
        }
        return best;
    }

    private static void pictures(Map<Integer, Choice> found, List<JSONObject> formats, String type, String codec,
            Stream sound, boolean webm) {
        Map<Integer, Choice> own = new TreeMap<>();
        for (JSONObject format : formats) {
            String label = format.optString("qualityLabel");   // the height would be that of an upright Short
            if (!is(format, type, codec) || !label.matches("\\d{3,4}p.*")) continue;
            int lines = Integer.parseInt(label.substring(0, label.indexOf('p')));
            Stream stream = stream(format);
            Choice last = own.get(lines);
            if (last == null || stream.bitrate > last.picture.bitrate) {
                own.put(lines, new Choice(lines, label, webm, stream, sound));
            }
        }
        own.forEach(found::putIfAbsent);
    }

    /** A name for the file that every kind of storage accepts; those allow 255 bytes. */
    static String fileName(String title, String fallback) {
        String clean = title.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]+", " ").replaceAll("\\s+", " ").trim();
        StringBuilder name = new StringBuilder();
        int bytes = 0;
        for (int at = 0; at < clean.length(); ) {
            int letter = clean.codePointAt(at);
            String text = new String(Character.toChars(letter));
            bytes += text.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 180) break;
            name.append(text);
            at += text.length();
        }
        String result = name.toString().replaceAll("^[. ]+|[. ]+$", "");
        return result.isEmpty() ? fallback : result;
    }
}
