// The Control UI's device identity on the desktop (core/spec/device-identity.json),
// proven equivalent to the phone's seed and capture bridge (issue 208).
//
// The phone needs a bridge because a WKWebView's localStorage is wiped by an
// uninstall, so it copies the page's keypair to the Keychain and seeds it back in
// at document start. The desktop substitutes Chromium origin storage for that
// bridge: the page's localStorage lives in the default session, on disk under the
// userData directory, which a relaunch, an upgrade and a product rename all keep.
// The outcome the spec asks for is the same one, the key the page reads as it
// boots holds the identity it wrote last time, so the gateway recognises the
// device and does not ask to pair again. Each test below holds one link of that
// chain, and a change that broke any one of them would mint a new device.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import * as profile from '../src/profile.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.join(HERE, '..', '..');
const SRC = path.join(HERE, '..', 'src');
const spec = JSON.parse(fs.readFileSync(path.join(REPO, 'core', 'spec', 'device-identity.json'), 'utf8'));

const uncommented = (s) => s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|\s)\/\/.*$/gm, '$1');
const sources = () => fs.readdirSync(SRC)
  .filter((name) => /\.(js|cjs|mjs)$/.test(name))
  .map((name) => ({ name, text: uncommented(fs.readFileSync(path.join(SRC, name), 'utf8')) }));
const main = () => uncommented(fs.readFileSync(path.join(SRC, 'main.js'), 'utf8'));

/** The body of a function in main.js, from its declaration to the next top-level one. */
function functionBody(text, name) {
  const start = text.indexOf('function ' + name + '(');
  assert.ok(start >= 0, 'main.js declares ' + name);
  const next = text.slice(start + 1).search(/\n(?:async )?function /);
  return next < 0 ? text.slice(start) : text.slice(start, start + 1 + next);
}

test('the gateway page keeps its localStorage in the default session, which is on disk under userData', () => {
  const view = functionBody(main(), 'createGatewayView');
  // A partition or an in-memory session is exactly the fault the session section
  // of main.js records: a per-entry partition threw the identity away whenever
  // the entry changed, so the gateway saw a new device.
  assert.doesNotMatch(view, /\bpartition\s*:/, 'the gateway view names no partition');
  assert.doesNotMatch(view, /\bsession\s*:/, 'the gateway view is handed no session of its own');
  assert.doesNotMatch(main(), /fromPartition\s*\(/, 'no partition session is made anywhere in main');
  assert.match(main(), /configureSession\(session\.defaultSession\b/, 'the session the page runs in is the default one');
});

test('the userData directory the default session lives in is fixed before the app is ready, and an isolated run keeps its own', () => {
  const text = main();
  assert.match(text, /app\.setPath\('userData', migration\.to\)/, 'userData is pinned to the migrated profile');
  assert.match(text, /hasSwitch\('user-data-dir'\)/, 'a harness that pins userData is left alone');
  assert.ok(text.indexOf("app.setPath('userData'") < text.indexOf('app.whenReady('), 'the path is fixed before anything opens the profile');
});

test('nothing on the desktop clears the page storage or touches the identity key', () => {
  for (const { name, text } of sources()) {
    assert.doesNotMatch(text, /clearStorageData\s*\(|clearData\s*\(/, name + ' clears site storage, which would drop the identity');
    // The page alone owns the key: it mints, reads and writes it. A desktop file
    // that named it would be a second owner, and the only things a second owner
    // can do here are overwrite or delete it.
    assert.ok(!text.includes(spec.storageKey), name + ' names ' + spec.storageKey + ', which only the page writes');
  }
});

test('the desktop installs no seed or capture bridge, because its storage already persists', () => {
  for (const { name, text } of sources()) {
    assert.ok(!text.includes(spec.seedGlobal), name + ' seeds the identity, which only a client with wiped storage needs');
    assert.ok(!text.includes(spec.messageName), name + ' captures the identity, which only a client with wiped storage needs');
    assert.ok(!/core\/device-identity\.js/.test(text), name + ' imports the bridge module');
  }
});

test('★ the identity one launch wrote is the one the next launch reads, across a relaunch and a product rename', () => {
  const appData = fs.mkdtempSync(path.join(os.tmpdir(), 'chela-identity-'));
  try {
    // The page's localStorage as Chromium keeps it under userData: a leveldb log
    // holding the one key and the keypair the page minted. The bytes are opaque
    // here exactly as they are to the desktop; what matters is that they are
    // still the same bytes where the next launch looks.
    const identity = JSON.stringify({ version: 1, deviceId: 'example-device', publicKey: 'cHVibGlj', privateKey: 'cHJpdmF0ZQ' });
    const storage = path.join('Local Storage', 'leveldb', '000003.log');
    const previous = path.join(appData, profile.PREVIOUS_NAMES[0]);
    fs.mkdirSync(path.join(previous, path.dirname(storage)), { recursive: true });
    fs.writeFileSync(path.join(previous, storage), '_https://gateway.example\u0000\u0001' + spec.storageKey + '\u0001' + identity);

    // The first launch after a rename moves the whole profile, site storage with it.
    const moved = profile.migrate(appData);
    assert.equal(moved.status, 'migrated');
    const current = path.join(moved.to, storage);
    assert.ok(fs.readFileSync(current, 'utf8').endsWith(spec.storageKey + '\u0001' + identity), 'the identity arrived intact under the current name');

    // Every launch after it finds the profile already in place and leaves it alone.
    const again = profile.migrate(appData);
    assert.equal(again.status, 'already-current');
    assert.equal(again.to, moved.to, 'the next launch reads the same directory');
    assert.ok(fs.readFileSync(current, 'utf8').endsWith(identity), 'a relaunch does not rewrite the identity');
  } finally {
    fs.rmSync(appData, { recursive: true, force: true });
  }
});
