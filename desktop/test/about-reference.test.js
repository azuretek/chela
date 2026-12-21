// The gateway this app is connected to, named in About, read live.
//
// About used to name the Control UI from core/spec/upstream-reference.json, the pin
// our borrowed classes came from. That named a revision of our CSS rather than the
// gateway in front of the reader, and a gateway update changed nothing on it. The
// row now comes from the gateway page itself (core/spec/client-identity.json's
// gatewayRead), evaluated each time About asks for its state.
//
// Both halves of the wiring are silent when they break: a version written into
// main.js agrees on the day it is typed and never again, and a host that stops
// passing the gateway leaves the row undrawn while the page renders perfectly. So
// this reads the two ends rather than a value.
//
// `src/main.js` is Electron's entry and cannot be imported here, so this reads it
// the way the other desktop tests that reach it do (see dialogs.test.js).
//
// Run with: npm test

import test from 'node:test';
import assert from 'node:assert';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SRC = path.join(HERE, '..', 'src');

/** main.js with its comments removed, so a quoted version is not read as one. */
function code(file) {
  const src = fs.readFileSync(file, 'utf8');
  let out = '';
  let quote = null;
  for (let i = 0; i < src.length;) {
    const c = src[i];
    const next = src[i + 1];
    if (quote) {
      out += c;
      if (c === '\\') { out += next ?? ''; i += 2; continue; }
      if (c === quote) quote = null;
      i += 1;
      continue;
    }
    if (c === '/' && next === '/') { while (i < src.length && src[i] !== '\n') i += 1; continue; }
    if (c === '/' && next === '*') {
      i += 2;
      while (i < src.length && !(src[i] === '*' && src[i + 1] === '/')) i += 1;
      i += 2;
      continue;
    }
    if (c === '"' || c === "'" || c === '`') quote = c;
    out += c;
    i += 1;
  }
  return out;
}

const main = code(path.join(SRC, 'main.js'));

test('About reads the gateway live from its page, not from a bundled pin', () => {
  assert.match(main, /clientIdentity\.gatewayReadSource\(\)/,
    'main.js does not evaluate the shared gateway read, so About cannot name the running gateway');
  assert.match(main, /executeJavaScript\(clientIdentity\.gatewayReadSource\(\)/,
    'the read is not evaluated on the gateway page');
  assert.match(main, /gateway:\s*liveGatewayIdentity/,
    'the About state carries no gateway, which is the key the shared page draws the rows from');
  assert.match(main, /ipcMain\.handle\('app:about',\s*async/,
    'About answers without re-reading the gateway, so an update would show a stale row');
  assert.doesNotMatch(main, /upstream-reference\.json/,
    'main.js still reads the pin, which names our CSS revision rather than the running gateway');
});

test('main.js writes no gateway version of its own', () => {
  assert.doesNotMatch(main, /\b20\d\d\.\d+\.\d+\b/,
    'main.js holds a version literal, which is a static copy of what the gateway reports');
});

test('the gateway page receives this client identity at document start', () => {
  assert.match(main, /ipcMain\.on\('client-identity:script'/,
    'main.js does not answer the preload for the client identity script');
  const preload = fs.readFileSync(path.join(SRC, 'preload.cjs'), 'utf8');
  assert.match(preload, /sendSync\('client-identity:script'\)/,
    'the preload does not install the client identity');
});
