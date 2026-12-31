// An agent is waiting and Núcleo is not in front: the OS is told, by Núcleo, and a
// click lands on the item (#193).
//
//   npx electron scripts/test-attention-notify.mjs [--shots DIR]
//
// Linux only, under a display (xvfb-run) and on a session bus the run owns (CI's
// dbus-launch bus, or `dbus-run-session -- ...`). Never on a person's desktop
// session, and it cannot be by accident: its stand-in notification server must
// OWN org.freedesktop.Notifications, which a session with a real notification
// daemon already has, so there the run refuses before the app starts.
//
// WHY THIS EXISTS. The unit tests (test/attention.test.js) hold the rules still,
// but what reaches the OS is decided inside Electron, and that is where the faults
// live: which name the notification server is told the sender is, whether the app
// icon reaches it, whether a click comes back at all, and whether the page can
// tell that the window it is in has gone to the tray. So this runs the real app
// and reads the D-Bus traffic itself. The stand-in records every Notify call as
// sent and clicks a notification the way a notification server does
// (ActionInvoked "default"), see scripts/lib/notification-server.py.
//
// WHAT IS DRIVEN, over a stub Control UI that does what the Control UI does with
// the `notifications.local` capability: it raises `new Notification(...)` with the
// item's path in `data`, and its click handler calls openclawShell.focusWindow()
// and then opens that path.
//
//   1. The gateway page is told it is inside Núcleo: openclawShell carries
//      notifications.local and focusWindow, and Notification is the app's.
//   2. With the window sent to the tray, the page reads itself as hidden, which is
//      what the Control UI's "quiet while you are looking" rule reads.
//   3. A notification raised then reaches the server ONCE, named as coming from
//      Núcleo, with the page's title and body and the app's icon, and a default
//      action to click.
//   4. Clicking it brings the window back from the tray and the page opens the
//      item's path, and the page hears the click once.

import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

import { product } from '../../core/naming.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const flag = (name, fallback = null) => {
  const i = process.argv.indexOf('--' + name);
  return i === -1 ? fallback : process.argv[i + 1];
};
const SHOTS = flag('shots');
if (SHOTS) fs.mkdirSync(SHOTS, { recursive: true });
const NEWLINE = String.fromCharCode(10);

const { app, BrowserWindow, webContents } = await import('electron');

let failed = false;
function check(name, ok, detail) {
  if (ok) console.log('OK   ' + name);
  else { console.error('FAIL ' + name + ': ' + detail); failed = true; }
}
function refuse(why) {
  console.error('FAIL harness: ' + why);
  app.exit(2);
  throw new Error(why);
}

if (process.platform !== 'linux') refuse('Linux only: this reads the freedesktop notification protocol, which only Linux speaks');
if (!process.env.DBUS_SESSION_BUS_ADDRESS) refuse('no session bus; run under dbus-run-session or a dbus-launch bus');

// The stand-in comes up BEFORE the app, so the app's first notification finds it.
const server = spawn('python3', [path.join(HERE, 'lib', 'notification-server.py')], { stdio: ['pipe', 'pipe', 'inherit'] });
const seen = [];
const waiters = [];
readline.createInterface({ input: server.stdout }).on('line', (line) => {
  let value;
  try { value = JSON.parse(line); } catch { return; }
  seen.push(value);
  console.log('dbus ' + line);
  for (const w of [...waiters]) if (w.test(value)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(value); }
});
const delay = (ms) => new Promise((r) => setTimeout(r, ms));
function next(test, ms) {
  const found = seen.find(test);
  if (found) return Promise.resolve(found);
  return Promise.race([
    new Promise((resolve) => waiters.push({ test, resolve })),
    delay(ms).then(() => null),
  ]);
}
const ready = await next((v) => 'ready' in v, 10000);
if (!ready || ready.ready !== true) {
  server.kill();
  refuse('the stand-in could not own org.freedesktop.Notifications (' + JSON.stringify(ready) + '); this bus already has a notification server, so it is not one this run owns');
}

const PORT = 19243;
const ADDRESS = 'http://127.0.0.1:' + PORT + '/';
const PAGE = [
  '<!doctype html>',
  '<html data-openclaw-control-ui-build-id="stub-1" data-theme="dark" data-theme-mode="dark">',
  '<head><meta charset="utf-8"><title>Stub Control UI</title>',
  '<style>html, body { margin: 0; height: 100%; background: #0b0d12; color: #e8eef4; font: 14px system-ui; }</style>',
  '</head><body><main><h1>Stub Control UI</h1><p id="where">chat</p></main>',
  '<script>',
  // What the Control UI does with the capability: raise the alert, and on click
  // bring the window forward through the shell hook and open the item.
  'window.__probe = { clicks: 0, errors: 0, opened: null, focusAnswer: null, raise(title, body, path) {',
  '  const n = new Notification(title, { body, tag: "session:media-cleanup", data: { path } });',
  '  n.onerror = () => { window.__probe.errors += 1; };',
  '  n.onclick = async () => {',
  '    window.__probe.clicks += 1;',
  '    window.__probe.focusAnswer = await window.openclawShell.focusWindow();',
  '    location.hash = n.data.path;',
  '    window.__probe.opened = location.hash;',
  '    document.getElementById("where").textContent = n.data.path;',
  '  };',
  '  return true;',
  '} };',
  '</script></body>',
  '</html>',
].join(NEWLINE);

const PROFILE = fs.mkdtempSync(path.join(os.tmpdir(), 'claw-attention-'));
app.setPath('userData', PROFILE);
app.commandLine.appendSwitch('user-data-dir', PROFILE);

const stub = http.createServer((_req, res) => {
  res.writeHead(200, { 'content-type': 'text/html', 'cache-control': 'no-store' });
  res.end(PAGE);
});
await new Promise((resolve) => stub.listen(PORT, '127.0.0.1', resolve));

fs.writeFileSync(path.join(PROFILE, 'config.json'), JSON.stringify({
  gateways: [{ id: 'gw-stub', label: 'Stub gateway', url: ADDRESS }],
  activeGatewayId: 'gw-stub',
  themeByGateway: {},
}, null, 2) + NEWLINE);

const WATCHDOG_MS = 90000;
setTimeout(() => {
  console.error('FAIL harness: still running after ' + (WATCHDOG_MS / 1000) + 's');
  server.kill();
  app.exit(1);
}, WATCHDOG_MS).unref();

console.log('note loading the app');
await import('../src/main.js');
console.log('note app loaded');

const gatewayPage = () => webContents.getAllWebContents().find((wc) => !wc.isDestroyed() && wc.getURL().startsWith(ADDRESS)) || null;
const ask = (wc, script, ms = 3000) => Promise.race([
  wc.executeJavaScript(script, true).catch((err) => ({ error: String(err && err.message) })),
  delay(ms).then(() => null),
]);
async function until(test, ms) {
  const deadline = Date.now() + ms;
  while (Date.now() < deadline) {
    const value = await test();
    if (value) return value;
    await delay(100);
  }
  return null;
}
const mainWindow = () => BrowserWindow.getAllWindows().filter((w) => !w.isDestroyed()).sort((a, b) => b.getBounds().width - a.getBounds().width)[0] || null;
async function shot(name) {
  if (!SHOTS) return;
  const win = mainWindow();
  if (!win || !win.isVisible()) return;
  const image = await win.webContents.capturePage().catch(() => null);
  const wc = gatewayPage();
  const pageImage = wc ? await wc.capturePage().catch(() => null) : null;
  const png = (pageImage && !pageImage.isEmpty() ? pageImage : image)?.toPNG();
  if (png) fs.writeFileSync(path.join(SHOTS, name + '.png'), png);
}

// The checks run once the app is ready, from the ready callback rather than from
// the top level of this module: Electron does not emit ready until the entry
// module's top-level awaits have settled, so awaiting the app at the top level
// waits on itself (measured: app.isReady() stayed false for the whole 90s
// watchdog). Every other harness here is shaped the same way.
app.whenReady().then(async () => {
  let lastNote = 0;
  const wc = await until(async () => {
    if (Date.now() - lastNote > 5000) {
      lastNote = Date.now();
      console.log('note waiting for the gateway page: ready=' + app.isReady() + ' pages=' + JSON.stringify(webContents.getAllWebContents().map((w) => w.getURL().slice(0, 60))));
    }
    const candidate = gatewayPage();
    if (!candidate || candidate.isLoading()) return null;
    return (await ask(candidate, 'typeof window.__probe === "object"')) === true ? candidate : null;
  }, 30000);
  if (!wc) {
    check('the stub Control UI loads', false, 'no gateway page with the probe within 30s');
    server.kill();
    app.exit(1);
    return;
  }

  // 1. The page is told it is inside Núcleo.
  const shell = await ask(wc, 'JSON.stringify({ caps: window.openclawShell && window.openclawShell.capabilities, focus: typeof (window.openclawShell && window.openclawShell.focusWindow), chela: Notification.__chela === true, permission: Notification.permission })');
  const told = shell ? JSON.parse(shell) : {};
  check('the page reads the notifications.local capability from openclawShell', Array.isArray(told.caps) && told.caps.includes('notifications.local'), JSON.stringify(told));
  check('the page has the focusWindow hook', told.focus === 'function', JSON.stringify(told));
  check('the page Notification is the app one, already permitted', told.chela === true && told.permission === 'granted', JSON.stringify(told));
  await shot('1-page-in-front');

  // 2. Sent to the tray, the page reads itself as hidden.
  const win = mainWindow();
  win.hide();
  const hidden = await until(async () => {
    const v = await ask(wc, 'JSON.stringify({ visibility: document.visibilityState, hidden: document.hidden, focus: document.hasFocus() })');
    const parsed = v ? JSON.parse(v) : null;
    return parsed && parsed.hidden ? parsed : null;
  }, 5000);
  check('with the window in the tray the page reads itself as hidden', Boolean(hidden), 'document.hidden never became true within 5s');
  console.log('page while in the tray: ' + JSON.stringify(hidden));

  // 3. One notification, from Núcleo, with the app icon and a default action.
  const TITLE = 'Example agent needs approval · Media cleanup';
  const BODY = 'Waiting for you to allow or deny a command.';
  const before = seen.filter((v) => 'notify' in v).length;
  await ask(wc, 'window.__probe.raise(' + JSON.stringify(TITLE) + ', ' + JSON.stringify(BODY) + ', "#/approvals/approval-1")');
  const sent = await next((v) => 'notify' in v && v.summary === TITLE, 10000);
  await delay(500);
  const count = seen.filter((v) => 'notify' in v).length - before;
  // The shim fires error on the page object when the app cannot show one at all,
  // which on Linux means Electron found no libnotify, so a host missing it is named
  // as that rather than as a silent zero.
  const heard = sent ? null : await ask(wc, 'JSON.stringify(window.__probe)');
  check('the notification reaches the notification server', Boolean(sent), 'no Notify within 10s; the page heard ' + heard + (heard && JSON.parse(heard).errors ? ' (an error event: this host cannot show notifications, is libnotify4 installed?)' : ''));
  check('exactly once', count === 1, count + ' Notify calls');
  if (sent) {
    check('named as coming from ' + product, sent.app_name === product, 'app_name was ' + JSON.stringify(sent.app_name));
    check('with the page title and body', sent.summary === TITLE && sent.body === BODY, JSON.stringify({ summary: sent.summary, body: sent.body }));
    const image = sent.hints['image-data'] || sent.hints['image_data'] || sent.hints['icon_data'];
    check('with the app icon', Boolean(image && image.image) || Boolean(sent.app_icon), 'no image hint and no app_icon: ' + JSON.stringify(sent.hints));
    check('with a default action to click', sent.actions.includes('default'), 'actions ' + JSON.stringify(sent.actions));
  }

  // 4. A click brings the window back and the page opens the item.
  if (sent) {
    server.stdin.write('click ' + sent.notify + NEWLINE);
    const back = await until(async () => (win.isVisible() ? true : null), 5000);
    check('the click brings the window back from the tray', Boolean(back), 'still hidden 5s after the click');
    const opened = await until(async () => {
      const v = await ask(wc, 'JSON.stringify(window.__probe)');
      const parsed = v ? JSON.parse(v) : null;
      return parsed && parsed.opened ? parsed : null;
    }, 5000);
    check('the page opens the item it raised', opened && opened.opened === '#/approvals/approval-1', JSON.stringify(opened));
    check('the page hears the click once', opened && opened.clicks === 1, JSON.stringify(opened));
    check('the shell hook answered from the gateway page', opened && opened.focusAnswer === true, JSON.stringify(opened));
    console.log('window after the click: ' + JSON.stringify({ visible: win.isVisible(), focused: win.isFocused(), minimized: win.isMinimized() }));
    await delay(300);
    await shot('2-after-click');
  }

  server.stdin.write('quit' + NEWLINE);
  server.kill();
  stub.close();
  console.log(failed ? 'attention-notify: FAILED' : 'attention-notify: all checks passed');
  app.exit(failed ? 1 : 0);
}).catch((err) => {
  console.error('FAIL harness: ' + ((err && err.stack) || err));
  server.kill();
  app.exit(1);
});
