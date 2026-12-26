// The sealed clear notice, as a phone opens it (issue 212).
//
// The Gateway sends { v: 1, kind: 'clear', thread } sealed exactly as an alert, and
// the relay delivers it as a silent background push, so a phone tells a clear from an
// alert only by what the sealed bytes open to. This opens core/fixtures/push-clear.json
// with Node's own AES-GCM, so the format is pinned by a second implementation beside
// the iPhone's PushClearParityTests and Android's PushClearParityTest, and checks that
// each case's remaining notifications are its delivered ones minus the cleared thread.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createDecipheriv } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'push-clear.json'), 'utf8'));

function open(sealed, key) {
  const bytes = Buffer.from(sealed, 'base64url');
  try {
    const decipher = createDecipheriv('aes-256-gcm', Buffer.from(key, 'base64url'), bytes.subarray(0, 12));
    decipher.setAuthTag(bytes.subarray(bytes.length - 16));
    return JSON.parse(Buffer.concat([decipher.update(bytes.subarray(12, bytes.length - 16)), decipher.final()]).toString('utf8'));
  } catch {
    return null;
  }
}

// What a phone takes as a clear: version 1, kind clear, a thread.
function clearThread(sealed, key) {
  const n = open(sealed, key);
  return n && n.v === 1 && n.kind === 'clear' && typeof n.thread === 'string' && n.thread ? n.thread : null;
}

test('every clear opens to its thread, and removes that thread and nothing else', () => {
  assert.ok(fixture.cases.length >= 3);
  for (const c of fixture.cases) {
    assert.equal(clearThread(c.sealed, fixture.key), c.thread, c.name);
    assert.deepEqual(c.delivered.filter((d) => d.thread !== c.thread).map((d) => d.id), c.remaining, c.name);
  }
});

test('an alert is not a clear, and a clear that does not open or names no thread is refused', () => {
  assert.ok(open(fixture.alert.sealed, fixture.key).title, 'the alert opens, as an alert');
  assert.equal(clearThread(fixture.alert.sealed, fixture.key), null);
  for (const r of fixture.refused) assert.equal(clearThread(r.sealed, fixture.key), null, r.name);
});
