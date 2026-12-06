// listensync.ts: the sync loop's decisions, without an element (the element-level behaviour is in
// the listenplayer trace).
import { rng, round3, TraceBuilder } from "../lib/trace.mjs";

const DESCRIPTION = [
  "web/src/listensync.ts. `constants` lists the exported constants. Pure-function scenarios: the op is the function,",
  "`in` its named arguments (absent: undefined; chooseSource's canPlay is `playableTypes.includes(type)`, maxGainDb",
  "absent: +Infinity), `out` its result (null for undefined). Class scenarios construct the class with setup's",
  "arguments, then each step calls the op's method with `in`, and `out` holds its result plus the object's state after",
  "it. DriftController (setup.mode): decide {now, driftMs} / landed {driftMs, info} / reset; state rate, cooldownMs,",
  "converged, seekBandMs. SeekLanding (setup at, why, leadMs, learn): sample {now, driftMs}; state seekedAt.",
  "SeekLead (setup initialMs): landed {driftMs} / guess {driftMs}; state ms, samples. SeekGuard (setup max, windowMs;",
  "absent: defaults): hardSeek {now} / reset. SwitchGate (setup now, steadyMs; absent: default): sample {now, driftMs}.",
  "effectiveState {state, serverNowMs}: out {timeline, current (entry id), queue (entry ids), skipVotes}.",
].join(" ");

export async function record(web) {
  const m = await web("listensync");
  const tb = new TraceBuilder("listensync", "web/src/listensync.ts", DESCRIPTION);
  const constants = {};
  for (const [k, v] of Object.entries(m)) if (typeof v === "number") constants[k] = v;
  tb.scenario("constants")("constants", {}, constants);

  const hints = [];
  for (let bits = 0; bits < 16; bits++) {
    for (const override of [undefined, null, "rate", "seek", "other"]) {
      hints.push({ hints: { preservesPitch: (bits & 1) !== 0, webkitPreservesPitch: (bits & 2) !== 0,
        mozPreservesPitch: (bits & 4) !== 0, webkitPlaybackTarget: (bits & 8) !== 0 }, override });
    }
  }
  tb.calls("syncModeFor", "syncModeFor", hints, (i) => m.syncModeFor(i.hints, i.override));

  const until = [];
  for (const state of ["playing", "paused", "idle", "buffering"]) {
    for (const [anchorServerMs, anchorPositionMs, serverNowMs] of [[10_000, 0, 10_000], [10_000, 0, 9000], [10_000, -500, 10_200],
      [10_000, 0, 12_000], [10_000, 3000, 9000], [10_000, -4000, 10_000], [10_000, 0, 9999.5]]) {
      until.push({ timeline: { state, anchorServerMs, anchorPositionMs }, serverNowMs });
    }
  }
  tb.calls("msUntilStart", "msUntilStart", until, (i) => m.msUntilStart(i.timeline, i.serverNowMs));
  tb.calls("inEndGuard", "inEndGuard", [
    { targetMs: 58_000, leadMs: 0, endMs: 60_000 }, { targetMs: 59_000, leadMs: 0, endMs: 60_000 },
    { targetMs: 58_999, leadMs: 0, endMs: 60_000 }, { targetMs: 58_500, leadMs: 600, endMs: 60_000 },
    { targetMs: 58_500, leadMs: -600, endMs: 60_000 }, { targetMs: 58_500, leadMs: NaN, endMs: 60_000 },
    { targetMs: 59_500, leadMs: 0 }, { targetMs: 59_500, leadMs: 0, endMs: NaN }, { targetMs: 59_500, leadMs: 0, endMs: 0 },
    { targetMs: 59_500, leadMs: 0, endMs: -1 }, { targetMs: 1e9, leadMs: 0, endMs: Infinity },
    { targetMs: 500, leadMs: 0, endMs: 800 },
  ], (i) => m.inEndGuard(i.targetMs, i.leadMs, i.endMs));
  tb.calls("dbToGain", "dbToGain", [{}, { db: null }, { db: 0 }, { db: 6 }, { db: -6 }, { db: -20 }, { db: 3.5 },
    { db: NaN }, { db: Infinity }, { db: -120 }], (i) => round3e(m.dbToGain(i.db)));

  const base = "/api/items/i1/media/";
  const itemVariants = [
    { kind: "audio", audioUrl: base + "audio.m4a" },
    { kind: "audio", audioUrl: base + "audio.m4a", originalUrl: base + "original", originalType: "audio/mpeg", originalGainDb: -3.2 },
    { kind: "audio", audioUrl: base + "audio.m4a", originalUrl: base + "original", originalType: "audio/flac", originalGainDb: 2.5 },
    { kind: "audio", audioUrl: base + "audio.m4a", originalUrl: base + "original" },
    { kind: "audio", originalUrl: base + "original", originalType: "audio/mpeg", originalGainDb: 4 },
    { kind: "audio" },
    { kind: "video", videoUrl: base + "mezz.mp4", audioUrl: base + "audio.m4a" },
    { kind: "video", videoUrl: base + "mezz.mp4", audioUrl: base + "audio.m4a", presentAsAudio: true },
    { kind: "video", audioUrl: base + "audio.m4a" },
    { kind: "video", videoUrl: base + "mezz.mp4" },
    { kind: "video", videoUrl: base + "mezz.mp4", audioUrl: base + "audio.m4a", originalUrl: base + "original", originalType: "video/mp4" },
  ];
  const sources = [];
  for (const item of itemVariants) {
    for (const playableTypes of [["audio/mpeg", "video/mp4"], []]) {
      for (const avoidOriginal of [false, true]) {
        for (const audioOnly of [false, true]) {
          for (const maxGainDb of [undefined, 0]) sources.push({ item, playableTypes, avoidOriginal, audioOnly, maxGainDb });
        }
      }
    }
  }
  tb.calls("chooseSource", "chooseSource", sources,
    (i) => m.chooseSource(i.item, (t) => i.playableTypes.includes(t), i.avoidOriginal, i.audioOnly, i.maxGainDb) ?? null);

  const entry = (entryId, status, itemStatus) => ({ entryId, status, item: { id: "i-" + entryId, status: itemStatus },
    addedAt: 0, votes: 0, pinned: false, yourVote: 0 });
  // Only states with a plan (timeline.next) or an idle room: without one the web preloads nothing,
  // while the app keeps the first ready queue entry for older servers (tested in ListenSyncTest).
  const playingTl = (next) => ({ state: "playing", entryId: "e1", anchorServerMs: 0, anchorPositionMs: 0, next });
  const plan = (entryId, committed = false) => ({ entryId, startsAtServerMs: 60_000, committed });
  const queue = [entry("e2", "processing", "processing"), entry("e3", "failed", "failed"), entry("e4", "ready", "ready"),
    entry("e5", "ready", "ready"), entry("e6", "ready", "processing")];
  tb.calls("nextToPreload", "nextToPreload", [
    { state: { queue: [], timeline: { state: "idle", anchorServerMs: 0, anchorPositionMs: 0 } } },
    { state: { queue: [entry("e2", "ready", "ready")], current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e2")) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e5", true)) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e4")) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e2")) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e3")) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e6")) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("x")) } },
    { state: { queue, current: entry("e1", "ready", "ready"), timeline: playingTl(plan("e1")) } },
  ], (i) => m.nextToPreload(i.state) ?? null);

  // effectiveState / msUntilPlannedNext (docs/rooms.md#planned-next). The out of effectiveState is the
  // part a player follows: the timeline, the current entry's id, the queue's ids and the skip votes.
  const eff = (st) => ({ timeline: st.timeline, current: st.current?.entryId ?? null,
    queue: st.queue.map((e) => e.entryId), skipVotes: st.skipVotes ?? null });
  const pe = (id) => ({ ...entry(id, "ready", "ready"), item: { id: "i-" + id, status: "ready", durationMs: 60_000 } });
  const planned = (tl, extra = {}) => ({ version: 7, current: pe("c"), queue: [pe("n"), pe("m")], suggestions: [], history: [],
    skipVotes: { entryId: "c", votes: 1, needed: 2 }, timeline: tl, ...extra });
  const nextAt = (entryId, startsAtServerMs, committed = true) => ({ entryId, startsAtServerMs, committed });
  const tl = (state, next, anchorServerMs = 1_000, anchorPositionMs = 0) => ({ state, entryId: "c", anchorServerMs, anchorPositionMs, next });
  const effInputs = [];
  for (const serverNowMs of [0, 60_999, 61_000, 61_000.5, 62_500, 120_000]) {
    for (const st of [
      planned(tl("playing", nextAt("n", 61_000))),
      planned(tl("playing", nextAt("m", 61_000, false))),
      planned(tl("playing", nextAt("n", 61_000)), { queue: [pe("m")] }),
      planned(tl("playing", nextAt("c", 61_000))),
      planned(tl("paused", nextAt("n", 61_000))),
      planned(tl("idle", undefined)),
      planned(tl("playing", undefined)),
      planned(tl("playing", nextAt("n", 63_000), 3_000, 0)),
      planned(tl("playing", nextAt("n", 61_000), 1_000, 500), { skipVotes: undefined }),
    ]) effInputs.push({ state: st, serverNowMs });
  }
  tb.calls("effectiveState", "effectiveState", effInputs, (i) => eff(m.effectiveState(i.state, i.serverNowMs)));
  tb.calls("msUntilPlannedNext", "msUntilPlannedNext", effInputs, (i) => m.msUntilPlannedNext(i.state, i.serverNowMs) ?? null);
  tb.calls("shouldPreload", "shouldPreload", [0, 5000, 9999, 10_000, 10_001, 60_000, -100].map((remainingMs) => ({ remainingMs })),
    (i) => m.shouldPreload(i.remainingMs));

  // DriftController: scripted and random drift sequences in both modes.
  const drift = (name, mode, ops) => {
    const c = new m.DriftController(mode);
    const step = tb.scenario(name, { mode });
    const state = () => ({ rate: c.rate, cooldownMs: c.cooldownMs, converged: c.converged, seekBandMs: c.seekBandMs });
    for (const o of ops) {
      if (o.op === "decide") step("decide", { now: o.now, driftMs: o.driftMs }, { action: c.decide(o.now, o.driftMs), ...state() });
      else if (o.op === "landed") { c.landed(o.driftMs, o.info); step("landed", { driftMs: o.driftMs, info: o.info }, state()); }
      else { c.reset(); step("reset", {}, state()); }
    }
  };
  const seq = (start, drifts) => drifts.map((d, k) => ({ op: "decide", now: start + k * 250, driftMs: d }));
  drift("DriftController rate mode: nudges and hysteresis", "rate", [
    ...seq(0, [0, 30, 40, 41, 35, 20, 11, 10, 5, -20, -45, -30, -11, -10, 0, 350, 290, 100, 50, 12, -3, -301, -200, -12, 9]),
    ...seq(10_000, [760, 0, -751, 500, NaN, 45, Infinity, -46, 20]),
  ]);
  drift("DriftController rate mode: reseek after a bad landing", "rate", [
    { op: "decide", now: 0, driftMs: 900 },
    { op: "landed", driftMs: 200, info: { stable: true, delayMs: 100 } },
    { op: "decide", now: 1500, driftMs: 200 },
    { op: "landed", driftMs: -180, info: { stable: true, delayMs: 300 } },
    { op: "decide", now: 3000, driftMs: -180 },
    { op: "landed", driftMs: 160, info: { stable: false } },
    { op: "decide", now: 4500, driftMs: 160 },
    { op: "decide", now: 4750, driftMs: 160 },
    { op: "landed", driftMs: 5, info: {} },
    { op: "landed", driftMs: 400, info: { delayMs: NaN } },
    { op: "decide", now: 6000, driftMs: 100 },
    { op: "landed", driftMs: NaN, info: {} },
    { op: "reset" },
    { op: "decide", now: 7000, driftMs: 100 },
  ]);
  drift("DriftController seek mode: band, cooldown, scatter", "seek", [
    ...seq(0, [0, 59, 61, 61, 70]),
    { op: "landed", driftMs: 30, info: { stable: true, delayMs: 320 } },
    ...seq(2000, [70, 79, 81, 81]),
    { op: "landed", driftMs: 120, info: { stable: true, delayMs: 330 } },
    ...seq(5000, [90, 90]),
    { op: "landed", driftMs: 100, info: { stable: false, delayMs: 200 } },
    ...seq(8000, [100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100, 100]),
    { op: "landed", driftMs: 90, info: { stable: true, delayMs: 500 } },
    { op: "landed", driftMs: 95, info: { stable: false, delayMs: 520 } },
    { op: "landed", driftMs: 97, info: { stable: false, delayMs: 100 } },
    ...seq(20_000, [97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97, 97]),
    { op: "landed", driftMs: 10, info: { stable: true } },
    ...seq(40_000, [-800, 20]),
    { op: "reset" },
    ...seq(41_000, [65]),
  ]);
  for (const mode of ["rate", "seek"]) {
    const r = rng(mode === "rate" ? 21 : 22);
    const ops = [];
    let now = 0;
    let d = 0;
    for (let k = 0; k < 400; k++) {
      now += 200 + Math.round(r() * 100);
      d += (r() - 0.5) * 60;
      if (r() < 0.02) d += (r() - 0.5) * 2400;
      const x = r();
      if (x < 0.06) ops.push({ op: "landed", driftMs: round3(d), info: { stable: r() < 0.7, delayMs: r() < 0.5 ? round3(200 + r() * 200) : undefined } });
      else if (x < 0.07) ops.push({ op: "reset" });
      else ops.push({ op: "decide", now, driftMs: round3(d) });
      const last = ops[ops.length - 1];
      if (last.op === "decide" && Math.abs(d) > 750) d = (r() - 0.5) * 100;
    }
    drift("DriftController " + mode + " mode: random walk", mode, ops);
  }

  // SeekLanding.
  const landing = (name, setup, samples) => {
    const l = new m.SeekLanding(setup.at, setup.why, setup.leadMs, setup.learn);
    const step = tb.scenario(name, setup);
    for (const [now, driftMs] of samples) step("sample", { now, driftMs }, { result: l.sample(now, driftMs), seekedAt: l.seekedAt });
  };
  landing("SeekLanding settles stable", { at: 1000, why: "correct", leadMs: 300, learn: true },
    [[1300, -280], [1550, -250], [1800, -40], [2100, 12], [2150, 11], [2350, 13], [2560, 10], [2800, 14]]);
  landing("SeekLanding never at rest: median at 3 s", { at: 0, why: "hard", leadMs: 0, learn: false },
    [[100, 0], [900, 40], [1150, -10], [1400, 35], [1650, -20], [1900, 30], [2150, -30], [2400, 50], [2700, -40], [3100, 0], [3300, 1]]);
  landing("SeekLanding expires without seeked", { at: 0, why: "start", leadMs: 0, learn: true }, [[4001, 0], [4300, 0]]);
  landing("SeekLanding lost", { at: 0, why: "correct", leadMs: 100, learn: true }, [[300, 900], [500, -760], [600, NaN]]);
  landing("SeekLanding lost after seeked, then settles", { at: 0, why: "correct", leadMs: 100, learn: true },
    [[250, 10], [1100, 800], [1300, 5], [1500, 6], [1700, 7], [1710, 30], [1900, 6]]);
  landing("SeekLanding fewer samples than needed until 3 s", { at: 0, why: "resume", leadMs: 0, learn: false },
    [[200, 0], [3400, 25]]);

  // SeekLead.
  const lead = (name, initialMs, ops) => {
    const l = initialMs === undefined ? new m.SeekLead() : new m.SeekLead(initialMs);
    const step = tb.scenario(name, { initialMs });
    for (const [op, driftMs] of ops) {
      const res = op === "landed" ? l.landed(driftMs) : l.guess(driftMs);
      step(op, { driftMs }, { result: res, ms: l.ms, samples: l.samples });
    }
  };
  lead("SeekLead learns", undefined, [["landed", -300], ["landed", -40], ["landed", 20], ["landed", 1600], ["landed", NaN],
    ["landed", -1500], ["landed", -1500], ["landed", -1500], ["landed", 1500], ["landed", 1500], ["landed", 1500],
    ["landed", 1500], ["landed", 1500], ["guess", -100]]);
  lead("SeekLead guesses before the first sample", 50, [["guess", -400], ["guess", 1501], ["guess", 100], ["landed", -320],
    ["guess", -50], ["landed", 10]]);
  lead("SeekLead clamps guesses", undefined, [["guess", -1400], ["guess", -1400], ["guess", 1000], ["guess", 1000]]);

  // SeekGuard.
  const guard = (name, setup, ops) => {
    const g = setup.max === undefined ? new m.SeekGuard() : new m.SeekGuard(setup.max, setup.windowMs);
    const step = tb.scenario(name, setup);
    for (const [op, now] of ops) {
      if (op === "reset") { g.reset(); step("reset", {}, null); } else step("hardSeek", { now }, g.hardSeek(now));
    }
  };
  guard("SeekGuard defaults", {}, [["hardSeek", 0], ["hardSeek", 3000], ["hardSeek", 9999], ["hardSeek", 10_000],
    ["hardSeek", 13_000], ["hardSeek", 13_001], ["reset"], ["hardSeek", 13_002], ["hardSeek", 13_003], ["hardSeek", 13_004]]);
  guard("SeekGuard custom", { max: 1, windowMs: 1000 }, [["hardSeek", 0], ["hardSeek", 999], ["hardSeek", 1000], ["hardSeek", 1500]]);

  // SwitchGate.
  const gate = (name, setup, samples) => {
    const g = setup.steadyMs === undefined ? new m.SwitchGate(setup.now) : new m.SwitchGate(setup.now, setup.steadyMs);
    const step = tb.scenario(name, setup);
    for (const [now, driftMs] of samples) step("sample", { now, driftMs }, g.sample(now, driftMs));
  };
  gate("SwitchGate three steady ticks", { now: 0 }, [[0, undefined], [250, 300], [500, 30], [550, 20], [760, 10], [900, 5], [1000, -40]]);
  gate("SwitchGate reset by a drift or a stall", { now: 0 }, [[250, 10], [500, 10], [750, 41], [1000, 10], [1250, undefined],
    [1500, 10], [1750, 10], [2000, 10]]);
  gate("SwitchGate timeout while playing", { now: 1000 }, [[1250, 500], [3999, 500], [4000, undefined], [4000, 500]]);
  gate("SwitchGate seek-mode band", { now: 0, steadyMs: 60 }, [[200, 55], [400, -60], [600, 59]]);
  return tb.trace;
}

function round3e(x) {
  // dbToGain uses Math.pow: keep 12 significant digits so the port's pow may differ in the last bits.
  return Number.isFinite(x) ? Number(x.toPrecision(12)) : x;
}
