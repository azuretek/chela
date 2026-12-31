import test from 'node:test';
import assert from 'node:assert';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import vm from 'node:vm';
import {
  CLIENT_IDENTITY_GLOBAL,
  CLIENT_IDENTITY_FIELDS,
  identityOf,
  identitySource,
  installation,
  gatewayReadSource,
  parseGatewayIdentity,
  GATEWAY_IDENTITY_GLOBAL,
  splitBuildVersion,
  registrationClient,
} from '../client-identity.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'client-identity.json'), 'utf8'));
const registrations = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'push-registration.json'), 'utf8'));

for (const c of fixture.cases) {
  test(`build version: ${c.name}`, () => {
    assert.deepStrictEqual(splitBuildVersion(c.buildVersion), { version: c.version, commit: c.commit, dirty: c.dirty });
  });
}

test('the identity carries the spec fields in the spec order', () => {
  const identity = identityOf({ product: 'Núcleo', client: 'nucleo-desktop', buildVersion: '0.0.1-dev.440.eccfd0ca61' });
  assert.deepStrictEqual(Object.keys(identity), CLIENT_IDENTITY_FIELDS);
  assert.deepStrictEqual(identity, { client: 'nucleo-desktop', commit: 'eccfd0ca61', dirty: false, product: 'Núcleo', version: '0.0.1-dev.440' });
});

test('a push registration names the app by its id, product and version, the way every phone names it', () => {
  assert.ok(registrations.clients.length > 0, 'the fixture has no cases, so this test would prove nothing');
  for (const c of registrations.clients) {
    assert.deepStrictEqual(registrationClient(identityOf(c.identity)), c.client, c.name);
  }
  for (const c of registrations.registrations) {
    assert.deepStrictEqual(c.registration.client, registrationClient(identityOf(c.identity)), c.name);
  }
});

function runInPage(source) {
  const window = {};
  vm.runInNewContext(source, { window, Object });
  return window;
}

test('the installed global is the identity, frozen, and the page cannot replace it', () => {
  const identity = identityOf({ product: 'Núcleo', client: 'nucleo-desktop', buildVersion: '0.0.1-dev.440.eccfd0ca61' });
  const window = runInPage(installation(identity));
  const published = window[CLIENT_IDENTITY_GLOBAL];
  assert.deepStrictEqual({ ...published }, identity);
  assert.ok(Object.isFrozen(published));
  const descriptor = Object.getOwnPropertyDescriptor(window, CLIENT_IDENTITY_GLOBAL);
  assert.strictEqual(descriptor.writable, false);
  assert.strictEqual(descriptor.configurable, false);
  assert.throws(() => { 'use strict'; Object.defineProperty(window, CLIENT_IDENTITY_GLOBAL, { value: {} }); });
});

test('a second run keeps the first identity', () => {
  const first = identityOf({ product: 'Núcleo', client: 'nucleo-desktop', buildVersion: '0.0.1-dev.1.aaaaaaaaaa' });
  const second = identityOf({ product: 'Other', client: 'other', buildVersion: '9.9.9' });
  const window = {};
  vm.runInNewContext(installation(first) + installation(second), { window, Object });
  assert.strictEqual(window[CLIENT_IDENTITY_GLOBAL].product, 'Núcleo');
});

test('the shared script names the global it defines and carries nothing from either client', () => {
  const source = identitySource();
  assert.ok(source.includes(CLIENT_IDENTITY_GLOBAL));
  for (const foreign of ['nucleo-desktop', 'nucleo-mobile', 'ipcRenderer', 'webkit.messageHandlers', 'localStorage']) {
    assert.ok(!source.includes(foreign), `${foreign} does not belong in the shared script`);
  }
});

test('the gateway read copies the live identity out of the page and nothing else', () => {
  const window = { [GATEWAY_IDENTITY_GLOBAL]: { product: 'Núcleo', gateway: { version: '0.0.1-dev.150', commit: '9be44ce0d53dcf98897c0c7c6abef25c45308117', openclawVersion: '2026.12.20', extra: 'x' } } };
  const answer = vm.runInNewContext(gatewayReadSource(), { window, JSON });
  assert.deepStrictEqual(parseGatewayIdentity(answer), {
    product: 'Núcleo', version: '0.0.1-dev.150', commit: '9be44ce0d53dcf98897c0c7c6abef25c45308117', openclawVersion: '2026.12.20',
  });
});

test('no published identity, or a page that published something else, reads as no row', () => {
  assert.strictEqual(parseGatewayIdentity(vm.runInNewContext(gatewayReadSource(), { window: {}, JSON })), null);
  const odd = { [GATEWAY_IDENTITY_GLOBAL]: { gateway: { version: { toString() { return 'x'; } } } } };
  assert.strictEqual(parseGatewayIdentity(vm.runInNewContext(gatewayReadSource(), { window: odd, JSON })), null);
  assert.strictEqual(parseGatewayIdentity(undefined), null);
});
