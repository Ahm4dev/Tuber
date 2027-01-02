// Runs before the page's own scripts. The app puts these in front of it: ROLE ("lists", "shorts" or
// "watch"; each is a page of its own, so that none loses its place), CSS, BLOCKING (whether an ad
// blocker is on) and QUALITY (lines of Shorts, 0 for automatic).
if (window.top === window && !window.tuberOpen) {
  const native = window.tuberNative;
  const post = (message) => native?.postMessage(JSON.stringify(message));
  const later = (ms, work) => setTimeout(work, ms);

  // ---- Looks ----
  const marks = () => {
    const root = document.documentElement;
    if (ROLE === "watch") root?.classList.add("tuber-watch");
    return !!root;
  };
  if (!marks()) addEventListener("DOMContentLoaded", marks);
  try {
    const sheet = new CSSStyleSheet();
    sheet.replaceSync(CSS);
    document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet];
  } catch {   // before Chrome 99 the list of sheets cannot be set like this
    const add = () => {
      const style = document.createElement("style");
      style.textContent = CSS;
      document.documentElement.append(style);
    };
    if (document.documentElement) add(); else addEventListener("DOMContentLoaded", add);
  }

  // The look that was chosen on the site, which keeps it in this cookie; without one it follows the phone.
  const chosenLook = () => {
    const flags = parseInt(document.cookie.match(/\bPREF=(?:[^;]*&)?f6=([\da-f]+)/)?.[1] || "0", 16);
    return flags & 0x80000 ? "light" : flags & 0x400 ? "dark" : "";
  };

  // ---- No white flash in the dark ----
  // The site is white until it has fetched its dark style sheet. The page stays dark and empty for that long.
  const look = chosenLook();
  let holding = ROLE !== "shorts" && location.hostname === "m.youtube.com"
    && (look ? look === "dark" : matchMedia("(prefers-color-scheme: dark)").matches);
  if (holding) {
    const hold = (on) => document.documentElement?.classList.toggle("tuber-hold", on);
    let loaded = 0;
    addEventListener("load", () => { loaded = Date.now(); });
    const began = Date.now();
    const timer = setInterval(() => {
      const root = document.documentElement;
      if (!root) return;
      hold(true);
      const dark = getComputedStyle(root).backgroundColor.match(/\d+/g)?.slice(0, 3).every((part) => part < 80)
        && !/, 0\)$/.test(getComputedStyle(root).backgroundColor);
      if (!dark && !(loaded && Date.now() - loaded > 1500) && Date.now() - began < 8000) return;
      clearInterval(timer);
      holding = false;
      hold(false);
      tint();
    }, 30);
    if (document.documentElement) hold(true);
  }

  // ---- Playback goes on when the app is out of sight ----
  if (ROLE !== "lists") {
    const define = (name, value) =>
      Object.defineProperty(Document.prototype, name, { configurable: true, enumerable: true, get: () => value });
    define("hidden", false);
    define("visibilityState", "visible");
    const swallow = (event) => event.stopImmediatePropagation();
    for (const target of [window, document]) target.addEventListener("visibilitychange", swallow, true);
  }

  // ---- More of a list is fetched long before its end is reached ----
  // The site asks when the end is a tenth of a screen away; here it is eight screens, and two for pictures.
  // Comments are asked for three screens ahead, those of a sheet that scrolls by itself too.
  const Observer = window.IntersectionObserver;
  window.IntersectionObserver = class extends Observer {
    #callback; #options; #wide = new Map();
    constructor(callback, options) {
      super(callback, options);
      this.#callback = callback;
      this.#options = options;
    }
    observe(element) {
      const { rootMargin, root } = this.#options || {};
      const own = root instanceof Element && root.closest("ytm-engagement-panel") ? root : null;
      if (!own && (rootMargin !== "10%" || root)) return super.observe(element);
      const margin = element.localName !== "ytm-continuation-item-renderer" ? "200%"
        : element.closest("ytm-engagement-panel") ? "300%" : "800%";
      let wide = this.#wide.get(margin);
      if (!wide) {
        wide = new Observer((entries) => this.#callback.call(this, entries, this),
          { ...this.#options, root: own, rootMargin: `${margin} 10%`, scrollMargin: margin === "300%" ? "200% 0px" : "0px" });
        this.#wide.set(margin, wide);
      }
      wide.observe(element);
    }
    unobserve(element) {
      super.unobserve(element);
      for (const wide of this.#wide.values()) wide.unobserve(element);
    }
    disconnect() {
      super.disconnect();
      for (const wide of this.#wide.values()) wide.disconnect();
    }
    takeRecords() {
      return [...super.takeRecords(), ...[...this.#wide.values()].flatMap((wide) => wide.takeRecords())];
    }
  };

  // ---- Videos start at once ----
  // Where a blocker only takes the ads out of the answer, YouTube holds the video back for as long
  // as they would have lasted. Asked like this, it answers without ads and holds nothing back.
  // uBlock Origin's lists do the same on the desktop site (their "eafg" rule).
  if (BLOCKING) {
    const stringify = JSON.stringify;
    JSON.stringify = function (value, ...rest) {
      const request = value?.playerRequest;
      if (request?.videoId && !request.params) {
        value = { ...value, playerRequest: { ...request, params: "eAFgAQ" } };
      }
      return stringify.call(this, value, ...rest);
    };
  }

  // ---- Shorts are heard only while they can be seen, or go on after the app was left ----
  // Those made ready ahead of time stop as soon as there is a picture, and wait to be shown; the app keeps
  // the page silent meanwhile. It also says when Shorts go out of sight: behind a list, a video or another app,
  // the latter only with background playback off.
  let waiting = ROLE === "shorts" && location.hash === "#wait";
  let resume = false;   // what that has stopped goes on afterwards, but not what the user stopped
  let latest = null;
  let wanted = () => {};
  // While Shorts wait, the list of those to follow is kept from the site, which would only add to it what belongs
  // to a Short that is asked for instead of the first one.
  let letThrough = () => {};
  const woken = waiting ? new Promise((done) => { letThrough = done; }) : null;
  let several = !waiting;   // the site has a list by now
  const shortsPlayer = () => document.querySelector(".html5-video-player");
  const shortsVideo = () => (latest?.isConnected ? latest : shortsPlayer()?.querySelector("video"));
  // The site's own keys for going to another Short.
  const turnShort = (key, code) => document.body.dispatchEvent(new KeyboardEvent("keydown",
    { key, code: key, keyCode: code, which: code, bubbles: true, cancelable: true }));
  if (ROLE === "shorts") {
    let away = false;
    const hold = (event) => {
      if (event.target instanceof HTMLVideoElement) latest = event.target;
      if (waiting) {
        if (event.type !== "playing") return;   // not before there is a picture
        event.target.pause();
        post({ waiting: true });
      } else {
        resume = away;
        if (away) event.target.pause();   // such as one that was still loading
      }
    };
    for (const type of ["play", "playing"]) document.addEventListener(type, hold, true);
    if (waiting) history.replaceState(history.state, "", "/shorts");   // the site starts such a video twice otherwise
    window.tuberSeen = (seen, goOn) => {
      const video = shortsVideo();
      if (!seen) {
        if (waiting || away) return;
        const ran = !!video && !video.paused && !video.ended;
        away = true;
        window.tuberMedia("pause");
        resume = ran;
        return;
      }
      away = false;
      if (goOn && resume) video?.play().catch(() => {});
    };
    wanted = () => { waiting = away = resume = false; };   // another one was asked for
    window.tuberWake = () => {
      if (!waiting) return;
      waiting = away = false;
      several = true;
      letThrough();
      const video = shortsVideo();
      if (video?.muted) shortsPlayer()?.unMute?.();
      video?.play().catch(() => {});
      report();
    };
    // Called when Shorts are left: goes on to the next one and lets it wait there. That is new the
    // next time, and far less work than to load the page again.
    window.tuberNext = () => {
      if (waiting) return;
      const last = location.pathname;
      waiting = true;
      report();
      turnShort("ArrowDown", 40);
      later(2500, () => { if (waiting && location.pathname === last) post({ waiting: false }); });
    };
  }

  // ---- Quality ----
  // The site's player keeps the quality that was last chosen, as a number of lines, in the page's storage.
  const NAMES = { 2160: "hd2160", 1440: "hd1440", 1080: "hd1080", 720: "hd720", 480: "large", 360: "medium", 240: "small", 144: "tiny" };
  const KEY = "yt-player-quality";
  const entry = (lines) => {
    const now = Date.now();
    return JSON.stringify({ data: JSON.stringify({ quality: lines, previousQuality: lines }), creation: now, expiration: now + 3e10 });
  };
  // For the video that is there already.
  const setQuality = (it, choice) => {
    if (!choice) { it?.setPlaybackQualityRange?.("auto", "auto"); return; }
    const have = it?.getAvailableQualityLevels?.() || [];
    const lines = Object.keys(NAMES).map(Number).filter((n) => have.includes(NAMES[n]));
    if (!lines.length) return;
    const best = Math.max(...lines.filter((n) => n <= choice), Math.min(...lines));   // or the nearest below
    if (it.getPlaybackQuality?.() !== NAMES[best]) it.setPlaybackQualityRange?.(NAMES[best], NAMES[best]);
  };
  let tellQuality = () => {};
  if (ROLE === "shorts") {
    // The site has no choice of quality for them, but the same player: in this page it finds in the
    // storage what was chosen in the app for Shorts, and does not touch what ordinary videos have there.
    const read = Storage.prototype.getItem;
    const write = Storage.prototype.setItem;
    let choice = QUALITY;
    Storage.prototype.getItem = function (key) {
      if (key !== KEY) return read.call(this, key);
      return choice ? entry(choice) : null;
    };
    Storage.prototype.setItem = function (key, value) {
      if (key !== KEY) write.call(this, key, value);
    };
    // For one that was fetched before the choice was made.
    document.addEventListener("playing", () => { if (choice && !waiting) setQuality(shortsPlayer(), choice); }, true);
    window.tuberQuality = (lines) => { choice = lines; setQuality(shortsPlayer(), choice); };
  } else {
    // For ordinary videos the app and the menu in the player share that place, so that both always agree.
    window.tuberQuality = (lines) => {
      setQuality(player(), lines);
      localStorage.setItem(KEY, entry(lines));   // last, as the player only knows of what this video has
      tellQuality();
    };
    let told;
    tellQuality = () => {
      let now = 0;
      try { now = Number(JSON.parse(JSON.parse(localStorage.getItem(KEY)).data).quality) || 0; } catch { /* none yet */ }
      if (now === told) return;
      told = now;
      post({ quality: now });
    };
  }

  // ---- Sound ----
  // The site starts a video silently if it saw no tap for it, as after a swipe to the next Short.
  // So the sound comes back each time, unless it was the user who turned it off.
  if (ROLE !== "lists") {
    let touched = 0;
    let quiet = false;
    let tries = [];
    for (const type of ["touchstart", "click"]) {
      addEventListener(type, () => { touched = Date.now(); }, { capture: true, passive: true });
    }
    const sound = (event) => {
      const video = event.target;
      if (waiting || !(video instanceof HTMLVideoElement) || video.closest("ytm-video-preview")) return;
      const now = Date.now();
      if (event.type === "volumechange") {
        if (!video.muted) { quiet = false; return; }
        if (now - touched < 600 && !video.paused && video.currentTime > 1) { quiet = true; return; }
      }
      if (!video.muted || quiet) return;
      tries = tries.filter((time) => now - time < 2000);
      if (tries.length > 7) return;   // no endless quarrel with the site
      tries.push(now);
      video.closest(".html5-video-player")?.unMute?.();
    };
    for (const type of ["loadeddata", "play", "playing", "volumechange"]) document.addEventListener(type, sound, true);
  }

  // ---- No word of a lost connection while there is one ----
  // WebView may go on saying that the phone is offline, as after a while in the background or a change from
  // Wi-Fi to mobile data, and the site then puts up a message. What Android itself says to the app goes first.
  let connected = false;
  const onLine = Object.getOwnPropertyDescriptor(Navigator.prototype, "onLine")?.get;
  if (onLine) {
    Object.defineProperty(Navigator.prototype, "onLine",
      { configurable: true, enumerable: true, get() { return connected || onLine.call(this); } });
    addEventListener("offline", (event) => { if (connected) event.stopImmediatePropagation(); }, true);
  }
  window.tuberConnected = (now) => { connected = now; };

  // ---- Which page an address belongs to ----
  const kindOf = (href) => {
    const url = new URL(href, location.href);
    if (!/(^|\.)youtube\.com$/.test(url.hostname)) return null;
    return url.pathname === "/watch" ? "watch" : url.pathname.startsWith("/shorts") ? "shorts" : "lists";
  };

  // The site announces each move with this event, which also carries what it knows about the target.
  let passing = false;
  let steps = 0;   // counts what the user does about it: links, the bar, going back
  addEventListener("popstate", () => { steps++; });
  addEventListener("navigate", (event) => {
    const href = event.detail?.href;
    if (!passing) steps++;
    if (passing || !href) return;
    const kind = kindOf(href);
    if (!kind || kind === ROLE) return;
    event.stopImmediatePropagation();
    let endpoint = null;
    try { endpoint = JSON.parse(JSON.stringify(event.detail.endpoint ?? null)); } catch { /* do without */ }
    if (kind === "shorts") keepRow(idOf(new URL(href, location.href)));
    post({ go: new URL(href, location.href).href, endpoint });
  }, true);
  // Only after the site has begun to listen and drawn its first parts can it be told to go somewhere.
  let listening = false;
  const listen = EventTarget.prototype.addEventListener;
  EventTarget.prototype.addEventListener = function (type, ...rest) {
    if (type === "navigate" && (this ?? window) === window) {
      listening = true;
      EventTarget.prototype.addEventListener = listen;   // that was all there is to know
    }
    return listen.call(this ?? window, type, ...rest);
  };
  let begun = false;
  const able = () => {
    begun = begun || (listening || document.readyState === "complete") && (ROLE === "shorts"
      ? !location.pathname.startsWith("/shorts") || !!idOf(new URL(location.href)) && shortsVideo()?.readyState > 1   // until then it is still going to its first one
      : !!document.querySelector("ytm-pivot-bar-item-renderer, ytm-watch"));
    return begun;
  };

  const idOf = (url) => url.searchParams.get("v") || url.pathname.match(/^\/shorts\/([\w-]+)/)?.[1] || "";
  // Moments are written as 90, 90s or 1h2m3s.
  const secondsOf = (url) => {
    const [, h, m, s] = (url.searchParams.get("t") || "").match(/^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?$/) || [];
    return (h || 0) * 3600 + (m || 0) * 60 + Number(s || 0);
  };
  const listOf = (url) => url.searchParams.get("list") || "";
  const here = (url) => location.pathname === url.pathname && idOf(new URL(location.href)) === idOf(url);

  const DETAILS = "ytm-slim-video-metadata-section-renderer";
  const TITLE = "ytm-slim-video-information-renderer";   // with the line under it; opens the description
  const PROBLEM = ".player-error-overlay";   // says why there is no video

  // ---- From one Short of a search or a channel to the next one there ----
  // Shorts are a page of their own, which knows nothing of the list and would go on with others. So the
  // list leaves its Shorts here, in their order, and they go in front of those the site sends with the page.
  const ROW = "tuber-row";
  const ROWS = /^\/(results$|@[^/]+(\/|$)|(channel|c|user)\/)/;
  let tapped = null;
  if (ROLE === "lists") {
    addEventListener("click", (event) => { tapped = event.target?.closest?.('a[href*="/shorts/"]') ?? null; }, true);
  }
  function keepRow(id) {
    try {
      localStorage.removeItem(ROW);
      if (ROLE !== "lists" || !id) return;
      const row = { id, next: [], previous: [], time: Date.now() };
      const links = [...document.querySelectorAll('a[href*="/shorts/"]')].filter((link) => link.offsetHeight);   // not those hidden as ads
      const ids = links.map((link) => idOf(new URL(link.href)));
      const at = links.includes(tapped) && ids[links.indexOf(tapped)] === id ? links.indexOf(tapped) : ids.indexOf(id);
      if (at >= 0) {
        // Each has two links, one of them around its picture.
        row.picture = links.filter((link, i) => ids[i] === id).map((link) => link.querySelector("img")?.currentSrc).find(Boolean);
        if (ROWS.test(location.pathname)) {
          const seen = new Set([id, ""]);   // some are in several rows, too
          const fresh = (one) => !seen.has(one) && !!seen.add(one);
          row.next = ids.slice(at + 1).filter(fresh);
          row.previous = ids.slice(0, at).reverse().filter(fresh);   // the nearest first, as the site has it
        }
      }
      localStorage.setItem(ROW, JSON.stringify(row));
    } catch { /* then it goes on as the site likes */ }
  }
  let bringRow = () => {};
  if (ROLE === "shorts") {
    const short = (id) => ({
      command: {
        commandMetadata: { webCommandMetadata: { url: "/shorts/" + id, webPageType: "WEB_PAGE_TYPE_SHORTS", rootVe: 37414 } },
        reelWatchEndpoint: {
          videoId: id,
          thumbnail: { thumbnails: [{ url: `https://i.ytimg.com/vi/${id}/frame0.jpg`, width: 1080, height: 1920 }], isOriginalAspectRatio: true },
          overlay: { reelPlayerOverlayRenderer: {
            style: "REEL_PLAYER_OVERLAY_STYLE_SHORTS", reelPlayerNavigationModel: "REEL_PLAYER_NAVIGATION_MODEL_UNSPECIFIED" } },
        },
      },
    });
    const withRow = (sent, row) => {
      const known = new Set([row.id, ...row.next, ...row.previous]);
      const others = (sent.entries ?? []).filter((one) => !known.has(one.command?.reelWatchEndpoint?.videoId));
      sent.entries = [...row.next.map(short), ...others];
      sent.prevEntries = row.previous.map(short);
      return sent;
    };
    const findRow = (id, again) => {
      let row = null;
      try {
        const left = JSON.parse(localStorage.getItem(ROW));
        if (left?.id === id && Date.now() - left.time < 60000) {
          row = left;
        } else if (again) {
          // The site loads the page again if it is refused a video, maybe far down the list. Goes on from there.
          const last = JSON.parse(sessionStorage.getItem(ROW));
          const all = last ? [...last.previous].reverse().concat(last.id, last.next) : [];
          const at = all.indexOf(id);
          if (at >= 0) row = { id, next: all.slice(at + 1), previous: all.slice(0, at).reverse() };
        }
        if (row) sessionStorage.setItem(ROW, JSON.stringify(row)); else sessionStorage.removeItem(ROW);
      } catch { /* none */ }
      return row;
    };
    const filled = (row) => (row && (row.next.length || row.previous.length) ? row : null);

    // The page was loaded for it: the list is part of the page.
    const row = filled(findRow(idOf(new URL(location.href)),
      document.referrer.startsWith(location.origin) || performance.getEntriesByType("navigation")[0]?.type === "reload"));
    if (row) {
      let list;
      Object.defineProperty(window, "ytInitialReelWatchSequenceResponse", {
        configurable: true, enumerable: true,
        get: () => list,
        set(value) {
          list = value;
          try { list = JSON.stringify(withRow(JSON.parse(value), row)); } catch { /* not what it used to be: leave it */ }
        },
      });
    }

    // The page was there already: the site asks for the list next.
    let coming = null;
    bringRow = (id) => {
      const found = findRow(id, false);
      coming = filled(found);
      return found?.picture;
    };
    const fetch = window.fetch;
    window.fetch = function (...request) {
      const answer = fetch.apply(this, request);
      if (!/\/reel_watch_sequence\b/.test(request[0]?.url ?? request[0])) return answer;
      if (waiting && !several) return woken.then(() => answer);   // never, if another one is asked for
      const row = coming;
      if (!row) return answer;
      coming = null;
      return answer.then(async (response) => {
        try {
          const sent = withRow(await response.clone().json(), row);
          return new Response(JSON.stringify(sent), { status: response.status, headers: { "content-type": "application/json" } });
        } catch { return response; }
      });
    };
  }

  // Lies over the Short that was there before, until the one asked for can be seen.
  const veil = (id, picture) => {
    document.querySelector("#tuber-veil")?.remove();
    const it = document.createElement("div");
    it.id = "tuber-veil";
    it.style.cssText = "position:fixed;inset:0;z-index:2147483000;background:#000 center/cover no-repeat;pointer-events:none";
    if (/^https:/.test(picture || "")) it.style.backgroundImage = `url(${JSON.stringify(picture)})`;
    document.body.append(it);
    const began = Date.now();
    const timer = setInterval(() => {
      const video = shortsVideo();
      const there = idOf(new URL(location.href)) === id && video && !video.paused && video.readyState > 2 && video.currentTime > 0;
      if (it.isConnected && !there && Date.now() - began < 5000) return;
      clearInterval(timer);
      it.remove();
    }, 30);
  };

  // Opens an address within this page, without loading the page again if that is possible.
  let turn = 0;
  window.tuberGo = (href, endpoint) => {
    const url = new URL(href, location.href);
    const mine = ++turn;
    const path = url.pathname + url.search;
    // The same video in another playlist is a page of its own.
    const again = ROLE === "watch" && here(url);
    if (ROLE === "shorts") {
      const last = shortsVideo();
      if (last && !last.paused) last.pause();
      wanted();
      if (!document.querySelector("#tuber-veil")) veil(idOf(url), bringRow(idOf(url)));
      if (here(url)) { last?.play().catch(() => {}); return; }
      if (several && location.pathname.startsWith("/shorts")) {
        // Only on another page does the site let go of the list it has.
        const light = { commandMetadata: { webCommandMetadata: { url: "/feed/you", webPageType: "WEB_PAGE_TYPE_BROWSE", rootVe: 6827 } },
          browseEndpoint: { browseId: "FElibrary" } };
        passing = true;
        try { window.dispatchEvent(new CustomEvent("navigate", { detail: { href: "/feed/you", params: {}, endpoint: light } })); } finally { passing = false; }
        const began = Date.now();
        const timer = setInterval(() => {
          const gone = !document.body.classList.contains("shorts-carousel");
          if (mine !== turn) { clearInterval(timer); return; }
          if (!gone && Date.now() - began < 1500) return;
          clearInterval(timer);
          several = false;
          window.tuberGo(href, endpoint);
        }, 20);
        return;
      }
      several = true;
    }
    if (again && (!listOf(url) || listOf(url) === listOf(new URL(location.href)))) {
      const start = secondsOf(url);
      if (start && !endpoint) window.tuberMedia("seek", start);
      window.tuberMedia("play");   // the app stopped it before it asked
      ready(url, mine);
      return;
    }
    if (!able()) {   // still loading
      const began = Date.now();
      const timer = setInterval(() => {
        if (mine !== turn) clearInterval(timer);
        else if (able()) { clearInterval(timer); window.tuberGo(href, endpoint); }
        else if (Date.now() - began > (ROLE === "shorts" ? 1500 : 8000)) { clearInterval(timer); location.assign(url.href); }
      }, 40);
      return;
    }
    if (!again) {   // the comments of the last video
      for (const sheet of openSheets()) if (!sheet.querySelector(".engagement-panel-playlist")) sheet.querySelector(CLOSE)?.click();
    }
    const before = again ? [] : [document.querySelector(DETAILS), document.querySelector(PROBLEM)];
    if (!endpoint && ROLE === "watch") {
      endpoint = {
        commandMetadata: { webCommandMetadata: { url: path, webPageType: "WEB_PAGE_TYPE_WATCH", rootVe: 3832 } },
        watchEndpoint: { videoId: idOf(url) },
      };
      const list = listOf(url);
      const start = secondsOf(url);
      if (list) endpoint.watchEndpoint.playlistId = list;
      if (start) endpoint.watchEndpoint.startTimeSeconds = start;
    }
    if (!endpoint && ROLE === "shorts") {
      endpoint = {
        commandMetadata: { webCommandMetadata: { url: path, webPageType: "WEB_PAGE_TYPE_SHORTS", rootVe: 37414 } },
        reelWatchEndpoint: { videoId: idOf(url), overlay: { reelPlayerOverlayRenderer: {
          style: "REEL_PLAYER_OVERLAY_STYLE_SHORTS", reelPlayerNavigationModel: "REEL_PLAYER_NAVIGATION_MODEL_UNSPECIFIED" } } },
      };
    }
    if (ROLE === "shorts" && endpoint.reelWatchEndpoint && !endpoint.reelWatchEndpoint.sequenceParams) {
      // Without these the site would not ask for any that follow. They need not say more than which one it is.
      const id = idOf(url);
      endpoint.reelWatchEndpoint.sequenceProvider = "REEL_WATCH_SEQUENCE_PROVIDER_RPC";
      endpoint.reelWatchEndpoint.sequenceParams = btoa(String.fromCharCode(10, id.length) + id);
    }
    const move = () => {
      passing = true;
      try {
        if (endpoint) {
          window.dispatchEvent(new CustomEvent("navigate", { detail: { href: path, params: {}, endpoint } }));
        } else {
          const link = document.createElement("a");
          link.href = path;
          document.querySelector("ytm-app").append(link);
          link.click();
          link.remove();
        }
      } finally { passing = false; }
    };
    move();
    const step = steps;
    const missing = () => mine === turn && step === steps && !here(url);   // not if the user went elsewhere since
    for (const ms of [700, 1700]) later(ms, () => { if (missing()) move(); });
    // If the site did not react, or could not fetch the page, load it in the ordinary way.
    later(4000, () => { if (missing()) location.assign(url.href); });
    if (ROLE === "watch") {
      later(7000, () => {
        if (mine === turn && here(url) && !document.querySelector("ytm-watch")) location.assign(url.href);
      });
      ready(url, mine, before);
    }
  };

  // Tells the app when the new page and then its video can be seen, so that it takes its placeholder away.
  function ready(url, mine, [oldDetails, oldProblem] = []) {
    let page = false;
    const timer = setInterval(() => {
      if (mine !== turn) { clearInterval(timer); return; }
      const details = document.querySelector(DETAILS);
      const problem = document.querySelector(PROBLEM);
      if (!details) oldDetails = null;   // those of the last video are gone
      if (!problem) oldProblem = null;
      if (!here(url)) return;
      if (problem && problem !== oldProblem && problem.offsetHeight) {
        clearInterval(timer);
        post({ page: idOf(url), ready: idOf(url) });
        return;
      }
      if (!details || details === oldDetails) return;
      if (!page) { page = true; showTitle(); post({ page: idOf(url) }); }
      const video = document.querySelector("#movie_player video");
      if (!video || video.readyState < 2) return;
      clearInterval(timer);
      post({ ready: idOf(url) });
    }, 40);
    later(12000, () => clearInterval(timer));
  }

  // ---- Going back to a list returns to where it was left ----
  if (ROLE === "lists") {
    const places = new Map();
    const key = () => window.navigation?.currentEntry?.key || location.href;
    let at = key();
    let leaving = false;
    let search = 0;
    // Not with every step of the finger: to ask where the page is makes the browser work out its layout on the spot.
    let asking = 0;
    addEventListener("scroll", () => {
      if (!asking) asking = later(150, () => {
        asking = 0;
        if (key() !== at) { at = key(); leaving = false; }
        if (!leaving && !search) places.set(at, scrollY);
      });
    }, { passive: true });
    listen.call(window, "navigate", () => { places.set(key(), scrollY); at = key(); leaving = true; });
    const stop = () => {
      if (!search) return;
      clearInterval(search);
      search = 0;
      later(300, () => { if (!search) document.documentElement.classList.remove("tuber-still"); });
    };
    addEventListener("touchstart", stop, { passive: true });
    addEventListener("popstate", () => {
      stop();
      const goal = places.get(key());
      if (!goal) return;
      at = key();
      leaving = false;
      const began = Date.now();
      document.documentElement.classList.add("tuber-still");   // exact heights, or the place would be off
      let held = 0;
      search = setInterval(() => {
        // The site draws the list anew; follow it down until the place exists, then stay there a moment.
        if (Math.abs(scrollY - goal) > 2) { window.scrollTo(0, goal); held = 0; } else held++;
        if (held > 12 || Date.now() - began > 6000) stop();
      }, 50);
    });
  }

  // ---- The time bar of Shorts, which can also be dragged ----
  if (ROLE === "shorts") {
    const EDGE = 44;   // how far from the lower edge a finger may take hold of it
    const bar = document.createElement("div");
    const line = document.createElement("i");
    const clock = document.createElement("b");
    bar.id = "tuber-time";
    bar.append(line, clock);
    let shown = -1;
    let touch = null;
    const length = () => {
      const all = shortsVideo()?.duration;
      return all > 0 && Number.isFinite(all) ? all : 0;
    };
    const show = (part) => {
      if (Math.abs(part - shown) < .0004) return;
      // Glides from one report of the time to the next, but jumps to where the finger or a new video is.
      line.style.transition = !touch?.on && part > shown && part - shown < .2 ? "transform .26s linear" : "none";
      line.style.transform = `scaleX(${part})`;
      shown = part;
    };
    const time = (seconds) => `${Math.floor(seconds / 60)}:${String(Math.floor(seconds % 60)).padStart(2, "0")}`;

    // A finger that moves sideways along the lower edge drags it. A tap there and moving up or down are the site's.
    const drag = (event) => {
      if (!touch) return;
      const { clientX, clientY } = event.touches[0];
      if (!touch.on) {
        const [across, along] = [Math.abs(clientX - touch.x), Math.abs(clientY - touch.y)];
        if (event.touches.length > 1 || along > 8 && along >= across || !event.cancelable) { touch = null; return; }
        if (across < 8) return;
        // The site hears that this touch is over, as it does when the browser takes one for scrolling.
        event.target.dispatchEvent(new TouchEvent("touchcancel",
          { bubbles: true, changedTouches: [event.changedTouches[0]] }));
        touch.on = true;
        bar.classList.add("held");
      }
      event.preventDefault();
      event.stopImmediatePropagation();
      show(Math.min(1, Math.max(0, clientX / innerWidth)));
      clock.textContent = `${time(shown * length())} / ${time(length())}`;
    };
    addEventListener("touchstart", (event) => {
      const { clientX, clientY } = event.touches[0];
      const hit = event.touches.length === 1 && clientY > innerHeight - EDGE && length();
      touch = hit ? { x: clientX, y: clientY } : null;
    }, { capture: true, passive: true });
    const drop = (event) => {
      if (!event.isTrusted) return;   // the one from above
      if (touch?.on) {
        event.stopImmediatePropagation();
        bar.classList.remove("held");
        if (event.type === "touchend" && length()) shortsVideo().currentTime = shown * length();
      }
      touch = null;
    };
    addEventListener("touchend", drop, true);
    addEventListener("touchcancel", drop, true);

    // It is part of the layer that has the name and the buttons: nothing of the video covers it there, while
    // the comments and the menus open above it. The site makes that layer anew at times.
    const place = () => {
      const layer = document.querySelector(".touch-controls") || document.querySelector("#player-container-id");
      if (!layer || bar.parentNode === layer) return;
      layer.append(bar);
      (layer.closest("shorts-video") || layer).addEventListener("touchmove", drag, { capture: true, passive: false });
    };
    const update = () => {
      place();
      if (!touch?.on) show(length() ? shortsVideo().currentTime / length() : 0);
    };
    for (const type of ["timeupdate", "loadedmetadata", "durationchange", "emptied", "seeked", "playing"]) {
      document.addEventListener(type, (event) => { if (event.target === shortsVideo()) update(); }, true);
    }
    addEventListener("DOMContentLoaded", () => {
      new MutationObserver(place).observe(document.body, { childList: true, subtree: true });
    });
  }

  // ---- The name and the buttons of a Short stay where they are when it is touched ----
  // The site makes room under them for a bigger time bar of its own while a Short is paused. The style sheet
  // takes that away; should the site lift them in another way as well, this puts them back.
  if (ROLE === "shorts") {
    const parts = new Map();   // each with its height above the lower edge of the picture and how far it is moved
    const height = (part) => (part.closest("shorts-video") || document.documentElement).getBoundingClientRect().bottom
      - part.getBoundingClientRect().bottom;
    const move = (part, way) => {
      const it = parts.get(part);
      if (Math.abs(way - it.way) < .5) return;
      part.style.translate = way ? `0 ${way}px` : "";
      it.way = way;
    };
    const release = () => {
      for (const part of parts.keys()) move(part, 0);
      parts.clear();
    };
    const playing = () => shortsVideo()?.paused === false;
    const small = () => document.documentElement.classList.contains("tuber-sheet");   // for the comments, see below
    let until = 0;
    let running = false;
    const keep = () => {
      running = performance.now() < until;
      if (small() || !running && playing()) { running = false; release(); return; }   // however the site has it then is right
      for (const [part, it] of parts) {
        const risen = part.isConnected ? height(part) + it.way - it.height : 0;
        move(part, risen > 1 && risen < 200 ? risen : 0);
      }
      if (running) requestAnimationFrame(keep);
    };
    const watch = () => {
      until = performance.now() + 700;   // longer than any of the site's own movements
      if (!running && parts.size) { running = true; requestAnimationFrame(keep); }
    };
    addEventListener("touchstart", () => {
      if (small()) return;
      if (!running && playing()) {
        release();
        for (const part of document.querySelectorAll("yt-reel-metapanel-view-model, reel-action-bar-view-model")) {
          parts.set(part, { height: height(part), way: 0 });
        }
      }
      watch();
    }, { capture: true, passive: true });
    for (const type of ["touchend", "pause", "play"]) document.addEventListener(type, watch, true);
  }

  // ---- "Save" beside a Short. The site has it only inside its menu, so this opens that and picks it. ----
  if (ROLE === "shorts") {
    const DOTS = 'path[d^="M12 4a2 2 0 100 4"]';
    const BOOKMARK = 'path[d^="M19 2H5a2 2 0 00-2 2v16"]';
    const seen = (element) => {
      const box = element.getBoundingClientRect();
      return box.width > 0 && box.top >= 0 && box.bottom <= innerHeight;
    };
    const save = async () => {
      const menu = [...document.querySelectorAll(DOTS)].map((dots) => dots.closest("button")).find((b) => b && seen(b));
      if (!menu) return;
      const root = document.documentElement;
      root.classList.add("tuber-saving");
      menu.click();
      for (let i = 0; i < 40; i++) {
        await new Promise((done) => setTimeout(done, 40));
        const row = document.querySelector(`bottom-sheet-container ${BOOKMARK}`)
          ?.closest("yt-list-item-view-model, ytm-menu-item");
        if (row) { (row.querySelector("button, a") || row).click(); break; }
      }
      setTimeout(() => root.classList.remove("tuber-saving"), 150);   // without such a row the menu stays, to choose from
    };
    const add = () => {
      for (const bar of document.querySelectorAll("reel-action-bar-view-model")) {
        if (bar.querySelector(":scope > .tuber-save")) continue;
        const button = document.createElement("div");
        const label = document.createElement("span");
        const icon = document.createElementNS("http://www.w3.org/2000/svg", "svg");
        const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
        button.className = "tuber-save";
        button.setAttribute("role", "button");
        label.textContent = document.documentElement.lang.startsWith("ar") ? "حفظ" : "Save";
        icon.setAttribute("viewBox", "0 0 24 24");
        path.setAttribute("d", "M18 3H6a2 2 0 0 0-2 2v15.2c0 .9 1 1.4 1.700.9L12 16.600l6.300 4.500c.7.500 1.700 0 1.700-.900V5a2 2 0 0 0-2-2Zm0 15.400-5.400-3.900a1 1 0 0 0-1.200 0L6 18.400V5h12Z");
        icon.append(path);
        button.append(icon, label);
        button.addEventListener("click", (event) => { event.stopPropagation(); save(); });
        bar.append(button);
      }
    };
    for (const type of ["playing", "timeupdate"]) document.addEventListener(type, add, true);
  }

  // ---- The site's sheets: comments, the description, a playlist and others ----
  // They are in the page from the start, hidden, and lie above it when they are opened.
  const CLOSE = ".close-button button, .ytWebScrimHiddenButton, .bottom-sheet-overlay button, button.hidden-button";
  const visible = (part) => {
    const style = getComputedStyle(part);
    return style.visibility !== "hidden" && style.display !== "none" && part.offsetHeight > 0;
  };
  const openSheets = () => [...document.querySelectorAll("ytm-engagement-panel")].filter(visible);
  const frameOf = (sheet) => sheet.querySelector(".engagement-panel-container");   // the part of one that moves
  // How far the site has it open, or is about to: from 0 to 1.
  const openness = (sheet) => {
    const frame = frameOf(sheet);
    const [, way, unit] = /translate(?:Y\(|3d\([^,]+,\s*)(-?[\d.]+)(px|%)/.exec(frame?.style.transform || "") || [];
    return way ? 1 - Math.min(1, Math.max(0, way / (unit === "%" ? 100 : frame.offsetHeight || 1))) : 1;
  };
  // A slow phone takes far longer for that than the site has planned.
  const moves = (sheet) => (frameOf(sheet)?.getAnimations?.() || []).length > 0;
  let sheetChanged = () => {};
  let hold = () => {};
  const known = new WeakSet();
  const sheetWatch = new MutationObserver(() => watchSheets());
  const watchSheets = () => {
    if (!known.has(document.body)) {
      known.add(document.body);
      sheetWatch.observe(document.body, { subtree: true, attributeFilter: ["engagement-panel-open", "inert"] });
    }
    for (const sheet of document.querySelectorAll("ytm-engagement-panel")) {
      if (!known.has(sheet)) hold(sheet);
      for (const part of [sheet, frameOf(sheet)]) {
        if (!part || known.has(part)) continue;
        known.add(part);
        sheetWatch.observe(part, { attributes: true });
      }
    }
    for (const sheet of document.querySelectorAll("ytm-engagement-panel[tuber-gone]")) if (!visible(sheet)) sheet.removeAttribute("tuber-gone");
    sheetChanged();
  };

  // ---- A sheet goes down with the finger, wherever that is ----
  // The site has it so on the heading alone. Here the list scrolls first; once it is at its top, the sheet comes along.
  if (ROLE !== "lists") {
    let drag = null;
    // Whether something under the finger has yet to scroll. A conversation may begin at its lower end.
    const scrolls = (part, sheet) => {
      for (; part && part !== sheet; part = part.parentElement) {
        const { overflowY, flexDirection, position } = getComputedStyle(part);
        if (position === "fixed") return false;   // the field for a comment
        const left = part.scrollHeight - part.clientHeight;
        if (left < 2 || !/auto|scroll/.test(overflowY)) continue;
        if (flexDirection === "column-reverse" ? left + part.scrollTop > 1 : part.scrollTop > 0) return true;
      }
      return false;
    };
    const above = (part, sheet) => part && part !== sheet ? Math.max(0, part.scrollTop) + above(part.parentElement, sheet) : 0;
    const put = (frame, way, ms) => {
      frame.style.transition = ms ? `transform ${ms}ms cubic-bezier(.2, 0, 0, 1)` : "none";
      frame.style.transform = `translateY(${way}px)`;
    };
    const away = (sheet, frame) => {
      const close = sheet.querySelector(CLOSE);
      put(frame, frame.offsetHeight, 200);
      later(200, () => {
        if (!visible(sheet)) return;   // closed in another way meanwhile
        // Whatever the site does to put it away is not to be seen any more. It has to find the sheet where it had left
        // it, as it waits for the end of a movement that would else not take place.
        sheet.setAttribute("tuber-gone", "");
        put(frame, 0, 0);
        frame.offsetHeight;   // so that this counts as its place
        frame.style.transition = "";
        close.click();
        later(1500, () => {
          if (!sheet.hasAttribute("tuber-gone")) return;
          sheet.removeAttribute("tuber-gone");
          if (visible(sheet)) put(frame, 0, 200);   // it is still open, or again
        });
      });
    };
    const begin = (event) => {
      const sheet = event.currentTarget;
      const frame = frameOf(sheet);
      const touch = event.touches[0];
      const free = event.touches.length === 1 && frame && sheet.querySelector(CLOSE) && !sheet.hasAttribute("tuber-gone")
        && frame.contains(event.target) && !event.target.closest("input[type=range]") && openness(sheet) > .95;
      drag = free ? { sheet, frame, target: event.target, x: touch.clientX, y: touch.clientY, last: touch.clientY, on: false, way: 0,
        had: above(event.target, sheet), track: [[event.timeStamp, touch.clientY]] } : null;
    };
    const go = (event) => {
      event.stopPropagation();   // or the site would move it as well
      if (!drag) return;
      const touch = event.touches[0];
      const down = touch.clientY - drag.last;
      drag.last = touch.clientY;
      drag.track.push([event.timeStamp, touch.clientY]);
      while (drag.track.length > 2 && event.timeStamp - drag.track[0][0] > 100) drag.track.shift();
      if (!drag.on) {
        if (event.touches.length > 1) { drag = null; return; }
        if (down <= 0 || Math.abs(touch.clientX - drag.x) > Math.abs(touch.clientY - drag.y) || scrolls(drag.target, drag.sheet)) return;
        drag.on = true;
        drag.y = touch.clientY - down;
      }
      if (event.cancelable) event.preventDefault();
      drag.way = Math.max(0, touch.clientY - drag.y);
      // While the browser scrolls it tells of the finger only now and then.
      put(drag.frame, drag.way, event.cancelable ? 0 : 160);
    };
    const end = (event) => {
      const last = drag;
      drag = null;
      if (!last) return;
      // Where the finger has left, as the last of its way may not have been told.
      const { clientX, clientY } = event.changedTouches[0];
      if (last.on) last.way = Math.max(0, clientY - last.y);
      else {   // nor that the list has come to its top on the way
        last.way = clientY - last.y - last.had;
        if (last.way < 24 || Math.abs(clientX - last.x) > clientY - last.y || scrolls(last.target, last.sheet)) return;
      }
      event.stopPropagation();
      const [time, y] = last.track[0];
      const speed = (clientY - y) / Math.max(16, event.timeStamp - time);
      // Short but quick is enough as well, unless that was to get back to the top of the list.
      const far = last.way > Math.min(120, last.frame.offsetHeight / 4) || speed > .4 && last.way > 24 && !last.had;
      if (event.type === "touchend" && far && speed > -.2) away(last.sheet, last.frame);
      else put(last.frame, 0, 200);
    };
    hold = (sheet) => {
      sheet.addEventListener("touchstart", begin, { capture: true, passive: true });
      sheet.addEventListener("touchmove", go, { capture: true, passive: false });
      sheet.addEventListener("touchend", end, true);
      sheet.addEventListener("touchcancel", end, true);
    };
  }

  // ---- Comments, the description and all else that opens under a video ----
  // As in YouTube's own app, it fills all of the room under the picture, on the ground of the page, with a heading that
  // stays and a list that scrolls by itself. The style sheet does that; it has to be told how high the picture is.
  let showTitle = () => {};
  if (ROLE === "watch") {
    let player = null;
    const fit = () => {
      const height = player?.offsetHeight;
      if (!height || document.fullscreenElement) return;
      for (const { style } of document.querySelectorAll("ytm-engagement-panel")) {
        if (style.getPropertyValue("--tuber-player") !== `${height}px`) style.setProperty("--tuber-player", `${height}px`);
      }
    };
    const sizes = new ResizeObserver(fit);
    sheetChanged = () => {
      const now = document.querySelector("#player-container-id");
      if (now !== player) {
        sizes.disconnect();
        player = now;
        if (player) sizes.observe(player);
      }
      fit();
      const open = openSheets();
      for (const sheet of document.querySelectorAll("ytm-engagement-panel[tuber-here]")) if (!open.includes(sheet)) sheet.removeAttribute("tuber-here");
      for (const sheet of open) {
        if (sheet.hasAttribute("tuber-here")) continue;
        sheet.setAttribute("tuber-here", "");
        sheet.style.setProperty("--tuber-page", getComputedStyle(document.documentElement).backgroundColor);
      }
    };

    // The site cuts the title off after one line, on right-to-left pages even at its beginning. Here it has two.
    let titled = null;
    const unmark = () => {
      for (const part of document.querySelectorAll("[tuber-title]")) part.removeAttribute("tuber-title");
    };
    // Letters and digits only: the site has pictures in place of emoji, and spaces of its own.
    const plain = (text) => (text || "").normalize("NFKC").replace(/[^\p{L}\p{N}]+/gu, "");
    // Whether the site has left it no room for a second line.
    const crowded = (title) => {
      const area = title.getBoundingClientRect();
      const around = title.closest(TITLE) || title.parentElement;
      return around.getBoundingClientRect().bottom < area.bottom - 1 || [...around.querySelectorAll("*")].some((part) => {
        if (part.contains(title) || title.contains(part)) return false;
        if (!part.textContent.trim() || !visible(part)) return false;   // such as the layer that shows a touch
        const { left, top, right, bottom, height } = part.getBoundingClientRect();
        return height && top < area.bottom - 4 && bottom > area.top + 4 && left < area.right - 4 && right > area.left + 4;
      });
    };
    showTitle = () => {
      const details = document.querySelector(DETAILS);
      const texts = [document.title.replace(/ - YouTube$/, "").replace(/^\(\d+\+?\) /, ""), metadata?.title].map(plain).filter(Boolean);
      const says = (part) => texts.includes(plain(part.textContent));
      if (!titled?.isConnected || !says(titled)) {
        unmark();
        const parts = [...details?.querySelectorAll("h1, h2, h3, div, span") || []];
        titled = parts.find((part) => says(part) && visible(part))
          || parts.find((part) => /^H/.test(part.tagName) && part.closest(TITLE) && visible(part)) || null;
        titled?.setAttribute("tuber-title", "all");
        for (const part of titled?.querySelectorAll("*") || []) if (says(part)) part.setAttribute("tuber-title", "");
        if (titled && crowded(titled)) unmark();
      }
    };
  }

  // ---- The comments of a Short come up, and the Short with them: it goes on, smaller, in the room above ----
  if (ROLE === "shorts") {
    const GAP = 8;
    let sheet = null;
    let stage = null;
    let shown = 0;   // how far they are up
    let check = 0;
    let tidy = 0;
    const move = (part, ms, ease = "cubic-bezier(.2, 0, 0, 1)") => {
      shown = part;
      document.documentElement.classList.toggle("tuber-sheet", part > .02);
      if (!stage) return;
      const top = parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--tuber-top")) || 0;
      const room = innerHeight - (sheet?.offsetHeight || 0) - top - 2 * GAP;
      const size = 1 - (1 - Math.max(.15, room / innerHeight)) * part;
      const { style } = stage;
      style.transformOrigin = "50% 0";
      style.transition = ms ? `transform ${ms}ms ${ease}` : "none";
      style.transform = `translateY(${(top + GAP) * part}px) scale(${size})`;
      clearTimeout(tidy);
      if (!part) tidy = later(ms + 50, () => { if (!shown) style.transform = style.transition = style.transformOrigin = ""; });
    };
    // It goes the same way as the sheet, for as long and with the same speed; under a finger, step by step.
    const follow = () => {
      const gone = sheet.hasAttribute("tuber-gone");
      const part = gone ? 0 : openness(sheet);
      if (part !== shown) {
        const frame = frameOf(sheet) && getComputedStyle(frameOf(sheet));
        const ms = (parseFloat(frame?.transitionDuration) || 0) * 1000;
        const jump = Math.abs(part - shown) > .5;
        move(part, ms || (jump ? 300 : 0), ms ? frame.transitionTimingFunction.split(/,(?![^(]*\))/)[0] : undefined);
      }
      let turns = 0;
      const compare = () => {   // should the site move it in another way, go by where it is
        if (!sheet || gone || turns++ > 20) return;
        if (!moves(sheet)) {
          const top = (frameOf(sheet) || sheet).getBoundingClientRect().top;
          const real = Math.min(1, Math.max(0, (innerHeight - top) / (sheet.offsetHeight || 1)));
          if (Math.abs(real - shown) < .04) return;
          move(real, 150);
        }
        check = later(250, compare);
      };
      clearTimeout(check);
      check = later(600, compare);
    };
    sheetChanged = () => {
      const open = openSheets()[0] || null;
      if (open !== sheet) {
        sheet?.removeAttribute("tuber-here");
        if (sheet && !open && shown) move(0, 200);
        sheet = open;
        if (sheet) {
          sheet.setAttribute("tuber-here", "");
          stage = [document.querySelector("#player-container-id"), shortsVideo()?.closest(".video-playback"), shortsPlayer()]
            .find((part) => part && !part.contains(sheet)) || null;
        }
      }
      if (sheet) follow();
    };
    addEventListener("resize", () => { if (sheet) move(shown, 0); });
  }

  // The style sheet puts the field for a comment at the lower end. Should that not work out as the site has it,
  // it goes back to where it was.
  const checkField = () => {
    for (const sheet of document.querySelectorAll("ytm-engagement-panel[tuber-here]:not([tuber-high], [tuber-gone])")) {
      const field = sheet.querySelector("ytm-comment-simplebox-renderer");
      if (!field?.offsetHeight || openness(sheet) < 1 || moves(sheet)) continue;
      const end = (frameOf(sheet) || sheet).getBoundingClientRect().bottom;
      if (Math.abs(field.getBoundingClientRect().bottom - end) > 6) sheet.setAttribute("tuber-high", "");
    }
  };

  // ---- GIFs in comments ----
  // The site for phones says "GIFs are not supported on this device" in their place. Where the picture is comes along
  // with the comments, or else with the same comments as the site for computers gets them.
  let showGifs = () => {};
  if (ROLE !== "lists") {
    const HOLDER = "commentImageAttachmentViewModel";
    const COMMENT = "ytm-comment-renderer, ytm-comment-view-model, ytm-comment-thread-renderer";
    const PICTURE = /^https:\/\/([\w-]+\.)*(ytimg|ggpht|googleusercontent)\.com\//;
    const excuses = new Set(["GIFs are not supported on this device"]);   // it is in the language of the site
    const gifs = new Map();   // by the comment, or else by the address
    const asked = new Set();
    const plain = (text) => String(text || "").normalize("NFKC").replace(/[^\p{L}\p{N}]+/gu, "").toLowerCase();
    const textOf = (it) => typeof it === "string" ? it : it?.content?.content || it?.content || it?.simpleText
      || it?.runs?.map((run) => run.text || "").join("") || "";

    // Answers whether a picture is still missing.
    const learn = (answer) => {
      const said = new Map();
      const found = [];
      const walk = (it, id) => {
        if (!it || typeof it !== "object") return;
        const props = it.properties || it;
        if (typeof props.commentId === "string") {
          id = props.commentId;
          const by = textOf(it.author?.displayName || it.authorText);
          if (by) said.set(id, { by: plain(by), text: plain(textOf(props.content || it.contentText)) });
        }
        if (it[HOLDER]) found.push([it[HOLDER], id]);
        for (const key in it) walk(it[key], id);
      };
      walk(answer, "");
      let missing = false;
      for (const [it, near] of found) {
        const excuse = textOf(it.unsupportedText).trim();
        if (excuse) excuses.add(excuse);
        const url = it.image?.sources?.find((source) => PICTURE.test(source?.url))?.url;
        if (!url) { missing = true; continue; }
        const id = near || /\/c_exp\/([^/?]+)\//.exec(url)?.[1] || url;
        gifs.set(id, { url, width: it.width || 0, height: it.height || 0, ...said.get(id) });
        if (gifs.size > 300) gifs.delete(gifs.keys().next().value);
      }
      return missing;
    };
    const parse = (text) => { try { return JSON.parse(text); } catch { return null; } };
    const hear = (text, sent) => {
      if (!text.includes(HOLDER)) return;
      const missing = learn(parse(text));
      showGifs();
      const { continuation, context } = missing && typeof sent === "string" && parse(sent) || {};
      if (!continuation || asked.has(continuation)) return;
      asked.add(continuation);
      const { hl, gl } = context?.client || {};
      siteFetch.call(window, "/youtubei/v1/next?prettyPrint=false", {
        method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ continuation, context: { client: { clientName: "WEB", clientVersion: "2.20261217.11.00", hl, gl } } }),
      }).then((answer) => answer.text()).then((more) => { learn(parse(more)); showGifs(); }).catch(() => {});
    };
    const mine = (address) => /\/youtubei\/v1\/(next|browse|get_panel|reel\/)/.test(address);
    const siteFetch = window.fetch;
    window.fetch = function (input, init) {
      const answer = siteFetch.apply(this, arguments);
      const address = String(input?.url || input);
      if (mine(address)) {
        // Read before the site does, as it can be read only once.
        const sent = init?.body ?? (input instanceof Request && !input.bodyUsed ? input.clone().text() : "");
        answer.then((it) => it.clone().text()).then(async (text) => hear(text, await sent)).catch(() => {});
      }
      return answer;
    };
    const { open, send } = XMLHttpRequest.prototype;
    XMLHttpRequest.prototype.open = function (method, address) {
      this.tuberMine = mine(String(address));
      return open.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function (body) {
      if (this.tuberMine) this.addEventListener("load", () => {
        if (!this.responseType || this.responseType === "text") hear(this.responseText, body);
        else if (this.responseType === "json") hear(JSON.stringify(this.response) || "", body);
      }, { once: true });
      return send.apply(this, arguments);
    };

    const gifOf = (part) => {
      const comment = part.closest(COMMENT);
      if (!comment) return null;
      const id = /[?&]lc=([\w.-]+)/.exec(comment.querySelector('a[href*="lc="]')?.getAttribute("href") || "")?.[1];
      if (gifs.has(id)) return gifs.get(id);
      const all = plain(comment.textContent);
      const taken = new Set([...document.querySelectorAll(".tuber-gif")].filter((one) => !part.contains(one)).map((one) => one.src));
      return [...gifs.values()].filter((gif) => gif.by && all.includes(gif.by) && all.includes((gif.text || "").slice(0, 40)))
        .sort((a, b) => taken.has(a.url) - taken.has(b.url) || (b.text || "").length - (a.text || "").length)[0] || null;
    };
    showGifs = () => {
      const now = new Set();
      for (const excuse of excuses) {
        if (excuse.includes('"')) continue;
        const all = document.evaluate(`//ytm-engagement-panel//text()[normalize-space(.)="${excuse}"]`, document, null,
          XPathResult.ORDERED_NODE_SNAPSHOT_TYPE, null);
        for (let i = 0; i < all.snapshotLength; i++) now.add(all.snapshotItem(i).parentElement);
      }
      // The site uses its parts again for other comments.
      for (const part of document.querySelectorAll("[tuber-gif]")) {
        if (now.has(part)) continue;
        part.removeAttribute("tuber-gif");
        part.querySelector(".tuber-gif")?.remove();
      }
      for (const part of now) {
        part.setAttribute("tuber-gif", "");   // hides the words, also when there is no picture
        const gif = gifOf(part);
        let image = part.querySelector(".tuber-gif");
        if (!gif || image?.src === gif.url) continue;
        image?.remove();
        image = document.createElement("img");
        image.className = "tuber-gif";
        image.alt = "GIF";
        image.loading = "lazy";
        if (gif.width && gif.height) {
          // At its own size, but no wider or taller than what fits beside the words.
          const width = Math.min(gif.width, 240, 240 * gif.width / gif.height);
          image.style.cssText = `width:${Math.round(width)}px;aspect-ratio:${gif.width}/${gif.height}`;
        }
        image.addEventListener("error", () => { image.style.display = "none"; }, { once: true });
        image.src = gif.url;
        part.append(image);
      }
    };
  }

  // ---- Subtitles of a Short stand right above the name ----
  if (ROLE === "shorts") {
    const set = () => {
      const box = shortsPlayer()?.querySelector(".ytp-caption-window-container");
      if (!box?.childElementCount) return;
      const words = shortsVideo()?.closest("shorts-video")?.querySelector("yt-reel-metapanel-view-model")
        || document.querySelector("yt-reel-metapanel-view-model");
      const area = shortsPlayer().getBoundingClientRect();
      const small = document.documentElement.classList.contains("tuber-sheet");   // then the name is not there
      const top = words?.getBoundingClientRect().top;
      const rise = small || !words?.offsetHeight ? 24 : Math.max(24, Math.round(area.bottom - top + 12));
      // Not while the next Short slides in, nor above the middle, however long the text is.
      if (rise > area.height * .6) return;
      if (box.style.getPropertyValue("--tuber-rise") !== `${rise}px`) box.style.setProperty("--tuber-rise", `${rise}px`);
    };
    document.addEventListener("timeupdate", set, true);
    document.addEventListener("playing", set, true);
  }

  // ---- The picture of a video is fetched while the finger is still on it ----
  if (ROLE !== "shorts") {
    let resting = 0;
    addEventListener("touchstart", (event) => {
      clearTimeout(resting);
      const link = event.touches.length === 1 && event.target.closest?.('a[href*="/watch?"]');
      if (link) resting = later(30, () => post({ touched: idOf(new URL(link.href)) }));
    }, { capture: true, passive: true });
    addEventListener("touchmove", () => clearTimeout(resting), { capture: true, passive: true });
  }

  // ---- A long press on a video opens its menu, as in any app ----
  if (ROLE !== "shorts") {
    const CARD = "ytm-video-with-context-renderer, yt-lockup-view-model, ytm-compact-video-renderer, ytm-shorts-lockup-view-model";
    const MENU = ".media-item-menu button, .ytLockupMetadataViewModelMenuButton button, ytm-menu-renderer button, .shortsLockupViewModelHostOutsideMetadataMenu button, .shortsLockupViewModelHostInlineMetadataMenu button";
    let press = null;
    let held = false;   // until the finger is gone, which Android does not always tell; at the latest with the next one
    addEventListener("touchend", (event) => {
      if (!held) return;
      held = false;
      event.preventDefault();
      event.stopImmediatePropagation();
    }, { capture: true, passive: false });
    const end = () => { clearTimeout(press?.timer); press = null; };
    addEventListener("touchstart", (event) => {
      end();
      held = false;
      const card = event.touches.length === 1 && event.target.closest?.(CARD);
      const menu = card && !event.target.closest("button") && card.querySelector(MENU);
      if (!menu) return;
      const { clientX: x, clientY: y } = event.touches[0];
      press = { x, y };
      // Counted in small steps: while the page is busy it does not hear that the finger has gone, and a tap
      // would be taken for a long press.
      let steps = 8;
      const step = () => {
        const due = performance.now() + 60;
        press.timer = later(60, () => {
          if (performance.now() - due < 40) steps--;
          if (steps > 0) { step(); return; }
          press = null;
          // Letting go afterwards is not a tap on the video, nor on the menu that has come up under the finger.
          held = true;
          post({ held: true });
          menu.click();
        });
      };
      step();
    }, { capture: true, passive: true });
    addEventListener("touchmove", (event) => {
      const touch = event.touches[0];
      if (press && Math.hypot(touch.clientX - press.x, touch.clientY - press.y) > 10) end();
    }, { capture: true, passive: true });
    for (const type of ["touchend", "touchcancel", "scroll"]) addEventListener(type, end, { capture: true, passive: true });
    // The browser's own idea of a long press on a link.
    addEventListener("contextmenu", (event) => { if (event.target.closest?.(CARD)) event.preventDefault(); }, true);
  }

  // ---- The app's back button. Answers true if there was something to close inside the page. ----
  window.tuberBack = () => {
    if (location.hash.length > 1) { history.back(); return true; }
    for (const panel of document.querySelectorAll("ytm-engagement-panel, bottom-sheet-container, .dialog-container")) {
      const close = !panel.hasAttribute("tuber-gone") && visible(panel) && panel.querySelector(CLOSE);
      if (close) { close.click(); return true; }
    }
    return false;
  };

  // ---- What is playing. WebView has no media controls of its own, so this stands in for them. ----
  const handlers = {};
  let metadata = null;
  let media = null;
  let sent = false;
  const session = {
    playbackState: "none",
    get metadata() { return metadata; },
    set metadata(value) { metadata = value; report(); },
    setActionHandler(action, handler) { handlers[action] = handler || undefined; report(); },
    setPositionState() {}, setCameraActive() {}, setMicrophoneActive() {},
  };
  Object.defineProperty(Navigator.prototype, "mediaSession", { configurable: true, get: () => session });
  if (!window.MediaMetadata) window.MediaMetadata = class {
    constructor(init = {}) { Object.assign(this, { title: "", artist: "", album: "", artwork: [] }, init); }
  };

  const player = () => document.querySelector("#movie_player");
  // The site's buttons on both sides of "play" keep to the playlist. The player itself knows nothing
  // of it: asked for the next video, it goes to one that is suggested.
  const button = (action) => {
    if (ROLE !== "watch") return null;
    const one = document.querySelectorAll(".player-middle-controls-prev-next-button")[action === "next" ? 1 : 0];
    return one?.getAttribute("aria-disabled") === "true" ? null : one;
  };
  const has = (action) => ROLE === "shorts" || !!handlers[action + "track"] || !!button(action);
  // A silent video counts only where one is watched; elsewhere it is a preview.
  const usable = (element) => element && element.isConnected && element.currentSrc && !waiting
    && !element.closest("ytm-video-preview") && (ROLE !== "lists" || !element.muted);
  let queued = 0;
  let around = "";   // whether there is a next and a previous one, as last sent
  function report() {
    if (!queued) queued = setTimeout(send, 60);
  }
  function send() {
    queued = 0;
    if (!usable(media)) {
      if (sent) post({ media: { active: false } });
      sent = false;
      return;
    }
    if (!sent && media.paused) return;   // nothing has played yet
    sent = true;
    tellQuality();   // it may just have been changed in the player's menu
    const id = idOf(new URL(location.href));
    const live = player()?.getVideoData?.()?.isLive;   // then it says an hour more than there is
    around = [has("next"), has("previous")].join();
    post({ media: {
      active: true,
      playing: !media.paused && !media.ended,
      title: metadata?.title || document.title.replace(/ - YouTube$/, ""),
      artist: metadata?.artist || "",
      artwork: id ? `https://i.ytimg.com/vi/${id}/hqdefault.jpg` : "",
      next: has("next"),
      previous: has("previous"),
      duration: !live && Number.isFinite(media.duration) ? media.duration : 0,
      position: media.currentTime,
      rate: media.playbackRate,
      width: media.videoWidth || 0,
      height: media.videoHeight || 0,
    } });
  }
  for (const type of ["play", "playing", "pause", "ended", "seeked", "ratechange", "durationchange",
    "loadedmetadata", "resize", "volumechange", "emptied"]) {
    document.addEventListener(type, (event) => {
      const element = event.target;
      if (!(element instanceof HTMLMediaElement)) return;
      if (element !== media && !usable(element)) return;
      if (element !== media && usable(media) && element.paused) return;
      media = element;
      report();
    }, true);
  }
  setInterval(() => {
    if (sent && (!usable(media) || around !== [has("next"), has("previous")].join())) report();
  }, 3000);

  window.tuberReport = report;
  window.tuberMedia = (action, seconds) => {
    if (ROLE === "shorts" && (action === "next" || action === "previous")) {
      if (action === "next") turnShort("ArrowDown", 40); else turnShort("ArrowUp", 38);
    } else if (action === "next" || action === "previous") {
      const handler = handlers[action + "track"];
      if (handler) handler({ action: action + "track" }); else button(action)?.click();
    } else if (action === "pause") {
      resume = false;
      for (const element of document.querySelectorAll("video, audio")) element.pause();
    } else if (!media) return;
    else if (action === "play") media.play().catch(() => {});
    else if (action === "seek") media.currentTime = seconds;
  };

  // ---- Speed, repeating and filling the screen, for videos ----
  if (ROLE === "watch") {
    // An advertisement is shown in the same place, before the video. None of this is for it.
    const advert = () => !!player()?.classList.contains("ad-showing");

    // A video starts with the speed that was chosen in the app; the player's own menu then has the say.
    let speed = SPEED;
    let paced = "";
    const pace = (always) => {
      if (!media || !always && speed === 1 || advert()) return;
      const it = player();
      const data = it?.getVideoData?.() || {};
      const id = data.video_id || idOf(new URL(location.href));
      if (!always && paced === id) return;
      paced = id;
      const now = data.isLive ? 1 : speed;
      if (it?.setPlaybackRate) it.setPlaybackRate(now);
      if (media.playbackRate !== now) media.playbackRate = now;
    };
    window.tuberSpeed = (rate) => { speed = rate; pace(true); };

    let repeat = REPEAT;
    const loop = () => {
      const now = repeat && !advert();
      if (media instanceof HTMLVideoElement && media.loop !== now) media.loop = now;
    };
    window.tuberRepeat = (on) => { repeat = on; loop(); };
    for (const type of ["loadedmetadata", "playing", "timeupdate"]) {
      document.addEventListener(type, () => { pace(false); loop(); }, true);
    }
    // Should it end all the same, it starts over before the site hears of it.
    addEventListener("ended", (event) => {
      if (!repeat || event.target !== media || advert()) return;
      event.stopImmediatePropagation();
      media.currentTime = 0;
      media.play().catch(() => {});
    }, true);

    // Two fingers in full screen: the picture grows until there are no bars left beside it.
    let filled = false;
    const fill = (ms) => {
      const video = media instanceof HTMLVideoElement ? media : null;
      if (!video) return;
      const { offsetWidth: w, offsetHeight: h, videoWidth, videoHeight, style } = video;
      let size = 1;
      if (filled && document.fullscreenElement && w && h && videoWidth) {
        const fits = Math.min(w / videoWidth, h / videoHeight);   // the site may leave bars within the element, too
        size = Math.max(innerWidth / (videoWidth * fits), innerHeight / (videoHeight * fits));
        if (size > 2) size = 1;   // too little would be left of a tall video
      }
      style.transition = ms ? `transform ${ms}ms ease-out` : "";
      style.transform = size > 1.005 ? `scale(${size})` : "";
    };
    window.tuberFill = (on) => { if (filled !== on) { filled = on; fill(200); } };
    for (const type of ["fullscreenchange", "resize"]) addEventListener(type, () => { fill(0); later(300, () => fill(0)); });
    document.addEventListener("loadedmetadata", () => later(0, () => fill(0)), true);
  }

  // ---- Sharing with the phone's own choice of apps ----
  // The site asks its server for the link and lists a few services; the link goes to the app instead.
  const ask = window.fetch;
  window.fetch = function (...request) {
    const answer = ask.apply(this, request);
    if (!native || !String(request[0]?.url || request[0]).includes("/share/get_share_panel")) return answer;
    const classes = document.documentElement.classList;
    classes.add("tuber-sharing");
    const show = () => classes.remove("tuber-sharing");   // the site's own list, should this fail
    answer.then((response) => response.clone().text()).then((text) => {
      const link = text.match(/https:\/\/(?:youtu\.be|(?:www\.|m\.)?youtube\.com)\/[^"\\]+/)?.[0];
      if (!link) return show();
      post({ share: link });
      later(60, () => { if (location.hash.length > 1) history.back(); });
      later(700, show);
    }).catch(show);
    return answer;
  };

  // ---- Subscriptions without an account: the site leaves that page empty ----
  const invite = () => {
    const old = document.querySelector(".tuber-invite");
    const page = document.querySelector("ytm-browse");
    const wanted = location.pathname === "/feed/subscriptions" && window.ytcfg?.get?.("LOGGED_IN") === false
      && page && !page.childElementCount;
    if (!wanted) { old?.remove(); return; }
    if (old) return;
    const arabic = document.documentElement.lang.startsWith("ar");
    const next = encodeURIComponent("https://www.youtube.com/signin?action_handle_signin=true&app=m&next=%2Ffeed%2Fsubscriptions");
    const box = document.createElement("div");
    const add = (tag, text) => {
      const part = document.createElement(tag);
      part.textContent = text;
      box.append(part);
      return part;
    };
    box.className = "tuber-invite";
    if (getComputedStyle(document.documentElement).backgroundColor.match(/\d+/)?.[0] < 128) box.classList.add("dark");
    add("h2", arabic ? "لا تفوّت الفيديوهات الجديدة" : "Don’t miss new videos");
    add("p", arabic ? "سجّل الدخول لرؤية جديد القنوات التي اشتركت فيها" : "Sign in to see what is new from the channels you subscribe to");
    add("a", arabic ? "تسجيل الدخول" : "Sign in").href = `https://accounts.google.com/ServiceLogin?service=youtube&continue=${next}`;
    document.body.append(box);
  };

  // ---- The first videos of a list can be seen: from now on the app may load its other pages ----
  let shown = false;
  const tellShown = () => {
    if (shown || !document.querySelector('ytm-browse a[href^="/watch"], ytm-search a[href^="/watch"]')) return;
    shown = true;
    // Those would use the same thread, so not before this page has drawn itself and has time to spare.
    const idle = window.requestIdleCallback || ((work) => later(300, work));
    // To be seen, though, it need not be done: it shows as soon as it is drawn.
    requestAnimationFrame(() => {
      later(0, () => post({ drawn: true }));
      idle(() => post({ shown }), { timeout: 5000 });
    });
  };

  // ---- The app's navigation bar ----
  const TABS = {
    home: [".pivot-w2w", "/"],
    subs: [".pivot-subs", "/feed/subscriptions"],
    you: [".pivot-you", "/feed/you"],
  };
  const find = (selector) =>
    document.querySelector(`ytm-pivot-bar-renderer .pivot-bar-item-tab${selector}`);

  // Uses the site's own router when it can, so that nothing is loaded again.
  window.tuberOpen = (tab) => {
    const [selector, path] = TABS[tab];
    const item = find(selector);
    steps++;
    if (location.pathname.replace("/feed/library", "/feed/you") === path) {   // two names for one page
      if (scrollY === 0) return "refresh";
      window.scrollTo({ top: 0, behavior: scrollY > 6000 ? "auto" : "smooth" });
      return "top";
    }
    if (item) { item.click(); return "route"; }
    window.tuberGo(path);
    return "go";
  };

  // ---- What the app draws around the page ----
  window.tuberMini = (on) => document.documentElement.classList.toggle("tuber-mini", on);

  let color = "";
  function tint() {
    if (holding) return;
    const now = getComputedStyle(document.documentElement).backgroundColor;
    if (now === color || !/^rgb\(/.test(now)) return;
    color = now;
    post({ color: now.match(/\d+/g).slice(0, 3).map(Number), chosen: chosenLook() !== "" });
  }

  // Where the picture is, as parts of the page's width.
  let box = "";
  const measure = () => {
    const area = document.querySelector("#player-container-id")?.getBoundingClientRect();
    if (!area || area.height < 60 || location.pathname !== "/watch" || document.fullscreenElement) return;
    const now = [area.top / innerWidth, area.height / innerWidth];
    if (box === now.join()) return;
    box = now.join();
    post({ box: now });
  };

  // ---- Pulling the page down from under the picture fills the screen with it ----
  // The site has this as well, but only after a very long way: anything shorter or quicker opens a
  // black gap and falls back. Here the picture moves along, and a short pull or a flick is enough.
  if (ROLE === "watch") {
    const OTHERS = "ytm-engagement-panel, [role=dialog], .dialog-container, ytm-menu, input, textarea, [contenteditable=true]";
    let pull = null;
    const place = (way, ms) => {
      const { player, pages, shade, height } = pull;
      for (const part of [player, shade, ...pages]) part.style.transition = ms ? `transform ${ms}ms ease-out` : "none";
      player.style.transform = `translateY(${way / 2}px)`;
      for (const page of pages) page.style.transform = `translateY(${way}px)`;
      // It hangs from the upper edge of the screen down to the page.
      shade.style.transform = `translateY(${-way / 2}px) scaleY(${(height + way) / 100})`;
    };
    const tidy = () => {
      if (!pull) return;
      pull.shade?.remove();
      for (const part of [pull.player, ...pull.pages]) part.style.transform = part.style.transition = "";
      pull = null;
    };
    addEventListener("touchstart", (event) => {
      if (pull) return;
      const player = document.querySelector("#player-container-id");
      const page = document.querySelector("ytm-watch");
      const touch = event.touches[0];
      if (event.touches.length !== 1 || !player || !page || location.pathname !== "/watch"
        || document.fullscreenElement || scrollY > 1 || event.target.closest?.(OTHERS)) return;
      const area = player.getBoundingClientRect();
      if (area.height < 60 || touch.clientY < area.top + area.height * .82) return;
      const pages = [page, ...openSheets().filter((sheet) => !page.contains(sheet))];
      pull = { player, pages, height: area.bottom, x: touch.clientX, y: touch.clientY, on: false, way: 0, track: [] };
    }, { capture: true, passive: true });
    addEventListener("touchmove", (event) => {
      if (!pull || pull.over) return;
      const touch = event.touches[0];
      const dx = touch.clientX - pull.x;
      const dy = touch.clientY - pull.y;
      if (!pull.on) {
        if (event.touches.length > 1 || Math.abs(dx) > 10 && Math.abs(dx) > dy || dy < -6 || !event.cancelable) {
          pull = null;   // something else
          return;
        }
        if (dy > 0) {
          event.preventDefault();   // or the browser takes the finger for scrolling
          event.stopImmediatePropagation();   // and the site would move the page too
        }
        if (dy < 10) return;
        pull.on = true;
        pull.y += 10;
        pull.shade = document.createElement("div");
        pull.shade.style.cssText = "position:absolute;top:0;left:0;right:0;height:100px;background:#000;z-index:-1;transform-origin:0 0;pointer-events:none";
        pull.player.append(pull.shade);
      }
      event.preventDefault();
      event.stopImmediatePropagation();
      pull.way = Math.max(0, touch.clientY - pull.y);
      pull.track.push([event.timeStamp, touch.clientY]);
      if (pull.track.length > 5) pull.track.shift();
      place(pull.way, 0);
    }, { capture: true, passive: false });
    const letGo = (event) => {
      if (!pull || pull.over) return;
      if (!pull.on) { pull = null; return; }
      const [first, last] = [pull.track[0], pull.track[pull.track.length - 1]];
      const speed = first && last[0] > first[0] ? (last[1] - first[1]) / (last[0] - first[0]) : 0;
      const full = event.type === "touchend" && !event.touches.length && pull.way > 24
        && speed > -.2 && (pull.way > 48 || speed > .35);
      pull.over = true;
      place(0, 180);
      if (full) {
        place(innerHeight - pull.height, 180);
        const back = () => { if (pull) place(0, 180); };
        try { pull.player.requestFullscreen().catch(back); } catch { back(); }
      }
      later(full ? 700 : 200, tidy);
    };
    addEventListener("touchend", letGo, true);
    addEventListener("touchcancel", letGo, true);
    document.addEventListener("fullscreenchange", tidy);
  }

  // Closes the invitation to watch in another app, which also lets the video go on.
  // Only that one: it has a link to an app and a button to close it.
  const closeInvitation = () => {
    const dialog = document.querySelector(".dialog-container yt-enforcement-message-view-model");
    if (!dialog?.querySelector('a[href^="intent:"]')) return;
    dialog.querySelector(".enforcementMessageViewModelDismissButton button")?.click();
  };

  const start = () => {
    marks();
    tint();
    // Not at once: asking for a colour right after a change makes the browser work out the styles of the whole page
    // on the spot, in the middle of opening the comments for one. After the next picture the answer costs nothing.
    let tinting = 0;
    new MutationObserver(() => {
      if (!tinting) tinting = later(100, () => { tinting = 0; tint(); });
    }).observe(document.documentElement, { attributes: true });
    let busy = false;
    let sizes = null;
    const check = () => {
      busy = false;
      closeInvitation();
      if (ROLE === "lists") { tellShown(); invite(); } else { watchSheets(); showGifs(); checkField(); }
      if (ROLE !== "watch") return;
      showTitle();
      const area = document.querySelector("#player-container-id");
      if (area && area !== sizes?.area) {
        sizes?.observer.disconnect();
        sizes = { area, observer: new ResizeObserver(measure) };
        sizes.observer.observe(area);
      }
    };
    new MutationObserver(() => {
      if (busy) return;
      busy = true;
      later(120, check);
    }).observe(document.body, { childList: true, subtree: true });
    check();
    if (ROLE === "watch" && location.pathname === "/watch") ready(new URL(location.href), turn);
  };
  if (location.hostname === "m.youtube.com") {
    post({ alive: true });
    tellQuality();
  }
  if (document.readyState === "loading") addEventListener("DOMContentLoaded", start); else start();
  addEventListener("load", tint);
  addEventListener("pageshow", (event) => { if (event.persisted) { color = ""; tint(); } });
}
