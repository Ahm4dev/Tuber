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
  const Observer = window.IntersectionObserver;
  window.IntersectionObserver = class extends Observer {
    #callback; #options; #wide = new Map();
    constructor(callback, options) {
      super(callback, options);
      this.#callback = callback;
      this.#options = options;
    }
    observe(element) {
      if (this.#options?.rootMargin !== "10%" || this.#options.root) return super.observe(element);
      const margin = element.localName === "ytm-continuation-item-renderer" ? "800%" : "200%";
      let wide = this.#wide.get(margin);
      if (!wide) {
        wide = new Observer((entries) => this.#callback.call(this, entries, this),
          { ...this.#options, rootMargin: `${margin} 10%` });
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

  // ---- Shorts made ready ahead of time stop as soon as there is a picture, and wait to be shown ----
  // The app keeps the page silent meanwhile.
  let waiting = ROLE === "shorts" && location.hash === "#wait";
  const shortsPlayer = () => document.querySelector(".html5-video-player");
  if (ROLE === "shorts") {
    const hold = (event) => {
      if (!waiting) return;
      event.target.pause();
      post({ waiting: true });
    };
    const wait = (on) => {
      waiting = on;
      if (on) document.addEventListener("playing", hold, true);
      else document.removeEventListener("playing", hold, true);
    };
    if (waiting) {
      history.replaceState(history.state, "", "/shorts");   // the site starts such a video twice otherwise
      wait(true);
    }
    window.tuberWake = () => {
      if (!waiting) return;
      wait(false);
      const video = document.querySelector("video");
      if (video?.muted) shortsPlayer()?.unMute?.();
      video?.play().catch(() => {});
      report();
    };
    // Called when Shorts are left: goes on to the next one and lets it wait there. That is new the
    // next time, and far less work than to load the page again.
    window.tuberNext = () => {
      if (waiting) return;
      const last = location.pathname;
      wait(true);
      report();
      document.body.dispatchEvent(new KeyboardEvent("keydown",
        { key: "ArrowDown", code: "ArrowDown", keyCode: 40, which: 40, bubbles: true, cancelable: true }));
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
    begun = begun || (listening || document.readyState === "complete")
      && !!document.querySelector("ytm-pivot-bar-item-renderer, ytm-watch");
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
  const PROBLEM = ".player-error-overlay";   // says why there is no video

  // Opens an address within this page, without loading the page again if that is possible.
  let turn = 0;
  window.tuberGo = (href, endpoint) => {
    const url = new URL(href, location.href);
    const mine = ++turn;
    const path = url.pathname + url.search;
    // The same video in another playlist is a page of its own.
    const again = ROLE === "watch" && here(url);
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
        else if (Date.now() - began > 8000) { clearInterval(timer); location.assign(url.href); }
      }, 40);
      return;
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
      if (!page) { page = true; post({ page: idOf(url) }); }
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
    addEventListener("scroll", () => {
      if (key() !== at) { at = key(); leaving = false; }
      if (!leaving && !search) places.set(at, scrollY);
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
    const bar = document.createElement("div");
    const line = document.createElement("i");
    bar.id = "tuber-time";
    bar.append(line);
    let holding = false;
    let shown = -1;
    const video = () => document.querySelector(".html5-video-player video") || document.querySelector("video");
    const show = (part) => {
      if (Math.abs(part - shown) < .0004) return;
      // Glides from one report of the time to the next, but jumps to where the finger or a new video is.
      line.style.transition = !holding && part > shown && part - shown < .2 ? "transform .26s linear" : "none";
      line.style.transform = `scaleX(${part})`;
      shown = part;
    };
    const update = () => {
      const now = video();
      if (!bar.isConnected && document.body) document.body.append(bar);
      const known = now && now.duration > 0 && Number.isFinite(now.duration);
      bar.style.visibility = known ? "" : "hidden";
      if (!holding) show(known ? now.currentTime / now.duration : 0);
    };
    for (const type of ["timeupdate", "loadedmetadata", "durationchange", "emptied", "seeked", "playing"]) {
      document.addEventListener(type, (event) => { if (event.target === video()) update(); }, true);
    }
    const partAt = (event) => Math.min(1, Math.max(0, event.touches[0].clientX / innerWidth));
    let from = 0;
    bar.addEventListener("touchstart", (event) => { from = event.touches[0].clientX; }, { passive: true });
    bar.addEventListener("touchmove", (event) => {
      if (!holding && Math.abs(event.touches[0].clientX - from) < 6) return;
      holding = true;
      bar.classList.add("held");
      show(partAt(event));
      event.stopPropagation();
    }, { passive: true });
    const drop = (event) => {
      if (!holding) return;
      holding = false;
      bar.classList.remove("held");
      const now = video();
      if (event.type === "touchend" && now?.duration > 0) now.currentTime = shown * now.duration;
      event.stopPropagation();
    };
    bar.addEventListener("touchend", drop);
    bar.addEventListener("touchcancel", drop);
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

  // ---- The app's back button. Answers true if there was something to close inside the page. ----
  window.tuberBack = () => {
    if (location.hash.length > 1) { history.back(); return true; }
    for (const panel of document.querySelectorAll("ytm-engagement-panel, bottom-sheet-container, .dialog-container")) {
      const style = getComputedStyle(panel);
      if (style.visibility === "hidden" || style.display === "none" || !panel.offsetHeight) continue;
      const close = panel.querySelector(
        ".close-button button, .ytWebScrimHiddenButton, .bottom-sheet-overlay button, button.hidden-button");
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
  const has = (action) => !!handlers[action + "track"] || !!button(action);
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

  window.tuberMedia = (action, seconds) => {
    if (action === "next" || action === "previous") {
      const handler = handlers[action + "track"];
      if (handler) handler({ action: action + "track" }); else button(action)?.click();
    } else if (action === "pause") {
      for (const element of document.querySelectorAll("video, audio")) element.pause();
    } else if (!media) return;
    else if (action === "play") media.play().catch(() => {});
    else if (action === "seek") media.currentTime = seconds;
  };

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

  // ---- The picture of the account, for the app's bar ----
  let face = "";
  const showFace = () => {
    const now = document.querySelector('ytm-pivot-bar-renderer img[src*="ggpht.com"], ytm-pivot-bar-renderer img[src*="googleusercontent.com"]')?.src || "";
    if (now === face) return;
    face = now;
    post({ face });
  };

  // ---- The first videos of a list can be seen: from now on the app may load its other pages ----
  let shown = false;
  const tellShown = () => {
    if (shown || !document.querySelector('ytm-browse a[href^="/watch"], ytm-search a[href^="/watch"]')) return;
    shown = true;
    // Those would use the same thread, so not before this page has drawn itself and has time to spare.
    const idle = window.requestIdleCallback || ((work) => later(300, work));
    requestAnimationFrame(() => idle(() => post({ shown }), { timeout: 5000 }));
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
      const { player, page, shade, height } = pull;
      for (const part of [player, page, shade]) part.style.transition = ms ? `transform ${ms}ms ease-out` : "none";
      player.style.transform = `translateY(${way / 2}px)`;
      page.style.transform = `translateY(${way}px)`;
      // It hangs from the upper edge of the screen down to the page.
      shade.style.transform = `translateY(${-way / 2}px) scaleY(${(height + way) / 100})`;
    };
    const tidy = () => {
      if (!pull) return;
      pull.shade?.remove();
      for (const part of [pull.player, pull.page]) part.style.transform = part.style.transition = "";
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
      pull = { player, page, height: area.bottom, x: touch.clientX, y: touch.clientY, on: false, way: 0, track: [] };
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
    new MutationObserver(tint).observe(document.documentElement, { attributes: true });
    let busy = false;
    let sizes = null;
    const check = () => {
      busy = false;
      closeInvitation();
      if (ROLE === "lists") { tellShown(); invite(); showFace(); }
      if (ROLE !== "watch") return;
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
