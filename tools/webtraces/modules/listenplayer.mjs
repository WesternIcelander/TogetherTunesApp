// listen.ts's ListenPlayer (the sync loop over the listensync.ts decisions) with scripted fake media
// elements: what the loop does to the elements, tick by tick, while the room's timeline plays.
import { env } from "../lib/globals.mjs";
import { flush, round3, TraceBuilder, VirtualClock } from "../lib/trace.mjs";

/** Server clock = SERVER_BASE + virtual now (the player's `serverNow`). */
const SERVER_BASE = 1_800_000_000_000;

const DESCRIPTION = [
  "ListenPlayer (web/src/listen.ts) without Web Audio, in setup.mode ('rate' or 'seek'), on a virtual clock (now in",
  "ms from 0; performance.now() = now; serverNow() = " + SERVER_BASE + " + now). Media elements are fakes, scripted by",
  "setup.element: setting src starts a load that completes loadMs later (readyState 4, duration = the item's",
  "durationMs / 1000 s, events loadedmetadata then canplay); currentTime set before metadata just moves the position;",
  "after it, the element is `seeking` for seekMs, then lands on the requested position (event seeked) and its clock",
  "then stands still for freezeMs more; play() resolves at once (paused = false, then event playing); pause() sets",
  "paused (event pause). A playing element with readyState >= 3, not seeking or frozen, advances by elapsed ×",
  "playbackRate × (1 + skewPpm / 1e6) and at the end pauses (events pause, ended). buffered is the whole file once",
  "loaded. Element events are virtual timers at 0 ms. Ops: update {state} (the room state; out after the call),",
  "tick {at} (runs the clock to `at` (element events and timers fire on the way, the elements advance), then",
  "tick()), setAudioOnly {on}, setSoundHolder {holder}, setMuted {on}, setVolume {v}. Each op's out: ops (what the",
  "player did to the elements: src, srcRemoved, seek {toMs}, rate, play, pause, volume, muted), elements (those with",
  "a source: el, tag, src, readyState, paused, seeking, positionMs, rate, volume, muted, hidden), and debug (a subset",
  "of player.debug(); debug.element.deck is listen.ts's own deck name). Elements are named by creation order (audio1,",
  "video2, …). Floats are rounded to 0.001.",
].join(" ");

export async function record(web) {
  const listen = await web("listen");
  const tb = new TraceBuilder("listenplayer", "web/src/listen.ts", DESCRIPTION);

  const scenario = async (name, setup, script) => {
    const clock = new VirtualClock(0);
    env.clock = clock;
    const model = { loadMs: 100, seekMs: 40, freezeMs: 0, skewPpm: 0, ...setup.element };
    const durations = new Map();
    for (const it of setup.items) {
      for (const u of [it.audioUrl, it.videoUrl, it.originalUrl]) if (u !== undefined) durations.set(u, it.durationMs);
    }
    const elements = [];
    let ops = [];
    let lastAdvance = 0;

    class FakeMedia {
      constructor(tag) {
        this.tag = tag;
        this.name = tag + (elements.length + 1);
        elements.push(this);
        this.listeners = {};
        this.attrs = {};
        this.paused = true;
        this._muted = false;
        this._volume = 1;
        this.readyState = 0;
        this.seeking = false;
        this.duration = NaN;
        this._rate = 1;
        this.hidden = false;
        this.preload = "";
        this.className = "";
        this.error = null;
        this.pos = 0;
        this.frozenUntil = -1;
        this.loadTimer = undefined;
        this.seekTimer = undefined;
      }
      get buffered() {
        const end = this.readyState > 0 && Number.isFinite(this.duration) ? this.duration : 0;
        return { length: end > 0 ? 1 : 0, start: () => 0, end: () => end };
      }
      get currentTime() { return this.pos / 1000; }
      set currentTime(v) {
        const to = v * 1000;
        ops.push({ el: this.name, op: "seek", toMs: round3(to) });
        if (this.readyState < 1) { this.pos = to; return; }
        this.seeking = true;
        if (this.seekTimer !== undefined) clock.clearTimeout(this.seekTimer);
        this.seekTimer = clock.setTimeout(() => {
          this.seekTimer = undefined;
          this.pos = to;
          this.seeking = false;
          this.frozenUntil = clock.now + model.freezeMs;
          this.fire("seeked");
        }, model.seekMs);
      }
      get playbackRate() { return this._rate; }
      set playbackRate(r) { if (r !== this._rate) ops.push({ el: this.name, op: "rate", rate: r }); this._rate = r; }
      get volume() { return this._volume; }
      set volume(v) { if (v !== this._volume) ops.push({ el: this.name, op: "volume", volume: round3(v) }); this._volume = v; }
      get muted() { return this._muted; }
      set muted(m) { if (m !== this._muted) ops.push({ el: this.name, op: "muted", muted: m }); this._muted = m; }
      set src(url) { this.setAttribute("src", url); }
      get src() { return this.attrs.src ?? ""; }
      setAttribute(k, v) {
        this.attrs[k] = v;
        if (k !== "src") return;
        ops.push({ el: this.name, op: "src", url: v });
        this.reset();
        this.loadTimer = clock.setTimeout(() => {
          this.loadTimer = undefined;
          this.readyState = 4;
          this.duration = (durations.get(v) ?? 60_000) / 1000;
          this.fire("loadedmetadata");
          this.fire("canplay");
        }, model.loadMs);
      }
      getAttribute(k) { return k in this.attrs ? this.attrs[k] : null; }
      removeAttribute(k) {
        if (k === "src" && "src" in this.attrs) { ops.push({ el: this.name, op: "srcRemoved" }); this.reset(); }
        delete this.attrs[k];
      }
      reset() {
        if (this.loadTimer !== undefined) clock.clearTimeout(this.loadTimer);
        if (this.seekTimer !== undefined) clock.clearTimeout(this.seekTimer);
        this.loadTimer = undefined;
        this.seekTimer = undefined;
        this.readyState = 0;
        this.duration = NaN;
        this.pos = 0;
        this.seeking = false;
        this.frozenUntil = -1;
      }
      addEventListener(type, l) { (this.listeners[type] ??= []).push(l); }
      fire(type) {
        clock.setTimeout(() => { for (const l of this.listeners[type] ?? []) l({ type }); }, 0);
      }
      play() {
        ops.push({ el: this.name, op: "play" });
        const was = this.paused;
        this.paused = false;
        if (was) this.fire("playing");
        return Promise.resolve();
      }
      pause() {
        ops.push({ el: this.name, op: "pause" });
        if (!this.paused) { this.paused = true; this.fire("pause"); }
      }
      load() {}
      remove() {}
      canPlayType() { return "maybe"; }
      /** Moves the element's clock on by `dt` ms of real time. */
      advance(from, dt) {
        if (this.paused || this.seeking || this.readyState < 3 || dt <= 0) return;
        const start = Math.max(from, this.frozenUntil);
        const run = from + dt - start;
        if (run <= 0) return;
        this.pos += run * this._rate * (1 + model.skewPpm / 1e6);
        const end = this.duration * 1000;
        if (Number.isFinite(end) && this.pos >= end) {
          this.pos = end;
          this.paused = true;
          this.fire("pause");
          this.fire("ended");
        }
      }
    }
    class FakeVideo extends FakeMedia {}
    globalThis.HTMLMediaElement = FakeMedia;
    globalThis.HTMLVideoElement = FakeVideo;
    env.createElement = (tag) => (tag === "video" ? new FakeVideo(tag) : new FakeMedia(tag));

    const integrate = (to) => {
      const dt = to - lastAdvance;
      for (const el of elements) el.advance(lastAdvance, dt);
      lastAdvance = to;
    };
    const runTo = async (t) => {
      for (;;) {
        const n = clock.nextDue();
        if (n === undefined || n > t) break;
        integrate(n);
        clock.advanceTo(n);
        await flush();
      }
      integrate(t);
      clock.advanceTo(t);
      await flush();
    };

    const overlayButton = { textContent: "" };
    const overlay = { hidden: true, addEventListener: () => undefined, querySelector: () => overlayButton };
    const container = { hidden: true, append: () => undefined };
    const player = new listen.ListenPlayer(container, overlay, () => SERVER_BASE + clock.now, setup.audioOnly === true,
      setup.mode, false, { claimSound: () => undefined });
    const step = tb.scenario(name, setup);
    const debug = () => {
      const d = player.debug();
      const e = d.element;
      return {
        source: d.source, original: d.original, gainDb: d.gainDb, rate: d.rate, driftMs: d.driftMs, positionMs: d.positionMs,
        audioOnly: d.audioOnly, soundHolder: d.soundHolder, blocked: d.blocked, switching: d.switching, preloaded: d.preloaded,
        fallback: d.fallback, overlayHidden: overlay.hidden, overlayText: overlay.hidden ? undefined : overlayButton.textContent,
        containerHidden: container.hidden,
        element: e === undefined ? undefined : { deck: e.name, readyState: e.readyState, seeking: e.seeking,
          paused: e.paused, playPending: e.playPending, leadMs: e.leadMs, leadSamples: e.leadSamples, seeks: e.seeks,
          lostSeeks: e.lostSeeks, reloads: e.reloads, seekCooldownMs: e.seekCooldownMs, seekBandMs: e.seekBandMs,
          settling: e.settling },
      };
    };
    const snapshot = () => ({
      ops,
      elements: elements.filter((el) => el.getAttribute("src") !== null).map((el) => ({ el: el.name, tag: el.tag, src: el.src,
        readyState: el.readyState, paused: el.paused, seeking: el.seeking, positionMs: el.pos, rate: el._rate, volume: el._volume,
        muted: el._muted, hidden: el.hidden })),
      debug: debug(),
    });
    const record = (op, input) => {
      step(op, input, roundAll(snapshot()));
      ops = [];
    };
    for (const a of script) {
      switch (a.op) {
        case "update": player.update(JSON.parse(JSON.stringify(a.state))); await flush(); record("update", { state: a.state }); break;
        case "tick": await runTo(a.at); player.tick(); await flush(); record("tick", { at: a.at }); break;
        case "setAudioOnly": player.setAudioOnly(a.on); await flush(); record("setAudioOnly", { on: a.on }); break;
        case "setSoundHolder": player.setSoundHolder(a.holder); await flush(); record("setSoundHolder", { holder: a.holder }); break;
        case "setMuted": player.setMuted(a.on); await flush(); record("setMuted", { on: a.on }); break;
        case "setVolume": player.setVolume(a.v); await flush(); record("setVolume", { v: a.v }); break;
        default: throw new Error("unknown op " + a.op);
      }
    }
    player.dispose();
  };

  const ticks = (from, to, every = 250) => {
    const out = [];
    for (let t = from; t <= to; t += every) out.push({ op: "tick", at: t });
    return out;
  };
  const videoItem = (id, durationMs) => ({ id, kind: "video", status: "ready", durationMs, title: id,
    videoUrl: "/m/" + id + "/mezz.mp4", audioUrl: "/m/" + id + "/audio.m4a" });
  const audioItem = (id, durationMs, extra = {}) => ({ id, kind: "audio", status: "ready", durationMs, title: id,
    audioUrl: "/m/" + id + "/audio.m4a", ...extra });
  const entry = (entryId, item) => ({ entryId, status: "ready", item, addedAt: 0 });
  const waiting = (entryId, item) => ({ ...entry(entryId, item), votes: 0, pinned: false, yourVote: 0 });
  // With a next entry the timeline carries the server's plan (docs/rooms.md#planned-next): it starts
  // at the current entry's end (gap 0).
  const state = (cur, next, timeline) => ({
    version: 1, room: {}, presence: {}, suggestions: [], history: [],
    timeline: { state: "playing", entryId: cur.entryId, ...timeline,
      ...(next === undefined || timeline.next !== undefined ? {} : { next: { entryId: next.entryId,
        startsAtServerMs: timeline.anchorServerMs - timeline.anchorPositionMs + cur.item.durationMs, committed: false } }) },
    current: cur, queue: next === undefined ? [] : [next],
  });
  const S = (now) => SERVER_BASE + now;

  {
    const v = videoItem("v1", 60_000);
    await scenario("video starts at 0 and plays steadily", { mode: "rate", items: [v] }, [
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 6000),
    ]);
  }
  {
    const v = videoItem("v1", 120_000);
    await scenario("joining mid-song: start seek with latency, lead learnt", { mode: "rate", items: [v],
      element: { seekMs: 180, loadMs: 300 } }, [
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(-30_000), anchorPositionMs: 0 }) },
      ...ticks(250, 12_000),
    ]);
  }
  {
    const a = audioItem("a1", 120_000);
    await scenario("a fast element clock: rate nudges", { mode: "rate", items: [a], element: { skewPpm: 25_000 } }, [
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 20_000),
    ]);
  }
  {
    const a = audioItem("a1", 120_000);
    await scenario("a slow element clock: rate nudges up", { mode: "rate", items: [a], element: { skewPpm: -60_000 } }, [
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 15_000),
    ]);
  }
  {
    const v = videoItem("v1", 120_000);
    await scenario("seek mode with a WebKit-like freeze after seeks", { mode: "seek", items: [v],
      element: { seekMs: 120, freezeMs: 300, skewPpm: 8000 } }, [
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(-20_000), anchorPositionMs: 0 }) },
      ...ticks(250, 30_000),
    ]);
  }
  {
    const v = videoItem("v1", 120_000);
    await scenario("someone seeks: a hard seek to the new anchor", { mode: "rate", items: [v], element: { seekMs: 60 } }, [
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 3000),
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(3100), anchorPositionMs: 45_000 }) },
      ...ticks(3250, 7000),
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(7100), anchorPositionMs: 10_000 }) },
      ...ticks(7250, 10_000),
    ]);
  }
  {
    const a = audioItem("a1", 120_000);
    await scenario("pause and resume", { mode: "rate", items: [a] }, [
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 3000),
      { op: "update", state: state(entry("e1", a), undefined, { state: "paused", anchorServerMs: S(3100), anchorPositionMs: 3100 }) },
      ...ticks(3250, 5000),
      { op: "update", state: state(entry("e1", a), undefined, { state: "paused", anchorServerMs: S(5100), anchorPositionMs: 20_000 }) },
      ...ticks(5250, 6000),
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(6100), anchorPositionMs: 20_000 }) },
      ...ticks(6250, 9000),
    ]);
  }
  {
    const a1 = audioItem("a1", 15_000);
    const v2 = videoItem("v2", 20_000);
    const a3 = audioItem("a3", 30_000);
    // The planned next entry starts by itself at its time; the server's state (anchored there) comes later.
    await scenario("preload the next entry and switch at the end", { mode: "rate", items: [a1, v2, a3] }, [
      { op: "update", state: state(entry("e1", a1), waiting("e2", v2), { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 15_250),
      { op: "update", state: state(entry("e2", v2), waiting("e3", a3), { anchorServerMs: S(15_000), anchorPositionMs: 0 }) },
      ...ticks(15_500, 35_250),
      { op: "update", state: state(entry("e3", a3), undefined, { anchorServerMs: S(35_000), anchorPositionMs: 0 }) },
      ...ticks(35_500, 38_000),
    ]);
  }
  {
    const v = videoItem("v1", 120_000);
    await scenario("audio-only switch crossfades both ways", { mode: "rate", items: [v], element: { seekMs: 80, loadMs: 400 } }, [
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 4000),
      { op: "setAudioOnly", on: true },
      ...ticks(4250, 9000),
      { op: "setAudioOnly", on: false },
      ...ticks(9250, 14_000),
    ]);
  }
  {
    const v = videoItem("v1", 60_000);
    await scenario("a delayed start (anchor in the future)", { mode: "rate", items: [v] }, [
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(0), anchorPositionMs: -1600 }) },
      ...ticks(250, 4000),
    ]);
  }
  {
    const v = videoItem("v1", 60_000);
    await scenario("sound held elsewhere, then here", { mode: "rate", items: [v] }, [
      { op: "setSoundHolder", holder: "unknown" },
      { op: "update", state: state(entry("e1", v), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 1000),
      { op: "setSoundHolder", holder: "here" },
      ...ticks(1250, 3000),
      { op: "setSoundHolder", holder: "elsewhere" },
      ...ticks(3250, 4000),
      { op: "setSoundHolder", holder: "here" },
      ...ticks(4250, 6000),
    ]);
  }
  {
    const a = audioItem("a1", 120_000, { originalUrl: "/m/a1/original", originalType: "audio/mpeg", originalGainDb: -4.5 });
    await scenario("an original that keeps needing hard seeks falls back to audio.m4a", { mode: "rate", items: [a],
      element: { skewPpm: 400_000 } }, [
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 15_000),
    ]);
  }
  {
    const a = audioItem("a1", 120_000);
    await scenario("volume and mute", { mode: "rate", items: [a] }, [
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 1000),
      { op: "setVolume", v: 0.25 },
      { op: "setMuted", on: true },
      ...ticks(1250, 1500),
      { op: "setMuted", on: false },
      { op: "setVolume", v: 1 },
      ...ticks(1750, 2000),
    ]);
  }
  {
    const a = audioItem("a1", 60_000);
    await scenario("the room goes idle", { mode: "rate", items: [a] }, [
      { op: "update", state: state(entry("e1", a), undefined, { anchorServerMs: S(0), anchorPositionMs: 0 }) },
      ...ticks(250, 1500),
      { op: "update", state: { version: 2, room: {}, presence: {}, suggestions: [], history: [], queue: [],
        timeline: { state: "idle", anchorServerMs: S(1600), anchorPositionMs: 0 } } },
      ...ticks(1750, 2500),
    ]);
  }
  return tb.trace;
}

function roundAll(v) {
  if (typeof v === "number") return round3(v);
  if (Array.isArray(v)) return v.map(roundAll);
  if (v !== null && typeof v === "object") {
    const out = {};
    for (const [k, x] of Object.entries(v)) out[k] = roundAll(x);
    return out;
  }
  return v;
}
