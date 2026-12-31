// Attention notifications (#193): the main-process half, the page shim, and the
// wiring between them.
//
// The OS half (what a notification server is actually sent, and that a click on
// it brings the window forward and reaches the page) is measured by
// scripts/test-attention-notify.mjs against a stand-in notification server. This
// file holds the rules still: what a page may send, what the OS is shown on each
// platform, the order a click is answered in, and that only the gateway page can
// use the bridge.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

import {
  CAPABILITIES, LIMITS, createAttention, installNotificationShim, normalizeRequest,
  notificationOptions, senderNameWrapper, shimScript,
} from '../src/attention.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.join(HERE, '..', 'src');
const stripComments = (s) => s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');

/** A stand-in for Electron's Notification: records what it was built with and lets a test fire its events. */
function fakeElectron({ supported = true } = {}) {
  const made = [];
  class FakeNotification {
    static isSupported() { return supported; }
    constructor(options) {
      this.options = options;
      this.handlers = {};
      this.shown = false;
      this.closed = false;
      made.push(this);
    }
    on(name, fn) { this.handlers[name] = fn; }
    show() { this.shown = true; }
    close() { this.closed = true; }
    emit(name) { this.handlers[name]?.(); }
  }
  return { FakeNotification, made };
}

function center(opts = {}) {
  const { FakeNotification, made } = fakeElectron(opts);
  const sent = [];
  const order = [];
  const attention = createAttention({
    Notification: FakeNotification,
    platform: opts.platform || 'linux',
    iconPath: () => '/app/assets/icon-full.png',
    focus: () => order.push('focus'),
    send: (event) => { sent.push(event); order.push('send:' + event.type); },
  });
  return { attention, made, sent, order };
}

test('the capability the Control UI reads is notifications.local', () => {
  assert.deepEqual([...CAPABILITIES], ['notifications.local']);
  assert.ok(Object.isFrozen(CAPABILITIES));
});

test('a page request is narrowed to bounded strings, and refused without an id or a title', () => {
  assert.equal(normalizeRequest(null), null);
  assert.equal(normalizeRequest({ id: 'n1-a', title: '   ' }), null, 'a blank title is refused');
  assert.equal(normalizeRequest({ id: 'has space', title: 'Example agent replied' }), null, 'an id the shim never mints is refused');
  assert.equal(normalizeRequest({ title: 'Example agent replied' }), null);
  const long = normalizeRequest({ id: 'n1-a', title: 'x'.repeat(5000), body: 'y'.repeat(5000), tag: 'z'.repeat(5000), silent: 'yes' });
  assert.equal(long.title.length, LIMITS.title);
  assert.equal(long.body.length, LIMITS.body);
  assert.equal(long.tag.length, LIMITS.tag);
  assert.equal(long.silent, false, 'only a real true is silent');
  assert.deepEqual(
    normalizeRequest({ id: 'n2-b', title: 'Example agent needs approval · Media cleanup', body: { not: 'a string' }, tag: 7 }),
    { id: 'n2-b', title: 'Example agent needs approval · Media cleanup', body: '', tag: '', silent: false, requireInteraction: false },
  );
});

test('the OS is shown the title and body on every platform, and the app icon on Linux only', () => {
  const request = { id: 'n1-a', title: 'Example agent has a question · Taxes', body: 'Waiting for your answer.', tag: '', silent: false };
  for (const platform of ['win32', 'darwin', 'linux']) {
    const options = notificationOptions(platform, request, '/app/icon.png');
    assert.equal(options.title, request.title, platform);
    assert.equal(options.body, request.body, platform);
    assert.equal('icon' in options, platform === 'linux', platform + ': the icon is named only where it is the sender icon');
  }
});

test('a request is shown through the Notification class with the app identity options', () => {
  const { attention, made } = center();
  assert.equal(attention.show({ id: 'n1-a', title: 'Example agent replied · Notes', body: 'Done. Open to read the reply.' }), true);
  assert.equal(made.length, 1);
  assert.equal(made[0].shown, true);
  assert.deepEqual(made[0].options, { title: 'Example agent replied · Notes', body: 'Done. Open to read the reply.', silent: false, icon: '/app/assets/icon-full.png' });
  assert.equal(attention.size(), 1, 'held until it is clicked or closed, so its click is not collected away');
});

test('★ a click brings the window forward BEFORE the page hears it', () => {
  const { attention, made, order, sent } = center();
  attention.show({ id: 'n1-a', title: 'Example agent needs approval · Media cleanup' });
  made[0].emit('click');
  assert.deepEqual(order, ['focus', 'send:click'], 'the page navigates on a window that is already in front');
  assert.deepEqual(sent, [{ id: 'n1-a', type: 'click' }]);
  assert.equal(attention.size(), 0);
});

test('show, close and failure are reported to the page by id', () => {
  const { attention, made, sent } = center();
  attention.show({ id: 'n1-a', title: 'One' });
  attention.show({ id: 'n2-a', title: 'Two' });
  made[0].emit('show');
  made[0].emit('close');
  made[1].emit('failed');
  assert.deepEqual(sent, [{ id: 'n1-a', type: 'show' }, { id: 'n1-a', type: 'close' }, { id: 'n2-a', type: 'error' }]);
  assert.equal(attention.size(), 0);
});

test('a notification with the tag of one still showing replaces it, silently', () => {
  const { attention, made, sent } = center();
  attention.show({ id: 'n1-a', title: 'Example agent has a question · Taxes', tag: 'session:taxes' });
  attention.show({ id: 'n2-a', title: 'Other', tag: 'session:other' });
  attention.show({ id: 'n3-a', title: 'Example agent has a question · Taxes', tag: 'session:taxes' });
  assert.equal(made[0].closed, true, 'the older one with the same tag is taken down');
  assert.equal(made[1].closed, false, 'a different tag is left alone');
  made[0].emit('close');
  assert.deepEqual(sent, [], 'the replaced one reports nothing, as in the web API');
  assert.equal(attention.size(), 2);
});

test('the page can close its own, and an unknown id does nothing', () => {
  const { attention, made } = center();
  attention.show({ id: 'n1-a', title: 'One' });
  assert.equal(attention.close('n9-z'), false);
  assert.equal(attention.close('n1-a'), true);
  assert.equal(made[0].closed, true);
  assert.equal(attention.size(), 0);
});

test('where the OS has no notifications, the page hears an error rather than nothing', () => {
  const { attention, made, sent } = center({ supported: false });
  assert.equal(attention.show({ id: 'n1-a', title: 'One' }), false);
  assert.equal(made.length, 0);
  assert.deepEqual(sent, [{ id: 'n1-a', type: 'error' }]);
});

test('★ on Linux the notification is built and shown under the product name, then the pinned name is restored', () => {
  // Electron gives libnotify the app name once, at the first notification, and this
  // app pins its name to a retired one for the keychain, so without this the sender
  // a Linux notification server is told is the retired name.
  let name = 'Old Keychain Name';
  const seenAs = [];
  const asSender = senderNameWrapper({ platform: 'linux', getName: () => name, setName: (n) => { name = n; }, product: 'Núcleo' });
  const { FakeNotification } = fakeElectron();
  class Recording extends FakeNotification {
    static isSupported() { seenAs.push(['isSupported', name]); return true; }
    constructor(options) { super(options); seenAs.push(['construct', name]); }
    show() { super.show(); seenAs.push(['show', name]); }
  }
  const attention = createAttention({ Notification: Recording, platform: 'linux', iconPath: () => '', focus() {}, send() {}, asSender });
  attention.show({ id: 'n1-a', title: 'One' });
  // The support check too: it is the first call to reach the platform, and the
  // one that fixes the name (measured on Linux before it was inside the window).
  assert.deepEqual(seenAs, [['isSupported', 'Núcleo'], ['construct', 'Núcleo'], ['show', 'Núcleo']]);
  assert.equal(name, 'Old Keychain Name', 'the keychain name is back in place');
  assert.throws(() => asSender(() => { throw new Error('boom'); }), /boom/);
  assert.equal(name, 'Old Keychain Name', 'restored even when showing throws');
});

test('on macOS and Windows the app name is never touched', () => {
  for (const platform of ['darwin', 'win32']) {
    let sets = 0;
    const asSender = senderNameWrapper({ platform, getName: () => 'Old Keychain Name', setName: () => { sets += 1; }, product: 'Núcleo' });
    assert.equal(asSender(() => 'shown'), 'shown');
    assert.equal(sets, 0, platform);
  }
});

/** A page global with the bridge the preload exposes, recording what crosses it. */
function pageGlobal({ bridge = true } = {}) {
  const shown = [];
  const closed = [];
  const listeners = [];
  const g = { EventTarget, Event, setTimeout, Notification: function NativeNotification() {} };
  if (bridge) {
    g.__chelaNotifications = {
      show: (request) => shown.push(request),
      close: (id) => closed.push(id),
      onEvent: (fn) => listeners.push(fn),
    };
  }
  const deliver = (event) => listeners.forEach((fn) => fn(event));
  return { g, shown, closed, deliver };
}

test('the shim replaces Notification and hands each one to the bridge, keeping the page data in the page', () => {
  const { g, shown } = pageGlobal();
  assert.equal(installNotificationShim(g), true);
  assert.equal(g.Notification.__chela, true);
  assert.equal(g.Notification.permission, 'granted');
  const n = new g.Notification('Example agent replied · Notes', { body: 'Done.', tag: 'reply:1', data: { path: '/chat?session=notes' } });
  assert.equal(n.title, 'Example agent replied · Notes');
  assert.deepEqual(n.data, { path: '/chat?session=notes' });
  assert.equal(shown.length, 1);
  assert.match(shown[0].id, /^[A-Za-z0-9_-]{1,64}$/, 'an id main accepts');
  assert.deepEqual({ ...shown[0], id: undefined }, { id: undefined, title: 'Example agent replied · Notes', body: 'Done.', tag: 'reply:1', silent: false, requireInteraction: false });
  assert.ok(!JSON.stringify(shown[0]).includes('/chat'), 'the path never crosses to main');
});

test('★ a click from main fires onclick and the click listeners on the page object', async () => {
  const { g, shown, deliver } = pageGlobal();
  installNotificationShim(g);
  const n = new g.Notification('Example agent needs approval · Media cleanup', { data: { path: '/approvals/abc' } });
  const heard = [];
  n.onclick = (event) => heard.push(['onclick', event.type, n.data.path]);
  n.addEventListener('click', (event) => heard.push(['listener', event.type]));
  deliver({ id: 'unknown', type: 'click' });
  assert.deepEqual(heard, [], 'an id this page never made is ignored');
  deliver({ id: shown[0].id, type: 'click' });
  assert.deepEqual(heard, [['onclick', 'click', '/approvals/abc'], ['listener', 'click']]);
  deliver({ id: shown[0].id, type: 'click' });
  assert.equal(heard.length, 2, 'a notification is clicked once');
  assert.equal(await g.Notification.requestPermission(), 'granted');
});

test('close() from the page reaches main once', () => {
  const { g, shown, closed } = pageGlobal();
  installNotificationShim(g);
  const n = new g.Notification('One');
  n.close();
  n.close();
  assert.deepEqual(closed, [shown[0].id]);
});

test('without the bridge the page keeps its own Notification', () => {
  const { g } = pageGlobal({ bridge: false });
  const before = g.Notification;
  assert.equal(installNotificationShim(g), false);
  assert.equal(g.Notification, before);
});

test('the shipped source is self-contained: it installs in a bare context with only the bridge', () => {
  const { g, shown } = pageGlobal();
  const context = vm.createContext({ ...g });
  vm.runInContext(shimScript(), context);
  vm.runInContext("new Notification('Example agent replied', { body: 'Done.' })", context);
  assert.equal(shown.length, 1);
  assert.equal(context.Notification.__chela, true);
});

test('the preload exposes the shell hook and the shim bridge to the gateway page only', () => {
  const preload = stripComments(readFileSync(path.join(SRC, 'preload.cjs'), 'utf8'));
  const remote = preload.match(/if \(!isLocalPage\) \{[\s\S]*?\n\}/);
  assert.ok(remote, 'the remote-page block exists');
  for (const needle of [
    "ipcRenderer.sendSync('attention:script')",
    "exposeInMainWorld('openclawShell'",
    "focusWindow: () => ipcRenderer.invoke('shell:focus-window')",
    "exposeInMainWorld('__chelaNotifications'",
    'webFrame.executeJavaScript(attention.script)',
    "ipcRenderer.send('attention:injected'",
  ]) assert.ok(remote[0].includes(needle), 'the remote-page block carries ' + needle);
  const local = preload.slice(preload.indexOf('if (isLocalPage) {'));
  assert.ok(!local.includes('openclawShell'), "the app's own pages get no shell hook");
});

test('main serves the shim and the capability, and honours the bridge only from the gateway page', () => {
  const main = stripComments(readFileSync(path.join(SRC, 'main.js'), 'utf8'));
  assert.match(main, /ipcMain\.on\('attention:script', \(event\) => \{\s*event\.returnValue = \{ script: attention\.shimScript\(\), capabilities: \[\.\.\.attention\.CAPABILITIES\] \};/);
  assert.match(main, /ipcMain\.on\('attention:show', \(event, request\) => \{\s*if \(fromGatewayPage\(event\)\) attentionCenter\(\)\.show\(request\);/);
  assert.match(main, /ipcMain\.on\('attention:close', \(event, id\) => \{\s*if \(fromGatewayPage\(event\)\) attentionCenter\(\)\.close/);
  assert.match(main, /ipcMain\.handle\('shell:focus-window', \(event\) => \{\s*if \(!fromGatewayPage\(event\)\) return false;\s*focusForAttention\(\);/);
  const gate = main.slice(main.indexOf('function fromGatewayPage('), main.indexOf('function focusForAttention('));
  assert.ok(gate.includes('event.sender !== wc'), 'the sender is the live gateway page');
  assert.ok(gate.includes('origin === activeOrigin()'), 'at the active gateway origin');
  const focus = main.slice(main.indexOf('function focusForAttention('), main.indexOf('let attentionNotifications'));
  assert.ok(focus.includes('showMainWindow()'), 'a click restores, shows and focuses through the one path the tray uses');
});
