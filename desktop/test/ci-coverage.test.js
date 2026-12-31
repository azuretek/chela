// Every desktop proof harness reaches CI, or says why it cannot.
//
// Requested 2026-09-25: "we should see if we can validate everything in CI, CI should
// help us catch regressions and issues with our changes". Until then the boot
// smoke, the page measurements and every proof harness under desktop/scripts ran
// only in the local git hooks, which are advisory and skippable, and the merge
// gate passed PR #88 while its iOS suites were still running.
//
// What this holds in place:
//
//   every harness is accounted for   a test-*, prove-*, capture-* or measure-*
//                                    script is run by CI (scripts/desktop-proofs.mjs
//                                    or npm run measure) or named in NOT_IN_CI with
//                                    its reason. A new harness nobody wired up
//                                    fails here instead of sitting outside CI.
//   the desktop job runs them        ci.yml runs the smoke, measure, the packed
//                                    audit and every group the runner defines.
//   the merge gate waits for all     the gate needs the desktop job and the iOS
//                                    suites, and the iOS suites are read from the
//                                    pull request's head commit.

import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

import { MEASURE, NOT_IN_CI, PROOFS } from '../../scripts/desktop-proofs.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.join(HERE, '..', '..');
const SCRIPTS = path.join(ROOT, 'desktop', 'scripts');
const ci = fs.readFileSync(path.join(ROOT, '.github', 'workflows', 'ci.yml'), 'utf8').replace(/\r\n?/g, '\n');
const pkg = JSON.parse(fs.readFileSync(path.join(ROOT, 'desktop', 'package.json'), 'utf8'));

const HARNESS = /^(test|prove|capture|measure)-.+\.(js|mjs|cjs|sh)$/;

test('every desktop harness is run by CI or named with the reason it is not', () => {
  const harnesses = fs.readdirSync(SCRIPTS).filter((f) => HARNESS.test(f));
  assert.ok(harnesses.length > 20, 'found only ' + harnesses.length + ' harnesses under desktop/scripts; the pattern no longer matches them');
  const run = new Set([...PROOFS.map((p) => p.script), ...MEASURE]);
  const missing = harnesses.filter((f) => !run.has(f) && !(f in NOT_IN_CI));
  assert.deepEqual(missing, [], 'these harnesses are neither run by CI nor named in NOT_IN_CI (scripts/desktop-proofs.mjs): ' + missing.join(', '));
});

test('a harness is either run or excused, never both, and every one named exists', () => {
  const run = new Set([...PROOFS.map((p) => p.script), ...MEASURE]);
  for (const script of Object.keys(NOT_IN_CI)) {
    assert.ok(!run.has(script), script + ' is both run by CI and excused from it');
    assert.ok(NOT_IN_CI[script].length > 30, script + ' is excused without a reason anyone could check');
  }
  for (const script of [...run, ...Object.keys(NOT_IN_CI)]) {
    assert.ok(fs.existsSync(path.join(SCRIPTS, script)), script + ' is named but does not exist under desktop/scripts');
  }
  const names = PROOFS.map((p) => p.name);
  assert.equal(new Set(names).size, names.length, 'two harness runs share a name, so a red one could not be told apart');
});

test('npm run measure runs exactly the harnesses the runner calls MEASURE', () => {
  const inScript = [...pkg.scripts.measure.matchAll(/scripts\/([\w.-]+)/g)].map((m) => m[1]);
  assert.deepEqual(inScript, MEASURE);
});

test('the desktop job runs the smoke, measure, the packed audit and every group', () => {
  const job = ci.slice(ci.indexOf('\n  desktop:\n'), ci.indexOf('\n  ios:\n'));
  assert.ok(job.length > 100, 'ci.yml has no desktop job before the ios job');
  assert.match(job, /xvfb-run[^\n]*pnpm run smoke\n/, 'the desktop job no longer runs the boot smoke');
  assert.match(job, /xvfb-run[^\n]*pnpm run measure/, 'the desktop job no longer runs npm run measure');
  assert.match(job, /pnpm run check:package/, 'the desktop job no longer audits the packaged artifact');
  assert.match(job, /pnpm run smoke:packed/, 'the desktop job no longer boots the packed app');
  for (const group of new Set(PROOFS.map((p) => p.group))) {
    assert.ok(job.includes('desktop-proofs.mjs --group ' + group + ' '), 'the desktop job does not run the ' + group + ' group');
  }
  // Every step after the first runs even when an earlier one failed, so one red
  // harness never hides the next.
  const steps = job.split('\n      - ').slice(1).filter((s) => /xvfb-run|check:package|build:desktop/.test(s));
  const unguarded = steps.filter((s) => !s.includes('!cancelled()'));
  assert.deepEqual(unguarded.map((s) => s.split('\n')[0]), [], 'these steps are skipped whenever an earlier one fails');
});

// #242: the hosted macos-26 runner is often not acquired at all ("The job was not
// acquired by Runner of type hosted"), so the ios job was cancelled and the merge
// gate red with nothing wrong. This repository's own changes run it on the
// self-hosted Mac the iOS UI tests use; a pull request from a fork never gets the
// self-hosted labels and builds on the hosted runner, as in mobile-pipeline.yml.
test('the ios job runs on the self-hosted Mac for this repository and never for a fork', () => {
  const job = ci.slice(ci.indexOf('\n  ios:\n'), ci.indexOf('\n  mobile:\n'));
  assert.ok(job.length > 100, 'ci.yml has no ios job before the iOS suites');
  const runsOn = (job.match(/\n    runs-on: ([^\n]+)/) || [])[1] || '';
  const fork = "github.event_name == 'pull_request' && github.event.pull_request.head.repo.full_name != github.repository";
  assert.ok(runsOn.includes(fork), 'the ios job does not pick its runner by whether the change comes from a fork: ' + runsOn);
  assert.match(runsOn, /'macos-26'/, 'a fork no longer builds on the hosted runner: ' + runsOn);
  assert.match(runsOn, /fromJSON\('\["self-hosted","macOS","chela-ios"\]'\)/, 'this repository\'s changes do not run on the self-hosted Mac: ' + runsOn);
  // The fork branch must be the one that yields the hosted runner, so a fork can
  // never fall through to the self-hosted labels.
  assert.ok(runsOn.indexOf(fork) < runsOn.indexOf("'macos-26'") && runsOn.indexOf("'macos-26'") < runsOn.indexOf('self-hosted'),
    'the expression must read <fork> && hosted || self-hosted: ' + runsOn);
  const pipeline = fs.readFileSync(path.join(ROOT, '.github', 'workflows', 'mobile-pipeline.yml'), 'utf8');
  assert.match(pipeline, /ui-tests:[\s\S]*?runs-on: \[self-hosted, macOS, chela-ios\]/, 'the labels no longer match the ui-tests job in mobile-pipeline.yml');
});

// The self-hosted runner's user cannot run the host's Homebrew (it belongs to the
// host's owner), so on that runner the ios job installs nothing through brew: a
// missing SwiftLint is fetched at the version the lint container pins and checked
// against a pinned checksum, and a missing xcodegen fails by name (#242).
test('on the self-hosted runner the ios job gets its tools without Homebrew', () => {
  const job = ci.slice(ci.indexOf('\n  ios:\n'), ci.indexOf('\n  mobile:\n'));
  const step = job.slice(job.indexOf('- name: Install SwiftLint and xcodegen'), job.indexOf('- name: SwiftLint\n'));
  assert.ok(step.length > 50, 'the ios job has no tool step');
  const selfHosted = step.slice(step.indexOf("RUNNER_ENVIRONMENT\" = self-hosted"), step.indexOf('\n          else'));
  assert.ok(selfHosted.length > 50, 'the tool step does not branch on the self-hosted runner: ' + step);
  assert.ok(!/brew/.test(selfHosted), 'the self-hosted branch still calls Homebrew');
  const pipeline = fs.readFileSync(path.join(ROOT, '.github', 'workflows', 'mobile-pipeline.yml'), 'utf8');
  const pinned = (pipeline.match(/ghcr\.io\/realm\/swiftlint:([\d.]+)/) || [])[1];
  assert.ok(pinned, 'mobile-pipeline.yml no longer pins the swiftlint container');
  assert.ok(selfHosted.includes('releases/download/' + pinned + '/portable_swiftlint.zip'), 'the fetched SwiftLint is not the ' + pinned + ' the lint container runs');
  assert.match(selfHosted, /shasum -a 256 -c/, 'the fetched SwiftLint is not checked against a pinned checksum');
  assert.match(selfHosted, /xcodegen is not installed on the self-hosted runner/, 'a missing xcodegen does not fail by name');
  // The host's own Node is Homebrew's, whose libraries that user cannot load
  // either (dyld errno 13 on libcrypto), so the job brings its own.
  const beforeLint = job.slice(0, job.indexOf('- name: SwiftLint\n'));
  assert.match(beforeLint, /- uses: actions\/setup-node@v4\n\s+with:\n\s+node-version: 22\n/, 'the ios job runs scripts/mobile.mjs on whatever node the runner has');
});

test('the merge gate needs the desktop job and the iOS suites, read at the head commit', () => {
  // ★ The gate must need EVERY job. Issue #167 added a title job to the gate and
  // a list pinned here went stale without it, so derive the job ids from ci.yml
  // instead of repeating them: a job that joins the workflow cannot be forgotten
  // by the gate without failing this. The gate is the one job it cannot need.
  const jobsSection = ci.slice(ci.indexOf('\njobs:\n'));
  const jobIds = [...jobsSection.matchAll(/\n {2}([a-z][a-z0-9-]*):\n/g)]
    .map((m) => m[1])
    .filter((id) => id !== 'gate');
  const needsMatch = ci.match(/\n {4}needs: \[([^\]]+)\]\n/);
  assert.ok(needsMatch, 'the merge gate lists no needs');
  const needs = needsMatch[1].split(',').map((s) => s.trim());
  assert.deepEqual(needs.slice().sort(), jobIds.slice().sort(), 'the merge gate does not need every job');
  const mobile = ci.slice(ci.indexOf('\n  mobile:\n'), ci.indexOf('\n  gate:\n'));
  assert.match(mobile, /uses: \.\/\.github\/workflows\/platforms-gate\.yml/);
  assert.match(mobile, /platform: nucleo-mobile pipeline/);
  assert.match(mobile, /sha: \$\{\{ github\.event\.pull_request\.head\.sha \}\}/, 'the iOS suites must be read at the head commit: github.sha on a pull request is the merge commit, which no mobile run carries');
  // Only the publish half, which a pull request skips by design, is exempt.
  assert.match(mobile, /exempt: '\^version\$\|\^release\$\|\^every platform must be green'/);
  const gate = ci.slice(ci.indexOf('\n  gate:\n'));
  assert.match(gate, /check "desktop \(Linux, xvfb\)" "\$JS_NEEDED" "\$DESKTOP"/);
  assert.match(gate, /check "iOS suites \(nucleo-mobile pipeline\)" "\$MOBILE_NEEDED" "\$MOBILE"/);
  assert.match(gate, /MOBILE_NEEDED: \$\{\{ github\.event_name == 'pull_request' \}\}/);
});

test('the runner lists what it runs and refuses a group it does not know', () => {
  const runner = path.join(ROOT, 'scripts', 'desktop-proofs.mjs');
  const list = spawnSync(process.execPath, [runner, '--list'], { encoding: 'utf8' });
  assert.equal(list.status, 0, list.stderr);
  for (const p of PROOFS) assert.ok(list.stdout.includes(p.name), p.name + ' missing from --list');
  const bad = spawnSync(process.execPath, [runner, '--group', 'no-such-group'], { encoding: 'utf8' });
  assert.equal(bad.status, 2, 'an unknown group must refuse rather than pass having run nothing');
});
