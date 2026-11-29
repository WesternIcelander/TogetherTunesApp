// The browser globals the web modules touch, faked for Node and tied to the current scenario's
// virtual clock (lib/trace.mjs), so every recording is deterministic. Installed once, before any
// web module is imported; each recorder points `env.clock` (and the factories) at its scenario.
import { VirtualClock } from "./trace.mjs";

/** Epoch ms of virtual time 0: `performance.timeOrigin` and `Date.now()` are this plus the clock. */
export const TIME_ORIGIN = 1_800_000_000_000;

export const env = {
  clock: new VirtualClock(),
  /** `document.createElement(tag)`; listenplayer sets it to make its fake media elements. */
  createElement: (tag) => ({ tagName: tag, setAttribute() {}, addEventListener() {}, append() {} }),
};

function define(name, value) {
  Object.defineProperty(globalThis, name, { value, writable: true, configurable: true, enumerable: false });
}

export function installGlobals() {
  define("performance", {
    timeOrigin: TIME_ORIGIN,
    now: () => env.clock.now,
  });
  const realDate = Date;
  realDate.now = () => TIME_ORIGIN + Math.floor(env.clock.now);
  const win = {
    setTimeout: (f, ms) => env.clock.setTimeout(f, ms),
    clearTimeout: (id) => { if (id !== undefined) env.clock.clearTimeout(id); },
    setInterval: (f, ms) => env.clock.setInterval(f, ms),
    clearInterval: (h) => env.clock.clearInterval(h),
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  };
  define("window", win);
  define("location", { protocol: "https:", host: "tt.example", href: "https://tt.example/", origin: "https://tt.example" });
  define("document", {
    visibilityState: "visible",
    hidden: false,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    createElement: (tag) => env.createElement(tag),
  });
  // Placeholders; listenplayer replaces the media classes, roomclient the socket.
  define("HTMLMediaElement", class {});
  define("HTMLVideoElement", class {});
  define("WebSocket", class { static OPEN = 1; });
  define("sessionStorage", undefined);
}
