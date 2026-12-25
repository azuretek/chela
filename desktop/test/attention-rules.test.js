// The five per-session attention rules on the desktop (issue 212), against the
// shared cases in core/fixtures/attention.json.
//
// On a phone the shell owns its notifications: it threads them, replaces them and
// removes them when a session is viewed. On the desktop the Control UI does that
// bookkeeping itself, in the page: it raises a notification with the web API only
// when its window is not in front (rule 4), closes the earlier one in a thread
// before raising the next, and closes a thread's notifications when that session
// comes on screen. This app answers the web API (src/attention.js), so the
// equivalent proof is that what the page raises and closes is exactly what the OS
// is shown and has taken away, case by case, and that a time-sensitive alert is
// kept on screen where the OS allows it.
//
// The page here follows the Control UI's documented behaviour
// (ui/src/app/local-attention-notifications.ts in the Gateway's tree): a system
// notification only for outcome "system", one per thread, and a thread closed on
// view. It drives the shipped shim and main half, joined as the preload joins them.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { createAttention, installNotificationShim, notificationOptions } from '../src/attention.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', '..', 'core', 'fixtures', 'attention.json'), 'utf8'));
const clears = JSON.parse(readFileSync(path.join(HERE, '..', '..', 'core', 'fixtures', 'push-clear.json'), 'utf8'));

function desktop(platform = 'linux') {
  const made = [];
  class FakeNotification {
    static isSupported() { return true; }
    constructor(options) { this.options = options; this.handlers = {}; this.closed = false; made.push(this); }
    on(name, fn) { this.handlers[name] = fn; }
    show() { this.handlers.show?.(); }
    close() { this.closed = true; this.handlers.close?.(); }
  }
  const listeners = [];
  const main = createAttention({
    Notification: FakeNotification, platform, iconPath: () => '', focus: () => {},
    send: (event) => listeners.forEach((fn) => fn(event)),
  });
  const g = { EventTarget, Event, setTimeout, Notification: function NativeNotification() {} };
  g.__chelaNotifications = { show: (r) => main.show(r), close: (id) => main.close(id), onEvent: (fn) => listeners.push(fn) };
  assert.equal(installNotificationShim(g), true);
  // The page: one notification per thread, raised only for a system outcome.
  const byThread = new Map();
  const page = {
    raise(id, thread, outcome = 'system', requireInteraction = false) {
      if (outcome !== 'system') return null;
      byThread.get(thread)?.close();
      const n = new g.Notification(id, { tag: id, requireInteraction });
      byThread.set(thread, n);
      return n;
    },
    // The Control UI's clearAttentionThread: every notification of a thread, closed.
    clearThread(thread) {
      byThread.get(thread)?.close();
      byThread.delete(thread);
    },
    viewed(report) {
      if (!report || report.visible !== true || !report.sessionKey) return;
      page.clearThread(report.sessionKey);
    },
  };
  const open = () => made.filter((n) => !n.closed).map((n) => n.options.title);
  return { made, page, open };
}

function presentation(rule) {
  const cases = fixture.presentation.filter((c) => c.rule === rule);
  assert.ok(cases.length > 0, 'rule ' + rule + ' has cases');
  for (const c of cases) {
    const { made, page } = desktop();
    page.raise('n1', c.about || 'human-mentioned', c.outcome);
    assert.equal(made.length, c.system ? 1 : 0, c.name + ': the OS is shown a notification exactly when the rule says');
  }
}

function clearing(rule) {
  const cases = fixture.clearing.filter((c) => c.rule === rule);
  assert.ok(cases.length > 0, 'rule ' + rule + ' has clearing cases');
  for (const c of cases) {
    const { page, open } = desktop();
    for (const d of c.delivered) page.raise(d.id, d.thread);
    page.viewed(c.report);
    assert.deepEqual(open(), c.remaining, c.name);
  }
}

test('★ rule 1: viewing a session at its latest message shows nothing, and its delivered notifications are removed', () => {
  presentation(1);
  clearing(1);
});

test('★ rule 2: viewing a session scrolled up shows nothing either, and clears it the same way', () => {
  presentation(2);
  clearing(2);
});

test('★ rule 3: in the app on another session the OS is shown nothing, and the viewed session clears only its own', () => {
  presentation(3);
  clearing(3);
});

test('★ rule 4: with the window not in front the OS shows the notification, and a hidden page clears nothing', () => {
  presentation(4);
  clearing(4);
});

// A phone is sent a sealed clear for a thread its person viewed elsewhere. The desktop is
// sent none: the Control UI closes a thread's notifications itself when the thread is
// cleared, and the shim carries each close to the OS. So the substitution is the
// transport, and the outcome is the clear's: that thread's notifications go, the rest stay.
test('★ a cleared thread\'s notifications are removed from the OS, and every other one stays', () => {
  assert.ok(clears.cases.length > 0);
  for (const c of clears.cases) {
    const { page, open } = desktop();
    for (const d of c.delivered) page.raise(d.id, d.thread);
    page.clearThread(c.thread);
    assert.deepEqual(open(), c.remaining, c.name);
  }
});

test('★ rule 5: one notification per thread, replaced rather than stacked, and an approval or question kept on screen', () => {
  for (const c of fixture.replacing) {
    const { page, open } = desktop();
    for (const a of c.arrivals) page.raise(a.id, a.thread);
    assert.deepEqual(open(), c.shown, c.name);
  }
  for (const c of fixture.threads) {
    for (const platform of ['linux', 'win32', 'darwin']) {
      const { made, page } = desktop(platform);
      page.raise('n1', c.thread, 'system', c.timeSensitive);
      const options = made[0].options;
      const kept = platform !== 'darwin' && c.timeSensitive;
      assert.equal(options.timeoutType, kept ? 'never' : undefined, c.name + ' on ' + platform);
      assert.equal(options.urgency, platform === 'linux' && c.timeSensitive ? 'critical' : undefined, c.name + ' on ' + platform);
    }
  }
  assert.deepEqual(
    notificationOptions('win32', { title: 't', body: 'b', silent: false, requireInteraction: false }, ''),
    { title: 't', body: 'b', silent: false },
    'a reply is shown as before',
  );
});
