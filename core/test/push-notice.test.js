// The sealed attention notice, as the phone opens it.
//
// The Gateway seals each notice it sends through the push relay under the key
// this phone made: base64url of a 12-byte nonce, the AES-256-GCM ciphertext of
// the JSON notice, then the 16-byte tag, which is CryptoKit's combined form. The
// relay, Firebase and Apple carry only those bytes. This test opens the shared
// fixture with Node's own AES-GCM, so the format is pinned by a second
// implementation; NucleoTests/SealedNoticeParityTests.swift opens the same cases
// with the extension's code, and a notice that does not open is refused rather
// than shown half-read.

import test from 'node:test';
import assert from 'node:assert';
import { createDecipheriv } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(path.join(HERE, '..', 'fixtures', 'push-notice.json'), 'utf8'));

function open(sealed, key) {
  const bytes = Buffer.from(sealed, 'base64url');
  if (bytes.length <= 28) return null;
  try {
    const decipher = createDecipheriv('aes-256-gcm', Buffer.from(key, 'base64url'), bytes.subarray(0, 12));
    decipher.setAuthTag(bytes.subarray(bytes.length - 16));
    const plain = Buffer.concat([decipher.update(bytes.subarray(12, bytes.length - 16)), decipher.final()]);
    return JSON.parse(plain.toString('utf8'));
  } catch {
    return null;
  }
}

test('the phone key is 32 bytes', () => {
  assert.equal(Buffer.from(fixture.key, 'base64url').length, 32);
});

test('every sealed case opens to its notice, with a path a tap can open', () => {
  assert.ok(fixture.cases.length > 0, 'expected sealed cases');
  for (const { name, sealed, notice } of fixture.cases) {
    assert.deepStrictEqual(open(sealed, fixture.key), notice, name);
    assert.equal(notice.v, 1, name);
    assert.ok(!notice.path.startsWith('/'), `${name}: a path is relative to the Control UI`);
  }
});

test('a notice carries a subtitle only as a non-empty string, and an older one carries none', () => {
  const withSubtitle = fixture.cases.filter(({ notice }) => 'subtitle' in notice);
  assert.ok(withSubtitle.length > 0, 'expected a case with a subtitle');
  assert.ok(withSubtitle.length < fixture.cases.length, 'expected a case without one, as an older gateway sends');
  for (const { name, notice } of withSubtitle) {
    assert.equal(typeof notice.subtitle, 'string', name);
    assert.ok(notice.subtitle.length > 0, name + ': an empty subtitle is sent as none');
  }
});

test('a notice that does not open is refused', () => {
  assert.ok(fixture.refused.length > 0, 'expected refused cases');
  for (const { name, sealed, key } of fixture.refused) {
    assert.equal(open(sealed, key), null, name);
  }
});
