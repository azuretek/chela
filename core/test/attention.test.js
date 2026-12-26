// Per-session attention in the shells (issue 212): the shared cases agree with the
// Gateway's rule, and the presence observer every phone shell installs reads the
// page's own report, changing no frame but the page's push registration, to which it
// adds accepts: ['clear'] while clears are on.
//
// The Gateway decides from a page's report whether an alert reaches a device
// (nucleo src/shared/attention-rules.ts): in front on that session is nothing or
// the pill, in front on anything else is the in-app banner, and anything else is a
// system notification. core/fixtures/attention.json restates those cases with what
// a shell does about them, and this checks the restatement against the rule, so a
// case cannot say one thing to the shells and another to the Gateway.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import vm from 'node:vm';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const spec = JSON.parse(readFileSync(path.join(HERE, '..', 'spec', 'attention.json'), 'utf8'));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'attention.json'), 'utf8'));

// The Gateway's decideAttention, over the report as push.presence.set carries it.
function outcome(view, about) {
  if (!view || view.visible !== true) return 'system';
  if (about && view.sessionKey && about === view.sessionKey) return view.atLatest === false ? 'pill' : 'none';
  return 'banner';
}

test('the five rules are listed once each, in order', () => {
  assert.deepEqual(fixture.rules.map((r) => r.rule), [1, 2, 3, 4, 5]);
  assert.equal(new Set(fixture.rules.map((r) => r.id)).size, 5, 'every rule has its own id');
});

test('every case agrees with the Gateway\'s rule, and with what a shell does about it', () => {
  for (const c of fixture.presentation) {
    assert.equal(outcome(c.view, c.about), c.outcome, c.name);
    assert.equal(c.system, c.outcome === 'system', c.name + ': a system notification is rule 4 and nothing else');
    const viewing = Boolean(c.view && c.view.visible && c.view.sessionKey && c.view.sessionKey === c.about);
    assert.equal(c.clears, viewing, c.name + ': a report clears a session exactly when it shows that session in front');
  }
  for (const rule of [1, 2, 3, 4]) {
    assert.ok(fixture.presentation.some((c) => c.rule === rule), 'rule ' + rule + ' has a presentation case');
    assert.ok(fixture.clearing.some((c) => c.rule === rule), 'rule ' + rule + ' has a clearing case');
  }
});

test('a notice\'s thread is its own, else its session, else its category; approvals and questions are time-sensitive', () => {
  for (const c of fixture.threads) {
    const n = c.notice;
    assert.equal(n.thread || n.sessionKey || n.category, c.thread, c.name);
    const ts = n.interruption ? n.interruption === spec.timeSensitive : spec.blockingCategories.includes(n.category);
    assert.equal(ts, c.timeSensitive, c.name);
  }
  assert.ok(fixture.threads.some((c) => c.notice.thread === null), 'an older Gateway\'s notice is a case');
});

test('replacing and clearing cases are self-consistent', () => {
  for (const c of fixture.replacing) {
    let shown = [];
    for (const a of c.arrivals) shown = [...shown.filter((s) => s.thread !== a.thread), a];
    assert.deepEqual(shown.map((s) => s.id), c.shown, c.name);
  }
  for (const c of fixture.clearing) {
    const r = c.report;
    const viewed = r.visible === true && r.sessionKey ? r.sessionKey : null;
    assert.deepEqual(c.delivered.filter((d) => d.thread !== viewed).map((d) => d.id), c.remaining, c.name);
  }
});

// The observer in a page of its own: a WebSocket whose send records what left, and
// the shell's message handler recording what was posted.
function page() {
  const sent = [];
  const posted = [];
  class WebSocket { send(data) { sent.push(data); } }
  const window = { webkit: { messageHandlers: { [spec.messageName]: { postMessage: (body) => { posted.push(body); } } } } };
  const context = vm.createContext({ window, WebSocket, JSON });
  vm.runInContext(spec.observerScript, context);
  return { socket: new context.WebSocket(), sent, posted, context };
}

test('the observer posts the page\'s presence report and lets every frame out unchanged', () => {
  assert.ok(spec.observerScript.includes("'" + spec.presenceMethod + "'"), 'the script watches the spec\'s method');
  assert.ok(spec.observerScript.includes('handlers.' + spec.messageName), 'the script posts to the spec\'s handler');
  const { socket, sent, posted } = page();
  const frames = [
    JSON.stringify({ type: 'req', id: '1', method: spec.presenceMethod, params: { visible: true, sessionKey: 'agent:main:dashboard:session-a', atLatest: false } }),
    JSON.stringify({ type: 'req', id: '2', method: spec.presenceMethod, params: { visible: false } }),
    JSON.stringify({ type: 'req', id: '3', method: 'chat.send', params: { message: spec.presenceMethod } }),
    'not json ' + spec.presenceMethod,
  ];
  for (const f of frames) socket.send(f);
  assert.deepEqual(sent, frames, 'every frame left exactly as the page sent it');
  assert.deepEqual(JSON.parse(JSON.stringify(posted)), [
    { visible: true, sessionKey: 'agent:main:dashboard:session-a', atLatest: false },
    { visible: false, sessionKey: null, atLatest: null },
  ]);
});

test('the observer installs once, and not at all without the shell\'s handler', () => {
  const { context, socket, posted } = page();
  vm.runInContext(spec.observerScript, context);
  socket.send(JSON.stringify({ type: 'req', id: '1', method: spec.presenceMethod, params: { visible: true, sessionKey: 's' } }));
  assert.equal(posted.length, 1, 'a second install does not wrap send twice');
  const bare = vm.createContext({ window: {}, WebSocket: class { send() {} }, JSON });
  vm.runInContext(spec.observerScript, bare);
  assert.equal(bare.window.__chelaAttentionObserver, undefined, 'a page with no handler is left alone');
});

test('the observer adds accepts to the page\'s push registration while clears are on, and changes nothing else', () => {
  const { socket, sent } = page();
  const register = { type: 'req', id: 'r1', method: 'push.native.register', params: { token: 't', platform: 'ios', key: 'k' } };
  socket.send(JSON.stringify(register));
  const named = { type: 'req', id: 'r2', method: 'push.native.register', params: { token: 't', platform: 'ios', key: 'k', accepts: [] } };
  socket.send(JSON.stringify(named));
  const reply = { type: 'res', id: 'x', method: 'push.native.register', ok: true };
  socket.send(JSON.stringify(reply));
  assert.deepEqual(JSON.parse(sent[0]), { ...register, params: { ...register.params, accepts: ['clear'] } });
  assert.equal(sent[1], JSON.stringify(named), 'a registration that names its own accepts is left as it is');
  assert.equal(sent[2], JSON.stringify(reply), 'only a request is changed');
});

test('every shell asks for clear notices, and the observer\'s line and the flag agree', () => {
  assert.equal(spec.acceptsClear, true);
  assert.ok(spec.observerScript.includes('var ACCEPTS_CLEAR = ' + spec.acceptsClear + ';'), 'the observer\'s ACCEPTS_CLEAR line is the spec\'s flag');
  assert.ok(spec.acceptsClearWhy.length > 40, 'the flag says why it is on');
});
