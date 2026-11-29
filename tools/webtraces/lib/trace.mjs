// Shared pieces of the web trace recorder: the virtual clock and timers every module runs on, a
// seeded random generator, the trace builder, and the JSON writer.
//
// A trace is plain data: each scenario is a list of steps `{op, in, out}`, where `op` names what was
// done to the module, `in` its inputs and `out` what the module answered or did. The Kotlin side
// (`shared/src/commonTest/kotlin/.../webtraces/`) replays the steps against the ported code and
// compares each `out` with what the port produced.

/**
 * Virtual time for a scenario: `now` in ms, and timers that only fire when the recorder moves time
 * on. Semantics (the Kotlin fakes must match them): `advanceTo(t)` fires every timer due at or
 * before `t` in order of due time (ties: the order they were created), setting `now` to each
 * timer's due time before running it, then sets `now` to `t`. A timer created while firing others
 * fires in the same call when it is due by `t`. An interval is a timeout that re-arms itself each
 * time it fires (a new timer, so a new id, due `ms` after the due time it fired at), which is what a
 * Kotlin port gets from re-scheduling a `Scheduler` timer from inside its action.
 */
export class VirtualClock {
  constructor(start = 0) {
    this.now = start;
    this.timers = [];
    this.seq = 0;
    /** Every setTimeout made, as `{id, delayMs}`, until taken with `takeScheduled()`. */
    this.scheduled = [];
  }

  setTimeout(f, ms) {
    const delay = Number.isFinite(ms) && ms > 0 ? ms : 0;
    const id = ++this.seq;
    this.timers.push({ id, at: this.now + delay, f });
    this.scheduled.push({ id, delayMs: delay });
    return id;
  }

  clearTimeout(id) {
    this.timers = this.timers.filter((t) => t.id !== id);
  }

  /** `setInterval`: returns a handle for clearInterval (the re-armed timers get new ids). */
  setInterval(f, ms) {
    const delay = Number.isFinite(ms) && ms > 0 ? ms : 0;
    const handle = { timer: 0, cleared: false };
    const arm = () => {
      handle.timer = this.setTimeout(() => {
        if (handle.cleared) return;
        arm();
        f();
      }, delay);
    };
    arm();
    return handle;
  }

  clearInterval(handle) {
    if (handle === undefined || handle === null || typeof handle !== "object") return;
    handle.cleared = true;
    this.clearTimeout(handle.timer);
  }

  /** The due time of the next timer, or undefined. */
  nextDue() {
    let best;
    for (const t of this.timers) if (best === undefined || t.at < best.at || (t.at === best.at && t.id < best.id)) best = t;
    return best?.at;
  }

  advanceTo(t) {
    for (;;) {
      let best;
      for (const x of this.timers) {
        if (x.at > t) continue;
        if (best === undefined || x.at < best.at || (x.at === best.at && x.id < best.id)) best = x;
      }
      if (best === undefined) break;
      this.timers = this.timers.filter((x) => x !== best);
      if (best.at > this.now) this.now = best.at;
      best.f();
    }
    if (t > this.now) this.now = t;
  }

  advance(ms) {
    this.advanceTo(this.now + ms);
  }

  takeScheduled() {
    const s = this.scheduled;
    this.scheduled = [];
    return s;
  }
}

/** mulberry32: a small seeded generator, so scenarios with "random" inputs record the same every time. */
export function rng(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** Rounds to a whole number of ms after a few decimals, so traces don't carry float noise. */
export function round3(x) {
  return Number.isFinite(x) ? Math.round(x * 1000) / 1000 : x;
}

/** Lets pending promise callbacks (e.g. a resolved `play()`) run. */
export function flush() {
  return new Promise((r) => setImmediate(r));
}

/** Builds one module's trace. */
export class TraceBuilder {
  /**
   * @param module the web module's name (`clocksync`)
   * @param source the file it comes from (`web/src/clocksync.ts`)
   * @param description what the trace covers and how its steps are meant to be replayed
   */
  constructor(module, source, description) {
    this.trace = { module, source, description, scenarios: [] };
  }

  /** Starts a scenario; returns a function that adds a step `(op, input, out)`. */
  scenario(name, setup = {}) {
    const s = { name, setup, steps: [] };
    this.trace.scenarios.push(s);
    return (op, input, out) => {
      s.steps.push({ op, in: input ?? {}, out: out === undefined ? null : out });
    };
  }

  /** A scenario of independent calls to a pure function: `call(input)` returns the output. */
  calls(name, op, inputs, call) {
    const step = this.scenario(name);
    for (const input of inputs) step(op, input, call(input));
  }
}

/**
 * JSON for a trace value: `undefined` object members are left out (as `JSON.stringify` does),
 * `undefined` array elements become null, and non-finite numbers are written as the strings
 * "NaN", "Infinity" and "-Infinity" (JSON has no such numbers, and `JSON.stringify` would write
 * null, which the ported code couldn't tell from a missing value). `-0` is written as 0.
 */
export function plain(v) {
  if (v === undefined) return undefined;
  if (v === null) return null;
  if (typeof v === "number") {
    if (Number.isNaN(v)) return "NaN";
    if (v === Infinity) return "Infinity";
    if (v === -Infinity) return "-Infinity";
    return Object.is(v, -0) ? 0 : v;
  }
  if (typeof v === "string" || typeof v === "boolean") return v;
  if (Array.isArray(v)) return v.map((x) => { const p = plain(x); return p === undefined ? null : p; });
  if (typeof v === "object") {
    const out = {};
    for (const k of Object.keys(v)) {
      const p = plain(v[k]);
      if (p !== undefined) out[k] = p;
    }
    return out;
  }
  return String(v);
}

/** The trace file's text: the header readable, one step per line, so diffs between recordings stay small. */
export function formatTrace(trace) {
  const t = plain(trace);
  const lines = ["{"];
  const head = Object.keys(t).filter((k) => k !== "scenarios");
  for (const k of head) lines.push("  " + JSON.stringify(k) + ": " + JSON.stringify(t[k]) + ",");
  lines.push('  "scenarios": [');
  t.scenarios.forEach((s, si) => {
    lines.push("    {");
    lines.push('      "name": ' + JSON.stringify(s.name) + ",");
    lines.push('      "setup": ' + JSON.stringify(s.setup) + ",");
    lines.push('      "steps": [');
    s.steps.forEach((step, i) => {
      lines.push("        " + JSON.stringify(step) + (i < s.steps.length - 1 ? "," : ""));
    });
    lines.push("      ]");
    lines.push("    }" + (si < t.scenarios.length - 1 ? "," : ""));
  });
  lines.push("  ]");
  lines.push("}");
  return lines.join("\n") + "\n";
}
