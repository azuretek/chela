// The withdrawals catch-up on the desktop (src/withdrawals.js over core/withdrawals.js).
//
// What the desktop adds to the shared rule is its own end of it: the cursor kept per
// gateway origin in a file, the answer the preload forwards read defensively, the
// shared controller asking through the gateway page, and this app's notifications
// closed in the OS (src/attention.js) when the Gateway withdrew their tag. The rule
// itself is core/test/withdrawals.test.js; the cases are core/fixtures/withdrawals.json.

import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { createAttention } from '../src/attention.js';
import { createCursorStore, createDesktopCatchUp, injection, readReport, MAX_REPORT_BYTES } from '../src/withdrawals.js';
import { SCRIPT, FALLBACK_HANDLER, sinceStatement } from '../../core/withdrawals.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', '..', 'core', 'fixtures', 'withdrawals.json'), 'utf8'));
const ORIGIN = 'https://gw.example';

// Electron's Notification, recorded.
function os() {
  const made = [];
  class Notification {
    constructor(options) { this.options = options; this.closed = false; this.handlers = {}; made.push(this); }
    on(type, fn) { this.handlers[type] = fn; }
    show() {}
    close() { this.closed = true; }
  }
  const events = [];
  const center = createAttention({ Notification, platform: 'linux', iconPath: () => '', focus: () => {}, send: (e) => events.push(e) });
  const open = () => made.filter((n) => !n.closed).map((n) => n.options.title);
  return { center, open, events };
}

function memoryStore(initial) {
  const marks = new Map(initial === null || initial === undefined ? [] : [[ORIGIN, { ...initial }]]);
  return { marks, get: (o) => marks.get(o) ?? null, set: (o, v) => marks.set(o, v), clear: (o) => marks.delete(o) };
}

test('★ a withdrawn tag closes this app\'s notification in the OS and tells the page, and every other one stays', () => {
  const cases = fixture.matching.filter((c) => c.delivered.every((d) => d.thread === null));
  assert.ok(cases.length > 0, 'the fixture carries a desktop case');
  for (const c of cases) {
    const { center, open, events } = os();
    for (const d of c.delivered) center.show({ id: d.id, title: d.id, body: '', tag: d.tag });
    assert.deepEqual(center.delivered(), c.delivered.map((d) => ({ id: d.id, thread: null, tag: d.tag })), c.name);
    const store = memoryStore({ cursor: 'c0', who: '' });
    const asked = [];
    const catchUp = createDesktopCatchUp({ store, center, execute: (o, s) => asked.push([o, s]) });
    catchUp.begin(ORIGIN);
    catchUp.receive(ORIGIN, { type: 'page', asked: 'c0', payload: { withdrawals: c.withdrawals, cursor: 'c1', complete: true } });
    assert.deepEqual(open(), c.remaining, c.name);
    const gone = c.delivered.map((d) => d.id).filter((id) => !c.remaining.includes(id));
    assert.deepEqual(events, gone.map((id) => ({ id, type: 'close' })), c.name + ': the page hears each close');
    assert.deepEqual(asked, [[ORIGIN, sinceStatement('c0', '')]], c.name + ': asked once, through the page at the origin');
    assert.deepEqual(store.get(ORIGIN), { cursor: 'c1', who: '' }, c.name);
  }
});

test('every catch-up session runs through the desktop\'s controller as the shared rule says', () => {
  for (const c of fixture.sessions) {
    let shown = c.delivered.map((d) => ({ ...d }));
    const center = {
      delivered: () => shown,
      withdraw: (ids) => { shown = shown.filter((d) => !ids.includes(d.id)); return ids; },
    };
    const store = memoryStore(c.stored);
    const asked = [];
    let clock = 1000;
    const catchUp = createDesktopCatchUp({ store, center, execute: (o, s) => asked.push(s), now: () => clock });
    for (const s of c.steps) {
      if (s.begin) catchUp.begin(ORIGIN);
      else if (s.message) catchUp.receive(ORIGIN, readReport(JSON.stringify(s.message)));
      else if (typeof s.advance === 'number') clock += s.advance;
    }
    assert.deepEqual(asked, c.asks.map((a) => sinceStatement(a.cursor, a.who)), c.name);
    assert.deepEqual(store.get(ORIGIN), c.storedAfter, c.name);
    assert.deepEqual(shown.map((d) => d.id), c.remaining, c.name);
  }
});

test('the cursor is kept per origin in one file, and a missing or broken file is an empty store', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'chela-withdrawals-'));
  try {
    const file = path.join(dir, 'nested', 'withdrawals.json');
    const store = createCursorStore({ file });
    assert.equal(store.get(ORIGIN), null);
    store.set(ORIGIN, { cursor: 'c7', who: 'scope-ana' });
    store.set('https://other.example', { cursor: 'x1', who: '' });
    assert.deepEqual(createCursorStore({ file }).get(ORIGIN), { cursor: 'c7', who: 'scope-ana' }, 'a new process reads what the last one stored');
    assert.deepEqual(createCursorStore({ file }).get('https://other.example'), { cursor: 'x1', who: '' });
    store.clear(ORIGIN);
    assert.equal(createCursorStore({ file }).get(ORIGIN), null, 'a cleared origin is gone for the next process');
    assert.deepEqual(createCursorStore({ file }).get('https://other.example'), { cursor: 'x1', who: '' }, 'and only that origin');
    writeFileSync(file, JSON.stringify({ [ORIGIN]: 'c3' }));
    assert.deepEqual(createCursorStore({ file }).get(ORIGIN), { cursor: 'c3', who: '' }, 'an older build\'s bare cursor is read as issued to no one');
    writeFileSync(file, '[not json');
    assert.equal(createCursorStore({ file }).get(ORIGIN), null);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the preload installs the shared script and the spec\'s handler, and an answer is read defensively', () => {
  assert.deepEqual(injection(), { script: SCRIPT, handler: FALLBACK_HANDLER });
  assert.deepEqual(readReport('{"type":"page"}'), { type: 'page' });
  for (const bad of ['', 'not json', '7', 'null', 42, undefined, 'x'.repeat(MAX_REPORT_BYTES + 1)]) {
    assert.equal(readReport(bad), null, String(bad).slice(0, 20));
  }
});
