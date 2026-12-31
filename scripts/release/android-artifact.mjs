// The Android half of a release: the signed APK the release pipeline built for this
// commit, named for its version, and the manifest that vouches for it (its version,
// commit, size, SHA-256 and the SHA-256 of the certificate that signed it).
//
// The phone downloads the manifest first and checks the APK against it before
// Android's installer is asked, so the manifest is held to one rule wherever it is
// read: androidManifestProblem() in core/release.js, which the phone's ApkVerify is
// held to by the shared fixture. The names come from core/spec/release.json through
// androidAssets(), so the APK cannot call itself something the completeness check
// does not expect.
//
//   build  <apk> <signer> <version> <commit> <out>   name the APK and write its manifest
//   verify <dir> <version> [<commit>]                check the pair, before it is kept
//                                                    and again before it is published
//
// Every failure exits non-zero with the reason on stderr, so a step that calls this
// cannot carry on with a pair that does not hold.

import { readFileSync, writeFileSync, copyFileSync, mkdirSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { androidAssets, androidManifestProblem, legacyAndroidAssets } from '../../core/release.js';

// apksigner prints a certificate digest as hex, keytool prints it with colons and in
// upper case; the manifest carries it plain and lower case, so both are compared in
// one form.
export function signerDigest(text) {
  const digest = String(text || '').replaceAll(':', '').trim().toLowerCase();
  if (!/^[a-f0-9]{64}$/.test(digest)) throw new Error('not a certificate SHA-256 digest: ' + text);
  return digest;
}

function sha256(bytes) {
  return createHash('sha256').update(bytes).digest('hex');
}

export function buildAndroidAssets({ apk, signer, version, commit, out }) {
  const names = androidAssets(version);
  const bytes = readFileSync(apk);
  mkdirSync(out, { recursive: true });
  copyFileSync(apk, path.join(out, names.apk));
  const manifest = {
    version,
    commit,
    file: names.apk,
    size: bytes.length,
    sha256: sha256(bytes),
    signer: signerDigest(signer),
  };
  const problem = androidManifestProblem(manifest, version);
  if (problem) throw new Error('Android manifest: ' + problem);
  writeFileSync(path.join(out, names.manifest), JSON.stringify(manifest, null, 2) + '\n');
  // The same APK under each previous name, with a manifest that names that file, so an
  // installed build from before the shorthand rename finds its update (legacyWhy in
  // core/spec/release.json).
  for (const legacy of legacyAndroidAssets(version)) {
    copyFileSync(apk, path.join(out, legacy.apk));
    const named = { ...manifest, file: legacy.apk };
    const legacyProblem = androidManifestProblem(named, version, { file: legacy.apk });
    if (legacyProblem) throw new Error('Android manifest for ' + legacy.apk + ': ' + legacyProblem);
    writeFileSync(path.join(out, legacy.manifest), JSON.stringify(named, null, 2) + '\n');
  }
  return { names, manifest };
}

export function verifyAndroidAssets(dir, version, { commit } = {}) {
  const names = androidAssets(version);
  const result = verifyPair(dir, version, names, { commit });
  for (const legacy of legacyAndroidAssets(version)) verifyPair(dir, version, legacy, { commit });
  return result;
}

function verifyPair(dir, version, names, { commit } = {}) {
  for (const name of [names.apk, names.manifest]) {
    let size = 0;
    try { size = statSync(path.join(dir, name)).size; } catch { size = 0; }
    if (size === 0) throw new Error('missing or empty: ' + name);
  }
  let manifest;
  try {
    manifest = JSON.parse(readFileSync(path.join(dir, names.manifest), 'utf8'));
  } catch {
    throw new Error('the Android manifest is not JSON');
  }
  const problem = androidManifestProblem(manifest, version, { file: names.apk });
  if (problem) throw new Error('Android manifest ' + names.manifest + ': ' + problem);
  if (commit && manifest.commit !== commit) throw new Error('the Android manifest names commit ' + manifest.commit + ', not ' + commit);
  const bytes = readFileSync(path.join(dir, names.apk));
  if (bytes.length !== manifest.size) throw new Error('the APK is ' + bytes.length + ' bytes, the manifest says ' + manifest.size);
  if (sha256(bytes) !== manifest.sha256) throw new Error('the APK does not match the manifest\'s SHA-256');
  return { names, manifest };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [verb, ...args] = process.argv.slice(2);
  try {
    if (verb === 'build' && args.length === 5) {
      const [apk, signer, version, commit, out] = args;
      console.log(JSON.stringify(buildAndroidAssets({ apk, signer, version, commit, out }).manifest));
    } else if (verb === 'verify' && (args.length === 2 || args.length === 3)) {
      console.log(JSON.stringify(verifyAndroidAssets(args[0], args[1], { commit: args[2] }).manifest));
    } else {
      throw new Error('usage: android-artifact.mjs build <apk> <signer> <version> <commit> <out> | verify <dir> <version> [<commit>]');
    }
  } catch (err) {
    console.error('android-artifact: ' + err.message);
    process.exit(1);
  }
}
