// The update prompt on the desktop: a gateway that supports only newer builds than
// this one says so on screen, with its own link, and stops saying so when it does not.
//
//   npx electron scripts/test-client-support.mjs [--shots DIR]
//
// WHY THIS EXISTS. core/test/client-support.test.js holds the rule and the page
// script still, and desktop/test/client-support.test.js the wiring, but whether the
// banner actually shows the prompt is decided in the running app: the preload has to
// install the script before the page runs, the page's post has to reach main from
// the live gateway page, and the banner's button has to open the gateway's link.
// So this runs the real app over a stub Control UI that does exactly what the
// Control UI does on every hello: defines __NUCLEO_GATEWAY_IDENTITY__ with the
// hello's entry for this app and dispatches nucleo:gateway-identity on window.
//
//   1. The page script is installed at document start.
//   2. An entry whose minimum is above this build raises the prompt in the banner,
//      with the gateway's words and its button.
//   3. The button opens the link the gateway sent, and nothing else.
//   4. A publish with no entry (an older gateway, or one that lists no minimum for
//      this app) takes the prompt down, and an entry this build meets raises none.

import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';

const flag = (name, fallback = null) => {
  const i = process.argv.indexOf('--' + name);
  return i === -1 ? fallback : process.argv[i + 1];
};
const SHOTS = flag('shots');
if (SHOTS) fs.mkdirSync(SHOTS, { recursive: true });
const NEWLINE = String.fromCharCode(10);

const electron = await import('electron');
const { app, BrowserWindow, webContents, shell } = electron;

let failed = false;
function check(name, ok, detail) {
  if (ok) console.log('OK   ' + name);
  else { console.error('FAIL ' + name + ': ' + detail); failed = true; }
}

// A run from source reports no stamped version, which rightly gets no prompt
// (core/spec/client-support.json, unversioned). This run is a dev build, as the
// release workflow stamps one, so the rule has a version to compare.
const STAMPED = '0.0.1-dev.440.eccfd0ca61';
app.getVersion = () => STAMPED;

// The button's effect, recorded rather than performed: a harness must not open a browser.
const opened = [];
shell.openExternal = async (url) => { opened.push(String(url)); };

const PORT = 19251;
const ADDRESS = 'http://127.0.0.1:' + PORT + '/';
const RELEASES = 'https://github.com/azuretek/nucleo-client/releases';
const PAGE = [
  '<!doctype html>',
  '<html data-openclaw-control-ui-build-id="stub-1" data-theme="dark" data-theme-mode="dark">',
  '<head><meta charset="utf-8"><title>Stub Control UI</title>',
  '<style>html, body { margin: 0; height: 100%; background: #0b0d12; color: #e8eef4; font: 14px system-ui; }</style>',
  '</head><body><main><h1>Stub Control UI</h1></main>',
  '<script>',
  // What ui/src/lib/product-identity.ts publishGatewayIdentity does on every hello.
  'window.__probe = { publish(client) {',
  '  Object.defineProperty(window, "__NUCLEO_GATEWAY_IDENTITY__", { value: Object.freeze({ product: "Núcleo", gateway: { version: "0.0.1-dev.999" }, webApp: {}, client }), configurable: true });',
  '  window.dispatchEvent(new Event("nucleo:gateway-identity"));',
  '  return true;',
  '} };',
  '</script></body>',
  '</html>',
].join(NEWLINE);

const entry = (minVersion) => ({
  id: 'nucleo-desktop',
  minVersion,
  capabilities: ['client-identity', 'gateway-identity'],
  installUrl: 'https://nucleo.azuretek.com/clients',
  releasesUrl: RELEASES,
});

const PROFILE = fs.mkdtempSync(path.join(os.tmpdir(), 'claw-client-support-'));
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
  app.exit(1);
}, WATCHDOG_MS).unref();

await import('../src/main.js');

const delay = (ms) => new Promise((r) => setTimeout(r, ms));
const gatewayPage = () => webContents.getAllWebContents().find((wc) => !wc.isDestroyed() && wc.getURL().startsWith(ADDRESS)) || null;
const bannerPage = () => webContents.getAllWebContents().find((wc) => !wc.isDestroyed() && wc.getURL().includes('banner.html')) || null;
const ask = (wc, script, ms = 3000) => Promise.race([
  wc.executeJavaScript(script, true).catch((err) => ({ error: String(err && err.message) })),
  delay(ms).then(() => null),
]);
// Bounded by its deadline and ended by the state it reads.
async function until(test, ms) {
  const deadline = Date.now() + ms;
  while (Date.now() < deadline) {
    const value = await test();
    if (value) return value;
    await delay(100);
  }
  return null;
}
const bannerText = async () => {
  const b = bannerPage();
  if (!b) return '';
  const text = await ask(b, 'document.body ? document.body.innerText : ""');
  return typeof text === 'string' ? text : '';
};
const mainWindow = () => BrowserWindow.getAllWindows().filter((w) => !w.isDestroyed()).sort((a, b) => b.getBounds().width - a.getBounds().width)[0] || null;
async function shot(name) {
  if (!SHOTS) return;
  const win = mainWindow();
  if (!win) return;
  const image = await win.webContents.capturePage().catch(() => null);
  if (image && !image.isEmpty()) fs.writeFileSync(path.join(SHOTS, name + '.png'), image.toPNG());
}

app.whenReady().then(async () => {
  console.log('note running as version ' + app.getVersion());
  const wc = await until(async () => {
    const candidate = gatewayPage();
    if (!candidate || candidate.isLoading()) return null;
    return (await ask(candidate, 'typeof window.__probe === "object"')) === true ? candidate : null;
  }, 30000);
  if (!wc) {
    check('the stub Control UI loads', false, 'no gateway page with the probe within 30s');
    app.exit(1);
    return;
  }

  // 1.
  check('the page script is installed at document start', (await ask(wc, 'window.__nucleoClientSupport === true')) === true, 'window.__nucleoClientSupport is not set');

  // 2.
  await ask(wc, 'window.__probe.publish(' + JSON.stringify(entry('999.0.0')) + ')');
  const raised = await until(async () => {
    const text = await bannerText();
    return text.includes('older than your gateway supports') ? text : null;
  }, 10000);
  check('a gateway that needs a newer build raises the prompt', Boolean(raised), 'banner reads ' + JSON.stringify(await bannerText()));
  check('the prompt names the minimum the gateway sent', Boolean(raised && raised.includes('999.0.0')), JSON.stringify(raised));
  check('and the version running', Boolean(raised && raised.includes('0.0.1-dev.440')), JSON.stringify(raised));
  check('the prompt offers its button', Boolean(raised && raised.includes('Get the update')), JSON.stringify(raised));
  await delay(600);
  await shot('client-support-prompt');

  // 3.
  const pressed = await ask(bannerPage(), '(() => { const b = [...document.querySelectorAll("button")].find((el) => el.textContent.trim() === "Get the update"); if (!b) return false; b.click(); return true; })()');
  check('the button is on the card', pressed === true, JSON.stringify(pressed));
  await until(async () => opened.length > 0, 5000);
  check('the button opens the link the gateway sent', opened.length === 1 && opened[0] === RELEASES, JSON.stringify(opened));

  // 4.
  await ask(wc, 'window.__probe.publish(null)');
  const cleared = await until(async () => !(await bannerText()).includes('older than your gateway supports'), 10000);
  check('a publish with no entry takes the prompt down', cleared === true, 'banner still reads ' + JSON.stringify(await bannerText()));
  // A dev build sorts below its own release, so the floor this build meets is an earlier dev build.
  await ask(wc, 'window.__probe.publish(' + JSON.stringify(entry('0.0.1-dev.1')) + ')');
  await delay(1500);
  check('an entry this build meets raises no prompt', !(await bannerText()).includes('older than your gateway supports'), JSON.stringify(await bannerText()));
  await shot('client-support-cleared');

  stub.close();
  console.log(failed ? 'RESULT fail' : 'RESULT pass');
  app.exit(failed ? 1 : 0);
});
