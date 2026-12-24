package com.auditcafe.Tuber;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies an ad blocker's rules to the requests of a YouTube page. uBlock Origin Lite's are written
 * for the browser's declarativeNetRequest, which WebView lacks, so this does the same: the highest
 * priority wins, and among equals allowing goes before blocking, and blocking before replacing.
 * AdGuard's text lists are given the same priorities.
 * Rules for other sites' pages, and those that change headers or addresses, are left out.
 */
final class Rules {
    static final int SCRIPT = 1, XHR = 2, IMAGE = 4, STYLE = 8, FONT = 16, MEDIA = 32, FRAME = 64, PING = 128, OTHER = 256;
    /** What {@link #check} answers when the request may go on, or must not. */
    static final String PASS = null, BLOCK = "";

    private static final int MAGIC = 0x54524C33;
    private static final int ALL = 511;
    private static final int THIRD = 1, FIRST = 2, CASE = 4;
    private static final int DO_REPLACE = 0, DO_BLOCK = 1, DO_ALLOW = 2;
    private static final long[] NONE = {};
    private static final String[] SITE = {"m.youtube.com", "youtube.com", "com"};

    private static final class Rule {
        String filter;       // null: any address
        String replacement;  // a file of uBlock's web_accessible_resources
        int rank;            // priority and action in one number
        int types;
        int flags;
        long[] hosts = NONE;     // sorted; empty: any
        long[] notHosts = NONE;
        List<String> methods = List.of();
    }

    private final Rule[] rules;
    private final long[] hostKeys;   // sorted, each with the rule of the same index in hostRules
    private final int[] hostRules;
    private final int[] tokens;      // sorted hashes of words; the rules of one are in tokenRules, from
    private final int[] tokenStarts; // where this says to where it says for the next
    private final int[] tokenRules;
    private final int[] anywhere;    // rules without a word to look them up by
    /** Selectors of what is to be hidden on m.youtube.com. */
    final String css;
    /** What a text list wants to run in the page: a name with its arguments, or one piece of code. */
    final List<Scriptlet> scriptlets = new ArrayList<>();

    static final class Scriptlet {
        final String name;   // null: args holds code
        final List<String> args;

        Scriptlet(String name, List<String> args) {
            this.name = name;
            this.args = args;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Scriptlet that && java.util.Objects.equals(name, that.name) && args.equals(that.args);
        }

        @Override
        public int hashCode() {
            return args.hashCode();
        }
    }

    private Rules(Rule[] rules, String css) {
        this.rules = rules;
        this.css = css;
        int hostCount = 0;
        for (Rule rule : rules) if (rule.filter == null) hostCount += rule.hosts.length;
        long[][] pairs = new long[hostCount][];
        Map<Integer, List<Integer>> words = new HashMap<>();
        List<Integer> rest = new ArrayList<>();
        int at = 0;
        for (int i = 0; i < rules.length; i++) {
            if (rules[i].filter == null) {
                for (long host : rules[i].hosts) pairs[at++] = new long[] {host, i};
                continue;
            }
            int token = token(rules[i].filter);
            if (token == 0) rest.add(i);
            else words.computeIfAbsent(token, k -> new ArrayList<>(2)).add(i);
        }
        Arrays.sort(pairs, (a, b) -> Long.compare(a[0], b[0]));
        hostKeys = new long[hostCount];
        hostRules = new int[hostCount];
        for (int i = 0; i < hostCount; i++) {
            hostKeys[i] = pairs[i][0];
            hostRules[i] = (int) pairs[i][1];
        }
        tokens = words.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();
        tokenStarts = new int[tokens.length + 1];
        List<Integer> inOrder = new ArrayList<>();
        for (int i = 0; i < tokens.length; i++) {
            inOrder.addAll(words.get(tokens[i]));
            tokenStarts[i + 1] = inOrder.size();
        }
        tokenRules = ints(inOrder);
        anywhere = ints(rest);
    }

    /** From a file, which has the order above ready. */
    private Rules(Rule[] rules, String css, long[] hostKeys, int[] hostRules, int[] tokens, int[] tokenStarts,
                  int[] tokenRules, int[] anywhere) {
        this.rules = rules;
        this.css = css;
        this.hostKeys = hostKeys;
        this.hostRules = hostRules;
        this.tokens = tokens;
        this.tokenStarts = tokenStarts;
        this.tokenRules = tokenRules;
        this.anywhere = anywhere;
    }

    /** Rules and hosts together. */
    int size() {
        return rules.length + hostKeys.length;
    }

    // ---- Asking ----

    /** @return {@link #PASS}, {@link #BLOCK}, or the name of the file to answer with */
    String check(String url, String host, int types, String method) {
        String lower = url.toLowerCase(Locale.ROOT);
        host = host.toLowerCase(Locale.ROOT);
        boolean first = host.equals("youtube.com") || host.endsWith(".youtube.com");
        long[] hashes = parents(host);
        Rule best = null;
        for (long hash : hashes) {
            int i = Arrays.binarySearch(hostKeys, hash);
            if (i < 0) continue;
            while (i > 0 && hostKeys[i - 1] == hash) i--;
            for (; i < hostKeys.length && hostKeys[i] == hash; i++) {
                best = better(best, rules[hostRules[i]], url, lower, hashes, types, first, method);
            }
        }
        for (int i : anywhere) best = better(best, rules[i], url, lower, hashes, types, first, method);
        for (int i = 0, n = lower.length(); i < n; ) {
            if (!isWord(lower.charAt(i))) { i++; continue; }
            int hash = 7;
            for (; i < n && isWord(lower.charAt(i)); i++) hash = hash * 31 + lower.charAt(i);
            int found = Arrays.binarySearch(tokens, hash);
            if (found < 0) continue;
            for (int r = tokenStarts[found]; r < tokenStarts[found + 1]; r++) {
                best = better(best, rules[tokenRules[r]], url, lower, hashes, types, first, method);
            }
        }
        if (best == null || best.rank % 4 == DO_ALLOW) return PASS;
        return best.rank % 4 == DO_BLOCK ? BLOCK : best.replacement;
    }

    private static Rule better(Rule best, Rule rule, String url, String lower, long[] hosts, int types,
                               boolean first, String method) {
        if (best != null && rule.rank <= best.rank) return best;
        if ((rule.types & types) == 0) return best;
        if ((rule.flags & THIRD) != 0 && first || (rule.flags & FIRST) != 0 && !first) return best;
        if (!rule.methods.isEmpty() && !rule.methods.contains(method.toLowerCase(Locale.ROOT))) return best;
        if (rule.filter != null && rule.hosts.length > 0 && !any(rule.hosts, hosts)) return best;
        if (rule.notHosts.length > 0 && any(rule.notHosts, hosts)) return best;
        if (rule.filter != null && !matches(rule.filter, (rule.flags & CASE) != 0 ? url : lower)) return best;
        return rule;
    }

    private static boolean any(long[] sorted, long[] wanted) {
        for (long one : wanted) if (Arrays.binarySearch(sorted, one) >= 0) return true;
        return false;
    }

    /** "||" is the start of a host's part, "|" an end of the address, "^" a separator, "*" anything. */
    static boolean matches(String filter, String url) {
        if (filter.startsWith("||")) {
            int start = url.indexOf("://") + 3;
            int end = start;
            while (end < url.length() && "/?#:".indexOf(url.charAt(end)) < 0) end++;
            for (int at = start; at < end; ) {
                if (matchHere(filter, 2, url, at)) return true;
                int dot = url.indexOf('.', at);
                if (dot < 0 || dot >= end) return false;
                at = dot + 1;
            }
            return false;
        }
        if (filter.startsWith("|")) return matchHere(filter, 1, url, 0);
        if (filter.startsWith("*")) return matchHere(filter, 0, url, 0);
        char start = filter.charAt(0);
        if (start == '^') {
            for (int at = 0; at <= url.length(); at++) if (matchHere(filter, 0, url, at)) return true;
            return false;
        }
        // Most places are ruled out by the first character, which indexOf looks for much faster.
        for (int at = url.indexOf(start); at >= 0; at = url.indexOf(start, at + 1)) {
            if (matchHere(filter, 0, url, at)) return true;
        }
        return false;
    }

    private static boolean matchHere(String filter, int f, String url, int u) {
        int star = -1;
        int resume = 0;
        while (true) {
            if (f == filter.length()) return true;   // the rest of the address may be anything
            char c = filter.charAt(f);
            if (c == '*') {
                star = f++;
                resume = u;
                continue;
            }
            boolean end = u >= url.length();
            if (c == '|' && f == filter.length() - 1 && end) return true;
            if (c == '^' && end) {   // the end counts as a separator
                f++;
                continue;
            }
            if (!end && !(c == '|' && f == filter.length() - 1)
                    && (c == '^' ? isSeparator(url.charAt(u)) : c == url.charAt(u))) {
                f++;
                u++;
                continue;
            }
            if (star < 0 || resume >= url.length()) return false;
            f = star + 1;
            u = ++resume;
        }
    }

    private static boolean isSeparator(char c) {
        return !(isWord(c) || c >= 'A' && c <= 'Z' || c == '_' || c == '-' || c == '.' || c == '%');
    }

    private static boolean isWord(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
    }

    private static final Set<String> COMMON = Set.of("http", "https", "www", "com");

    /** The longest word that any matching address must contain whole, or 0. */
    private static int token(String filter) {
        String text = filter.toLowerCase(Locale.ROOT);
        int best = 0;
        int length = 1;   // a single letter finds too much
        for (int i = 0, n = text.length(); i < n; ) {
            if (!isWord(text.charAt(i))) { i++; continue; }
            int from = i;
            int hash = 7;
            for (; i < n && isWord(text.charAt(i)); i++) hash = hash * 31 + text.charAt(i);
            boolean whole = from > 0 && text.charAt(from - 1) != '*' && i < n && text.charAt(i) != '*';
            if (whole && i - from > length && !COMMON.contains(text.substring(from, i))) {
                best = hash;
                length = i - from;
            }
        }
        return best;
    }

    /** The hashes of a host and of every domain it is in. */
    private static long[] parents(String host) {
        int count = 1;
        for (int i = 0; i < host.length(); i++) if (host.charAt(i) == '.') count++;
        long[] all = new long[count];
        for (int i = 0, from = 0; i < count; i++, from = host.indexOf('.', from) + 1) all[i] = hash(host, from);
        return all;
    }

    private static long hash(String text) {
        return hash(text, 0);
    }

    private static long hash(String text, int from) {
        long hash = 0xcbf29ce484222325L;
        for (int i = from; i < text.length(); i++) hash = (hash ^ text.charAt(i)) * 0x100000001b3L;
        return hash;
    }

    private static int[] ints(List<Integer> list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    // ---- Reading uBlock's own files ----

    interface Source {
        String read(String path) throws IOException;
    }

    private static final String[] NETWORK = {"ublock-filters", "easylist", "easyprivacy", "pgl",
            "ublock-badware", "adguard-mobile"};
    private static final String[] COSMETIC = {"ublock-filters", "easylist", "adguard-mobile", "annoyances-overlays"};
    private static final String SCRIPTS = "rulesets/scripting/scriptlet/main/";

    // ---- uBlock Origin Lite ----

    /** Every file the app needs from uBlock Origin Lite, relative to its extension folder. */
    static List<String> files() {
        List<String> all = new ArrayList<>(scripts());
        for (String name : NETWORK) all.add("rulesets/main/" + name + ".json");
        for (String name : COSMETIC) all.add("rulesets/scripting/specific/" + name + ".json");
        return all;
    }

    /** These run in the page one after another, as one script. */
    static List<String> scripts() {
        return List.of(SCRIPTS + "scriptlet-begin.js", SCRIPTS + "ublock-filters.js", SCRIPTS + "scriptlet-end.js");
    }

    /** At the start of scripts that have been through {@link #forYouTube}. */
    static final String FOR_YOUTUBE = "/* for YouTube */\n";

    /**
     * uBlock's scripts carry what to do on thousands of sites, and each page has to take in all of it
     * before it can begin. This leaves out the sites on which the app does not run them. If they are
     * not laid out as expected, they stay as they are.
     */
    static String forYouTube(String scripts) {
        if (scripts.startsWith(FOR_YOUTUBE)) return scripts;
        try {
            Matcher hosts = list("scriptletHostnames", scripts);
            Matcher refs = list("arglistRefs", scripts);
            Matcher calls = list("arglists", scripts);
            Matcher words = list("args", scripts);
            JSONArray allHosts = new JSONArray(hosts.group(2));
            JSONArray allRefs = new JSONArray(refs.group(2));
            JSONArray allCalls = new JSONArray(calls.group(2));
            JSONArray allWords = new JSONArray(words.group(2));
            if (allHosts.length() != allRefs.length()) return FOR_YOUTUBE + scripts;
            JSONArray keptHosts = new JSONArray();
            JSONArray keptRefs = new JSONArray();
            JSONObject keptCalls = new JSONObject();
            JSONObject keptWords = new JSONObject();
            Set<Integer> wanted = new java.util.TreeSet<>();
            for (int i = 0; i < allHosts.length(); i++) {
                String host = allHosts.getString(i);
                if (!YOUTUBE_NAMES.matcher(host).matches()) continue;
                keptHosts.put(host);
                keptRefs.put(allRefs.getString(i));
                addNumbers(allRefs.getString(i), wanted);
            }
            // The few that go by a pattern instead of a name could be meant for any site.
            Matcher patterns = Pattern.compile("const scriptletFromRegexes = (?:/\\*.*?\\*/ )?(\\[.*]);").matcher(scripts);
            if (patterns.find()) {
                JSONArray all = new JSONArray(patterns.group(1));
                for (int i = 1; i < all.length(); i += 2) addNumbers(all.getString(i), wanted);
            }
            for (int call : wanted) {
                if (call < 0) continue;
                String numbers = allCalls.getString(call);
                keptCalls.put(String.valueOf(call), numbers);
                String[] parts = numbers.split(",");   // the first says which function
                for (int i = 1; i < parts.length; i++) {
                    keptWords.put(parts[i], allWords.getString(Integer.parseInt(parts[i])));
                }
            }
            if (keptHosts.length() < 3 || keptCalls.length() < 3) return FOR_YOUTUBE + scripts;
            return FOR_YOUTUBE + scripts.replace(hosts.group(), hosts.group(1) + keptHosts + ";")
                    .replace(refs.group(), refs.group(1) + keptRefs + ";")
                    .replace(calls.group(), calls.group(1) + keptCalls + ";")
                    .replace(words.group(), words.group(1) + keptWords + ";");
        } catch (Exception e) {
            return FOR_YOUTUBE + scripts;
        }
    }

    private static final Pattern YOUTUBE_NAMES =
            Pattern.compile("(\\*|com|(.+\\.)?youtube(-nocookie)?\\.(com|\\*))(>>)?");

    /** Finds a list, which has its length in front and is on one line: first what is before it, second the list. */
    private static Matcher list(String name, String scripts) {
        Matcher found = Pattern.compile("(const " + name + " = /\\* \\d+ \\*/ )(\\[.*]);").matcher(scripts);
        if (!found.find()) throw new IllegalArgumentException(name);
        return found;
    }

    private static void addNumbers(String text, Set<Integer> to) {
        for (String number : text.split(",")) to.add(Integer.parseInt(number.trim()));
    }

    static Rules compile(Source source) throws IOException, JSONException {
        List<Rule> all = new ArrayList<>();
        for (String name : NETWORK) {
            JSONArray list = new JSONArray(source.read("rulesets/main/" + name + ".json"));
            for (int i = 0; i < list.length(); i++) {
                Rule rule = rule(list.getJSONObject(i));
                if (rule != null) all.add(rule);
            }
        }
        Set<String> hide = new LinkedHashSet<>();
        Set<String> keep = new LinkedHashSet<>();
        for (String name : COSMETIC) {
            cosmetic(new JSONObject(source.read("rulesets/scripting/specific/" + name + ".json")), hide, keep);
        }
        return new Rules(all.toArray(new Rule[0]), css(hide, keep));
    }

    private static String css(Set<String> hide, Set<String> keep) {
        hide.removeAll(keep);
        StringBuilder css = new StringBuilder();
        // One by one, so that a selector this WebView does not know spoils only itself.
        for (String selector : hide) css.append(selector).append("{display:none!important}\n");
        return css.toString();
    }

    // ---- Text lists: AdGuard's filters ----

    private static final int BLOCK_RANK = 10 * 4 + DO_BLOCK, ALLOW_RANK = 30 * 4 + DO_ALLOW, IMPORTANT = 30 * 4;
    private static final java.util.regex.Pattern HOST_ONLY = java.util.regex.Pattern.compile("\\|\\|([a-z0-9.-]+)\\^");
    /** AdGuard's names for stand-ins, and uBlock's files that are the same. */
    private static final Map<String, String> STAND_INS = Map.ofEntries(
            Map.entry("noopjs", "noop.js"), Map.entry("nooptext", "noop.txt"), Map.entry("noopcss", "noop.css"),
            Map.entry("noopframe", "noop.html"), Map.entry("noopjson", "noop.json"),
            Map.entry("1x1-transparent.gif", "1x1.gif"), Map.entry("2x2-transparent.png", "2x2.png"),
            Map.entry("3x2-transparent.png", "3x2.png"), Map.entry("32x32-transparent.png", "32x32.png"),
            Map.entry("noopmp3-0.1s", "noop-0.1s.mp3"), Map.entry("noopmp4-1s", "noop-1s.mp4"),
            Map.entry("google-ima3", "google-ima.js"), Map.entry("googletagservices-gpt", "googletagservices_gpt.js"),
            Map.entry("google-analytics", "google-analytics_analytics.js"),
            Map.entry("googlesyndication-adsbygoogle", "googlesyndication_adsbygoogle.js"));

    static Rules compileLists(List<String> texts) {
        List<Rule> all = new ArrayList<>();
        Map<String, Rule> byOptions = new HashMap<>();             // rules for whole hosts, joined
        Map<String, java.util.TreeSet<Long>> hosts = new HashMap<>();
        Set<String> hide = new LinkedHashSet<>();
        Set<String> keep = new LinkedHashSet<>();
        Set<Scriptlet> run = new LinkedHashSet<>();
        Set<Scriptlet> skip = new LinkedHashSet<>();
        for (String text : texts) {
            for (int from = 0, to; from < text.length(); from = to + 1) {
                to = text.indexOf('\n', from);
                if (to < 0) to = text.length();
                String line = text.substring(from, to).trim();
                if (line.isEmpty() || line.charAt(0) == '!' || line.charAt(0) == '[' || line.startsWith("# ")) continue;
                if (inPage(line, hide, keep, run, skip)) continue;
                boolean allow = line.startsWith("@@");
                String body = allow ? line.substring(2) : line;
                int dollar = body.lastIndexOf('$');
                String filter = dollar < 0 ? body : body.substring(0, dollar);
                String options = dollar < 0 ? "" : body.substring(dollar + 1);
                if (filter.length() > 1 && filter.startsWith("/") && filter.endsWith("/")) continue;   // an expression
                Rule rule = new Rule();
                rule.types = ALL;
                rule.rank = allow ? ALLOW_RANK : BLOCK_RANK;
                if (!options(rule, options)) continue;
                boolean exact = (rule.flags & CASE) != 0;
                filter = exact ? filter : filter.toLowerCase(Locale.ROOT);
                java.util.regex.Matcher host = HOST_ONLY.matcher(filter);
                if (host.matches() && rule.notHosts.length == 0 && rule.methods.isEmpty()) {
                    String key = rule.rank + "/" + rule.types + "/" + rule.flags + "/" + rule.replacement;
                    byOptions.putIfAbsent(key, rule);
                    hosts.computeIfAbsent(key, k -> new java.util.TreeSet<>()).add(hash(host.group(1)));
                } else if (filter.replace("*", "").length() > 2) {
                    rule.filter = filter;
                    all.add(rule);
                }
            }
        }
        byOptions.forEach((key, rule) -> {
            rule.hosts = hosts.get(key).stream().mapToLong(Long::longValue).toArray();
            all.add(rule);
        });
        Rules rules = new Rules(all.toArray(new Rule[0]), css(hide, keep));
        run.removeAll(skip);
        rules.scriptlets.addAll(run);
        return rules;
    }

    /** Reads what comes after "$". False if the rule is not for here, or wants what cannot be done. */
    private static boolean options(Rule rule, String text) {
        if (text.isEmpty()) return true;
        int only = 0;
        int except = 0;
        boolean important = false;   // added at the end, as options come in any order
        for (String option : text.split("(?<!\\\\),")) {
            boolean not = option.startsWith("~");
            String name = not ? option.substring(1) : option;
            String value = "";
            int equals = name.indexOf('=');
            if (equals > 0) {
                value = name.substring(equals + 1);
                name = name.substring(0, equals);
            }
            int type = switch (name) {
                case "script" -> SCRIPT;
                case "xmlhttprequest", "xhr" -> XHR;
                case "image" -> IMAGE;
                case "stylesheet", "css" -> STYLE;
                case "font" -> FONT;
                case "media" -> MEDIA;
                case "subdocument", "frame" -> FRAME;
                case "ping", "beacon" -> PING;
                case "other", "object", "websocket" -> OTHER;
                default -> 0;
            };
            if (type != 0) {
                if (not) except |= type; else only |= type;
                continue;
            }
            switch (name) {
                case "third-party", "3p" -> rule.flags |= not ? FIRST : THIRD;
                case "first-party", "1p" -> rule.flags |= not ? THIRD : FIRST;
                case "match-case" -> rule.flags |= CASE;
                case "important" -> important = true;
                case "all" -> only |= ALL;
                case "domain", "from" -> {
                    if (!forSite(value.split("\\|"))) return false;
                }
                case "denyallow" -> {
                    String[] names = value.split("\\|");
                    rule.notHosts = new long[names.length];
                    for (int i = 0; i < names.length; i++) rule.notHosts[i] = hash(names[i]);
                    Arrays.sort(rule.notHosts);
                }
                case "method" -> rule.methods = List.of(value.toLowerCase(Locale.ROOT).split("\\|"));
                case "redirect" -> {
                    rule.replacement = STAND_INS.get(value);
                    if (rule.replacement != null && rule.rank == BLOCK_RANK) rule.rank = 11 * 4 + DO_REPLACE;
                }
                default -> { return false; }   // document, popup, csp, replace, badfilter and so on
            }
        }
        if (important) rule.rank += IMPORTANT;
        if (only != 0) rule.types = only;
        rule.types &= ~except;
        return rule.types != 0;
    }

    /** Whether a list of sites includes YouTube's mobile one; an empty one, or one of exceptions, does. */
    private static boolean forSite(String[] names) {
        boolean open = true;
        boolean found = false;
        for (String name : names) {
            boolean not = name.startsWith("~");
            String site = not ? name.substring(1) : name;
            boolean ours = site.equals("m.youtube.com") || site.equals("youtube.com") || site.equals("youtube.*");
            if (not && ours) return false;
            if (!not && !site.isEmpty()) open = false;
            if (!not && ours) found = true;
        }
        return open || found;
    }

    private static final java.util.regex.Pattern MARK = java.util.regex.Pattern.compile("#@?[$%?]{0,2}#|\\$@?\\$");

    /** Rules for what is in the page rather than for requests. @return false if this is none */
    private static boolean inPage(String line, Set<String> hide, Set<String> keep, Set<Scriptlet> run, Set<Scriptlet> skip) {
        if (line.indexOf('#') < 0 && !line.contains("$$") && !line.contains("$@$")) return false;
        java.util.regex.Matcher mark = MARK.matcher(line);
        if (!mark.find()) return false;
        String sites = line.substring(0, mark.start());
        if (!sites.contains("youtube.") || !forSite(sites.split(","))) return true;   // general ones are not needed
        String rest = line.substring(mark.end());
        switch (mark.group()) {
            case "##" -> hide.add(rest);
            case "#@#" -> keep.add(rest);
            case "#%#" -> run.add(scriptlet(rest));
            case "#@%#" -> skip.add(scriptlet(rest));
            default -> { }
        }
        return true;
    }

    /** Splits //scriptlet('name', 'argument', …). */
    private static Scriptlet scriptlet(String text) {
        if (!text.startsWith("//scriptlet(")) return new Scriptlet(null, List.of(text));
        List<String> parts = new ArrayList<>();
        for (int i = 12; i < text.length(); i++) {
            char quote = text.charAt(i);
            if (quote != '\'' && quote != '"') continue;
            StringBuilder part = new StringBuilder();
            for (i++; i < text.length() && text.charAt(i) != quote; i++) {
                if (text.charAt(i) == '\\' && i + 1 < text.length() && text.charAt(i + 1) == quote) i++;
                part.append(text.charAt(i));
            }
            parts.add(part.toString());
        }
        return parts.isEmpty() ? new Scriptlet(null, List.of("")) : new Scriptlet(parts.get(0), parts.subList(1, parts.size()));
    }

    // ---- uBlock's files, continued ----

    private static Rule rule(JSONObject json) throws JSONException {
        JSONObject action = json.getJSONObject("action");
        JSONObject when = json.getJSONObject("condition");
        Rule rule = new Rule();
        int act;
        switch (action.getString("type")) {
            case "allow" -> act = DO_ALLOW;
            case "block" -> act = DO_BLOCK;
            case "redirect" -> {
                act = DO_REPLACE;
                String path = action.getJSONObject("redirect").optString("extensionPath");
                if (path.isEmpty()) return null;
                rule.replacement = path.substring(path.lastIndexOf('/') + 1);
            }
            default -> { return null; }
        }
        rule.rank = json.optInt("priority", 1) * 4 + act;
        if (when.has("regexFilter") || when.has("responseHeaders") || when.has("tabIds")) return null;
        if (!appliesHere(when, "initiatorDomains", "excludedInitiatorDomains")) return null;
        if (!appliesHere(when, "topDomains", "excludedTopDomains")) return null;
        rule.types = types(when.optJSONArray("resourceTypes"), ALL)
                & ~types(when.optJSONArray("excludedResourceTypes"), 0);
        if (rule.types == 0) return null;
        String party = when.optString("domainType");
        if (party.equals("thirdParty")) rule.flags |= THIRD;
        if (party.equals("firstParty")) rule.flags |= FIRST;
        rule.hosts = hashes(when.optJSONArray("requestDomains"));
        rule.notHosts = hashes(when.optJSONArray("excludedRequestDomains"));
        List<String> methods = strings(when.optJSONArray("requestMethods"));
        if (!methods.isEmpty()) rule.methods = methods;
        if (when.has("excludedRequestMethods")) return null;
        String filter = when.optString("urlFilter");
        if (!filter.isEmpty()) {
            boolean exact = when.optBoolean("isUrlFilterCaseSensitive");
            if (exact) rule.flags |= CASE;
            rule.filter = exact ? filter : filter.toLowerCase(Locale.ROOT);
        } else if (rule.hosts.length == 0) {
            return null;   // it would match everything
        }
        return rule;
    }

    /** True unless the rule is for the pages of other sites only. */
    private static boolean appliesHere(JSONObject when, String only, String except) throws JSONException {
        List<String> wanted = strings(when.optJSONArray(only));
        for (String site : SITE) if (strings(when.optJSONArray(except)).contains(site)) return false;
        if (!when.has(only)) return true;
        for (String site : SITE) if (wanted.contains(site)) return true;
        return false;
    }

    private static int types(JSONArray names, int none) throws JSONException {
        if (names == null) return none;
        int types = 0;
        for (String name : strings(names)) {
            types |= switch (name) {
                case "script" -> SCRIPT;
                case "xmlhttprequest" -> XHR;
                case "image" -> IMAGE;
                case "stylesheet" -> STYLE;
                case "font" -> FONT;
                case "media" -> MEDIA;
                case "sub_frame" -> FRAME;
                case "ping" -> PING;
                case "other" -> OTHER;
                default -> 0;   // main_frame is never touched
            };
        }
        return types;
    }

    private static List<String> strings(JSONArray array) throws JSONException {
        if (array == null) return List.of();
        List<String> out = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) out.add(array.getString(i));
        return out;
    }

    private static long[] hashes(JSONArray domains) throws JSONException {
        if (domains == null) return NONE;
        long[] out = new long[domains.length()];
        for (int i = 0; i < out.length; i++) out[i] = hash(domains.getString(i));
        Arrays.sort(out);
        return out;
    }

    /** Hosts point at lists of selectors; a negative number is an exception. */
    private static void cosmetic(JSONObject json, Set<String> hide, Set<String> keep) throws JSONException {
        JSONArray hosts = json.getJSONArray("hostnames");
        JSONArray refs = json.getJSONArray("selectorListRefs");
        JSONArray lists = json.getJSONArray("selectorLists");
        JSONArray selectors = json.getJSONArray("selectors");
        for (int i = 0; i < hosts.length(); i++) {
            String host = hosts.getString(i);
            if (!host.equals("m.youtube.com") && !host.equals("youtube.com") && !host.equals("youtube.*")) continue;
            for (String number : lists.getString(refs.getInt(i)).split(",")) {
                int n = Integer.parseInt(number.trim());
                String selector = selectors.getString(n >= 0 ? n : ~n);
                if (selector.startsWith("{")) continue;   // needs uBlock's own code to be found
                (n >= 0 ? hide : keep).add(selector);
            }
        }
    }

    // ---- A compact copy, which loads much faster ----

    /**
     * Everything is in the order it is needed in, so that reading it is little more than copying. The
     * style sheet comes first, as {@link #readCss} wants nothing else.
     */
    void write(DataOutputStream out) throws IOException {
        out.writeInt(MAGIC);
        writeText(out, css);
        StringBuilder filters = new StringBuilder();
        int[] ranks = new int[rules.length];
        int[] kinds = new int[rules.length];
        List<Integer> special = new ArrayList<>();   // the few that have more to them
        for (int i = 0; i < rules.length; i++) {
            Rule rule = rules[i];
            if (rule.filter != null) filters.append(rule.filter);
            filters.append('\n');
            ranks[i] = rule.rank;
            kinds[i] = rule.types | rule.flags << 16;
            if (rule.replacement != null || rule.filter != null && rule.hosts.length > 0
                    || rule.notHosts.length > 0 || !rule.methods.isEmpty()) special.add(i);
        }
        writeText(out, filters.toString());
        writeInts(out, ranks);
        writeInts(out, kinds);
        writeInts(out, ints(special));
        for (int i : special) {
            Rule rule = rules[i];
            writeText(out, rule.replacement);
            writeLongs(out, rule.filter == null ? NONE : rule.hosts);   // otherwise they are in hostKeys
            writeLongs(out, rule.notHosts);
            writeText(out, rule.methods.isEmpty() ? null : String.join(",", rule.methods));
        }
        writeLongs(out, hostKeys);
        writeInts(out, hostRules);
        writeInts(out, tokens);
        writeInts(out, tokenStarts);
        writeInts(out, tokenRules);
        writeInts(out, anywhere);
        out.writeInt(MAGIC);
    }

    static String readCss(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("Not a rules file");
        return readText(in);
    }

    static Rules read(DataInputStream in) throws IOException {
        String css = readCss(in);
        String filters = readText(in);
        int[] ranks = readInts(in);
        int[] kinds = readInts(in);
        if (filters == null || kinds.length != ranks.length) throw new IOException("Damaged rules file");
        Rule[] rules = new Rule[ranks.length];
        for (int i = 0, from = 0; i < rules.length; i++) {
            int to = filters.indexOf('\n', from);
            if (to < 0) throw new IOException("Damaged rules file");
            Rule rule = rules[i] = new Rule();
            if (to > from) rule.filter = filters.substring(from, to);
            rule.rank = ranks[i];
            rule.types = kinds[i] & 0xFFFF;
            rule.flags = kinds[i] >> 16;
            from = to + 1;
        }
        for (int i : readInts(in)) {
            if (i < 0 || i >= rules.length) throw new IOException("Damaged rules file");
            Rule rule = rules[i];
            rule.replacement = readText(in);
            rule.hosts = readLongs(in);
            rule.notHosts = readLongs(in);
            String methods = readText(in);
            if (methods != null) rule.methods = List.of(methods.split(","));
        }
        Rules all = new Rules(rules, css, readLongs(in), readInts(in), readInts(in), readInts(in), readInts(in), readInts(in));
        if (in.readInt() != MAGIC || all.hostRules.length != all.hostKeys.length
                || all.tokenStarts.length != all.tokens.length + 1) throw new IOException("Damaged rules file");
        return all;
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text == null ? new byte[0] : text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(text == null ? -1 : bytes.length);
        out.write(bytes);
    }

    private static String readText(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0) return null;
        return new String(bytes(in, length, 1), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] bytes(DataInputStream in, int count, int size) throws IOException {
        if (count < 0 || count > 8_000_000 / size) throw new IOException("Damaged rules file");
        byte[] bytes = new byte[count * size];
        in.readFully(bytes);
        return bytes;
    }

    private static void writeLongs(DataOutputStream out, long[] values) throws IOException {
        out.writeInt(values.length);
        for (long value : values) out.writeLong(value);
    }

    private static long[] readLongs(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length == 0) return NONE;
        byte[] bytes = bytes(in, length, 8);
        long[] values = new long[length];
        ByteBuffer.wrap(bytes).asLongBuffer().get(values);
        return values;
    }

    private static void writeInts(DataOutputStream out, int[] values) throws IOException {
        out.writeInt(values.length);
        for (int value : values) out.writeInt(value);
    }

    private static int[] readInts(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] bytes = bytes(in, length, 4);
        int[] values = new int[length];
        ByteBuffer.wrap(bytes).asIntBuffer().get(values);
        return values;
    }
}
