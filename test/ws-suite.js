// The WebSocket-transport test suite, relay-agnostic: real model.html script
// (with browser stubs), real WebSocket client — the tablet's path. Two relays
// must pass it identically: relay.js (ws-test.js) and the TV apps' embedded
// Java port (tv-relay-test.js). The suite only assumes *something* is
// listening on the port and serving the repo's pages.
const fs = require('fs');
const path = require('path');
const http = require('http');
const net = require('net');
const crypto = require('crypto');

const ROOT = path.join(__dirname, '..');

// Both runners start their relay with this clock so the suite can watch a
// silent peer get reaped without sitting here for twenty seconds.
const REAP = { pingMs: 500, silentMs: 2500 };

// A peer that completes the handshake and then never reads a byte — the exact
// impression a phone makes when its tab is frozen: socket open, nobody home.
// Left paused on purpose, so the kernel buffer fills and the window shuts.
function stalledPeer(PORT, room) {
  return new Promise((res, rej) => {
    const sock = net.connect(PORT, '127.0.0.1');
    sock.on('error', rej);
    sock.on('connect', () => {
      sock.write('GET /ws/' + room + ' HTTP/1.1\r\nHost: x\r\n' +
                 'Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: ' +
                 crypto.randomBytes(16).toString('base64') +
                 '\r\nSec-WebSocket-Version: 13\r\n\r\n');
      setTimeout(() => res(sock), 200);
    });
  });
}

function assert(cond, label) {
  if (!cond) { console.log('FAIL: ' + label); process.exit(1); }
  console.log('ok: ' + label);
}
function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }

function makeGet(PORT) {
  return p => new Promise((res, rej) => {
    http.get('http://127.0.0.1:' + PORT + p, r => {
      let body = '';
      r.on('data', d => body += d);
      r.on('end', () => res({ code: r.statusCode, body }));
    }).on('error', rej);
  });
}

// Everything from "the relay is up" to "rooms are isolated". `label` names the
// relay under test in the room-isolation line.
async function runSuite(PORT, base) {
  base = base || '/';   // where the lab pages live on this relay
  const get = makeGet(PORT);

  // ---- static serving ----
  let r = await get(base + 'model.html');
  assert(r.code === 200 && /Boids Model/.test(r.body), 'relay serves model.html');
  r = await get(base + 'tablet.html');
  assert(r.code === 200 && /Boids Instrument/.test(r.body), 'relay serves tablet.html');
  r = await get('/no-such-file.html');
  assert(r.code === 404, 'missing file is 404');

  // ---- boot the model with the WS transport (?room=t1) ----
  const html = fs.readFileSync(path.join(ROOT, 'lab', 'model.html'), 'utf8');
  const src = html.match(/<script>([\s\S]*?)<\/script>/)[1];
  const noop = () => {};
  const ctxStub = new Proxy({}, { get: () => noop, set: () => true });
  const cvStub = { clientWidth: 1600, clientHeight: 900, width: 0, height: 0,
                   getContext: () => ctxStub, addEventListener: noop };
  const elStub = { classList: { toggle: noop, add: noop, remove: noop },
                   textContent: '', style: {}, width: 0, height: 0,
                   getContext: () => ctxStub };
  globalThis.document = { getElementById: id => (id === 'cv' ? cvStub : elStub) };
  globalThis.window = { addEventListener: noop, devicePixelRatio: 1, BroadcastChannel };
  globalThis.location = { search: '?room=t1', host: '127.0.0.1:' + PORT,
                          protocol: 'http:', origin: 'http://127.0.0.1:' + PORT,
                          pathname: base + 'model.html' };
  globalThis.requestAnimationFrame = fn => setTimeout(() => fn(performance.now()), 5);
  new Function(src)();   // boot

  // ---- a "tablet": plain WebSocket client in room t1 ----
  const inbox = [];
  let cursor = 0;
  const c1 = new WebSocket('ws://127.0.0.1:' + PORT + '/ws/t1');
  c1.onmessage = e => { try { const m = JSON.parse(e.data); if (m.from === 'model') inbox.push(m); } catch (err) {} };
  await new Promise((res, rej) => { c1.onopen = res; c1.onerror = rej; });
  function send(m) { m.proto = 1; m.from = 'remote'; c1.send(JSON.stringify(m)); }
  function waitFor(pred, label, ms = 5000) {
    return new Promise((res, rej) => {
      const t0 = Date.now();
      const iv = setInterval(() => {
        for (let i = cursor; i < inbox.length; i++)
          if (pred(inbox[i])) { cursor = i + 1; clearInterval(iv); return res(inbox[i]); }
        if (Date.now() - t0 > ms) { clearInterval(iv); rej(new Error('timeout: ' + label)); }
      }, 10);
    });
  }

  send({ t: 'hello' });
  const d = await waitFor(m => m.t === 'describe', 'describe over WS');
  assert(d.clock.running === false && d.clock.frame === 0, 'model answers over the relay: paused at frame 0');
  assert(d.spec.sep && d.values.cnt === 500, 'full contract crosses the wire');

  send({ t: 'set', key: 'coh', value: 1.2 });
  const s = await waitFor(m => m.t === 'state' && m.key === 'coh', 'state echo over WS');
  assert(s.value === 1.2, 'set + echo round-trips the relay');

  for (let i = 1; i <= 3; i++) {
    send({ t: 'do', cmd: 'step' });
    await waitFor(m => m.t === 'clock' && m.viewFrame === i, 'step ' + i + ' over WS');
  }
  console.log('ok: stepping works across the relay');

  send({ t: 'setup', profile: { seed: 9, cnt: 150 } });
  const sd = await waitFor(m => m.t === 'setupDone', 'setup over WS');
  assert(sd.values.seed === 9 && sd.values.cnt === 150, 'setup round-trips the relay');

  send({ t: 'export' });
  const rf = await waitFor(m => m.t === 'runFile', 'run file over WS');
  assert(rf.file.state0.n === 150, 'multi-KB run file survives WS framing');

  const tel = await waitFor(m => m.t === 'telemetry', 'telemetry over WS');
  assert(typeof tel.pol === 'number', 'telemetry streams to the room');

  // ---- a peer that stopped reading ----
  // The failure this guards is the one that bit a wall piece: a phone sleeps or
  // is sent to the background, keeps its socket open, and drains nothing. A
  // relay that writes to peers on the sender's thread blocks there, and the
  // whole room — the model included — goes silent until TCP gives up minutes
  // later. Paused at the time, the screen simply freezes. Nothing a remote does
  // may reach the model, including doing nothing at all.
  const asleep = await stalledPeer(PORT, 't1');
  for (let i = 0; i < 150; i++) send({ t: 'export' });   // multi-KB each, far past any buffer
  await sleep(400);
  let roomLives = true;
  send({ t: 'set', key: 'coh', value: 0.7 });
  try { await waitFor(m => m.t === 'state' && m.key === 'coh' && m.value === 0.7, 'room alive', 8000); }
  catch (e) { roomLives = false; }
  assert(roomLives, 'A STALLED PEER CANNOT STOP THE ROOM');
  asleep.destroy();

  // ---- a peer that never answers ----
  // A phone that walks off the network never says goodbye. The relay pings;
  // anything that has not made a sound by silentMs is presumed gone, so a piece
  // paired with a hundred times does not accumulate a hundred ghosts.
  const mute = await stalledPeer(PORT, 'quiet');
  let reaped = false;
  mute.on('close', () => { reaped = true; });
  await sleep(REAP.silentMs * 2 + 800);
  mute.resume();          // a paused socket never notices the close
  await sleep(400);
  assert(reaped, 'a peer that never answers a ping is reaped');

  // ---- room isolation ----
  const c2got = [];
  const c2 = new WebSocket('ws://127.0.0.1:' + PORT + '/ws/OTHER');
  c2.onmessage = e => c2got.push(e.data);
  await new Promise((res, rej) => { c2.onopen = res; c2.onerror = rej; });
  c2.send(JSON.stringify({ proto: 1, from: 'remote', t: 'hello' }));
  send({ t: 'set', key: 'ali', value: 1.5 });
  await waitFor(m => m.t === 'state' && m.key === 'ali', 'ali echo in t1');
  await sleep(600);   // a telemetry tick fires in t1 during this window
  const c2protocol = c2got.filter(x => { try { return JSON.parse(x).from === 'model'; } catch (e) { return false; } });
  assert(c2protocol.length === 0, 'ROOM ISOLATION: room OTHER hears nothing from room t1');

  c1.close(); c2.close();
}

module.exports = { runSuite, assert, sleep, makeGet, stalledPeer, REAP };
