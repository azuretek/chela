// Every link Chela shows goes to Núcleo or Chela, never to OpenClaw.
//
// Chela is the Núcleo client, so a help or docs link that sends a reader to OpenClaw sends them away
// from the product they are using. The specs and pages are where Chela's own links live, so this reads
// them all and fails on any OpenClaw address.

import test from 'node:test';
import assert from 'node:assert';
import { readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const CORE = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const OPENCLAW_LINK = /https?:\/\/(?:[a-z0-9-]+\.)*openclaw\.ai\b|github\.com\/openclaw\//giu;

function files(dir) {
  return readdirSync(dir, { recursive: true, encoding: 'utf8' })
    .filter((file) => /\.(json|js|html)$/u.test(file))
    .map((file) => path.join(dir, file));
}

test('no spec or page links to OpenClaw', () => {
  const offenders = [];
  for (const file of [...files(path.join(CORE, 'spec')), ...files(path.join(CORE, 'ui'))]) {
    for (const match of readFileSync(file, 'utf8').matchAll(OPENCLAW_LINK)) {
      offenders.push(`${path.relative(CORE, file)}: ${match[0]}`);
    }
  }
  assert.deepStrictEqual(offenders, []);
});

test('the pairing help link goes to Núcleo docs', () => {
  const pairing = readFileSync(path.join(CORE, 'spec', 'pairing.json'), 'utf8');
  assert.match(pairing, /https:\/\/github\.com\/azuretek\/nucleo\/blob\/main\/docs\/web\/control-ui\/connect-and-pair\.md#device-pairing-first-connection/u);
});
