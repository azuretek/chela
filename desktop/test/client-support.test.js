// The update prompt's wiring on the desktop (core/client-support.js, whose rule and
// page script core/test/client-support.test.js holds): the preload installs the
// shared script and the global it posts to, main reads a post only from the live
// gateway page and decides with the shared rule for this platform, and the banner's
// button opens the link the gateway sent. scripts/test-client-support.mjs runs the
// same path in the real app.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { COMMAND, FALLBACK_HANDLER, NOTICE_ID, SCRIPT } from '../../core/client-support.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.join(HERE, '..', 'src');
const main = readFileSync(path.join(SRC, 'main.js'), 'utf8');
const preload = readFileSync(path.join(SRC, 'preload.cjs'), 'utf8');

test('main hands the preload the shared script and the global it posts to', () => {
  assert.match(main, /ipcMain\.on\('client-support:script', \(event\) => \{\s*event\.returnValue = \{ script: clientSupport\.SCRIPT, handler: clientSupport\.FALLBACK_HANDLER \};/);
  assert.ok(SCRIPT.includes(FALLBACK_HANDLER), 'the script posts to the global main names');
});

test('the preload exposes that global and installs the script at document start', () => {
  assert.match(preload, /ipcRenderer\.sendSync\('client-support:script'\)/);
  assert.match(preload, /contextBridge\.exposeInMainWorld\(String\(injection\.handler\), \{\s*postMessage: \(body\) => \{\s*try \{ ipcRenderer\.send\('client-support:report', JSON\.stringify\(body\)\);/);
  const block = preload.slice(preload.indexOf("sendSync('client-support:script')"));
  assert.match(block, /webFrame\.executeJavaScript\(injection\.script\)/);
  assert.match(preload, /ipcRenderer\.send\('client-support:injected', supportReport\)/, 'an install that failed is reported, never silent');
});

test('main reads a post only from the live gateway page, and decides with the shared rule for the desktop', () => {
  assert.match(main, /ipcMain\.on\('client-support:report', \(event, json\) => \{\s*if \(fromGatewayPage\(event\)\) applyClientSupport\(json\);/);
  const apply = main.slice(main.indexOf('function applyClientSupport'), main.indexOf('function forgetClientSupportUnless'));
  assert.match(apply, /clientIdentity\.identityOf\(\{ product, client: desktopClient\.shorthand, buildVersion: app\.getVersion\(\) \}\)/, 'the version compared is the one the page is told');
  assert.match(apply, /clientSupport\.prompt\(\{ current: version, support: clientSupport\.readSupport\(body\), platform: 'desktop' \}\)/);
  assert.match(apply, /setNotice\(CLIENT_SUPPORT_NOTICE, decision\.notice\)/);
  assert.match(main, /const CLIENT_SUPPORT_NOTICE = clientSupport\.NOTICE_ID;/, 'the id is the shared one, named once');
  assert.match(apply, /forgetClientSupportUnless\(null\)/, 'a post with nothing to say takes the prompt down');
  assert.equal(NOTICE_ID, 'client-support');
});

test('the button opens the link the gateway sent, and a different gateway takes the prompt down', () => {
  assert.match(main, /\[clientSupport\.COMMAND\]: \(\) => \{ if \(clientSupportPrompt\) void shell\.openExternal\(clientSupportPrompt\.url\); \}/);
  assert.equal(COMMAND, 'client-update');
  const load = main.slice(main.indexOf('function loadActiveGateway'), main.indexOf('function loadActiveGateway') + 1200);
  assert.match(load, /forgetClientSupportUnless\(gw \? originOf\(gw\.url\) : null\)/);
});
