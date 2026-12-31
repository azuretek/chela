// The desktop's pairing with a pasted code: which gateway a code pairs, and the
// bootstrap token handed to that gateway's next load and no other.

import test from 'node:test';
import assert from 'node:assert';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

import { planPairing, createPairingHandoff, sameGatewayAddress } from '../src/pairing-code-host.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', '..', 'core', 'fixtures', 'pairing-code.json'), 'utf8'));
const good = fixture.cases.find((c) => c.name.startsWith('a wss code'));
const expired = fixture.cases.find((c) => c.expect.reason === 'expired');

test('a code for a gateway not in the list adds it under its host name', () => {
  const plan = planPairing([], good.input, fixture.nowMs);
  assert.deepStrictEqual(plan.add, { label: 'gateway.example.ts.net', url: 'https://gateway.example.ts.net/' });
  assert.strictEqual(plan.gatewayId, null);
  assert.strictEqual(plan.token, good.expect.bootstrapToken);
});

test('a code for a gateway already in the list picks that one', () => {
  const plan = planPairing([{ id: 'g1', url: 'https://gateway.example.ts.net' }], good.input, fixture.nowMs);
  assert.strictEqual(plan.gatewayId, 'g1');
  assert.strictEqual(plan.add, null);
  assert.ok(sameGatewayAddress('https://gateway.example.ts.net/', 'https://gateway.example.ts.net'));
  assert.ok(!sameGatewayAddress('https://gateway.example.ts.net/', 'https://other.example.ts.net/'));
});

test('a refused code says why in the spec words and never repeats the code', () => {
  const plan = planPairing([], expired.input, fixture.nowMs);
  assert.match(plan.error, /expired/);
  assert.ok(!plan.error.includes(expired.input));
  assert.deepStrictEqual(Object.keys(plan), ['error']);
});

test('the token is handed to one load of its own gateway, once, and not after it expires', () => {
  const handoff = createPairingHandoff();
  handoff.put('g1', 'tok', fixture.nowMs + 1000);
  assert.strictEqual(handoff.take('g2', fixture.nowMs), null, 'another gateway never gets it');
  assert.strictEqual(handoff.take('g1', fixture.nowMs), 'tok');
  assert.strictEqual(handoff.take('g1', fixture.nowMs), null, 'a second load never carries it');
  handoff.put('g1', 'tok', fixture.nowMs + 1000);
  assert.strictEqual(handoff.take('g1', fixture.nowMs + 1000), null, 'an expired code is not handed over');
  handoff.put('g1', 'tok', null);
  assert.strictEqual(handoff.take('g1', fixture.nowMs), 'tok', 'a code with no expiry is left to the gateway');
});

test('the main process wires the handoff into its connect and never logs the token', () => {
  const main = readFileSync(path.join(HERE, '..', 'src', 'main.js'), 'utf8');
  assert.match(main, /pairingHandoff\.take\(gw\.id, Date\.now\(\)\)/);
  assert.match(main, /withBootstrapHandoff\(restoredRoute \|\| gw\.url, pairingToken\)/);
  assert.match(main, /ipcMain\.handle\('app:pair-with-code'/);
  for (const line of main.split('\n').filter((l) => /console\.(log|warn|error)/.test(l))) {
    assert.ok(!/pairingToken|plan\.token|bootstrapToken/.test(line), line.trim());
  }
});
