// Attention notices on the desktop, proven equivalent to the phone's sealed push
// (core/fixtures/push-notice.json, issue 208).
//
// The phone is told about a reply, a question or an approval by a sealed APNs
// notice that its service extension opens, and a tap opens the exact item. The
// desktop receives no push: it declares `notifications.local`, the Control UI
// raises the same notice through the web Notification API while the page is not
// in front, and the app shows it under its own identity (src/attention.js). So
// the substitution is the transport, and the outcome is the same: every notice
// the fixture holds is shown with its own title and body, and a click on one
// brings the window forward and opens THAT notice's item, never the latest one.
//
// The page half here is the shipped shim, wired to the main half through the
// same three calls the preload exposes, so a notice crosses the real boundary.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { CAPABILITIES, createAttention, installNotificationShim } from '../src/attention.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.join(HERE, '..', '..');
const fixture = JSON.parse(readFileSync(path.join(REPO, 'core', 'fixtures', 'push-notice.json'), 'utf8'));

/** Electron's Notification, recording what the OS was shown and letting a test click it. */
function fakeElectron() {
  const made = [];
  class FakeNotification {
    static isSupported() { return true; }
    constructor(options) { this.options = options; this.handlers = {}; this.closed = false; made.push(this); }
    on(name, fn) { this.handlers[name] = fn; }
    show() { this.handlers.show?.(); }
    close() { this.closed = true; this.handlers.close?.(); }
    emit(name) { this.handlers[name]?.(); }
  }
  return { FakeNotification, made };
}

/**
 * The page and main, joined as the preload joins them: the page's show and close
 * go to main, and main's events come back to the page's listeners. `order` is the
 * sequence a click is answered in.
 */
function desktop() {
  const { FakeNotification, made } = fakeElectron();
  const order = [];
  const crossed = [];
  const listeners = [];
  const main = createAttention({
    Notification: FakeNotification,
    platform: 'darwin',
    iconPath: () => '',
    focus: () => order.push('focus'),
    send: (event) => { order.push('page:' + event.type); listeners.forEach((fn) => fn(event)); },
  });
  const g = { EventTarget, Event, setTimeout, Notification: function NativeNotification() {} };
  g.__chelaNotifications = {
    show: (request) => { crossed.push(request); main.show(request); },
    close: (id) => main.close(id),
    onEvent: (fn) => listeners.push(fn),
  };
  assert.equal(installNotificationShim(g), true, 'the shim installs over the bridge');
  return { g, made, order, crossed };
}

/** What the Control UI does with a notice: raise it with the item it opens, and open that item on a click. */
function raise(g, notice, opened) {
  const n = new g.Notification(notice.title, { body: notice.body, tag: notice.tag, data: { path: notice.path } });
  n.onclick = () => opened.push(n.data.path);
  return n;
}

test('the fixture holds a reply, a question and an approval, each with the item a tap opens', () => {
  const categories = new Set(fixture.cases.map((c) => c.notice.category));
  for (const category of ['agent-finished', 'agent-question', 'approval-requested']) {
    assert.ok(categories.has(category), 'the fixture carries a ' + category + ' notice');
  }
  for (const c of fixture.cases) assert.ok(c.notice.title && c.notice.path, c.name + ' has a title and an item');
  assert.deepEqual([...CAPABILITIES], ['notifications.local'], 'the desktop asks the page for local notices, not a push');
});

test('★ every fixture notice the page raises is shown under the app, and a click opens that notice\'s own item', () => {
  const { g, made, order, crossed } = desktop();
  const opened = [];
  // Every notice is live at once, which is the case a tap has to get right: the
  // click is on one of several, and it must open that one.
  fixture.cases.forEach((c) => raise(g, c.notice, opened));
  assert.equal(made.length, fixture.cases.length, 'one OS notification per notice');
  fixture.cases.forEach((c, i) => {
    assert.equal(made[i].options.title, c.notice.title, c.name + ': the OS is shown the notice title');
    assert.equal(made[i].options.body, c.notice.body, c.name + ': the OS is shown the notice body');
  });
  for (const request of crossed) {
    assert.ok(!fixture.cases.some((c) => JSON.stringify(request).includes(c.notice.path)), 'the item a notice opens never leaves the page');
  }

  // Click them out of order, so an answer that opened the newest or the first
  // notice instead of the clicked one could not pass.
  const clicks = fixture.cases.map((_, i) => i).sort((a, b) => (a % 2) - (b % 2) || b - a);
  for (const i of clicks) {
    order.length = 0;
    made[i].emit('click');
    assert.equal(opened.at(-1), fixture.cases[i].notice.path, fixture.cases[i].name + ': the click opens its own item');
    assert.deepEqual(order, ['focus', 'page:click'], fixture.cases[i].name + ': the window is in front before the page opens the item');
  }
  assert.equal(opened.length, fixture.cases.length, 'each click opened exactly one item');
});

test('a notice raised again for the same item replaces the one still showing', () => {
  const { g, made } = desktop();
  const opened = [];
  const [first] = fixture.cases;
  raise(g, first.notice, opened);
  raise(g, first.notice, opened);
  assert.equal(made.length, 2);
  assert.equal(made[0].closed, true, 'the earlier alert for that item is closed');
  made[1].emit('click');
  assert.deepEqual(opened, [first.notice.path], 'the one left open still opens the item');
});
