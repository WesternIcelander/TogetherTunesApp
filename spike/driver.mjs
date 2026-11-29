// Sync spike driver (throwaway, removed at the end of A3): puts long test media into the test
// server's room and drives its timeline (play, next), so the spike players have something to follow.
//
//   ../web/node/node spike/driver.mjs <baseUrl> <manifest.json> <command> [args]
//
// Commands:
//   setup               generate (ffmpeg) and upload a 150 s click-track audio item and a 90 s
//                       720p30 video item (once per server; ids cached next to the manifest),
//                       clear the room, queue audio, video, audio, and wait until it plays
//   setup audio,audio   the same with another order (e.g. where a player can't decode the video)
//   next                skip to the next entry
//   scenario S1 S2      setup, then `next` after S1 seconds, then wait S2 more seconds
// Signs in as fixture user A (alice, the room's owner) with a bearer token.
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const [baseUrl, manifestPath, command, ...rest] = process.argv.slice(2);
if (!baseUrl || !manifestPath || !command) {
  console.error('usage: driver.mjs <baseUrl> <manifest.json> setup|next|scenario S1 S2');
  process.exit(2);
}
const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const log = (...a) => console.log(new Date().toISOString().slice(11, 23), 'driver:', ...a);

async function token() {
  const u = manifest.users.A;
  const r = await fetch(baseUrl + '/api/auth/token', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: u.username, password: u.password }),
  });
  if (r.status !== 201) throw new Error('token: ' + r.status + ' ' + await r.text());
  return (await r.json()).token;
}

function client(tok) {
  const raw = (method, p, { body, contentType, headers } = {}) => fetch(baseUrl + p, {
    method, body, headers: { Authorization: 'Bearer ' + tok, ...(contentType ? { 'Content-Type': contentType } : {}), ...(headers ?? {}) },
  });
  const call = async (method, p, json) => {
    const r = await raw(method, p, json === undefined ? {} : { body: JSON.stringify(json), contentType: 'application/json' });
    const text = await r.text();
    if (r.status >= 300) throw new Error(`${method} ${p} → ${r.status} ${text}`);
    return text ? JSON.parse(text) : {};
  };
  return { raw, call };
}

/** A room socket: requests with rid, the latest state. */
async function socket(tok, room) {
  const ws = new WebSocket(baseUrl.replace(/^http/, 'ws') + '/ws');
  let rid = 1;
  const pending = new Map();
  const s = { state: undefined, waiters: [] };
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if ((m.type === 'ack' || m.type === 'error') && pending.has(m.rid)) {
      const p = pending.get(m.rid);
      pending.delete(m.rid);
      if (m.type === 'ack') p.resolve(m); else p.reject(new Error(`${m.code}: ${m.message}`));
    } else if (m.type === 'state') {
      s.state = m;
    } else if ((m.type === 'timeline' || m.type === 'queue') && s.state) {
      s.state.timeline = m.timeline; s.state.current = m.current;
      if (m.type === 'queue') {
        const all = new Map([...s.state.queue, ...(m.upsert ?? [])].map((x) => [x.entryId, x]));
        s.state.queue = (m.order ?? []).map((id) => all.get(id)).filter(Boolean);
      }
    }
    for (const w of s.waiters.splice(0)) w();
  };
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  s.request = (msg) => new Promise((resolve, reject) => {
    const id = rid++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ ...msg, rid: id }));
  });
  s.until = async (pred, timeoutMs = 60000) => {
    const end = Date.now() + timeoutMs;
    while (!(s.state && pred(s.state))) {
      if (Date.now() > end) throw new Error('timed out waiting for the room');
      await new Promise((r) => { s.waiters.push(r); setTimeout(r, 500); });
    }
  };
  s.close = () => ws.close();
  await s.request({ type: 'auth', token: tok });
  await s.request({ type: 'join', room, mode: 'remote' });
  await s.until(() => true);
  return s;
}

// A click every second (high tone, 40 ms) over a low hum, so drift between players is audible.
const CLICKS = "0.5*sin(2*PI*1760*t)*lt(mod(t\\,1)\\,0.04)+0.08*sin(2*PI*220*t)";
const MEDIA = {
  audio: { file: 'spike-clicks.m4a', title: 'Sync Spike Clicks', mediaType: 'audio',
    args: ['-f', 'lavfi', '-i', `aevalsrc=${CLICKS}:s=48000:d=150`, '-c:a', 'aac', '-b:a', '128k'] },
  video: { file: 'spike-video.mp4', title: 'Sync Spike Video', mediaType: 'music_video',
    args: ['-f', 'lavfi', '-i', 'testsrc2=s=1280x720:r=30:d=90', '-f', 'lavfi', '-i', `aevalsrc=${CLICKS}:s=48000:d=90`,
      '-c:v', 'libx264', '-preset', 'veryfast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-b:a', '128k', '-shortest'] },
};

async function upload(api, file, details) {
  const bytes = fs.readFileSync(file);
  const started = await api.call('POST', '/api/uploads', { filename: path.basename(file), size: bytes.length });
  const chunk = started.chunkSize || bytes.length;
  for (let off = 0; off < bytes.length; off += chunk) {
    const end = Math.min(off + chunk, bytes.length) - 1;
    const r = await api.raw('PUT', `/api/uploads/${started.uploadId}`, {
      body: bytes.subarray(off, end + 1), contentType: 'application/octet-stream',
      headers: { 'Content-Range': `bytes ${off}-${end}/${bytes.length}` },
    });
    if (r.status !== 200) throw new Error(`PUT upload → ${r.status} ${await r.text()}`);
    await r.arrayBuffer();
  }
  return (await api.call('POST', `/api/uploads/${started.uploadId}/complete`,
    { title: details.title, artist: 'Sync Spike', mediaType: details.mediaType })).itemId;
}

async function ensureMedia(api) {
  const cache = path.join(path.dirname(manifestPath), 'spike-items.json');
  if (fs.existsSync(cache)) return JSON.parse(fs.readFileSync(cache, 'utf8'));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'tt-spike-'));
  const ids = {};
  for (const [role, m] of Object.entries(MEDIA)) {
    const r = spawnSync('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', ...m.args, path.join(dir, m.file)], { stdio: 'inherit' });
    if (r.status !== 0) throw new Error('ffmpeg failed for ' + m.file);
    ids[role] = await upload(api, path.join(dir, m.file), m);
    log('uploaded', role, ids[role]);
  }
  fs.rmSync(dir, { recursive: true, force: true });
  for (;;) {
    const items = await Promise.all(Object.values(ids).map((id) => api.call('GET', `/api/items/${id}`)));
    if (items.some((i) => i.status === 'failed')) throw new Error('ingest failed');
    if (items.every((i) => i.status === 'ready')) break;
    await sleep(1000);
  }
  log('media ready');
  fs.writeFileSync(cache, JSON.stringify(ids));
  return ids;
}

async function setup(api, ws, order = ['audio', 'video', 'audio']) {
  const ids = await ensureMedia(api);
  // Clear the room: remove what waits, skip what plays.
  for (const e of ws.state.queue ?? []) await ws.request({ type: 'queue.remove', entryId: e.entryId }).catch(() => {});
  const wasPlaying = ws.state.current !== undefined;
  let first;
  for (const role of order) {
    const ack = await ws.request({ type: 'queue.add', itemId: ids[role] });
    first ??= ack.entryId;
    log('queued', role, ack.entryId, ack.state);
  }
  // Something else was current: skip to our first entry.
  if (wasPlaying) await ws.request({ type: 'next' });
  await ws.until((s) => s.current?.entryId === first);
  if (ws.state.timeline.state !== 'playing') await ws.request({ type: 'play' });
  await ws.until((s) => s.timeline.state === 'playing');
  log('playing', ws.state.current.entryId, JSON.stringify(ws.state.timeline));
}

const tok = await token();
const api = client(tok);
const ws = await socket(tok, manifest.room.slug);
try {
  if (command === 'setup') {
    await setup(api, ws, rest[0] ? rest[0].split(',') : undefined);
  } else if (command === 'next') {
    await ws.request({ type: 'next' });
    log('next');
  } else if (command === 'scenario') {
    const [s1, s2] = rest.map(Number);
    await setup(api, ws);
    await sleep(s1 * 1000);
    await ws.request({ type: 'next' });
    log('next →', ws.state.current?.entryId);
    await sleep(s2 * 1000);
    log('scenario done');
  } else {
    throw new Error('unknown command ' + command);
  }
} finally {
  ws.close();
}
