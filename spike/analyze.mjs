// Sync spike log analyser (throwaway, removed at the end of A3).
//
//   node spike/analyze.mjs <log> [...]
//
// For every load (a start or a skip) it prints how long the player took to get within 40 ms of the
// timeline for good (the first tick after the last seek landing with |drift| ≤ 40 ms), and the drift
// it then held: median, 95th percentile and largest |drift|, and the share of ticks within 40 ms.
import fs from 'node:fs';

for (const file of process.argv.slice(2)) {
  const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
  const segs = [];
  let seg;
  for (const line of lines) {
    const load = line.match(/EVENT load entry=(\S+) title=(.*) video=(\S+) t=(\S+)/);
    if (load) {
      seg = { title: load[2], video: load[3] === 'true', ticks: [], loadAt: Number(load[4]) };
      segs.push(seg);
      continue;
    }
    const m = line.match(/DRIFT t=(\S+) e=\S+ tl=\S+ pos=\S+ drift=(\S+) rate=(\S+).*?(settling|landed=\S+(?: lead=\S+)?(?: reseek)?|hard-seek)?$/);
    if (!m || !seg) continue;
    const t = Number(m[1]);
    seg.ticks.push({ t, d: Number(m[2]), rate: Number(m[3]), act: m[4] ?? '' });
  }
  console.log(`== ${file}`);
  for (const s of segs) {
    if (s.ticks.length === 0) continue;
    let lastLanding = -1;
    s.ticks.forEach((x, i) => { if (/settling|landed|hard-seek/.test(x.act)) lastLanding = i; });
    let settle = s.ticks.findIndex((x, i) => i > lastLanding && Math.abs(x.d) <= 40);
    const steady = settle < 0 ? [] : s.ticks.slice(settle);
    const abs = steady.map((x) => Math.abs(x.d)).sort((a, b) => a - b);
    const q = (p) => abs.length ? abs[Math.min(abs.length - 1, Math.floor(p * abs.length))] : NaN;
    const within = abs.filter((d) => d <= 40).length;
    // The drift averaged over 14 ticks (3.5 s): what is left when the reported position is noisy.
    const means = [];
    for (let i = 13; i < steady.length; i++) means.push(Math.abs(steady.slice(i - 13, i + 1).reduce((a, x) => a + x.d, 0) / 14));
    means.sort((a, b) => a - b);
    const seeks = s.ticks.filter((x) => /reseek|hard-seek/.test(x.act)).length;
    const nudges = s.ticks.filter((x, i) => i > 0 && x.rate !== s.ticks[i - 1].rate && x.rate !== 1).length;
    const first = s.ticks[0];
    console.log(`${s.title}${s.video ? ' (video)' : ''}: first position ${(first.t - s.loadAt).toFixed(2)} s after load at drift ${first.d.toFixed(0)} ms;`
      + (settle < 0 ? ' never within 40 ms' :
        ` within 40 ms after ${(s.ticks[settle].t - s.loadAt).toFixed(1)} s (${seeks} re/hard seeks);`
        + ` then ${(steady[steady.length - 1].t - steady[0].t).toFixed(0)} s: median |drift| ${q(0.5).toFixed(1)} ms,`
        + ` p95 ${q(0.95).toFixed(1)} ms, max ${abs[abs.length - 1].toFixed(1)} ms, ${(100 * within / abs.length).toFixed(0)} % within 40 ms, ${nudges} rate nudges;`
        + ` 3.5 s mean |drift| median ${(means[means.length >> 1] ?? NaN).toFixed(1)} ms, max ${(means[means.length - 1] ?? NaN).toFixed(1)} ms`));
  }
}
