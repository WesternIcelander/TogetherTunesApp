// soundwindow.ts: the pure rules for "one player with sound per person".
import { TraceBuilder } from "../lib/trace.mjs";

const DESCRIPTION = [
  "Pure functions of web/src/soundwindow.ts. Each scenario calls one function (the op) with the named arguments in",
  "`in`; `out` is its result. `initialSoundHolder` takes windowId (absent: undefined). The `constants` scenario",
  "lists the exported texts.",
].join(" ");

const HOLDERS = ["unknown", "here", "elsewhere"];

export async function record(web) {
  const m = await web("soundwindow");
  const tb = new TraceBuilder("soundwindow", "web/src/soundwindow.ts", DESCRIPTION);
  tb.scenario("constants")("constants", {}, {
    MOVE_PLAYER_TEXT: m.MOVE_PLAYER_TEXT, ENABLE_SOUND_TEXT: m.ENABLE_SOUND_TEXT, RESTORE_SOUND_TEXT: m.RESTORE_SOUND_TEXT,
  });
  tb.calls("initialSoundHolder", "initialSoundHolder", [{}, { windowId: "0123456789abcdef0123456789abcdef" }, { windowId: "" }],
    (i) => m.initialSoundHolder(i.windowId));
  const ident = [];
  for (const holder of HOLDERS) for (const anonymous of [false, true]) ident.push({ holder, anonymous });
  tb.calls("soundHolderOnIdentity", "soundHolderOnIdentity", ident, (i) => m.soundHolderOnIdentity(i.holder, i.anonymous));
  tb.calls("soundHolderOnMessage", "soundHolderOnMessage", [{ holder: true }, { holder: false }],
    (i) => m.soundHolderOnMessage(i.holder));
  tb.calls("loadsMedia", "loadsMedia", HOLDERS.map((holder) => ({ holder })), (i) => m.loadsMedia(i.holder));
  const overlay = [];
  for (const holder of HOLDERS) {
    for (let bits = 0; bits < 16; bits++) {
      overlay.push({ holder, hasEntry: (bits & 1) !== 0, playing: (bits & 2) !== 0, locked: (bits & 4) !== 0,
        needsRestore: (bits & 8) !== 0 });
    }
  }
  tb.calls("overlayPlan", "overlayPlan", overlay, (i) => m.overlayPlan(i));
  const click = [];
  for (const holder of HOLDERS) for (const needsRestore of [false, true]) click.push({ holder, needsRestore });
  tb.calls("overlayClickPlan", "overlayClickPlan", click, (i) => m.overlayClickPlan(i.holder, i.needsRestore));
  return tb.trace;
}
