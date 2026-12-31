// Every link this app shows goes to Núcleo's own site or repos, never to OpenClaw.
//
// This app is the Núcleo client, so a help or docs link that sends a reader to OpenClaw sends them away
// from the product they are using. The specs and pages are where Núcleo's own links live, so this reads
// them all and fails on any OpenClaw address.

import test from 'node:test';
import assert from 'node:assert';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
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

test('the pairing help link opens the client pairing page on Núcleo\'s site', () => {
  const pairing = readFileSync(path.join(CORE, 'spec', 'pairing.json'), 'utf8');
  assert.match(pairing, /https:\/\/nucleo\.azuretek\.com\/chela\/pairing\b/u);
});

test('the pairing page the link opens exists', () => {
  assert.ok(existsSync(path.join(CORE, '..', 'docs', 'site', 'pairing.md')));
});
