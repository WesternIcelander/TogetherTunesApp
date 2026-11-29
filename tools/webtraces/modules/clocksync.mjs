// clocksync.ts: `sample()`, and `ClockSync` rounds against a simulated network.
//
// The network lives only here: the trace carries the replies it produced as explicit `reply` steps,
// so the replay needs no network model, only the virtual clock (lib/trace.mjs) and a `send` that
// records each `t0` (and answers false while the scenario says the socket isn't connected).
import { env } from "../lib/globals.mjs";
import { rng, TraceBuilder, VirtualClock } from "../lib/trace.mjs";

const DESCRIPTION = [
  "ClockSync (web/src/clocksync.ts) on a virtual clock. Each scenario constructs `new ClockSync(send, options)` with",
  "setup.options (absent fields are the defaults) and `now`, `setTimeout` and `clearTimeout` from the virtual clock",
  "(starting at setup.startMs). `send(t0)` records t0 and returns setup's `connected` flag (changed by `setConnected`).",
  "Ops: start, stop, syncNow, setConnected {connected}, advanceTo {t} (fires the due timers in order, then now = t),",
  "reply {t0, ts, t1} (`reply(t0, ts, t1)`; t1 is the clock's now). Every op's out is the state after it: now, sent",
  "(the t0s sent during the op), updates (onUpdate calls during it), offsetMs, rttMs, running, roundInProgress,",
  "recentRttsMs, serverNowMs (only once an offset is known). The `sample` scenario calls sample(t0, ts, t1).",
].join(" ");

export async function record(web) {
  const { ClockSync, sample } = await web("clocksync");
  const tb = new TraceBuilder("clocksync", "web/src/clocksync.ts", DESCRIPTION);

  tb.calls("sample", "sample", [
    { t0: 1000, ts: 6020, t1: 1040 },
    { t0: 0, ts: 0, t1: 0 },
    { t0: 100.5, ts: 50.25, t1: 102.75 },
    { t0: 5000, ts: 4000, t1: 4990 },
    { t0: 1e12, ts: 1e12 + 5000.125, t1: 1e12 + 3.5 },
  ], (i) => sample(i.t0, i.ts, i.t1));

  /**
   * One scenario on a simulated network. `net(i, t0)` describes exchange i (counted over the whole
   * scenario): `{up, down}` ms, or `{drop: true}`. `offsetAt(t)` is serverClock − clientClock at t.
   * `script` lists extra actions at given times: `{at, op, ...}`.
   */
  const run = (name, { options = {}, startMs = 1000, endMs, offsetAt, net, script = [], connected = true }) => {
    const clock = new VirtualClock(startMs);
    env.clock = clock;
    let isConnected = connected;
    let sent = [];
    let updates = [];
    let exchange = 0;
    const replies = [];
    const sync = new ClockSync((t0) => {
      sent.push(t0);
      if (!isConnected) return false;
      const n = net(exchange++, t0);
      if (n.drop !== true) {
        const at = t0 + n.up + n.down;
        replies.push({ at, t0, ts: t0 + n.up + offsetAt(t0 + n.up) });
      }
      return true;
    }, { ...options, now: () => clock.now, setTimeout: (f, ms) => clock.setTimeout(f, ms),
      clearTimeout: (h) => clock.clearTimeout(h) });
    sync.onUpdate = (offsetMs, rttMs) => updates.push({ offsetMs, rttMs });
    const step = tb.scenario(name, { startMs, connected, options });
    const snap = () => {
      const s = sync.state();
      const out = { now: clock.now, sent, updates, offsetMs: sync.offsetMs, rttMs: sync.rttMs, running: s.running,
        roundInProgress: s.roundInProgress, recentRttsMs: s.recentRttsMs,
        serverNowMs: sync.offsetMs !== undefined ? sync.serverNow() : undefined };
      sent = [];
      updates = [];
      return out;
    };
    const doOp = (a) => {
      switch (a.op) {
        case "start": sync.start(); step("start", {}, snap()); break;
        case "stop": sync.stop(); step("stop", {}, snap()); break;
        case "syncNow": sync.syncNow(); step("syncNow", {}, snap()); break;
        case "setConnected": isConnected = a.connected; step("setConnected", { connected: a.connected }, snap()); break;
        default: throw new Error("unknown op " + a.op);
      }
    };
    const pending = script.slice().sort((a, b) => a.at - b.at);
    while (pending.length > 0 && pending[0].at <= clock.now) doOp(pending.shift());
    for (;;) {
      replies.sort((a, b) => a.at - b.at || a.t0 - b.t0);
      const candidates = [replies[0]?.at, pending[0]?.at, clock.nextDue()].filter((x) => x !== undefined && x <= endMs);
      if (candidates.length === 0) break;
      const t = Math.min(...candidates);
      if (clock.nextDue() !== undefined && clock.nextDue() <= t) {
        clock.advanceTo(clock.nextDue());
        step("advanceTo", { t: clock.now }, snap());
        continue;
      }
      if (pending[0] !== undefined && pending[0].at === t) {
        clock.advanceTo(t);
        doOp(pending.shift());
        continue;
      }
      const r = replies.shift();
      clock.advanceTo(r.at);
      sync.reply(r.t0, r.ts, clock.now);
      step("reply", { t0: r.t0, ts: r.ts, t1: clock.now }, snap());
    }
    clock.advanceTo(endMs);
    step("advanceTo", { t: endMs }, snap());
  };

  const jitter = (seed, base, spread) => {
    const r = rng(seed);
    return () => {
      const up = Math.round((base / 2 + r() * spread / 2) * 10) / 10;
      const down = Math.round((base / 2 + r() * spread / 2) * 10) / 10;
      return { up, down };
    };
  };

  {
    const j = jitter(1, 3, 4);
    run("steady LAN, three rounds", { endMs: 95_000, offsetAt: () => 1234.5, net: () => j(),
      script: [{ at: 1000, op: "start" }] });
  }
  {
    const j = jitter(2, 40, 30);
    const slow = jitter(3, 400, 200);
    // Rounds 3 and 6 (exchanges 16..23 and 40..47) go over a congested link: outliers.
    run("WAN with outlier rounds", { endMs: 220_000, offsetAt: () => -52_000.25,
      net: (i) => ((i >= 16 && i < 24) || (i >= 40 && i < 48) ? slow() : j()), script: [{ at: 1000, op: "start" }] });
  }
  {
    const j = jitter(4, 20, 10);
    run("dropped exchanges time out after 2 s", { endMs: 70_000, offsetAt: () => 800,
      net: (i) => (i % 3 === 1 || (i >= 8 && i < 16) ? { drop: true } : j()), script: [{ at: 1000, op: "start" }] });
  }
  {
    run("a late reply after the timeout is ignored", { endMs: 40_000, offsetAt: () => 300,
      net: (i) => (i === 2 ? { up: 1200, down: 1300 } : { up: 10 + i, down: 12 }), script: [{ at: 1000, op: "start" }] });
  }
  {
    const j = jitter(5, 6, 4);
    run("client clock steps by more than 1 s", { endMs: 130_000, offsetAt: (t) => (t < 45_000 ? 2000 : 7000.5),
      net: () => j(), script: [{ at: 1000, op: "start" }] });
  }
  {
    const j = jitter(6, 8, 6);
    run("offset drifts slowly (EMA)", { endMs: 300_000, offsetAt: (t) => 100 + t / 10_000, net: () => j(),
      script: [{ at: 1000, op: "start" }] });
  }
  {
    const fast = jitter(7, 5, 2);
    const slow = jitter(8, 40, 6);
    run("the network gets slower for good", { endMs: 520_000, offsetAt: () => 4321,
      net: (i) => (i < 24 ? fast() : slow()), script: [{ at: 1000, op: "start" }] });
  }
  {
    const j = jitter(9, 10, 4);
    run("not connected, then connected", { endMs: 70_000, connected: false, offsetAt: () => 555, net: () => j(),
      script: [{ at: 1000, op: "start" }, { at: 5000, op: "setConnected", connected: true }, { at: 5000, op: "start" }] });
  }
  {
    const j = jitter(10, 10, 4);
    run("syncNow during and after a round, stop keeps the offset", { endMs: 100_000, offsetAt: () => -77, net: () => j(),
      script: [{ at: 1000, op: "start" }, { at: 1030, op: "syncNow" }, { at: 12_000, op: "syncNow" },
        { at: 12_020, op: "stop" }, { at: 20_000, op: "syncNow" }, { at: 50_000, op: "start" }] });
  }
  {
    run("rounds slower than the interval start after the round", {
      options: { intervalMs: 3000, exchanges: 4, replyTimeoutMs: 2000 }, endMs: 20_000, offsetAt: () => 10,
      net: () => ({ up: 600, down: 600 }), script: [{ at: 1000, op: "start" }] });
  }
  {
    run("custom options: alpha, step, window, slack", {
      options: { exchanges: 3, intervalMs: 5000, alpha: 0.5, stepMs: 200, rttWindow: 3, rttSlackMs: 1 },
      endMs: 60_000, offsetAt: (t) => (t < 30_000 ? 50 : 300), net: (i) => ({ up: 2 + (i % 5), down: 3 + ((i * 7) % 4) }),
      script: [{ at: 1000, op: "start" }] });
  }
  return tb.trace;
}
