// The push registration's app on the desktop (core/fixtures/push-registration.json).
//
// A phone hands the gateway page a push registration that names its app, so the
// gateway's Devices list can say "Núcleo app 0.0.1-dev.450 on iPhone". The desktop
// registers no native push: it declares `notifications.local` and the Control UI
// raises its notices in the page (src/attention.js). So it hands the page no
// registration, and its device shows no app in the Devices list, which is how the
// list shows any device that never reported. This proves that half: the shell the
// page reads offers no pushRegistration, and the identity this app publishes is
// built by the same rule the phones' registrations are checked against, so the day
// the desktop has a registration to carry it, it names itself the same way.
//
// Run with: cd desktop && npm test

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { CAPABILITIES } from '../src/attention.js';
import { identityOf, registrationClient } from '../../core/client-identity.js';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.join(HERE, '..', '..');
const fixture = JSON.parse(readFileSync(path.join(REPO, 'core', 'fixtures', 'push-registration.json'), 'utf8'));
const preload = readFileSync(path.join(HERE, '..', 'src', 'preload.cjs'), 'utf8');

test('★ the desktop hands the page no push registration, so its device names no app, and names itself by the phones\' rule', () => {
  const shell = preload.slice(preload.indexOf("exposeInMainWorld('openclawShell'"));
  const exposed = shell.slice(0, shell.indexOf('});') + 3);
  assert.ok(exposed.includes('capabilities'), 'the openclawShell the page reads is the one examined');
  assert.ok(!exposed.includes('pushRegistration'), 'the desktop offers the page no push registration to forward');
  assert.ok(!preload.includes('push.native.register'), 'the desktop never registers native push itself');
  assert.deepEqual([...CAPABILITIES], ['notifications.local'], 'the desktop asks for local notices instead of a push');
  assert.ok(fixture.clients.length > 0, 'the fixture has no cases, so this test would prove nothing');
  for (const c of fixture.clients) {
    const identity = identityOf({ ...c.identity, client: 'nucleo-desktop' });
    assert.deepEqual(registrationClient(identity), { ...c.client, id: 'nucleo-desktop' }, c.name);
  }
});
