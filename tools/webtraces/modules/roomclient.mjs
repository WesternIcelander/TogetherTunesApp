// roomclient.ts: RoomConnection's socket protocol and state handling, on a fake WebSocket.
import { env, TIME_ORIGIN } from "../lib/globals.mjs";
import { flush, TraceBuilder, VirtualClock } from "../lib/trace.mjs";

const DESCRIPTION = [
  "RoomConnection (web/src/roomclient.ts) on a fake WebSocket and a virtual clock (timers: lib/trace.mjs semantics;",
  "the client clock for `time` replies is " + TIME_ORIGIN + " + now). Each scenario constructs",
  "`new RoomConnection(setup.room, setup.mode, events, setup.windowId)`. Sockets are numbered from 1 in the order the",
  "connection opens them (`wss://tt.example/ws`); a socket only takes `send` while open, and a close() the client makes",
  "is delivered as the socket's close event at the end of the same op. Ops: connect; open {socket}; message {socket,",
  "data} (data as JSON text); raw {socket, text} (text as is); serverClose {socket}; advanceTo {t}; request {call, msg}",
  "(`request(msg)`; its outcome shows up in `settled` of the op where it settles, as {call, ok, ack} or {call, ok,",
  "error {status, code, message}}); send {msg} (out.result); sendTime {t0}; claimSound; reportMuted {muted}; reconnect;",
  "stop. Every op's",
  "out: sent [{socket, msg}] (parsed), events (state: a copy of the state passed; connection {connected}; kicked",
  "{reason, final}; request; identity; time {t0, ts, t1}; ingest; sound {holder, muted?}; soundMute {muted}), opened [{socket, url}], closed",
  "[socket ids the client closed], timers [delays of the timers set], settled, joined, and progress [{call, stage,",
  "text}] for request.progress. `positionAt` calls the function; `soundWindowId` calls it with a store holding",
  "`stored` under tt.windowId (out: the id when it was taken from the store, else {generated, stored}).",
].join(" ");

export async function record(web) {
  const rc = await web("roomclient");
  const tb = new TraceBuilder("roomclient", "web/src/roomclient.ts", DESCRIPTION);

  // --- pure functions --------------------------------------------------------------------------
  const pos = [];
  for (const state of ["playing", "paused", "idle", "stopped"]) {
    for (const [anchorServerMs, anchorPositionMs, serverNowMs] of [[10_000, 0, 10_000], [10_000, 2500, 13_000],
      [10_000, 0, 8000], [10_000, -1500, 10_000], [10_000, 70_000, 20_000.5]]) {
      pos.push({ timeline: { state, entryId: "e1", anchorServerMs, anchorPositionMs }, serverNowMs });
    }
  }
  tb.calls("positionAt", "positionAt", pos, (i) => rc.positionAt(i.timeline, i.serverNowMs));
  tb.calls("soundWindowId", "soundWindowId", [
    { stored: "0123456789abcdef0123456789abcdef" }, { stored: "abc_DEF-12" }, { stored: "short" }, { stored: "has space in it" },
    { stored: "x".repeat(65) }, { stored: "y".repeat(64) },
  ], (i) => {
    const store = { v: i.stored, getItem() { return this.v; }, setItem(k, v) { this.v = v; } };
    const id = rc.soundWindowId(store);
    return id === i.stored ? id : { generated: /^[0-9a-f]{32}$/.test(id), stored: store.v === id };
  });

  // --- the connection ----------------------------------------------------------------------------
  const scenario = async (name, setup, script) => {
    const clock = new VirtualClock(0);
    env.clock = clock;
    const sockets = [];
    let sent = [];
    let events = [];
    let opened = [];
    let closed = [];
    let settled = [];
    let progress = [];
    class FakeSocket {
      static OPEN = 1;
      constructor(url) {
        this.url = url;
        this.readyState = 0;
        this.id = sockets.length + 1;
        this.closeEventDue = false;
        sockets.push(this);
        opened.push({ socket: this.id, url });
      }
      send(text) {
        if (this.readyState !== 1) throw new Error("send on a socket that isn't open");
        sent.push({ socket: this.id, msg: JSON.parse(text) });
      }
      close() {
        if (this.readyState === 3) return;
        this.readyState = 3;
        closed.push(this.id);
        this.closeEventDue = true;
      }
    }
    globalThis.WebSocket = FakeSocket;
    const copy = (x) => (x === undefined ? undefined : JSON.parse(JSON.stringify(x)));
    const conn = new rc.RoomConnection(setup.room, setup.mode, {
      state: (s) => events.push({ type: "state", state: copy(s) }),
      connection: (connected) => events.push({ type: "connection", connected }),
      kicked: (reason, final) => events.push({ type: "kicked", reason, final }),
      request: (request) => events.push({ type: "request", request: copy(request) }),
      identity: (actor) => events.push({ type: "identity", actor: copy(actor) }),
      chooseGuestName: (generated) => Promise.resolve(generated),
      time: (t0, ts, t1) => events.push({ type: "time", t0, ts, t1 }),
      ingest: (items) => events.push({ type: "ingest", items: copy(items) }),
      sound: (holder, muted) => events.push(muted === undefined ? { type: "sound", holder } : { type: "sound", holder, muted }),
      soundMute: (muted) => events.push({ type: "soundMute", muted }),
    }, setup.windowId);
    const step = tb.scenario(name, setup);
    const sock = (id) => {
      const s = sockets[id - 1];
      if (s === undefined) throw new Error(name + ": no socket " + id);
      return s;
    };
    const deliverCloses = async () => {
      for (;;) {
        const s = sockets.find((x) => x.closeEventDue);
        if (s === undefined) return;
        s.closeEventDue = false;
        s.onclose?.({});
        await flush();
      }
    };
    for (const a of script) {
      let out = {};
      switch (a.op) {
        case "connect": conn.connect(); break;
        case "open": { const s = sock(a.socket); s.readyState = 1; s.onopen?.({}); break; }
        case "message": sock(a.socket).onmessage?.({ data: JSON.stringify(a.data) }); break;
        case "raw": sock(a.socket).onmessage?.({ data: a.text }); break;
        case "serverClose": {
          const s = sock(a.socket);
          s.readyState = 3;
          s.onclose?.({});
          break;
        }
        case "advanceTo": clock.advanceTo(a.t); break;
        case "request": {
          const call = a.call;
          conn.request(a.msg, (stage, text) => progress.push({ call, stage, text })).then(
            (ack) => settled.push({ call, ok: true, ack: copy(ack) }),
            (e) => settled.push({ call, ok: false, error: { status: e.status, code: e.code, message: e.message } }));
          break;
        }
        case "send": out.result = conn.send(a.msg); break;
        case "sendTime": out.result = conn.sendTime(a.t0); break;
        case "claimSound": conn.claimSound(); break;
        case "reportMuted": conn.reportMuted(a.muted); break;
        case "reconnect": conn.reconnect(); break;
        case "stop": conn.stop(); break;
        default: throw new Error("unknown op " + a.op);
      }
      await flush();
      await deliverCloses();
      await flush();
      const input = { ...a };
      delete input.op;
      step(a.op, input, { ...out, sent, events, opened, closed, timers: clock.takeScheduled().map((x) => x.delayMs), settled,
        progress, joined: conn.joined });
      sent = [];
      events = [];
      opened = [];
      closed = [];
      settled = [];
      progress = [];
    }
  };

  const actor = { kind: "user", id: "u-alice", name: "Alice", isGuest: false };
  const bob = { kind: "user", id: "u-bob", name: "Bob", isGuest: false };
  const item = (id, extra = {}) => ({ id, kind: "audio", title: "Song " + id, artist: "Artist", durationMs: 180_000, status: "ready",
    audioUrl: "/api/items/" + id + "/media/audio.m4a", ...extra });
  const waiting = (entryId, itemId, extra = {}) => ({ entryId, status: "ready", item: item(itemId), addedBy: actor, addedAt: 1000,
    section: "manual", votes: 0, pinned: false, yourVote: 0, ...extra });
  const you = { role: "owner", identified: true, canVote: true, canRequest: true, canUpload: true, canYoutube: true, canSkip: true,
    canModerate: true, canRequestLibrary: true };
  const room = { id: "r-1", slug: "testroom", name: "Test Room", visibility: "public", controlMode: "vote", ownerId: "u-alice",
    settings: { libraryRequests: true, allowDownvotes: false, voteSkipThreshold: 0.5, audioOnly: false }, you };
  const fullState = (version, extra = {}) => ({
    type: "state", version, room,
    timeline: { state: "playing", entryId: "e1", anchorServerMs: 1_800_000_000_000, anchorPositionMs: 0 },
    current: { entryId: "e1", status: "ready", item: item("i1"), addedBy: actor, addedAt: 900 },
    queue: [waiting("e2", "i2"), waiting("e3", "i3", { section: "autoplay" })],
    suggestions: [waiting("s1", "i9", { votes: 1 })],
    history: [{ entryId: "e0", state: "played", item: item("i0"), addedBy: actor, via: "library", playedAt: 500 }],
    presence: { listening: 1, remote: 0, anonymous: 0, people: [{ actor, mode: "listen" }] },
    outputs: [{ kind: "rtmp", status: "connected", estimatedDelayMs: 5000 }],
    ...extra,
  });
  const ack = (rid, extra = {}) => ({ type: "ack", rid, ...extra });

  await scenario("join, state and deltas", { room: "testroom", mode: "listen", windowId: "0123456789abcdef0123456789abcdef" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: { type: "identity", actor } },
    { op: "message", socket: 1, data: fullState(5) },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "sound", holder: true } },
    { op: "message", socket: 1, data: { type: "timeline", version: 6,
      timeline: { state: "playing", entryId: "e2", anchorServerMs: 1_800_000_180_000, anchorPositionMs: 0 },
      current: { entryId: "e2", status: "ready", item: item("i2"), addedBy: actor, addedAt: 1000 },
      skipVotes: { entryId: "e2", votes: 1, needed: 2 } } },
    { op: "message", socket: 1, data: { type: "presence", version: 7,
      presence: { listening: 2, remote: 1, anonymous: 1, people: [{ actor, mode: "listen" }, { actor: bob, mode: "remote" }] } } },
    { op: "message", socket: 1, data: { type: "queue", version: 8, removed: ["e2"],
      upsert: [waiting("e4", "i4", { addedBy: bob }), waiting("s1", "i9", { votes: 2 })],
      order: ["e3", "s1", "e4"], suggestionOrder: [],
      timeline: { state: "paused", entryId: "e2", anchorServerMs: 1_800_000_190_000, anchorPositionMs: 10_000 },
      current: { entryId: "e2", status: "ready", item: item("i2"), addedBy: actor, addedAt: 1000 } } },
    { op: "message", socket: 1, data: { type: "queue", version: 9, removed: [], upsert: [], order: ["e4", "e3", "missing"],
      suggestionOrder: ["s1"],
      timeline: { state: "playing", entryId: "e2", anchorServerMs: 1_800_000_200_000, anchorPositionMs: 10_000 },
      current: { entryId: "e2", status: "ready", item: item("i2"), addedBy: actor, addedAt: 1000 },
      history: [{ entryId: "e1", state: "skipped", item: item("i1"), via: "library", playedAt: 1_800_000_180_000 }],
      skipVotes: { entryId: "e2", votes: 0, needed: 2 }, presence: { listening: 3, remote: 0, anonymous: 0 } } },
    { op: "message", socket: 1, data: { type: "presence", version: 9, presence: { listening: 9, remote: 9, anonymous: 9 } } },
    { op: "message", socket: 1, data: { type: "presence", version: 11, presence: { listening: 9, remote: 9, anonymous: 9 } } },
    { op: "message", socket: 1, data: fullState(11) },
    { op: "message", socket: 1, data: { type: "output.status", kind: "ts", status: "ready", estimatedDelayMs: 2100 } },
    { op: "message", socket: 1, data: { type: "output.status", kind: "rtmp", status: "retrying", detail: "Connection refused" } },
    { op: "message", socket: 1, data: { type: "output.status", kind: "rtmp", status: "off" } },
    { op: "message", socket: 1, data: { type: "output.status", kind: "hls" } },
    { op: "message", socket: 1, data: { type: "ingest", items: { i5: { stage: "downloading", percent: 40 } } } },
    { op: "message", socket: 1, data: { type: "ingest", items: null } },
    { op: "advanceTo", t: 1234.5 },
    { op: "message", socket: 1, data: { type: "time", t0: TIME_ORIGIN + 1200, ts: TIME_ORIGIN + 51_234 } },
    { op: "message", socket: 1, data: { type: "time", t0: "x", ts: 5 } },
    { op: "message", socket: 1, data: { type: "request.new", request: { entryId: "e9", item: item("i9"), by: bob, via: "youtube" } } },
    { op: "message", socket: 1, data: { type: "some.future.message", version: 12 } },
    { op: "raw", socket: 1, text: "{not json" },
    { op: "raw", socket: 1, text: "null" },
    { op: "raw", socket: 1, text: "42" },
    { op: "message", socket: 1, data: { type: "ack", rid: 99 } },
    { op: "message", socket: 1, data: { type: "timeline", version: 12,
      timeline: { state: "idle", anchorServerMs: 1_800_000_300_000, anchorPositionMs: 0 } } },
    { op: "sendTime", t0: 4242 },
    { op: "send", msg: { type: "sync" } },
  ]);

  await scenario("deltas before the first state are dropped", { room: "testroom", mode: "remote" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: { type: "presence", version: 2, presence: { listening: 1, remote: 0, anonymous: 0 } } },
    { op: "message", socket: 1, data: { type: "output.status", kind: "ts", status: "ready" } },
    { op: "message", socket: 1, data: fullState(1, { outputs: undefined, suggestions: [] }) },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "output.status", kind: "mp3", status: "ready" } },
    { op: "message", socket: 1, data: { type: "output.status", kind: "rtmp", status: "connecting", estimatedDelayMs: 4500 } },
    { op: "message", socket: 1, data: { type: "presence", version: 2, presence: { listening: 0, remote: 1, anonymous: 0 } } },
  ]);

  await scenario("requests: ack, error, progress, lost connection", { room: "r-1", mode: "listen", windowId: "w-1234567890" }, [
    { op: "request", call: 1, msg: { type: "vote", entryId: "e2", value: 1 } },
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: fullState(3) },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: ack(2) },
    { op: "request", call: 2, msg: { type: "queue.add", url: "https://example.com/watch?v=abc" } },
    { op: "request", call: 3, msg: { type: "vote", entryId: "e2", value: 1 } },
    { op: "message", socket: 1, data: { type: "request.progress", rid: 3, stage: "lookup", text: "Looking it up" } },
    { op: "message", socket: 1, data: { type: "request.progress", rid: 77, stage: "lookup", text: "not ours" } },
    { op: "message", socket: 1, data: { type: "error", rid: 4, status: 403, code: "forbidden", message: "You can't vote here." } },
    { op: "message", socket: 1, data: { type: "error", rid: 4, status: 403, code: "forbidden", message: "again" } },
    { op: "message", socket: 1, data: { type: "request.progress", rid: 3, stage: "download", text: "Downloading" } },
    { op: "message", socket: 1, data: { type: "ack", rid: 3, entryId: "e7" } },
    { op: "request", call: 7, msg: { type: "queue.add", itemId: "i7" } },
    { op: "request", call: 4, msg: { type: "skip" } },
    { op: "request", call: 5, msg: { type: "pause" } },
    { op: "message", socket: 1, data: { type: "error", rid: 5 } },
    { op: "serverClose", socket: 1 },
    { op: "request", call: 6, msg: { type: "play" } },
    { op: "send", msg: { type: "sync" } },
  ]);

  const reconnectScript = [{ op: "connect" }, { op: "open", socket: 1 }, { op: "message", socket: 1, data: fullState(1) },
    { op: "message", socket: 1, data: ack(1) }, { op: "serverClose", socket: 1 }];
  let t = 0;
  for (let k = 2; k <= 7; k++) {
    t += [500, 1000, 2000, 5000, 10000, 10000][k - 2];
    reconnectScript.push({ op: "advanceTo", t: t - 1 }, { op: "advanceTo", t }, { op: "serverClose", socket: k });
  }
  t += 10000;
  reconnectScript.push({ op: "advanceTo", t }, { op: "open", socket: 8 }, { op: "message", socket: 8, data: fullState(4) },
    { op: "message", socket: 8, data: ack(2) }, { op: "serverClose", socket: 8 }, { op: "advanceTo", t: t + 500 },
    { op: "open", socket: 9 }, { op: "serverClose", socket: 9 }, { op: "advanceTo", t: t + 1500 }, { op: "stop" },
    { op: "advanceTo", t: t + 100_000 }, { op: "connect" });
  await scenario("reconnect delays and rejoin", { room: "testroom", mode: "listen", windowId: "abcdefgh" }, reconnectScript);

  await scenario("join refused: gone, forbidden, or another error", { room: "gone", mode: "listen" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: { type: "error", rid: 1, status: 500, code: "internal", message: "Try again" } },
    { op: "advanceTo", t: 500 },
    { op: "open", socket: 2 },
    { op: "message", socket: 2, data: { type: "error", rid: 2, status: 404, code: "not_found", message: "No such room" } },
    { op: "advanceTo", t: 60_000 },
    { op: "connect" },
  ]);
  await scenario("join refused with 403", { room: "private", mode: "remote" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: { type: "error", rid: 1, status: 403, code: "banned", message: "You are banned." } },
  ]);

  await scenario("kicked: room_closed rejoins, session_ended stops", { room: "testroom", mode: "listen", windowId: "0123456789abcdef" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: fullState(1) },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "kicked", reason: "room_closed" } },
    { op: "message", socket: 1, data: { type: "presence", version: 2, presence: { listening: 1, remote: 0, anonymous: 0 } } },
    { op: "message", socket: 1, data: fullState(1) },
    { op: "message", socket: 1, data: ack(2) },
    { op: "message", socket: 1, data: { type: "kicked", reason: "room_closed" } },
    { op: "message", socket: 1, data: { type: "error", rid: 3, status: 404, code: "not_found", message: "Gone" } },
    { op: "advanceTo", t: 500 },
    { op: "open", socket: 2 },
    { op: "message", socket: 2, data: fullState(1) },
    { op: "message", socket: 2, data: ack(4) },
    { op: "message", socket: 2, data: { type: "kicked", reason: "session_ended" } },
    { op: "advanceTo", t: 100_000 },
  ]);
  await scenario("kicked without a reason", { room: "testroom", mode: "listen" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "kicked" } },
  ]);

  await scenario("sound: claim before connecting, claim races, release", { room: "testroom", mode: "listen", windowId: "0123456789abcdef" }, [
    { op: "claimSound" },
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: fullState(1) },
    { op: "message", socket: 1, data: { type: "sound", holder: false } },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "sound", holder: false } },
    { op: "message", socket: 1, data: { type: "sound", holder: true } },
    { op: "message", socket: 1, data: { type: "sound.released" } },
    { op: "message", socket: 1, data: { type: "sound", holder: false } },
    { op: "claimSound" },
    { op: "message", socket: 1, data: { type: "sound.released" } },
    { op: "serverClose", socket: 1 },
    { op: "advanceTo", t: 500 },
    { op: "open", socket: 2 },
    { op: "message", socket: 2, data: ack(2) },
    { op: "message", socket: 2, data: { type: "sound", holder: "yes" } },
    { op: "message", socket: 2, data: { type: "sound", holder: true } },
    { op: "serverClose", socket: 2 },
    { op: "advanceTo", t: 1000 },
    { op: "open", socket: 3 },
    { op: "message", socket: 3, data: ack(3) },
  ]);
  await scenario("sound: the holder's mute (sound.muted, sound {muted}, sound.mute)", { room: "testroom", mode: "listen", windowId: "0123456789abcdef" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "sound", holder: false, muted: true } },
    { op: "message", socket: 1, data: { type: "sound", holder: false, muted: false } },
    { op: "message", socket: 1, data: { type: "sound", holder: false, muted: "yes" } },
    { op: "message", socket: 1, data: { type: "sound", holder: false } },
    { op: "message", socket: 1, data: { type: "sound", holder: true } },
    { op: "reportMuted", muted: true },
    { op: "message", socket: 1, data: { type: "ack", rid: 2 } },
    { op: "message", socket: 1, data: { type: "sound.mute", muted: false } },
    { op: "message", socket: 1, data: { type: "sound.mute", muted: "no" } },
    { op: "message", socket: 1, data: { type: "sound.mute" } },
    { op: "request", call: 1, msg: { type: "sound.mute", muted: true } },
    { op: "message", socket: 1, data: { type: "error", rid: 3, status: 409, code: "no_window", message: "No window" } },
    { op: "serverClose", socket: 1 },
    { op: "reportMuted", muted: false },
  ]);
  await scenario("sound mute without a window id", { room: "testroom", mode: "listen" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: ack(1) },
    { op: "reportMuted", muted: true },
  ]);
  await scenario("sound without a window id", { room: "testroom", mode: "listen" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "claimSound" },
    { op: "message", socket: 1, data: ack(1) },
    { op: "message", socket: 1, data: { type: "sound", holder: true } },
  ]);

  await scenario("reconnect(): a new socket at once", { room: "testroom", mode: "listen", windowId: "0123456789abcdef" }, [
    { op: "connect" },
    { op: "open", socket: 1 },
    { op: "message", socket: 1, data: ack(1) },
    { op: "request", call: 1, msg: { type: "next" } },
    { op: "serverClose", socket: 1 },
    { op: "reconnect" },
    { op: "open", socket: 2 },
    { op: "message", socket: 2, data: ack(3) },
    { op: "advanceTo", t: 10_000 },
    { op: "request", call: 2, msg: { type: "next" } },
    { op: "reconnect" },
    { op: "serverClose", socket: 2 },
    { op: "advanceTo", t: 20_000 },
    { op: "stop" },
    { op: "reconnect" },
  ]);
  globalThis.WebSocket = class { static OPEN = 1; };
  return tb.trace;
}
