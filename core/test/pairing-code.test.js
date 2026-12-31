// Reading a pairing code: the gateway's setup code, scanned or pasted, into the
// Control UI address a client loads and the one-time bootstrap token. These are
// the golden cases the iOS and Android ports are proven against
// (mobile/NucleoTests/PairingCodeParityTests.swift and
// android/app/src/test/kotlin/com/azuretek/claw/android/PairingCodeParityTest.kt).

import test from 'node:test';
import assert from 'node:assert';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

import { readPairingCode, controlUiUrl, refusalMessage, copy } from '../pairing-code.js';
import { withBootstrapHandoff } from '../gateway-url.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'pairing-code.json'), 'utf8'));
const spec = JSON.parse(readFileSync(path.join(HERE, '..', 'spec', 'pairing-code.json'), 'utf8'));

test('pairing-code.readPairingCode() reproduces every fixture', () => {
  assert.ok(fixture.cases.length >= 15, 'the fixture has too few cases to prove anything');
  for (const c of fixture.cases) {
    assert.deepStrictEqual(readPairingCode(c.input, fixture.nowMs), c.expect, c.name);
  }
});

test('a refusal never carries the code or its token back', () => {
  for (const c of fixture.cases.filter((x) => !x.expect.ok)) {
    const answer = readPairingCode(c.input, fixture.nowMs);
    assert.deepStrictEqual(Object.keys(answer).sort(), ['ok', 'reason'], c.name);
    assert.ok(!refusalMessage(answer.reason).includes(c.input.trim() || '\u0000'), c.name);
  }
});

test('every refusal reason has its words in the spec', () => {
  for (const reason of Object.values(spec.reasons)) {
    assert.ok(spec.copy.errors[reason], reason);
    assert.strictEqual(refusalMessage(reason), spec.copy.errors[reason]);
  }
  assert.deepStrictEqual(copy, spec.copy);
});

test('the scheme is the only thing that changes between the socket and the Control UI', () => {
  assert.strictEqual(controlUiUrl('wss://gateway.example.ts.net:8443/ui'), 'https://gateway.example.ts.net:8443/ui');
  assert.strictEqual(controlUiUrl('ws://127.0.0.1:18789'), 'http://127.0.0.1:18789/');
  assert.strictEqual(controlUiUrl('https://gateway.example.ts.net'), null);
  assert.strictEqual(controlUiUrl('not a url'), null);
});

test('the token reaches the page once, on the fragment, under the bootstrap key', () => {
  const ok = fixture.cases.find((c) => c.expect.ok && c.expect.expiresAtMs !== null);
  const read = readPairingCode(ok.input, fixture.nowMs);
  const url = new URL(withBootstrapHandoff(read.gatewayUrl, read.bootstrapToken));
  assert.strictEqual(url.search, '', 'never on the query, which reaches request logs');
  assert.strictEqual(new URLSearchParams(url.hash.slice(1)).get('bootstrapToken'), read.bootstrapToken);
  assert.strictEqual(new URLSearchParams(url.hash.slice(1)).get('token'), null);
});
