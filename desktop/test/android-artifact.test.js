// The Android release pair: the signed APK and the manifest the phone checks it
// against, as scripts/release/android-artifact.mjs writes and verifies them.
//
// The release pipeline runs `build` on the APK it signed and verified, then `verify`
// on the result, and the release job runs `verify` again on the downloaded copy
// before anything is published. So the pair this test builds is the pair a phone
// reads, and each refusal below is one a phone would otherwise meet at install time.
//
// Run with: npm test

import test from 'node:test';
import assert from 'node:assert';
import { mkdtempSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { tmpdir } from 'node:os';
import path from 'node:path';

import { buildAndroidAssets, verifyAndroidAssets, signerDigest } from '../../scripts/release/android-artifact.mjs';
import { androidAssets } from '../../core/release.js';

const VERSION = '0.0.1-dev.420.0123456789';
const COMMIT = '0123456789' + 'abcdef0123456789abcdef01234567';
// keytool's form of a certificate digest: colons, upper case.
const SIGNER = 'D7:54:A8:06:73:BB:11:3C:C7:E0:97:71:6D:F7:61:34:4E:49:86:AE:A1:B5:A7:3C:0F:19:0F:76:F7:35:62:BA';

function scratch() {
  const dir = mkdtempSync(path.join(tmpdir(), 'nucleo-android-artifact-'));
  const apk = path.join(dir, 'app-release.apk');
  writeFileSync(apk, Buffer.from('PK\u0003\u0004 not really an APK, but bytes with a digest'));
  return { dir, apk, out: path.join(dir, 'out') };
}

test('build names the APK for its version and writes a manifest that describes it', (t) => {
  const s = scratch();
  t.after(() => rmSync(s.dir, { recursive: true, force: true }));
  const { names, manifest } = buildAndroidAssets({ apk: s.apk, signer: SIGNER, version: VERSION, commit: COMMIT, out: s.out });
  assert.deepEqual(names, androidAssets(VERSION));
  const bytes = readFileSync(path.join(s.out, names.apk));
  assert.equal(manifest.size, bytes.length);
  assert.equal(manifest.sha256, createHash('sha256').update(bytes).digest('hex'));
  assert.equal(manifest.signer, 'd754a80673bb113cc7e097716df761344e4986aea1b5a73c0f190f76f73562ba', 'the signer is carried plain and lower case');
  assert.equal(manifest.commit, COMMIT);
  assert.deepEqual(JSON.parse(readFileSync(path.join(s.out, names.manifest), 'utf8')), manifest);
  assert.deepEqual(verifyAndroidAssets(s.out, VERSION, { commit: COMMIT }).manifest, manifest);
});

// An Android build from before the shorthand rename asks the release for the pair under
// its own, older name, and refuses a manifest that names any other file. So the release
// carries the same APK under that name too, with a manifest of its own.
test('build also writes the pair under the previous shorthand, for an installed older build', (t) => {
  const s = scratch();
  t.after(() => rmSync(s.dir, { recursive: true, force: true }));
  const { manifest } = buildAndroidAssets({ apk: s.apk, signer: SIGNER, version: VERSION, commit: COMMIT, out: s.out });
  const legacy = { apk: 'chela-android-' + VERSION + '.apk', manifest: 'chela-android-' + VERSION + '.manifest.json' };
  const old = JSON.parse(readFileSync(path.join(s.out, legacy.manifest), 'utf8'));
  assert.equal(old.file, legacy.apk, 'the legacy manifest names the file the older build downloads');
  assert.deepEqual({ ...old, file: manifest.file }, manifest, 'otherwise it is the same manifest');
  assert.deepEqual(readFileSync(path.join(s.out, legacy.apk)), readFileSync(path.join(s.out, manifest.file)));
  assert.ok(manifest.file.startsWith('nucleo-android-'), 'the current pair carries the current shorthand');
  // A legacy pair that went missing is a release an older phone cannot update from.
  rmSync(path.join(s.out, legacy.apk));
  assert.throws(() => verifyAndroidAssets(s.out, VERSION), /missing or empty: chela-android-/);
});

test('build refuses a commit the version does not name, so no manifest is written for it', (t) => {
  const s = scratch();
  t.after(() => rmSync(s.dir, { recursive: true, force: true }));
  assert.throws(
    () => buildAndroidAssets({ apk: s.apk, signer: SIGNER, version: VERSION, commit: 'f'.repeat(40), out: s.out }),
    /commit/,
  );
});

test('a signer that is not a SHA-256 digest is refused', () => {
  assert.throws(() => signerDigest('D7:54'), /not a certificate SHA-256 digest/);
  assert.throws(() => signerDigest(''), /not a certificate SHA-256 digest/);
});

test('verify refuses an APK whose bytes moved after the manifest was written', (t) => {
  const s = scratch();
  t.after(() => rmSync(s.dir, { recursive: true, force: true }));
  const { names } = buildAndroidAssets({ apk: s.apk, signer: SIGNER, version: VERSION, commit: COMMIT, out: s.out });
  const apk = path.join(s.out, names.apk);
  const bytes = readFileSync(apk);
  bytes[bytes.length - 1] ^= 0xff;
  writeFileSync(apk, bytes);
  assert.throws(() => verifyAndroidAssets(s.out, VERSION), /SHA-256/);
  writeFileSync(apk, Buffer.concat([bytes, Buffer.from('x')]));
  assert.throws(() => verifyAndroidAssets(s.out, VERSION), /bytes/);
});

test('verify refuses a pair with a half missing, another commit, or another version', (t) => {
  const s = scratch();
  t.after(() => rmSync(s.dir, { recursive: true, force: true }));
  const { names } = buildAndroidAssets({ apk: s.apk, signer: SIGNER, version: VERSION, commit: COMMIT, out: s.out });
  assert.throws(() => verifyAndroidAssets(s.out, VERSION, { commit: 'a'.repeat(40) }), /names commit/);
  assert.throws(() => verifyAndroidAssets(s.out, '0.0.1-dev.421.0123456789'), /missing or empty/);
  rmSync(path.join(s.out, names.manifest));
  assert.throws(() => verifyAndroidAssets(s.out, VERSION), /missing or empty/);
});
