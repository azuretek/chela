import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

import {
  COMMAND, EVENT, FALLBACK_HANDLER, LINKS, MESSAGE_NAME, NOTICE_ID, SCRIPT, prompt, readSupport,
} from '../client-support.js';
import { GATEWAY_IDENTITY_GLOBAL } from '../client-identity.js';
import { product } from '../naming.js';

const spec = JSON.parse(fs.readFileSync(new URL('../spec/client-support.json', import.meta.url), 'utf8'));
const fixture = JSON.parse(fs.readFileSync(new URL('../fixtures/client-support.json', import.meta.url), 'utf8'));

const fill = (template, values) => template.replace(/\{(\w+)\}/g, (_, key) => values[key]);

test('the module reads its contract from the spec', () => {
  assert.equal(SCRIPT, spec.script.join('\n'));
  assert.equal(MESSAGE_NAME, spec.messageName);
  assert.equal(FALLBACK_HANDLER, spec.fallbackHandler);
  assert.equal(EVENT, spec.event);
  assert.equal(NOTICE_ID, spec.notice.id);
  assert.equal(COMMAND, spec.notice.command);
  assert.deepEqual(LINKS, spec.links);
  assert.deepEqual(Object.keys(LINKS).sort(), ['android', 'desktop', 'ios']);
  assert.ok(SCRIPT.includes("'" + EVENT + "'"), 'the script listens for the spec\'s event');
  assert.ok(SCRIPT.includes('handlers.' + MESSAGE_NAME), 'the script posts to the spec\'s handler');
  assert.ok(SCRIPT.includes('window.' + FALLBACK_HANDLER), 'and to the desktop\'s');
  assert.ok(SCRIPT.includes(GATEWAY_IDENTITY_GLOBAL), 'it reads the global client-identity.json owns');
});

test('every case reads and decides as the fixture says', () => {
  assert.ok(fixture.cases.length >= 18);
  for (const c of fixture.cases) {
    const support = readSupport(c.body);
    assert.deepEqual(support, c.support, c.name + ': support');
    const got = prompt({ current: c.current, support, platform: c.platform });
    if (c.prompt === null) {
      assert.equal(got, null, c.name);
      continue;
    }
    assert.equal(got.id, NOTICE_ID, c.name);
    assert.equal(got.url, c.prompt.url, c.name + ': url');
    const values = { app: product + ' app', current: c.prompt.current, minimum: c.prompt.minimum };
    assert.deepEqual(got.notice, {
      tone: spec.notice.tone,
      message: fill(spec.notice.message, values),
      detail: fill(spec.notice.detail, values),
      dismissible: true,
      action: { label: spec.notice.actionLabel, command: COMMAND },
    }, c.name + ': notice');
  }
});

test('the prompt names the app, the running version and the minimum, in sentences with no placeholder left', () => {
  const c = fixture.cases[0];
  const got = prompt({ current: c.current, support: readSupport(c.body), platform: 'desktop' });
  assert.equal(got.notice.message, 'This ' + product + ' app is older than your gateway supports');
  assert.ok(got.notice.detail.includes(c.prompt.current) && got.notice.detail.includes(c.prompt.minimum));
  assert.doesNotMatch(got.notice.message + got.notice.detail, /[{}]/);
});

// The script in a page of its own.
function page({ handler = 'webkit' } = {}) {
  const posted = [];
  const listeners = {};
  const post = { postMessage: (body) => { posted.push(JSON.parse(JSON.stringify(body))); } };
  const window = handler === 'webkit' ? { webkit: { messageHandlers: { [MESSAGE_NAME]: post } } }
    : handler === 'desktop' ? { [FALLBACK_HANDLER]: post } : {};
  window.addEventListener = (type, fn) => { (listeners[type] ||= []).push(fn); };
  const context = vm.createContext({ window, JSON, Array, Object });
  vm.runInContext(SCRIPT, context);
  const publish = (identity) => {
    Object.defineProperty(window, GATEWAY_IDENTITY_GLOBAL, { value: identity, configurable: true });
    for (const fn of listeners[EVENT] || []) fn({ type: EVENT });
  };
  return { window, posted, publish, listeners, context };
}

const ENTRY = fixture.cases[0].body.support;

test('the script posts the gateway\'s entry for this app each time the Control UI publishes', () => {
  const p = page();
  assert.deepEqual(p.posted, [], 'nothing before a publish');
  p.publish({ product: 'Núcleo', gateway: { version: '0.0.1-dev.210' }, webApp: {}, client: ENTRY });
  p.publish({ product: 'Núcleo', gateway: { version: '0.0.1-dev.211' }, webApp: {}, client: null });
  assert.deepEqual(p.posted, [
    { type: 'support', support: { ...ENTRY } },
    { type: 'support', support: null },
  ]);
  const read = readSupport(p.posted[0]);
  assert.equal(read.minVersion, ENTRY.minVersion, 'what it posts is what the rule reads');
});

test('the script copies out only bounded strings, so a page cannot hand the shell anything else', () => {
  const p = page();
  p.publish({ client: { id: 'x'.repeat(65), minVersion: 7, capabilities: ['ok', 3, 'y'.repeat(65)], installUrl: {}, releasesUrl: 'https://' + 'z'.repeat(260), extra: 'dropped' } });
  assert.deepEqual(p.posted, [{ type: 'support', support: { id: null, minVersion: null, capabilities: ['ok'], installUrl: null, releasesUrl: null } }]);
  assert.equal(readSupport(p.posted[0]), null);
});

test('an identity published by an older gateway, with no client entry, posts no entry', () => {
  const p = page();
  p.publish({ product: 'Núcleo', gateway: { version: '0.0.1-dev.201' }, webApp: {} });
  assert.deepEqual(p.posted, [{ type: 'support', support: null }]);
});

test('the script installs once, posts to the desktop\'s handler, and leaves a page with no handler alone', () => {
  const d = page({ handler: 'desktop' });
  vm.runInContext(SCRIPT, d.context);
  assert.equal(d.listeners[EVENT].length, 1, 'a second install adds no second listener');
  d.publish({ client: ENTRY });
  assert.equal(d.posted.length, 1);
  const bare = page({ handler: 'none' });
  assert.equal(bare.listeners[EVENT], undefined, 'no handler, no listener');
});
