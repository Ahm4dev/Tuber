package com.auditcafe.Tuber;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

public class FormatsTest {
    private static JSONObject format(String url, String mime, String label, int bitrate) throws JSONException {
        return new JSONObject().put("url", "https://a/" + url).put("mimeType", mime).put("bitrate", bitrate)
                .put("contentLength", "1000").put("qualityLabel", label);
    }

    private static final String AVC = "video/mp4; codecs=\"avc1.640028\"";
    private static final String VP9 = "video/webm; codecs=\"vp9\"";
    private static final String AAC = "audio/mp4; codecs=\"mp4a.40.2\"";
    private static final String OPUS = "audio/webm; codecs=\"opus\"";

    private static List<Formats.Choice> choices(JSONArray apart, JSONArray whole) throws JSONException {
        return Formats.choices(new JSONObject().put("streamingData",
                new JSONObject().put("adaptiveFormats", apart).put("formats", whole)));
    }

    @Test
    public void picturesComeWithSoundOfTheirFamily() throws JSONException {
        List<Formats.Choice> found = choices(new JSONArray()
                .put(format("720", AVC, "720p", 5)).put(format("1080", AVC, "1080p60", 9)).put(format("1080low", AVC, "1080p", 7))
                .put(format("v1080", VP9, "1080p60", 99)).put(format("v2160", VP9, "2160p", 50))
                .put(format("hdr", "video/webm; codecs=\"vp09.02.51.10\"", "2160p60 HDR", 90))
                .put(format("aac", AAC, "", 3)).put(format("opus", OPUS, "", 4)),
                new JSONArray().put(format("360", "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", "360p", 2)));
        assertEquals(List.of(2160, 1080, 720, 360, 0), found.stream().map(Formats.Choice::lines).toList());
        assertEquals("https://a/v2160", found.get(0).picture().url());
        assertEquals("https://a/opus", found.get(0).sound().url());
        assertEquals("webm", found.get(0).extension());
        assertEquals("https://a/1080", found.get(1).picture().url());
        assertEquals("https://a/aac", found.get(1).sound().url());
        assertEquals("mp4", found.get(1).extension());
        assertEquals(2000, found.get(1).size());
        assertNull(found.get(3).sound());
        assertEquals("m4a", found.get(4).extension());
    }

    @Test
    public void theSoundIsThatOfTheVideoItself() throws JSONException {
        List<Formats.Choice> found = choices(new JSONArray()
                .put(format("dubbed", AAC, "", 9).put("audioTrack", new JSONObject().put("audioIsDefault", false)))
                .put(format("even", AAC, "", 8).put("isDrc", true))
                .put(format("own", AAC, "", 3).put("audioTrack", new JSONObject().put("audioIsDefault", true))), null);
        assertEquals(1, found.size());
        assertEquals("https://a/own", found.get(0).sound().url());
    }

    @Test
    public void whatHasNoAddressOrEndIsLeftOut() throws JSONException {
        JSONObject none = format("a", AAC, "", 3);
        none.remove("url");
        JSONObject live = format("b", AAC, "", 3);
        live.remove("contentLength");
        assertTrue(choices(new JSONArray().put(none).put(live), null).isEmpty());
        assertTrue(Formats.choices(new JSONObject()).isEmpty());
    }

    @Test
    public void titlesBecomeNamesOfFiles() {
        assertEquals("ما هذا؟ 1 2", Formats.fileName(" ما هذا؟ 1/2\n", "id"));
        assertEquals("id", Formats.fileName("...", "id"));
        assertTrue(Formats.fileName("😀".repeat(100), "id").getBytes(StandardCharsets.UTF_8).length <= 180);
    }
}
