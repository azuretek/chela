// The reconnect-resume marker on the desktop (core/spec/reconnect-resume-shim.json),
// proven equivalent to the phone's shim (issue 208).
//
// The page puts the reserved marker on the first chat.send after a reconnect, and
// the gateway strips it only for a browser operator client. The phone connects
// with a native descriptor the gateway does not strip for, so it installs a shim
// that drops the marker itself. The desktop substitutes the gateway's own strip
// for that shim: it hands the page no descriptor, so the Control UI connects as
// the browser client it is (its connect plan defaults the id to
// openclaw-control-ui), and the marker reaches the gateway to be stripped there.
// The outcome is the same, a send after a reconnect is accepted, and it rests on
// two facts this file holds: the desktop never changes the page's descriptor, and
// it never rewrites the marker itself.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

import * as pairing from '../src/pairing.js';
import * as attention from '../src/attention.js';
import * as withdrawals from '../src/withdrawals.js';
import { storageDiagnosticScript } from '../src/storage-diagnostics.js';
import * as promptMetadata from '../../core/prompt-metadata.js';
import * as outboxReconcile from '../../core/outbox-reconcile.js';
import * as clientIdentity from '../../core/client-identity.js';
import * as clientSupport from '../../core/client-support.js';
import * as appFrameInset from '../../core/app-frame-inset.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.join(HERE, '..', '..');
const SRC = path.join(HERE, '..', 'src');
const spec = JSON.parse(readFileSync(path.join(REPO, 'core', 'spec', 'reconnect-resume-shim.json'), 'utf8'));
const nativeAuth = JSON.parse(readFileSync(path.join(REPO, 'core', 'spec', 'native-control-auth.json'), 'utf8'));

// The id the Control UI connects with when no client hands it one: OpenClaw's
// ui/src/api/gateway-connect-plan.ts takes GATEWAY_CLIENT_NAMES.CONTROL_UI, and
// isOperatorUiClient in src/utils/message-channel.ts is the strip's gate on it.
const BROWSER_CLIENT_ID = 'openclaw-control-ui';

/**
 * Every script the desktop puts into the gateway page, by the preload channel it
 * travels on, built the way main builds it.
 */
function servedScripts() {
  return {
    'storage:script': [storageDiagnosticScript()],
    'pairing:script': pairing.injectedSources(),
    'frame:inset-script': [appFrameInset.installation({})],
    'client-identity:script': [clientIdentity.installation(clientIdentity.identityOf({ product: 'Núcleo', client: 'desktop', buildVersion: '1.2.3' }))],
    'outbox:reconcile-script': [outboxReconcile.reconcileScript()],
    'prompt-metadata:script': [promptMetadata.clientScript({ enabled: true, block: 'Desktop context' })],
    'attention:script': [attention.shimScript()],
    'withdrawals:script': [withdrawals.injection().script],
    'client-support:script': [clientSupport.SCRIPT],
  };
}

test('the scripts this file checks are every script the preload puts into the gateway page', () => {
  const preload = readFileSync(path.join(SRC, 'preload.cjs'), 'utf8');
  const channels = [...preload.matchAll(/sendSync\('([^']+)'\)/g)].map((m) => m[1]).filter((c) => /script$/.test(c));
  assert.deepEqual(channels.sort(), Object.keys(servedScripts()).sort(), 'a new page script has to be added here, so it is checked too');
});

test('the desktop installs no shim and no native descriptor, so the page connects as the browser client', () => {
  for (const [channel, scripts] of Object.entries(servedScripts())) {
    for (const script of scripts) {
      assert.ok(!script.includes(spec.reservedProperty), channel + ' touches the reserved marker');
      assert.ok(!script.includes(spec.global), channel + ' installs the shim');
      assert.ok(!script.includes(nativeAuth.global), channel + ' hands the page a native descriptor, which the gateway does not strip for');
    }
  }
  for (const name of readdirSync(SRC).filter((n) => /\.(js|cjs|mjs)$/.test(n))) {
    const text = readFileSync(path.join(SRC, name), 'utf8');
    assert.ok(!/reconnect-resume-shim/.test(text.replace(/\/\/.*$/gm, '')), name + ' imports the shim');
  }
});

/**
 * The gateway page with every socket wrapper the desktop installs, in the order
 * the preload installs them. Each frame the page writes is recorded as the
 * string that reached the wire.
 */
function page() {
  const wire = [];
  class NativeSocket {
    constructor(url) { this.url = url; this.listeners = {}; this.readyState = 1; }
    addEventListener(type, fn) { (this.listeners[type] ||= []).push(fn); }
    removeEventListener() {}
    send(data) { wire.push(data); }
    close() { this.readyState = 3; for (const fn of this.listeners.close || []) fn({ code: 1006, reason: '' }); }
  }
  class MessageEvent { constructor(type, init) { this.type = type; Object.assign(this, init || {}); } }
  // The login gate's Connect watcher rides the pairing channel and waits for the
  // document; it touches no socket, so a document that never loads is enough.
  const document = { readyState: 'loading', addEventListener() {}, removeEventListener() {}, querySelector: () => null };
  const context = { WebSocket: NativeSocket, MessageEvent, document, location: { href: 'https://gateway.example/chat' }, setTimeout, clearTimeout, setInterval: () => 0, console };
  context.window = context;
  vm.createContext(context);
  const scripts = servedScripts();
  for (const channel of ['pairing:script', 'outbox:reconcile-script', 'prompt-metadata:script']) {
    for (const script of scripts[channel]) vm.runInContext(script, context);
  }
  assert.notEqual(context.WebSocket, NativeSocket, 'the desktop wrappers are installed, so the frames below pass through them');
  return { open: (url) => vm.runInContext('new WebSocket(' + JSON.stringify(url) + ')', context), wire };
}

const connectFrame = (id) => JSON.stringify({
  type: 'req', id, method: 'connect',
  params: { minProtocol: 3, maxProtocol: 3, client: { id: BROWSER_CLIENT_ID, version: 'control-ui', platform: 'MacIntel', mode: 'webchat' }, role: 'operator' },
});
const resumedSend = (id) => JSON.stringify({
  type: 'req', id, method: spec.method,
  params: { sessionKey: 'agent:main:main', message: 'hello', idempotencyKey: 'key-' + id, [spec.reservedProperty]: true },
});

test('★ a send after a reconnect reaches the gateway from the browser client, with the marker its strip removes', () => {
  const { open, wire } = page();
  const first = open('wss://gateway.example/');
  first.send(connectFrame('c1'));
  first.close();
  // The reconnect: a new socket, a new connect, then the resumed send.
  const second = open('wss://gateway.example/');
  second.send(connectFrame('c2'));
  second.send(resumedSend('s1'));

  const frames = wire.map((data) => JSON.parse(data));
  const connects = frames.filter((f) => f.method === 'connect');
  assert.equal(connects.length, 2, 'both connects reached the wire');
  for (const c of connects) assert.equal(c.params.client.id, BROWSER_CLIENT_ID, 'the descriptor is the page\'s own browser one, which the gateway strips the marker for');
  const sent = frames.find((f) => f.method === spec.method);
  assert.ok(sent, 'the resumed send reached the wire');
  assert.equal(sent.params[spec.reservedProperty], true, 'the desktop leaves the marker to the gateway rather than rewriting the page frame');
  assert.equal(sent.params.sessionKey, 'agent:main:main');
  assert.match(sent.params.message, /hello$/, 'the message is the page\'s own, with only the client context the desktop adds');
});
