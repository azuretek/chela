// Every spec is classified, and the classification is checked.
//
// A spec in core/spec/ is consumed in one of three ways, and which one it is has
// to be decided rather than assumed:
//
//   mirrored   the interface ports the values as constants and a parity test
//              asserts them against this file on disk. Now the exception rather
//              than the rule: it is only right while the value has no reader that
//              can carry the file.
//
//   bundled    the interface ships the file and reads it at runtime through one
//              loader, so there is no copy to drift. This is where everything is
//              going, and where a file holding a PROGRAM has to be, because a
//              port of a script is a second copy of the program in another
//              language.
//
//   not-read   no interface here reads it at all. Said out loud rather than left
//              out, so a spec no client uses is a decision rather than an
//              oversight.
//
// This file is the inventory. A spec with no entry fails it, so its author has to
// say how it is consumed rather than leave the next reader to work it out.

import test from 'node:test';
import assert from 'node:assert';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SPECS = path.join(HERE, '..', 'spec');
const PROJECT = path.join(HERE, '..', '..', 'mobile', 'project.yml');
const ANDROID_PROJECT = path.join(HERE, '..', '..', 'android', 'app', 'build.gradle.kts');

// Still ported as constants, proven against the spec by a parity test. Nothing
// is left here: every spec a client reads is bundled now, and this map stays as
// the place an exception has to be declared rather than assumed.
const MIRRORED = {};

// Shipped as a resource and read at runtime through BundledSpec.
const BUNDLED = {
  'attention.json': 'holds the injected script that reads the page\'s presence report, so a viewed session\'s delivered notifications are cleared, and the one that asks the gateway what it withdrew',
  'bootstrap-health.json': 'read at runtime for the crash-loop threshold and the boot stages, so the phone judges a build by the rule the desktop does',
  'issue-report.json': 'read at runtime for the allowlist, the free-text fields, the redaction rules, the cap and the queue bound, so the phone reports exactly what the desktop may',
  'banner.json': 'read at runtime for the banner card\'s controls, their labels, the dismiss rule, the sweep and the tone icons, so both banners draw from one owner',
  'app-icons.json': 'read at runtime for the icon buckets a live accent is matched to, and the samples the Swift mirror is tested against',
  'app-settings-affordance.json': 'holds the one injected script that adds the footer control',
  'app-frame-inset.json': 'holds the one injected script that publishes our chrome as a frame the page overlays are clamped to',
  'client-identity.json': 'holds the injected script that publishes this client to the gateway page, and the read that brings the live gateway back for About',
  'client-support.json': 'holds the injected script that posts the gateway\'s word on this build each time the Control UI publishes it, and the rule and words of the update prompt',
  'wake.json': 'read at runtime for the wake and reconnect transition table, so sleep, wake, network and heartbeat handling is one rule walked by both clients',
  'connection.json': 'read at runtime for the two sentences a pending row shows',
  'device-identity.json': 'holds two injected scripts, the device keypair seed and the capture',
  'feed.json': 'read at runtime for the feed path, the release-notes path, the iOS availability marker and the channel names',
  'gateway-identity.json': 'holds the signals a payload is recognised by, so "is this an OpenClaw gateway" is one answer rather than one per platform',
  'naming.json': 'read at runtime for the product name, the repo slug and each client shorthand',
  'native-control-auth.json': 'read at runtime for the global name, the client mode and the operator scopes',
  'outbox-reconcile.json': 'holds the one injected script that reconciles a queued message stuck on a live connection against the gateway record',
  'notices.json': 'read at runtime for the tone names and their sort order',
  'pairing.json': 'holds the one injected script that observes the page gateway socket for a pairing close',
  'pairing-code.json': 'read at runtime for the pairing code format, its refusals and the copy the scanner shows',
  'login-gate-connect.json': 'holds the one injected script that reports Connect pressed on the Control UI login gate, which the loading cover answers',
  'progress.json': 'read at runtime for the milestone order, the floors and the easing constants',
  'quips.json': 'read at runtime for the lines the shared loading page rotates, which the host computes and pushes on both clients',
  'prompt-metadata.json': 'holds the injected script that puts the client-context block on every prompt',
  'reconnect-resume-shim.json': 'holds the one injected script that strips the Control UI reconnect-resume marker from a chat.send frame before it leaves the page',
  'release.json': 'read at runtime for the release asset names the OTA install URL is built from',
  'render-ready.json': 'holds the one probe that says a loaded page has painted, which the loading cover waits on',
  'selection-menu.json': 'holds the one injected script that reports the page selection, and the cases that decide when the system edit menu is held back under the page toolbar',
  'settings.json': 'travels with the shared settings page, which cannot read it at runtime itself',
  'tokens.json': 'read at runtime for the notice palettes, the card geometry, the type scale and the tone map',
  'updates.json': 'read at runtime for the check intervals; its action and outcome names are Swift enum raw values, which are compile-time',
};

// What the ANDROID app ships, and the authority it is checked against.
//
// The iOS list above is asserted against mobile/project.yml, which is the file
// that knows there. Android's authority is the same question answered in the place
// that knows it: the list in android/app/build.gradle.kts that the copy task reads,
// so a spec added to the APK without a classification here fails, and a spec this
// test calls bundled that the build does not copy fails too.
//
// Only what this client genuinely reads at runtime is here. naming.json is read by
// Naming.kt, settings.json by SettingsHost for the surface it hands the page, and
// tokens.json is imported by ui/motion.js so the page cannot paint without it.
const ANDROID_BUNDLED = {
  'attention.json': 'holds the presence observer that tells the notifier which session is viewed, so its notification is cancelled, and the withdrawals catch-up script',
  'naming.json': 'read at runtime for the product and client names',
  'client-identity.json': 'holds the injected script that publishes this client to every page it hosts',
  'client-support.json': 'holds the injected script that posts the gateway\'s word on this build, and the rule and words of the update prompt',
  'feed.json': 'read at runtime for the releases feed path and the release notes path the update check reads',
  'release.json': 'read at runtime for the Android release asset names and the tag prefix the update downloads from',
  'settings.json': 'read at runtime for the surface split the shared Settings page is handed, which names the commands this client answers',
  'connection.json': 'read at runtime for the connection phases, the pending row copy and the error hints the Settings rows draw',
  'app-frame-inset.json': 'holds the injected script that publishes the frame the gateway page is clamped inside',
  'app-icons.json': 'read at runtime for the icon buckets the launcher alias is chosen from, the auto choice and the colour that stands for each bucket in the Settings picker',
  'app-settings-affordance.json': 'holds the injected App settings control, its anchors and its handoff timing',
  'reconnect-resume-shim.json': 'holds the injected script that strips the reconnect marker from a chat.send',
  'outbox-reconcile.json': 'holds the injected script that settles a queued message stuck on a live connection',
  'progress.json': 'read at runtime for the loading bar milestones and curve the cover is pushed',
  'prompt-metadata.json': 'holds the injected hook that puts the client-context block on every chat.send, and the rules the block is rendered by',
  'notices.json': 'read at runtime for the notice tones and the rank the bar is ordered by',
  'banner.json': 'read at runtime for the controls, words and icons the shared banner and sweep pages are handed',
  'bootstrap-health.json': 'read at runtime for the crash-loop threshold and the stages a boot marker carries',
  'wake.json': 'read at runtime for the wake and reconnect transition table this client reports its lifecycle and network events into',
  'device-identity.json': 'holds the seed and capture scripts that keep the page device keypair in the Keystore',
  'gateway-identity.json': 'read at runtime for what identifies an OpenClaw gateway before a web view is pointed at it',
  'issue-report.json': 'read at runtime for the allowlist, the free-text fields, the redaction rules, the cap and the queue bound, so this client reports exactly what the desktop may',
  'login-gate-connect.json': 'holds the injected script that reports the Control UI login gate, and its deadlines',
  'native-control-auth.json': 'read at runtime for the global the token is handed over on and the operator scopes',
  'pairing.json': 'holds the pairing observer script, and its rules, cadence and copy',
  'pairing-code.json': 'read at runtime for the pairing code format and its refusals, which the pasted code is read by',
  'tokens.json': 'imported by core/ui/motion.js, so the shared pages cannot paint without it',
  'quips.json': 'read at runtime for the lines the shared loading page rotates, which the host computes and pushes with the bar',
  'render-ready.json': 'holds the probe that says a loaded page has painted, which the loading cover waits on, and its backstop',
  'selection-menu.json': 'holds the injected script that reports the page selection, and the cases that decide when the floating selection toolbar is held back under the page toolbar',
  'updates.json': 'read at runtime for the action names the shared update policy answers in for this client',
};

// Read by nothing in this repo's clients.
const NOT_READ_HERE = {
  'gateway-release.json': 'names the Núcleo release this client was last verified against; read only by the release train (scripts/release/gateway-release.mjs and its workflow), never by a client at runtime, since About names the live gateway instead',
  'upstream-reference.json': 'records the revision our borrowed classes came from; read only by the class guard and the desktop token test, never by a client at runtime, since About names the live gateway instead',
  'platforms.json': 'the parity inventory: which test holds each shared behaviour on each platform, read only by core/test/platforms.test.js',
};

function specNames() {
  return readdirSync(SPECS).filter((name) => name.endsWith('.json')).sort();
}

// What the iOS app ships, read from the file that knows: its own project.
function shippedByProject() {
  const yaml = readFileSync(PROJECT, 'utf8');
  const found = new Set();
  for (const line of yaml.split('\n')) {
    const match = line.match(/^\s+-\s+path:\s+\.\.\/core\/spec\/([a-z0-9-]+\.json)\s*$/);
    if (match) found.add(match[1]);
  }
  return found;
}

test('every spec is classified exactly once, and the bundled half is what the app ships', () => {
  const names = specNames();
  assert.ok(names.length > 0, 'expected specs in core/spec');

  for (const name of names) {
    const where = [MIRRORED[name], BUNDLED[name], NOT_READ_HERE[name]].filter(Boolean);
    assert.equal(
      where.length,
      1,
      name + ' must be classified exactly once, in MIRRORED, BUNDLED or NOT_READ_HERE, with a reason: a value can be mirrored and compared, a program has to be shipped, and a spec nothing reads has to say so.',
    );
  }
  for (const name of [...Object.keys(MIRRORED), ...Object.keys(BUNDLED), ...Object.keys(NOT_READ_HERE)]) {
    assert.ok(names.includes(name), name + ' is classified here but is not in core/spec');
  }

  // project.yml is the authority on what the app carries, so a spec this test
  // calls bundled and that file does not must fail here rather than at runtime,
  // where a missing resource is a client that silently knows less.
  assert.deepEqual(
    [...shippedByProject()].sort(),
    Object.keys(BUNDLED).sort(),
    'mobile/project.yml and this test disagree about which specs the app reads at runtime',
  );
});

test('a mirrored spec holds no program, so a mirror of it stays comparable', () => {
  for (const name of Object.keys(MIRRORED)) {
    const text = readFileSync(path.join(SPECS, name), 'utf8');
    assert.ok(
      !/"hook"\s*:/.test(text),
      name + ' now holds a script, so it cannot be mirrored any more: move it to BUNDLED and ship it.',
    );
  }
});

// What the Android build says it copies, read from the file that knows.
function shippedByAndroid() {
  const text = readFileSync(ANDROID_PROJECT, 'utf8');
  const block = text.match(/val androidSpecs = listOf\(([\s\S]*?)\)/);
  assert.ok(block, 'android/app/build.gradle.kts no longer declares androidSpecs, so this test has nothing to check against');
  const found = new Set();
  for (const line of block[1].split('\n')) {
    const match = line.match(/^\s*"([a-z0-9-]+\.json)"/);
    if (match) found.add(match[1]);
  }
  return found;
}

test('the Android client bundles exactly what it says, and the build is the authority', () => {
  const shipped = shippedByAndroid();
  // A test that silently checked nothing would pass, which is the failure this
  // whole file exists to prevent, so an empty authority is a failure here.
  assert.ok(shipped.size > 0, 'no spec was parsed out of androidSpecs, so this test would have held nothing');
  assert.deepEqual(
    [...shipped].sort(),
    Object.keys(ANDROID_BUNDLED).sort(),
    'android/app/build.gradle.kts and this test disagree about which specs the Android client reads at runtime',
  );
  for (const name of shipped) {
    assert.ok(specNames().includes(name), name + ' is copied into the APK but is not a spec in core/spec');
  }
});
