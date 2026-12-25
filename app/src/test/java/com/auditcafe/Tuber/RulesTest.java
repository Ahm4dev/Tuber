package com.auditcafe.Tuber;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/** Runs on the uBlock files that the app bundles. */
public class RulesTest {
    private static Rules rules;

    @BeforeClass
    public static void compile() throws Exception {
        Path folder = Path.of("blocker");
        Rules made = Rules.compile(path -> Files.readString(folder.resolve(path)));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        made.write(new DataOutputStream(bytes));
        rules = Rules.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        assertEquals(made.size(), rules.size());
        assertEquals(made.css, rules.css);
        System.out.println(rules.size() + " rules, " + bytes.size() + " bytes\n" + rules.css);
    }

    @Test
    public void scriptsAreCutToYouTube() throws Exception {
        StringBuilder all = new StringBuilder();
        for (String path : Rules.scripts()) all.append(Files.readString(Path.of("blocker", path))).append('\n');
        String cut = Rules.forYouTube(all.toString());
        System.out.println("scripts: " + all.length() + " -> " + cut.length());
        assertTrue(cut.length() < all.length() / 2);
        assertTrue(cut.contains("\"m.youtube.com\"") && cut.contains("adPlacements"));
        assertEquals(cut, Rules.forYouTube(cut));
        assertTrue(Rules.forYouTube("something else").endsWith("\nsomething else"));
        Files.writeString(Path.of("build/scripts-cut.js"), cut);
        Files.writeString(Path.of("build/scripts-all.js"), all.toString());
    }

    private static String ask(String url, int types) {
        return rules.check(url, URI.create(url).getHost(), types, "GET");
    }

    @Test
    public void adsAreBlocked() {
        int any = Rules.XHR | Rules.SCRIPT;
        for (String url : new String[] {
                "https://googleads.g.doubleclick.net/pagead/id",
                "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js?client=1",
                "https://m.youtube.com/pagead/adview?ai=1",
                "https://m.youtube.com/api/stats/ads?ver=2",
                "https://m.youtube.com/youtubei/v1/player/ad_break?key=1",
                "https://www.googleadservices.com/pagead/conversion/1/",
        }) assertFalse(url, ask(url, any) == Rules.PASS);
        assertEquals("doubleclick_instream_ad_status.js",
                ask("https://static.doubleclick.net/instream/ad_status.js", Rules.SCRIPT));
    }

    @Test
    public void youTubeItselfWorks() {
        for (String url : new String[] {
                "https://m.youtube.com/youtubei/v1/get_watch?prettyPrint=false",
                "https://m.youtube.com/youtubei/v1/browse?prettyPrint=false",
                "https://m.youtube.com/youtubei/v1/reel/reel_item_watch?prettyPrint=false",
                "https://m.youtube.com/api/stats/watchtime?ns=yt&el=detailpage&cpn=a",
                "https://m.youtube.com/api/stats/playback?ns=yt&el=detailpage&cpn=a",
                "https://rr3---sn-abc.googlevideo.com/videoplayback?expire=1&ei=a&ip=1.1.1.1&id=o-A&itag=251",
                "https://m.youtube.com/s/player/abc/player-plasma-ias-phone-ar.vflset/base.js",
                "https://m.youtube.com/sw.js",
        }) assertEquals(url, Rules.PASS, ask(url, Rules.XHR | Rules.SCRIPT));
        assertEquals(Rules.PASS, ask("https://i.ytimg.com/vi/aqz-KE-bpKQ/hqdefault.jpg", Rules.IMAGE));
        assertEquals(Rules.PASS, ask("https://i.ytimg.com/c_exp/UgwXSq/IMFb_webp_animated_original_aspect_ratio.webp?sqp=a&rs=b", Rules.IMAGE));
        assertEquals(Rules.PASS, ask("https://yt3.ggpht.com/a/default-user=s48-c", Rules.IMAGE));
        assertEquals(Rules.PASS, ask("https://fonts.gstatic.com/s/roboto/v1/a.woff2", Rules.FONT));
    }

    @Test
    public void filterSyntax() {
        assertTrue(Rules.matches("||example.com^", "https://a.example.com/x"));
        assertTrue(Rules.matches("||example.com^", "https://example.com"));
        assertFalse(Rules.matches("||example.com^", "https://badexample.com/"));
        assertFalse(Rules.matches("||example.com^", "https://a.net/?u=example.com/"));
        assertTrue(Rules.matches("/ads/*.js|", "https://a.net/ads/one.js/two.js"));
        assertFalse(Rules.matches("/ads/*.js|", "https://a.net/ads/one.js?x"));
        assertTrue(Rules.matches("|https://a.net/", "https://a.net/"));
        assertFalse(Rules.matches("|a.net/", "https://a.net/"));
        assertTrue(Rules.matches("^ad^*&v=1", "https://a.net/ad/?x&v=1&b"));
    }

    @Test
    public void textLists() {
        Rules list = Rules.compileLists(java.util.List.of(String.join("\n",
                "! Version: 1", "||ads.example^", "||cdn.example^$third-party,script", "@@||ok.ads.example^",
                "||only.example^$domain=other.com", "||here.example/ad$domain=youtube.com|other.com",
                "/banner/*/ad.$image,~third-party", "||gone.example^$popup", "/^https:.*ad/$script",
                "||swap.example/x.js$script,redirect=noopjs", "||hard.example^$important", "@@||hard.example^",
                "||vital.example/x.js$important,script,redirect=noopjs", "@@||vital.example^",
                "example.com##.other", "##.general", "youtube.com##.ad", "m.youtube.com##.kept", "youtube.com#@#.kept",
                "youtube.com#%#//scriptlet('set-constant', 'a.b', 'it\\'s, ok')", "youtube.com#%#run()",
                "www.youtube.com#%#//scriptlet('no')")));
        assertEquals(Rules.BLOCK, list.check("https://x.ads.example/a", "x.ads.example", Rules.XHR, "GET"));
        assertEquals(Rules.PASS, list.check("https://ok.ads.example/a", "ok.ads.example", Rules.XHR, "GET"));
        assertEquals(Rules.PASS, list.check("https://cdn.example/a", "cdn.example", Rules.IMAGE, "GET"));
        assertEquals(Rules.BLOCK, list.check("https://cdn.example/a", "cdn.example", Rules.SCRIPT, "GET"));
        assertEquals(Rules.PASS, list.check("https://only.example/", "only.example", Rules.XHR, "GET"));
        assertEquals(Rules.BLOCK, list.check("https://here.example/ad1", "here.example", Rules.XHR, "GET"));
        assertEquals(Rules.PASS, list.check("https://gone.example/", "gone.example", Rules.XHR, "GET"));
        assertEquals("noop.js", list.check("https://swap.example/x.js", "swap.example", Rules.SCRIPT, "GET"));
        assertEquals(Rules.BLOCK, list.check("https://hard.example/", "hard.example", Rules.XHR, "GET"));
        assertEquals("noop.js", list.check("https://vital.example/x.js", "vital.example", Rules.SCRIPT, "GET"));
        assertEquals(".ad{display:none!important}\n", list.css);
        assertEquals(java.util.List.of(
                new Rules.Scriptlet("set-constant", java.util.List.of("a.b", "it's, ok")),
                new Rules.Scriptlet(null, java.util.List.of("run()"))), list.scriptlets);
    }

    @Test
    public void quickEnough() {
        String url = "https://rr3---sn-abc.googlevideo.com/videoplayback?expire=1&ei=a&ip=1.1.1.1&id=o-A&itag=251&source=youtube&requiressl=yes&mh=a&mm=31&mn=sn&ms=au&mv=m&mvi=3&pl=24&initcwndbps=1&vprv=1&mime=audio&ns=a&gir=yes&clen=1&dur=1&lmt=1&mt=1&fvip=1&keepalive=yes&c=MWEB&txp=1&n=a&sparams=expire";
        for (int i = 0; i < 3000; i++) ask(url, Rules.XHR);
        long start = System.nanoTime();
        for (int i = 0; i < 1000; i++) ask(url, Rules.XHR);
        long micros = (System.nanoTime() - start) / 1_000_000;
        System.out.println(micros + " µs per long address");
        assertTrue(micros < 2000);
    }
}
