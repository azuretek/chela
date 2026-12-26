// Catching up on withdrawn notifications (core/spec/attention.json, withdrawals).
//
// The rules (core/withdrawals.js, which the desktop runs) against the cases every
// platform proves, core/fixtures/withdrawals.json, and the page script in a page of
// its own: a WebSocket that records what left and answers what the test says, and
// the shell's handler recording what was posted. The script must send its request
// only on a socket whose connect was answered ok, let every page frame out unchanged,
// ask again after a closed socket reconnects, and post an older Gateway's refusal.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import vm from 'node:vm';
import {
  METHOD, MESSAGE_NAME, FALLBACK_HANDLER, GLOBAL, MAX_ROUNDS, RETRY_CODES, SCRIPT,
  sinceStatement, readReply, withdrawn, step, createCatchUp,
} from '../withdrawals.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const spec = JSON.parse(readFileSync(path.join(HERE, '..', 'spec', 'attention.json'), 'utf8')).withdrawals;
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'withdrawals.json'), 'utf8'));

test('the module reads the pinned contract from the spec', () => {
  assert.equal(METHOD, 'attention.withdrawals.since');
  assert.equal(MAX_ROUNDS, fixture.maxRounds);
  assert.deepEqual(RETRY_CODES, ['UNAVAILABLE', 'TIMEOUT']);
  assert.equal(SCRIPT, spec.script);
  assert.ok(SCRIPT.includes("'" + METHOD + "'"), 'the script asks the spec\'s method');
  assert.ok(SCRIPT.includes('handlers.' + MESSAGE_NAME), 'the script posts to the spec\'s handler');
  assert.ok(SCRIPT.includes('window.' + FALLBACK_HANDLER), 'the script falls back to the spec\'s desktop handler');
  assert.ok(SCRIPT.includes('window.' + GLOBAL + ' ='), 'the script answers on the spec\'s global');
  assert.ok(SCRIPT.includes('REPLY_MS = ' + spec.replyMs + ';'), 'the script waits the spec\'s reply time');
});

test('a delivered notification goes when its thread or its tag was withdrawn, and an empty one matches nothing', () => {
  assert.ok(fixture.matching.length >= 5);
  for (const c of fixture.matching) {
    const gone = withdrawn(c.delivered, c.withdrawals.map((w) => ({ thread: w.thread, tags: w.tags })));
    assert.deepEqual(c.delivered.map((d) => d.id).filter((id) => !gone.includes(id)), c.remaining, c.name);
  }
});

test('every answer does what its case says: the cursor stored, the cursor asked next, and whether the origin stops', () => {
  for (const c of fixture.replies) {
    const reply = readReply(c.reply);
    assert.equal(reply ? reply.kind : null, c.kind, c.name);
    assert.deepEqual(reply && reply.kind === 'page' ? reply.withdrawals : [], c.withdrawals, c.name);
    const s = step(reply, c.round, fixture.maxRounds);
    assert.deepEqual({ store: s.store, again: s.again, stop: s.stop }, { store: c.store, again: c.again, stop: c.stop }, c.name);
  }
});

test('a whole catch-up pages through, stores the cursor per origin, and stops an origin that refused', () => {
  for (const c of fixture.sessions) {
    const cursors = new Map(c.stored === null ? [] : [['https://gw.example', c.stored]]);
    let shown = c.delivered.map((d) => ({ ...d }));
    const asks = [];
    const catchUp = createCatchUp({
      store: { get: (o) => cursors.get(o) ?? null, set: (o, v) => cursors.set(o, v) },
      delivered: () => shown,
      remove: (ids) => { shown = shown.filter((d) => !ids.includes(d.id)); },
      ask: (o, cursor) => asks.push(cursor),
    });
    catchUp.begin('https://gw.example');
    for (const r of c.replies) catchUp.receive('https://gw.example', r);
    assert.deepEqual(asks, c.asks, c.name + ': asks');
    assert.equal(cursors.get('https://gw.example') ?? null, c.storedAfter, c.name + ': stored');
    assert.deepEqual(shown.map((d) => d.id), c.remaining, c.name + ': remaining');
    asks.length = 0;
    catchUp.begin('https://gw.example');
    assert.deepEqual(asks, c.next, c.name + ': next foreground');
    assert.equal(cursors.get('https://other.example'), undefined, c.name + ': another origin is untouched');
  }
});

test('a catch-up stops at maxRounds even when the Gateway never says complete', () => {
  let n = 0;
  const asks = [];
  const catchUp = createCatchUp({
    store: { get: () => null, set: () => {} },
    delivered: () => [],
    remove: () => {},
    ask: (o, cursor) => asks.push(cursor),
  });
  catchUp.begin('https://gw.example');
  while (asks.length > n && n < 100) {
    const asked = asks[n];
    n += 1;
    catchUp.receive('https://gw.example', { type: 'page', asked, payload: { withdrawals: [], cursor: 'c' + n, complete: false } });
  }
  assert.equal(asks.length, MAX_ROUNDS);
});

test('the statement a shell evaluates is the spec\'s global called with the JSON-quoted cursor', () => {
  for (const c of fixture.statements) assert.equal(sinceStatement(c.cursor), c.statement);
});

// The script in a page of its own.
function page({ handler = 'webkit' } = {}) {
  const posted = [];
  const sockets = [];
  const timers = [];
  class WebSocket {
    constructor() { this.readyState = 1; this.sent = []; this.listeners = { message: [], close: [] }; sockets.push(this); }
    send(data) { this.sent.push(data); }
    addEventListener(type, fn) { (this.listeners[type] ||= []).push(fn); }
    removeEventListener(type, fn) { this.listeners[type] = (this.listeners[type] || []).filter((f) => f !== fn); }
    receive(frame) { for (const fn of [...this.listeners.message]) fn({ data: JSON.stringify(frame) }); }
    close() { this.readyState = 3; for (const fn of [...this.listeners.close]) fn({}); }
  }
  const post = { postMessage: (body) => { posted.push(JSON.parse(JSON.stringify(body))); } };
  const window = handler === 'webkit' ? { webkit: { messageHandlers: { [MESSAGE_NAME]: post } } } : handler === 'desktop' ? { [FALLBACK_HANDLER]: post } : {};
  const setTimeout = (fn, ms) => { timers.push({ fn, ms }); return timers.length; };
  const context = vm.createContext({ window, WebSocket, JSON, Date, setTimeout, clearTimeout: () => {} });
  vm.runInContext(SCRIPT, context);
  const open = () => {
    const ws = new context.WebSocket();
    ws.send(JSON.stringify({ type: 'req', id: 'c1', method: 'connect', params: {} }));
    return ws;
  };
  const requests = (ws) => ws.sent.map((d) => JSON.parse(d)).filter((f) => f.method === METHOD);
  return { context, window, posted, sockets, timers, open, requests };
}

test('the script asks only once the page\'s connect was answered ok, and lets the page\'s frames out unchanged', () => {
  const p = page();
  const ws = p.open();
  p.context.window[GLOBAL].since('c0');
  assert.equal(p.requests(ws).length, 0, 'nothing is sent before the connect is answered');
  ws.receive({ type: 'res', id: 'c1', ok: true, payload: { type: 'hello-ok' } });
  const [req] = p.requests(ws);
  assert.equal(req.type, 'req');
  assert.deepEqual(req.params, { cursor: 'c0' });
  assert.match(req.id, /^chela-withdrawals-/);
  const frame = JSON.stringify({ type: 'req', id: 'x', method: 'chat.send', params: { message: 'connect' } });
  ws.send(frame);
  assert.equal(ws.sent.at(-1), frame, 'the page\'s frame left exactly as it was sent');
  ws.receive({ type: 'res', id: req.id, ok: true, payload: { withdrawals: [{ thread: 't', tags: [], at: 1 }], cursor: 'c1', complete: true } });
  assert.deepEqual(p.posted, [{ type: 'page', asked: 'c0', payload: { withdrawals: [{ thread: 't', tags: [], at: 1 }], cursor: 'c1', complete: true } }]);
});

test('the script sends no cursor for a first catch-up, and none on a socket whose connect was refused', () => {
  const p = page();
  const refused = p.open();
  refused.receive({ type: 'res', id: 'c1', ok: false, error: { code: 'INVALID_REQUEST' } });
  p.context.window[GLOBAL].since('');
  assert.equal(p.requests(refused).length, 0);
  const ws = p.open();
  ws.receive({ type: 'res', id: 'c1', ok: true });
  assert.deepEqual(p.requests(ws)[0].params, {});
});

test('one request is in flight at a time, and a call made meanwhile is asked after it', () => {
  const p = page();
  const ws = p.open();
  ws.receive({ type: 'res', id: 'c1', ok: true });
  p.context.window[GLOBAL].since('c0');
  p.context.window[GLOBAL].since('c5');
  assert.equal(p.requests(ws).length, 1);
  ws.receive({ type: 'res', id: p.requests(ws)[0].id, ok: true, payload: { withdrawals: [], cursor: 'c1', complete: true } });
  assert.deepEqual(p.requests(ws).map((r) => r.params.cursor), ['c0', 'c5']);
});

test('a socket that closes mid-request is asked again once the page reconnects', () => {
  const p = page();
  const first = p.open();
  first.receive({ type: 'res', id: 'c1', ok: true });
  p.context.window[GLOBAL].since('c3');
  first.close();
  assert.equal(p.posted.length, 0, 'a lost request posts nothing');
  const second = p.open();
  assert.equal(p.requests(second).length, 0, 'not before the new connect is answered');
  second.receive({ type: 'res', id: 'c1', ok: true });
  assert.deepEqual(p.requests(second).map((r) => r.params.cursor), ['c3']);
});

test('an older Gateway\'s refusal and a reply that never came are posted as errors', () => {
  const p = page();
  const ws = p.open();
  ws.receive({ type: 'res', id: 'c1', ok: true });
  p.context.window[GLOBAL].since('');
  ws.receive({ type: 'res', id: p.requests(ws)[0].id, ok: false, error: { code: 'INVALID_REQUEST', message: 'unknown method: ' + METHOD } });
  p.context.window[GLOBAL].since('c9');
  const timer = p.timers.at(-1);
  assert.equal(timer.ms, spec.replyMs);
  timer.fn();
  assert.deepEqual(p.posted, [
    { type: 'error', asked: '', code: 'INVALID_REQUEST', message: 'unknown method: ' + METHOD },
    { type: 'error', asked: 'c9', code: 'TIMEOUT', message: null },
  ]);
});

test('the script installs once, posts to the desktop\'s handler where there is no webkit one, and not at all without either', () => {
  const p = page();
  vm.runInContext(SCRIPT, p.context);
  const ws = p.open();
  ws.receive({ type: 'res', id: 'c1', ok: true });
  p.context.window[GLOBAL].since('');
  assert.equal(p.requests(ws).length, 1, 'a second install does not wrap send twice');

  const d = page({ handler: 'desktop' });
  const dws = d.open();
  dws.receive({ type: 'res', id: 'c1', ok: true });
  d.context.window[GLOBAL].since('');
  dws.receive({ type: 'res', id: d.requests(dws)[0].id, ok: true, payload: { withdrawals: [], cursor: 'c1', complete: true } });
  assert.equal(d.posted.length, 1);

  const bare = page({ handler: 'none' });
  assert.equal(bare.context.window[GLOBAL], undefined, 'a page with no handler is left alone');
});
