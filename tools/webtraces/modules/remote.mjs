// remote.ts: requests-only mode's decisions (output delay, nudge) and DelayedTimeline.
import { rng, TraceBuilder } from "../lib/trace.mjs";

const DESCRIPTION = [
  "web/src/remote.ts. Pure-function scenarios: the op is the function, `in` its named arguments (absent: undefined),",
  "`out` its result. `constants` lists the exported constants. DelayedTimeline scenarios start with an empty",
  "`new DelayedTimeline()`; ops: push {timeline, value, receivedAt} (out: size after), atTime {t} (out: the result,",
  "or null for undefined), clear (out: size after).",
].join(" ");

export async function record(web) {
  const m = await web("remote");
  const tb = new TraceBuilder("remote", "web/src/remote.ts", DESCRIPTION);
  tb.scenario("constants")("constants", {}, {
    OUTPUT_PREFERENCE: m.OUTPUT_PREFERENCE, DEFAULT_DELAYS_MS: m.DEFAULT_DELAYS_MS, MAX_DELAY_MS: m.MAX_DELAY_MS,
    NUDGE_STEP_MS: m.NUDGE_STEP_MS,
  });
  const modes = [undefined, null, "", "remote", "listen", "other", "REMOTE"];
  const choose = [];
  for (const fromUrl of modes) for (const stored of modes) choose.push({ fromUrl, stored });
  tb.calls("chooseMode", "chooseMode", choose, (i) => m.chooseMode(i.fromUrl, i.stored));
  tb.calls("forcedRequestsOnly", "forcedRequestsOnly", [
    {}, { settings: {} }, { settings: { requestsOnly: true } }, { settings: { requestsOnly: false } },
    { settings: { requestsOnly: "true" } }, { settings: { requestsOnly: 1 } },
  ], (i) => m.forcedRequestsOnly(i.settings));
  tb.calls("effectiveMode", "effectiveMode", [
    { chosen: "listen", forced: false }, { chosen: "listen", forced: true },
    { chosen: "remote", forced: false }, { chosen: "remote", forced: true },
  ], (i) => m.effectiveMode(i.chosen, i.forced));
  tb.calls("modeLabel", "modeLabel", [{ mode: "listen" }, { mode: "remote" }], (i) => m.modeLabel(i.mode));
  tb.calls("modeKey", "modeKey", [{ roomId: "01a2238a-64f7-7380-baa7-a4d1b78a3e33" }, { roomId: "" }], (i) => m.modeKey(i.roomId));
  tb.calls("nudgeKey", "nudgeKey", [{ roomId: "01a2238a-64f7-7380-baa7-a4d1b78a3e33" }, { roomId: "" }], (i) => m.nudgeKey(i.roomId));

  const settingsDelays = { estimatedDelayMs: { rtmp: 7000, ts: 2500, hls: 9000, mp3: 3500 } };
  tb.calls("outputDelay", "outputDelay", [
    {},
    { outputs: [] },
    { outputs: [], settings: settingsDelays },
    { outputs: [{ kind: "ts", status: "ready" }] },
    { outputs: [{ kind: "ts", status: "ready" }], settings: settingsDelays },
    { outputs: [{ kind: "ts", status: "ready", estimatedDelayMs: 1800 }], settings: settingsDelays },
    { outputs: [{ kind: "mp3", status: "ready" }, { kind: "hls", status: "ready" }, { kind: "ts", status: "ready" }] },
    { outputs: [{ kind: "rtmp", status: "error" }, { kind: "hls", status: "ready" }] },
    { outputs: [{ kind: "rtmp", status: "connecting" }, { kind: "hls", status: "ready" }] },
    { outputs: [{ kind: "rtmp", status: "retrying", estimatedDelayMs: 6100 }, { kind: "ts", status: "ready" }] },
    { outputs: [{ kind: "rtmp", status: "error" }, { kind: "mp3", status: "error" }] },
    { outputs: [{ kind: "rtmp", status: "off" }, { kind: "ts", status: "stopped" }, { kind: "hls", status: "disabled" }] },
    { outputs: [{ kind: "hls" }] },
    { outputs: [{ kind: "weird", status: "ready" }] },
    { outputs: [{ kind: "weird", status: "ready" }, { kind: "mp3", status: "ready" }] },
    { outputs: [{ kind: "ts", status: "ready", estimatedDelayMs: -1 }] },
    { outputs: [{ kind: "ts", status: "ready", estimatedDelayMs: 120001 }], settings: { estimatedDelayMs: { ts: 120000 } } },
    { outputs: [{ kind: "ts", status: "ready", estimatedDelayMs: 120000 }] },
    { outputs: [{ kind: "ts", status: "ready" }], settings: { estimatedDelayMs: { ts: "3000" } } },
    { outputs: [{ kind: "ts", status: "ready" }], settings: { estimatedDelayMs: { ts: 0 } } },
    { outputs: [{ kind: 5, status: "ready" }, { kind: "hls", status: "ready" }] },
    { outputs: [{ kind: "hls", status: "ready" }], settings: { estimatedDelayMs: "x" } },
  ], (i) => m.outputDelay(i.outputs, i.settings));
  tb.calls("parseNudge", "parseNudge", [
    {}, { stored: null }, { stored: "" }, { stored: "500" }, { stored: "-1500" }, { stored: "740" }, { stored: "760" },
    { stored: "-250" }, { stored: "-750" }, { stored: "abc" }, { stored: "1e3" }, { stored: "999999" }, { stored: "-999999" },
    { stored: "Infinity" }, { stored: " 1000 " }, { stored: "0x10" },
  ], (i) => m.parseNudge(i.stored));
  tb.calls("clampNudge", "clampNudge", [0, 249, 250, 251, -250, -251, 1234, -1234, 120000, 120250, -130000, 0.4, 750]
    .map((n) => ({ n })), (i) => m.clampNudge(i.n));
  const steps = [];
  for (const outputDelayMs of [0, 2000, 5000, 119500, 120000]) {
    for (const nudge of [0, 500, -500, -2000, 115000, -120000]) {
      for (const direction of [1, -1]) steps.push({ nudge, direction, outputDelayMs });
    }
  }
  tb.calls("stepNudge", "stepNudge", steps, (i) => m.stepNudge(i.nudge, i.direction, i.outputDelayMs));
  tb.calls("effectiveDelay", "effectiveDelay", [
    { outputDelayMs: 5000, nudge: 0 }, { outputDelayMs: 5000, nudge: -6000 }, { outputDelayMs: 119000, nudge: 2000 },
    { outputDelayMs: 2000, nudge: 1500 }, { outputDelayMs: 0, nudge: 0 },
  ], (i) => m.effectiveDelay(i.outputDelayMs, i.nudge));
  tb.calls("formatSeconds", "formatSeconds", [
    { ms: 5000 }, { ms: 500, signed: true }, { ms: -1000, signed: true }, { ms: -1000 }, { ms: 0, signed: true },
    { ms: 0 }, { ms: 1234 }, { ms: 1250 }, { ms: 1350 }, { ms: 120000, signed: true }, { ms: 49 }, { ms: 50 }, { ms: -50 },
  ], (i) => m.formatSeconds(i.ms, i.signed));

  const delayed = (name, ops) => {
    const d = new m.DelayedTimeline();
    const step = tb.scenario(name);
    for (const o of ops) {
      if (o.op === "push") {
        d.push(o.timeline, o.value, o.receivedAt);
        step("push", { timeline: o.timeline, value: o.value, receivedAt: o.receivedAt }, { size: d.size });
      } else if (o.op === "atTime") {
        step("atTime", { t: o.t }, d.atTime(o.t) ?? null);
      } else {
        d.clear();
        step("clear", {}, { size: d.size });
      }
    }
  };
  const tl = (state, entryId, anchorServerMs, anchorPositionMs) => ({ state, entryId, anchorServerMs, anchorPositionMs });
  delayed("DelayedTimeline basics", [
    { op: "atTime", t: 1000 },
    { op: "push", timeline: tl("playing", "e1", 9000, 0), value: "e1", receivedAt: 10_000 },
    { op: "atTime", t: -5000 },
    { op: "atTime", t: 10_000 },
    { op: "push", timeline: tl("playing", "e1", 9000, 0), value: "e1-ready", receivedAt: 11_000 },
    { op: "atTime", t: 10_500 },
    { op: "push", timeline: tl("playing", "e2", 19_500, 0), value: "e2", receivedAt: 20_000 },
    { op: "atTime", t: 19_499 },
    { op: "atTime", t: 19_500 },
    { op: "push", timeline: tl("paused", "e2", 25_000, 5500), value: "e2", receivedAt: 25_100 },
    { op: "push", timeline: tl("playing", "e3", 31_000, 0), value: "e3", receivedAt: 30_000 },
    { op: "atTime", t: 30_000 },
    { op: "atTime", t: 30_999 },
    { op: "push", timeline: tl("playing", "e4", 10_000, 0), value: "e4", receivedAt: 40_000 },
    { op: "atTime", t: 39_999 },
    { op: "atTime", t: 40_000 },
    { op: "push", timeline: tl("playing", "e5", 35_000, 0), value: "e5", receivedAt: 41_000 },
    { op: "atTime", t: 40_500 },
    { op: "atTime", t: 41_000 },
    { op: "push", timeline: tl("idle", undefined, 50_000, 0), value: null, receivedAt: 50_000 },
    { op: "atTime", t: 60_000 },
    { op: "clear" },
    { op: "atTime", t: 60_000 },
  ]);
  const r = rng(11);
  const ops = [];
  let t = 100_000;
  for (let i = 0; i < 120; i++) {
    t += Math.round(r() * 8000);
    const lag = Math.round(r() * 14_000) - 2000;
    ops.push({ op: "push", timeline: tl(r() < 0.8 ? "playing" : "paused", "e" + i, t - lag, Math.round(r() * 3000)),
      value: { n: i }, receivedAt: t });
    if (i % 5 === 0) ops.push({ op: "atTime", t: t - Math.round(r() * 160_000) });
    if (i % 7 === 0) ops.push({ op: "atTime", t: t - 5000 });
  }
  delayed("DelayedTimeline over half an hour (pruning)", ops);
  return tb.trace;
}
